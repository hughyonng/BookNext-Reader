package com.booknext.app.voice

data class OfflineTtsVoice(
    val speakerId: Int,
    val label: String,
    val recommended: Boolean = false,
)

object OfflineTtsVoices {
    val defaults: Map<OfflineTtsModel, Int> = mapOf(
        OfflineTtsModel.MELO to 0,
        OfflineTtsModel.AISHELL3 to 10,
        OfflineTtsModel.KOKORO to 45,
        OfflineTtsModel.QWEN3_06B_Q8 to 0,
        OfflineTtsModel.QWEN3_17B_Q4 to 0,
    )

    fun options(model: OfflineTtsModel): List<OfflineTtsVoice> = when (model) {
        OfflineTtsModel.MELO -> listOf(OfflineTtsVoice(0, "默认女声", true))
        OfflineTtsModel.AISHELL3 -> aishellOptions
        OfflineTtsModel.KOKORO -> kokoroOptions
        OfflineTtsModel.QWEN3_06B_Q8,
        OfflineTtsModel.QWEN3_17B_Q4 -> qwenOptions
    }

    fun label(model: OfflineTtsModel, speakerId: Int): String =
        options(model).firstOrNull { it.speakerId == speakerId }?.label
            ?: "${model.displayName()} · 声线 $speakerId"

    fun coerce(model: OfflineTtsModel, speakerId: Int): Int =
        if (options(model).any { it.speakerId == speakerId }) {
            speakerId
        } else {
            defaults.getValue(model)
        }

    private val aishellOptions = buildList {
        val special = mapOf(
            10 to "低沉 10",
            21 to "清晰 21",
            66 to "明亮 66",
            15 to "自然 15",
            88 to "柔和 88",
        )
        repeat(174) { id ->
            add(
                OfflineTtsVoice(
                    speakerId = id,
                    label = special[id] ?: "声线 $id",
                    recommended = id in special,
                ),
            )
        }
    }

    private val kokoroOptions = buildList {
        val special = mapOf(
            45 to "晓贝 · 女声",
            47 to "晓晓 · 温柔女声",
            49 to "云健 · 沉稳男声",
            50 to "云希 · 青年男声",
        )
        repeat(103) { id ->
            add(
                OfflineTtsVoice(
                    speakerId = id,
                    label = special[id] ?: "音色 $id",
                    recommended = id in special,
                ),
            )
        }
    }

    val qwenSpeakerNames = listOf(
        "vivian",
        "serena",
        "uncle_fu",
        "dylan",
        "eric",
        "ryan",
        "aiden",
        "ono_anna",
        "sohee",
    )

    private val qwenOptions = listOf(
        OfflineTtsVoice(0, "Vivian · 明亮女声", true),
        OfflineTtsVoice(1, "Serena · 温柔女声", true),
        OfflineTtsVoice(2, "Uncle Fu · 成熟男声", true),
        OfflineTtsVoice(3, "Dylan · 北京男声", true),
        OfflineTtsVoice(4, "Eric · 四川男声", true),
        OfflineTtsVoice(5, "Ryan · 英文男声"),
        OfflineTtsVoice(6, "Aiden · 英文男声"),
        OfflineTtsVoice(7, "Ono Anna · 日语女声"),
        OfflineTtsVoice(8, "Sohee · 韩语女声"),
    )

    fun qwenSpeakerName(speakerId: Int): String =
        qwenSpeakerNames.getOrElse(speakerId) { qwenSpeakerNames.first() }
}

fun OfflineTtsModel.displayName(): String = when (this) {
    OfflineTtsModel.MELO -> "MeloTTS"
    OfflineTtsModel.AISHELL3 -> "AISHELL-3"
    OfflineTtsModel.KOKORO -> "Kokoro v1.1"
    OfflineTtsModel.QWEN3_06B_Q8 -> "Qwen3-TTS 0.6B Q8"
    OfflineTtsModel.QWEN3_17B_Q4 -> "Qwen3-TTS 1.7B Q4"
}
