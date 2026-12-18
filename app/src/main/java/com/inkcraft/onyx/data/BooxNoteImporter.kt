package com.inkcraft.onyx.data

import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.os.Environment
import com.inkcraft.onyx.model.PageTemplate
import com.inkcraft.onyx.pen.data.ShapeFactory
import com.inkcraft.onyx.pen.shape.Shape
import com.onyx.android.sdk.data.note.TouchPoint
import com.onyx.android.sdk.pen.data.TouchPointList
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

/**
 * Pure Kotlin importer for native Onyx Boox `.note` archives (single-note exports & multi-note backups).
 *
 * Implements the exact Boox `.note` ZIP + Protobuf + Big-Endian PointsFile specification:
 *  - Multi-note archive: top-level `note_tree` protobuf + `<noteId>/shape/...` + `<noteId>/point/...`
 *  - Single-note archive: `<noteId>/note/pb/note_info` protobuf + `shape/...` + `point/...`
 *  - PointsFile binary layout:
 *      Header: u32 version (BE) + 36-byte pageId + 36-byte pointsId
 *      Footer: last 4 bytes u32 (BE) = stroke table start offset
 *      Table entry (44 bytes): 36-byte strokeId + u32 startAddr (BE) + u32 ((count << 4) | flag) (BE)
 *      Point record (16 bytes): u32 timestampRel (BE) + f32 x (BE) + f32 y (BE) + i8 tiltX + i8 tiltY + u16 pressure (BE)
 */
object BooxNoteImporter {

    data class ParsedBooxPage(
        val pageId: String,
        val width: Int,
        val height: Int,
        val shapes: List<Shape>,
    )

    data class ParsedBooxNotebook(
        val noteId: String,
        val title: String,
        val canvasWidth: Int,
        val canvasHeight: Int,
        val pages: List<ParsedBooxPage>,
        val folderName: String? = null,
    )

    data class DeviceBooxFile(
        val file: File,
        val isNoteArchive: Boolean,
        val displayLabel: String,
    )

    /**
     * Scans standard Boox device directories (`/sdcard/note`, `/sdcard/note/backup/local`, `/sdcard/Books`, `/sdcard/Download`)
     * for Boox `.note` archives and Boox-exported PDFs.
     */
    fun scanDeviceBooxFiles(): List<DeviceBooxFile> {
        val ext = Environment.getExternalStorageDirectory() ?: return emptyList()
        val roots = listOf(
            File(ext, "note/backup/local"),
            File(ext, "note"),
            File(ext, "Download"),
            File(ext, "Documents"),
        )
        val seen = HashSet<String>()
        val results = mutableListOf<DeviceBooxFile>()
        for (dir in roots) {
            if (!dir.exists() || !dir.isDirectory) continue
            collectFilesRecursive(dir, 0, 3, seen, results)
        }
        return results.sortedByDescending { it.file.lastModified() }
    }

    private fun collectFilesRecursive(
        dir: File,
        depth: Int,
        maxDepth: Int,
        seen: MutableSet<String>,
        out: MutableList<DeviceBooxFile>,
    ) {
        if (depth > maxDepth) return
        val children = dir.listFiles() ?: return
        for (f in children) {
            if (f.isDirectory) {
                if (!f.name.startsWith(".")) {
                    collectFilesRecursive(f, depth + 1, maxDepth, seen, out)
                }
            } else if (f.isFile && seen.add(f.absolutePath)) {
                val lower = f.name.lowercase()
                if (lower.endsWith(".note")) {
                    out += DeviceBooxFile(f, true, "${f.name}  (Boox .note)")
                } else if (lower.endsWith(".pdf") && f.absolutePath.contains("/note/", ignoreCase = true)) {
                    out += DeviceBooxFile(f, false, "${f.name}  (Boox PDF)")
                }
            }
        }
    }

    fun parseFromUri(
        context: Context,
        uri: Uri,
        fallbackName: String,
        targetWidthPx: Int = 0,
        targetHeightPx: Int = 0,
    ): List<ParsedBooxNotebook> {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalStateException("Cannot read selected .note file")
        return parseNoteArchive(bytes, fallbackName, targetWidthPx, targetHeightPx)
    }

    fun parseFromFile(
        file: File,
        targetWidthPx: Int = 0,
        targetHeightPx: Int = 0,
    ): List<ParsedBooxNotebook> {
        return parseNoteArchive(file.readBytes(), file.nameWithoutExtension, targetWidthPx, targetHeightPx)
    }

