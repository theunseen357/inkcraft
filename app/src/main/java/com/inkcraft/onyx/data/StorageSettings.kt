package com.inkcraft.onyx.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import java.io.OutputStream
import java.net.URLDecoder

/**
 * Persists user-selected default storage locations using Android's Storage Access Framework (SAF):
 *  1) Default Notebook Save Folder (auto-syncs portable `.notesalt` notebook backups + restores `.notesalt` & legacy `.inkcraft`).
 *  2) Default PDF Export Folder (1-tap direct PDF export + optional auto-export on save).
 */
object StorageSettings {

    private const val PREFS_NAME = "inkcraft_storage_prefs"
    private const val KEY_NOTEBOOK_FOLDER_URI = "notebook_folder_uri"
    private const val KEY_PDF_EXPORT_FOLDER_URI = "pdf_export_folder_uri"
    private const val KEY_AUTO_EXPORT_PDF = "auto_export_pdf_on_save"

    fun getNotebookFolderUri(context: Context): Uri? {
        val raw = prefs(context).getString(KEY_NOTEBOOK_FOLDER_URI, null) ?: return null
        val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
        return if (hasPersistedWriteAccess(context, uri)) uri else null
    }

    fun getNotebookFolderUriRaw(context: Context): String? {
        return prefs(context).getString(KEY_NOTEBOOK_FOLDER_URI, null)
    }

    fun setNotebookFolderUri(context: Context, treeUri: Uri?) {
        if (treeUri != null) {
            persistTreePermission(context, treeUri)
            prefs(context).edit().putString(KEY_NOTEBOOK_FOLDER_URI, treeUri.toString()).apply()
        } else {
            prefs(context).edit().remove(KEY_NOTEBOOK_FOLDER_URI).apply()
        }
    }

    fun getPdfExportFolderUri(context: Context): Uri? {
        val raw = prefs(context).getString(KEY_PDF_EXPORT_FOLDER_URI, null) ?: return null
        val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
        return if (hasPersistedWriteAccess(context, uri)) uri else null
    }

    fun getPdfExportFolderUriRaw(context: Context): String? {
        return prefs(context).getString(KEY_PDF_EXPORT_FOLDER_URI, null)
    }

    fun setPdfExportFolderUri(context: Context, treeUri: Uri?) {
        if (treeUri != null) {
            persistTreePermission(context, treeUri)
            prefs(context).edit().putString(KEY_PDF_EXPORT_FOLDER_URI, treeUri.toString()).apply()
        } else {
            prefs(context).edit().remove(KEY_PDF_EXPORT_FOLDER_URI).apply()
        }
    }

    fun isAutoExportPdfEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_AUTO_EXPORT_PDF, false)
    }

    fun setAutoExportPdfEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_EXPORT_PDF, enabled).apply()
    }

    fun getNotebookFolderLabel(context: Context): String {
        val uri = getNotebookFolderUri(context) ?: return "App Storage (Default)"
        return formatTreeUriForDisplay(uri.toString())
    }

    fun getPdfExportFolderLabel(context: Context): String {
        val uri = getPdfExportFolderUri(context) ?: return "Ask Every Time (Default)"
        return formatTreeUriForDisplay(uri.toString())
    }

    /**
     * Pure Kotlin formatter converting a SAF tree URI into a clean readable folder path.
     */
    fun formatTreeUriForDisplay(uriString: String?): String {
        if (uriString.isNullOrBlank()) return "App Storage (Default)"
        val decoded = runCatching { URLDecoder.decode(uriString, "UTF-8") }.getOrDefault(uriString)
        val treeMarker = "/tree/"
        val idx = decoded.indexOf(treeMarker)
        if (idx < 0) return decoded
        var tail = decoded.substring(idx + treeMarker.length)
        val docMarker = "/document/"
        val docIdx = tail.indexOf(docMarker)
        if (docIdx >= 0) {
            tail = tail.substring(0, docIdx)
        }
        val colonIdx = tail.indexOf(':')
        if (colonIdx < 0) return tail.ifBlank { "Selected Folder" }
        val volume = tail.substring(0, colonIdx)
        val relPath = tail.substring(colonIdx + 1).trim('/')
        return when {
            volume.equals("primary", ignoreCase = true) && relPath.isEmpty() -> "Internal Storage (Root)"
            volume.equals("primary", ignoreCase = true) -> "Internal Storage / $relPath"
            relPath.isEmpty() -> "External ($volume)"
            else -> "External ($volume) / $relPath"
        }
    }

    fun hasPersistedWriteAccess(context: Context, treeUri: Uri): Boolean {
        val target = treeUri.toString()
        return runCatching {
            context.contentResolver.persistedUriPermissions.any { perm ->
                perm.uri.toString() == target && perm.isReadPermission && perm.isWritePermission
            }
        }.getOrDefault(false)
    }

    private fun persistTreePermission(context: Context, treeUri: Uri) {
        runCatching {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(treeUri, flags)
        }
    }

    /**
     * Creates or overwrites a file inside a SAF tree URI cleanly without creating duplicate "(1)" copies.
     */
    fun writeFileInTree(
        context: Context,
        treeUri: Uri,
        fileName: String,
        mimeType: String,
        writer: (OutputStream) -> Unit,
    ): Uri {
        val resolver = context.contentResolver
        val existingUri = findChildDocument(context, treeUri, fileName)
        val targetUri = existingUri ?: run {
            val parentDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
            DocumentsContract.createDocument(resolver, parentDocUri, mimeType, fileName)
                ?: throw IllegalStateException("Could not create $fileName in selected folder")
        }
        val outStream = resolver.openOutputStream(targetUri, "wt")
            ?: resolver.openOutputStream(targetUri)
            ?: throw IllegalStateException("Could not open output stream for $fileName")
        outStream.use { out ->
            writer(out)
            out.flush()
        }
        return targetUri
    }

    fun findChildDocument(context: Context, treeUri: Uri, displayName: String): Uri? {
        return listFilesInTree(context, treeUri, null)
            .firstOrNull { it.first.equals(displayName, ignoreCase = true) }
            ?.second
    }

    fun listFilesInTree(
        context: Context,
        treeUri: Uri,
        requiredSuffix: String?,
    ): List<Pair<String, Uri>> {
        val suffixes = if (requiredSuffix != null) listOf(requiredSuffix) else emptyList()
        return listFilesInTree(context, treeUri, suffixes)
    }

    fun listFilesInTree(
        context: Context,
        treeUri: Uri,
        requiredSuffixes: Collection<String>,
    ): List<Pair<String, Uri>> {
        val out = mutableListOf<Pair<String, Uri>>()
        val parentDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: return out
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        runCatching {
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val docId = c.getString(0) ?: continue
                    val name = c.getString(1) ?: continue
                    val mime = c.getString(2) ?: ""
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) continue
                    if (requiredSuffixes.isNotEmpty() &&
                        requiredSuffixes.none { suffix -> name.endsWith(suffix, ignoreCase = true) }
                    ) {
                        continue
                    }
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    out += name to docUri
                }
            }
        }
        return out
    }

    fun deleteFilesMatchingSuffixInTree(
        context: Context,
        treeUri: Uri,
        suffix: String,
    ) {
        deleteFilesMatchingSuffixesInTree(context, treeUri, listOf(suffix))
    }

    fun deleteFilesMatchingSuffixesInTree(
        context: Context,
        treeUri: Uri,
        suffixes: Collection<String>,
    ) {
        val matches = listFilesInTree(context, treeUri, suffixes)
        for ((_, docUri) in matches) {
            runCatching { DocumentsContract.deleteDocument(context.contentResolver, docUri) }
        }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
