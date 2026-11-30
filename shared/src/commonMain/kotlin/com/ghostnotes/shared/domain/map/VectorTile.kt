package com.ghostnotes.shared.domain.map

/**
 * Decoder for Mapbox Vector Tiles (MVT 2.1, protobuf), the format OpenFreeMap and every
 * OpenMapTiles server use. It is a small hand-written protobuf reader, so no dependency is needed
 * and it runs the same on Android and iOS.
 *
 * Geometry stays in tile units (0..[VectorLayer.extent], usually 4096; features may extend a little
 * past the edges into the tile's buffer). Each part is a flat `[x0, y0, x1, y1, …]` array: a ring of a
 * polygon, one line of a (multi)line, or the points of a (multi)point.
 */
class VectorTile(val layers: List<VectorLayer>) {
    fun layer(name: String): VectorLayer? = layers.firstOrNull { it.name == name }

    companion object {
        /** Throws [MvtFormatException] for data that is not a vector tile. */
        fun decode(bytes: ByteArray): VectorTile {
            val r = ProtoReader(bytes, 0, bytes.size)
            val layers = ArrayList<VectorLayer>()
            while (r.hasMore()) {
                val tag = r.varint().toInt()
                val field = tag ushr 3
                val wire = tag and 7
                if (field == 3 && wire == 2) layers += decodeLayer(r.sub()) else r.skip(wire)
            }
            return VectorTile(layers)
        }

        private fun decodeLayer(r: ProtoReader): VectorLayer {
            var name = ""
            var extent = 4096
            var version = 1
            val keys = ArrayList<String>()
            val values = ArrayList<Any?>()
            val rawFeatures = ArrayList<ProtoReader>()
            while (r.hasMore()) {
                val tag = r.varint().toInt()
                when (tag ushr 3) {
                    1 -> name = r.string()
                    2 -> rawFeatures += r.sub()
                    3 -> keys += r.string()
                    4 -> values += decodeValue(r.sub())
                    5 -> extent = r.varint().toInt()
                    15 -> version = r.varint().toInt()
                    else -> r.skip(tag and 7)
                }
            }
            if (extent <= 0) throw MvtFormatException("layer '$name' has extent $extent")
            val layer = VectorLayer(name, extent, version, keys, values)
            layer.features = rawFeatures.map { decodeFeature(it, layer) }
            return layer
        }

        private fun decodeValue(r: ProtoReader): Any? {
            var v: Any? = null
            while (r.hasMore()) {
                val tag = r.varint().toInt()
                v = when (tag ushr 3) {
                    1 -> r.string()
                    2 -> Float.fromBits(r.fixed32())
                    3 -> Double.fromBits(r.fixed64())
                    4 -> r.varint()
                    5 -> r.varint()
                    6 -> r.varint().let { (it ushr 1) xor -(it and 1) }
                    7 -> r.varint() != 0L
                    else -> { r.skip(tag and 7); v }
                }
            }
            return v
        }

        private fun decodeFeature(r: ProtoReader, layer: VectorLayer): VectorFeature {
            var id = 0L
            var tags = IntArray(0)
            var type = GeomType.UNKNOWN
            var geometry = IntArray(0)
            while (r.hasMore()) {
                val tag = r.varint().toInt()
                when (tag ushr 3) {
                    1 -> id = r.varint()
                    2 -> tags = r.packedVarints()
                    3 -> type = when (r.varint().toInt()) { 1 -> GeomType.POINT; 2 -> GeomType.LINE; 3 -> GeomType.POLYGON; else -> GeomType.UNKNOWN }
                    4 -> geometry = r.packedVarints()
                    else -> r.skip(tag and 7)
                }
            }
            if (tags.size % 2 != 0) throw MvtFormatException("odd tag count in layer '${layer.name}'")
            return VectorFeature(id, type, tags, decodeGeometry(geometry, type), layer)
        }

        /** Runs the MoveTo / LineTo / ClosePath command stream into flat coordinate arrays. */
        internal fun decodeGeometry(cmds: IntArray, type: GeomType): List<FloatArray> {
            val parts = ArrayList<FloatArray>()
            var cur = FloatList()
            var x = 0
            var y = 0
            var i = 0
            fun flush() {
                if (cur.size > 0) parts += cur.toArray()
                cur = FloatList()
            }
            while (i < cmds.size) {
                val c = cmds[i++]
                val id = c and 7
                val count = c ushr 3
                when (id) {
                    1 -> repeat(count) { // MoveTo
                        if (i + 1 >= cmds.size) throw MvtFormatException("truncated MoveTo")
                        x += zigzag(cmds[i++]); y += zigzag(cmds[i++])
                        if (type != GeomType.POINT) flush()
                        cur.add(x.toFloat(), y.toFloat())
                    }
                    2 -> repeat(count) { // LineTo
                        if (i + 1 >= cmds.size) throw MvtFormatException("truncated LineTo")
                        x += zigzag(cmds[i++]); y += zigzag(cmds[i++])
                        cur.add(x.toFloat(), y.toFloat())
                    }
                    7 -> Unit // ClosePath: rings are closed when drawn
                    else -> throw MvtFormatException("unknown geometry command $id")
                }
            }
            flush()
            return parts
        }

        private fun zigzag(n: Int): Int = (n ushr 1) xor -(n and 1)
    }
}

