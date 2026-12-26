package com.booknext.app.ui.reader

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Bundle
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.booknext.app.data.local.prefs.ReaderPrefs
import com.booknext.app.voice.MeloTtsModelManager
import com.booknext.app.voice.MeloTtsPreferences
import com.booknext.app.voice.MeloTtsState
import com.booknext.app.voice.OfflineTtsModel
import com.booknext.app.voice.OfflineTtsVoices
import com.booknext.app.voice.OfflineVoiceTtsEngine
import com.booknext.app.voice.TtsVoicePreviewPlayer
import com.booknext.app.voice.displayName
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import java.lang.ref.WeakReference
import java.util.concurrent.ArrayBlockingQueue
import java.util.TreeMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 朗读：优先使用所选的离线神经语音；模型未启用时回退手机系统 TTS。
 * 语速、音调、音量保存在本机，改了之后下一句开始生效。
 */
@Singleton
class TtsController @Inject constructor(
    private val readerPrefs: ReaderPrefs,
    private val neuralTts: OfflineVoiceTtsEngine,
    private val meloModels: MeloTtsModelManager,
    private val neuralPrefs: MeloTtsPreferences,
    private val voicePreview: TtsVoicePreviewPlayer,
    @ApplicationContext private val context: Context,
) {
    private val _playing = MutableStateFlow(false)
    val playing: StateFlow<Boolean> = _playing

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading

    /** 「从这里朗读」可以暂停：停在第几段，继续时从这一段重新读 */
    private val _paused = MutableStateFlow(false)
    val paused: StateFlow<Boolean> = _paused
    /** 这次朗读是长按菜单「从这里朗读」开始的（显示迷你播放条） */
    private val _fromHere = MutableStateFlow(false)
    val fromHere: StateFlow<Boolean> = _fromHere
    private var chunks: List<String> = emptyList()
    @Volatile private var chunkIndex = 0
    /** 每一句在这次朗读文字里的起点（算进度、高亮时定位用） */
    private var offsets: IntArray = IntArray(0)
    private var sessionText: String = ""
    private var sessionTag: String = ""
    private var sessionScope: TtsScope? = null
    private var cjkRatio: Float = 1f
    /** 实测的 1.0 倍速每秒字数（读过几句后才有） */
    @Volatile private var measuredCps: Float? = null
    @Volatile private var lastStartIdx = -1
    @Volatile private var lastStartAt = 0L

    /** 正在读的那一句（停止后为 null；暂停时保留，方便继续时接着高亮） */
    private val _current = MutableStateFlow<TtsCurrent?>(null)
    val current: StateFlow<TtsCurrent?> = _current
    /** 最近一次自然读完（不是手动停止） */
    private val _finished = MutableStateFlow<TtsFinished?>(null)
    val finished: StateFlow<TtsFinished?> = _finished
    /** 进度和预计听完时间 */
    private val _stats = MutableStateFlow<TtsStats?>(null)
    val stats: StateFlow<TtsStats?> = _stats

    private val uiPrefs = context.getSharedPreferences("tts_ui", Context.MODE_PRIVATE)
    /** 正文里高亮正在读的句子（EPUB） */
    private val _highlight = MutableStateFlow(uiPrefs.getBoolean("highlight", true))
    val highlight: StateFlow<Boolean> = _highlight
    /** 读到页尾自动翻页、读完一章接着读下一章（EPUB） */
    private val _follow = MutableStateFlow(uiPrefs.getBoolean("follow", true))
    val follow: StateFlow<Boolean> = _follow

    private val _rate = MutableStateFlow(1.0f)
    val rate: StateFlow<Float> = _rate
    private val _pitch = MutableStateFlow(1.0f)
    val pitch: StateFlow<Float> = _pitch
    private val _volume = MutableStateFlow(1.0f)
    val volume: StateFlow<Float> = _volume
    val useNeural: StateFlow<Boolean> = neuralPrefs.enabled
    val selectedNeuralModel: StateFlow<OfflineTtsModel> = neuralPrefs.selected
    val neuralSpeakers: StateFlow<Map<OfflineTtsModel, Int>> = neuralPrefs.speakers
    val sentencePauseMs: StateFlow<Int> = neuralPrefs.sentencePauseMs
    val neuralState: StateFlow<MeloTtsState> = meloModels.state

    private var localTts: TextToSpeech? = null
    private var neuralJob: Job? = null
    private var quickTts: TextToSpeech? = null
    private var neuralTrack: AudioTrack? = null
    private var ttsGeneration = 0L
    private var localTtsEngines: List<String>? = null
    private var activityRef: WeakReference<android.app.Activity>? = null
    private val internalScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /**
     * 独立的一次性朗读通道：查词弹层里点"朗读"读一个单词/几个字，读完即止。
     * 不接触听书那套分句/排队/AudioTrack/进度记录的状态机，两条路互不干扰——
     * 这正是修复"选中单词点朗读却触发整段听书"那个 bug 的做法。
     */
    fun speakOnce(text: String, chineseHint: Boolean) {
        if (text.isBlank()) return
        val locale = if (chineseHint) java.util.Locale.SIMPLIFIED_CHINESE else java.util.Locale.US
        val tts = quickTts
        if (tts != null) {
            tts.language = locale
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "dict_quick_once")
            return
        }
        quickTts = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                quickTts?.language = locale
                quickTts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "dict_quick_once")
            }
        }
    }

    fun stopQuickSpeak() {
        quickTts?.stop()
    }

    fun initPrefs() {
        internalScope.launch(Dispatchers.IO) {
            _rate.value = readerPrefs.ttsRate.first()
            _pitch.value = readerPrefs.ttsPitch.first()
            _volume.value = readerPrefs.ttsVolume.first()
        }
    }

    fun setParams(rate: Float, pitch: Float, volume: Float) {
        _rate.value = rate.coerceIn(0.4f, 2.0f)
        _pitch.value = pitch.coerceIn(0.5f, 2.0f)
        _volume.value = volume.coerceIn(0f, 1f)
        localTts?.setSpeechRate(_rate.value)
        localTts?.setPitch(_pitch.value)
        internalScope.launch(Dispatchers.IO) { readerPrefs.saveTtsParams(_rate.value, _pitch.value, _volume.value) }
    }

    fun applyTtsState(state: TtsState) {
        setParams(state.rate, state.pitch, state.volume)
        selectNeuralModel(state.engine)
        setNeuralSpeaker(
            state.engine,
            state.speakers[state.engine]
                ?: OfflineTtsVoices.defaults.getValue(state.engine),
        )
        setSentencePauseMs(state.sentencePauseMs)
    }

    fun setHighlight(on: Boolean) { _highlight.value = on; uiPrefs.edit().putBoolean("highlight", on).apply() }
    fun setFollow(on: Boolean) { _follow.value = on; uiPrefs.edit().putBoolean("follow", on).apply() }

    fun setUseNeural(on: Boolean) {
        val enabled = on && neuralTts.isReady(neuralPrefs.selected.value)
        neuralPrefs.setEnabled(enabled)
        if (!enabled) {
            stopNeural()
        }
    }

    fun selectNeuralModel(model: OfflineTtsModel) {
        if (!neuralTts.isReady(model)) return
        if (neuralPrefs.selected.value != model) {
            stopNeural()
            neuralPrefs.select(model)
        }
    }

    fun setNeuralSpeaker(model: OfflineTtsModel, speakerId: Int) {
        neuralPrefs.setSpeaker(model, speakerId)
    }

    fun setSentencePauseMs(value: Int) = neuralPrefs.setSentencePauseMs(value)

    fun previewTtsVoice(model: OfflineTtsModel, speakerId: Int) {
        stop()
        voicePreview.preview(model, speakerId)
    }

    fun downloadNeuralVoice() = meloModels.download()

    fun deleteNeuralVoice() {
        stopNeural()
        setUseNeural(false)
        neuralTts.closeAsync()
        meloModels.delete()
    }

    fun refreshNeuralVoice() = meloModels.refresh()

    fun setActivity(activity: android.app.Activity) {
        activityRef = WeakReference(activity)
    }

    /** 打开系统的「文字转语音」设置（不同手机入口不一样，挨个试） */
    fun openTtsSettings() {
        val tried = listOf(
            "com.android.settings.TTS_SETTINGS",
            "android.settings.TTS_SETTINGS",
            Settings.ACTION_ACCESSIBILITY_SETTINGS,
        )
        for (action in tried) {
            try {
                val i = android.content.Intent(action)
                i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(i)
                return
            } catch (e: Exception) {
                android.util.Log.w("TtsController", "跳转TTS设置失败 action=$action: ${e.message}")
            }
        }
        try {
            val i = android.content.Intent(Settings.ACTION_SETTINGS)
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(i)
        } catch (e: Exception) {
            android.util.Log.w("TtsController", "跳转系统设置失败: ${e.message}")
        }
    }

    fun start(text: String) = startSession(text, fromHere = false, scope = null, tag = "")

    /** 长按菜单「从这里朗读」：从选区所在的句子一直读到本章结尾，可暂停 / 继续 */
    fun startFromHere(text: String) = startSession(text, fromHere = true, scope = null, tag = "")

    /**
     * 开始一次朗读。
     * @param scope 这段文字在本章 / 全书里的位置（知道的话，面板里显示本章和全书的进度、预计听完时间）
     * @param tag 发起方标记（EPUB 用「epub:章序号」，读完后据此接着读下一章）
     */
    fun startSession(text: String, fromHere: Boolean, scope: TtsScope?, tag: String) {
        if (text.isBlank()) return
        val list = splitChunks(text)
        if (list.isEmpty()) return
        _fromHere.value = fromHere
        sessionText = text
        sessionTag = tag
        sessionScope = scope
        offsets = TtsChunks.offsets(text, list)
        cjkRatio = TtsEstimate.cjkRatio(text)
        _current.value = null
        startLocal(list, 0)
        updateStats(0)
    }

    fun pause() {
        if (!_playing.value) return
        ttsGeneration++
        localTts?.stop()
        stopNeural()
        _paused.value = true
        _playing.value = false
        _loading.value = false
    }

    fun resume() {
        if (!_paused.value || chunks.isEmpty()) return
        startLocal(chunks, chunkIndex.coerceIn(0, chunks.size - 1))
    }

    fun stop() {
        ttsGeneration++
        localTts?.stop()
        stopNeural()
        _loading.value = false
        _playing.value = false
        _paused.value = false
        _fromHere.value = false
        _current.value = null
        _stats.value = null
    }

    /** 读到第 [idx] 句：记下当前句、测一次语速、更新进度 */
    private fun onChunkStart(idx: Int, gen: Long) {
        if (gen != ttsGeneration) return
        val now = System.currentTimeMillis()
        val prev = lastStartIdx
        if (prev >= 0 && prev == idx - 1) {
            measuredCps = TtsEstimate.updateMeasured(measuredCps, chunks.getOrNull(prev)?.length ?: 0, now - lastStartAt, _rate.value)
        }
        lastStartIdx = idx
        lastStartAt = now
        val text = chunks.getOrNull(idx) ?: return
        val off = offsets.getOrElse(idx) { 0 }
        _current.value = TtsCurrent(gen, sessionTag, idx, text, TtsChunks.contextBefore(sessionText, off, 40), off)
        updateStats(idx)
    }

    private fun updateStats(idx: Int) {
        val spoken = offsets.getOrElse(idx) { sessionText.length }
        val cps = TtsEstimate.cps(TtsEstimate.baseCps(measuredCps, cjkRatio), _rate.value)
        _stats.value = TtsEstimate.stats(sessionText.length, spoken, sessionScope, cps)
    }

    /** 最后一句读完：自然结束，通知发起方（EPUB 接着读下一章） */
    private fun onSessionDone(gen: Long) {
        if (gen != ttsGeneration) return
        _playing.value = false
        _fromHere.value = false
        _current.value = null
        _stats.value = null
        _finished.value = TtsFinished(gen, sessionTag)
    }

    /** 离开阅读页：停止朗读并释放引擎（同时清掉当前句、进度，避免下一本书看到旧状态） */
    fun release() {
        stop()
        voicePreview.stop()
        localTts?.shutdown()
        localTts = null
        quickTts?.shutdown()
        quickTts = null
        neuralTts.closeAsync()
    }

    private fun startLocal(list: List<String>, from: Int) {
        if (list.isEmpty()) return
        chunks = list
        chunkIndex = from
        lastStartIdx = -1
        _paused.value = false
        val gen = ++ttsGeneration
        _playing.value = true
        _loading.value = true
        localTts?.stop()
        localTts?.shutdown()
        localTts = null
        if (neuralPrefs.enabled.value && neuralTts.isReady(neuralPrefs.selected.value)) {
            startNeural(list, from, gen, neuralPrefs.selected.value)
            return
        }

        val engines = localTtsEngines ?: run {
            val list = mutableListOf<String>()
            try {
                val intent = android.content.Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE)
                context.packageManager.queryIntentServices(intent, 0).forEach {
                    list.add(it.serviceInfo.packageName)
                }
            } catch (e: Exception) {
                android.util.Log.w("TtsController", "枚举TTS引擎失败: ${e.message}")
            }
            listOfNotNull(
                Settings.Secure.getString(context.contentResolver, "tts_default_synth"),
                "com.iflytek.vflynote", "com.iflytek.tts",
                "com.iflytek.speechcloud", "com.baidu.tts",
            ).filter { it !in list }.let { list.addAll(it) }
            if (list.isEmpty()) list.add("")
            localTtsEngines = list.distinct()
            list.distinct()
        }

        val actCtx = activityRef?.get()
        val ctxList = if (actCtx != null) listOf(context, actCtx) else listOf(context)
        tryEngines(engines, ctxList, 0, 0, gen)
    }

    private fun startNeural(
        list: List<String>,
        from: Int,
        gen: Long,
        model: OfflineTtsModel,
    ) {
        stopNeural()
        chunks = list
        chunkIndex = from
        lastStartIdx = -1
        _paused.value = false
        _playing.value = true
        _loading.value = true
        neuralJob = internalScope.launch(Dispatchers.IO) {
            val speakerId = neuralPrefs.speakers.value[model]
                ?: OfflineTtsVoices.defaults.getValue(model)
            val lanes = neuralTts.synthesisLanes(model)
            android.util.Log.i(
                "TtsController",
                "startNeural model=${model.key} lanes=$lanes chunks=${list.size} from=$from",
            )
            try {
                if (neuralTts.supportsStreaming(model)) {
                    playQwenStreaming(list, from, gen, model, speakerId)
                    if (gen == ttsGeneration) onSessionDone(gen)
                    return@launch
                }
                coroutineScope {
                    val audioQueue =
                        Channel<Pair<Int, com.k2fsa.sherpa.onnx.GeneratedAudio>>(lanes)
                    val producerFailure = AtomicReference<Throwable?>(null)
                    val nextIndex = AtomicInteger(from)
                    val producer = launch(Dispatchers.Default) {
                        try {
                            if (gen == ttsGeneration) {
                                val first = nextIndex.getAndIncrement()
                                if (first < list.size) {
                                    val audio = neuralTts.generate(
                                        list[first],
                                        _rate.value,
                                        model,
                                        speakerId,
                                    )
                                    audioQueue.send(first to audio)
                                }
                            }
                            if (lanes > 1) {
                                coroutineScope {
                                    repeat(lanes - 1) {
                                        launch {
                                            try {
                                                while (
                                                    gen == ttsGeneration &&
                                                    producerFailure.get() == null
                                                ) {
                                                    val idx = nextIndex.getAndIncrement()
                                                    if (idx >= list.size) break
                                                    val audio = neuralTts.generate(
                                                        list[idx],
                                                        _rate.value,
                                                        model,
                                                        speakerId,
                                                    )
                                                    audioQueue.send(idx to audio)
                                                }
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (e: Throwable) {
                                                producerFailure.compareAndSet(null, e)
                                            }
                                        }
                                    }
                                }
                            } else {
                                // 单路模型也必须继续生成第一句之后的全部段落。
                                // 之前这里直接关闭队列，导致第一句播完就被误判为整章结束。
                                while (
                                    gen == ttsGeneration &&
                                    producerFailure.get() == null
                                ) {
                                    val idx = nextIndex.getAndIncrement()
                                    if (idx >= list.size) break
                                    val audio = neuralTts.generate(
                                        list[idx],
                                        _rate.value,
                                        model,
                                        speakerId,
                                    )
                                    audioQueue.send(idx to audio)
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            producerFailure.compareAndSet(null, e)
                        }
                        audioQueue.close()
                    }
                    try {
                        val pending = TreeMap<Int, com.k2fsa.sherpa.onnx.GeneratedAudio>()
                        val output = NeuralPlaybackSession()
                        var expected = from
                        try {
                            for ((idx, audio) in audioQueue) {
                                if (gen != ttsGeneration) break
                                pending[idx] = audio
                                while (true) {
                                    val ready = pending.remove(expected) ?: break
                                    playNeuralAudio(expected, ready, gen, list, output)
                                    expected++
                                }
                            }
                            output.finish(gen)
                        } finally {
                            output.close()
                        }
                    } finally {
                        audioQueue.cancel()
                        producer.cancel()
                    }
                    producer.join()
                    producerFailure.get()?.let { throw it }
                }
                if (gen == ttsGeneration) onSessionDone(gen)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                android.util.Log.e("TtsController", "离线神经语音失败", e)
                if (gen == ttsGeneration) {
                    _playing.value = false
                    _loading.value = false
                }
            }
        }
    }

    private suspend fun playQwenStreaming(
        list: List<String>,
        from: Int,
        gen: Long,
        model: OfflineTtsModel,
        speakerId: Int,
    ) {
        for (idx in from until list.size) {
            if (gen != ttsGeneration) return
            chunkIndex = idx
            onChunkStart(idx, gen)
            val minBuffer = AudioTrack.getMinBufferSize(
                24_000,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_FLOAT,
            ).coerceAtLeast(4096)
            val trackBufferBytes = TtsStreamPolicy.trackBufferBytes(minBuffer, 24_000)
            val track = AudioTrack(
                AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .build(),
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setSampleRate(24_000)
                    .build(),
                trackBufferBytes,
                AudioTrack.MODE_STREAM,
                AudioManager.AUDIO_SESSION_ID_GENERATE,
            )
            neuralTrack = track
            track.setVolume(_volume.value)
            val chunks = ArrayBlockingQueue<FloatArray>(TtsStreamPolicy.CHUNK_QUEUE_CAPACITY)
            val sourceClosed = java.util.concurrent.atomic.AtomicBoolean(false)
            try {
                val result = kotlinx.coroutines.coroutineScope {
                    val playback = launch(Dispatchers.IO) {
                        // Long chapters now use a realtime model. Qwen only
                        // reaches this path for one paragraph, so wait for the
                        // complete paragraph before starting playback.
                        val startupSamples = TtsStreamPolicy.startupSamples(
                            sampleRate = 24_000,
                            waitForCompleteChunk = true,
                        )
                        val startupChunks = ArrayList<FloatArray>()
                        var startupBuffered = 0
                        var framesWritten = 0L
                        var started = false
                        fun writeSamples(samples: FloatArray): Boolean {
                            var offset = 0
                            while (offset < samples.size && gen == ttsGeneration) {
                                val count = minOf(4096, samples.size - offset)
                                val written = track.write(
                                    samples,
                                    offset,
                                    count,
                                    AudioTrack.WRITE_BLOCKING,
                                )
                                if (written <= 0) return false
                                offset += written
                                framesWritten += written
                            }
                            return gen == ttsGeneration
                        }
                        fun startPlayback() {
                            if (started || gen != ttsGeneration) return
                            started = true
                            _loading.value = false
                            track.play()
                            for (samples in startupChunks) {
                                if (!writeSamples(samples)) break
                            }
                            startupChunks.clear()
                        }
                        while (gen == ttsGeneration) {
                            val samples = chunks.poll(100, TimeUnit.MILLISECONDS)
                            if (samples != null) {
                                if (!started) {
                                    startupChunks.add(samples)
                                    startupBuffered += samples.size
                                    if (startupBuffered >= startupSamples) startPlayback()
                                } else if (!writeSamples(samples)) {
                                    break
                                }
                                continue
                            }
                            if (sourceClosed.get() && chunks.isEmpty()) break
                        }
                        if (!started && gen == ttsGeneration && startupChunks.isNotEmpty()) {
                            startPlayback()
                        } else if (started && gen == ttsGeneration) {
                            // The producer may close while the last chunk is still being written.
                            while (true) {
                                val tail = chunks.poll() ?: break
                                if (!writeSamples(tail)) break
                            }
                        }
                        if (started && gen == ttsGeneration) {
                            awaitPlaybackDrain(
                                track = track,
                                framesWritten = framesWritten,
                                gen = gen,
                                extraMs = 2_000,
                            )
                        }
                    }
                    val result = neuralTts.generateStreaming(
                        text = list[idx],
                        speed = _rate.value,
                        model = model,
                        speakerId = speakerId,
                    ) { samples ->
                        if (gen != ttsGeneration) {
                            false
                        } else {
                            runCatching {
                                chunks.offer(samples, 2, TimeUnit.SECONDS)
                            }.getOrDefault(false)
                        }
                    }
                    sourceClosed.set(true)
                    playback.join()
                    result
                }
                if (!result.success) {
                    if (gen == ttsGeneration) {
                        error(result.errorMsg ?: "Qwen3-TTS 流式合成失败")
                    }
                    return
                }
            } finally {
                sourceClosed.set(true)
                chunks.clear()
                android.util.Log.i(
                    "TtsController",
                    "Qwen stream finished underruns=${runCatching { track.underrunCount }.getOrDefault(-1)}",
                )
                runCatching { track.stop() }
                track.release()
                if (neuralTrack === track) neuralTrack = null
            }
            val pauseMs = neuralPrefs.sentencePauseMs.value
            if (idx < list.lastIndex && pauseMs > 0) delay(pauseMs.toLong())
        }
    }

    private suspend fun playNeuralAudio(
        idx: Int,
        audio: com.k2fsa.sherpa.onnx.GeneratedAudio,
        gen: Long,
        list: List<String>,
        output: NeuralPlaybackSession,
    ) {
        if (gen != ttsGeneration) return
        chunkIndex = idx
        _loading.value = false
        onChunkStart(idx, gen)
        if (audio.samples.isNotEmpty()) {
            output.write(audio.samples, audio.sampleRate, gen)
        }
        val pauseMs = neuralPrefs.sentencePauseMs.value
        if (idx < list.lastIndex && pauseMs > 0) {
            output.writeSilence(output.sampleRate, pauseMs, gen)
        }
    }

    private fun stopNeural() {
        neuralJob?.cancel()
        neuralJob = null
        neuralTrack?.let { track ->
            runCatching { track.pause() }
            runCatching { track.flush() }
            runCatching { track.stop() }
            runCatching { track.release() }
        }
        neuralTrack = null
    }

    private suspend fun awaitPlaybackDrain(
        track: AudioTrack,
        framesWritten: Long,
        gen: Long,
        extraMs: Long,
    ) {
        if (framesWritten <= 0) return
        val sampleRate = track.sampleRate.coerceAtLeast(1)
        val playbackMs = framesWritten * 1_000L / sampleRate
        val deadline = android.os.SystemClock.uptimeMillis() + playbackMs + extraMs
        while (gen == ttsGeneration && android.os.SystemClock.uptimeMillis() < deadline) {
            if (track.playbackHeadPosition.toLong() >= framesWritten) return
            if (track.playState == AudioTrack.PLAYSTATE_STOPPED) return
            delay(20)
        }
    }

    private inner class NeuralPlaybackSession {
        private var track: AudioTrack? = null
        private var framesWritten = 0L
        var sampleRate: Int = 0
            private set

        fun write(samples: FloatArray, rate: Int, gen: Long) {
            val output = ensureTrack(rate)
            var offset = 0
            while (offset < samples.size && gen == ttsGeneration) {
                val written = output.write(
                    samples,
                    offset,
                    minOf(4096, samples.size - offset),
                    AudioTrack.WRITE_BLOCKING,
                )
                if (written <= 0) return
                offset += written
                framesWritten += written
            }
        }

        fun writeSilence(rate: Int, durationMs: Int, gen: Long) {
            if (durationMs <= 0) return
            val output = ensureTrack(rate)
            val remaining = rate.toLong() * durationMs / 1_000L
            val silence = FloatArray(4096)
            var left = remaining
            while (left > 0 && gen == ttsGeneration) {
                val count = minOf(left, silence.size.toLong()).toInt()
                val written = output.write(
                    silence,
                    0,
                    count,
                    AudioTrack.WRITE_BLOCKING,
                )
                if (written <= 0) return
                left -= written
                framesWritten += written
            }
        }

        suspend fun finish(gen: Long) {
            val output = track ?: return
            if (gen == ttsGeneration) {
                awaitPlaybackDrain(
                    track = output,
                    framesWritten = framesWritten,
                    gen = gen,
                    extraMs = 2_000,
                )
            }
        }

        fun close() {
            val output = track
            track = null
            if (neuralTrack === output) neuralTrack = null
            output?.let {
                runCatching { output.stop() }
                runCatching { output.release() }
            }
        }

        private fun ensureTrack(rate: Int): AudioTrack {
            track?.let { return it }
            check(rate > 0)
            sampleRate = rate
            val minBuffer = AudioTrack.getMinBufferSize(
                rate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_FLOAT,
            ).coerceAtLeast(4096)
            return AudioTrack(
                AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .build(),
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setSampleRate(rate)
                    .build(),
                TtsStreamPolicy.trackBufferBytes(minBuffer, rate),
                AudioTrack.MODE_STREAM,
                AudioManager.AUDIO_SESSION_ID_GENERATE,
            ).also {
                it.setVolume(_volume.value)
                it.play()
                track = it
                neuralTrack = it
            }
        }
    }

    private fun tryEngines(engines: List<String>, ctxs: List<Context>, eIdx: Int, cIdx: Int, gen: Long) {
        if (gen != ttsGeneration) { _playing.value = false; _loading.value = false; return }
        if (cIdx >= ctxs.size) {
            android.util.Log.w("TtsController", "没有可用的系统朗读引擎")
            _playing.value = false
            _loading.value = false
            return
        }
        if (eIdx >= engines.size) {
            tryEngines(engines, ctxs, 0, cIdx + 1, gen)
            return
        }
        val pkg = engines[eIdx]
        localTts = TextToSpeech(ctxs[cIdx], { status ->
            if (status != TextToSpeech.SUCCESS) {
                localTts?.shutdown()
                localTts = null
                tryEngines(engines, ctxs, eIdx + 1, cIdx, gen)
                return@TextToSpeech
            }
            if (gen != ttsGeneration) { _playing.value = false; _loading.value = false; return@TextToSpeech }
            val tts = localTts ?: return@TextToSpeech
            tts.setSpeechRate(_rate.value)
            tts.setPitch(_pitch.value)
            val total = chunks.size
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    _loading.value = false
                    utteranceId?.substringAfterLast('_')?.toIntOrNull()?.let {
                        if (gen == ttsGeneration) { chunkIndex = it; onChunkStart(it, gen) }
                    }
                }
                override fun onDone(utteranceId: String?) {
                    val idx = utteranceId?.substringAfterLast('_')?.toIntOrNull() ?: return
                    if (gen == ttsGeneration && idx >= total - 1) onSessionDone(gen)
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) { _playing.value = false; _loading.value = false }
            })
            try {
                val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, _volume.value) }
                var result = TextToSpeech.SUCCESS
                val list = chunks
                for (i in chunkIndex until list.size) {
                    val r = tts.speak(list[i], if (i == chunkIndex) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, params, "tts_${gen}_$i")
                    if (r == TextToSpeech.ERROR && i == chunkIndex) result = r
                }
                if (result == TextToSpeech.ERROR) {
                    _playing.value = false
                    _loading.value = false
                }
            } catch (e: Exception) {
                android.util.Log.e("TtsController", "TTS speak error: ${e.message}")
                _playing.value = false
                _loading.value = false
            }
        }, pkg.ifEmpty { null })
    }

    /** 按句子切成小段（每段不超过系统上限），这样可以暂停后从当前一段接着读 */
    private fun splitChunks(text: String): List<String> {
        val selected = neuralPrefs.selected.value
        val groupedOffline = neuralPrefs.enabled.value &&
            (selected == OfflineTtsModel.MELO || selected == OfflineTtsModel.KOKORO)
        val max = if (neuralPrefs.enabled.value && selected.isQwenTts()) {
            // Qwen 每块单独自回归生成：控制在十几秒内，首块更快出声，
            // 后续由 4 路并发提前准备。
            160
        } else if (groupedOffline) {
            // Melo/Kokoro 每调用一次都有固定等待。把几个自然句合成一个
            // 80～320 字的生成块，可显著减少句与句之间的空白，同时控制首块延迟。
            320
        } else {
            TextToSpeech.getMaxSpeechInputLength().coerceIn(200, 3800).coerceAtMost(600)
        }
        return TtsChunks.split(
            text = text,
            max = max,
            minSentenceChars = if (groupedOffline) 80 else 20,
        )
    }
}

