package com.booknext.app.util

import java.io.ByteArrayOutputStream

/**
 * MOBI HUFF/CDIC（压缩类型 17480）解压器。
 *
 * HUFF 记录保存码长与码值表，后续 CDIC 记录保存按索引排列的短语。
 * 短语可以再次引用字典中的其他短语，因此解码时递归展开并缓存结果。
 */
internal class MobiHuffCdicReader(records: List<ByteArray>) {
    private data class CodeEntry(
        val codeLength: Int,
        val terminal: Boolean,
        val maxCode: Long,
    )

    private data class Phrase(
        var bytes: ByteArray,
        var expanded: Boolean,
    )

    private val dict1 = arrayOfNulls<CodeEntry>(256)
    private val minCode = LongArray(33)
    private val maxCode = LongArray(33)
    private val dictionary = ArrayList<Phrase>()

    init {
        if (records.size < 2) {
            throw MobiException("HUFF/CDIC 压缩缺少词典记录")
        }
        loadHuff(records[0])
        records.drop(1).forEach(::loadCdic)
        if (dictionary.isEmpty()) {
            throw MobiException("HUFF/CDIC 词典为空，无法解压正文")
        }
    }

    fun unpack(record: ByteArray): ByteArray = unpackRecord(record, depth = 0)

    private fun loadHuff(huff: ByteArray) {
        if (
            huff.size < 24 ||
            !matchesPrefix(huff, 0, "HUFF") ||
            be32(huff, 4, "HUFF") != 0x18L
        ) {
            throw MobiException("MOBI 的 HUFF 词典头损坏")
        }
        val off1 = checkedOffset(be32(huff, 8, "HUFF"), huff.size, "HUFF 码表偏移")
        val off2 = checkedOffset(be32(huff, 12, "HUFF"), huff.size, "HUFF 长度表偏移")
        if (off1 + 1024 > huff.size || off2 + 256 > huff.size) {
            throw MobiException("MOBI 的 HUFF 码表不完整")
        }

        for (i in 0 until 256) {
            val value = be32(huff, off1 + i * 4, "HUFF 码表")
            val codeLength = (value and 0x1F).toInt()
            val terminal = value and 0x80 != 0L
            if (codeLength !in 1..32 || (codeLength <= 8 && !terminal)) {
                throw MobiException("MOBI 的 HUFF 码表包含无效码长")
            }
            val rawMax = value ushr 8
            val entryMax = ((rawMax + 1L) shl (32 - codeLength)) - 1L
            dict1[i] = CodeEntry(codeLength, terminal, entryMax)
        }

        for (length in 1..32) {
            val table = off2 + (length - 1) * 8
            val rawMin = be32(huff, table, "HUFF 最小码表")
            val rawMax = be32(huff, table + 4, "HUFF 最大码表")
            minCode[length] = rawMin shl (32 - length)
            maxCode[length] = ((rawMax + 1L) shl (32 - length)) - 1L
        }
    }

    private fun loadCdic(cdic: ByteArray) {
        if (
            cdic.size < 16 ||
            !matchesPrefix(cdic, 0, "CDIC") ||
            be32(cdic, 4, "CDIC") != 0x10L
        ) {
            throw MobiException("MOBI 的 CDIC 词典头损坏")
        }
        val phraseCount = be32(cdic, 8, "CDIC")
        val bits = be32(cdic, 12, "CDIC")
        if (bits !in 0..16) {
            throw MobiException("MOBI 的 CDIC 词典位数无效")
        }
        val capacity = 1 shl bits.toInt()
        val remaining = phraseCount - dictionary.size
        val count = if (remaining <= 0) {
            0
        } else {
            minOf(capacity.toLong(), remaining).toInt()
        }
        if (16 + count * 2 > cdic.size) {
            throw MobiException("MOBI 的 CDIC 偏移表不完整")
        }
        for (i in 0 until count) {
            val relative = be16(cdic, 16 + i * 2, "CDIC")
            val entryOffset = checkedOffset(16L + relative, cdic.size, "CDIC 短语偏移")
            if (entryOffset + 2 > cdic.size) {
                throw MobiException("MOBI 的 CDIC 短语头不完整")
            }
            val packedLength = be16(cdic, entryOffset, "CDIC")
            val length = packedLength and 0x7FFF
            val start = entryOffset + 2
            if (start + length > cdic.size) {
                throw MobiException("MOBI 的 CDIC 短语数据不完整")
            }
            dictionary += Phrase(
                bytes = cdic.copyOfRange(start, start + length),
                expanded = packedLength and 0x8000 != 0,
            )
        }
    }