enum class GeomType { UNKNOWN, POINT, LINE, POLYGON }

class VectorLayer(
    val name: String,
    val extent: Int,
    val version: Int,
    internal val keys: List<String>,
    internal val values: List<Any?>,
) {
    var features: List<VectorFeature> = emptyList()
        internal set
}

class VectorFeature(
    val id: Long,
    val type: GeomType,
    /** Pairs of indices into the layer's keys and values. */
    private val tags: IntArray,
    val geometry: List<FloatArray>,
    private val layer: VectorLayer,
) {
    operator fun get(key: String): Any? {
        var i = 0
        while (i + 1 < tags.size) {
            if (layer.keys.getOrNull(tags[i]) == key) return layer.values.getOrNull(tags[i + 1])
            i += 2
        }
        return null
    }

    fun string(key: String): String? = get(key) as? String
    fun number(key: String): Double? = when (val v = get(key)) {
        is Long -> v.toDouble()
        is Double -> v
        is Float -> v.toDouble()
        is Int -> v.toDouble()
        else -> null
    }

    fun properties(): Map<String, Any?> {
        val m = LinkedHashMap<String, Any?>()
        var i = 0
        while (i + 1 < tags.size) {
            layer.keys.getOrNull(tags[i])?.let { m[it] = layer.values.getOrNull(tags[i + 1]) }
            i += 2
        }
        return m
    }
}

class MvtFormatException(message: String) : Exception(message)

/** Minimal protobuf wire-format reader over a byte range. */
internal class ProtoReader(private val buf: ByteArray, private var pos: Int, private val end: Int) {
    fun hasMore() = pos < end

    fun varint(): Long {
        var result = 0L
        var shift = 0
        while (true) {
            if (pos >= end) throw MvtFormatException("truncated varint")
            val b = buf[pos++].toInt()
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) return result
            shift += 7
            if (shift > 63) throw MvtFormatException("varint too long")
        }
    }

    fun fixed32(): Int {
        if (pos + 4 > end) throw MvtFormatException("truncated fixed32")
        val v = (buf[pos].toInt() and 0xFF) or ((buf[pos + 1].toInt() and 0xFF) shl 8) or
            ((buf[pos + 2].toInt() and 0xFF) shl 16) or ((buf[pos + 3].toInt() and 0xFF) shl 24)
        pos += 4
        return v
    }

    fun fixed64(): Long {
        val lo = fixed32().toLong() and 0xFFFFFFFFL
        val hi = fixed32().toLong() and 0xFFFFFFFFL
        return lo or (hi shl 32)
    }

    private fun length(): Int {
        val len = varint()
        if (len < 0 || pos + len > end) throw MvtFormatException("length $len past end")
        return len.toInt()
    }

    fun sub(): ProtoReader {
        val len = length()
        val r = ProtoReader(buf, pos, pos + len)
        pos += len
        return r
    }

    fun string(): String {
        val len = length()
        val s = buf.decodeToString(pos, pos + len)
        pos += len
        return s
    }

    fun packedVarints(): IntArray {
        val r = sub()
        val out = IntList()
        while (r.hasMore()) out.add(r.varint().toInt())
        return out.toArray()
    }

    fun skip(wire: Int) {
        when (wire) {
            0 -> varint()
            1 -> { if (pos + 8 > end) throw MvtFormatException("truncated"); pos += 8 }
            2 -> { val len = length(); pos += len }
            5 -> { if (pos + 4 > end) throw MvtFormatException("truncated"); pos += 4 }
            else -> throw MvtFormatException("unsupported wire type $wire")
        }
    }
}

internal class FloatList(initial: Int = 16) {
    private var data = FloatArray(initial)
    var size = 0
        private set

    fun add(a: Float, b: Float) {
        if (size + 2 > data.size) data = data.copyOf(maxOf(data.size * 2, size + 2))
        data[size++] = a
        data[size++] = b
    }

    fun toArray(): FloatArray = data.copyOf(size)
}

internal class IntList(initial: Int = 32) {
    private var data = IntArray(initial)
    var size = 0
        private set

    fun add(v: Int) {
        if (size == data.size) data = data.copyOf(data.size * 2)
        data[size++] = v
    }

    fun toArray(): IntArray = data.copyOf(size)
}
