package com.booknext.app.assistant.proactive

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

@Singleton
class AssistantReminderPreferences @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val prefs = context.getSharedPreferences("assistant_reminders", Context.MODE_PRIVATE)
    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, false))
    val enabled: StateFlow<Boolean> = _enabled

    fun setEnabled(value: Boolean) {
        _enabled.value = value
        prefs.edit().putBoolean(KEY_ENABLED, value).apply()
    }

    fun lastNotifiedInsightId(): String = prefs.getString(KEY_LAST_INSIGHT_ID, "").orEmpty()

    fun lastNotifiedAt(): Long = prefs.getLong(KEY_LAST_NOTIFIED_AT, 0L)

    fun recordNotification(insightId: String, at: Long) {
        prefs.edit()
            .putString(KEY_LAST_INSIGHT_ID, insightId)
            .putLong(KEY_LAST_NOTIFIED_AT, at)
            .apply()
    }

    private companion object {
        const val KEY_ENABLED = "enabled"
        const val KEY_LAST_INSIGHT_ID = "last_insight_id"
        const val KEY_LAST_NOTIFIED_AT = "last_notified_at"
    }
}