    /**
     * Parses a Boox `.note` ZIP byte array into one or more editable [ParsedBooxNotebook] objects.
     * When [targetWidthPx] and [targetHeightPx] are positive and differ from the Boox canvas size
     * (e.g. Boox Go 10.3 `1860×2480` -> Notes Alternative exact ISO A4 `1754×2480`), all vector
     * stroke coordinates and stroke widths are scaled uniformly (aspect-preserving, centered) so
     * zero handwriting near the edges gets clipped and proportions stay identical at native 300 PPI.
     * Pure JVM-compatible (no Android Context required) for full unit-test coverage.
     */
    fun parseNoteArchive(
        zipBytes: ByteArray,
        fallbackTitle: String = "Boox Note",
        targetWidthPx: Int = 0,
        targetHeightPx: Int = 0,
    ): List<ParsedBooxNotebook> {
        val entries = readAllZipEntries(ByteArrayInputStream(zipBytes))
        if (entries.isEmpty()) return emptyList()

        // Detect multi-note (`note_tree`) vs single-note (`note/pb/note_info`)
        val noteTreeEntry = entries.keys.firstOrNull { it == "note_tree" || it.endsWith("/note_tree") }
        val noteInfoEntry = entries.keys.firstOrNull { it == "note/pb/note_info" || it.endsWith("/note/pb/note_info") }

        val isMultiNote: Boolean
        val rootPrefix: String
        val metaList: List<RawNoteMeta>

        when {
            noteTreeEntry != null -> {
                isMultiNote = true
                rootPrefix = noteTreeEntry.removeSuffix("note_tree")
                metaList = parseNoteTreeProtobuf(entries[noteTreeEntry]!!)
            }
            noteInfoEntry != null -> {
                isMultiNote = false
                rootPrefix = noteInfoEntry.removeSuffix("note/pb/note_info")
                metaList = parseNoteTreeProtobuf(entries[noteInfoEntry]!!)
            }
            else -> return emptyList()
        }

        // In multi-note Boox backups (`note_tree`), folders are also stored as entries without shape/point data.
        // Map folder UUID -> folder name so we skip creating empty notebooks for folders and preserve folder hierarchy!
        val folderNamesById = HashMap<String, String>()
        if (isMultiNote) {
            for (meta in metaList) {
                val simpleId = normalizeSimpleUuid(meta.noteId)
                val notePrefix = rootPrefix + simpleId + "/"
                val hasActivePages = parsePageNameList(meta.activePagesJson).isNotEmpty()
                val hasDataEntries = entries.keys.any { path ->
                    if (!path.startsWith(notePrefix)) return@any false
                    val rel = path.removePrefix(notePrefix)
                    rel.startsWith("point/") || rel.startsWith("shape/")
                }
                if (simpleId.isNotEmpty() && !hasActivePages && !hasDataEntries && meta.name.isNotBlank()) {
                    folderNamesById[simpleId] = meta.name.trim()
                }
            }
        }

        val parsedNotebooks = mutableListOf<ParsedBooxNotebook>()
        for (meta in metaList) {
            val simpleNoteId = normalizeSimpleUuid(meta.noteId)
            if (isMultiNote && simpleNoteId in folderNamesById) {
                continue
            }
            val notePrefix = if (isMultiNote) {
                rootPrefix + simpleNoteId + "/"
            } else {
                rootPrefix
            }
            val title = meta.name.ifBlank { fallbackTitle }
            val srcW = meta.canvasWidth.toInt().takeIf { it > 100 } ?: 1860
            val srcH = meta.canvasHeight.toInt().takeIf { it > 100 } ?: 2480
            val fitToTarget = targetWidthPx > 0 && targetHeightPx > 0 &&
                (srcW != targetWidthPx || srcH != targetHeightPx)
            val fitScale = if (fitToTarget) {
                minOf(targetWidthPx.toFloat() / srcW.toFloat(), targetHeightPx.toFloat() / srcH.toFloat())
            } else {
                1f
            }
            val fitOffsetX = if (fitToTarget) (targetWidthPx.toFloat() - srcW.toFloat() * fitScale) * 0.5f else 0f
            val fitOffsetY = if (fitToTarget) (targetHeightPx.toFloat() - srcH.toFloat() * fitScale) * 0.5f else 0f
            val pageW = if (fitToTarget) targetWidthPx else srcW
            val pageH = if (fitToTarget) targetHeightPx else srcH
            val folderName = folderNamesById[normalizeSimpleUuid(meta.parentId)]

            // Discover ordered page IDs from activePagesJson, falling back to shape/point paths
            val orderedPageIds = parsePageNameList(meta.activePagesJson).toMutableList()
            if (orderedPageIds.isEmpty()) {
                orderedPageIds += discoverPageIdsFromEntries(entries.keys, notePrefix)
            }
            if (orderedPageIds.isEmpty()) {
                parsedNotebooks += ParsedBooxNotebook(
                    noteId = meta.noteId,
                    title = title,
                    canvasWidth = pageW,
                    canvasHeight = pageH,
                    pages = listOf(ParsedBooxPage("page-1", pageW, pageH, emptyList())),
                    folderName = folderName,
                )
                continue
            }

            val parsedPages = orderedPageIds.map { pageId ->
                val shapes = parseShapesForPage(
                    entries = entries,
                    notePrefix = notePrefix,
                    pageId = pageId,
                    defaultWidthMm = meta.defaultPenWidth,
                    coordScale = fitScale,
                    coordOffsetX = fitOffsetX,
                    coordOffsetY = fitOffsetY,
                )
                ParsedBooxPage(pageId, pageW, pageH, shapes)
            }
            parsedNotebooks += ParsedBooxNotebook(
                noteId = meta.noteId,
                title = title,
                canvasWidth = pageW,
                canvasHeight = pageH,
                pages = parsedPages,
                folderName = folderName,
            )
        }
        return parsedNotebooks
    }

