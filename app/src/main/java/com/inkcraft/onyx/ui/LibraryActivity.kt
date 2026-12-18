package com.inkcraft.onyx.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.inkcraft.onyx.BuildConfig
import com.inkcraft.onyx.R
import com.inkcraft.onyx.data.AppUiPrefs
import com.inkcraft.onyx.data.AppUpdateManager
import com.inkcraft.onyx.data.BooxNoteImporter
import com.inkcraft.onyx.data.NoteExporter
import com.inkcraft.onyx.data.NoteRepository
import com.inkcraft.onyx.data.NotebookThumbnailCache
import com.inkcraft.onyx.data.StorageSettings
import com.inkcraft.onyx.databinding.ActivityLibraryBinding
import com.inkcraft.onyx.databinding.DialogNewNotebookBinding
import com.inkcraft.onyx.databinding.DialogStorageSettingsBinding
import com.inkcraft.onyx.databinding.ItemFolderCardBinding
import com.inkcraft.onyx.databinding.ItemNotebookCardBinding
import com.inkcraft.onyx.model.FolderRecord
import com.inkcraft.onyx.model.NotebookRecord
import com.inkcraft.onyx.model.PageTemplate
import com.onyx.android.sdk.api.device.epd.EpdController
import com.onyx.android.sdk.api.device.epd.UpdateMode
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class LibraryActivity : AppCompatActivity() {

    private enum class LibraryFilter {
        ALL,
        NOTEBOOKS,
        PDFS,
        FOLDERS,
    }

    private sealed class GridEntry {
        data class FolderEntry(val folder: FolderRecord) : GridEntry()
        data class NotebookEntry(val notebook: NotebookRecord) : GridEntry()
    }

    private lateinit var binding: ActivityLibraryBinding
    private lateinit var repository: NoteRepository

    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var allFolders: List<FolderRecord> = emptyList()
    private var entries: List<GridEntry> = emptyList()
    private var activeFolder: FolderRecord? = null
    private var activeFilter: LibraryFilter = LibraryFilter.ALL
    private var searchQuery: String = ""

    private val gridAdapter = LibraryGridAdapter()
    private val dateFormat = SimpleDateFormat("MMM d, HH:mm", Locale.US)

    private val pdfPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            val name = queryDisplayName(uri) ?: "PDF Document"
            importPdfUri(uri, name)
        }
    }

    private val booxNotePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            val name = queryDisplayName(uri) ?: "Boox Note"
            if (name.lowercase(Locale.US).endsWith(".pdf")) {
                importPdfUri(uri, name)
            } else {
                importBooxNoteUri(uri, name.removeSuffix(".note").removeSuffix(".zip"))
            }
        }
    }

    private val storagePermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            scanDeviceBooxFolder()
        } else {
            Toast.makeText(
                this,
                "Storage permission needed to scan /sdcard/note — or pick a .note file directly",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private val pickNotebookFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri: Uri? ->
        if (uri != null) {
            StorageSettings.setNotebookFolderUri(this, uri)
            onNotebookFolderSelected()
        }
    }

    private val pickPdfExportFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri: Uri? ->
        if (uri != null) {
            StorageSettings.setPdfExportFolderUri(this, uri)
            Toast.makeText(
                this,
                "Default PDF export folder: ${StorageSettings.getPdfExportFolderLabel(this)}",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private var pendingExportNotebook: NotebookRecord? = null
    private var availableUpdate: AppUpdateManager.ReleaseInfo? = null
    private var pendingDownloadedApk: File? = null
    private var appliedUiScale: AppUiPrefs.UiScale = AppUiPrefs.UiScale.LARGE
    private val updateExecutor = Executors.newSingleThreadExecutor()

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppUiPrefs.wrapContextForUiScale(newBase))
    }

    private val savePdfDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/pdf"),
    ) { uri: Uri? ->
        val nb = pendingExportNotebook
        pendingExportNotebook = null
        if (uri != null && nb != null) {
            exportNotebookPdfToCustomUri(nb, uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appliedUiScale = AppUiPrefs.getUiScale(this)
        binding = ActivityLibraryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        FullscreenHelper.applyFullscreen(this)

        repository = NoteRepository.getInstance(this)
        repository.ensureStarterNotebook()

        val widthDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        val spanCount = (widthDp / 190f).toInt().coerceIn(3, 5)
        binding.libraryGrid.layoutManager = GridLayoutManager(this, spanCount)
        binding.libraryGrid.adapter = gridAdapter

        binding.btnFolderBack.setOnClickListener { openFolder(null) }
        binding.txtCrumbRoot.setOnClickListener { openFolder(null) }
        binding.btnImportMenu.setOnClickListener { showImportOptionsDialog() }
        binding.btnNewFolder.setOnClickListener { showCreateFolderDialog() }
        binding.btnNewNotebook.setOnClickListener { showCreateNotebookDialog() }
        binding.btnLibrarySettings.setOnClickListener { showStorageSettingsDialog() }
        binding.btnEmptyCreate.setOnClickListener { showCreateNotebookDialog() }
        binding.btnUpdateNow.setOnClickListener {
            availableUpdate?.let { showUpdateAvailableDialog(it) }
        }
        binding.btnDismissUpdate.setOnClickListener {
            binding.updateBanner.visibility = View.GONE
        }

        binding.tabAll.setOnClickListener { selectFilter(LibraryFilter.ALL) }
        binding.tabNotebooks.setOnClickListener { selectFilter(LibraryFilter.NOTEBOOKS) }
        binding.tabPdfs.setOnClickListener { selectFilter(LibraryFilter.PDFS) }
        binding.tabFolders.setOnClickListener { selectFilter(LibraryFilter.FOLDERS) }

        binding.editSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString()?.trim().orEmpty()
                binding.btnClearSearch.visibility = if (searchQuery.isNotEmpty()) View.VISIBLE else View.GONE
                reloadData()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        binding.btnClearSearch.setOnClickListener { binding.editSearch.setText("") }

        syncFilterTabsUi()
        autoCheckGitHubUpdates()
    }

    override fun onResume() {
        super.onResume()
        if (appliedUiScale != AppUiPrefs.getUiScale(this)) {
            recreate()
            return
        }
        FullscreenHelper.applyFullscreen(this)
        reloadData()
        val pendingApk = pendingDownloadedApk
        if (pendingApk != null && pendingApk.exists() && packageManager.canRequestPackageInstalls()) {
            pendingDownloadedApk = null
            AppUpdateManager.launchApkInstaller(this, pendingApk)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) FullscreenHelper.applyFullscreen(this)
    }

    override fun onDestroy() {
        ioExecutor.shutdown()
        updateExecutor.shutdown()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (activeFolder != null) {
            openFolder(null)
        } else {
            super.onBackPressed()
        }
    }

    private fun selectFilter(filter: LibraryFilter) {
        if (activeFilter == filter) return
        activeFilter = filter
        syncFilterTabsUi()
        reloadData()
        runCatching { EpdController.invalidate(binding.root, UpdateMode.DU) }
    }

    private fun syncFilterTabsUi() {
        val black = ContextCompat.getColor(this, R.color.black)
        val muted = ContextCompat.getColor(this, R.color.eink_muted)

        fun styleTab(label: TextView, line: View, selected: Boolean) {
            label.setTextColor(if (selected) black else muted)
            label.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
            line.visibility = if (selected) View.VISIBLE else View.INVISIBLE
        }

        styleTab(binding.tabAllLabel, binding.tabAllLine, activeFilter == LibraryFilter.ALL)
        styleTab(binding.tabNotebooksLabel, binding.tabNotebooksLine, activeFilter == LibraryFilter.NOTEBOOKS)
        styleTab(binding.tabPdfsLabel, binding.tabPdfsLine, activeFilter == LibraryFilter.PDFS)
        styleTab(binding.tabFoldersLabel, binding.tabFoldersLine, activeFilter == LibraryFilter.FOLDERS)
    }

    private fun setStatusBanner(msg: String?) {
        if (msg.isNullOrBlank()) {
            binding.txtStatusBanner.visibility = View.GONE
        } else {
            binding.txtStatusBanner.text = msg
            binding.txtStatusBanner.visibility = View.VISIBLE
        }
    }

    private fun openFolder(folder: FolderRecord?) {
        activeFolder = folder
        reloadData()
    }

    private fun reloadData() {
        allFolders = repository.listFolders()
        if (activeFolder != null && allFolders.none { it.id == activeFolder?.id }) {
            activeFolder = null
        }

        val folder = activeFolder
        val inFolder = folder != null
        binding.btnFolderBack.visibility = if (inFolder) View.VISIBLE else View.GONE
        binding.editorialTabsContainer.visibility = if (inFolder) View.GONE else View.VISIBLE
        binding.breadcrumbContainer.visibility = if (inFolder) View.VISIBLE else View.GONE
        binding.txtHeaderTitle.text = folder?.name ?: getString(R.string.app_name)
        binding.txtCrumbFolder.text = folder?.name ?: ""

        val q = searchQuery.lowercase(Locale.US)
        val newEntries = mutableListOf<GridEntry>()

        val allNotebooks = if (folder == null) {
            repository.listNotebooks(null)
        } else {
            repository.listNotebooks(folder.id)
        }

        val deviceLabel = run {
            val model = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
            if (model.contains("Go10", true) || model.contains("Go 10", true)) "Boox Go 10.3" else model
        }
        binding.txtHeaderSubtitle.text = if (folder == null) {
            val nbCount = allNotebooks.size
            val nbWord = if (nbCount == 1) "1 notebook" else "$nbCount notebooks"
            val flCount = allFolders.size
            val flWord = if (flCount == 1) "1 folder" else "$flCount folders"
            "$deviceLabel  •  $nbWord  •  $flWord"
        } else {
            val countWord = if (allNotebooks.size == 1) "1 notebook" else "${allNotebooks.size} notebooks"
            "Folder  •  $countWord"
        }

        if (folder == null) {
            val includeFolders = activeFilter == LibraryFilter.ALL || activeFilter == LibraryFilter.FOLDERS
            if (includeFolders) {
                for (f in allFolders) {
                    if (q.isEmpty() || f.name.lowercase(Locale.US).contains(q)) {
                        newEntries += GridEntry.FolderEntry(f)
                    }
                }
            }

            if (activeFilter != LibraryFilter.FOLDERS) {
                for (nb in allNotebooks) {
                    val matchesTab = when (activeFilter) {
                        LibraryFilter.ALL -> q.isNotEmpty() || nb.folderId == null
                        LibraryFilter.NOTEBOOKS -> !nb.isPdfNotebook
                        LibraryFilter.PDFS -> nb.isPdfNotebook
                        LibraryFilter.FOLDERS -> false
                    }
                    if (matchesTab && (q.isEmpty() || nb.title.lowercase(Locale.US).contains(q))) {
                        newEntries += GridEntry.NotebookEntry(nb)
                    }
                }
            }
        } else {
            for (nb in allNotebooks) {
                if (q.isEmpty() || nb.title.lowercase(Locale.US).contains(q)) {
                    newEntries += GridEntry.NotebookEntry(nb)
                }
            }
        }

        entries = newEntries
        gridAdapter.notifyDataSetChanged()

        val empty = entries.isEmpty()
        binding.emptyState.visibility = if (empty) View.VISIBLE else View.GONE
        binding.emptyHint.text = when {
            q.isNotEmpty() -> "No matching items"
            activeFilter == LibraryFilter.PDFS && folder == null -> "No PDF notebooks yet"
            activeFilter == LibraryFilter.FOLDERS && folder == null -> "No folders yet"
            else -> "No notebooks here yet"
        }
        binding.emptySubhint.text = when {
            q.isNotEmpty() -> "Try a different search term."
            activeFilter == LibraryFilter.PDFS && folder == null -> "Tap Import to open a PDF and write directly on it."
            activeFilter == LibraryFilter.FOLDERS && folder == null -> "Tap Folder to organize your notes."
            else -> "Create a fresh notebook or import a PDF to begin."
        }
        binding.btnEmptyCreate.visibility =
            if (q.isNotEmpty() || (folder == null && activeFilter == LibraryFilter.FOLDERS)) View.GONE else View.VISIBLE
    }

    private fun openNotebook(notebook: NotebookRecord) {
        val intent = Intent(this, NoteEditorActivity::class.java)
            .putExtra(NoteEditorActivity.EXTRA_NOTEBOOK_ID, notebook.id)
        startActivity(intent)
    }

    // ---- Combined Import Menu (PDF + Boox Notes) ----

    private fun showImportOptionsDialog() {
        val options = arrayOf(
            "Import PDF Document...",
            "Import Boox Notes (.note / Scan Device)...",
        )
        AlertDialog.Builder(this)
            .setTitle("Import")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> pdfPickerLauncher.launch(arrayOf("application/pdf"))
                    1 -> showImportBooxNotesDialog()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---- PDF Import ----

    private fun importPdfUri(uri: Uri, title: String) {
        setStatusBanner("Importing PDF \"$title\"...")
        ioExecutor.execute {
            try {
                val nb = repository.importPdfNotebook(uri, null, title, activeFolder?.id)
                mainHandler.post {
                    setStatusBanner(null)
                    reloadData()
                    openNotebook(nb)
                }
            } catch (t: Throwable) {
                t.printStackTrace()
                mainHandler.post {
                    setStatusBanner(null)
                    Toast.makeText(this, "PDF import failed: ${t.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    // ---- Boox Notes Import (.note archives & /sdcard/note scanner) ----

    private fun showImportBooxNotesDialog() {
        val options = arrayOf(
            "Scan Device Boox Folder (/note & /note/backup/local)",
            "Pick Boox .note or PDF File...",
            "How to Export from Boox Notes App",
        )
        AlertDialog.Builder(this)
            .setTitle("Import Existing Boox Notes")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> requestScanDeviceBooxFolder()
                    1 -> booxNotePickerLauncher.launch(arrayOf("*/*"))
                    2 -> {
                        AlertDialog.Builder(this)
                            .setTitle("Importing from Boox Notes")
                            .setMessage(
                                "Android isolates Boox Notes' private database, so to import your existing Boox notebooks as editable notes:\n\n" +
                                    "1. In Boox Notes, open Menu → Backup & Restore → Local Backup (creates a .note archive in /note/backup/local/ containing ALL your notes).\n" +
                                    "2. Or open any notebook in Boox Notes → Share/Export → Export as .note (or PDF).\n" +
                                    "3. Come back here and tap \"Scan Device Boox Folder\" or \"Pick Boox .note File\"!",
                            )
                            .setPositiveButton("Got it", null)
                            .show()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun requestScanDeviceBooxFolder() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE)
            == PackageManager.PERMISSION_GRANTED
        ) {
            scanDeviceBooxFolder()
        } else {
            storagePermLauncher.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    private fun scanDeviceBooxFolder() {
        setStatusBanner("Scanning device for Boox .note backups & exports...")
        ioExecutor.execute {
            val found = BooxNoteImporter.scanDeviceBooxFiles()
            mainHandler.post {
                setStatusBanner(null)
                if (found.isEmpty()) {
                    AlertDialog.Builder(this)
                        .setTitle("No Boox .note Files Found")
                        .setMessage(
                            "No .note files or Boox PDFs were found in /note or /note/backup/local.\n\n" +
                                "Tip: Open Boox Notes → Options → Backup & Restore → Local Backup, then scan again or pick the file manually.",
                        )
                        .setPositiveButton("Pick File Manually") { _, _ ->
                            booxNotePickerLauncher.launch(arrayOf("*/*"))
                        }
                        .setNegativeButton("Close", null)
                        .show()
                } else {
                    val labels = found.map { it.displayLabel }.toTypedArray()
                    AlertDialog.Builder(this)
                        .setTitle("Found ${found.size} Boox Note File(s)")
                        .setItems(labels) { _, which ->
                            val item = found[which]
                            if (item.isNoteArchive) {
                                importBooxNoteFile(item.file)
                            } else {
                                importPdfFile(item.file)
                            }
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
            }
        }
    }

    private fun importPdfFile(file: File) {
        setStatusBanner("Importing \"${file.name}\"...")
        ioExecutor.execute {
            try {
                val nb = repository.importPdfNotebook(null, file, file.nameWithoutExtension, activeFolder?.id)
                mainHandler.post {
                    setStatusBanner(null)
                    reloadData()
                    openNotebook(nb)
                }
            } catch (t: Throwable) {
                t.printStackTrace()
                mainHandler.post {
                    setStatusBanner(null)
                    Toast.makeText(this, "Import failed: ${t.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun importBooxNoteFile(file: File) {
        setStatusBanner("Parsing Boox .note archive \"${file.name}\"...")
        ioExecutor.execute {
            try {
                val parsed = BooxNoteImporter.parseFromFile(file)
                persistParsedBooxNotebooks(parsed, file.name)
            } catch (t: Throwable) {
                t.printStackTrace()
                mainHandler.post {
                    setStatusBanner(null)
                    Toast.makeText(this, "Could not parse .note file: ${t.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun importBooxNoteUri(uri: Uri, fallbackName: String) {
        setStatusBanner("Parsing Boox .note archive...")
        ioExecutor.execute {
            try {
                val parsed = BooxNoteImporter.parseFromUri(this, uri, fallbackName)
                persistParsedBooxNotebooks(parsed, fallbackName)
            } catch (t: Throwable) {
                t.printStackTrace()
                mainHandler.post {
                    setStatusBanner(null)
                    Toast.makeText(this, "Could not parse .note file: ${t.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun persistParsedBooxNotebooks(
        parsed: List<BooxNoteImporter.ParsedBooxNotebook>,
        sourceLabel: String,
    ) {
        if (parsed.isEmpty()) {
            mainHandler.post {
                setStatusBanner(null)
                Toast.makeText(
                    this,
                    "No Boox notebooks found inside $sourceLabel. Try exporting as .note or PDF from Boox Notes.",
                    Toast.LENGTH_LONG,
                ).show()
            }
            return
        }
        val targetFolderId = activeFolder?.id ?: if (parsed.size > 1) {
            repository.findOrCreateFolder("Boox Notes").id
        } else {
            null
        }
        val createdList = mutableListOf<NotebookRecord>()
        for (bn in parsed) {
            val pageData = bn.pages.map { p -> p.shapes to (p.width to p.height) }
            createdList += repository.createNotebookWithPages(
                title = bn.title,
                folderId = targetFolderId,
                template = PageTemplate.BLANK,
                pagesShapes = pageData,
            )
        }
        mainHandler.post {
            setStatusBanner(null)
            reloadData()
            Toast.makeText(
                this,
                "Imported ${createdList.size} Boox notebook(s)!",
                Toast.LENGTH_LONG,
            ).show()
            if (createdList.size == 1) {
                openNotebook(createdList.first())
            }
        }
    }

    // ---- Folders & Notebooks CRUD + Paper Editorial Sheets ----

    private fun showCreateFolderDialog() {
        val input = EditText(this).apply {
            hint = "Folder name"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        }
        AlertDialog.Builder(this)
            .setTitle("New Folder")
            .setView(wrapDialogPadding(input))
            .setPositiveButton("Create") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    repository.createFolder(name)
                    reloadData()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showFolderMenu(folder: FolderRecord) {
        val actions = arrayOf("Open Folder", "Rename", "Delete")
        AlertDialog.Builder(this)
            .setTitle(folder.name)
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> openFolder(folder)
                    1 -> showRenameFolderDialog(folder)
                    2 -> {
                        AlertDialog.Builder(this)
                            .setTitle("Delete Folder")
                            .setMessage("Delete \"${folder.name}\"? Notebooks inside will move to Library.")
                            .setPositiveButton("Delete") { _, _ ->
                                repository.deleteFolder(folder.id)
                                if (activeFolder?.id == folder.id) activeFolder = null
                                reloadData()
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                }
            }
            .show()
    }

    private fun showRenameFolderDialog(folder: FolderRecord) {
        val input = EditText(this).apply {
            setText(folder.name)
            setSelection(folder.name.length)
        }
        AlertDialog.Builder(this)
            .setTitle("Rename Folder")
            .setView(wrapDialogPadding(input))
            .setPositiveButton("Save") { _, _ ->
                repository.renameFolder(folder.id, input.text.toString())
                reloadData()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showCreateNotebookDialog() {
        var chosenTemplate = AppUiPrefs.getDefaultTemplate(this)
        var chosenScrollMode = com.inkcraft.onyx.model.NotebookScrollMode.PAGED
        val sheetBinding = DialogNewNotebookBinding.inflate(layoutInflater)
        val dialog = EditorialSheetHelper.createSheetDialog(this, sheetBinding.root, maxWidthDp = 540)

        fun syncFlowSegments() {
            EditorialSheetHelper.styleSegment(
                sheetBinding.segFlowPaged,
                chosenScrollMode == com.inkcraft.onyx.model.NotebookScrollMode.PAGED,
            )
            EditorialSheetHelper.styleSegment(
                sheetBinding.segFlowContinuous,
                chosenScrollMode == com.inkcraft.onyx.model.NotebookScrollMode.CONTINUOUS,
            )
        }
        sheetBinding.segFlowPaged.setOnClickListener {
            chosenScrollMode = com.inkcraft.onyx.model.NotebookScrollMode.PAGED
            syncFlowSegments()
            EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
        }
        sheetBinding.segFlowContinuous.setOnClickListener {
            chosenScrollMode = com.inkcraft.onyx.model.NotebookScrollMode.CONTINUOUS
            syncFlowSegments()
            EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
        }
        syncFlowSegments()

        EditorialSheetHelper.populateTemplatePicker(
            inflater = layoutInflater,
            container = sheetBinding.templateCardsContainer,
            initialSelection = chosenTemplate,
        ) { tpl ->
            chosenTemplate = tpl
            EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
        }

        sheetBinding.btnCancelNewNb.setOnClickListener { dialog.dismiss() }
        sheetBinding.btnCreateNewNb.setOnClickListener {
            val title = sheetBinding.editNotebookTitle.text.toString().trim().ifEmpty { "Untitled Notebook" }
            val created = repository.createNotebook(title, activeFolder?.id, chosenTemplate, chosenScrollMode)
            dialog.dismiss()
            reloadData()
            openNotebook(created)
        }
        dialog.show()
    }

    private fun showNotebookMenu(notebook: NotebookRecord) {
        val options = arrayOf("Open", "Export to PDF", "Rename", "Move to Folder", "Delete")
        AlertDialog.Builder(this)
            .setTitle(notebook.title)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> openNotebook(notebook)
                    1 -> exportNotebookPdfFromLibrary(notebook)
                    2 -> showRenameNotebookDialog(notebook)
                    3 -> showMoveNotebookDialog(notebook)
                    4 -> {
                        AlertDialog.Builder(this)
                            .setTitle("Delete Notebook")
                            .setMessage("Permanently delete \"${notebook.title}\" and all its pages?")
                            .setPositiveButton("Delete") { _, _ ->
                                repository.deleteNotebook(notebook.id)
                                NotebookThumbnailCache.invalidateNotebook(this, notebook.id)
                                reloadData()
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                }
            }
            .show()
    }

    // ---- Paper Editorial Storage & Export Locations Sheet ----

    private fun showStorageSettingsDialog() {
        val sheetBinding = DialogStorageSettingsBinding.inflate(layoutInflater)
        val dialog = EditorialSheetHelper.createSheetDialog(this, sheetBinding.root, maxWidthDp = 540)

        fun syncSheetState() {
            val hasCustomNb = StorageSettings.getNotebookFolderUri(this) != null
            val hasCustomPdf = StorageSettings.getPdfExportFolderUri(this) != null
            val autoPdf = StorageSettings.isAutoExportPdfEnabled(this)

            sheetBinding.txtNotebookFolderPath.text = StorageSettings.getNotebookFolderLabel(this)
            sheetBinding.txtPdfFolderPath.text = StorageSettings.getPdfExportFolderLabel(this)
            EditorialSheetHelper.styleTogglePill(sheetBinding.btnToggleAutoPdf, autoPdf)
            sheetBinding.storageSyncActionsRow.visibility = if (hasCustomNb) View.VISIBLE else View.GONE
            sheetBinding.btnResetStorage.visibility = if (hasCustomNb || hasCustomPdf) View.VISIBLE else View.GONE
            sheetBinding.sectionLibraryPrefs.visibility = View.VISIBLE
            val scale = AppUiPrefs.getUiScale(this)
            EditorialSheetHelper.styleSegment(sheetBinding.segUiStandard, scale == AppUiPrefs.UiScale.COMPACT)
            EditorialSheetHelper.styleSegment(sheetBinding.segUiLarge, scale == AppUiPrefs.UiScale.LARGE)
            EditorialSheetHelper.styleSegment(sheetBinding.segUiXlarge, scale == AppUiPrefs.UiScale.XLARGE)
            sheetBinding.sectionAppUpdates.visibility = View.VISIBLE
            sheetBinding.txtAppVersionLabel.text = "APP UPDATES  •  v${BuildConfig.VERSION_NAME}"
            sheetBinding.txtGithubRepoLabel.text = AppUpdateManager.getConfiguredRepo(this)
            EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
        }

        EditorialSheetHelper.populateTemplatePicker(
            inflater = layoutInflater,
            container = sheetBinding.defaultTemplateCardsContainer,
            initialSelection = AppUiPrefs.getDefaultTemplate(this),
        ) { chosen ->
            AppUiPrefs.setDefaultTemplate(this, chosen)
            Toast.makeText(this, "Default notebook template: ${chosen.label}", Toast.LENGTH_SHORT).show()
            EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
        }

        fun applyUiScale(next: AppUiPrefs.UiScale) {
            if (AppUiPrefs.getUiScale(this) == next) return
            AppUiPrefs.setUiScale(this, next)
            dialog.dismiss()
            recreate()
        }

        sheetBinding.segUiStandard.setOnClickListener { applyUiScale(AppUiPrefs.UiScale.COMPACT) }
        sheetBinding.segUiLarge.setOnClickListener { applyUiScale(AppUiPrefs.UiScale.LARGE) }
        sheetBinding.segUiXlarge.setOnClickListener { applyUiScale(AppUiPrefs.UiScale.XLARGE) }

        sheetBinding.btnStorageDone.setOnClickListener { dialog.dismiss() }
        sheetBinding.btnChangeNotebookFolder.setOnClickListener {
            dialog.dismiss()
            pickNotebookFolderLauncher.launch(StorageSettings.getNotebookFolderUri(this))
        }
        sheetBinding.btnChangePdfFolder.setOnClickListener {
            dialog.dismiss()
            pickPdfExportFolderLauncher.launch(StorageSettings.getPdfExportFolderUri(this))
        }
        sheetBinding.btnToggleAutoPdf.setOnClickListener {
            val next = !StorageSettings.isAutoExportPdfEnabled(this)
            val hasCustomPdf = StorageSettings.getPdfExportFolderUri(this) != null
            StorageSettings.setAutoExportPdfEnabled(this, next)
            if (next && !hasCustomPdf) {
                dialog.dismiss()
                Toast.makeText(this, "Pick a Default PDF Export Folder first", Toast.LENGTH_LONG).show()
                pickPdfExportFolderLauncher.launch(null)
            } else {
                syncSheetState()
            }
        }
        sheetBinding.btnSyncNow.setOnClickListener {
            dialog.dismiss()
            syncAllNotebooksNow()
        }
        sheetBinding.btnRestoreNow.setOnClickListener {
            dialog.dismiss()
            restoreNotebooksFromFolderNow()
        }
        sheetBinding.btnResetStorage.setOnClickListener {
            StorageSettings.setNotebookFolderUri(this, null)
            StorageSettings.setPdfExportFolderUri(this, null)
            StorageSettings.setAutoExportPdfEnabled(this, false)
            Toast.makeText(this, "Storage locations reset to App Default", Toast.LENGTH_SHORT).show()
            syncSheetState()
        }
        sheetBinding.btnEditGithubRepo.setOnClickListener {
            showEditGitHubRepoDialog {
                syncSheetState()
            }
        }
        sheetBinding.btnCheckUpdates.setOnClickListener {
            dialog.dismiss()
            manualCheckGitHubUpdates()
        }

        syncSheetState()
        dialog.show()
    }

    // ---- GitHub Releases In-App Self-Updater ----

    private fun autoCheckGitHubUpdates() {
        if (!AppUpdateManager.shouldAutoCheckNow(this)) return
        updateExecutor.execute {
            val result = AppUpdateManager.checkLatestRelease(this)
            if (result is AppUpdateManager.CheckResult.UpdateAvailable) {
                mainHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    availableUpdate = result.release
                    binding.txtUpdateBanner.text =
                        "InkCraft v${result.release.versionName} is available on GitHub (installed: v${BuildConfig.VERSION_NAME})"
                    binding.updateBanner.visibility = View.VISIBLE
                    runCatching { EpdController.invalidate(binding.updateBanner, UpdateMode.DU) }
                }
            }
        }
    }

    private fun manualCheckGitHubUpdates() {
        val repo = AppUpdateManager.getConfiguredRepo(this)
        setStatusBanner("Checking GitHub ($repo) for updates...")
        updateExecutor.execute {
            val result = AppUpdateManager.checkLatestRelease(this)
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                setStatusBanner(null)
                when (result) {
                    is AppUpdateManager.CheckResult.UpdateAvailable -> {
                        availableUpdate = result.release
                        binding.txtUpdateBanner.text =
                            "InkCraft v${result.release.versionName} is available on GitHub"
                        binding.updateBanner.visibility = View.VISIBLE
                        showUpdateAvailableDialog(result.release)
                    }
                    is AppUpdateManager.CheckResult.UpToDate -> {
                        Toast.makeText(
                            this,
                            "InkCraft v${result.currentVersion} is up to date",
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                    is AppUpdateManager.CheckResult.Error -> {
                        Toast.makeText(this, "Update check: ${result.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun showUpdateAvailableDialog(release: AppUpdateManager.ReleaseInfo) {
        val sizeMb = if (release.apkSizeBytes > 0L) {
            String.format(Locale.US, " (%.1f MB)", release.apkSizeBytes / (1024f * 1024f))
        } else {
            ""
        }
        val notes = release.releaseNotes.ifBlank { "New signed APK release ready to install." }
        AlertDialog.Builder(this)
            .setTitle("Update Available: v${release.versionName}$sizeMb")
            .setMessage("Installed: v${BuildConfig.VERSION_NAME}\nLatest: v${release.versionName}\n\n$notes")
            .setPositiveButton("Download & Install") { _, _ ->
                downloadAndInstallUpdate(release)
            }
            .setNegativeButton("Later", null)
            .show()
    }

    private fun downloadAndInstallUpdate(release: AppUpdateManager.ReleaseInfo) {
        setStatusBanner("Downloading InkCraft v${release.versionName}...")
        updateExecutor.execute {
            try {
                val apkFile = AppUpdateManager.downloadReleaseApk(this, release) { pct ->
                    mainHandler.post {
                        if (!isFinishing && !isDestroyed) {
                            setStatusBanner("Downloading InkCraft v${release.versionName}... $pct%")
                        }
                    }
                }
                mainHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    setStatusBanner(null)
                    val launched = AppUpdateManager.launchApkInstaller(this, apkFile)
                    if (!launched) {
                        pendingDownloadedApk = apkFile
                        Toast.makeText(
                            this,
                            "Enable 'Allow from this source' for InkCraft to install updates directly",
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            } catch (t: Throwable) {
                t.printStackTrace()
                mainHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    setStatusBanner(null)
                    Toast.makeText(this, "Download failed: ${t.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun showEditGitHubRepoDialog(onUpdated: () -> Unit) {
        val current = AppUpdateManager.getConfiguredRepo(this)
        val input = EditText(this).apply {
            hint = "owner/repo (e.g. theunseen357/inkcraft)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(current)
            setSelection(current.length)
        }
        AlertDialog.Builder(this)
            .setTitle("GitHub Update Repository")
            .setView(wrapDialogPadding(input))
            .setPositiveButton("Save") { _, _ ->
                val saved = AppUpdateManager.setConfiguredRepo(this, input.text.toString())
                Toast.makeText(this, "Update repo set to $saved", Toast.LENGTH_SHORT).show()
                onUpdated()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun onNotebookFolderSelected() {
        val label = StorageSettings.getNotebookFolderLabel(this)
        setStatusBanner("Checking selected notebook folder...")
        ioExecutor.execute {
            val existingCount = repository.countArchivesInCustomFolder()
            mainHandler.post {
                setStatusBanner(null)
                if (existingCount > 0) {
                    AlertDialog.Builder(this)
                        .setTitle("Existing Backups Found")
                        .setMessage("Found $existingCount InkCraft notebook file(s) in $label.\n\nWould you like to restore them and sync all notebooks to this folder?")
                        .setPositiveButton("Restore & Sync") { _, _ ->
                            setStatusBanner("Restoring & syncing notebooks...")
                            ioExecutor.execute {
                                val restored = repository.restoreNotebooksFromCustomFolder()
                                val synced = repository.syncAllNotebooksToCustomFolder()
                                mainHandler.post {
                                    setStatusBanner(null)
                                    reloadData()
                                    Toast.makeText(
                                        this,
                                        "Restored $restored & synced $synced notebook(s) in $label",
                                        Toast.LENGTH_LONG,
                                    ).show()
                                }
                            }
                        }
                        .setNegativeButton("Sync Current Only") { _, _ -> syncAllNotebooksNow() }
                        .show()
                } else {
                    syncAllNotebooksNow()
                }
            }
        }
    }

    private fun syncAllNotebooksNow() {
        val label = StorageSettings.getNotebookFolderLabel(this)
        setStatusBanner("Syncing all notebooks to $label...")
        ioExecutor.execute {
            val count = repository.syncAllNotebooksToCustomFolder()
            mainHandler.post {
                setStatusBanner(null)
                Toast.makeText(this, "Saved $count notebook(s) to $label", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun restoreNotebooksFromFolderNow() {
        val label = StorageSettings.getNotebookFolderLabel(this)
        setStatusBanner("Restoring notebooks from $label...")
        ioExecutor.execute {
            val restored = repository.restoreNotebooksFromCustomFolder()
            mainHandler.post {
                setStatusBanner(null)
                reloadData()
                Toast.makeText(
                    this,
                    if (restored > 0) "Restored $restored notebook(s)!" else "All notebooks are already up to date",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    private fun exportNotebookPdfFromLibrary(notebook: NotebookRecord) {
        val defaultTree = StorageSettings.getPdfExportFolderUri(this)
        val options = mutableListOf<String>()
        if (defaultTree != null) {
            options += "Save PDF to Default Folder (${StorageSettings.getPdfExportFolderLabel(this)})"
        }
        options += "Save PDF to Device..."
        options += "Export & Share PDF"
        options += if (defaultTree != null) "Change Default PDF Export Folder..." else "Set Default PDF Export Folder..."

        AlertDialog.Builder(this)
            .setTitle("Export \"${notebook.title}\"")
            .setItems(options.toTypedArray()) { _, which ->
                when (val chosen = options[which]) {
                    "Save PDF to Device..." -> {
                        pendingExportNotebook = notebook
                        savePdfDocumentLauncher.launch("${notebook.title}.pdf")
                    }
                    "Export & Share PDF" -> exportNotebookPdfAndShare(notebook)
                    "Change Default PDF Export Folder...", "Set Default PDF Export Folder..." -> {
                        pickPdfExportFolderLauncher.launch(defaultTree)
                    }
                    else -> {
                        if (chosen.startsWith("Save PDF to Default Folder") && defaultTree != null) {
                            exportNotebookPdfToDefaultFolder(notebook, defaultTree)
                        }
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun exportNotebookPdfToDefaultFolder(notebook: NotebookRecord, treeUri: Uri) {
        val label = StorageSettings.getPdfExportFolderLabel(this)
        setStatusBanner("Exporting \"${notebook.title}\" to $label...")
        ioExecutor.execute {
            try {
                val fileName = NoteExporter.exportNotebookPdfToTree(
                    context = this,
                    repository = repository,
                    notebookId = notebook.id,
                    notebookTitle = notebook.title,
                    fallbackWidthPx = 1860,
                    fallbackHeightPx = 2480,
                    treeUri = treeUri,
                )
                mainHandler.post {
                    setStatusBanner(null)
                    Toast.makeText(this, "Saved $fileName to $label", Toast.LENGTH_LONG).show()
                }
            } catch (t: Throwable) {
                t.printStackTrace()
                mainHandler.post {
                    setStatusBanner(null)
                    Toast.makeText(this, "PDF export failed: ${t.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun exportNotebookPdfToCustomUri(notebook: NotebookRecord, destUri: Uri) {
        setStatusBanner("Saving \"${notebook.title}.pdf\"...")
        ioExecutor.execute {
            try {
                NoteExporter.exportNotebookPdf(
                    context = this,
                    repository = repository,
                    notebookId = notebook.id,
                    notebookTitle = notebook.title,
                    fallbackWidthPx = 1860,
                    fallbackHeightPx = 2480,
                    destinationUri = destUri,
                )
                mainHandler.post {
                    setStatusBanner(null)
                    Toast.makeText(this, "PDF saved successfully", Toast.LENGTH_LONG).show()
                }
            } catch (t: Throwable) {
                t.printStackTrace()
                mainHandler.post {
                    setStatusBanner(null)
                    Toast.makeText(this, "PDF export failed: ${t.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun exportNotebookPdfAndShare(notebook: NotebookRecord) {
        setStatusBanner("Exporting \"${notebook.title}\" to PDF...")
        ioExecutor.execute {
            try {
                val file = NoteExporter.exportNotebookPdf(
                    context = this,
                    repository = repository,
                    notebookId = notebook.id,
                    notebookTitle = notebook.title,
                    fallbackWidthPx = 1860,
                    fallbackHeightPx = 2480,
                )
                mainHandler.post {
                    setStatusBanner(null)
                    if (file != null) {
                        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "application/pdf"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            putExtra(Intent.EXTRA_SUBJECT, file.name)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        startActivity(Intent.createChooser(intent, "Share ${file.name}"))
                    }
                }
            } catch (t: Throwable) {
                t.printStackTrace()
                mainHandler.post {
                    setStatusBanner(null)
                    Toast.makeText(this, "PDF export failed: ${t.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun showRenameNotebookDialog(notebook: NotebookRecord) {
        val input = EditText(this).apply {
            setText(notebook.title)
            setSelection(notebook.title.length)
        }
        AlertDialog.Builder(this)
            .setTitle("Rename Notebook")
            .setView(wrapDialogPadding(input))
            .setPositiveButton("Save") { _, _ ->
                repository.renameNotebook(notebook.id, input.text.toString())
                reloadData()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showMoveNotebookDialog(notebook: NotebookRecord) {
        val names = mutableListOf("Library (Root)")
        val ids = mutableListOf<String?>(null)
        for (f in allFolders) {
            names += f.name
            ids += f.id
        }
        AlertDialog.Builder(this)
            .setTitle("Move to Folder")
            .setItems(names.toTypedArray()) { _, idx ->
                repository.moveNotebookToFolder(notebook.id, ids[idx])
                reloadData()
            }
            .show()
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }

    private fun wrapDialogPadding(view: View): View {
        val container = LinearLayout(this)
        val pad = (20 * resources.displayMetrics.density).toInt()
        container.setPadding(pad, pad / 2, pad, 0)
        container.addView(
            view,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        return container
    }

    private inner class LibraryGridAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        override fun getItemViewType(position: Int): Int {
            return when (entries[position]) {
                is GridEntry.FolderEntry -> TYPE_FOLDER
                is GridEntry.NotebookEntry -> TYPE_NOTEBOOK
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return if (viewType == TYPE_FOLDER) {
                FolderVH(ItemFolderCardBinding.inflate(inflater, parent, false))
            } else {
                NotebookVH(ItemNotebookCardBinding.inflate(inflater, parent, false))
            }
        }

        override fun getItemCount(): Int = entries.size

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val entry = entries[position]) {
                is GridEntry.FolderEntry -> {
                    val h = holder as FolderVH
                    val f = entry.folder
                    val countWord = if (f.notebookCount == 1) "1 note" else "${f.notebookCount} notes"
                    h.binding.folderCountPill.text = countWord
                    h.binding.folderTitle.text = f.name
                    h.binding.folderSubtitle.text = "Folder  •  $countWord"
                    h.binding.root.setOnClickListener { openFolder(f) }
                    h.binding.folderMenuBtn.setOnClickListener { showFolderMenu(f) }
                }
                is GridEntry.NotebookEntry -> {
                    val h = holder as NotebookVH
                    val nb = entry.notebook

                    h.binding.notebookTitle.text = nb.title
                    h.binding.notebookPdfBadge.visibility = if (nb.isPdfNotebook) View.VISIBLE else View.GONE
                    h.binding.notebookPageBadge.text = "${nb.pageCount}p"
                    val kind = if (nb.isPdfNotebook) "PDF" else nb.defaultTemplate.label
                    h.binding.notebookMeta.text = "$kind  •  ${dateFormat.format(Date(nb.updatedAt))}"

                    h.binding.notebookCoverFrame.clipToOutline = true
                    val cacheKey = NotebookThumbnailCache.buildNotebookKey(nb)
                    h.binding.notebookThumb.tag = cacheKey
                    val cached = NotebookThumbnailCache.getCached(cacheKey)
                    if (cached != null) {
                        h.binding.notebookThumb.setImageBitmap(cached)
                    } else {
                        h.binding.notebookThumb.setImageDrawable(null)
                        h.binding.notebookThumb.setBackgroundColor(Color.WHITE)
                        NotebookThumbnailCache.loadNotebookCoverAsync(
                            context = this@LibraryActivity,
                            repository = repository,
                            notebook = nb,
                        ) { loadedKey, bmp ->
                            if (h.binding.notebookThumb.tag == loadedKey && bmp != null && !bmp.isRecycled) {
                                h.binding.notebookThumb.setImageBitmap(bmp)
                            }
                        }
                    }

                    h.binding.root.setOnClickListener { openNotebook(nb) }
                    h.binding.notebookMenuBtn.setOnClickListener { showNotebookMenu(nb) }
                }
            }
        }

        inner class FolderVH(val binding: ItemFolderCardBinding) : RecyclerView.ViewHolder(binding.root)
        inner class NotebookVH(val binding: ItemNotebookCardBinding) : RecyclerView.ViewHolder(binding.root)
    }

    companion object {
        private const val TYPE_FOLDER = 0
        private const val TYPE_NOTEBOOK = 1
    }
}
