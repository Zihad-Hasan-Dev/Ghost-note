package com.ghostnotes.shared.domain.model3d

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.math.sqrt

/*
 * Phase 8: importing 3D models in pure Kotlin (Android and iOS share it, and it is tested on the JVM).
 * Supported: glTF 2.0 binary (.glb), glTF 2.0 JSON (.gltf) with embedded buffers, and Wavefront OBJ.
 * What is kept: the geometry of every triangle mesh in the default scene with its node transforms, vertex
 * colours, materials' base colour, and base-colour textures (images embedded in the file). Animations, skins,
 * morph targets, cameras and lights are not used; compressed meshes (Draco, meshopt) are refused with a clear
 * message.
 */

enum class ModelFormat(val key: String, val extensions: List<String>, val label: String) {
    GLB("glb", listOf("glb"), "glTF binary"),
    GLTF("gltf", listOf("gltf"), "glTF"),
    OBJ("obj", listOf("obj"), "Wavefront OBJ");

    companion object {
        fun fromKey(k: String) = entries.firstOrNull { it.key == k }
        fun fromFileName(name: String): ModelFormat? = name.substringAfterLast('.', "").lowercase().let { ext -> entries.firstOrNull { ext in it.extensions } }
        fun sniff(bytes: ByteArray): ModelFormat? = when {
            bytes.size >= 4 && bytes[0] == 'g'.code.toByte() && bytes[1] == 'l'.code.toByte() && bytes[2] == 'T'.code.toByte() && bytes[3] == 'F'.code.toByte() -> GLB
            bytes.take(256).toByteArray().decodeToString().trimStart().startsWith("{") -> GLTF
            else -> null
        }
    }
}

class ModelImportException(message: String) : Exception(message)

/** One mesh primitive with its node transform already applied. Positions are `x y z`; colours `r g b` 0..1 (optional). */
class ImportedMesh(
    val positions: FloatArray,
    val indices: IntArray,
    val uvs: FloatArray? = null,
    val colors: FloatArray? = null,
    val material: Int = -1,
) {
    val vertexCount: Int get() = positions.size / 3
    val triangleCount: Int get() = indices.size / 3
}

class ModelMaterial(val name: String, val baseColor: FloatArray = floatArrayOf(0.8f, 0.8f, 0.8f, 1f), val texture: Int? = null, val metallic: Float = 0f, val roughness: Float = 1f)

class ImportedModel(
    val format: ModelFormat,
    val meshes: List<ImportedMesh>,
    val materials: List<ModelMaterial>,
    /** Encoded images (PNG/JPEG) referenced by [ModelMaterial.texture]. */
    val images: List<ByteArray>,
    val warnings: List<String>,
) {
    val triangleCount: Int get() = meshes.sumOf { it.triangleCount }
    val vertexCount: Int get() = meshes.sumOf { it.vertexCount }
}

object ModelImport {
    const val MAX_FILE_BYTES = 25 * 1024 * 1024
    const val MAX_TRIANGLES = 150_000

    fun parse(fileName: String, bytes: ByteArray): ImportedModel {
        if (bytes.isEmpty()) throw ModelImportException("The file is empty")
        if (bytes.size > MAX_FILE_BYTES) throw ModelImportException("The file is larger than ${MAX_FILE_BYTES / (1024 * 1024)} MB")
        val format = ModelFormat.sniff(bytes) ?: ModelFormat.fromFileName(fileName)
            ?: throw ModelImportException("Not a supported 3D file. Use glTF (.glb, .gltf) or OBJ (.obj).")
        val model = when (format) {
            ModelFormat.GLB -> Gltf.parseGlb(bytes)
            ModelFormat.GLTF -> Gltf.parseJson(bytes.decodeToString(), null)
            ModelFormat.OBJ -> Obj.parse(bytes.decodeToString())
        }
        if (model.triangleCount == 0) throw ModelImportException("The file has no triangles to show")
        if (model.triangleCount > MAX_TRIANGLES) throw ModelImportException("The model has ${model.triangleCount} triangles; up to $MAX_TRIANGLES are supported on a phone. Simplify it (decimate) and try again.")
        return model
    }
}

