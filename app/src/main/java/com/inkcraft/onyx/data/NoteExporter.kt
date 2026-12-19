package com.inkcraft.onyx.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.net.Uri
import com.inkcraft.onyx.model.PageImage
import com.inkcraft.onyx.model.PageRecord
import com.inkcraft.onyx.model.PageTemplate
import com.inkcraft.onyx.model.PdfExportQuality
import com.inkcraft.onyx.model.TemplateRenderer
import com.inkcraft.onyx.pen.helper.RendererHelper
import com.inkcraft.onyx.pen.shape.Shape
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt

/**
 * Exports pages to PNG or full notebooks (including PDF backgrounds, images/snips, and Onyx Shapes)
 * to crisp multi-page PDF files (both for Sharing and Save As) at user-chosen sharpness presets.
 */
object NoteExporter {

    private const val DEFAULT_EXPORT_W = 1754
    private const val DEFAULT_EXPORT_H = 2480
    private const val ISO_A4_PDF_WIDTH_PT = 595

    fun exportPagePng(
        context: Context,
        notebookTitle: String,
        pageIndex: Int,
        template: PageTemplate,
        pdfPath: String?,
        pdfPageIndex: Int,
        images: List<PageImage>,
        shapes: List<Shape>,
        widthPx: Int,
        heightPx: Int,
    ): File {
        val w = if (widthPx > 0) widthPx else DEFAULT_EXPORT_W
        val h = if (heightPx > 0) heightPx else DEFAULT_EXPORT_H
        val bitmap = renderPageBitmap(w, h, template, pdfPath, pdfPageIndex, images, shapes)
        try {
            val dir = File(context.cacheDir, "exports").apply { mkdirs() }
            val safeName = sanitizeFilename(notebookTitle)
            val file = File(dir, "${safeName}_page_${pageIndex + 1}.png")
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            return file
        } finally {
            bitmap.recycle()
        }
    }

    fun exportNotebookPdfToTree(
        context: Context,
        repository: NoteRepository,
        notebookId: String,
        notebookTitle: String,
        fallbackWidthPx: Int,
        fallbackHeightPx: Int,
        treeUri: Uri,
        quality: PdfExportQuality = AppUiPrefs.getPdfExportQuality(context),
    ): String {
        val safeName = sanitizeFilename(notebookTitle)
        val fileName = "$safeName.pdf"
        val nb = repository.getNotebook(notebookId)
        val folderSubdir = NotebookArchiveCodec.cleanFolderName(repository.getFolderNameById(nb?.folderId))
        val pdf = buildNotebookPdfDocument(repository, notebookId, fallbackWidthPx, fallbackHeightPx, quality)
        try {
            StorageSettings.writeFileInSubfolder(
                context = context,
                treeUri = treeUri,
                subfolderName = folderSubdir,
                fileName = fileName,
                mimeType = "application/pdf",
            ) { out ->
                pdf.writeTo(out)
            }
        } finally {
            pdf.close()
        }
        return if (folderSubdir != null) "$folderSubdir/$fileName" else fileName
    }

    fun exportNotebookPdf(
        context: Context,
        repository: NoteRepository,
        notebookId: String,
        notebookTitle: String,
        fallbackWidthPx: Int,
        fallbackHeightPx: Int,
        destinationUri: Uri? = null,
        quality: PdfExportQuality = AppUiPrefs.getPdfExportQuality(context),
    ): File? {
        val pdf = buildNotebookPdfDocument(repository, notebookId, fallbackWidthPx, fallbackHeightPx, quality)
        try {
            if (destinationUri != null) {
                context.contentResolver.openOutputStream(destinationUri)?.use { out ->
                    pdf.writeTo(out)
                } ?: throw IllegalStateException("Cannot write to selected PDF destination")
                return null
            }

            val dir = File(context.cacheDir, "exports").apply { mkdirs() }
            val safeName = sanitizeFilename(notebookTitle)
            val file = File(dir, "$safeName.pdf")
            FileOutputStream(file).use { out ->
                pdf.writeTo(out)
            }
            return file
        } finally {
            pdf.close()
        }
    }

