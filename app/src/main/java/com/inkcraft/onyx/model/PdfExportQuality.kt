package com.inkcraft.onyx.model

import java.util.Locale
import kotlin.math.roundToInt

/**
 * User-selectable PDF export sharpness / resolution presets controlling both visual clarity
 * and exported PDF file size, plus a fast pure-Kotlin size estimator for live preview before export.
 */
enum class PdfExportQuality(
    val id: String,
    val label: String,
    val dpiLabel: String,
    val description: String,
    val targetWidthPx: Int,
    val sizeFactor: Float,
) {
    COMPACT(
        id = "compact",
        label = "Compact",
        dpiLabel = "100 DPI",
        description = "Smallest file — great for Moodle & messaging limits",
        targetWidthPx = 826,
        sizeFactor = 0.28f,
    ),
    STANDARD(
        id = "standard",
        label = "Standard",
        dpiLabel = "150 DPI",
        description = "Balanced sharpness and file size",
        targetWidthPx = 1240,
        sizeFactor = 0.54f,
    ),
    SHARP(
        id = "sharp",
        label = "Sharp",
        dpiLabel = "220 DPI",
        description = "Crisp equations, diagrams & fine handwriting",
        targetWidthPx = 1550,
        sizeFactor = 0.80f,
    ),
    ULTRA(
        id = "ultra",
        label = "Ultra",
        dpiLabel = "300 PPI",
        description = "Native Go 10.3 maximum clarity (largest file)",
        targetWidthPx = 1754,
        sizeFactor = 1.00f,
    ),
    ;

    data class PageComplexityStats(
        val isPdfPage: Boolean,
        val shapesBlobBytes: Int,
        val imageCount: Int,
        val totalImageBytes: Long,
    )

    fun stepSharper(): PdfExportQuality {
        val all = values()
        return all[(ordinal + 1).coerceAtMost(all.lastIndex)]
    }

    fun stepLessSharp(): PdfExportQuality {
        val all = values()
        return all[(ordinal - 1).coerceAtLeast(0)]
    }

    companion object {
        private const val PDF_OVERHEAD_BYTES = 16_384L
        private const val MIN_ESTIMATED_BYTES = 24_576L

        fun fromId(raw: String?): PdfExportQuality {
            return values().firstOrNull { it.id.equals(raw, ignoreCase = true) } ?: STANDARD
        }

        /**
         * Computes the raster bitmap dimensions for a page exported at [quality],
         * preserving exact page aspect ratio and never upscaling beyond [pageWidthPx].
         */
        fun computeRenderDimensions(
            pageWidthPx: Int,
            pageHeightPx: Int,
            quality: PdfExportQuality,
        ): Pair<Int, Int> {
            val safeW = if (pageWidthPx > 0) pageWidthPx else 1754
            val safeH = if (pageHeightPx > 0) pageHeightPx else 2480
            val renderW = minOf(safeW, quality.targetWidthPx).coerceAtLeast(400)
            val renderH = (renderW.toFloat() * (safeH.toFloat() / safeW.toFloat()))
                .roundToInt()
                .coerceAtLeast(400)
            return renderW to renderH
        }

        /**
         * Estimates the exported PDF file size in bytes from lightweight per-page complexity metadata
         * (PDF background flag, raw stroke blob size, and embedded image count/bytes).
         */
        fun estimatePdfBytes(
            pages: List<PageComplexityStats>,
            quality: PdfExportQuality,
        ): Long {
            if (pages.isEmpty()) return MIN_ESTIMATED_BYTES
            var total = PDF_OVERHEAD_BYTES.toDouble()
            for (p in pages) {
                val baseUltra = if (p.isPdfPage) {
                    480_000L + ((p.shapesBlobBytes.toLong() * 3L) / 2L).coerceAtMost(260_000L)
                } else {
                    115_000L + (p.shapesBlobBytes.toLong() * 3L).coerceAtMost(360_000L)
                }
                val imgUltra = if (p.imageCount > 0) {
                    (p.imageCount * 160_000L + p.totalImageBytes / 2L)
                        .coerceAtMost(p.imageCount * 550_000L)
                } else {
                    0L
                }
                total += (baseUltra + imgUltra).toDouble() * quality.sizeFactor.toDouble()
            }
            return total.toLong().coerceAtLeast(MIN_ESTIMATED_BYTES)
        }

        fun formatFileSize(bytes: Long): String {
            val safe = bytes.coerceAtLeast(0L)
            return when {
                safe < 1024L * 1024L -> "${(safe / 1024L).coerceAtLeast(1L)} KB"
                safe < 10L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", safe / (1024.0 * 1024.0))
                else -> String.format(Locale.US, "%.1f MB", safe / (1024.0 * 1024.0))
            }
        }
    }
}