// ───────────────────────────── glTF 2.0 ─────────────────────────────

private object Gltf {
    private val json = Json { ignoreUnknownKeys = true }

    fun parseGlb(b: ByteArray): ImportedModel {
        if (b.size < 20) throw ModelImportException("The glTF file is too short")
        val version = u32(b, 4)
        if (version != 2L) throw ModelImportException("Only glTF 2.0 is supported (this file is version $version)")
        val total = u32(b, 8).toInt()
        if (total > b.size) throw ModelImportException("The glTF file is cut short")
        var o = 12
        var jsonText: String? = null
        var bin: ByteArray? = null
        while (o + 8 <= total) {
            val len = u32(b, o).toInt()
            val type = u32(b, o + 4)
            val start = o + 8
            if (len < 0 || start + len > total) throw ModelImportException("A part of the glTF file is damaged")
            when (type) {
                0x4E4F534AL -> jsonText = b.copyOfRange(start, start + len).decodeToString() // "JSON"
                0x004E4942L -> if (bin == null) bin = b.copyOfRange(start, start + len) // "BIN"
            }
            o = start + len
        }
        return parseJson(jsonText ?: throw ModelImportException("The glTF file has no JSON part"), bin, glb = true)
    }

    @OptIn(ExperimentalEncodingApi::class)
    fun parseJson(text: String, bin: ByteArray?, glb: Boolean = false): ImportedModel {
        val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrElse { throw ModelImportException("The glTF JSON could not be read") }
        val warnings = ArrayList<String>()
        val version = root["asset"]?.jsonObject?.get("version")?.jsonPrimitive?.content
        if (version != null && !version.startsWith("2")) throw ModelImportException("Only glTF 2.0 is supported (this file is $version)")
        root.arr("extensionsRequired").map { it.jsonPrimitive.content }.forEach { ext ->
            when (ext) {
                "KHR_draco_mesh_compression", "EXT_meshopt_compression" -> throw ModelImportException("This model uses compressed meshes ($ext), which are not supported. Export it again without mesh compression.")
                "KHR_texture_transform", "KHR_materials_emissive_strength", "KHR_materials_unlit" -> warnings += "Uses $ext; shown without it"
                else -> warnings += "Uses $ext; it may look different here"
            }
        }
        fun dataUri(uri: String): ByteArray? = if (uri.startsWith("data:")) {
            val comma = uri.indexOf(',')
            if (comma < 0 || !uri.substring(0, comma).endsWith(";base64")) null else runCatching { Base64.decode(uri.substring(comma + 1)) }.getOrNull()
        } else null
        val buffers = root.arr("buffers").mapIndexed { i, el ->
            val uri = el.jsonObject.str("uri")
            when {
                uri == null && i == 0 && glb -> bin ?: throw ModelImportException("The glTF file's binary part is missing")
                uri != null -> dataUri(uri) ?: throw ModelImportException("This glTF refers to a separate file ($uri). Use a .glb, or a .gltf with everything embedded.")
                else -> throw ModelImportException("A glTF buffer has no data")
            }
        }
        val views = root.arr("bufferViews").map { it.jsonObject }
        val accessors = root.arr("accessors").map { it.jsonObject }

        fun viewBytes(index: Int): Triple<ByteArray, Int, Int> { // buffer, offset, stride
            val v = views.getOrNull(index) ?: throw ModelImportException("A glTF buffer view is missing")
            val buf = buffers.getOrNull(v.int("buffer") ?: 0) ?: throw ModelImportException("A glTF buffer is missing")
            return Triple(buf, v.int("byteOffset") ?: 0, v.int("byteStride") ?: 0)
        }

        fun components(type: String) = when (type) { "SCALAR" -> 1; "VEC2" -> 2; "VEC3" -> 3; "VEC4" -> 4; "MAT4" -> 16; else -> throw ModelImportException("Unsupported accessor type $type") }

        fun readFloats(index: Int): Pair<FloatArray, Int> {
            val a = accessors.getOrNull(index) ?: throw ModelImportException("A glTF accessor is missing")
            if (a["sparse"] != null) warnings += "Sparse accessors are not supported; some vertices may be off"
            val n = components(a.str("type") ?: "SCALAR")
            val count = a.int("count") ?: 0
            val ct = a.int("componentType") ?: 5126
            val normalized = a["normalized"]?.jsonPrimitive?.booleanOrNull == true
            val out = FloatArray(count * n)
            val viewIndex = a.int("bufferView") ?: return out to n
            val (buf, viewOff, stride0) = viewBytes(viewIndex)
            val size = compSize(ct)
            val stride = if (stride0 > 0) stride0 else size * n
            val base = viewOff + (a.int("byteOffset") ?: 0)
            if (count > 0 && base + (count - 1) * stride + size * n > buf.size) throw ModelImportException("A glTF accessor points outside its buffer")
            for (i in 0 until count) for (k in 0 until n) {
                val p = base + i * stride + k * size
                out[i * n + k] = when (ct) {
                    5126 -> Float.fromBits(u32(buf, p).toInt())
                    5121 -> (buf[p].toInt() and 0xFF).let { if (normalized) it / 255f else it.toFloat() }
                    5120 -> buf[p].toInt().let { if (normalized) maxOf(it / 127f, -1f) else it.toFloat() }
                    5123 -> u16(buf, p).let { if (normalized) it / 65535f else it.toFloat() }
                    5122 -> u16(buf, p).toShort().toInt().let { if (normalized) maxOf(it / 32767f, -1f) else it.toFloat() }
                    5125 -> u32(buf, p).toFloat()
                    else -> throw ModelImportException("Unsupported component type $ct")
                }
            }
            return out to n
        }

        fun readIndices(index: Int): IntArray {
            val a = accessors.getOrNull(index) ?: throw ModelImportException("A glTF index accessor is missing")
            val count = a.int("count") ?: 0
            val ct = a.int("componentType") ?: 5125
            val viewIndex = a.int("bufferView") ?: return IntArray(count)
            val (buf, viewOff, _) = viewBytes(viewIndex)
            val size = compSize(ct)
            val base = viewOff + (a.int("byteOffset") ?: 0)
            if (count > 0 && base + count * size > buf.size) throw ModelImportException("A glTF index accessor points outside its buffer")
            return IntArray(count) { i ->
                val p = base + i * size
                when (ct) { 5121 -> buf[p].toInt() and 0xFF; 5123 -> u16(buf, p); else -> u32(buf, p).toInt() }
            }
        }

        // Images and materials.
        val imageBytes = root.arr("images").map { el ->
            val im = el.jsonObject
            val bv = im.int("bufferView")
            val uri = im.str("uri")
            when {
                bv != null -> { val (buf, off, _) = viewBytes(bv); val len = views[bv].int("byteLength") ?: 0; buf.copyOfRange(off, (off + len).coerceAtMost(buf.size)) }
                uri != null -> dataUri(uri) ?: ByteArray(0).also { warnings += "A texture is a separate file and was not imported" }
                else -> ByteArray(0)
            }
        }
        val textureImage = root.arr("textures").map { it.jsonObject.int("source") }
        val materials = root.arr("materials").mapIndexed { i, el ->
            val m = el.jsonObject
            val pbr = m["pbrMetallicRoughness"]?.jsonObject
            val factor = pbr?.arr("baseColorFactor")?.map { it.jsonPrimitive.doubleOrNull?.toFloat() ?: 1f }?.takeIf { it.size == 4 }?.toFloatArray() ?: floatArrayOf(1f, 1f, 1f, 1f)
            val tex = pbr?.get("baseColorTexture")?.jsonObject?.int("index")?.let { textureImage.getOrNull(it) }?.takeIf { (imageBytes.getOrNull(it)?.size ?: 0) > 0 }
            ModelMaterial(m.str("name") ?: "Material ${i + 1}", factor, tex, pbr?.dbl("metallicFactor")?.toFloat() ?: 1f, pbr?.dbl("roughnessFactor")?.toFloat() ?: 1f)
        }

        // Meshes, through the scene's node hierarchy.
        val meshesJson = root.arr("meshes").map { it.jsonObject }
        val nodes = root.arr("nodes").map { it.jsonObject }
        val out = ArrayList<ImportedMesh>()
        var skippedPrimitives = 0
        fun emitMesh(meshIndex: Int, world: FloatArray) {
            val mesh = meshesJson.getOrNull(meshIndex) ?: return
            for (pe in mesh.arr("primitives")) {
                val prim = pe.jsonObject
                val mode = prim.int("mode") ?: 4
                if (mode !in 4..6) { skippedPrimitives++; continue }
                val attrs = prim["attributes"]?.jsonObject ?: continue
                val posIndex = attrs.int("POSITION") ?: continue
                val (pos, _) = readFloats(posIndex)
                val vcount = pos.size / 3
                val transformed = FloatArray(pos.size)
                for (i in 0 until vcount) {
                    val x = pos[i * 3]; val y = pos[i * 3 + 1]; val z = pos[i * 3 + 2]
                    transformed[i * 3] = world[0] * x + world[4] * y + world[8] * z + world[12]
                    transformed[i * 3 + 1] = world[1] * x + world[5] * y + world[9] * z + world[13]
                    transformed[i * 3 + 2] = world[2] * x + world[6] * y + world[10] * z + world[14]
                }
                val uv = attrs.int("TEXCOORD_0")?.let { readFloats(it).first }
                val col = attrs.int("COLOR_0")?.let { idx ->
                    val (c, n) = readFloats(idx)
                    FloatArray(vcount * 3) { k -> c[(k / 3) * n + (k % 3)] }
                }
                val raw = prim.int("indices")?.let { readIndices(it) } ?: IntArray(vcount) { it }
                val tris = when (mode) {
                    5 -> IntArray((raw.size - 2).coerceAtLeast(0) * 3).also { t -> for (i in 0 until raw.size - 2) { val even = i % 2 == 0; t[i * 3] = raw[i]; t[i * 3 + 1] = if (even) raw[i + 1] else raw[i + 2]; t[i * 3 + 2] = if (even) raw[i + 2] else raw[i + 1] } }
                    6 -> IntArray((raw.size - 2).coerceAtLeast(0) * 3).also { t -> for (i in 1 until raw.size - 1) { t[(i - 1) * 3] = raw[0]; t[(i - 1) * 3 + 1] = raw[i]; t[(i - 1) * 3 + 2] = raw[i + 1] } }
                    else -> raw.copyOf(raw.size - raw.size % 3)
                }
                if (tris.any { it < 0 || it >= vcount }) throw ModelImportException("A glTF mesh has indices outside its vertices")
                out += ImportedMesh(transformed, tris, uv, col, prim.int("material") ?: -1)
            }
        }
        fun visit(nodeIndex: Int, parent: FloatArray, depth: Int) {
            if (depth > 64) throw ModelImportException("The glTF node tree is too deep")
            val n = nodes.getOrNull(nodeIndex) ?: return
            val world = Mat.mul(parent, Mat.local(n))
            n.int("mesh")?.let { emitMesh(it, world) }
            n.arr("children").forEach { c -> c.jsonPrimitive.intOrNull?.let { visit(it, world, depth + 1) } }
        }
        val scenes = root.arr("scenes")
        if (scenes.isNotEmpty()) {
            val scene = scenes.getOrNull(root.int("scene") ?: 0)?.jsonObject ?: scenes[0].jsonObject
            scene.arr("nodes").forEach { el -> el.jsonPrimitive.intOrNull?.let { visit(it, Mat.identity(), 0) } }
        } else if (nodes.isNotEmpty()) {
            val children = nodes.flatMap { it.arr("children").mapNotNull { c -> c.jsonPrimitive.intOrNull } }.toSet()
            nodes.indices.filter { it !in children }.forEach { visit(it, Mat.identity(), 0) }
        } else {
            meshesJson.indices.forEach { emitMesh(it, Mat.identity()) }
        }
        if (skippedPrimitives > 0) warnings += "$skippedPrimitives point or line part(s) skipped"
        if (root.arr("animations").isNotEmpty()) warnings += "Animations are not played; the model is shown in its rest pose"
        if (root.arr("skins").isNotEmpty()) warnings += "Skinning is ignored"
        return ImportedModel(if (glb) ModelFormat.GLB else ModelFormat.GLTF, out, materials, imageBytes, warnings)
    }