    private fun buildNotebookPdfDocument(
        repository: NoteRepository,
        notebookId: String,
        fallbackWidthPx: Int,
        fallbackHeightPx: Int,
        quality: PdfExportQuality,
    ): PdfDocument {
        val nb = repository.getNotebook(notebookId)
        val pdfPath = nb?.pdfPath
        val pages: List<PageRecord> = repository.listPages(notebookId)
        val pdf = PdfDocument()
        pages.forEachIndexed { idx, page ->
            val w = when {
                page.widthPx > 0 -> page.widthPx
                fallbackWidthPx > 0 -> fallbackWidthPx
                else -> DEFAULT_EXPORT_W
            }
            val h = when {
                page.heightPx > 0 -> page.heightPx
                fallbackHeightPx > 0 -> fallbackHeightPx
                else -> DEFAULT_EXPORT_H
            }
            // Standard ISO 216 A4 physical page size (595 x 842 pt) preserving exact aspect ratio
            val pdfW = ISO_A4_PDF_WIDTH_PT
            val pdfH = (pdfW * (h.toFloat() / w.toFloat())).roundToInt().coerceAtLeast(400)
            val (renderW, renderH) = PdfExportQuality.computeRenderDimensions(w, h, quality)

            val pageInfo = PdfDocument.PageInfo.Builder(pdfW, pdfH, idx + 1).create()
            val pdfPage = pdf.startPage(pageInfo)
            val shapes = repository.loadPageShapes(page.id)
            val images = repository.listPageImages(page.id)
            val tapes = repository.listPageTapes(page.id)
            val fullBitmap = renderPageBitmap(
                w,
                h,
                page.template,
                pdfPath,
                page.pdfPageIndex,
                images,
                shapes,
                tapes = tapes,
            )
            val exportBitmap = if (renderW != fullBitmap.width || renderH != fullBitmap.height) {
                try {
                    Bitmap.createScaledBitmap(fullBitmap, renderW, renderH, true)
                } finally {
                    fullBitmap.recycle()
                }
            } else {
                fullBitmap
            }
            try {
                val dst = RectF(0f, 0f, pdfW.toFloat(), pdfH.toFloat())
                pdfPage.canvas.drawBitmap(exportBitmap, null, dst, Paint(Paint.FILTER_BITMAP_FLAG))
            } finally {
                exportBitmap.recycle()
            }
            pdf.finishPage(pdfPage)
        }
        return pdf
    }

    internal fun renderPageBitmap(
        width: Int,
        height: Int,
        template: PageTemplate,
        pdfPath: String?,
        pdfPageIndex: Int,
        images: List<PageImage>,
        shapes: List<Shape>,
        colorExport: Boolean = true,
        tapes: List<com.inkcraft.onyx.model.StudyTape> = emptyList(),
    ): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.density = Bitmap.DENSITY_NONE
        val canvas = Canvas(bitmap)

        val drewPdf = if (!pdfPath.isNullOrBlank() && pdfPageIndex >= 0) {
            PdfPageRenderer.drawPdfPageOnCanvas(canvas, pdfPath, pdfPageIndex, width, height)
        } else {
            false
        }
        if (!drewPdf) {
            TemplateRenderer.drawTemplate(canvas, width, height, template, null)
        }

        // Draw placed images & PDF snips underneath ink
        val imgPaint = Paint(Paint.FILTER_BITMAP_FLAG)
        for (img in images) {
            val f = File(img.filePath)
            if (!f.exists()) continue
            val bmp = BitmapFactory.decodeFile(f.absolutePath) ?: continue
            try {
                val dst = RectF(img.x, img.y, img.x + img.width, img.y + img.height)
                canvas.drawBitmap(bmp, null, dst, imgPaint)
            } finally {
                bmp.recycle()
            }
        }

        // Draw all native Onyx ink shapes on top
        val helper = RendererHelper()
        val ctx = helper.renderContext
        ctx.bitmap = bitmap
        ctx.canvas = canvas
        ctx.viewPoint = Point(0, 0)
        ctx.isColorExport = colorExport

        for (shape in com.inkcraft.onyx.model.ShapeLayerOrder.orderedForRender(shapes)) {
            shape.isTransparent = false
            shape.render(ctx)
        }
        if (tapes.isNotEmpty()) {
            com.inkcraft.onyx.model.StudyTapeRenderer.drawStudyTapes(canvas, tapes, true)
        }
        return bitmap
    }

    private fun sanitizeFilename(raw: String): String {
        return NotebookArchiveCodec.sanitizeFileSegment(raw, "Notes Alternative")
    }
}
