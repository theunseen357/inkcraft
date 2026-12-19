package com.inkcraft.onyx.data

import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Constant-RAM, zero-dependency ISO PDF 1.4 streaming writer.
 *
 * Unlike Android's `PdfDocument` (which buffers every finished page's full bitmap in RAM until
 * `writeTo()` and easily OOMs on 100–300 page notebooks), this writer streams each JPEG page
 * object straight to the underlying [OutputStream] as soon as it is rendered, keeping only
 * 24 bytes of `xref` offset metadata per page (~3 KB for 128 pages).
 */
class StreamingPdfWriter(outputStream: OutputStream) : Closeable {

    private class CountingOutputStream(private val delegate: OutputStream) : OutputStream() {
        var bytesWritten: Long = 0L
            private set

        override fun write(b: Int) {
            delegate.write(b)
            bytesWritten += 1L
        }

        override fun write(b: ByteArray) {
            delegate.write(b)
            bytesWritten += b.size.toLong()
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            delegate.write(b, off, len)
            bytesWritten += len.toLong()
        }

        override fun flush() {
            delegate.flush()
        }

        override fun close() {
            delegate.close()
        }
    }

    private val out = CountingOutputStream(BufferedOutputStream(outputStream, 64 * 1024))
    private val xrefOffsets = HashMap<Int, Long>()
    private val pageObjectIds = ArrayList<Int>()
    private var nextObjectId: Int = 3 // 1 = Catalog, 2 = Pages
    private var finished: Boolean = false

    init {
        writeAscii("%PDF-1.4\n")
        // Standard 4 high-bit binary comment bytes per PDF 1.4 spec (Section 3.4.1)
        out.write(byteArrayOf(0x25, 0xE2.toByte(), 0xE3.toByte(), 0xCF.toByte(), 0xD3.toByte(), 0x0A))
    }

    val pageCount: Int
        get() = pageObjectIds.size

    /**
     * Streams a single full-bleed JPEG page straight to the output stream and immediately
     * releases all references to [jpegBytes].
     */
    fun addJpegPage(
        pageWidthPt: Int,
        pageHeightPt: Int,
        imageWidthPx: Int,
        imageHeightPx: Int,
        jpegBytes: ByteArray,
    ) {
        check(!finished) { "StreamingPdfWriter already finished" }
        val safeW = pageWidthPt.coerceAtLeast(1)
        val safeH = pageHeightPt.coerceAtLeast(1)
        val safeImgW = imageWidthPx.coerceAtLeast(1)
        val safeImgH = imageHeightPx.coerceAtLeast(1)

        val pageObjId = nextObjectId++
        val imageObjId = nextObjectId++
        val contentObjId = nextObjectId++

        // 1. Image XObject (raw JPEG /DCTDecode stream)
        xrefOffsets[imageObjId] = out.bytesWritten
        writeAscii(
            "$imageObjId 0 obj\n" +
                "<< /Type /XObject /Subtype /Image /Width $safeImgW /Height $safeImgH " +
                "/ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length ${jpegBytes.size} >>\n" +
                "stream\n",
        )
        out.write(jpegBytes)
        writeAscii("\nendstream\nendobj\n")

        // 2. Page content stream placing /Im0 across full MediaBox
        val contentBytes = "q $safeW 0 0 $safeH 0 0 cm /Im0 Do Q\n".toByteArray(StandardCharsets.US_ASCII)
        xrefOffsets[contentObjId] = out.bytesWritten
        writeAscii(
            "$contentObjId 0 obj\n" +
                "<< /Length ${contentBytes.size} >>\n" +
                "stream\n",
        )
        out.write(contentBytes)
        writeAscii("endstream\nendobj\n")

        // 3. Page dictionary
        xrefOffsets[pageObjId] = out.bytesWritten
        writeAscii(
            "$pageObjId 0 obj\n" +
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 $safeW $safeH] " +
                "/Resources << /ProcSet [/PDF /ImageC] /XObject << /Im0 $imageObjId 0 R >> >> " +
                "/Contents $contentObjId 0 R >>\n" +
                "endobj\n",
        )
        pageObjectIds += pageObjId
    }

    /**
     * Adds an empty white page (used as fallback if a notebook has 0 pages or missing source page).
     */
    fun addBlankPage(pageWidthPt: Int = 595, pageHeightPt: Int = 842) {
        check(!finished) { "StreamingPdfWriter already finished" }
        val safeW = pageWidthPt.coerceAtLeast(1)
        val safeH = pageHeightPt.coerceAtLeast(1)
        val pageObjId = nextObjectId++
        xrefOffsets[pageObjId] = out.bytesWritten
        writeAscii(
            "$pageObjId 0 obj\n" +
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 $safeW $safeH] /Resources << >> >>\n" +
                "endobj\n",
        )
        pageObjectIds += pageObjId
    }

    /**
     * Finalizes the PDF by writing `/Pages`, `/Catalog`, the exact byte-offset `xref` table,
     * `trailer`, `startxref`, and `%%EOF`, then flushes the underlying stream.
     */
    fun finish() {
        if (finished) return
        if (pageObjectIds.isEmpty()) {
            addBlankPage()
        }
        finished = true

        // Object 2: /Pages tree
        xrefOffsets[2] = out.bytesWritten
        val kids = pageObjectIds.joinToString(" ") { "$it 0 R" }
        writeAscii(
            "2 0 obj\n" +
                "<< /Type /Pages /Kids [$kids] /Count ${pageObjectIds.size} >>\n" +
                "endobj\n",
        )

        // Object 1: /Catalog root
        xrefOffsets[1] = out.bytesWritten
        writeAscii(
            "1 0 obj\n" +
                "<< /Type /Catalog /Pages 2 0 R >>\n" +
                "endobj\n",
        )

        // Cross-reference table (each entry strictly 20 bytes per ISO 32000-1)
        val totalObjects = nextObjectId
        val xrefStart = out.bytesWritten
        writeAscii("xref\n0 $totalObjects\n")
        writeAscii("0000000000 65535 f \n")
        for (objId in 1 until totalObjects) {
            val offset = xrefOffsets[objId] ?: 0L
            writeAscii(String.format(Locale.US, "%010d 00000 n \n", offset))
        }

        writeAscii(
            "trailer\n" +
                "<< /Size $totalObjects /Root 1 0 R >>\n" +
                "startxref\n" +
                "$xrefStart\n" +
                "%%EOF\n",
        )
        out.flush()
    }

    override fun close() {
        out.flush()
    }

    private fun writeAscii(text: String) {
        out.write(text.toByteArray(StandardCharsets.US_ASCII))
    }
}