    private fun compSize(ct: Int) = when (ct) { 5120, 5121 -> 1; 5122, 5123 -> 2; 5125, 5126 -> 4; else -> throw ModelImportException("Unsupported component type $ct") }
    private fun u16(b: ByteArray, p: Int) = (b[p].toInt() and 0xFF) or ((b[p + 1].toInt() and 0xFF) shl 8)
    fun u32(b: ByteArray, p: Int): Long = ((b[p].toLong() and 0xFF) or ((b[p + 1].toLong() and 0xFF) shl 8) or ((b[p + 2].toLong() and 0xFF) shl 16) or ((b[p + 3].toLong() and 0xFF) shl 24))

    private fun JsonObject.arr(k: String): JsonArray = (this[k] as? JsonArray) ?: JsonArray(emptyList())
    private fun JsonObject.int(k: String): Int? = (this[k] as? JsonPrimitive)?.intOrNull
    private fun JsonObject.dbl(k: String): Double? = (this[k] as? JsonPrimitive)?.doubleOrNull
    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
}

/** Column-major 4×4 helpers for node transforms. */
private object Mat {
    fun identity() = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)

    fun mul(a: FloatArray, b: FloatArray): FloatArray {
        val o = FloatArray(16)
        for (c in 0 until 4) for (r in 0 until 4) { var s = 0f; for (k in 0 until 4) s += a[k * 4 + r] * b[c * 4 + k]; o[c * 4 + r] = s }
        return o
    }

    fun local(n: JsonObject): FloatArray {
        (n["matrix"] as? JsonArray)?.map { (it as JsonPrimitive).doubleOrNull?.toFloat() ?: 0f }?.takeIf { it.size == 16 }?.let { return it.toFloatArray() }
        val t = (n["translation"] as? JsonArray)?.map { (it as JsonPrimitive).doubleOrNull?.toFloat() ?: 0f } ?: listOf(0f, 0f, 0f)
        val q = (n["rotation"] as? JsonArray)?.map { (it as JsonPrimitive).doubleOrNull?.toFloat() ?: 0f } ?: listOf(0f, 0f, 0f, 1f)
        val s = (n["scale"] as? JsonArray)?.map { (it as JsonPrimitive).doubleOrNull?.toFloat() ?: 1f } ?: listOf(1f, 1f, 1f)
        val len = sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3]).takeIf { it > 0f } ?: 1f
        val x = q[0] / len; val y = q[1] / len; val z = q[2] / len; val w = q[3] / len
        return floatArrayOf(
            (1 - 2 * (y * y + z * z)) * s[0], (2 * (x * y + z * w)) * s[0], (2 * (x * z - y * w)) * s[0], 0f,
            (2 * (x * y - z * w)) * s[1], (1 - 2 * (x * x + z * z)) * s[1], (2 * (y * z + x * w)) * s[1], 0f,
            (2 * (x * z + y * w)) * s[2], (2 * (y * z - x * w)) * s[2], (1 - 2 * (x * x + y * y)) * s[2], 0f,
            t[0], t[1], t[2], 1f,
        )
    }
}

