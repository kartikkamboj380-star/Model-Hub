package com.modelhub.app.core.gguf

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets

/** Thrown when a GGUF file is malformed, truncated, or uses an unsupported version. */
class GgufParseException(message: String) : Exception(message)

/** GGUF metadata value types (ids are the on-disk enum values). */
enum class GgufValueType(val id: Int) {
    UINT8(0), INT8(1), UINT16(2), INT16(3), UINT32(4), INT32(5),
    FLOAT32(6), BOOL(7), STRING(8), ARRAY(9), UINT64(10), INT64(11), FLOAT64(12);

    companion object {
        fun fromId(id: Int): GgufValueType? = entries.firstOrNull { it.id == id }
    }
}

/**
 * A parsed GGUF metadata value. Scalars keep both long/double representations;
 * strings and arrays keep their payload.
 */
class GgufValue(
    val type: GgufValueType,
    val longValue: Long = 0L,
    val doubleValue: Double = 0.0,
    val boolValue: Boolean = false,
    val stringValue: String? = null,
    /** Element type for ARRAY values. */
    val elementType: GgufValueType? = null,
    val arrayValue: List<GgufValue>? = null,
) {
    fun asLong(): Long = when (type) {
        GgufValueType.UINT64, GgufValueType.INT64, GgufValueType.UINT32, GgufValueType.INT32,
        GgufValueType.UINT16, GgufValueType.INT16, GgufValueType.UINT8, GgufValueType.INT8,
        -> longValue
        GgufValueType.FLOAT32, GgufValueType.FLOAT64 -> doubleValue.toLong()
        GgufValueType.BOOL -> if (boolValue) 1L else 0L
        else -> throw IllegalStateException("value of type $type is not numeric")
    }

    fun asInt(): Int = asLong().toInt()
    fun asFloat(): Float = asDouble().toFloat()
    fun asDouble(): Double = when (type) {
        GgufValueType.FLOAT32, GgufValueType.FLOAT64 -> doubleValue
        else -> longValue.toDouble()
    }
    fun asBoolean(): Boolean = when (type) {
        GgufValueType.BOOL -> boolValue
        else -> longValue != 0L
    }
    fun asString(): String = stringValue ?: throw IllegalStateException("value of type $type is not a string")
    fun asArray(): List<GgufValue> = arrayValue ?: throw IllegalStateException("value of type $type is not an array")

    fun asStringArray(): List<String> = asArray().map { it.asString() }
    fun asIntArray(): IntArray = asArray().map { it.asInt() }.toIntArray()

    override fun toString(): String = when (type) {
        GgufValueType.STRING -> stringValue ?: ""
        GgufValueType.ARRAY -> arrayValue.toString()
        GgufValueType.FLOAT32, GgufValueType.FLOAT64 -> doubleValue.toString()
        GgufValueType.BOOL -> boolValue.toString()
        else -> longValue.toString()
    }
}

/** Convenience accessors over a metadata map. */
object GgufMetadata {
    fun Map<String, GgufValue>.getLong(key: String): Long? = this[key]?.asLong()
    fun Map<String, GgufValue>.getInt(key: String): Int? = this[key]?.asInt()
    fun Map<String, GgufValue>.getFloat(key: String): Float? = this[key]?.asFloat()
    fun Map<String, GgufValue>.getDouble(key: String): Double? = this[key]?.asDouble()
    fun Map<String, GgufValue>.getBool(key: String): Boolean? = this[key]?.asBoolean()
    fun Map<String, GgufValue>.getString(key: String): String? = this[key]?.asString()

    /** GGUF keys are namespaced by architecture: "{arch}.context_length" etc. */
    fun Map<String, GgufValue>.archGetLong(arch: String, suffix: String): Long? = getLong("$arch.$suffix")
    fun Map<String, GgufValue>.archGetInt(arch: String, suffix: String): Int? = getInt("$arch.$suffix")
    fun Map<String, GgufValue>.archGetFloat(arch: String, suffix: String): Float? = getFloat("$arch.$suffix")
    fun Map<String, GgufValue>.archGetDouble(arch: String, suffix: String): Double? = getDouble("$arch.$suffix")
    fun Map<String, GgufValue>.archGetBool(arch: String, suffix: String): Boolean? = getBool("$arch.$suffix")
}

/**
 * One tensor entry from the GGUF tensor-info section.
 * [dims] are in file order (innermost dimension first), matching GGUF spec:
 * for a weight matrix of shape (outFeatures, inFeatures) dims = [inFeatures, outFeatures]
 * and elements are stored row-major with dims[0] varying fastest.
 */
