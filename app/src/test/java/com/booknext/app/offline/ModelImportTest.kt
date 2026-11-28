package com.booknext.app.offline

import com.booknext.app.localai.LocalModels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** 「自己下载模型、放进文件夹」导入（第 3 轮第 8 项，离线翻译和本机 AI 共用）：认文件、改名识别、格式、校验 */
class ModelImportTest {
    private val gguf = OfflineModels.ALL
    private val lite = LocalModels.ALL

    // ── 文件名 + 大小 ──
    @Test fun exactNameAndSize() {
        val m = OfflineModels.ACCURATE
        val r = ModelImport.match(m.fileName, m.sizeBytes, gguf, ModelFormat.GGUF)
        assertTrue(r is FileMatch.Exact)
        assertEquals(m.id, (r as FileMatch.Exact).model.id)
    }

    @Test fun nameIsCaseInsensitive() {
        val m = LocalModels.E4B
        val r = ModelImport.match(m.fileName.uppercase().replace(".LITERTLM", ".litertlm"), m.sizeBytes, lite, ModelFormat.LITERTLM)
        assertTrue(r is FileMatch.Exact)
    }

    @Test fun renamedFileRecognizedBySize() {
        val m = LocalModels.E2B
        val r = ModelImport.match("我下的模型(1).litertlm", m.sizeBytes, lite, ModelFormat.LITERTLM)
        assertTrue(r is FileMatch.Renamed)
        assertEquals(m.id, (r as FileMatch.Renamed).model.id)
    }

    @Test fun wrongFormatRejected() {
        // 离线翻译里放了本机 AI 的文件、或者本机 AI 里放了 .gguf：都不认
        assertTrue(ModelImport.match(LocalModels.E4B.fileName, LocalModels.E4B.sizeBytes, gguf, ModelFormat.GGUF) is FileMatch.WrongFormat)
        assertTrue(ModelImport.match(OfflineModels.STANDARD.fileName, OfflineModels.STANDARD.sizeBytes, lite, ModelFormat.LITERTLM) is FileMatch.WrongFormat)
        assertTrue(ModelImport.match("gemma-4-E4B-it.litertlm.part", LocalModels.E4B.sizeBytes, lite, ModelFormat.LITERTLM) is FileMatch.WrongFormat)
    }

    @Test fun localAiImporterAcceptsGemmaAndQwenButKeepsBackendSeparated() {
        val formats = setOf(ModelFormat.LITERTLM, ModelFormat.GGUF)
        assertTrue(ModelImport.match(LocalModels.E4B.fileName, LocalModels.E4B.sizeBytes, LocalModels.ALL, formats) is FileMatch.Exact)
        assertTrue(ModelImport.match(LocalModels.QWEN4.fileName, LocalModels.QWEN4.sizeBytes, LocalModels.ALL, formats) is FileMatch.Exact)
        assertTrue(ModelImport.match("renamed.gguf", LocalModels.QWEN4.sizeBytes, LocalModels.ALL, formats) is FileMatch.Renamed)
        assertTrue(ModelImport.match("qwen.wrong", LocalModels.QWEN4.sizeBytes, LocalModels.ALL, formats) is FileMatch.WrongFormat)
    }

    @Test fun rightNameWrongSizeIsIncomplete() {
        val m = OfflineModels.STANDARD
        val r = ModelImport.match(m.fileName, m.sizeBytes - 1024, gguf, ModelFormat.GGUF)
        assertTrue(r is FileMatch.Unknown)
        assertTrue((r as FileMatch.Unknown).reason.contains("大小不对"))
    }

    @Test fun unknownSizeNotUsed() {
        val r = ModelImport.match("random.gguf", 123_456L, gguf, ModelFormat.GGUF)
        assertTrue(r is FileMatch.Unknown)
        assertTrue((r as FileMatch.Unknown).reason.contains("对不上"))
    }

    @Test fun emptyOrNegativeSize() {
        assertTrue(ModelImport.match("x.litertlm", -1, lite, ModelFormat.LITERTLM) is FileMatch.Unknown)
        assertTrue(ModelImport.match("x.litertlm", 0, lite, ModelFormat.LITERTLM) is FileMatch.Unknown)
    }

