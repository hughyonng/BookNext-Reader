package com.booknext.app.ui.reader

import android.content.Context
import android.app.ActivityManager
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
import com.booknext.app.voice.QwenPreparedAudioCache
import com.booknext.app.voice.TtsVoicePreviewPlayer
import com.booknext.app.voice.displayName
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.lang.ref.WeakReference
import java.util.TreeMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/** 查词卡片"英/美"双喇叭用的口音选择——音标文字本身只有一套（数据源限制，见离线词典设计说明第八节8.1），这里只是朗读时换一下 TTS locale。 */
enum class TtsAccent { UK, US }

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
    private var sessionBookId: String? = null
    private var sessionScope: TtsScope? = null
    private var sessionNext: (suspend () -> TtsNextChapter?)? = null
    private var sessionStreamingOpening = false
    // Speculation is once per reader and keyed by the exact text, tag and voice.
    private var speculativeOpening: QwenOpeningWarmup? = null
    private var sessionWarmup: QwenOpeningWarmup? = null
    @Volatile private var nextOpening: TtsOpeningPrefetch? = null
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
    val qwenPrepared: StateFlow<Boolean> = neuralPrefs.qwenPrepared
    val neuralState: StateFlow<MeloTtsState> = meloModels.state
    private val preparedAudio = QwenPreparedAudioCache(File(context.cacheDir, "qwen-prepared-audio"))

    private var localTts: TextToSpeech? = null
    private var neuralJob: Job? = null
    private var quickTts: TextToSpeech? = null
    private var previewToken = 0L
    private var resumeAfterPreview = false
    private val neuralTrackLock = Any()
    private var neuralTrack: AudioTrack? = null
    @Volatile private var ttsGeneration = 0L
    private var localTtsEngines: List<String>? = null
    private var activityRef: WeakReference<android.app.Activity>? = null
    private val internalScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /**
     * 独立的一次性朗读通道：查词弹层里点"朗读"读一个单词/几个字，读完即止。
     * 不接触听书那套分句/排队/AudioTrack/进度记录的状态机，两条路互不干扰——
     * 这正是修复"选中单词点朗读却触发整段听书"那个 bug 的做法（见长按菜单改版说明）。
     */
    fun speakOnce(text: String, chineseHint: Boolean, accent: TtsAccent = TtsAccent.US) {
        if (text.isBlank()) return
        val locale = when {
            chineseHint -> java.util.Locale.SIMPLIFIED_CHINESE
            accent == TtsAccent.UK -> java.util.Locale.UK
            else -> java.util.Locale.US
        }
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
        setSentencePauseMs(state.sentencePauseMs)
        neuralPrefs.setQwenPrepared(state.qwenPrepared)
        setNeuralSpeaker(
            state.engine,
            state.speakers[state.engine]
                ?: OfflineTtsVoices.defaults.getValue(state.engine),
        )
    }

    fun setHighlight(on: Boolean) { _highlight.value = on; uiPrefs.edit().putBoolean("highlight", on).apply() }
    fun setFollow(on: Boolean) { _follow.value = on; uiPrefs.edit().putBoolean("follow", on).apply() }

    fun setUseNeural(on: Boolean) {
        val enabled = on && neuralTts.isReady(neuralPrefs.selected.value)
        neuralPrefs.setEnabled(enabled)
        if (!enabled) {
            cancelSpeculativeOpening()
            stopNeural()
        }
    }

    fun selectNeuralModel(model: OfflineTtsModel) {
        if (!neuralTts.isReady(model)) return
        if (neuralPrefs.selected.value != model) {
            cancelSpeculativeOpening()
            stopNeural()
            neuralPrefs.select(model)
        }
    }

    fun setNeuralSpeaker(model: OfflineTtsModel, speakerId: Int) {
        val valid = OfflineTtsVoices.coerce(model, speakerId)
        val previous = neuralPrefs.speakers.value[model] ?: OfflineTtsVoices.defaults.getValue(model)
        if (previous == valid) return
        cancelSpeculativeOpening()
        neuralPrefs.setSpeaker(model, valid)
        // A speaker change is a playback change, not a new book/chapter session.
        // Keep chunks, offsets, reading scope and next-chapter provider intact.
        val activeModel = neuralPrefs.enabled.value && neuralPrefs.selected.value == model
        if (activeModel && (_playing.value || resumeAfterPreview) && chunks.isNotEmpty()) {
            val from = chunkIndex.coerceIn(0, chunks.lastIndex)
            android.util.Log.i("TtsController", "voice switch model=${model.key} old=$previous new=$valid from=$from")
            restartWithSelectedVoice(from)
        }
    }

    private fun restartWithSelectedVoice(from: Int) {
        nextOpening = null // never consume PCM produced by the old speaker
        sessionWarmup?.cancel()
        sessionWarmup = null
        startLocal(chunks, from, forceStreamOpening = true)
    }

    private fun cancelReaderPreview() {
        previewToken++
        resumeAfterPreview = false
        voicePreview.stop()
    }

    fun setSentencePauseMs(value: Int) = neuralPrefs.setSentencePauseMs(value)

    fun previewTtsVoice(model: OfflineTtsModel, speakerId: Int) {
        // Auditioning must not discard the listening position. An explicit
        // selection during the sample can interrupt it and start the new voice.
        if (_playing.value) {
            pause()
            resumeAfterPreview = true
        }
        cancelSpeculativeOpening()
        val token = ++previewToken
        voicePreview.preview(model, speakerId) {
            internalScope.launch {
                if (token == previewToken && resumeAfterPreview && _paused.value && chunks.isNotEmpty()) {
                    restartWithSelectedVoice(chunkIndex.coerceIn(0, chunks.lastIndex))
                }
            }
        }
    }

    fun downloadNeuralVoice() = meloModels.download()

    fun deleteNeuralVoice() {
        stopNeural()
        setUseNeural(false)
        neuralTts.closeAsync()
        meloModels.delete()
    }

    fun refreshNeuralVoice() = meloModels.refresh()

    suspend fun warmListeningPanel(proactive: Boolean = false, weightsOnly: Boolean = false) {
        fun eligible() = neuralPrefs.enabled.value && neuralPrefs.selected.value.isQwenTts() &&
            !_playing.value && !_paused.value
        if (!eligible()) return
        if (proactive) {
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
            val memory = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
            if (!TtsStreamPolicy.qwenCanWarmProactively(memory.totalMem, memory.availMem, memory.lowMemory)) return
            if (activityRef?.get()?.hasWindowFocus() != true) return
        }
        val model = neuralPrefs.selected.value
        val speaker = neuralPrefs.speakers.value[model] ?: OfflineTtsVoices.defaults.getValue(model)
        try {
            neuralTts.warmQwen(speaker, weightsOnly) { eligible() && (!proactive || activityRef?.get()?.hasWindowFocus() == true) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("TtsController", "Qwen reader warmup unavailable", e)
        }
    }

    /** EPUB may supply its exact visible-text opening after layout has settled.
     * Cost is bounded to one ordinary first block, only on an unconstrained
     * foreground device with offline Qwen already enabled. */
    fun prepareVisibleOpening(text: String, tag: String, bookId: String?) {
        if (speculativeOpening != null || !canSpeculateOpening() || bookId == null) return
        val speaker = neuralPrefs.speakers.value[OfflineTtsModel.QWEN3_06B_Q4]
            ?: OfflineTtsVoices.defaults.getValue(OfflineTtsModel.QWEN3_06B_Q4)
        val first = TtsChunks.splitQtts(text, streamOpening = true).firstOrNull() ?: return
        if (first.length !in 1..180) return
        val hint = QwenOpeningWarmup(bookId, tag, speaker, first)
        speculativeOpening = hint
        hint.job = internalScope.launch(Dispatchers.IO) {
            val startedAt = android.os.SystemClock.elapsedRealtime()
            try {
                var samples = 0L
                val streamed = neuralTts.generateQwenOpening(first, speaker, TtsStreamPolicy.QWEN_OPENING_WINDOW_FRAMES) { pcm ->
                    val now = android.os.SystemClock.elapsedRealtime()
                    val withinBudget = now - startedAt <= 40_000L && samples + pcm.size <= 1_440_000L
                    if (!hint.permitUnclaimed { withinBudget && canSpeculateOpening() }) false
                    else {
                        samples += pcm.size
                        hint.packets.trySend(QwenOpeningWarmup.Packet(pcm, now)).isSuccess
                    }
                }
                if (!streamed || samples == 0L) hint.complete(IllegalStateException("No speculative stream"))
                else {
                    hint.complete()
                    android.util.Log.i("TtsController", "Qwen visible opening prepared audioMs=${samples / 24} elapsedMs=${android.os.SystemClock.elapsedRealtime() - startedAt}")
                }
            } catch (e: CancellationException) {
                hint.complete(e)
                throw e
            } catch (e: Exception) {
                hint.complete(e)
                android.util.Log.w("TtsController", "Qwen visible opening unavailable", e)
            }
        }
    }

    private fun canSpeculateOpening(): Boolean {
        if (!neuralPrefs.enabled.value || !neuralPrefs.selected.value.isQwenTts() ||
            neuralPrefs.qwenPrepared.value || _playing.value || _paused.value ||
            activityRef?.get()?.hasWindowFocus() != true || !neuralTts.supportsQwenOpeningStream()) return false
        val power = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager ?: return false
        if (power.isPowerSaveMode ||
            (android.os.Build.VERSION.SDK_INT >= 29 && power.currentThermalStatus >= android.os.PowerManager.THERMAL_STATUS_MODERATE)) return false
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        val memory = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
        return TtsStreamPolicy.qwenCanWarmProactively(memory.totalMem, memory.availMem, memory.lowMemory)
    }

    fun cancelSpeculativeOpening() {
        speculativeOpening?.cancelUnclaimed()
        speculativeOpening = null
    }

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

    fun start(text: String, bookId: String? = null) =
        startSession(text, fromHere = false, scope = null, tag = "", bookId = bookId)

    /** 长按菜单「从这里朗读」：从选区所在的句子一直读到本章结尾，可暂停 / 继续 */
    fun startFromHere(text: String, bookId: String? = null) =
        startSession(text, fromHere = true, scope = null, tag = "", bookId = bookId)

    /**
     * 开始一次朗读。
     * @param scope 这段文字在本章 / 全书里的位置（知道的话，面板里显示本章和全书的进度、预计听完时间）
     * @param tag 发起方标记（EPUB 用「epub:章序号」，读完后据此接着读下一章）
     */
    fun startSession(text: String, fromHere: Boolean, scope: TtsScope?, tag: String, bookId: String? = null,
                     next: (suspend () -> TtsNextChapter?)? = null) {
        if (text.isBlank()) return
        // Natural chapter handoffs retain the exact old split and prefetched PCM.
        val continuation = _finished.value?.session == ttsGeneration && sessionBookId == bookId && sessionTag != tag
        val streamOpening = !continuation && neuralPrefs.enabled.value && neuralPrefs.selected.value.isQwenTts() &&
            !neuralPrefs.qwenPrepared.value && neuralTts.supportsQwenOpeningStream()
        val list = splitChunks(text, streamOpening)
        if (list.isEmpty()) return
        sessionWarmup?.cancel()
        val hint = speculativeOpening
        val speaker = neuralPrefs.speakers.value[OfflineTtsModel.QWEN3_06B_Q4]
            ?: OfflineTtsVoices.defaults.getValue(OfflineTtsModel.QWEN3_06B_Q4)
        sessionWarmup = hint?.takeIf { streamOpening && it.claim(bookId, tag, speaker, list.first()) }
        if (sessionWarmup == null) hint?.cancelUnclaimed()
        speculativeOpening = null
        _fromHere.value = fromHere
        sessionText = text
        sessionTag = tag
        sessionBookId = bookId
        sessionScope = scope
        sessionNext = next
        sessionStreamingOpening = streamOpening
        offsets = TtsChunks.offsets(text, list)
        cjkRatio = TtsEstimate.cjkRatio(text)
        _current.value = null
        startLocal(list, 0)
        updateStats(0)
    }

    fun pause() {
        if (!_playing.value) return
        sessionWarmup?.cancel()
        sessionWarmup = null
        ttsGeneration++
        nextOpening = null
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
        cancelReaderPreview()
        cancelSpeculativeOpening()
        sessionWarmup?.cancel()
        sessionWarmup = null
        ttsGeneration++
        nextOpening = null
        sessionNext = null
        sessionStreamingOpening = false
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


    fun release() {
        stop()
        voicePreview.stop()
        localTts?.shutdown()
        localTts = null
        quickTts?.shutdown()
        quickTts = null
        neuralTts.closeAsync()
    }

    private fun startLocal(list: List<String>, from: Int, forceStreamOpening: Boolean = false) {
        if (list.isEmpty()) return
        cancelReaderPreview()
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
            startNeural(list, from, gen, neuralPrefs.selected.value, forceStreamOpening)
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
        forceStreamOpening: Boolean = false,
    ) {
        stopNeural()
        chunks = list
        chunkIndex = from
        lastStartIdx = -1
        _paused.value = false
        _playing.value = true
        _loading.value = true
        val prepared = neuralPrefs.qwenPrepared.value
        val bookId = sessionBookId
        val tag = sessionTag
        val scope = sessionScope
        val next = sessionNext
        val speakerId = neuralPrefs.speakers.value[model] ?: OfflineTtsVoices.defaults.getValue(model)
        val incoming = nextOpening?.takeIf { it.owner == gen - 1 && _finished.value?.session == it.owner }
        val streamOpening = !prepared && model.isQwenTts() && neuralTts.supportsQwenOpeningStream() &&
            ((sessionStreamingOpening && from == 0) || forceStreamOpening)
        val warmOpening = sessionWarmup.takeIf { streamOpening }
        sessionWarmup = null
        val outgoing = if (model.isQwenTts() && next != null) TtsOpeningPrefetch(gen, bookId, speakerId) else null
        nextOpening = outgoing
        neuralJob = internalScope.launch(Dispatchers.IO) {
            val lanes = 1
            android.util.Log.i(
                "TtsController",
                "startNeural model=${model.key} speaker=$speakerId lanes=$lanes chunks=${list.size} from=$from",
            )
            try {
                if (model.isQwenTts()) {
                    val cacheScope = if (prepared && bookId != null) {
                        QwenPreparedAudioCache.key(
                            "libqtts-pcm-v1", bookId, tag, scope?.toString().orEmpty(), model.key,
                            neuralTts.qwenModelRevision(), speakerId.toString(),
                        )
                    } else {
                        null
                    }
                    playQwenPrefetched(list, from, gen, speakerId, prepared, cacheScope, bookId, tag, incoming, outgoing, next, streamOpening, warmOpening)
                    if (gen == ttsGeneration) onSessionDone(gen)
                    return@launch
                }
                warmOpening?.cancel()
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
            } finally {
                warmOpening?.cancel()
            }
        }.also { job -> job.invokeOnCompletion { warmOpening?.cancel() } }
    }

    private suspend fun playQwenPrefetched(
        list: List<String>,
        from: Int,
        gen: Long,
        speakerId: Int,
        prepared: Boolean,
        cacheScope: String?,
        bookId: String?,
        tag: String,
        incoming: TtsOpeningPrefetch?,
        outgoing: TtsOpeningPrefetch?,
        next: (suspend () -> TtsNextChapter?)?,
        streamOpening: Boolean,
        warmOpening: QwenOpeningWarmup?,
    ) = coroutineScope {
        // One synthesis at a time. A prepared group starts playback only after every segment is ready.
        val queue = Channel<Pair<Int, FloatArray>>(2)
        // Only one bounded-size text block uses native streaming. Keep this queue
        // separate from the two-block lookahead, so native callbacks never block
        // while AudioTrack is draining and normal synthesis remains bounded.
        data class OpeningPacket(val pcm: FloatArray, val readyAt: Long)
        val openingQueue = Channel<OpeningPacket>(Channel.UNLIMITED)
        val openingStarted = CompletableDeferred<Boolean>()
        val sampleRate = 24_000
        val output = NeuralPlaybackSession(shortStartBuffer = true)
        val starts = java.util.concurrent.ConcurrentLinkedQueue<Pair<Int, Long>>()
        val secondReady = CompletableDeferred<Unit>()
        val requestedAt = android.os.SystemClock.elapsedRealtime()
        val producer = launch(Dispatchers.IO) {
            try {
                var chapterSamples = 0L
                val pauseSamples = neuralPrefs.sentencePauseMs.value.toLong() * sampleRate / 1000
                val groupSize = if (prepared) 4 else 1
                val group = ArrayList<Pair<Int, FloatArray>>(groupSize)
                for (idx in from until list.size) {
                    if (gen != ttsGeneration) break
                    val current = { isActive && gen == ttsGeneration }
                    val text = list[idx]
                    val key = cacheScope?.let { QwenPreparedAudioCache.key(it, idx.toString(), text) }
                    val prefetched = incoming?.take(bookId, speakerId, tag, idx, text)
                    if (prefetched != null) android.util.Log.i("TtsController", "Qwen opening hit chunk=$idx")
                    if (idx == from && streamOpening && prefetched == null) {
                        var packets = 0
                        var samples = 0L
                        fun deliver(pcm: FloatArray, readyAt: Long): Boolean {
                            if (!current()) return false
                            packets++
                            samples += pcm.size
                            openingStarted.complete(true)
                            android.util.Log.i("TtsController", "Qwen stream packet=$packets elapsedMs=${(readyAt - requestedAt).coerceAtLeast(0)} samples=${pcm.size} totalMs=${samples * 1000 / sampleRate}")
                            return openingQueue.trySend(OpeningPacket(pcm, readyAt)).isSuccess
                        }
                        var streamed = false
                        if (warmOpening != null) {
                            try {
                                for (packet in warmOpening.packets) {
                                    if (!deliver(packet.pcm, packet.readyAt)) break
                                }
                                streamed = packets > 0
                                if (streamed) android.util.Log.i("TtsController", "Qwen visible opening hit packets=$packets")
                            } catch (e: Exception) {
                                // An unclaimed probe can fail before any PCM. In that
                                // case restart the ordinary opening, never duplicate
                                // partial text that has already been sent to playback.
                                if (packets > 0 || !current()) throw e
                            }
                        }
                        if (!streamed) streamed = neuralTts.generateQwenOpening(text, speakerId, TtsStreamPolicy.QWEN_OPENING_WINDOW_FRAMES) { pcm ->
                            deliver(pcm, android.os.SystemClock.elapsedRealtime())
                        }
                        if (streamed) {
                            chapterSamples += samples + if (idx < list.lastIndex) pauseSamples else 0L
                            openingQueue.close()
                            android.util.Log.i("TtsController", "Qwen stream completed chars=${text.length} packets=$packets audioMs=${samples * 1000 / sampleRate}")
                            continue
                        }
                    }
                    if (idx == from) {
                        openingStarted.complete(false)
                        openingQueue.close()
                    }
                    val audio = prefetched ?: key?.let(preparedAudio::read) ?: synthesizeQwenSegment(
                        idx, text, speakerId, sampleRate, current,
                    )?.also {
                        if (key != null) preparedAudio.write(key, it, current)
                    } ?: break
                    if (!current()) break
                    chapterSamples += audio.size + if (idx < list.lastIndex) pauseSamples else 0L
                    if (idx == from + 1) secondReady.complete(Unit)
                    group.add(idx to audio)
                    if (group.size == groupSize || idx == list.lastIndex) {
                        for (segment in group) queue.send(segment)
                        group.clear()
                    }
                }
                queue.close()
                // The audio consumer is still playing the tail of the current chapter. Use
                // that time for the next opening, without blocking the chapter's completion.
                if (outgoing != null && next != null && _follow.value && gen == ttsGeneration) {
                    try {
                        val chapter = next()
                        if (chapter != null) {
                            val opening = TtsChunks.splitQtts(chapter.text).take(TtsOpeningPrefetch.LIMIT)
                            var msPerChar = 180L
                            for ((idx, text) in opening.withIndex()) {
                                // Optional extra lookahead must not leave native work in flight
                                // when the chapter drains and the next session wants the engine.
                                val remainingMs = (chapterSamples - output.playedFrames()).coerceAtLeast(0L) * 1000 / sampleRate
                                if (idx > 0 && !TtsStreamPolicy.qwenCanPrefetchMore(remainingMs, text.length, msPerChar)) {
                                    android.util.Log.i("TtsController", "Qwen next opening deferred chunk=$idx remainingMs=$remainingMs")
                                    break
                                }
                                val synthStart = android.os.SystemClock.elapsedRealtime()
                                val current = { isActive && gen == ttsGeneration && _follow.value }
                                if (!current()) break
                                val audio = synthesizeQwenSegment(idx, text, speakerId, sampleRate, current) ?: break
                                msPerChar = ((android.os.SystemClock.elapsedRealtime() - synthStart) / text.length.coerceAtLeast(1)).coerceAtLeast(140L)
                                outgoing.put(idx, chapter.tag, text, audio)
                                android.util.Log.i("TtsController", "Qwen next opening ready chunk=$idx tag=${chapter.tag}")
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        android.util.Log.w("TtsController", "Qwen next opening unavailable", e)
                    }
                }
            } catch (e: CancellationException) {
                openingStarted.cancel(e)
                openingQueue.cancel(e)
                queue.cancel(e)
                throw e
            } catch (e: Exception) {
                openingStarted.completeExceptionally(e)
                openingQueue.close(e)
                queue.close(e)
            }
        }
        val progress = launch {
            while (gen == ttsGeneration) {
                val played = output.playedFrames()
                while (gen == ttsGeneration) {
                    val next = starts.peek() ?: break
                    if (played <= next.second) break
                    starts.poll()
                    chunkIndex = next.first
                    onChunkStart(next.first, gen)
                    if (next.first == from) {
                        android.util.Log.i("TtsController",
                            "Qwen firstPlayedMs=${android.os.SystemClock.elapsedRealtime() - requestedAt}")
                    }
                }
                delay(20)
            }
        }
        try {
            if (openingStarted.await()) {
                val pending = ArrayList<FloatArray>()
                var pendingSamples = 0L
                var lastWindowAt = 0L
                var observedWindows = 0
                var targetMs = TtsStreamPolicy.qwenStreamingStartMs(0, 0)
                var started = false
                fun startOpening() {
                    if (started || gen != ttsGeneration) return
                    started = true
                    starts.add(from to output.queuedFrames)
                    _loading.value = false
                    android.util.Log.i("TtsController", "Qwen stream start bufferedMs=${pendingSamples * 1000 / sampleRate} targetMs=$targetMs")
                    for (pcm in pending) output.write(pcm, sampleRate, gen)
                    pending.clear()
                }
                for (packet in openingQueue) {
                    if (gen != ttsGeneration) break
                    val pcm = packet.pcm
                    if (started) {
                        output.write(pcm, sampleRate, gen)
                    } else {
                        if (pending.isEmpty()) {
                            android.util.Log.i("TtsController", "Qwen firstReadyMs=${(packet.readyAt - requestedAt).coerceAtLeast(0)}")
                        }
                        // Tiny join/fade packets are not independent codec windows;
                        // do not let them make measured throughput look artificially fast.
                        val durationMs = pcm.size.toLong() * 1000 / sampleRate
                        if (durationMs >= 400L) {
                            if (lastWindowAt > 0L) {
                                targetMs = TtsStreamPolicy.qwenStreamingStartMs(packet.readyAt - lastWindowAt, durationMs)
                            }
                            lastWindowAt = packet.readyAt
                            observedWindows++
                        }
                        pending += pcm
                        pendingSamples += pcm.size
                        val bufferedMs = pendingSamples * 1000 / sampleRate
                        if (observedWindows >= 2 && bufferedMs >= targetMs) {
                            startOpening()
                        } else {
                            TtsStreamPolicy.qwenNearThresholdHoldMs(observedWindows, bufferedMs, targetMs)?.let { hold ->
                                // Synthesis continues while waiting. Do not wait a whole extra
                                // codec window for a sub-500ms predicted reserve shortfall.
                                delay(hold)
                                startOpening()
                            }
                        }
                    }
                }
                if (!started && pendingSamples > 0) startOpening()
                val pause = neuralPrefs.sentencePauseMs.value
                if (started && from < list.lastIndex && pause > 0) output.writeSilence(sampleRate, pause, gen)
            }
            for ((idx, audio) in queue) {
                if (gen != ttsGeneration) break
                if (idx == from) {
                    android.util.Log.i("TtsController", "Qwen firstReadyMs=${android.os.SystemClock.elapsedRealtime() - requestedAt}")
                    // Short openings need a little more lead if the next block is still being
                    // synthesized. A cached/fast next block releases this wait immediately.
                    val secondChars = list.getOrNull(from + 1)?.length ?: 0
                    val wait = TtsStreamPolicy.qwenOpeningHoldMs(audio.size.toLong() * 1000 / sampleRate, secondChars)
                    if (wait > 0) withTimeoutOrNull(wait) { secondReady.await() }
                }
                val previousEnd = output.queuedFrames
                val played = output.playedFrames()
                android.util.Log.i("TtsController", "Qwen queue chunk=$idx leadMs=${(previousEnd - played).coerceAtLeast(0) * 1000 / sampleRate}")
                starts.add(idx to previousEnd)
                if (idx == from) {
                    _loading.value = false
                }
                output.write(audio, sampleRate, gen)
                val pause = neuralPrefs.sentencePauseMs.value
                if (idx < list.lastIndex && pause > 0) output.writeSilence(sampleRate, pause, gen)
            }
            output.finish(gen)
        } finally {
            warmOpening?.cancel()
            openingQueue.cancel()
            queue.cancel()
            producer.cancel()
            progress.cancel()
            android.util.Log.i("TtsController", "Qwen playback underruns=${output.underruns()}")
            output.close()
        }
    }

    private suspend fun synthesizeQwenSegment(
        index: Int,
        text: String,
        speakerId: Int,
        sampleRate: Int,
        isCurrent: () -> Boolean,
    ): FloatArray? {
        val started = android.os.SystemClock.elapsedRealtime()
        val audio = neuralTts.generateQwen(text, speakerId)
        if (!isCurrent()) return null
        check(audio.isNotEmpty()) { "Qwen3-TTS 未返回音频" }
        android.util.Log.i("TtsController",
            "Qwen synth chunk=$index chars=${text.length} elapsedMs=${android.os.SystemClock.elapsedRealtime() - started} " +
                "audioMs=${audio.size.toLong() * 1000 / sampleRate}")
        return audio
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
        synchronized(neuralTrackLock) {
            neuralTrack?.let { track ->
                runCatching { track.pause() }
                runCatching { track.flush() }
                runCatching { track.stop() }
            }
            neuralTrack = null
        }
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

    private inner class NeuralPlaybackSession(private val shortStartBuffer: Boolean = false) {
        @Volatile private var track: AudioTrack? = null
        private var framesWritten = 0L
        val queuedFrames: Long get() = framesWritten

        fun playedFrames(): Long =
            runCatching { track?.playbackHeadPosition?.toUInt()?.toLong() ?: 0L }.getOrDefault(0L)

        fun underruns(): Int = runCatching { track?.underrunCount ?: -1 }.getOrDefault(-1)
        var sampleRate: Int = 0
            private set

        fun write(samples: FloatArray, rate: Int, gen: Long) {
            val output = ensureTrack(rate, gen) ?: return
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
            val output = ensureTrack(rate, gen) ?: return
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

        fun close() = synchronized(neuralTrackLock) {
            val output = track
            track = null
            if (neuralTrack === output) neuralTrack = null
            output?.let {
                runCatching { output.stop() }
                runCatching { output.release() }
            }
            Unit
        }

        private fun ensureTrack(rate: Int, gen: Long): AudioTrack? = synchronized(neuralTrackLock) {
            if (gen != ttsGeneration) return@synchronized null
            track?.let { return@synchronized it }
            check(rate > 0)
            sampleRate = rate
            val minBuffer = AudioTrack.getMinBufferSize(
                rate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_FLOAT,
            ).coerceAtLeast(4096)
            AudioTrack(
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
                if (shortStartBuffer && android.os.Build.VERSION.SDK_INT >= 31) {
                    // A short opening may contain less PCM than the default four-second threshold.
                    val threshold = (rate * 120 / 1000).coerceIn(1, it.bufferSizeInFrames.coerceAtLeast(1))
                    it.setStartThresholdInFrames(threshold)
                }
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
    private fun splitChunks(text: String, streamOpening: Boolean = false): List<String> {
        val selected = neuralPrefs.selected.value
        val groupedOffline = neuralPrefs.enabled.value &&
            (selected == OfflineTtsModel.MELO || selected == OfflineTtsModel.KOKORO)
        val max = if (neuralPrefs.enabled.value && selected.isQwenTts()) {
            return TtsChunks.splitQtts(text, streamOpening)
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

internal fun OfflineTtsModel.isQwenTts(): Boolean =
    this == OfflineTtsModel.QWEN3_06B_Q4

/** 朗读分段（纯 Kotlin，可单元测试）：按句末标点切，过长的句子再按长度切 */
object TtsChunks {
    internal fun splitQwen(text: String): List<String> =
        split(text, max = 110, minSentenceChars = 64, useQwenRamp = true)

    internal fun splitQtts(text: String, streamOpening: Boolean = false): List<String> {
        val maxBlockChars = 180
        // A true streaming opening can start before the whole block is ready. Keep
        // several sentences in the first inference batch for shared weight reads.
        // The next block grows slowly again, to maintain playback lead.
        val openingLimits = if (streamOpening) intArrayOf(156, 84, 104, 132, 156) else intArrayOf(76, 84, 104, 132, 156)
        val sentences = split(text, max = maxBlockChars, minSentenceChars = 1).toMutableList()
        // A very long opening sentence can dominate the cold-start time. Split only at a
        // real clause boundary; keep an unpunctuated sentence intact rather than cut a word.
        val opening = sentences.firstOrNull()
        if (opening != null && opening.length > openingLimits[0]) {
            val at = (openingLimits[0] - 1 downTo 39).firstOrNull { opening[it] in "，、；：,;:" }
            if (at != null) {
                sentences[0] = opening.substring(0, at + 1)
                sentences.add(1, opening.substring(at + 1))
            }
        }
        val positions = offsets(text, sentences)
        val blocks = mutableListOf<String>()
        var start = 0
        for (index in sentences.indices) {
            val end = positions[index] + sentences[index].length
            val limit = openingLimits.getOrNull(blocks.size) ?: maxBlockChars
            if (index > start && end - positions[start] > limit) {
                val previousEnd = positions[index - 1] + sentences[index - 1].length
                blocks += text.substring(positions[start], previousEnd)
                start = index
            }
            if (index == sentences.lastIndex || (index - start >= 3 && end - positions[start] >= 120)) {
                blocks += text.substring(positions[start], end)
                start = index + 1
            }
        }
        return blocks
    }

    fun split(
        text: String, max: Int, minSentenceChars: Int = 20,
        useQwenRamp: Boolean = false,
    ): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        fun flush() { val t = sb.toString().trim(); if (t.isNotEmpty()) out += t; sb.setLength(0) }
        // A large second segment would take much longer to generate than the opening can play.
        val ramp = if (useQwenRamp) intArrayOf(28, 36, 48, 64, 84) else null
        for (c in text) {
            val limit = ramp?.getOrNull(out.size) ?: max
            val threshold = if (useQwenRamp) minSentenceChars.coerceIn(1, (limit * 3 / 5).coerceAtLeast(1))
                else minSentenceChars.coerceIn(1, limit)
            sb.append(c)
            if (c in "。！？!?；;\n" || (c == '.' && sb.length > 1)) {
                if (sb.length >= threshold || (c == '\n' && !useQwenRamp)) flush()
            }
            if (sb.length >= limit && !c.isHighSurrogate()) flush()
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
