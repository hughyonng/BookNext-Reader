package com.booknext.app.voice

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

@Singleton
class MeloTtsPreferences @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val prefs = context.getSharedPreferences("tts_ui", Context.MODE_PRIVATE)
    private val _enabled = MutableStateFlow(prefs.getBoolean("use_neural", false))
    val enabled: StateFlow<Boolean> = _enabled

    fun setEnabled(value: Boolean) {
        _enabled.value = value
        prefs.edit().putBoolean("use_neural", value).apply()
    }
}
