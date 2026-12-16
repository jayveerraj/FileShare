package com.jayveerraj.fileshare.net

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Just enough ASN.1 DER encoding to build a self-signed X.509 certificate. */
internal object Der {
    fun sequence(vararg parts: ByteArray) = tlv(0x30, concat(parts))

    fun set(vararg parts: ByteArray) = tlv(0x31, concat(parts))

    fun integer(value: BigInteger) = tlv(0x02, value.toByteArray())

    fun nul() = byteArrayOf(0x05, 0x00)

    fun utf8(value: String) = tlv(0x0C, value.toByteArray(Charsets.UTF_8))

    fun octetString(value: ByteArray) = tlv(0x04, value)

    fun bitString(value: ByteArray) = tlv(0x03, byteArrayOf(0) + value)

    /** UTCTime, only valid for the years 1950–2049. */
    fun utcTime(date: Date): ByteArray {
        val format = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US)
        format.timeZone = TimeZone.getTimeZone("UTC")
        return tlv(0x17, format.format(date).toByteArray(Charsets.US_ASCII))
    }

    /** A context-specific, constructed, explicitly tagged value such as `[0] { ... }`. */
    fun explicit(tagNumber: Int, content: ByteArray) = tlv(0xA0 or tagNumber, content)

    fun oid(dotted: String): ByteArray {
        val arcs = dotted.split('.').map { it.toLong() }
        val out = ByteArrayOutputStream()
        out.write((arcs[0] * 40 + arcs[1]).toInt())
        for (arc in arcs.drop(2)) {
            val groups = ArrayList<Int>()
            var rest = arc
            do {
                groups.add(0, (rest and 0x7F).toInt())
                rest = rest ushr 7
            } while (rest > 0)
            groups.forEachIndexed { i, group -> out.write(if (i < groups.size - 1) group or 0x80 else group) }
        }
        return tlv(0x06, out.toByteArray())
    }

    fun tlv(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(content.size + 6)
        out.write(tag)
        if (content.size < 0x80) {
            out.write(content.size)
        } else {
            val length = BigInteger.valueOf(content.size.toLong()).toByteArray().dropWhile { it == 0.toByte() }
            out.write(0x80 or length.size)
            out.write(length.toByteArray())
        }
        out.write(content)
        return out.toByteArray()
    }

    private fun concat(parts: Array<out ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        parts.forEach { out.write(it) }
        return out.toByteArray()
    }
}
