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
    private const val SYNC_INDEX_PREFS_NAME = "notes_alt_sync_index_prefs"
    private const val KEY_NOTEBOOK_FOLDER_URI = "notebook_folder_uri"
    private const val KEY_PDF_EXPORT_FOLDER_URI = "pdf_export_folder_uri"
    private const val KEY_AUTO_EXPORT_PDF = "auto_export_pdf_on_save"

    data class TreeArchiveEntry(
        val subfolderName: String?,
        val fileName: String,
        val docUri: Uri,
    )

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
        return writeFileInSubfolder(context, treeUri, null, fileName, mimeType, writer)
    }

    /**
     * Creates or overwrites a file inside an optional subfolder of a SAF tree URI.
     * Creates the subfolder automatically if it does not yet exist.
     */
    fun writeFileInSubfolder(
        context: Context,
        treeUri: Uri,
        subfolderName: String?,
        fileName: String,
        mimeType: String,
        writer: (OutputStream) -> Unit,
    ): Uri {
        val resolver = context.contentResolver
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val parentDocId = if (subfolderName.isNullOrBlank()) {
            rootDocId
        } else {
            findOrCreateSubfolderDocId(context, treeUri, rootDocId, subfolderName)
        }
        val existingUri = findChildDocumentInParent(context, treeUri, parentDocId, fileName)
        val targetUri = existingUri ?: run {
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

    fun findSubfolderDocId(context: Context, treeUri: Uri, parentDocId: String, folderName: String): String? {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        return runCatching {
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val docId = c.getString(0) ?: continue
                    val name = c.getString(1) ?: continue
                    val mime = c.getString(2) ?: ""
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR &&
                        name.equals(folderName, ignoreCase = true)
                    ) {
                        return@use docId
                    }
                }
                null
            }
        }.getOrNull()
    }

    private fun findOrCreateSubfolderDocId(
        context: Context,
        treeUri: Uri,
        parentDocId: String,
        folderName: String,
    ): String {
        findSubfolderDocId(context, treeUri, parentDocId, folderName)?.let { return it }
        val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
        val created = DocumentsContract.createDocument(
            context.contentResolver,
            parentDocUri,
            DocumentsContract.Document.MIME_TYPE_DIR,
            folderName,
        ) ?: throw IllegalStateException("Could not create folder $folderName")
        return DocumentsContract.getDocumentId(created)
    }

    private fun findChildDocumentInParent(
        context: Context,
        treeUri: Uri,
        parentDocId: String,
        displayName: String,
    ): Uri? {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        return runCatching {
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val docId = c.getString(0) ?: continue
                    val name = c.getString(1) ?: continue
                    val mime = c.getString(2) ?: ""
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) continue
                    if (name.equals(displayName, ignoreCase = true)) {
                        return@use DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    }
                }
                null
            }
        }.getOrNull()
    }

    fun deleteFileInSubfolder(
        context: Context,
        treeUri: Uri,
        subfolderName: String?,
        fileName: String,
    ) {
        val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return
        val parentDocId = if (subfolderName.isNullOrBlank()) {
            rootDocId
        } else {
            findSubfolderDocId(context, treeUri, rootDocId, subfolderName) ?: return
        }
        val childUri = findChildDocumentInParent(context, treeUri, parentDocId, fileName) ?: return
        runCatching { DocumentsContract.deleteDocument(context.contentResolver, childUri) }
        if (!subfolderName.isNullOrBlank()) {
            deleteSubfolderIfEmpty(context, treeUri, parentDocId)
        }
    }

    private fun deleteSubfolderIfEmpty(context: Context, treeUri: Uri, dirDocId: String) {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirDocId)
        val projection = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
        val hasChildren = runCatching {
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
                c.moveToFirst()
            } ?: true
        }.getOrDefault(true)
        if (!hasChildren) {
            val dirUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, dirDocId)
            runCatching { DocumentsContract.deleteDocument(context.contentResolver, dirUri) }
        }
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

    /**
     * Recursively lists matching files in the root of [treeUri] and inside its subfolders (up to depth 2).
     */
    fun listFilesRecursiveInTree(
        context: Context,
        treeUri: Uri,
        requiredSuffixes: Collection<String>,
    ): List<TreeArchiveEntry> {
        val out = mutableListOf<TreeArchiveEntry>()
        val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: return out
        collectFilesRecursive(context, treeUri, rootDocId, null, requiredSuffixes, 0, out)
        return out
    }

    private fun collectFilesRecursive(
        context: Context,
        treeUri: Uri,
        parentDocId: String,
        currentSubfolder: String?,
        requiredSuffixes: Collection<String>,
        depth: Int,
        out: MutableList<TreeArchiveEntry>,
    ) {
        if (depth > 2) return
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        val subDirs = mutableListOf<Pair<String, String>>()
        runCatching {
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val docId = c.getString(0) ?: continue
                    val name = c.getString(1) ?: continue
                    val mime = c.getString(2) ?: ""
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (!name.startsWith(".")) {
                            subDirs += docId to name
                        }
                        continue
                    }
                    if (requiredSuffixes.isNotEmpty() &&
                        requiredSuffixes.none { suffix -> name.endsWith(suffix, ignoreCase = true) }
                    ) {
                        continue
                    }
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    out += TreeArchiveEntry(currentSubfolder, name, docUri)
                }
            }
        }
        for ((subDocId, subName) in subDirs) {
            val nextFolder = currentSubfolder ?: subName
            collectFilesRecursive(context, treeUri, subDocId, nextFolder, requiredSuffixes, depth + 1, out)
        }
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
        val matches = listFilesRecursiveInTree(context, treeUri, suffixes)
        for (entry in matches) {
            runCatching { DocumentsContract.deleteDocument(context.contentResolver, entry.docUri) }
        }
    }

    // ---- Synced Notebook Location Index (maps notebookId -> (subfolderName, fileName)) ----

    fun getSyncedNotebookLocation(context: Context, notebookId: String): Pair<String?, String>? {
        val raw = syncIndexPrefs(context).getString(notebookId, null) ?: return null
        val sep = raw.indexOf('\n')
        if (sep < 0) return null to raw
        val folder = raw.substring(0, sep).takeIf { it.isNotEmpty() }
        val file = raw.substring(sep + 1)
        return if (file.isBlank()) null else (folder to file)
    }

    fun setSyncedNotebookLocation(
        context: Context,
        notebookId: String,
        subfolderName: String?,
        fileName: String,
    ) {
        val encoded = "${subfolderName.orEmpty()}\n$fileName"
        syncIndexPrefs(context).edit().putString(notebookId, encoded).apply()
    }

    fun clearSyncedNotebookLocation(context: Context, notebookId: String) {
        syncIndexPrefs(context).edit().remove(notebookId).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun syncIndexPrefs(context: Context) =
        context.applicationContext.getSharedPreferences(SYNC_INDEX_PREFS_NAME, Context.MODE_PRIVATE)
}