class GgufTensorInfo(
    val name: String,
    val dims: LongArray,
    /** Raw ggml_type id. See [GgmlType]. */
    val typeId: Int,
    /** Offset relative to the start of the tensor data section. */
    val offset: Long,
) {
    val numElements: Long = dims.fold(1L) { acc, d -> acc * d }
    val type: GgmlType? = GgmlType.fromId(typeId)

    override fun toString(): String =
        "GgufTensor($name, dims=${dims.contentToString()}, type=${type ?: typeId}, offset=$offset)"
}

/** Summary of a GGUF file's header, used by the library screen and compatibility checks. */
data class GgufHeaderInfo(
    val architecture: String?,
    val name: String?,
    val fileType: Int?,
    val contextLength: Int?,
    val embeddingLength: Int?,
    val blockCount: Int?,
    val headCount: Int?,
    val headCountKv: Int?,
    val keyLength: Int?,
    val valueLength: Int?,
    val paramCount: Long,
    val vocabSize: Int?,
)

/** A parsed GGUF header (metadata + tensor infos). Tensor bytes are read via [TensorDataSource]. */
class GgufFile(
    val version: Int,
    val metadata: Map<String, GgufValue>,
    val tensors: List<GgufTensorInfo>,
    /** Absolute file offset where tensor data begins. */
    val dataOffset: Long,
    val alignment: Int,
) {
    private val byName: Map<String, GgufTensorInfo> = tensors.associateBy { it.name }

    fun tensor(name: String): GgufTensorInfo? = byName[name]
    fun hasTensor(name: String): Boolean = byName.containsKey(name)

    val architecture: String? get() = metadata["general.architecture"]?.let { runCatching { it.asString() }.getOrNull() }
    val modelName: String? get() = metadata["general.name"]?.let { runCatching { it.asString() }.getOrNull() }

    fun headerInfo(): GgufHeaderInfo {
        val arch = architecture
        fun aInt(suffix: String): Int? = arch?.let { metadata[it + "." + suffix]?.asInt() }
        val heads = aInt("attention.head_count")
        return GgufHeaderInfo(
            architecture = arch,
            name = modelName,
            fileType = metadata["general.file_type"]?.asInt(),
            contextLength = aInt("context_length"),
            embeddingLength = aInt("embedding_length"),
            blockCount = aInt("block_count"),
            headCount = heads,
            headCountKv = aInt("attention.head_count_kv") ?: heads,
            keyLength = aInt("attention.key_length"),
            valueLength = aInt("attention.value_length"),
            paramCount = tensors.sumOf { it.numElements },
            vocabSize = aInt("vocab_size"),
        )
    }
}

/**
 * Streaming GGUF header parser. Supports GGUF versions 2 and 3, little- and
 * big-endian files. Reads only the header (metadata + tensor infos); tensor
 * payloads are accessed through [TensorDataSource].
 */
object GgufParser {
    private const val MAGIC = 0x46554747 // "GGUF" little-endian

    /**
     * Parses just the header of [file] by mapping its first window.
     * Real model headers (including vocabularies) are far below the cap.
     */
    fun parseFile(file: File, maxHeaderBytes: Long = 256L * 1024 * 1024): GgufFile {
        val size = file.length()
        if (size <= 0) throw GgufParseException("File ${file.name} is empty")
        FileChannel.open(file.toPath(), java.nio.file.StandardOpenOption.READ).use { ch ->
            val len = minOf(size, maxHeaderBytes)
            val mapped = ch.map(FileChannel.MapMode.READ_ONLY, 0, len)
            return parse(mapped)
        }
    }
    private const val MAX_STRING_LENGTH = 1024L * 1024 * 1024
    private const val MAX_ARRAY_ELEMENTS = 1024L * 1024 * 1024
    private const val MAX_TENSORS = 10_000_000L