    @Test fun scanSkipsOtherFormatsAndSortsKnownFirst() {
        val e4b = LocalModels.E4B
        val files = listOf(
            FoundFile("readme.txt", 100, "u1"),
            FoundFile("zzz.litertlm", 5, "u2"),
            FoundFile("renamed.litertlm", LocalModels.E2B.sizeBytes, "u3"),
            FoundFile(e4b.fileName, e4b.sizeBytes, "u4"),
            FoundFile("Hy-MT3-1.8B-Q8_0.gguf", OfflineModels.ACCURATE.sizeBytes, "u5"),
        )
        val rows = ModelImport.scan(files, lite, ModelFormat.LITERTLM)
        assertEquals(listOf("u4", "u3", "u2"), rows.map { it.first.uri })
        assertTrue(rows[0].second is FileMatch.Exact)
        assertTrue(rows[1].second is FileMatch.Renamed)
        assertTrue(rows[2].second is FileMatch.Unknown)
    }

    // ── 校验 ──
    @Test fun verifyOk() {
        val m = OfflineModels.ACCURATE
        assertNull(ModelImport.verify(m.sizeBytes, m.sha256.uppercase(), m))
    }

    @Test fun verifySizeMismatch() {
        val m = LocalModels.E4B
        val msg = ModelImport.verify(m.sizeBytes - 1, m.sha256, m)
        assertNotNull(msg)
        assertTrue(msg!!.contains("文件不完整或版本不同"))
    }

    @Test fun verifyShaMismatchNotUsed() {
        val m = LocalModels.E2B
        val msg = ModelImport.verify(m.sizeBytes, "0".repeat(64), m)
        assertNotNull(msg)
        assertTrue(msg!!.contains("文件不完整或版本不同"))
        assertTrue(msg.contains("没有使用"))
    }

    @Test fun renamedFileAcceptedWhenShaMatches() {
        val m = LocalModels.E4B
        val r = ModelImport.match("gemma4.litertlm", m.sizeBytes, lite, ModelFormat.LITERTLM)
        assertTrue(r is FileMatch.Renamed)
        assertNull(ModelImport.verify(m.sizeBytes, m.sha256, (r as FileMatch.Renamed).model))
    }

    @Test fun copyAndHashKnownValue() {
        val out = ByteArrayOutputStream()
        val seen = ArrayList<Long>()
        val (n, sha) = ModelImport.copyAndHash(ByteArrayInputStream("abc".toByteArray()), out, onProgress = { seen.add(it) })
        assertEquals(3L, n)
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", sha)
        assertEquals("abc", out.toString())
        assertEquals(3L, seen.last())
    }

    @Test fun hashOnlyEmptyInput() {
        val (n, sha) = ModelImport.copyAndHash(ByteArrayInputStream(ByteArray(0)), null)
        assertEquals(0L, n)
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", sha)
    }

    @Test(expected = InterruptedException::class)
    fun cancelStopsCopy() {
        ModelImport.copyAndHash(ByteArrayInputStream(ByteArray(10)), null, isActive = { false })
    }

    // ── 清单本身（说明页和改名识别都依赖它） ──
    @Test fun catalogsWellFormed() {
        for ((list, fmt) in listOf(gguf to ModelFormat.GGUF, lite to null)) {
            assertEquals("每个清单的大小都不重复（改名识别靠它）", list.size, list.map { it.sizeBytes }.toSet().size)
            assertEquals(1, list.count { it.recommended })
            list.forEach { m ->
                if (fmt != null) assertEquals(fmt, m.format)
                assertTrue(m.fileName.endsWith(m.format.ext))
                assertTrue(m.sha256.matches(Regex("[0-9a-f]{64}")))
                assertTrue(m.pages.any { it.url.startsWith("https://modelscope.cn/models/") })
                assertTrue(m.pages.any { it.url.startsWith("https://huggingface.co/") })
                assertTrue(m.sources.first().url.contains("modelscope.cn"))   // 先魔搭，失败换 HF
                assertTrue(m.sources.all { it.url.endsWith(m.fileName) })
            }
        }
    }

    @Test fun folderIsPublicDownload() {
        assertEquals("Download/BookNext/models", ModelImport.FOLDER)
        assertFalse(ModelImport.FOLDER.contains("Android/data"))
    }

    @Test fun exactBytesFormatting() {
        assertEquals("3,659,530,240 字节", ModelSizes.exactBytes(3_659_530_240L))
    }
}
