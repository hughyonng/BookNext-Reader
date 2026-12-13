package com.booknext.app.voice

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class OfflineTtsModel(val key: String) {
    MELO("melo"),
    AISHELL3("aishell3"),
    KOKORO("kokoro"),
    QWEN3_06B_Q8("qwen3-06b-q8"),
    QWEN3_17B_Q4("qwen3-17b-q4"),
    ;

    companion object {
        fun fromKey(value: String?): OfflineTtsModel =
            entries.firstOrNull { it.key == value } ?: MELO
    }
}

@Singleton
class MeloTtsPreferences @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val prefs = context.getSharedPreferences("tts_ui", Context.MODE_PRIVATE)
    private val _enabled = MutableStateFlow(prefs.getBoolean("use_neural", false))
    val enabled: StateFlow<Boolean> = _enabled
    private val _selected = MutableStateFlow(
        OfflineTtsModel.fromKey(prefs.getString("offline_tts_model", null)),
    )
    val selected: StateFlow<OfflineTtsModel> = _selected
    private val _speakers = MutableStateFlow(
        OfflineTtsModel.entries.associateWith { model ->
            OfflineTtsVoices.coerce(
                model,
                prefs.getInt("offline_tts_speaker_${model.key}", OfflineTtsVoices.defaults.getValue(model)),
            )
        },
    )
    val speakers: StateFlow<Map<OfflineTtsModel, Int>> = _speakers
    private val _sentencePauseMs = MutableStateFlow(
        prefs.getInt("offline_tts_sentence_pause_ms", 180).coerceIn(0, 1_200),
    )
    val sentencePauseMs: StateFlow<Int> = _sentencePauseMs

    fun setEnabled(value: Boolean) {
        _enabled.value = value
        prefs.edit().putBoolean("use_neural", value).apply()
    }

    fun select(model: OfflineTtsModel) {
        _selected.value = model
        _enabled.value = true
        prefs.edit()
            .putString("offline_tts_model", model.key)
            .putBoolean("use_neural", true)
            .apply()
    }

    fun setSpeaker(model: OfflineTtsModel, speakerId: Int) {
        val valid = OfflineTtsVoices.coerce(model, speakerId)
        _speakers.value = _speakers.value + (model to valid)
        prefs.edit().putInt("offline_tts_speaker_${model.key}", valid).apply()
    }

    fun setSentencePauseMs(value: Int) {
        val valid = value.coerceIn(0, 1_200)
        _sentencePauseMs.value = valid
        prefs.edit().putInt("offline_tts_sentence_pause_ms", valid).apply()
    }
}
