package com.inkcraft.onyx.data

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import java.io.File
import java.io.FileOutputStream
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Thread-safe PDF page renderer with an in-memory LRU cache and high-resolution (300 PPI)
 * partial crop ("Snip") support for copying textbook questions & diagrams into notes.
 */
object PdfPageRenderer {

    private val lock = Any()

    // Up to ~32 MB of cached rendered PDF page bitmaps
    private val bitmapCache = object : LruCache<String, Bitmap>(32 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return (value.allocationByteCount / 1024).coerceAtLeast(1)
        }
    }

    fun getPageCount(pdfPath: String): Int {
        synchronized(lock) {
            val file = File(pdfPath)
            if (!file.exists()) return 0
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    return renderer.pageCount
                }
            }
        }
    }

    /**
     * Renders a PDF page centered (aspect-fit) inside a white canvas of [targetWidth] x [targetHeight].
     */
    fun renderPageFit(
        pdfPath: String,
        pageIndex: Int,
        targetWidth: Int,
        targetHeight: Int,
    ): Bitmap? {
        if (targetWidth <= 0 || targetHeight <= 0 || pageIndex < 0) return null
        val key = "$pdfPath#$pageIndex#${targetWidth}x$targetHeight"
        synchronized(lock) {
            bitmapCache.get(key)?.let { cached ->
                if (!cached.isRecycled) return cached
            }
            val file = File(pdfPath)
            if (!file.exists()) return null
            val out = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
            out.density = Bitmap.DENSITY_NONE
            out.eraseColor(Color.WHITE)
            try {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    PdfRenderer(pfd).use { renderer ->
                        if (pageIndex >= renderer.pageCount) return out
                        renderer.openPage(pageIndex).use { page ->
                            val scale = min(
                                targetWidth.toFloat() / page.width.toFloat(),
                                targetHeight.toFloat() / page.height.toFloat(),
                            )
                            val drawW = page.width * scale
                            val drawH = page.height * scale
                            val dx = (targetWidth - drawW) / 2f
                            val dy = (targetHeight - drawH) / 2f

                            val matrix = Matrix().apply {
                                postScale(scale, scale)
                                postTranslate(dx, dy)
                            }
                            page.render(out, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        }
                    }
                }
                bitmapCache.put(key, out)
                return out
            } catch (t: Throwable) {
                t.printStackTrace()
                out.recycle()
                return null
            }
        }
    }

    /**
     * Returns the aspect-fit PDF content rectangle inside [targetWidth] x [targetHeight],
     * used by the PDF Snip overlay so normalized crop coordinates map 1:1 to PDF coordinates.
     */
    fun computePageFitRect(
        pdfPath: String,
        pageIndex: Int,
        targetWidth: Int,
        targetHeight: Int,
    ): RectF {
        synchronized(lock) {
            val file = File(pdfPath)
            if (!file.exists() || targetWidth <= 0 || targetHeight <= 0) {
                return RectF(0f, 0f, targetWidth.toFloat(), targetHeight.toFloat())
            }
            try {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    PdfRenderer(pfd).use { renderer ->
                        if (pageIndex !in 0 until renderer.pageCount) {
                            return RectF(0f, 0f, targetWidth.toFloat(), targetHeight.toFloat())
                        }
                        renderer.openPage(pageIndex).use { page ->
                            val scale = min(
                                targetWidth.toFloat() / page.width.toFloat(),
                                targetHeight.toFloat() / page.height.toFloat(),
                            )
                            val drawW = page.width * scale
                            val drawH = page.height * scale
                            val dx = (targetWidth - drawW) / 2f
                            val dy = (targetHeight - drawH) / 2f
                            return RectF(dx, dy, dx + drawW, dy + drawH)
                        }
                    }
                }
            } catch (_: Throwable) {
                return RectF(0f, 0f, targetWidth.toFloat(), targetHeight.toFloat())
            }
        }
    }

    /**
     * Crops a razor-sharp 300 PPI snippet directly from the PDF page using normalized [0..1] crop coords,
     * and writes it as a PNG to [destFile].
     */
    fun renderSnipToFile(
        pdfPath: String,
        pageIndex: Int,
        normLeft: Float,
        normTop: Float,
        normRight: Float,
        normBottom: Float,
        destFile: File,
        highResLongEdgePx: Int = 2600,
    ): Pair<Int, Int>? {
        val l = normLeft.coerceIn(0f, 0.99f)
        val t = normTop.coerceIn(0f, 0.99f)
        val r = normRight.coerceIn(l + 0.01f, 1f)
        val b = normBottom.coerceIn(t + 0.01f, 1f)

        synchronized(lock) {
            val file = File(pdfPath)
            if (!file.exists()) return null
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    if (pageIndex !in 0 until renderer.pageCount) return null
                    renderer.openPage(pageIndex).use { page ->
                        val pdfScale = highResLongEdgePx.toFloat() / maxOf(page.width, page.height).toFloat()
                        val fullW = (page.width * pdfScale).roundToInt().coerceAtLeast(1)
                        val fullH = (page.height * pdfScale).roundToInt().coerceAtLeast(1)

                        val cropX = (l * fullW).roundToInt().coerceIn(0, fullW - 1)
                        val cropY = (t * fullH).roundToInt().coerceIn(0, fullH - 1)
                        val cropW = ((r - l) * fullW).roundToInt().coerceIn(1, fullW - cropX)
                        val cropH = ((b - t) * fullH).roundToInt().coerceIn(1, fullH - cropY)

                        val out = Bitmap.createBitmap(cropW, cropH, Bitmap.Config.ARGB_8888)
                        out.eraseColor(Color.WHITE)
                        try {
                            val matrix = Matrix().apply {
                                postScale(pdfScale, pdfScale)
                                postTranslate(-cropX.toFloat(), -cropY.toFloat())
                            }
                            page.render(out, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                            FileOutputStream(destFile).use { fos ->
                                out.compress(Bitmap.CompressFormat.PNG, 100, fos)
                            }
                            return cropW to cropH
                        } finally {
                            out.recycle()
                        }
                    }
                }
            }
        }
    }

    fun drawPdfPageOnCanvas(
        canvas: Canvas,
        pdfPath: String,
        pageIndex: Int,
        targetWidth: Int,
        targetHeight: Int,
    ): Boolean {
        val bmp = renderPageFit(pdfPath, pageIndex, targetWidth, targetHeight) ?: return false
        if (bmp.isRecycled) return false
        val dst = RectF(0f, 0f, targetWidth.toFloat(), targetHeight.toFloat())
        canvas.drawBitmap(bmp, null, dst, Paint(Paint.FILTER_BITMAP_FLAG))
        return true
    }

    /**
     * Concatenates pages from two or more distinct PDF files into a single clean PDF [destFile],
     * rendering and recycling strictly one page at a time so memory stays constant even for large PDFs.
     */
    fun mergePdfPagesToFile(
        sourcePages: List<Pair<String, Int>>,
        destFile: File,
        onPageDone: ((Int, Int) -> Unit)? = null,
    ): Boolean {
        if (sourcePages.isEmpty()) return false
        val total = sourcePages.size
        val pdfDoc = PdfDocument()
        try {
            for ((outIdx, pair) in sourcePages.withIndex()) {
                val (srcPath, srcPageIdx) = pair
                val srcFile = File(srcPath)
                if (!srcFile.exists() || srcPageIdx < 0) {
                    val info = PdfDocument.PageInfo.Builder(595, 842, outIdx + 1).create()
                    val blank = pdfDoc.startPage(info)
                    blank.canvas.drawColor(Color.WHITE)
                    pdfDoc.finishPage(blank)
                    onPageDone?.invoke(outIdx + 1, total)
                    continue
                }
                ParcelFileDescriptor.open(srcFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    PdfRenderer(pfd).use { renderer ->
                        if (srcPageIdx !in 0 until renderer.pageCount) {
                            val info = PdfDocument.PageInfo.Builder(595, 842, outIdx + 1).create()
                            val blank = pdfDoc.startPage(info)
                            blank.canvas.drawColor(Color.WHITE)
                            pdfDoc.finishPage(blank)
                        } else {
                            renderer.openPage(srcPageIdx).use { srcPage ->
                                val ptW = srcPage.width.coerceAtLeast(1)
                                val ptH = srcPage.height.coerceAtLeast(1)
                                // Render at ~200 DPI (clamped <= 2000px long edge) for crisp E-Ink reading with low RAM
                                val maxEdge = maxOf(ptW, ptH).toFloat()
                                val renderScale = (1650f / maxEdge).coerceIn(1.25f, 2.75f)
                                val bmpW = (ptW * renderScale).roundToInt().coerceAtLeast(1)
                                val bmpH = (ptH * renderScale).roundToInt().coerceAtLeast(1)
                                val bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                                bmp.eraseColor(Color.WHITE)
                                try {
                                    val m = Matrix().apply { postScale(renderScale, renderScale) }
                                    srcPage.render(bmp, null, m, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                                    val info = PdfDocument.PageInfo.Builder(ptW, ptH, outIdx + 1).create()
                                    val outPage = pdfDoc.startPage(info)
                                    outPage.canvas.drawBitmap(
                                        bmp,
                                        null,
                                        RectF(0f, 0f, ptW.toFloat(), ptH.toFloat()),
                                        Paint(Paint.FILTER_BITMAP_FLAG),
                                    )
                                    pdfDoc.finishPage(outPage)
                                } finally {
                                    bmp.recycle()
                                }
                            }
                        }
                    }
                }
                onPageDone?.invoke(outIdx + 1, total)
            }
            destFile.parentFile?.mkdirs()
            FileOutputStream(destFile).use { fos -> pdfDoc.writeTo(fos) }
            return true
        } catch (t: Throwable) {
            runCatching { destFile.delete() }
            throw t
        } finally {
            pdfDoc.close()
        }
    }

    fun evictPdf(pdfPath: String) {
        synchronized(lock) {
            val snap = bitmapCache.snapshot()
            for (k in snap.keys) {
                if (k.startsWith("$pdfPath#")) {
                    bitmapCache.remove(k)
                }
            }
        }
    }

    fun clearMemoryCache() {
        synchronized(lock) {
            bitmapCache.evictAll()
        }
    }
}
