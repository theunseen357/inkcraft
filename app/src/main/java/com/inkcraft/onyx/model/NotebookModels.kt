package com.inkcraft.onyx.model

data class FolderRecord(
    val id: String,
    val name: String,
    val createdAt: Long,
    val notebookCount: Int = 0,
)

data class NotebookRecord(
    val id: String,
    val folderId: String?,
    val title: String,
    val defaultTemplate: PageTemplate,
    val createdAt: Long,
    val updatedAt: Long,
    val pageCount: Int = 1,
    val pdfPath: String? = null,
) {
    val isPdfNotebook: Boolean
        get() = !pdfPath.isNullOrBlank()
}

data class PageRecord(
    val id: String,
    val notebookId: String,
    val pageIndex: Int,
    val template: PageTemplate,
    val widthPx: Int,
    val heightPx: Int,
    val updatedAt: Long,
    val pdfPageIndex: Int = -1,
) {
    val isPdfPage: Boolean
        get() = pdfPageIndex >= 0
}

data class PageImage(
    val id: String,
    val pageId: String,
    val filePath: String,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val zOrder: Int = 0,
)
