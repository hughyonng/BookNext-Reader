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
        startLocal(text)
    }

    fun stop() {
        ttsGeneration++
        localTts?.stop()
        _loading.value = false
        _playing.value = false
    }

    fun release() {
        localTts?.shutdown()
        localTts = null
    }

    private fun startLocal(text: String) {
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
        tryEngines(safeTtsText(text), engines, ctxList, 0, 0, gen)
    }

    private fun tryEngines(safe: String, engines: List<String>, ctxs: List<Context>, eIdx: Int, cIdx: Int, gen: Long) {
        if (gen != ttsGeneration) { _playing.value = false; _loading.value = false; return }
        if (cIdx >= ctxs.size) {
            android.util.Log.w("TtsController", "没有可用的系统朗读引擎")
            _playing.value = false
            _loading.value = false
            return
        }
        if (eIdx >= engines.size) {
            tryEngines(safe, engines, ctxs, 0, cIdx + 1, gen)
            return
        }
        val pkg = engines[eIdx]
        localTts = TextToSpeech(ctxs[cIdx], { status ->
            if (status != TextToSpeech.SUCCESS) {
                localTts?.shutdown()
                localTts = null
                tryEngines(safe, engines, ctxs, eIdx + 1, cIdx, gen)
                return@TextToSpeech
            }
            if (gen != ttsGeneration) { _playing.value = false; _loading.value = false; return@TextToSpeech }
            val tts = localTts ?: return@TextToSpeech
            tts.setSpeechRate(_rate.value)
            tts.setPitch(_pitch.value)
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) { _loading.value = false }
                override fun onDone(utteranceId: String?) { _playing.value = false }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) { _playing.value = false; _loading.value = false }
            })
            try {
                val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, _volume.value) }
                val result = tts.speak(safe, TextToSpeech.QUEUE_FLUSH, params, "tts_${System.currentTimeMillis()}")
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

    private fun safeTtsText(text: String): String {
        val maxLen = TextToSpeech.getMaxSpeechInputLength().coerceAtMost(3800).coerceAtMost(text.length)
        return text.substring(0, maxLen)
    }
}
