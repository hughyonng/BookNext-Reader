package com.booknext.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class MobiHuffCdicTest {
    @Test
    fun unpacksOneBitDictionaryPhrases() {
        val reader = MobiHuffCdicReader(
            listOf(
                buildHuff(
                    dictionary = IntArray(256) { 0x181 },
                    secondTable = LongArray(64),
                ),
                buildCdic(
                    bits = 1,
                    phrases = listOf(
                        0x8000 or 1 to byteArrayOf('B'.code.toByte()),
                        0x8000 or 1 to byteArrayOf('A'.code.toByte()),
                    ),
                ),
            ),
        )

        assertEquals("BABAABAB", String(reader.unpack(byteArrayOf(0xA5.toByte()))))
    }

    @Test
    fun expandsCompressedDictionaryPhrase() {
        val reader = MobiHuffCdicReader(
            listOf(
                buildHuff(
                    dictionary = IntArray(256) { 0x181 },
                    secondTable = LongArray(64),
                ),
                buildCdic(
                    bits = 1,
                    phrases = listOf(
                        1 to byteArrayOf(0x00),
                        0x8000 or 1 to byteArrayOf('Z'.code.toByte()),
                    ),
                ),
            ),
        )

        assertEquals("Z".repeat(15), String(reader.unpack(byteArrayOf(0x80.toByte()))))
    }

    @Test
    fun rejectsDamagedHuffHeaderWithChineseMessage() {
        val failure = runCatching {
            MobiHuffCdicReader(
                listOf(
                    ByteArray(24),
                    buildCdic(1, listOf(0x8000 or 1 to byteArrayOf(0x41))),
                ),
            )
        }.exceptionOrNull()

        assertTrue(failure is MobiException)
        assertTrue(failure!!.message.orEmpty().contains("HUFF"))
    }

    @Test
    fun mobiBookDecompressesHuffCdicTextRecord() {
        val source = "<p>A<p>"
        val alphabet = listOf('<', 'p', '>', 'A')
        val codes = source.map(alphabet::indexOf)
        val bits = buildString {
            codes.forEach { code ->
                repeat(2) { bit ->
                    append((code shr (1 - bit)) and 1)
                }
            }
            while (length % 8 != 0) append('0')
        }
        val compressed = bits.chunked(8).map { group ->
            group.fold(0) { value, bit -> (value shl 1) or (bit - '0') }.toByte()
        }.toByteArray()
        val huff = buildHuff(
            dictionary = IntArray(256) { 0x382 },
            secondTable = LongArray(64),
        )
        val cdic = buildCdic(
            bits = 2,
            phrases = listOf(
                0x8000 or 1 to byteArrayOf(alphabet[3].code.toByte()),
                0x8000 or 1 to byteArrayOf(alphabet[2].code.toByte()),
                0x8000 or 1 to byteArrayOf(alphabet[1].code.toByte()),
                0x8000 or 1 to byteArrayOf(alphabet[0].code.toByte()),
            ),
        )
        val file = buildHuffCdicMobi(source.length, compressed, listOf(huff, cdic))

        assertEquals(source, MobiBook.parse(file).html())
    }

    private fun buildHuff(dictionary: IntArray, secondTable: LongArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("HUFF".toByteArray())
        out.write(u32(0x18))
        val off1 = 24
        val off2 = off1 + 1024
        out.write(u32(off1))
        out.write(u32(off2))
        out.write(ByteArray(8))
        dictionary.forEach { out.write(u32(it)) }
        secondTable.forEach { out.write(u32(it.toInt())) }
        return out.toByteArray()
    }

    private fun buildCdic(bits: Int, phrases: List<Pair<Int, ByteArray>>): ByteArray {
        val tableBytes = phrases.size * 2
        val out = ByteArrayOutputStream()
        out.write("CDIC".toByteArray())
        out.write(u32(0x10))
        out.write(u32(phrases.size))
        out.write(u32(bits))
        var offset = tableBytes
        phrases.forEach { (_, bytes) ->
            out.write(u16(offset))
            offset += 2 + bytes.size
        }
        phrases.forEach { (packedLength, bytes) ->
            out.write(u16(packedLength))
            out.write(bytes)
        }
        return out.toByteArray()
    }

    private fun buildHuffCdicMobi(
        textLength: Int,
        compressed: ByteArray,
        huffRecords: List<ByteArray>,
    ): ByteArray {
        val palm = u16(17480) + u16(0) + u32(textLength) + u16(1) +
            u16(4096) + u16(0) + u16(0)
        val mobi = ByteArray(0xE8)
        fun put(at: Int, bytes: ByteArray) {
            bytes.copyInto(mobi, at - 16)
        }
        put(0x10, "MOBI".toByteArray())
        put(0x14, u32(0xE8))
        put(0x18, u32(2))
        put(0x1C, u32(65001))
        put(0x24, u32(6))
        put(0x6C, u32(-1))
        put(0x70, u32(2))
        put(0x74, u32(huffRecords.size))
        put(0x80, u32(0))
        put(0xF2, u16(0))
        val record0 = palm + mobi
        val records = listOf(record0, compressed) + huffRecords

        val header = ByteArray(78)
        "huffbook".toByteArray().copyInto(header, 0)
        "BOOKMOBI".toByteArray().copyInto(header, 60)
        u16(records.size).copyInto(header, 76)
        val out = ByteArrayOutputStream()
        out.write(header)
        var offset = 78 + records.size * 8 + 2
        records.forEachIndexed { index, record ->
            out.write(u32(offset))
            out.write(u32(index * 2))
            offset += record.size
        }
        out.write(ByteArray(2))
        records.forEach(out::write)
        return out.toByteArray()
    }

    private fun u16(value: Int) = byteArrayOf((value shr 8).toByte(), value.toByte())

    private fun u32(value: Int) = byteArrayOf(
        (value shr 24).toByte(),
        (value shr 16).toByte(),
        (value shr 8).toByte(),
        value.toByte(),
    )
}
