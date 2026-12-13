package com.booknext.app.voice

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class OfflineAsrModel(val key: String) {
    SENSEVOICE("sensevoice"),
    ZIPFORMER("zipformer"),
    FIRERED("fire-red"),
    ;

    companion object {
        fun fromKey(value: String?): OfflineAsrModel =
            entries.firstOrNull { it.key == value } ?: SENSEVOICE
    }
}

@Singleton
class OfflineAsrPreferences @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val prefs = context.getSharedPreferences("tts_ui", Context.MODE_PRIVATE)
    private val _selected = MutableStateFlow(
        OfflineAsrModel.fromKey(prefs.getString("offline_asr_model", null)),
    )
    val selected: StateFlow<OfflineAsrModel> = _selected

    fun select(model: OfflineAsrModel) {
        _selected.value = model
        prefs.edit().putString("offline_asr_model", model.key).apply()
    }
}