private fun OfflineTtsModel.isQwenTts(): Boolean =
    this == OfflineTtsModel.QWEN3_06B_Q8 ||
        this == OfflineTtsModel.QWEN3_17B_Q4

/** 朗读分段（纯 Kotlin，可单元测试）：按句末标点切，过长的句子再按长度切 */
object TtsChunks {
    fun split(text: String, max: Int, minSentenceChars: Int = 20): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        val sentenceThreshold = minSentenceChars.coerceIn(1, max)
        fun flush() { val t = sb.toString().trim(); if (t.isNotEmpty()) out += t; sb.setLength(0) }
        for (c in text) {
            sb.append(c)
            if (c in "。！？!?；;\n" || (c == '.' && sb.length > 1)) {
                if (sb.length >= sentenceThreshold || c == '\n') flush()
            }
            if (sb.length >= max) flush()
        }
        flush()
        return out
    }

    /** 每一句在原文里的起点：按顺序往后找（句子被去掉首尾空白，所以用查找而不是累加长度） */
    fun offsets(text: String, chunks: List<String>): IntArray {
        val out = IntArray(chunks.size)
        var cursor = 0
        for ((i, c) in chunks.withIndex()) {
            val at = if (c.isEmpty()) -1 else text.indexOf(c, cursor)
            if (at >= 0) { out[i] = at; cursor = at + c.length } else out[i] = cursor.coerceAtMost(text.length)
        }
        return out
    }

    /** [offset] 前面最多 [n] 个字（原样截取，Readium 用它区分同一句在章里出现多次的情况） */
    fun contextBefore(text: String, offset: Int, n: Int): String {
        val end = offset.coerceIn(0, text.length)
        return text.substring((end - n).coerceAtLeast(0), end)
    }
}