// ───────────────────────────── Wavefront OBJ ─────────────────────────────

private object Obj {
    /** Distinct, pleasant colours for OBJ materials (their .mtl file is separate and cannot be picked with the .obj). */
    private val palette = listOf(
        floatArrayOf(0.56f, 0.72f, 0.62f, 1f), floatArrayOf(0.62f, 0.76f, 0.84f, 1f), floatArrayOf(0.88f, 0.75f, 0.56f, 1f),
        floatArrayOf(0.78f, 0.70f, 0.88f, 1f), floatArrayOf(0.88f, 0.53f, 0.49f, 1f), floatArrayOf(0.8f, 0.8f, 0.8f, 1f),
    )

    fun parse(text: String): ImportedModel {
        val v = ArrayList<Float>(); val vc = ArrayList<Float>(); val vt = ArrayList<Float>()
        var hasColors = false
        val materials = ArrayList<ModelMaterial>()
        val materialIndex = HashMap<String, Int>()
        // One output mesh per material.
        class Builder(val material: Int) { val pos = ArrayList<Float>(); val col = ArrayList<Float>(); val uv = ArrayList<Float>(); val idx = ArrayList<Int>(); val map = HashMap<String, Int>() }
        val builders = LinkedHashMap<Int, Builder>()
        var current = -1
        val warnings = ArrayList<String>()
        var usedMtl = false
        var lineNo = 0
        for (raw in text.lineSequence()) {
            lineNo++
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty()) continue
            val parts = line.split(Regex("\\s+"))
            when (parts[0]) {
                "v" -> {
                    if (parts.size < 4) throw ModelImportException("OBJ line $lineNo: a vertex needs x y z")
                    for (k in 1..3) v += parts[k].toFloatOrNull() ?: throw ModelImportException("OBJ line $lineNo: not a number")
                    if (parts.size >= 7) { hasColors = true; for (k in 4..6) vc += (parts[k].toFloatOrNull() ?: 1f).coerceIn(0f, 1f) } else { vc += 1f; vc += 1f; vc += 1f }
                }
                "vt" -> { vt += parts.getOrNull(1)?.toFloatOrNull() ?: 0f; vt += parts.getOrNull(2)?.toFloatOrNull() ?: 0f }
                "usemtl" -> {
                    usedMtl = true
                    val name = parts.drop(1).joinToString(" ").ifBlank { "default" }
                    current = materialIndex.getOrPut(name) { materials += ModelMaterial(name, palette[materials.size % palette.size]); materials.size - 1 }
                }
                "f" -> {
                    if (parts.size < 4) continue
                    val b = builders.getOrPut(current) { Builder(current) }
                    val corners = parts.drop(1).map { token ->
                        b.map.getOrPut(token) {
                            val f = token.split('/')
                            val vi = resolve(f[0].toIntOrNull() ?: throw ModelImportException("OBJ line $lineNo: bad face"), v.size / 3, lineNo)
                            b.pos += v[vi * 3]; b.pos += v[vi * 3 + 1]; b.pos += v[vi * 3 + 2]
                            b.col += vc[vi * 3]; b.col += vc[vi * 3 + 1]; b.col += vc[vi * 3 + 2]
                            val ti = f.getOrNull(1)?.toIntOrNull()?.let { resolve(it, vt.size / 2, lineNo) }
                            b.uv += ti?.let { vt[it * 2] } ?: 0f; b.uv += ti?.let { vt[it * 2 + 1] } ?: 0f
                            b.pos.size / 3 - 1
                        }
                    }
                    for (k in 1 until corners.size - 1) { b.idx += corners[0]; b.idx += corners[k]; b.idx += corners[k + 1] }
                }
                else -> Unit // o, g, s, mtllib, vn, l, p: not needed (normals are recomputed)
            }
        }
        if (usedMtl) warnings += "OBJ materials live in a separate .mtl file; their colours are approximated"
        val meshes = builders.values.map { b ->
            ImportedMesh(b.pos.toFloatArray(), b.idx.toIntArray(), null, if (hasColors) b.col.toFloatArray() else null, b.material)
        }
        return ImportedModel(ModelFormat.OBJ, meshes, materials, emptyList(), warnings)
    }

    private fun resolve(i: Int, count: Int, line: Int): Int {
        val r = if (i < 0) count + i else i - 1
        if (r !in 0 until count) throw ModelImportException("OBJ line $line: a face refers to a missing vertex")
        return r
    }
}