    fun parse(buffer: ByteBuffer): GgufFile {
        val buf = buffer.duplicate()
        buf.order(ByteOrder.LITTLE_ENDIAN)
        requireRemaining(buf, 8, "header")
        val magic = buf.getInt(0)
        val versionLe = buf.getInt(4)
        val versionBe = Integer.reverseBytes(versionLe)
        val littleEndian = when {
            versionLe == 2 || versionLe == 3 -> true
            versionBe == 2 || versionBe == 3 -> false
            else -> throw GgufParseException(
                "Unsupported GGUF version ${versionLe.toLong() and 0xFFFFFFFFL} (only versions 2 and 3 are supported)"
            )
        }
        if (magic != MAGIC && Integer.reverseBytes(magic) != MAGIC) {
            throw GgufParseException("Invalid GGUF magic — this is not a GGUF model file")
        }
        buf.order(if (littleEndian) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)
        buf.position(8)
        val version = versionLe.let { if (littleEndian) it else versionBe }

        val tensorCount: Long
        val kvCount: Long
        if (version == 2) {
            tensorCount = buf.getInt().toLong() and 0xFFFFFFFFL
            kvCount = buf.getInt().toLong() and 0xFFFFFFFFL
        } else {
            tensorCount = buf.getLong()
            kvCount = buf.getLong()
        }
        if (tensorCount < 0 || kvCount < 0 || tensorCount > MAX_TENSORS || kvCount > MAX_ARRAY_ELEMENTS) {
            throw GgufParseException("Implausible GGUF header counts (tensors=$tensorCount, kv=$kvCount) — file is corrupt")
        }

        val metadata = LinkedHashMap<String, GgufValue>()
        repeat(kvCount.toInt()) {
            val key = readString(buf)
            val typeId = buf.getInt()
            val type = GgufValueType.fromId(typeId)
                ?: throw GgufParseException("Unknown metadata value type id $typeId for key '$key'")
            metadata[key] = readValue(buf, type)
        }

        val alignmentValue = metadata["general.alignment"]
        val alignment = alignmentValue?.asInt() ?: 32
        if (alignment <= 0 || (alignment and (alignment - 1)) != 0) {
            throw GgufParseException("Invalid GGUF alignment $alignment")
        }

        val tensors = ArrayList<GgufTensorInfo>(tensorCount.toInt())
        repeat(tensorCount.toInt()) {
            val name = readString(buf)
            val nDims = buf.getInt()
            if (nDims < 0 || nDims > 8) throw GgufParseException("Tensor '$name' has implausible rank $nDims")
            val dims = LongArray(nDims) { buf.getLong() }
            for (d in dims) {
                if (d < 0) throw GgufParseException("Tensor '$name' has a negative dimension")
            }
            val typeId = buf.getInt()
            val offset = buf.getLong()
            if (offset < 0) throw GgufParseException("Tensor '$name' has a negative data offset")
            tensors.add(GgufTensorInfo(name, dims, typeId, offset))
        }

        val pos = buf.position().toLong()
        val pad = (alignment - (pos % alignment)) % alignment
        val dataOffset = pos + pad
        return GgufFile(version, metadata, tensors, dataOffset, alignment)
    }

    private fun requireRemaining(buf: ByteBuffer, n: Int, what: String) {
        if (buf.remaining() < n) throw GgufParseException("Unexpected end of file while reading $what")
    }

    private fun readString(buf: ByteBuffer): String {
        requireRemaining(buf, 8, "string length")
        val len = buf.getLong()
        if (len < 0 || len > MAX_STRING_LENGTH) {
            throw GgufParseException("Implausible string length $len in GGUF header")
        }
        if (len > buf.remaining()) {
            throw GgufParseException("Unexpected end of file while reading string of length $len")
        }
        val bytes = ByteArray(len.toInt())
        buf.get(bytes)
        return String(bytes, StandardCharsets.UTF_8)
    }

    private fun readValue(buf: ByteBuffer, type: GgufValueType): GgufValue {
        return when (type) {
            GgufValueType.UINT8 -> GgufValue(type, longValue = buf.get().toLong() and 0xFF)
            GgufValueType.INT8 -> GgufValue(type, longValue = buf.get().toLong())
            GgufValueType.UINT16 -> GgufValue(type, longValue = buf.getShort().toLong() and 0xFFFF)
            GgufValueType.INT16 -> GgufValue(type, longValue = buf.getShort().toLong())
            GgufValueType.UINT32 -> GgufValue(type, longValue = buf.getInt().toLong() and 0xFFFFFFFFL)
            GgufValueType.INT32 -> GgufValue(type, longValue = buf.getInt().toLong())
            GgufValueType.FLOAT32 -> GgufValue(type, doubleValue = buf.getFloat().toDouble())
            GgufValueType.BOOL -> GgufValue(type, boolValue = buf.get() != 0.toByte())
            GgufValueType.UINT64 -> GgufValue(type, longValue = buf.getLong())
            GgufValueType.INT64 -> GgufValue(type, longValue = buf.getLong())
            GgufValueType.FLOAT64 -> GgufValue(type, doubleValue = buf.getDouble())
            GgufValueType.STRING -> GgufValue(type, stringValue = readString(buf))
            GgufValueType.ARRAY -> {
                requireRemaining(buf, 12, "array header")
                val elemTypeId = buf.getInt()
                val elemType = GgufValueType.fromId(elemTypeId)
                    ?: throw GgufParseException("Unknown GGUF array element type id $elemTypeId")
                if (elemType == GgufValueType.ARRAY) {
                    throw GgufParseException("Nested GGUF arrays are not supported")
                }
                val count = buf.getLong()
                if (count < 0 || count > MAX_ARRAY_ELEMENTS) {
                    throw GgufParseException("Implausible GGUF array length $count")
                }
                val items = ArrayList<GgufValue>(count.toInt())
                repeat(count.toInt()) { items.add(readValue(buf, elemType)) }
                GgufValue(type, elementType = elemType, arrayValue = items)
            }
        }
    }
}