    private fun unpackRecord(data: ByteArray, depth: Int): ByteArray {
        if (depth > MAX_PHRASE_DEPTH) {
            throw MobiException("HUFF/CDIC 词典存在循环引用")
        }
        if (data.isEmpty()) return ByteArray(0)
        val padded = data.copyOf(data.size + 16)
        var bitsLeft = data.size.toLong() * 8L
        var pos = 0
        var x = readU64(padded, pos)
        var availableBits = 32
        val out = ByteArrayOutputStream(maxOf(256, data.size * 3))

        while (true) {
            if (availableBits <= 0) {
                pos += 4
                x = readU64(padded, pos)
                availableBits += 32
            }
            val code = (x ushr availableBits) and MASK_32
            val prefix = ((code ushr 24) and 0xFF).toInt()
            val entry = dict1[prefix]
                ?: throw MobiException("MOBI 的 HUFF 码表缺少入口")
            var codeLength = entry.codeLength
            var maximum = entry.maxCode
            if (!entry.terminal) {
                while (codeLength <= 32 && code < minCode[codeLength]) {
                    codeLength++
                }
                if (codeLength > 32) {
                    throw MobiException("MOBI 的 HUFF 编码超出码表")
                }
                maximum = maxCode[codeLength]
            }
            if (codeLength !in 1..32) {
                throw MobiException("MOBI 的 HUFF 编码长度无效")
            }
            availableBits -= codeLength
            bitsLeft -= codeLength
            if (bitsLeft < 0) break

            val index = (maximum - code) ushr (32 - codeLength)
            if (index < 0 || index >= dictionary.size) {
                throw MobiException("MOBI 的 HUFF 编码引用了不存在的词典短语")
            }
            val phrase = dictionary[index.toInt()]
            out.write(expandPhrase(phrase, depth + 1))
        }
        return out.toByteArray()
    }

    private fun expandPhrase(phrase: Phrase, depth: Int): ByteArray {
        if (phrase.expanded) return phrase.bytes
        val expanded = unpackRecord(phrase.bytes, depth)
        phrase.bytes = expanded
        phrase.expanded = true
        return expanded
    }

    private fun readU64(bytes: ByteArray, offset: Int): Long {
        var value = 0L
        repeat(8) { index ->
            val position = offset + index
            val byte = if (position in bytes.indices) bytes[position].toLong() and 0xFF else 0L
            value = (value shl 8) or byte
        }
        return value
    }

    private fun checkedOffset(value: Long, size: Int, label: String): Int {
        if (value < 0 || value > Int.MAX_VALUE || value > size.toLong()) {
            throw MobiException("MOBI 的 $label 超出文件范围")
        }
        return value.toInt()
    }

    private fun be16(bytes: ByteArray, offset: Int, label: String): Int {
        if (offset < 0 || offset + 2 > bytes.size) {
            throw MobiException("MOBI 的 $label 数据不完整")
        }
        return ((bytes[offset].toInt() and 0xFF) shl 8) or
            (bytes[offset + 1].toInt() and 0xFF)
    }

    private fun be32(bytes: ByteArray, offset: Int, label: String): Long {
        if (offset < 0 || offset + 4 > bytes.size) {
            throw MobiException("MOBI 的 $label 数据不完整")
        }
        return ((bytes[offset].toLong() and 0xFF) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 8) or
            (bytes[offset + 3].toLong() and 0xFF)
    }

    private fun matchesPrefix(bytes: ByteArray, offset: Int, text: String): Boolean {
        if (offset < 0 || offset + text.length > bytes.size) return false
        return text.indices.all { index ->
            bytes[offset + index].toInt() and 0xFF == text[index].code
        }
    }

    private companion object {
        const val MASK_32 = 0xFFFF_FFFFL
        const val MAX_PHRASE_DEPTH = 32
    }
}