    private fun parseShapesForPage(
        entries: Map<String, ByteArray>,
        notePrefix: String,
        pageId: String,
        defaultWidthMm: Float,
        coordScale: Float = 1f,
        coordOffsetX: Float = 0f,
        coordOffsetY: Float = 0f,
    ): List<Shape> {
        val simpleId = normalizeSimpleUuid(pageId)
        val hyphenId = normalizeHyphenUuid(pageId)

        // 1. Parse all points files belonging to this page
        val strokePointsById = HashMap<String, List<TouchPoint>>()
        for ((path, data) in entries) {
            if (!path.startsWith(notePrefix)) continue
            val rel = path.removePrefix(notePrefix)
            if (!rel.startsWith("point/")) continue
            val lower = rel.lowercase()
            if (!lower.contains(simpleId) && !lower.contains(hyphenId)) continue
            if (!lower.endsWith("#points") && !lower.endsWith(".points")) continue
            val parsedMap = parsePointsFile(data)
            strokePointsById.putAll(parsedMap)
        }

        // 2. Parse shape metadata zips belonging to this page
        val metaShapes = LinkedHashMap<String, RawShapeMeta>()
        val shapePaths = entries.keys.filter { path ->
            if (!path.startsWith(notePrefix)) return@filter false
            val rel = path.removePrefix(notePrefix)
            if (!rel.startsWith("shape/")) return@filter false
            val lower = rel.lowercase()
            (lower.contains("$simpleId#") || lower.contains("$hyphenId#")) && lower.endsWith(".zip")
        }.sorted()

        for (shapeZipPath in shapePaths) {
            val zipData = entries[shapeZipPath] ?: continue
            val inner = readAllZipEntries(ByteArrayInputStream(zipData))
            for ((_, pbBytes) in inner) {
                for (rawShape in parseShapeContainerProtobuf(pbBytes)) {
                    val key = normalizeSimpleUuid(rawShape.strokeUuid)
                    metaShapes[key] = rawShape // latest revision wins
                }
            }
        }

        // 3. Build Onyx Shapes preserving stroke metadata & points
        val out = mutableListOf<Shape>()
        val usedStrokeIds = HashSet<String>()
        for ((strokeKey, rawMeta) in metaShapes) {
            val pts = strokePointsById[strokeKey] ?: continue
            if (pts.isEmpty()) continue
            usedStrokeIds.add(strokeKey)
            out += buildOnyxShape(rawMeta, pts, defaultWidthMm, coordScale, coordOffsetX, coordOffsetY)
        }

        // Fallback: any raw points strokes that had no shape metadata entry
        for ((strokeKey, pts) in strokePointsById) {
            if (strokeKey in usedStrokeIds || pts.isEmpty()) continue
            out += buildOnyxShape(null, pts, defaultWidthMm, coordScale, coordOffsetX, coordOffsetY)
        }
        return out
    }