/**
 * Random access to tensor payload bytes of a GGUF file. [openTensor] returns a
 * buffer positioned at the tensor's first byte; callers use absolute gets
 * relative to that position (row 0 starts at index 0).
 */
interface TensorDataSource {
    fun openTensor(info: GgufTensorInfo, dataOffset: Long): ByteBuffer
    fun close() {}
}

/** [TensorDataSource] over an in-memory byte array (tests, small files). */
class ByteArrayDataSource(private val bytes: ByteArray) : TensorDataSource {
    override fun openTensor(info: GgufTensorInfo, dataOffset: Long): ByteBuffer {
        val start = (dataOffset + info.offset).toInt()
        // NOTE: ByteBuffer.wrap(array, offset, length) treats offset as the
        // initial position, not an index shift — absolute get(0) would read
        // array[0]. slice() is required so index 0 is the tensor's first byte.
        val base = ByteBuffer.wrap(bytes)
        base.position(start)
        base.limit(bytes.size)
        return base.slice().order(ByteOrder.LITTLE_ENDIAN)
    }
}

/**
 * [TensorDataSource] over a file, using memory mapping so model weights are
 * paged in on demand instead of consuming RAM. Files up to ~2 GiB are mapped
 * whole; larger files fall back to mapping one tensor window at a time
 * (cached, since inference touches tensors sequentially).
 */
class MappedFileDataSource(private val file: File) : TensorDataSource {
    private var channel: FileChannel? = null
    private var wholeFileMap: ByteBuffer? = null
    private var windowBase: Long = -1L
    private var windowBuffer: ByteBuffer? = null

    @Synchronized
    private fun ensureOpen(): FileChannel {
        channel?.let { return it }
        val ch = FileChannel.open(file.toPath(), java.nio.file.StandardOpenOption.READ)
        channel = ch
        val size = ch.size()
        if (size in 1..(Int.MAX_VALUE - 16).toLong()) {
            wholeFileMap = ch.map(FileChannel.MapMode.READ_ONLY, 0, size)
                .order(ByteOrder.LITTLE_ENDIAN)
        }
        return ch
    }

    @Synchronized
    override fun openTensor(info: GgufTensorInfo, dataOffset: Long): ByteBuffer {
        val abs = dataOffset + info.offset
        wholeFileMap?.let { map ->
            val dup = map.duplicate()
            dup.order(ByteOrder.LITTLE_ENDIAN)
            dup.position(abs.toInt())
            dup.limit(map.limit())
            // slice() so index 0 is the tensor's first byte (see ByteArrayDataSource).
            return dup.slice().order(ByteOrder.LITTLE_ENDIAN)
        }
        val ch = ensureOpen()
        val size = ch.size()
        // Window must cover the whole tensor; tensors bigger than the window
        // limit (~2 GiB) cannot occur for phone-runnable models.
        val end = minOf(size, abs + maxOf(infoByteSize(info), 1L))
        val len = end - abs
        require(len in 1..(Int.MAX_VALUE - 16).toLong()) { "tensor ${info.name} is too large to map" }
        val cached = windowBuffer
        if (cached != null && abs == windowBase && cached.capacity() >= len.toInt()) {
            val dup = cached.duplicate()
            dup.order(ByteOrder.LITTLE_ENDIAN)
            dup.position(0)
            dup.limit(len.toInt())
            return dup
        }
        val mapped = ch.map(FileChannel.MapMode.READ_ONLY, abs, len).order(ByteOrder.LITTLE_ENDIAN)
        windowBase = abs
        windowBuffer = mapped
        return mapped.duplicate().order(ByteOrder.LITTLE_ENDIAN)
    }

    private fun infoByteSize(info: GgufTensorInfo): Long {
        val type = info.type ?: return 0L
        val blockBytes = type.blockSizeBytes.toLong()
        val blocks = if (type.blockElements == 1) info.numElements else info.numElements / type.blockElements
        return blocks * blockBytes
    }

    @Synchronized
    override fun close() {
        runCatching { channel?.close() }
        channel = null
        wholeFileMap = null
        windowBuffer = null
        windowBase = -1L
    }
}
