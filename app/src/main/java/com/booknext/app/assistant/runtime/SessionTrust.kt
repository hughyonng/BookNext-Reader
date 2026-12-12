package com.booknext.app.assistant.runtime

import com.booknext.app.ai.access.EgressTier
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class SessionTrustState(
    val containsSensitiveContext: Boolean = false,
    val maxEgressTierUsed: EgressTier = EgressTier.T0,
)

@Singleton
class SessionTrustStore @Inject constructor() {
    private val values = mutableMapOf<String, SessionTrustState>()
    private val _state = MutableStateFlow(values.toMap())
    val state: StateFlow<Map<String, SessionTrustState>> = _state

    fun get(chatId: String): SessionTrustState =
        values[chatId] ?: SessionTrustState()

    fun markEgress(chatId: String, tier: EgressTier) {
        if (chatId.isBlank()) return
        val current = get(chatId)
        if (tier.level <= current.maxEgressTierUsed.level) return
        values[chatId] = current.copy(
            containsSensitiveContext = tier.level >= EgressTier.T2.level,
            maxEgressTierUsed = tier,
        )
        _state.value = values.toMap()
    }

    fun reset(chatId: String) {
        if (values.remove(chatId) != null) _state.value = values.toMap()
    }
}
