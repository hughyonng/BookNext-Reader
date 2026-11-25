package com.booknext.app.ui.reader

import android.content.Context
import android.os.Bundle
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.booknext.app.data.local.prefs.ReaderPrefs
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 朗读：只用手机系统自带的朗读引擎（Android TextToSpeech），不联网。
 * 语速、音调、音量保存在本机，改了之后下一句开始生效。
 */
@Singleton
class TtsController @Inject constructor(
    private val readerPrefs: ReaderPrefs,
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

    private val _rate = MutableStateFlow(1.0f)
    val rate: StateFlow<Float> = _rate
    private val _pitch = MutableStateFlow(1.0f)
    val pitch: StateFlow<Float> = _pitch
    private val _volume = MutableStateFlow(1.0f)
    val volume: StateFlow<Float> = _volume

    private var localTts: TextToSpeech? = null
    private var ttsGeneration = 0L
    private var localTtsEngines: List<String>? = null
    private var activityRef: WeakReference<android.app.Activity>? = null
    private val internalScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun initPrefs() {
        internalScope.launch(Dispatchers.IO) {
            _rate.value = readerPrefs.ttsRate.first()
            _pitch.value = readerPrefs.ttsPitch.first()
            _volume.value = readerPrefs.ttsVolume.first()
        }
    }

    fun setParams(rate: Float, pitch: Float, volume: Float) {
        _rate.value = rate.coerceIn(0.5f, 2.0f)
        _pitch.value = pitch.coerceIn(0.5f, 2.0f)
        _volume.value = volume.coerceIn(0f, 1f)
        localTts?.setSpeechRate(_rate.value)
        localTts?.setPitch(_pitch.value)
        internalScope.launch(Dispatchers.IO) { readerPrefs.saveTtsParams(_rate.value, _pitch.value, _volume.value) }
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

    fun start(text: String) {
        if (text.isBlank()) return
        _fromHere.value = false
        startLocal(splitChunks(text), 0)
    }

    /** 长按菜单「从这里朗读」：从选区所在的句子一直读到本章结尾，可暂停 / 继续 */
    fun startFromHere(text: String) {
        if (text.isBlank()) return
        _fromHere.value = true
        startLocal(splitChunks(text), 0)
    }

    fun pause() {
        if (!_playing.value) return
        ttsGeneration++
        localTts?.stop()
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
        _loading.value = false
        _playing.value = false
        _paused.value = false
        _fromHere.value = false
    }

    fun release() {
        localTts?.shutdown()
        localTts = null
    }

    private fun startLocal(list: List<String>, from: Int) {
        if (list.isEmpty()) return
        chunks = list
        chunkIndex = from
        _paused.value = false
        val gen = ++ttsGeneration
        _playing.value = true
        _loading.value = true
        localTts?.stop()
        localTts?.shutdown()
        localTts = null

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
                    utteranceId?.substringAfterLast('_')?.toIntOrNull()?.let { if (gen == ttsGeneration) chunkIndex = it }
                }
                override fun onDone(utteranceId: String?) {
                    val idx = utteranceId?.substringAfterLast('_')?.toIntOrNull() ?: return
                    if (gen == ttsGeneration && idx >= total - 1) { _playing.value = false; _fromHere.value = false }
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
        val max = TextToSpeech.getMaxSpeechInputLength().coerceIn(200, 3800).coerceAtMost(600)
        return TtsChunks.split(text, max)
    }
}

/** 朗读分段（纯 Kotlin，可单元测试）：按句末标点切，过长的句子再按长度切 */
object TtsChunks {
    fun split(text: String, max: Int): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        fun flush() { val t = sb.toString().trim(); if (t.isNotEmpty()) out += t; sb.setLength(0) }
        for (c in text) {
            sb.append(c)
            if (c in "。！？!?；;\n" || (c == '.' && sb.length > 1)) { if (sb.length >= 20 || c == '\n') flush() }
            if (sb.length >= max) flush()
        }
        flush()
        return out
    }
}
