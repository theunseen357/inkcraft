package com.inkcraft.onyx

import com.inkcraft.onyx.data.BooxNoteImporter
import com.inkcraft.onyx.pen.data.ShapeFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BooxNoteImporterTest {

    @Test
    fun parsesSyntheticSingleNoteBooxArchiveWithPointsAndShapes() {
        val noteId = "7a960ca753b0420ea2d5b88d57f7bf62"
        val pageId = "ba338e220eda49268c7126a02970a160"
        val pointsId = "e858c829-d2f3-4994-b9fb-95bcc8003fa3"
        val strokeId = "92c1ab73-4ec1-4f70-907a-dc11dcb0806d"

        val noteInfoPb = encodeNoteTree(
            noteId = noteId,
            name = "Physics Lecture 1",
            activePagesJson = """{"pageNameList":["$pageId"]}""",
            canvasW = 1860f,
            canvasH = 2480f,
        )
        val shapeContainerPb = encodeShapeContainer(
            strokeUuid = strokeId,
            colorArgb = 0xFF000000L,
            strokeWidth = 0.8f,
            penType = 2L, // Fountain
            pointsUuid = pointsId,
        )
        val shapeZipBytes = zipSingleEntry("shapes.pb", shapeContainerPb)
        val pointsBinBytes = encodePointsFile(
            pageId = pageId,
            pointsId = pointsId,
            strokeId = strokeId,
            points = listOf(
                Triple(100.5f, 200.25f, 2048),
                Triple(150.0f, 240.5f, 3072),
                Triple(210.75f, 290.0f, 4095),
            ),
        )

        val archiveBytes = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { zos ->
                putEntry(zos, "$noteId/note/pb/note_info", noteInfoPb)
                putEntry(zos, "$noteId/shape/$pageId#group1#1000.zip", shapeZipBytes)
                putEntry(zos, "$noteId/point/$pageId/$pageId#$pointsId#points", pointsBinBytes)
            }
        }.toByteArray()

        val parsed = BooxNoteImporter.parseNoteArchive(archiveBytes, "Fallback")
        assertEquals(1, parsed.size)
        val nb = parsed[0]
        assertEquals("Physics Lecture 1", nb.title)
        assertEquals(1860, nb.canvasWidth)
        assertEquals(2480, nb.canvasHeight)
        assertEquals(1, nb.pages.size)

        val page = nb.pages[0]
        assertEquals(1, page.shapes.size)
        val shape = page.shapes[0]
        assertEquals(ShapeFactory.SHAPE_BRUSH_SCRIBBLE, shape.shapeType)
        assertEquals(0.8f, shape.strokeWidth, 0.001f)
        assertEquals(3, shape.touchPointList.size())
        assertEquals(100.5f, shape.touchPointList.get(0).x, 0.001f)
        assertEquals(200.25f, shape.touchPointList.get(0).y, 0.001f)
        assertTrue(shape.touchPointList.get(2).pressure > 0.95f)
    }

    @Test
    fun parsesMultiNoteBackupSkippingFolderEntriesAndPreservingFolderName() {
        val folderId = "11111111111111111111111111111111"
        val noteId = "22222222222222222222222222222222"
        val pageId = "33333333333333333333333333333333"

        val folderMeta = ByteArrayOutputStream().apply {
            writeProtoString(this, 1, folderId)
            writeProtoString(this, 6, "Electrical Engineering")
        }.toByteArray()
        val noteMeta = ByteArrayOutputStream().apply {
            writeProtoString(this, 1, noteId)
            writeProtoString(this, 2, folderId)
            writeProtoString(this, 6, "Circuits 1")
            writeProtoString(this, 20, """{"pageNameList":["$pageId"]}""")
            writeProtoFloat(this, 22, 1860f)
            writeProtoFloat(this, 23, 2480f)
        }.toByteArray()
        val noteTree = ByteArrayOutputStream().apply {
            writeProtoBytes(this, 1, folderMeta)
            writeProtoBytes(this, 1, noteMeta)
        }.toByteArray()

        val archiveBytes = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { zos ->
                putEntry(zos, "note_tree", noteTree)
            }
        }.toByteArray()

        val parsed = BooxNoteImporter.parseNoteArchive(archiveBytes, "Backup")
        assertEquals(1, parsed.size)
        assertEquals("Circuits 1", parsed[0].title)
        assertEquals("Electrical Engineering", parsed[0].folderName)
    }

    @Test
    fun scalesBooxGo103CanvasUniformlyIntoExactIsoA4WithoutClipping() {
        val noteId = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        val pageId = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        val pointsId = "cccccccc-cccc-cccc-cccc-cccccccccccc"
        val strokeId = "dddddddd-dddd-dddd-dddd-dddddddddddd"

        val noteInfoPb = encodeNoteTree(
            noteId = noteId,
            name = "Signals Notes",
            activePagesJson = """{"pageNameList":["$pageId"]}""",
            canvasW = 1860f,
            canvasH = 2480f,
        )
        val shapeContainerPb = encodeShapeContainer(
            strokeUuid = strokeId,
            colorArgb = 0xFF000000L,
            strokeWidth = 0.8f,
            penType = 0L,
            pointsUuid = pointsId,
        )
        val shapeZipBytes = zipSingleEntry("shapes.pb", shapeContainerPb)
        val pointsBinBytes = encodePointsFile(
            pageId = pageId,
            pointsId = pointsId,
            strokeId = strokeId,
            points = listOf(
                Triple(0f, 0f, 2048),
                Triple(1840f, 1240f, 3072),
                Triple(1860f, 2480f, 4095),
            ),
        )

        val archiveBytes = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { zos ->
                putEntry(zos, "$noteId/note/pb/note_info", noteInfoPb)
                putEntry(zos, "$noteId/shape/$pageId#group1#1000.zip", shapeZipBytes)
                putEntry(zos, "$noteId/point/$pageId/$pageId#$pointsId#points", pointsBinBytes)
            }
        }.toByteArray()

        val parsed = BooxNoteImporter.parseNoteArchive(
            zipBytes = archiveBytes,
            fallbackTitle = "Fallback",
            targetWidthPx = 1754,
            targetHeightPx = 2480,
        )
        assertEquals(1, parsed.size)
        val nb = parsed[0]
        assertEquals(1754, nb.canvasWidth)
        assertEquals(2480, nb.canvasHeight)
        val page = nb.pages[0]
        assertEquals(1754, page.width)
        assertEquals(2480, page.height)

        val expectedScale = 1754f / 1860f
        val expectedOffsetY = (2480f - 2480f * expectedScale) * 0.5f

        val shape = page.shapes[0]
        assertEquals(0.8f * expectedScale, shape.strokeWidth, 0.001f)
        val p0 = shape.touchPointList.get(0)
        val p1 = shape.touchPointList.get(1)
        val p2 = shape.touchPointList.get(2)

        assertEquals(0f, p0.x, 0.01f)
        assertEquals(expectedOffsetY, p0.y, 0.01f)

        // Stroke near right edge (x = 1840 in Boox) must fit strictly inside 1754px A4 width and remain centered vertically
        assertEquals(1840f * expectedScale, p1.x, 0.01f)
        assertTrue(p1.x <= 1754f)
        assertEquals(1240f, p1.y, 0.01f)

        // Bottom-right corner of Boox page maps cleanly inside A4 bounds with symmetric vertical margins
        assertEquals(1754f, p2.x, 0.01f)
        assertEquals(2480f - expectedOffsetY, p2.y, 0.01f)
    }

    private fun putEntry(zos: ZipOutputStream, name: String, data: ByteArray) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(data)
        zos.closeEntry()
    }

    private fun zipSingleEntry(name: String, data: ByteArray): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos -> putEntry(zos, name, data) }
        return baos.toByteArray()
    }

    private fun encodePointsFile(
        pageId: String,
        pointsId: String,
        strokeId: String,
        points: List<Triple<Float, Float, Int>>,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val header = ByteBuffer.allocate(76).order(ByteOrder.BIG_ENDIAN)
        header.putInt(1) // version
        header.put(padded36(pageId))
        header.put(padded36(pointsId))
        out.write(header.array())

        val strokeStartAddr = out.size() // 76
        for ((idx, pt) in points.withIndex()) {
            val rec = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN)
            rec.putInt(idx * 10)
            rec.putFloat(pt.first)
            rec.putFloat(pt.second)
            rec.put(5.toByte())
            rec.put((-3).toByte())
            rec.putShort(pt.third.toShort())
            out.write(rec.array())
        }

        val tableStart = out.size()
        val entry = ByteBuffer.allocate(44).order(ByteOrder.BIG_ENDIAN)
        entry.put(padded36(strokeId))
        entry.putInt(strokeStartAddr)
        entry.putInt((points.size shl 4) or 1)
        out.write(entry.array())

        val footer = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN)
        footer.putInt(tableStart)
        out.write(footer.array())
        return out.toByteArray()
    }

    private fun padded36(s: String): ByteArray {
        val raw = s.toByteArray(StandardCharsets.UTF_8)
        val arr = ByteArray(36) { ' '.code.toByte() }
        System.arraycopy(raw, 0, arr, 0, minOf(raw.size, 36))
        return arr
    }

    private fun encodeNoteTree(
        noteId: String,
        name: String,
        activePagesJson: String,
        canvasW: Float,
        canvasH: Float,
    ): ByteArray {
        val meta = ByteArrayOutputStream()
        writeProtoString(meta, 1, noteId)
        writeProtoString(meta, 6, name)
        writeProtoString(meta, 20, activePagesJson)
        writeProtoFloat(meta, 22, canvasW)
        writeProtoFloat(meta, 23, canvasH)

        val tree = ByteArrayOutputStream()
        writeProtoBytes(tree, 1, meta.toByteArray())
        return tree.toByteArray()
    }

    private fun encodeShapeContainer(
        strokeUuid: String,
        colorArgb: Long,
        strokeWidth: Float,
        penType: Long,
        pointsUuid: String,
    ): ByteArray {
        val s = ByteArrayOutputStream()
        writeProtoString(s, 1, strokeUuid)
        writeProtoVarint(s, 4, colorArgb)
        writeProtoFloat(s, 5, strokeWidth)
        writeProtoVarint(s, 12, penType)
        writeProtoString(s, 16, pointsUuid)

        val c = ByteArrayOutputStream()
        writeProtoBytes(c, 1, s.toByteArray())
        return c.toByteArray()
    }

    private fun writeProtoString(out: ByteArrayOutputStream, field: Int, value: String) {
        writeProtoBytes(out, field, value.toByteArray(StandardCharsets.UTF_8))
    }

    private fun writeProtoBytes(out: ByteArrayOutputStream, field: Int, bytes: ByteArray) {
        writeVarint(out, ((field shl 3) or 2).toLong())
        writeVarint(out, bytes.size.toLong())
        out.write(bytes)
    }

    private fun writeProtoVarint(out: ByteArrayOutputStream, field: Int, value: Long) {
        writeVarint(out, ((field shl 3) or 0).toLong())
        writeVarint(out, value)
    }

    private fun writeProtoFloat(out: ByteArrayOutputStream, field: Int, value: Float) {
        writeVarint(out, ((field shl 3) or 5).toLong())
        val bits = java.lang.Float.floatToRawIntBits(value)
        out.write(bits and 0xFF)
        out.write((bits ushr 8) and 0xFF)
        out.write((bits ushr 16) and 0xFF)
        out.write((bits ushr 24) and 0xFF)
    }

    private fun writeVarint(out: ByteArrayOutputStream, v: Long) {
        var x = v
        while ((x and 0x7FL.inv()) != 0L) {
            out.write(((x.toInt() and 0x7F) or 0x80))
            x = x ushr 7
        }
        out.write(x.toInt() and 0x7F)
    }
}
