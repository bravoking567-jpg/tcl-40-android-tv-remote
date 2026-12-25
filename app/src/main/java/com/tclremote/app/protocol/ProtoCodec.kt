package com.tclremote.app.protocol

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Minimal, zero-dependency protobuf wire-format encoder/decoder tailored for
 * the Android TV Remote Protocol v2 (polo.proto and remotemessage.proto).
 */
object ProtoCodec {

    const val WIRE_VARINT = 0
    const val WIRE_FIXED64 = 1
    const val WIRE_LENGTH_DELIMITED = 2
    const val WIRE_START_GROUP = 3
    const val WIRE_END_GROUP = 4
    const val WIRE_FIXED32 = 5

    fun encodeVarint(value: Long, out: OutputStream) {
        var v = value
        while ((v and 0x7FL.inv()) != 0L) {
            out.write(((v.toInt() and 0x7F) or 0x80))
            v = v ushr 7
        }
        out.write(v.toInt() and 0x7F)
    }

    fun writeDelimitedMessage(payload: ByteArray, out: OutputStream) {
        encodeVarint(payload.size.toLong(), out)
        out.write(payload)
        out.flush()
    }

    fun readVarintFromStream(input: InputStream): Long {
        var result = 0L
        var shift = 0
        while (shift < 64) {
            val b = input.read()
            if (b == -1) throw EOFException("Stream ended while reading varint")
            result = result or ((b.toLong() and 0x7FL) shl shift)
            if ((b and 0x80) == 0) return result
            shift += 7
        }
        throw IOException("Malformed varint: exceeded 10 bytes")
    }

    fun readDelimitedMessage(input: InputStream, maxBytes: Int = 1024 * 1024): ByteArray {
        val length = readVarintFromStream(input)
        if (length < 0 || length > maxBytes) {
            throw IOException("Invalid protobuf frame length: $length")
        }
        val size = length.toInt()
        val buf = ByteArray(size)
        var offset = 0
        while (offset < size) {
            val read = input.read(buf, offset, size - offset)
            if (read == -1) throw EOFException("Stream ended mid-frame ($offset/$size)")
            offset += read
        }
        return buf
    }
}

class ProtoWriter {
    private val buf = ByteArrayOutputStream()

    private fun writeTag(fieldNumber: Int, wireType: Int) {
        val tag = (fieldNumber shl 3) or wireType
        ProtoCodec.encodeVarint(tag.toLong(), buf)
    }

    fun writeVarintField(fieldNumber: Int, value: Long) {
        writeTag(fieldNumber, ProtoCodec.WIRE_VARINT)
        ProtoCodec.encodeVarint(value, buf)
    }

    fun writeInt32Field(fieldNumber: Int, value: Int) {
        writeVarintField(fieldNumber, value.toLong())
    }

    fun writeBoolField(fieldNumber: Int, value: Boolean) {
        writeVarintField(fieldNumber, if (value) 1L else 0L)
    }

    fun writeStringField(fieldNumber: Int, value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        writeBytesField(fieldNumber, bytes)
    }

    fun writeBytesField(fieldNumber: Int, value: ByteArray) {
        writeTag(fieldNumber, ProtoCodec.WIRE_LENGTH_DELIMITED)
        ProtoCodec.encodeVarint(value.size.toLong(), buf)
        buf.write(value)
    }

    fun writeMessageField(fieldNumber: Int, block: ProtoWriter.() -> Unit) {
        val sub = ProtoWriter()
        sub.block()
        writeBytesField(fieldNumber, sub.toByteArray())
    }

    fun toByteArray(): ByteArray = buf.toByteArray()
}

data class ProtoField(
    val number: Int,
    val wireType: Int,
    val varint: Long = 0L,
    val bytes: ByteArray = EMPTY_BYTES
) {
    fun asString(): String = bytes.toString(Charsets.UTF_8)
    fun asInt(): Int = varint.toInt()
    fun asBool(): Boolean = varint != 0L
    fun asReader(): ProtoReader = ProtoReader(bytes)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ProtoField) return false
        return number == other.number &&
            wireType == other.wireType &&
            varint == other.varint &&
            bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = number
        result = 31 * result + wireType
        result = 31 * result + varint.hashCode()
        result = 31 * result + bytes.contentHashCode()
        return result
    }

    companion object {
        private val EMPTY_BYTES = ByteArray(0)
    }
}

class ProtoReader(private val data: ByteArray) {
    private var pos = 0

    private fun readVarint(): Long {
        var result = 0L
        var shift = 0
        while (shift < 64) {
            if (pos >= data.size) throw IOException("Truncated varint in protobuf payload")
            val b = data[pos++].toInt() and 0xFF
            result = result or ((b.toLong() and 0x7FL) shl shift)
            if ((b and 0x80) == 0) return result
            shift += 7
        }
        throw IOException("Malformed varint in protobuf payload")
    }

    fun readFields(): List<ProtoField> {
        val fields = mutableListOf<ProtoField>()
        while (pos < data.size) {
            val tag = readVarint()
            val fieldNumber = (tag ushr 3).toInt()
            val wireType = (tag and 0x07L).toInt()
            if (fieldNumber <= 0) throw IOException("Invalid protobuf field number: $fieldNumber")
            when (wireType) {
                ProtoCodec.WIRE_VARINT -> {
                    fields.add(ProtoField(fieldNumber, wireType, varint = readVarint()))
                }
                ProtoCodec.WIRE_FIXED64 -> {
                    if (pos + 8 > data.size) throw IOException("Truncated fixed64")
                    pos += 8
                }
                ProtoCodec.WIRE_LENGTH_DELIMITED -> {
                    val len = readVarint().toInt()
                    if (len < 0 || pos + len > data.size) throw IOException("Truncated length-delimited field")
                    val slice = data.copyOfRange(pos, pos + len)
                    pos += len
                    fields.add(ProtoField(fieldNumber, wireType, bytes = slice))
                }
                ProtoCodec.WIRE_FIXED32 -> {
                    if (pos + 4 > data.size) throw IOException("Truncated fixed32")
                    pos += 4
                }
                else -> {
                    throw IOException("Unsupported wire type: $wireType")
                }
            }
        }
        return fields
    }

    fun firstField(number: Int): ProtoField? = cachedFields.firstOrNull { it.number == number }

    fun hasField(number: Int): Boolean = cachedFields.any { it.number == number }

    private val cachedFields: List<ProtoField> by lazy { readFields() }
}
