package com.booknext.app.voice

enum class VoiceModelId(val key: String) {
    AISHELL3_TTS("aishell3-tts"),
    KOKORO_TTS("kokoro-v1_1-tts"),
    STREAMING_ZIPFORMER_ASR("streaming-zipformer-asr"),
    FIRERED_ASR("fire-red-asr2-aed-int8"),
    QWEN3_TTS_06B_Q8("qwen3-tts-0.6b-q8"),
    QWEN3_TTS_17B_Q4("qwen3-tts-1.7b-q4"),
}

sealed interface VoiceModelDownloadState {
    data object NotDownloaded : VoiceModelDownloadState
    data class Downloading(val downloaded: Long, val total: Long) : VoiceModelDownloadState
    data object Ready : VoiceModelDownloadState
    data class Failed(val message: String) : VoiceModelDownloadState
}

internal data class VoiceModelFile(
    val path: String,
    val size: Long,
    val url: String,
    val sha256: String? = null,
)

internal data class VoiceModelSpec(
    val id: VoiceModelId,
    val totalBytes: Long,
    val files: List<VoiceModelFile>,
    val archivePath: String? = null,
)

internal object VoiceModelSpecs {
    private const val AISHELL =
        "https://huggingface.co/csukuangfj/vits-zh-aishell3/resolve/main/"
    private const val KOKORO =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/" +
            "kokoro-int8-multi-lang-v1_1.tar.bz2"
    private const val ZIPFORMER =
        "https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-bilingual-zh-en-2023-02-20/resolve/main/"
    private const val QWEN =
        "https://huggingface.co/Serveurperso/Qwen3-TTS-GGUF/resolve/main/"
    private const val FIRERED =
        "https://huggingface.co/csukuangfj2/" +
            "sherpa-onnx-fire-red-asr2-zh_en-int8-2026-02-26/resolve/main/"

    val aishell = VoiceModelSpec(
        id = VoiceModelId.AISHELL3_TTS,
        totalBytes = 42_148_978,
        files = listOf(
            VoiceModelFile(
                "vits-aishell3.int8.onnx",
                39_870_124,
                AISHELL + "vits-aishell3.int8.onnx",
                "5ef667dbbe0795688da93d779828cf38e6ad8ef8e82aa7dc5804873a50556057",
            ),
            VoiceModelFile("lexicon.txt", 2_042_943, AISHELL + "lexicon.txt"),
            VoiceModelFile("tokens.txt", 1_671, AISHELL + "tokens.txt"),
            VoiceModelFile("phone.fst", 88_630, AISHELL + "phone.fst"),
            VoiceModelFile("date.fst", 59_154, AISHELL + "date.fst"),
            VoiceModelFile("number.fst", 64_482, AISHELL + "number.fst"),
            VoiceModelFile("new_heteronym.fst", 21_974, AISHELL + "new_heteronym.fst"),
        ),
    )

    val kokoro = VoiceModelSpec(
        id = VoiceModelId.KOKORO_TTS,
        totalBytes = 147_052_523,
        files = listOf(
            VoiceModelFile(
                "_download.tar.bz2",
                147_052_523,
                KOKORO,
                "259c9c8bc906d6078e4e0570421885dabb68b539c2f970fcbb890a58eeaf3e9c",
            ),
        ),
        archivePath = "_download.tar.bz2",
    )

