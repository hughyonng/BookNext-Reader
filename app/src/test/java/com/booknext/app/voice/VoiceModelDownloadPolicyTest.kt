package com.booknext.app.voice

import java.io.ByteArrayInputStream
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class VoiceModelDownloadPolicyTest {
    @Test
    fun githubModelsTryProxiesBeforeOrigin() {
        val candidates = modelUrlCandidates(
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/model.tar.bz2",
        )

        assertEquals(3, candidates.size)
        assertEquals(
            "https://gh-proxy.com/https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/model.tar.bz2",
            candidates[0],
        )
        assertEquals(
            "https://ghproxy.net/https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/model.tar.bz2",
            candidates[1],
        )
    }

    @Test
    fun streamingZipformerDoesNotRequireDocumentationFile() {
        val files = VoiceModelSpecs.zipformer.files.map(VoiceModelFile::path)

        assertFalse("README.md is documentation, not a runtime dependency", "README.md" in files)
        assertEquals(
            VoiceModelSpecs.zipformer.files.sumOf(VoiceModelFile::size),
            VoiceModelSpecs.zipformer.totalBytes,
        )
    }

    @Test
    fun kokoroUsesCurrentOfficialArchiveSize() {
        val archive = VoiceModelSpecs.kokoro.files.single()

        assertEquals(147_052_523, archive.size)
        assertEquals(archive.size, VoiceModelSpecs.kokoro.totalBytes)
    }

    @Test
    fun selectedVoiceAndRecognitionModelsRoundTripFromSavedKeys() {
        OfflineTtsModel.entries.forEach { model ->
            assertEquals(model, OfflineTtsModel.fromKey(model.key))
        }
        OfflineAsrModel.entries.forEach { model ->
            assertEquals(model, OfflineAsrModel.fromKey(model.key))
        }
        assertEquals(OfflineTtsModel.MELO, OfflineTtsModel.fromKey("unknown"))
        assertEquals(OfflineAsrModel.SENSEVOICE, OfflineAsrModel.fromKey("unknown"))
        assertEquals(OfflineAsrModel.FIRERED, OfflineAsrModel.fromKey("fire-red"))
    }

    @Test
    fun ttsVoiceCatalogKeepsRequestedSpeakerCounts() {
        assertEquals(1, OfflineTtsVoices.options(OfflineTtsModel.MELO).size)
        assertEquals(174, OfflineTtsVoices.options(OfflineTtsModel.AISHELL3).size)
        assertEquals(103, OfflineTtsVoices.options(OfflineTtsModel.KOKORO).size)
        assertEquals(9, OfflineTtsVoices.options(OfflineTtsModel.QWEN3_06B_Q8).size)
        assertEquals(9, OfflineTtsVoices.options(OfflineTtsModel.QWEN3_17B_Q4).size)
        assertEquals(10, OfflineTtsVoices.coerce(OfflineTtsModel.AISHELL3, 999))
        assertEquals(45, OfflineTtsVoices.coerce(OfflineTtsModel.KOKORO, -1))
    }

    @Test
    fun serverWithoutRangeSupportCanSkipSavedPrefix() {
        val input = ByteArrayInputStream("abcdefgh".toByteArray())

        skipFully(input, 5)

        assertEquals("fgh", input.readBytes().decodeToString())
    }

    @Test(expected = IOException::class)
    fun serverResponseShorterThanSavedPrefixFailsWithoutAcceptingIt() {
        skipFully(ByteArrayInputStream("abc".toByteArray()), 4)
    }

    @Test
    fun fireRedFlagshipUsesVerifiedAedRuntimeFiles() {
        val files = VoiceModelSpecs.fireRedAsr.files
        assertEquals(
            listOf(
                "encoder.int8.onnx",
                "decoder.int8.onnx",
                "tokens.txt",
                "silero_vad.onnx",
            ),
            files.map(VoiceModelFile::path),
        )
        assertEquals(
            VoiceModelSpecs.fireRedAsr.totalBytes,
            files.sumOf(VoiceModelFile::size),
        )
        assertEquals(1_235_301_787, VoiceModelSpecs.fireRedAsr.totalBytes)
    }
}