    private fun buildOnyxShape(
        rawMeta: RawShapeMeta?,
        points: List<TouchPoint>,
        defaultWidthMm: Float,
        coordScale: Float = 1f,
        coordOffsetX: Float = 0f,
        coordOffsetY: Float = 0f,
    ): Shape {
        val booxPenType = rawMeta?.penType ?: 0L
        val shapeType = mapBooxPenType(booxPenType)
        val rawColor = rawMeta?.colorArgb?.toInt() ?: Color.BLACK
        val color = if (rawColor == 0) Color.BLACK else (rawColor or (0xFF shl 24))
        val baseWidthMm = when {
            rawMeta != null && rawMeta.strokeWidth.isFinite() && rawMeta.strokeWidth > 0f -> {
                // Boox stores widths in px-like/scaled units (typically 1..15) or mm; clamp sensibly to mm range
                if (rawMeta.strokeWidth > 8f && shapeType != ShapeFactory.SHAPE_MARKER_SCRIBBLE) {
                    (rawMeta.strokeWidth / 6f).coerceIn(0.2f, 4.0f)
                } else {
                    rawMeta.strokeWidth.coerceIn(0.2f, 12.0f)
                }
            }
            defaultWidthMm.isFinite() && defaultWidthMm > 0f -> defaultWidthMm.coerceIn(0.2f, 4.0f)
            else -> 0.5f
        }
        val needsTransform = coordScale != 1f || coordOffsetX != 0f || coordOffsetY != 0f
        val widthMm = if (needsTransform) {
            (baseWidthMm * coordScale).coerceAtLeast(0.2f)
        } else {
            baseWidthMm
        }

        val list = TouchPointList()
        for (p in points) {
            if (needsTransform) {
                val tp = TouchPoint(
                    p.x * coordScale + coordOffsetX,
                    p.y * coordScale + coordOffsetY,
                    p.pressure,
                    p.size,
                    p.timestamp,
                )
                tp.tiltX = p.tiltX
                tp.tiltY = p.tiltY
                list.add(tp)
            } else {
                list.add(p)
            }
        }
        return ShapeFactory.createShape(shapeType)
            .setShapeType(shapeType)
            .setStrokeColor(color)
            .setStrokeWidth(widthMm)
            .setTouchPointList(list)
            .apply { updateShapeRect() }
    }

    private fun mapBooxPenType(booxPenType: Long): Int {
        return when (booxPenType.toInt()) {
            2, 5 -> ShapeFactory.SHAPE_BRUSH_SCRIBBLE       // Fountain pen
            15, 22 -> ShapeFactory.SHAPE_MARKER_SCRIBBLE    // Marker / Highlighter
            21, 25 -> ShapeFactory.SHAPE_CHARCOAL_SCRIBBLE  // Pencil / Charcoal
            6, 20 -> ShapeFactory.SHAPE_NEO_BRUSH_SCRIBBLE  // Brush pen
            else -> ShapeFactory.SHAPE_PENCIL_SCRIBBLE      // Ballpoint / default
        }
    }

    /**
     * Exact big-endian PointsFile parser matching Onyx Boox `.note` binary specification.
     */
    internal fun parsePointsFile(bytes: ByteArray): Map<String, List<TouchPoint>> {
        val result = LinkedHashMap<String, List<TouchPoint>>()
        if (bytes.size < 80) return result
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)

        // Header: 4 (version) + 36 (pageId) + 36 (pointsId) = 76 bytes
        val tableEnd = bytes.size - 4
        val tableStart = buf.getInt(tableEnd)
        if (tableStart < 76 || tableStart >= tableEnd) return result

        var cursor = tableStart
        val entries = mutableListOf<Triple<String, Int, Int>>()
        while (cursor + 44 <= tableEnd) {
            val uuidBytes = ByteArray(36)
            System.arraycopy(bytes, cursor, uuidBytes, 0, 36)
            val strokeId = normalizeSimpleUuid(String(uuidBytes, StandardCharsets.UTF_8))
            val startAddr = buf.getInt(cursor + 36)
            val packed = buf.getInt(cursor + 40)
            val pointCount = (packed ushr 4) and 0x0FFFFFFF
            cursor += 44
            if (strokeId.isNotEmpty() && startAddr >= 76 && pointCount > 0 && pointCount < 500_000) {
                entries += Triple(strokeId, startAddr, pointCount)
            }
        }

