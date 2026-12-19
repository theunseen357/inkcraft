package com.inkcraft.onyx.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import android.graphics.RectF
import android.net.Uri
import com.inkcraft.onyx.model.PageImage
import com.inkcraft.onyx.model.PageRecord
import com.inkcraft.onyx.model.PageTemplate
import com.inkcraft.onyx.model.PdfExportQuality
import com.inkcraft.onyx.model.TemplateRenderer
import com.inkcraft.onyx.pen.helper.RendererHelper
import com.inkcraft.onyx.pen.shape.Shape
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Exports pages to PNG or full notebooks (including PDF backgrounds, images/snips, and Onyx Shapes)
 * to crisp multi-page PDF files (both for Sharing, QR transfer, and Save As) using a constant-RAM
 * page-by-page [StreamingPdfWriter] so even 150–500 page notebooks export smoothly without OOM.
 */
object NoteExporter {

    class ExportCancelledException : RuntimeException("Export cancelled")

    data class SavedPdfExportResult(
        val serveFile: File?,
        val savedRelativePath: String,
        val folderDisplayLabel: String,
    ) {
        val fullSavedDisplayPath: String
            get() = "$folderDisplayLabel / $savedRelativePath"
    }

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
        isCancelled: (() -> Boolean)? = null,
        onProgress: ((donePages: Int, totalPages: Int) -> Unit)? = null,
    ): String {
        val safeName = sanitizeFilename(notebookTitle)
        val fileName = "$safeName.pdf"
        val nb = repository.getNotebook(notebookId)
        val folderSubdir = NotebookArchiveCodec.cleanFolderName(repository.getFolderNameById(nb?.folderId))
        try {
            StorageSettings.writeFileInSubfolder(
                context = context,
                treeUri = treeUri,
                subfolderName = folderSubdir,
                fileName = fileName,
                mimeType = "application/pdf",
            ) { out ->
                writeNotebookPdfStreaming(
                    repository = repository,
                    notebookId = notebookId,
                    fallbackWidthPx = fallbackWidthPx,
                    fallbackHeightPx = fallbackHeightPx,
                    quality = quality,
                    outputStream = out,
                    isCancelled = isCancelled,
                    onProgress = onProgress,
                )
            }
        } catch (cancelled: ExportCancelledException) {
            runCatching { StorageSettings.deleteFileInSubfolder(context, treeUri, folderSubdir, fileName) }
            throw cancelled
        }
        return if (folderSubdir != null) "$folderSubdir/$fileName" else fileName
    }

    /**
     * Exports [notebookId] directly into the user's chosen Default PDF Export Folder (if set)
     * OR the public `Documents/Notes Alternative` folder, ALWAYS mirroring the notebook's folder
     * hierarchy (`<Folder>/<Title>.pdf`) so exported PDFs are easy to locate and manage manually.
     */
    fun exportNotebookPdfToOrganizedFolder(
        context: Context,
        repository: NoteRepository,
        notebookId: String,
        notebookTitle: String,
        fallbackWidthPx: Int,
        fallbackHeightPx: Int,
        quality: PdfExportQuality = AppUiPrefs.getPdfExportQuality(context),
        isCancelled: (() -> Boolean)? = null,
        onProgress: ((donePages: Int, totalPages: Int) -> Unit)? = null,
    ): SavedPdfExportResult {
        val customTreeUri = StorageSettings.getPdfExportFolderUri(context)
        val folderLabel = StorageSettings.getPdfExportFolderLabel(context)
        if (customTreeUri != null) {
            val relPath = exportNotebookPdfToTree(
                context = context,
                repository = repository,
                notebookId = notebookId,
                notebookTitle = notebookTitle,
                fallbackWidthPx = fallbackWidthPx,
                fallbackHeightPx = fallbackHeightPx,
                treeUri = customTreeUri,
                quality = quality,
                isCancelled = isCancelled,
                onProgress = onProgress,
            )
            return SavedPdfExportResult(null, relPath, folderLabel)
        }

        val safeName = sanitizeFilename(notebookTitle)
        val fileName = "$safeName.pdf"
        val nb = repository.getNotebook(notebookId)
        val folderSubdir = NotebookArchiveCodec.cleanFolderName(repository.getFolderNameById(nb?.folderId))
        val relPath = try {
            StorageSettings.writeFileInDefaultPublicPdfFolder(
                context = context,
                subfolderName = folderSubdir,
                fileName = fileName,
                mimeType = "application/pdf",
            ) { out ->
                writeNotebookPdfStreaming(
                    repository = repository,
                    notebookId = notebookId,
                    fallbackWidthPx = fallbackWidthPx,
                    fallbackHeightPx = fallbackHeightPx,
                    quality = quality,
                    outputStream = out,
                    isCancelled = isCancelled,
                    onProgress = onProgress,
                )
            }
        } catch (cancelled: ExportCancelledException) {
            runCatching { StorageSettings.deleteFileInDefaultPublicPdfFolder(context, folderSubdir, fileName) }
            throw cancelled
        }
        return SavedPdfExportResult(null, relPath, folderLabel)
    }

    /**
     * Exports [notebookId] for QR transfer:
     *  1) Streams the PDF once into a temporary serving file (constant ~15 MB RAM),
     *  2) Saves a clean, folder-mirrored local copy into the user's chosen Default PDF Folder
     *     (or `Documents/Notes Alternative/<Folder>/<Title>.pdf`),
     *  3) Returns the temporary serving file so [QrShareSheetHelper] can serve it over local Wi-Fi
     *     and immediately delete the temp cache file when the QR dialog closes (leaving zero hidden cache bloat).
     */
    fun exportNotebookPdfForQr(
        context: Context,
        repository: NoteRepository,
        notebookId: String,
        notebookTitle: String,
        fallbackWidthPx: Int,
        fallbackHeightPx: Int,
        quality: PdfExportQuality = AppUiPrefs.getPdfExportQuality(context),
        isCancelled: (() -> Boolean)? = null,
        onProgress: ((donePages: Int, totalPages: Int) -> Unit)? = null,
    ): SavedPdfExportResult {
        cleanupStaleTempQrExports(context)
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val safeName = sanitizeFilename(notebookTitle)
        val fileName = "$safeName.pdf"
        val tempServeFile = File(dir, "qr_${UUID.randomUUID()}.pdf")
        try {
            FileOutputStream(tempServeFile).use { out ->
                writeNotebookPdfStreaming(
                    repository = repository,
                    notebookId = notebookId,
                    fallbackWidthPx = fallbackWidthPx,
                    fallbackHeightPx = fallbackHeightPx,
                    quality = quality,
                    outputStream = out,
                    isCancelled = isCancelled,
                    onProgress = onProgress,
                )
            }
            if (isCancelled?.invoke() == true) {
                throw ExportCancelledException()
            }

            // Copy finished PDF into the user's chosen/default organized folder
            val nb = repository.getNotebook(notebookId)
            val folderSubdir = NotebookArchiveCodec.cleanFolderName(repository.getFolderNameById(nb?.folderId))
            val customTreeUri = StorageSettings.getPdfExportFolderUri(context)
            val folderLabel = StorageSettings.getPdfExportFolderLabel(context)
            val savedRelPath = if (customTreeUri != null) {
                StorageSettings.writeFileInSubfolder(
                    context = context,
                    treeUri = customTreeUri,
                    subfolderName = folderSubdir,
                    fileName = fileName,
                    mimeType = "application/pdf",
                ) { out -> copyFileToStream(tempServeFile, out) }
                if (folderSubdir != null) "$folderSubdir/$fileName" else fileName
            } else {
                StorageSettings.writeFileInDefaultPublicPdfFolder(
                    context = context,
                    subfolderName = folderSubdir,
                    fileName = fileName,
                    mimeType = "application/pdf",
                ) { out -> copyFileToStream(tempServeFile, out) }
            }
            return SavedPdfExportResult(
                serveFile = tempServeFile,
                savedRelativePath = savedRelPath,
                folderDisplayLabel = folderLabel,
            )
        } catch (t: Throwable) {
            runCatching { tempServeFile.delete() }
            throw t
        }
    }

    private fun copyFileToStream(src: File, out: OutputStream) {
        FileInputStream(src).use { input ->
            val buf = ByteArray(64 * 1024)
            var n = input.read(buf)
            while (n > 0) {
                out.write(buf, 0, n)
                n = input.read(buf)
            }
        }
    }

    private fun cleanupStaleTempQrExports(context: Context) {
        val dir = File(context.cacheDir, "exports")
        if (!dir.exists()) return
        val cutoff = System.currentTimeMillis() - 2 * 3_600_000L
        dir.listFiles()?.forEach { f ->
            if (f.isFile && f.name.startsWith("qr_") && f.lastModified() < cutoff) {
                runCatching { f.delete() }
            }
        }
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
        isCancelled: (() -> Boolean)? = null,
        onProgress: ((donePages: Int, totalPages: Int) -> Unit)? = null,
    ): File? {
        if (destinationUri != null) {
            context.contentResolver.openOutputStream(destinationUri)?.use { out ->
                writeNotebookPdfStreaming(
                    repository = repository,
                    notebookId = notebookId,
                    fallbackWidthPx = fallbackWidthPx,
                    fallbackHeightPx = fallbackHeightPx,
                    quality = quality,
                    outputStream = out,
                    isCancelled = isCancelled,
                    onProgress = onProgress,
                )
            } ?: throw IllegalStateException("Cannot write to selected PDF destination")
            return null
        }

        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val safeName = sanitizeFilename(notebookTitle)
        val finalFile = File(dir, "$safeName.pdf")
        val tmpFile = File(dir, "$safeName.pdf.tmp")
        try {
            FileOutputStream(tmpFile).use { out ->
                writeNotebookPdfStreaming(
                    repository = repository,
                    notebookId = notebookId,
                    fallbackWidthPx = fallbackWidthPx,
                    fallbackHeightPx = fallbackHeightPx,
                    quality = quality,
                    outputStream = out,
                    isCancelled = isCancelled,
                    onProgress = onProgress,
                )
            }
            if (finalFile.exists()) finalFile.delete()
            if (!tmpFile.renameTo(finalFile)) {
                tmpFile.copyTo(finalFile, overwrite = true)
                tmpFile.delete()
            }
            return finalFile
        } catch (t: Throwable) {
            runCatching { tmpFile.delete() }
            throw t
        }
    }

    private fun jpegQualityForPreset(quality: PdfExportQuality): Int {
        return when (quality) {
            PdfExportQuality.COMPACT -> 86
            PdfExportQuality.STANDARD -> 90
            PdfExportQuality.SHARP -> 93
            PdfExportQuality.ULTRA -> 96
        }
    }

    private fun writeNotebookPdfStreaming(
        repository: NoteRepository,
        notebookId: String,
        fallbackWidthPx: Int,
        fallbackHeightPx: Int,
        quality: PdfExportQuality,
        outputStream: OutputStream,
        isCancelled: (() -> Boolean)?,
        onProgress: ((donePages: Int, totalPages: Int) -> Unit)?,
    ) {
        val nb = repository.getNotebook(notebookId)
        val pdfPath = nb?.pdfPath
        val pages: List<PageRecord> = repository.listPages(notebookId)
        val totalPages = pages.size.coerceAtLeast(1)
        val jpegQuality = jpegQualityForPreset(quality)
        val writer = StreamingPdfWriter(outputStream)
        val jpegBuf = ByteArrayOutputStream(128 * 1024)

        pages.forEachIndexed { idx, page ->
            if (isCancelled?.invoke() == true) {
                throw ExportCancelledException()
            }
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
            val imgW: Int
            val imgH: Int
            val jpegBytes: ByteArray
            try {
                imgW = exportBitmap.width
                imgH = exportBitmap.height
                jpegBuf.reset()
                exportBitmap.compress(Bitmap.CompressFormat.JPEG, jpegQuality, jpegBuf)
                jpegBytes = jpegBuf.toByteArray()
            } finally {
                exportBitmap.recycle()
            }
            writer.addJpegPage(
                pageWidthPt = pdfW,
                pageHeightPt = pdfH,
                imageWidthPx = imgW,
                imageHeightPx = imgH,
                jpegBytes = jpegBytes,
            )
            onProgress?.invoke(idx + 1, totalPages)
        }
        writer.finish()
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
