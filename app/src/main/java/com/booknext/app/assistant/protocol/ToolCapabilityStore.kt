package com.booknext.app.assistant.protocol

import android.content.Context
import com.booknext.app.ai.MiniJson
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

enum class ToolCapabilityState {
    SUPPORTED,
    UNSUPPORTED,
    UNKNOWN,
}

internal interface ToolCapabilityStorage {
    fun read(key: String): String?
    fun write(key: String, value: String)
    fun remove(key: String)
}

private class SharedPreferencesToolCapabilityStorage(
    context: Context,
) : ToolCapabilityStorage {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override fun read(key: String): String? = prefs.getString(key, null)

    override fun write(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }

    private companion object {
        const val PREFS = "assistant_tool_capabilities"
    }
}

/**
 * Small, non-Room cache for native tool-calling support.
 *
 * Capability is scoped to provider + base URL + model + protocol version. Network
 * failures never become a negative cache entry; only an explicit unsupported
 * response is cached as [ToolCapabilityState.UNSUPPORTED].
 */
@Singleton
class ToolCapabilityStore internal constructor(
    private val storage: ToolCapabilityStorage,
    private val clock: () -> Long,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        SharedPreferencesToolCapabilityStorage(context),
        System::currentTimeMillis,
    )

    fun state(targetKey: String?): ToolCapabilityState {
        if (targetKey.isNullOrBlank()) return ToolCapabilityState.UNKNOWN
        val key = preferenceKey(targetKey)
        val root = MiniJson.obj(MiniJson.parseOrNull(storage.read(key) ?: return ToolCapabilityState.UNKNOWN))
            ?: return ToolCapabilityState.UNKNOWN
        if (MiniJson.str(root["protocolVersion"]) != PROTOCOL_VERSION) {
            storage.remove(key)
            return ToolCapabilityState.UNKNOWN
        }
        val checkedAt = (root["checkedAt"] as? Number)?.toLong() ?: return ToolCapabilityState.UNKNOWN
        if (clock() - checkedAt >= CACHE_TTL_MS) {
            storage.remove(key)
            return ToolCapabilityState.UNKNOWN
        }
        return when (MiniJson.str(root["state"])) {
            ToolCapabilityState.SUPPORTED.name -> ToolCapabilityState.SUPPORTED
            ToolCapabilityState.UNSUPPORTED.name -> ToolCapabilityState.UNSUPPORTED
            else -> ToolCapabilityState.UNKNOWN
        }
    }

    fun markSupported(targetKey: String?) = write(targetKey, ToolCapabilityState.SUPPORTED)

    fun markUnsupported(targetKey: String?) = write(targetKey, ToolCapabilityState.UNSUPPORTED)

    fun markUnknown(targetKey: String?) {
        if (targetKey.isNullOrBlank()) return
        storage.remove(preferenceKey(targetKey))
    }

    private fun write(targetKey: String?, state: ToolCapabilityState) {
        if (targetKey.isNullOrBlank()) return
        val value = MiniJson.write(
            mapOf(
                "protocolVersion" to PROTOCOL_VERSION,
                "state" to state.name,
                "checkedAt" to clock(),
            ),
        )
        storage.write(preferenceKey(targetKey), value)
    }

    private fun preferenceKey(targetKey: String): String =
        "cap." + Base64.getUrlEncoder().withoutPadding().encodeToString(targetKey.toByteArray(Charsets.UTF_8))

    private companion object {
        const val PROTOCOL_VERSION = "native-tools-v1"
        const val CACHE_TTL_MS = 7L * 24 * 60 * 60 * 1000
    }
}
