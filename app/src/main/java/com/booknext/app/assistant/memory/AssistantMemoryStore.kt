package com.booknext.app.assistant.memory

import android.content.Context
import com.booknext.app.ai.MiniJson
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

data class AssistantPreference(
    val key: String,
    val value: String,
)

@Singleton
class AssistantMemoryStore @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val prefs = context.getSharedPreferences("assistant_memory", Context.MODE_PRIVATE)

    fun preferences(): List<AssistantPreference> {
        val root = MiniJson.arr(MiniJson.parseOrNull(prefs.getString(KEY, null) ?: return emptyList()))
            ?: return emptyList()
        return root.mapNotNull { value ->
            val map = MiniJson.obj(value) ?: return@mapNotNull null
            val key = MiniJson.str(map["key"]) ?: return@mapNotNull null
            val text = MiniJson.str(map["value"]) ?: return@mapNotNull null
            AssistantPreference(key, text)
        }.filter { it.key in allowedKeys && it.value.isNotBlank() }
    }

    fun promptValues(): Map<String, String> = preferences().associate { it.key to it.value }

    fun current(key: String): String? = preferences().firstOrNull { it.key == key }?.value

    fun set(key: String, value: String) {
        if (key !in allowedKeys || value.isBlank()) return
        val next = preferences().filterNot { it.key == key } + AssistantPreference(key, value.take(200))
        write(next)
    }

    fun remove(key: String) {
        write(preferences().filterNot { it.key == key })
    }

    private fun write(values: List<AssistantPreference>) {
        prefs.edit().putString(
            KEY,
            MiniJson.write(
                values.map { mapOf("key" to it.key, "value" to it.value) },
            ),
        ).apply()
    }

    companion object {
        private const val KEY = "preferences"
        val allowedKeys = linkedSetOf(
            "assistant.answerStyle",
            "assistant.tone",
            "library.organization",
            "reader.theme",
            "reader.fontSize",
        )
    }
}