    val zipformer = VoiceModelSpec(
        id = VoiceModelId.STREAMING_ZIPFORMER_ASR,
        totalBytes = 198_914_647,
        files = listOf(
            VoiceModelFile(
                "encoder.int8.onnx",
                181_895_032,
                ZIPFORMER + "encoder-epoch-99-avg-1.int8.onnx",
                "8fa764187a261844f859d7143ebaa563af5d10adfece4c18a8f414c88cba2a9b",
            ),
            VoiceModelFile(
                "decoder.int8.onnx",
                13_091_040,
                ZIPFORMER + "decoder-epoch-99-avg-1.int8.onnx",
                "1a70c593d71e53f023f5f55b0b4cfff5055abb786ee3992e5f63dc2e273cc4fa",
            ),
            VoiceModelFile(
                "joiner.int8.onnx",
                3_228_404,
                ZIPFORMER + "joiner-epoch-99-avg-1.int8.onnx",
                "1ed689c5ed19dbaa725d9d191bb4822b5f4855a39e1ffd28cbc1f340d25b2ee0",
            ),
            VoiceModelFile(
                "tokens.txt",
                56_317,
                ZIPFORMER + "tokens.txt",
                "a8e0e4ec53810e433789b54a5c0134a7eaa2ffca595a6334d54c00da858841d3",
            ),
            VoiceModelFile(
                "silero_vad.onnx",
                643_854,
                "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx",
                "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6",
            ),
        ),
    )

    val fireRedAsr = VoiceModelSpec(
        id = VoiceModelId.FIRERED_ASR,
        totalBytes = 1_235_301_787,
        files = listOf(
            VoiceModelFile(
                "encoder.int8.onnx",
                817_286_833,
                FIRERED + "encoder.int8.onnx",
                "54048d66b6e8f3c80ea7ce95efe794587b0fd81d7271651d0decd3803852ae82",
            ),
            VoiceModelFile(
                "decoder.int8.onnx",
                417_291_928,
                FIRERED + "decoder.int8.onnx",
                "b840ce7196ae4a14d05ae84bbf56082b6b61ccec5610fda907dddbcea37354ff",
            ),
            VoiceModelFile(
                "tokens.txt",
                79_172,
                FIRERED + "tokens.txt",
                "1bc613de2112d257e61a349c3e72d1b1a9cf19c33d3ca954197ad2171e5ea07b",
            ),
            VoiceModelFile(
                "silero_vad.onnx",
                643_854,
                "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx",
                "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6",
            ),
        ),
    )

    val qwen06bQ8 = VoiceModelSpec(
        id = VoiceModelId.QWEN3_TTS_06B_Q8,
        totalBytes = 1_259_739_168,
        files = listOf(
            VoiceModelFile(
                "qwen-tokenizer-12hz-Q8_0.gguf",
                291_150_624,
                QWEN + "qwen-tokenizer-12hz-Q8_0.gguf",
                "1883beeed99348fc35e23dd225e9082f93f6f8c109330a33d935baa8acdbfd94",
            ),
            VoiceModelFile(
                "qwen-talker-0.6b-customvoice-Q8_0.gguf",
                968_588_544,
                QWEN + "qwen-talker-0.6b-customvoice-Q8_0.gguf",
                "4eb38675c736ed6ac72012846ac8d6ef80e5af8bc05726870f0b3a6569588519",
            ),
        ),
    )

    val qwen17bQ4 = VoiceModelSpec(
        id = VoiceModelId.QWEN3_TTS_17B_Q4,
        totalBytes = 1_473_781_920,
        files = listOf(
            VoiceModelFile(
                "qwen-tokenizer-12hz-Q8_0.gguf",
                291_150_624,
                QWEN + "qwen-tokenizer-12hz-Q8_0.gguf",
                "1883beeed99348fc35e23dd225e9082f93f6f8c109330a33d935baa8acdbfd94",
            ),
            VoiceModelFile(
                "qwen-talker-1.7b-customvoice-Q4_K_M.gguf",
                1_182_631_296,
                QWEN + "qwen-talker-1.7b-customvoice-Q4_K_M.gguf",
                "cc328834a631bc08bf9f43e62fa23f8a1383d9b429864ce6690cfb172077fc4a",
            ),
        ),
    )

    val all = listOf(
        aishell,
        kokoro,
        zipformer,
        fireRedAsr,
        qwen06bQ8,
        qwen17bQ4,
    )
}
