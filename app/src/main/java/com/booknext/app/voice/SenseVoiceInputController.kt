package com.booknext.app.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.launch

sealed interface LocalVoiceInputState {
    data object Idle : LocalVoiceInputState
    data object Preparing : LocalVoiceInputState
    data class Listening(
        val elapsedMs: Long,
        val level: Float,
        val speechDetected: Boolean,
    ) : LocalVoiceInputState
    data object Recognizing : LocalVoiceInputState
    data class Error(val message: String) : LocalVoiceInputState
}

@Singleton
class SenseVoiceInputController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val models: SenseVoiceModelManager,
    private val recognizer: SenseVoiceRecognizer,
    private val zipformer: ZipformerRecognizer,
    private val fireRed: FireRedAsrRecognizer,
    private val voiceModels: VoiceModelDownloadManager,
    private val asrPrefs: OfflineAsrPreferences,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<LocalVoiceInputState>(LocalVoiceInputState.Idle)
    val state: StateFlow<LocalVoiceInputState> = _state

    private val _results = MutableSharedFlow<String>(extraBufferCapacity = 2)
    val results: SharedFlow<String> = _results.asSharedFlow()

    private var job: Job? = null
    @Volatile private var finishRequested = false
    @Volatile private var cancelRequested = false

    val selectedModel: StateFlow<OfflineAsrModel> = asrPrefs.selected
    val isReady: Boolean get() = isModelReady(asrPrefs.selected.value)
    val modelState: StateFlow<SenseVoiceModelState> = models.state
    val modelReady: StateFlow<Boolean> = combine(
        asrPrefs.selected,
        models.state,
        voiceModels.states,
    ) { selected, senseState, voiceStates ->
        when (selected) {
            OfflineAsrModel.SENSEVOICE -> senseState is SenseVoiceModelState.Ready
            OfflineAsrModel.ZIPFORMER ->
                voiceStates[VoiceModelId.STREAMING_ZIPFORMER_ASR] is
                    VoiceModelDownloadState.Ready
            OfflineAsrModel.FIRERED ->
                voiceStates[VoiceModelId.FIRERED_ASR] is VoiceModelDownloadState.Ready
        }
    }.stateIn(scope, SharingStarted.Eagerly, isReady)

    fun start() {
        if (job?.isActive == true) return
        if (!isReady) {
            _state.value = LocalVoiceInputState.Error("请先在“AI 设置 → 语音模型”下载并选择离线识别模型")
            return
        }
        finishRequested = false
        cancelRequested = false
        _state.value = LocalVoiceInputState.Preparing
        job = scope.launch {
            captureAndRecognize()
        }
    }

    fun finish() {
        if (_state.value is LocalVoiceInputState.Listening) finishRequested = true
    }

    fun cancel() {
        cancelRequested = true
        finishRequested = false
        _state.value = LocalVoiceInputState.Idle
    }

    fun clearError() {
        if (_state.value is LocalVoiceInputState.Error) {
            _state.value = LocalVoiceInputState.Idle
        }
    }

    fun selectModel(model: OfflineAsrModel) {
        if (job?.isActive == true || !isModelReady(model)) return
        if (asrPrefs.selected.value != model) {
            recognizer.close()
            zipformer.close()
            fireRed.close()
        }
        asrPrefs.select(model)
    }

    @SuppressLint("MissingPermission")
    private suspend fun captureAndRecognize() {
        var audioRecord: AudioRecord? = null
        var vad: Vad? = null
        var keepError = false
        try {
            val minBuffer = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            require(minBuffer > 0) { "当前设备不支持 16 kHz 麦克风录音" }
            val record = openAudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, minBuffer)
                ?: openAudioRecord(MediaRecorder.AudioSource.MIC, minBuffer)
                ?: error("麦克风初始化失败")
            audioRecord = record
            val selected = asrPrefs.selected.value
            val vadModel = when (selected) {
                OfflineAsrModel.SENSEVOICE -> models.vadFile
                OfflineAsrModel.ZIPFORMER ->
                    java.io.File(
                        voiceModels.root(VoiceModelId.STREAMING_ZIPFORMER_ASR),
                        "silero_vad.onnx",
                    )
                OfflineAsrModel.FIRERED -> fireRed.vadFile()
            }
            require(vadModel.isFile) { "离线识别模型缺少 VAD 文件，请重新下载" }
            vad = Vad(
                config = VadModelConfig(
                    sileroVadModelConfig = SileroVadModelConfig(
                        model = vadModel.absolutePath,
                        threshold = 0.5f,
                        minSilenceDuration = 0.45f,
                        minSpeechDuration = 0.2f,
                        windowSize = 512,
                        maxSpeechDuration = 12f,
                    ),
                    sampleRate = SAMPLE_RATE,
                    numThreads = 1,
                    provider = "cpu",
                ),
            ).also { it.reset() }

            val input = ShortArray(512)
            val captured = GrowablePcmBuffer(SAMPLE_RATE * 4)
            val startedAt = SystemClock.elapsedRealtime()
            var lastSpeechAt = startedAt
            var heardSpeech = false
            record.startRecording()
            require(record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                "麦克风没有开始录音"
            }

            while (!cancelRequested) {
                val now = SystemClock.elapsedRealtime()
                val elapsed = now - startedAt
                if (finishRequested || elapsed >= MAX_DURATION_MS) break
                if (!heardSpeech && elapsed >= NO_SPEECH_TIMEOUT_MS) break

                val read = record.read(input, 0, input.size)
                if (read < 0) error("麦克风读取失败（$read）")
                if (read == 0) continue

                val samples = FloatArray(read) { input[it] / 32768.0f }
                captured.append(samples)
                vad.acceptWaveform(samples)
                while (!vad.empty()) vad.pop()
                val speech = vad.isSpeechDetected()
                if (speech) {
                    heardSpeech = true
                    lastSpeechAt = now
                }
                _state.value = LocalVoiceInputState.Listening(
                    elapsedMs = elapsed,
                    level = rms(samples),
                    speechDetected = heardSpeech,
                )
                if (heardSpeech && !speech && now - lastSpeechAt >= END_SILENCE_MS) break
            }

            if (cancelRequested) {
                _state.value = LocalVoiceInputState.Idle
                return
            }
            if (!heardSpeech) {
                keepError = true
                _state.value = LocalVoiceInputState.Error("没有听到清晰的语音，请靠近麦克风重试")
                return
            }

            _state.value = LocalVoiceInputState.Recognizing
            val text = when (selected) {
                OfflineAsrModel.SENSEVOICE ->
                    recognizer.transcribe(captured.toFloatArray())
                OfflineAsrModel.ZIPFORMER ->
                    zipformer.transcribe(captured.toFloatArray())
                OfflineAsrModel.FIRERED ->
                    fireRed.transcribe(captured.toFloatArray())
            }.trim()
            if (cancelRequested) {
                _state.value = LocalVoiceInputState.Idle
                return
            }
            if (text.isBlank()) {
                keepError = true
                _state.value = LocalVoiceInputState.Error("没有识别出文字，请再说一次")
            } else {
                _results.emit(text)
                _state.value = LocalVoiceInputState.Idle
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            keepError = true
            _state.value = LocalVoiceInputState.Error(e.message ?: "离线语音输入失败")
        } finally {
            runCatching { audioRecord?.stop() }
            audioRecord?.release()
            vad?.release()
            if (!keepError && cancelRequested) _state.value = LocalVoiceInputState.Idle
        }
    }

    private fun rms(samples: FloatArray): Float {
        if (samples.isEmpty()) return 0f
        var sum = 0.0
        for (sample in samples) sum += sample * sample
        return sqrt(sum / samples.size).toFloat().coerceIn(0f, 1f)
    }

    private fun isModelReady(model: OfflineAsrModel): Boolean = when (model) {
        OfflineAsrModel.SENSEVOICE -> models.isReady()
        OfflineAsrModel.ZIPFORMER -> zipformer.isReady()
        OfflineAsrModel.FIRERED -> fireRed.isReady()
    }

    @SuppressLint("MissingPermission")
    private fun openAudioRecord(source: Int, minBuffer: Int): AudioRecord? {
        val record = runCatching {
            AudioRecord(
                source,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuffer * 2, 8192),
            )
        }.getOrNull() ?: return null
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return null
        }
        return record
    }

    companion object {
        private const val SAMPLE_RATE = 16_000
        private const val MAX_DURATION_MS = 30_000L
        private const val NO_SPEECH_TIMEOUT_MS = 6_000L
        private const val END_SILENCE_MS = 1_000L
    }
}

internal class GrowablePcmBuffer(initialCapacity: Int = 16_000) {
    private var data = FloatArray(initialCapacity.coerceAtLeast(1))
    private var size = 0

    fun append(samples: FloatArray) {
        ensureCapacity(size + samples.size)
        samples.copyInto(data, size)
        size += samples.size
    }

    fun toFloatArray(): FloatArray = data.copyOf(size)

    private fun ensureCapacity(required: Int) {
        if (required <= data.size) return
        var next = data.size
        while (next < required) next *= 2
        data = data.copyOf(next)
    }
}