        for ((strokeId, startAddr, pointCount) in entries) {
            if (startAddr.toLong() + pointCount.toLong() * 16L > bytes.size) continue
            val pts = ArrayList<TouchPoint>(pointCount)
            var pOff = startAddr
            for (i in 0 until pointCount) {
                val tsRel = buf.getInt(pOff).toLong() and 0xFFFFFFFFL
                val x = buf.getFloat(pOff + 4)
                val y = buf.getFloat(pOff + 8)
                val tiltX = bytes[pOff + 12].toInt()
                val tiltY = bytes[pOff + 13].toInt()
                val pressureRaw = buf.getShort(pOff + 14).toInt() and 0xFFFF
                pOff += 16

                if (x.isFinite() && y.isFinite()) {
                    val pressure = (pressureRaw.toFloat() / 4095f).coerceIn(0.05f, 1.0f)
                    val tp = TouchPoint(x, y, pressure, 1.0f, tsRel)
                    tp.tiltX = tiltX
                    tp.tiltY = tiltY
                    pts.add(tp)
                }
            }
            if (pts.isNotEmpty()) {
                result[strokeId] = pts
            }
        }
        return result
    }

    // ---- Lightweight Protobuf Wire-Format Reader (zero external dependencies) ----

    private data class RawNoteMeta(
        var noteId: String = "",
        var parentId: String = "",
        var name: String = "",
        var defaultPenWidth: Float = 0.5f,
        var activePagesJson: String = "",
        var canvasWidth: Float = 1860f,
        var canvasHeight: Float = 2480f,
    )

    private data class RawShapeMeta(
        var strokeUuid: String = "",
        var colorArgb: Long = 0L,
        var strokeWidth: Float = 0f,
        var penType: Long = 0L,
        var pointsUuid: String = "",
    )

    private fun parseNoteTreeProtobuf(bytes: ByteArray): List<RawNoteMeta> {
        val out = mutableListOf<RawNoteMeta>()
        val r = ProtoReader(bytes)
        while (!r.eof()) {
            val tag = r.readVarint()
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 0x7).toInt()
            if (fieldNum == 1 && wireType == 2) {
                val sub = r.readLengthDelimited()
                out += parseNoteMetadataProtobuf(sub)
            } else {
                r.skip(wireType)
            }
        }
        return out
    }

    private fun parseNoteMetadataProtobuf(bytes: ByteArray): RawNoteMeta {
        val meta = RawNoteMeta()
        val r = ProtoReader(bytes)
        while (!r.eof()) {
            val tag = r.readVarint()
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 0x7).toInt()
            when {
                fieldNum == 1 && wireType == 2 -> meta.noteId = r.readString()
                fieldNum == 2 && wireType == 2 -> meta.parentId = r.readString()
                fieldNum == 6 && wireType == 2 -> meta.name = r.readString()
                fieldNum == 9 && wireType == 5 -> meta.defaultPenWidth = r.readFloat()
                fieldNum == 20 && wireType == 2 -> meta.activePagesJson = r.readString()
                fieldNum == 22 && wireType == 5 -> meta.canvasWidth = r.readFloat()
                fieldNum == 23 && wireType == 5 -> meta.canvasHeight = r.readFloat()
                else -> r.skip(wireType)
            }
        }
        return meta
    }

    private fun parseShapeContainerProtobuf(bytes: ByteArray): List<RawShapeMeta> {
        val out = mutableListOf<RawShapeMeta>()
        val r = ProtoReader(bytes)
        while (!r.eof()) {
            val tag = r.readVarint()
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 0x7).toInt()
            if (fieldNum == 1 && wireType == 2) {
                out += parseShapeProtobuf(r.readLengthDelimited())
            } else {
                r.skip(wireType)
            }
        }
        return out
    }

    private fun parseShapeProtobuf(bytes: ByteArray): RawShapeMeta {
        val meta = RawShapeMeta()
        val r = ProtoReader(bytes)
        while (!r.eof()) {
            val tag = r.readVarint()
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 0x7).toInt()
            when {
                fieldNum == 1 && wireType == 2 -> meta.strokeUuid = r.readString()
                fieldNum == 4 && wireType == 0 -> meta.colorArgb = r.readVarint()
                fieldNum == 5 && wireType == 5 -> meta.strokeWidth = r.readFloat()
                fieldNum == 12 && wireType == 0 -> meta.penType = r.readVarint()
                fieldNum == 16 && wireType == 2 -> meta.pointsUuid = r.readString()
                else -> r.skip(wireType)
            }
        }
        return meta
    }

    private class ProtoReader(private val data: ByteArray) {
        private var pos = 0

        fun eof(): Boolean = pos >= data.size

        fun readVarint(): Long {
            var shift = 0
            var result = 0L
            while (pos < data.size && shift < 64) {
                val b = data[pos++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if ((b and 0x80) == 0) return result
                shift += 7
            }
            return result
        }

        fun readFloat(): Float {
            if (pos + 4 > data.size) {
                pos = data.size
                return 0f
            }
            val bits = (data[pos].toInt() and 0xFF) or
                ((data[pos + 1].toInt() and 0xFF) shl 8) or
                ((data[pos + 2].toInt() and 0xFF) shl 16) or
                ((data[pos + 3].toInt() and 0xFF) shl 24)
            pos += 4
            return java.lang.Float.intBitsToFloat(bits)
        }

        fun readLengthDelimited(): ByteArray {
            val len = readVarint().toInt().coerceAtLeast(0)
            val safeLen = minOf(len, data.size - pos)
            val out = ByteArray(safeLen)
            System.arraycopy(data, pos, out, 0, safeLen)
            pos += safeLen
            return out
        }

        fun readString(): String = String(readLengthDelimited(), StandardCharsets.UTF_8)

        fun skip(wireType: Int) {
            when (wireType) {
                0 -> readVarint()
                1 -> pos = minOf(data.size, pos + 8)
                2 -> {
                    val len = readVarint().toInt().coerceAtLeast(0)
                    pos = minOf(data.size, pos + len)
                }
                5 -> pos = minOf(data.size, pos + 4)
                else -> pos = data.size
            }
        }
    }

    private fun parsePageNameList(jsonStr: String): List<String> {
        if (jsonStr.isBlank()) return emptyList()
        val fromJson = runCatching {
            val obj = JSONObject(jsonStr)
            val arr = obj.optJSONArray("pageNameList") ?: return@runCatching emptyList()
            val list = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val id = arr.optString(i).trim()
                if (id.isNotEmpty()) list += id
            }
            list
        }.getOrDefault(emptyList())
        if (fromJson.isNotEmpty()) return fromJson

        // Pure-Kotlin fallback (also works cleanly in JVM unit tests where org.json is stubbed)
        val arrayMatch = Regex("\"pageNameList\"\\s*:\\s*\\[(.*?)]", RegexOption.DOT_MATCHES_ALL)
            .find(jsonStr) ?: return emptyList()
        return Regex("\"([^\"]+)\"")
            .findAll(arrayMatch.groupValues[1])
            .map { it.groupValues[1].trim() }
            .filter { it.isNotEmpty() }
            .toList()
    }

    private fun discoverPageIdsFromEntries(paths: Set<String>, notePrefix: String): List<String> {
        val ids = LinkedHashSet<String>()
        for (p in paths) {
            if (!p.startsWith(notePrefix)) continue
            val rel = p.removePrefix(notePrefix)
            if (rel.startsWith("point/")) {
                val parts = rel.split('/')
                if (parts.size >= 2 && parts[1].isNotBlank()) {
                    ids.add(normalizeSimpleUuid(parts[1]))
                }
            } else if (rel.startsWith("shape/")) {
                val fname = rel.substringAfter("shape/")
                val pagePart = fname.substringBefore('#')
                if (pagePart.isNotBlank()) {
                    ids.add(normalizeSimpleUuid(pagePart))
                }
            }
        }
        return ids.toList()
    }

    private fun readAllZipEntries(input: InputStream): Map<String, ByteArray> {
        val map = LinkedHashMap<String, ByteArray>()
        ZipInputStream(input).use { zis ->
            var entry: ZipEntry? = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val baos = ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var read = zis.read(buf)
                    while (read > 0) {
                        baos.write(buf, 0, read)
                        read = zis.read(buf)
                    }
                    map[entry.name] = baos.toByteArray()
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return map
    }

    private fun normalizeSimpleUuid(raw: String): String {
        return raw.trim('\u0000', ' ', '\t', '\r', '\n').replace("-", "").lowercase()
    }

    private fun normalizeHyphenUuid(raw: String): String {
        val simple = normalizeSimpleUuid(raw)
        if (simple.length != 32) return simple
        return "${simple.substring(0, 8)}-${simple.substring(8, 12)}-${simple.substring(12, 16)}-${simple.substring(16, 20)}-${simple.substring(20, 32)}"
    }
}
