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
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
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
import com.inkcraft.onyx.data.LibraryBackupManager
import com.inkcraft.onyx.data.NoteExporter
import com.inkcraft.onyx.data.NoteRepository
import com.inkcraft.onyx.data.NotebookThumbnailCache
import com.inkcraft.onyx.data.StorageSettings
import com.inkcraft.onyx.databinding.ActivityLibraryBinding
import com.inkcraft.onyx.databinding.DialogNewNotebookBinding
import com.inkcraft.onyx.databinding.DialogStorageSettingsBinding
import com.inkcraft.onyx.databinding.ItemFolderCardBinding
import com.inkcraft.onyx.databinding.ItemFolderCardCompactBinding
import com.inkcraft.onyx.databinding.ItemFolderRowBinding
import com.inkcraft.onyx.databinding.ItemNotebookCardBinding
import com.inkcraft.onyx.databinding.ItemNotebookCardCompactBinding
import com.inkcraft.onyx.databinding.ItemNotebookRowBinding
import com.inkcraft.onyx.model.A4RailGeometry
import com.inkcraft.onyx.model.FolderRecord
import com.inkcraft.onyx.model.LibrarySortOrder
import com.inkcraft.onyx.model.LibrarySorter
import com.inkcraft.onyx.model.LibraryViewMode
import com.inkcraft.onyx.model.NotebookRecord
import com.inkcraft.onyx.model.NotebookScrollMode
import com.inkcraft.onyx.model.PageTemplate
import com.inkcraft.onyx.model.PdfExportQuality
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
    private var currentSortOrder: LibrarySortOrder = LibrarySortOrder.MODIFIED_DESC
    private var currentViewMode: LibraryViewMode = LibraryViewMode.LARGE_GRID
    private var activeQrSession: QrShareSheetHelper.ActiveQrSession? = null

    private val gridAdapter = LibraryGridAdapter()
    private val dateFormat = SimpleDateFormat("MMM d, HH:mm", Locale.US)
    private val backupDateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)

    private val pdfPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            val name = queryDisplayName(uri) ?: "PDF Document"
            importPdfUri(uri, name)
        }
    }

    private val booxNotePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            importMultipleBooxUris(uris)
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

    private val exportZipBackupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri: Uri? ->
        if (uri != null) {
            exportFullZipBackup(uri)
        }
    }

    private val restoreZipBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            confirmAndRestoreZipBackup(uri)
        }
    }

    private var pendingExportNotebook: NotebookRecord? = null
    private var pendingExportQuality: PdfExportQuality = PdfExportQuality.STANDARD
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
        val q = pendingExportQuality
        pendingExportNotebook = null
        if (uri != null && nb != null) {
            exportNotebookPdfToCustomUri(nb, uri, q)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appliedUiScale = AppUiPrefs.getUiScale(this)
        currentSortOrder = AppUiPrefs.getLibrarySortOrder(this)
        currentViewMode = AppUiPrefs.getLibraryViewMode(this)

        binding = ActivityLibraryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        FullscreenHelper.applyFullscreen(this)

        repository = NoteRepository.getInstance(this)
        repository.purgeExpiredTrash()
        repository.ensureStarterNotebook()

        applyGridLayoutManager()
        binding.libraryGrid.adapter = gridAdapter

        binding.btnFolderBack.setOnClickListener { openFolder(null) }
        binding.txtCrumbRoot.setOnClickListener { openFolder(null) }
        binding.btnImportMenu.setOnClickListener { showImportOptionsDialog() }
        binding.btnNewFolder.setOnClickListener { showCreateFolderDialog() }
        binding.btnNewNotebook.setOnClickListener { showCreateNotebookDialog() }
        binding.btnLibrarySettings.setOnClickListener { showStorageSettingsDialog() }
        binding.btnEmptyCreate.setOnClickListener { showCreateNotebookDialog() }
        binding.btnSortOrder.setOnClickListener { showSortOrderDialog() }
        binding.btnViewMode.setOnClickListener { showViewModeDialog() }
        binding.btnOpenTrash.setOnClickListener { showTrashSheet() }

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
        syncOrderAndViewControlsUi()
        autoCheckGitHubUpdates()
        handleIncomingExternalIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingExternalIntent(intent)
    }

    private fun handleIncomingExternalIntent(incoming: Intent?) {
        if (incoming == null) return
        val action = incoming.action ?: return
        val uri: Uri? = when (action) {
            Intent.ACTION_VIEW -> incoming.data
            Intent.ACTION_SEND -> {
                val streamUri = if (Build.VERSION.SDK_INT >= 33) {
                    incoming.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    incoming.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                streamUri ?: incoming.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
            }
            else -> null
        }
        if (uri == null) return
        // Consume once so recreating the Activity (e.g. UI scale change) does not re-open the sheet
        incoming.action = null
        val displayName = queryDisplayName(uri)
            ?: uri.lastPathSegment?.substringAfterLast('/')
            ?: "PDF Document"
        val cleanTitle = displayName.removeSuffix(".pdf").removeSuffix(".PDF").trim().ifEmpty { "PDF Document" }
        binding.root.post {
            if (!isFinishing && !isDestroyed) {
                showIncomingPdfSaveSheet(uri, cleanTitle)
            }
        }
    }

    /**
     * Paper Editorial Save Sheet shown when opening a PDF from Moodle, browser, or file manager:
     * lets the user edit the notebook title, pick Paged vs Infinite Scroll A4, and select (or create)
     * any folder in Notes Alternative before importing and opening it.
     */
    private fun showIncomingPdfSaveSheet(pdfUri: Uri, defaultTitle: String) {
        val dp = resources.displayMetrics.density
        val black = ContextCompat.getColor(this, R.color.black)
        val white = ContextCompat.getColor(this, R.color.white)
        val muted = ContextCompat.getColor(this, R.color.eink_muted)

        var selectedFolderId: String? = activeFolder?.id
        var selectedScrollMode: NotebookScrollMode = NotebookScrollMode.PAGED
        var currentFolders: List<FolderRecord> = repository.listFolders()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_sheet)
        }

        // Sticky Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((20 * dp).toInt(), (16 * dp).toInt(), (20 * dp).toInt(), (12 * dp).toInt())
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (10 * dp).toInt()
            }
        }
        titleCol.addView(TextView(this).apply {
            text = "Import PDF"
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
        })
        titleCol.addView(TextView(this).apply {
            text = "Choose where to save inside Notes Alternative"
            textSize = 12f
            setTextColor(muted)
        })
        header.addView(titleCol)

        val btnCancel = TextView(this).apply {
            text = "Cancel"
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            setBackgroundResource(R.drawable.bg_editorial_pill_btn)
            gravity = Gravity.CENTER
            setPadding((14 * dp).toInt(), (8 * dp).toInt(), (14 * dp).toInt(), (8 * dp).toInt())
        }
        header.addView(btnCancel)
        root.addView(header)

        root.addView(View(this).apply {
            setBackgroundColor(0xFFD4D4D4.toInt())
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (1 * dp).toInt().coerceAtLeast(1))
        })

        // Scrollable Body
        val scroll = ScrollView(this).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = false
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (14 * dp).toInt(), (20 * dp).toInt(), (16 * dp).toInt())
        }

        // 1. Title input
        body.addView(TextView(this).apply {
            text = "NOTEBOOK TITLE"
            textSize = 11f
            letterSpacing = 0.06f
            setTypeface(null, Typeface.BOLD)
            setTextColor(muted)
        })
        val editTitle = EditText(this).apply {
            setText(defaultTitle)
            setSelection(defaultTitle.length)
            hint = "PDF Title"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine(true)
            textSize = 14.5f
            setTextColor(black)
            setHintTextColor(muted)
            setBackgroundResource(R.drawable.bg_editorial_tile)
            setPadding((14 * dp).toInt(), (11 * dp).toInt(), (14 * dp).toInt(), (11 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (6 * dp).toInt() }
        }
        body.addView(editTitle)

        // 2. Page Flow Picker (Paged A4 vs Infinite Scroll A4)
        body.addView(TextView(this).apply {
            text = "PAGE FLOW"
            textSize = 11f
            letterSpacing = 0.06f
            setTypeface(null, Typeface.BOLD)
            setTextColor(muted)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (14 * dp).toInt() }
        })
        val flowRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (6 * dp).toInt() }
        }
        val segPaged = TextView(this).apply {
            text = "Paged A4"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, (36 * dp).toInt(), 1f).apply {
                marginEnd = (6 * dp).toInt()
            }
        }
        val segContinuous = TextView(this).apply {
            text = "Infinite Scroll A4"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, (36 * dp).toInt(), 1f)
        }
        fun syncFlowUi() {
            EditorialSheetHelper.styleSegment(segPaged, selectedScrollMode == NotebookScrollMode.PAGED)
            EditorialSheetHelper.styleSegment(segContinuous, selectedScrollMode == NotebookScrollMode.CONTINUOUS)
            EditorialSheetHelper.invalidateSheetOnEink(root)
        }
        segPaged.setOnClickListener { selectedScrollMode = NotebookScrollMode.PAGED; syncFlowUi() }
        segContinuous.setOnClickListener { selectedScrollMode = NotebookScrollMode.CONTINUOUS; syncFlowUi() }
        flowRow.addView(segPaged)
        flowRow.addView(segContinuous)
        body.addView(flowRow)

        // 3. Folder Picker (+ inline "+ New Folder")
        body.addView(TextView(this).apply {
            text = "SAVE TO FOLDER"
            textSize = 11f
            letterSpacing = 0.06f
            setTypeface(null, Typeface.BOLD)
            setTextColor(muted)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (14 * dp).toInt() }
        })
        val folderListContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (6 * dp).toInt() }
        }
        body.addView(folderListContainer)

        fun rebuildFolderRows() {
            folderListContainer.removeAllViews()
            fun addFolderRow(label: String, sub: String?, folderId: String?, isNewAction: Boolean = false) {
                val isSelected = !isNewAction && selectedFolderId == folderId
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setBackgroundResource(
                        if (isSelected) R.drawable.bg_island_active else R.drawable.bg_editorial_tile,
                    )
                    setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        if (folderListContainer.childCount > 0) topMargin = (7 * dp).toInt()
                    }
                }
                val col = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                col.addView(TextView(this).apply {
                    text = label
                    textSize = 13.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(if (isSelected) white else black)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                if (!sub.isNullOrBlank()) {
                    col.addView(TextView(this).apply {
                        text = sub
                        textSize = 11f
                        setTextColor(if (isSelected) 0xFFDDDDDD.toInt() else muted)
                    })
                }
                row.addView(col)
                if (isSelected) {
                    row.addView(TextView(this).apply {
                        text = "SELECTED"
                        textSize = 10f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(black)
                        setBackgroundResource(R.drawable.bg_editorial_pill_btn)
                        setPadding((8 * dp).toInt(), (3 * dp).toInt(), (8 * dp).toInt(), (3 * dp).toInt())
                    })
                }
                row.setOnClickListener {
                    if (isNewAction) {
                        EditorialSheetHelper.buildInputSheetDialog(
                            activity = this,
                            title = "New Folder",
                            subtitle = "Create a folder and save this PDF inside it",
                            hint = "Folder name (e.g. Signals & Systems)",
                            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS,
                            confirmText = "Create",
                        ) { raw ->
                            val clean = raw.trim()
                            if (clean.isNotEmpty()) {
                                val created = repository.createFolder(clean)
                                currentFolders = repository.listFolders()
                                selectedFolderId = created.id
                                rebuildFolderRows()
                            }
                        }.show()
                    } else {
                        selectedFolderId = folderId
                        rebuildFolderRows()
                    }
                }
                folderListContainer.addView(row)
            }

            addFolderRow("Library (Root)", "Top-level main screen", null)
            for (f in currentFolders) {
                val word = if (f.notebookCount == 1) "1 note" else "${f.notebookCount} notes"
                addFolderRow(f.name, word, f.id)
            }
            addFolderRow("+ Create New Folder...", "Add a new subject or course folder", null, isNewAction = true)
            EditorialSheetHelper.invalidateSheetOnEink(root)
        }

        scroll.addView(body)
        root.addView(
            scroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )

        root.addView(View(this).apply {
            setBackgroundColor(0xFFD4D4D4.toInt())
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (1 * dp).toInt().coerceAtLeast(1))
        })

        // Sticky Footer CTA
        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding((20 * dp).toInt(), (12 * dp).toInt(), (20 * dp).toInt(), (16 * dp).toInt())
        }
        val btnImport = TextView(this).apply {
            text = "Save & Open PDF"
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(white)
            setBackgroundResource(R.drawable.bg_island_active)
            gravity = Gravity.CENTER
            setPadding((22 * dp).toInt(), (11 * dp).toInt(), (22 * dp).toInt(), (11 * dp).toInt())
        }
        footer.addView(btnImport)
        root.addView(footer)

        val dialog = EditorialSheetHelper.createSheetDialog(this, root, maxWidthDp = 540, widthFraction = 0.88f)
        btnCancel.setOnClickListener { dialog.dismiss() }
        btnImport.setOnClickListener {
            val chosenTitle = editTitle.text?.toString()?.trim().orEmpty().ifEmpty { defaultTitle }
            dialog.dismiss()
            importPdfUri(pdfUri, chosenTitle, selectedFolderId, selectedScrollMode)
        }

        syncFlowUi()
        rebuildFolderRows()
        dialog.show()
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

    override fun onStop() {
        super.onStop()
        activeQrSession?.close()
        activeQrSession = null
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) FullscreenHelper.applyFullscreen(this)
    }

    override fun onDestroy() {
        activeQrSession?.close()
        activeQrSession = null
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

    private fun applyGridLayoutManager() {
        val widthDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        val spanCount = LibrarySorter.computeSpanCount(widthDp, currentViewMode)
        val existing = binding.libraryGrid.layoutManager as? GridLayoutManager
        if (existing == null || existing.spanCount != spanCount) {
            binding.libraryGrid.layoutManager = GridLayoutManager(this, spanCount)
        }
    }

    private fun syncOrderAndViewControlsUi() {
        binding.btnSortOrder.text = "Order: ${currentSortOrder.shortLabel} ▾"
        binding.btnViewMode.text = "View: ${currentViewMode.shortLabel} ▾"
        val trashed = repository.countTrashedItems()
        binding.btnOpenTrash.text = if (trashed > 0) "Trash ($trashed)" else "Trash"
        binding.btnOpenTrash.setBackgroundResource(
            if (trashed > 0) R.drawable.bg_editorial_pill_btn else R.drawable.bg_seg_normal,
        )
    }

    private fun showSortOrderDialog() {
        val actions = LibrarySortOrder.values().map { order ->
            EditorialSheetHelper.SheetAction(
                title = order.label,
                selected = order == currentSortOrder,
                badge = if (order == currentSortOrder) "ACTIVE" else null,
            ) {
                if (currentSortOrder != order) {
                    currentSortOrder = order
                    AppUiPrefs.setLibrarySortOrder(this, order)
                    syncOrderAndViewControlsUi()
                    reloadData()
                    runCatching { EpdController.invalidate(binding.root, UpdateMode.DU) }
                }
            }
        }
        EditorialSheetHelper.buildActionSheetDialog(
            activity = this,
            title = "Order Library",
            subtitle = "Choose how folders and notebooks are sorted",
            actions = actions,
            closeText = "Close",
        ).show()
    }

    private fun showViewModeDialog() {
        val actions = listOf(
            EditorialSheetHelper.SheetAction(
                title = LibraryViewMode.LARGE_GRID.label,
                subtitle = "Large notebook cover previews (3–4 per row)",
                selected = currentViewMode == LibraryViewMode.LARGE_GRID,
                badge = if (currentViewMode == LibraryViewMode.LARGE_GRID) "ACTIVE" else null,
            ) { applyViewMode(LibraryViewMode.LARGE_GRID) },
            EditorialSheetHelper.SheetAction(
                title = LibraryViewMode.COMPACT_GRID.label,
                subtitle = "Smaller cards to see more notebooks at once (4–6 per row)",
                selected = currentViewMode == LibraryViewMode.COMPACT_GRID,
                badge = if (currentViewMode == LibraryViewMode.COMPACT_GRID) "ACTIVE" else null,
            ) { applyViewMode(LibraryViewMode.COMPACT_GRID) },
            EditorialSheetHelper.SheetAction(
                title = LibraryViewMode.LIST.label,
                subtitle = "Clean horizontal rows with thumbnail, template & timestamp",
                selected = currentViewMode == LibraryViewMode.LIST,
                badge = if (currentViewMode == LibraryViewMode.LIST) "ACTIVE" else null,
            ) { applyViewMode(LibraryViewMode.LIST) },
        )
        EditorialSheetHelper.buildActionSheetDialog(
            activity = this,
            title = "Library Layout",
            subtitle = "Choose how notebooks and folders are displayed",
            actions = actions,
            closeText = "Close",
        ).show()
    }

    private fun applyViewMode(mode: LibraryViewMode) {
        if (currentViewMode == mode) return
        currentViewMode = mode
        AppUiPrefs.setLibraryViewMode(this, mode)
        applyGridLayoutManager()
        syncOrderAndViewControlsUi()
        gridAdapter.notifyDataSetChanged()
        runCatching { EpdController.invalidate(binding.root, UpdateMode.DU) }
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
            if (binding.txtStatusBanner.visibility != View.GONE) {
                binding.txtStatusBanner.visibility = View.GONE
                runCatching { EpdController.invalidate(binding.root, UpdateMode.DU) }
            }
        } else {
            val wasHidden = binding.txtStatusBanner.visibility != View.VISIBLE
            binding.txtStatusBanner.text = msg
            binding.txtStatusBanner.visibility = View.VISIBLE
            val target = if (wasHidden) binding.root else binding.txtStatusBanner
            runCatching { EpdController.invalidate(target, UpdateMode.DU) }
        }
    }

    private fun openFolder(folder: FolderRecord?) {
        activeFolder = folder
        reloadData()
    }

    private fun reloadData() {
        allFolders = LibrarySorter.sortFolders(repository.listFolders(), currentSortOrder)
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

        val rawNotebooks = if (folder == null) {
            repository.listNotebooks(null)
        } else {
            repository.listNotebooks(folder.id)
        }
        val allNotebooks = LibrarySorter.sortNotebooks(rawNotebooks, currentSortOrder)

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
        syncOrderAndViewControlsUi()
        binding.txtLibraryCount.text = if (entries.size == 1) "1 item" else "${entries.size} items"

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

    // ---- 30-Day Trash / Recently Deleted Sheet ----

    private fun showTrashSheet() {
        repository.purgeExpiredTrash()
        val trashedFolders = repository.listTrashedFolders()
        val trashedNotebooks = repository.listTrashedNotebooks()
        val total = trashedFolders.size + trashedNotebooks.size

        if (total == 0) {
            EditorialSheetHelper.buildConfirmSheetDialog(
                activity = this,
                title = "Trash is Empty",
                message = "Deleted notebooks and folders are kept safely in Trash for ${NoteRepository.TRASH_RETENTION_DAYS} days before automatic permanent removal.",
                confirmText = "OK",
                cancelText = "Close",
            ) {}.show()
            return
        }

        val now = System.currentTimeMillis()
        val actions = mutableListOf<EditorialSheetHelper.SheetAction>()

        for (f in trashedFolders) {
            val daysLeft = computeDaysLeftInTrash(f.deletedAt, now)
            actions += EditorialSheetHelper.SheetAction(
                title = "Folder: ${f.name}",
                subtitle = "${f.notebookCount} note(s)  •  ${daysLeft}d left — tap to restore or delete",
                badge = "FOLDER",
            ) { showTrashedFolderActions(f) }
        }
        for (nb in trashedNotebooks) {
            val daysLeft = computeDaysLeftInTrash(nb.deletedAt, now)
            val kind = if (nb.isPdfNotebook) "PDF" else nb.defaultTemplate.label
            actions += EditorialSheetHelper.SheetAction(
                title = nb.title,
                subtitle = "$kind  •  ${nb.pageCount}p  •  ${daysLeft}d left",
                badge = "RESTORE",
            ) { showTrashedNotebookActions(nb) }
        }

        EditorialSheetHelper.buildActionSheetDialog(
            activity = this,
            title = "Trash ($total)",
            subtitle = "Items are automatically removed after ${NoteRepository.TRASH_RETENTION_DAYS} days",
            actions = actions,
            closeText = "Close",
            footerPrimaryText = "Empty Trash",
            onFooterPrimary = {
                EditorialSheetHelper.buildConfirmSheetDialog(
                    activity = this,
                    title = "Empty Trash",
                    message = "Permanently delete all $total item(s) in Trash? This cannot be undone.",
                    confirmText = "Empty Trash",
                ) {
                    val count = repository.emptyTrash()
                    reloadData()
                    Toast.makeText(this, "Permanently removed $count item(s)", Toast.LENGTH_SHORT).show()
                }.show()
            },
        ).show()
    }

    private fun showTrashedNotebookActions(nb: NotebookRecord) {
        EditorialSheetHelper.buildActionSheetDialog(
            activity = this,
            title = nb.title,
            subtitle = "Deleted notebook (${nb.pageCount} pages)",
            actions = listOf(
                EditorialSheetHelper.SheetAction(
                    title = "Restore to Library",
                    subtitle = "Brings back all pages, strokes, and images",
                    badge = "RESTORE",
                ) {
                    repository.restoreNotebook(nb.id)
                    reloadData()
                    Toast.makeText(this, "Restored \"${nb.title}\"", Toast.LENGTH_SHORT).show()
                },
                EditorialSheetHelper.SheetAction(
                    title = "Delete Forever",
                    subtitle = "Permanently removes notebook and frees storage",
                    destructive = true,
                ) {
                    repository.permanentlyDeleteNotebook(nb.id)
                    NotebookThumbnailCache.invalidateNotebook(this, nb.id)
                    reloadData()
                    Toast.makeText(this, "Permanently deleted \"${nb.title}\"", Toast.LENGTH_SHORT).show()
                },
            ),
            closeText = "Back",
        ).show()
    }

    private fun showTrashedFolderActions(folder: FolderRecord) {
        EditorialSheetHelper.buildActionSheetDialog(
            activity = this,
            title = "Folder: ${folder.name}",
            subtitle = "Includes ${folder.notebookCount} notebook(s)",
            actions = listOf(
                EditorialSheetHelper.SheetAction(
                    title = "Restore Folder & Notes",
                    subtitle = "Restores this folder and all notebooks inside it",
                    badge = "RESTORE",
                ) {
                    repository.restoreFolder(folder.id)
                    reloadData()
                    Toast.makeText(this, "Restored folder \"${folder.name}\"", Toast.LENGTH_SHORT).show()
                },
                EditorialSheetHelper.SheetAction(
                    title = "Delete Forever",
                    subtitle = "Permanently deletes this folder and its trashed notes",
                    destructive = true,
                ) {
                    repository.permanentlyDeleteFolder(folder.id)
                    reloadData()
                    Toast.makeText(this, "Permanently deleted \"${folder.name}\"", Toast.LENGTH_SHORT).show()
                },
            ),
            closeText = "Back",
        ).show()
    }

    private fun computeDaysLeftInTrash(deletedAt: Long, nowMs: Long): Int {
        val elapsed = (nowMs - deletedAt).coerceAtLeast(0L)
        val remainingMs = (NoteRepository.TRASH_RETENTION_MS - elapsed).coerceAtLeast(0L)
        return ((remainingMs + 86_399_999L) / 86_400_000L).toInt().coerceIn(1, NoteRepository.TRASH_RETENTION_DAYS)
    }

    // ---- Combined Import Menu (PDF + Boox Notes) ----

    private fun showImportOptionsDialog() {
        EditorialSheetHelper.buildActionSheetDialog(
            activity = this,
            title = "Import",
            subtitle = "Open external PDFs or migrate existing Boox notes",
            actions = listOf(
                EditorialSheetHelper.SheetAction(
                    title = "Import PDF Document",
                    subtitle = "Open any PDF file and annotate directly on every page",
                ) { pdfPickerLauncher.launch(arrayOf("application/pdf")) },
                EditorialSheetHelper.SheetAction(
                    title = "Import Boox Notes (.note)",
                    subtitle = "Scan device /note backups or pick a .note archive",
                ) { showImportBooxNotesDialog() },
            ),
            closeText = "Cancel",
        ).show()
    }

    // ---- PDF Import ----

    private fun importPdfUri(
        uri: Uri,
        title: String,
        targetFolderId: String? = activeFolder?.id,
        scrollMode: NotebookScrollMode = NotebookScrollMode.PAGED,
    ) {
        setStatusBanner("Importing PDF \"$title\"...")
        ioExecutor.execute {
            try {
                val nb = repository.importPdfNotebook(uri, null, title, targetFolderId, scrollMode)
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
        EditorialSheetHelper.buildActionSheetDialog(
            activity = this,
            title = "Import Existing Boox Notes",
            subtitle = "Bring editable strokes from Boox Notes into Notes Alternative",
            actions = listOf(
                EditorialSheetHelper.SheetAction(
                    title = "Scan Device Boox Folder",
                    subtitle = "Searches /note & /note/backup/local automatically",
                ) { requestScanDeviceBooxFolder() },
                EditorialSheetHelper.SheetAction(
                    title = "Pick Boox .note or PDF File(s)",
                    subtitle = "Select one Local Backup .note or multiple exported files at once",
                ) { booxNotePickerLauncher.launch(arrayOf("*/*")) },
                EditorialSheetHelper.SheetAction(
                    title = "How to Export from Boox Notes App",
                    subtitle = "Step-by-step instructions",
                ) {
                    EditorialSheetHelper.buildConfirmSheetDialog(
                        activity = this,
                        title = "Importing from Boox Notes",
                        message = "Android isolates Boox Notes' private database, so to import your existing Boox notebooks as editable notes:\n\n" +
                            "1. In Boox Notes, open Menu → Backup & Restore → Local Backup (creates a .note archive in /note/backup/local/ containing ALL your notes).\n" +
                            "2. Or open any notebook in Boox Notes → Share/Export → Export as .note (or PDF).\n" +
                            "3. Return here and tap \"Scan Device Boox Folder\" or \"Pick Boox .note File\".",
                        confirmText = "Got it",
                        cancelText = "Close",
                    ) {}.show()
                },
            ),
            closeText = "Cancel",
        ).show()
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
                    EditorialSheetHelper.buildConfirmSheetDialog(
                        activity = this,
                        title = "No Boox .note Files Found",
                        message = "No .note files or Boox PDFs were found in /note or /note/backup/local.\n\n" +
                            "Tip: Open Boox Notes → Options → Backup & Restore → Local Backup, then scan again or pick the file manually.",
                        confirmText = "Pick File Manually",
                        cancelText = "Close",
                    ) {
                        booxNotePickerLauncher.launch(arrayOf("*/*"))
                    }.show()
                } else {
                    val actions = found.map { item ->
                        EditorialSheetHelper.SheetAction(
                            title = item.displayLabel,
                            badge = if (item.isNoteArchive) ".NOTE" else "PDF",
                        ) {
                            if (item.isNoteArchive) importBooxNoteFile(item.file) else importPdfFile(item.file)
                        }
                    }
                    EditorialSheetHelper.buildActionSheetDialog(
                        activity = this,
                        title = "Found ${found.size} Boox File(s)",
                        subtitle = "Tap any file to import into your library",
                        actions = actions,
                        closeText = "Cancel",
                    ).show()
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

    private fun computeTargetA4CanvasSizePx(): Pair<Int, Int> {
        val (rawW, rawH) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = windowManager.currentWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val dm = applicationContext.resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        }
        val portraitW = minOf(rawW, rawH)
        val portraitH = maxOf(rawW, rawH)
        val metrics = A4RailGeometry.computeMetrics(portraitW, portraitH)
        return metrics.pageWidthPx to metrics.pageHeightPx
    }

    private inner class StreamingBooxSink(
        private val isMultiBatch: Boolean,
        private val createdOut: MutableList<NotebookRecord>,
        private val fileProgressPrefix: String = "",
    ) : BooxNoteImporter.BooxImportSink {
        private var activeNotebookId: String? = null
        private var activeFolderId: String? = null
        private var pagesWritten: Int = 0
        private var lastUiUpdateMs: Long = 0L

        override fun onNotebookStart(header: BooxNoteImporter.BooxNotebookHeader) {
            val folderId = resolveImportedBooxFolderId(header.folderName, isMultiBatch = isMultiBatch)
            activeFolderId = folderId
            pagesWritten = 0
            activeNotebookId = repository.beginStreamingBooxNotebook(
                title = header.title,
                folderId = folderId,
                defaultTemplate = header.defaultTemplate,
            )
            lastUiUpdateMs = 0L
            val prefix = if (fileProgressPrefix.isNotEmpty()) "$fileProgressPrefix  •  " else ""
            mainHandler.post {
                setStatusBanner("${prefix}Importing \"${header.title}\" (${header.totalPages} pages)...")
            }
        }

        override fun onPageParsed(pageIndex: Int, totalPages: Int, page: BooxNoteImporter.ParsedBooxPage) {
            val nbId = activeNotebookId ?: return
            repository.appendStreamingBooxPage(nbId, pageIndex, page)
            pagesWritten++
            val now = System.currentTimeMillis()
            if (pageIndex == 0 || pageIndex == totalPages - 1 || now - lastUiUpdateMs >= 200L) {
                lastUiUpdateMs = now
                val pct = ((pageIndex + 1) * 100 / totalPages.coerceAtLeast(1)).coerceIn(0, 100)
                val prefix = if (fileProgressPrefix.isNotEmpty()) "$fileProgressPrefix  •  " else ""
                mainHandler.post {
                    setStatusBanner("${prefix}Importing page ${pageIndex + 1} / $totalPages  ($pct%)...")
                }
            }
        }

        override fun onNotebookComplete(header: BooxNoteImporter.BooxNotebookHeader) {
            val nbId = activeNotebookId ?: return
            createdOut += repository.finishStreamingBooxNotebook(
                notebookId = nbId,
                folderId = activeFolderId,
                title = header.title,
                defaultTemplate = header.defaultTemplate,
                pageCount = pagesWritten,
            )
            activeNotebookId = null
        }

        fun abortIfIncomplete() {
            activeNotebookId?.let { repository.abortStreamingBooxNotebook(it) }
            activeNotebookId = null
        }
    }

    private fun importBooxNoteFile(file: File) {
        val (targetW, targetH) = computeTargetA4CanvasSizePx()
        setStatusBanner("Opening Boox archive \"${file.name}\"...")
        ioExecutor.execute {
            val created = mutableListOf<NotebookRecord>()
            val sink = StreamingBooxSink(isMultiBatch = false, createdOut = created)
            try {
                BooxNoteImporter.streamFromFile(
                    file = file,
                    fallbackTitle = file.nameWithoutExtension,
                    targetWidthPx = targetW,
                    targetHeightPx = targetH,
                    sink = sink,
                )
                finishBooxImportOnMain(created, file.name)
            } catch (t: Throwable) {
                sink.abortIfIncomplete()
                t.printStackTrace()
                mainHandler.post {
                    setStatusBanner(null)
                    Toast.makeText(this, "Could not parse .note file: ${t.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun importMultipleBooxUris(uris: List<Uri>) {
        if (uris.size == 1) {
            val uri = uris.first()
            val name = queryDisplayName(uri) ?: "Boox Note"
            if (name.lowercase(Locale.US).endsWith(".pdf")) {
                importPdfUri(uri, name)
            } else {
                importBooxNoteUri(uri, name.removeSuffix(".note").removeSuffix(".zip"))
            }
            return
        }
        val (targetW, targetH) = computeTargetA4CanvasSizePx()
        setStatusBanner("Importing ${uris.size} Boox file(s)...")
        ioExecutor.execute {
            var importedCount = 0
            var failedCount = 0
            val defaultBatchFolderId = activeFolder?.id
            for ((index, uri) in uris.withIndex()) {
                val name = queryDisplayName(uri) ?: "Boox Note ${index + 1}"
                val stepPrefix = "File ${index + 1}/${uris.size}"
                mainHandler.post {
                    setStatusBanner("$stepPrefix  •  Preparing \"$name\"...")
                }
                var activeSink: StreamingBooxSink? = null
                try {
                    if (name.lowercase(Locale.US).endsWith(".pdf")) {
                        repository.importPdfNotebook(uri, null, name, defaultBatchFolderId)
                        importedCount++
                    } else {
                        val batchCreated = mutableListOf<NotebookRecord>()
                        val sink = StreamingBooxSink(
                            isMultiBatch = true,
                            createdOut = batchCreated,
                            fileProgressPrefix = stepPrefix,
                        )
                        activeSink = sink
                        BooxNoteImporter.streamFromUri(
                            context = this,
                            uri = uri,
                            fallbackName = name.removeSuffix(".note").removeSuffix(".zip"),
                            targetWidthPx = targetW,
                            targetHeightPx = targetH,
                            sink = sink,
                        )
                        importedCount += batchCreated.size
                    }
                } catch (t: Throwable) {
                    activeSink?.abortIfIncomplete()
                    t.printStackTrace()
                    failedCount++
                }
            }
            mainHandler.post {
                setStatusBanner(null)
                reloadData()
                val msg = if (failedCount > 0) {
                    "Imported $importedCount notebook(s) ($failedCount skipped)"
                } else {
                    "Imported $importedCount Boox notebook(s)!"
                }
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun resolveImportedBooxFolderId(
        folderName: String?,
        isMultiBatch: Boolean,
    ): String? {
        val currentFolder = activeFolder?.id
        if (currentFolder != null) return currentFolder
        val booxFolder = folderName?.trim()?.takeIf { it.isNotEmpty() }
        if (booxFolder != null) {
            return repository.findOrCreateFolder(booxFolder).id
        }
        return if (isMultiBatch) repository.findOrCreateFolder("Boox Notes").id else null
    }

    private fun importBooxNoteUri(uri: Uri, fallbackName: String) {
        val (targetW, targetH) = computeTargetA4CanvasSizePx()
        setStatusBanner("Preparing Boox archive \"$fallbackName\"...")
        ioExecutor.execute {
            val created = mutableListOf<NotebookRecord>()
            val sink = StreamingBooxSink(isMultiBatch = false, createdOut = created)
            try {
                BooxNoteImporter.streamFromUri(
                    context = this,
                    uri = uri,
                    fallbackName = fallbackName,
                    targetWidthPx = targetW,
                    targetHeightPx = targetH,
                    sink = sink,
                )
                finishBooxImportOnMain(created, fallbackName)
            } catch (t: Throwable) {
                sink.abortIfIncomplete()
                t.printStackTrace()
                mainHandler.post {
                    setStatusBanner(null)
                    Toast.makeText(this, "Could not parse .note file: ${t.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun finishBooxImportOnMain(
        createdList: List<NotebookRecord>,
        sourceLabel: String,
    ) {
        if (createdList.isEmpty()) {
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
        mainHandler.post {
            setStatusBanner(null)
            reloadData()
            val summary = if (createdList.size == 1) {
                val nb = createdList.first()
                val folderLabel = repository.getFolderNameById(nb.folderId)
                if (!folderLabel.isNullOrBlank()) {
                    "Imported \"${nb.title}\" (${nb.pageCount} pages) into \"$folderLabel\"!"
                } else {
                    "Imported \"${nb.title}\" (${nb.pageCount} pages)!"
                }
            } else {
                "Imported ${createdList.size} Boox notebooks!"
            }
            Toast.makeText(this, summary, Toast.LENGTH_LONG).show()
            if (createdList.size == 1) {
                openNotebook(createdList.first())
            }
        }
    }

    // ---- Folders & Notebooks CRUD + Paper Editorial Sheets ----

    private fun showCreateFolderDialog() {
        EditorialSheetHelper.buildInputSheetDialog(
            activity = this,
            title = "New Folder",
            subtitle = "Organize notebooks by course, subject, or project",
            hint = "Folder name",
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS,
            confirmText = "Create",
        ) { raw ->
            val name = raw.trim()
            if (name.isNotEmpty()) {
                repository.createFolder(name)
                reloadData()
            }
        }.show()
    }

    private fun showFolderMenu(folder: FolderRecord) {
        val countWord = if (folder.notebookCount == 1) "1 notebook" else "${folder.notebookCount} notebooks"
        EditorialSheetHelper.buildActionSheetDialog(
            activity = this,
            title = folder.name,
            subtitle = "Folder  •  $countWord",
            actions = listOf(
                EditorialSheetHelper.SheetAction(title = "Open Folder") { openFolder(folder) },
                EditorialSheetHelper.SheetAction(title = "Rename Folder") { showRenameFolderDialog(folder) },
                EditorialSheetHelper.SheetAction(
                    title = "Move to Trash",
                    subtitle = "Kept in Trash for ${NoteRepository.TRASH_RETENTION_DAYS} days",
                    destructive = true,
                ) {
                    EditorialSheetHelper.buildConfirmSheetDialog(
                        activity = this,
                        title = "Move Folder to Trash",
                        message = "Move \"${folder.name}\" and its $countWord to Trash? You can restore them anytime within ${NoteRepository.TRASH_RETENTION_DAYS} days.",
                        confirmText = "Move to Trash",
                    ) {
                        repository.deleteFolder(folder.id)
                        if (activeFolder?.id == folder.id) activeFolder = null
                        reloadData()
                        Toast.makeText(this, "Moved \"${folder.name}\" to Trash", Toast.LENGTH_SHORT).show()
                    }.show()
                },
            ),
            closeText = "Close",
        ).show()
    }

    private fun showRenameFolderDialog(folder: FolderRecord) {
        EditorialSheetHelper.buildInputSheetDialog(
            activity = this,
            title = "Rename Folder",
            initialText = folder.name,
            hint = "Folder name",
            confirmText = "Save",
        ) { raw ->
            val trimmed = raw.trim()
            if (trimmed.isNotEmpty()) {
                repository.renameFolder(folder.id, trimmed)
                reloadData()
            }
        }.show()
    }

    private fun showCreateNotebookDialog() {
        var chosenTemplate = AppUiPrefs.getDefaultTemplate(this)
        var chosenScrollMode = NotebookScrollMode.PAGED
        val sheetBinding = DialogNewNotebookBinding.inflate(layoutInflater)
        val dialog = EditorialSheetHelper.createSheetDialog(this, sheetBinding.root, maxWidthDp = 560)

        fun syncFlowSegments() {
            EditorialSheetHelper.styleSegment(
                sheetBinding.segFlowPaged,
                chosenScrollMode == NotebookScrollMode.PAGED,
            )
            EditorialSheetHelper.styleSegment(
                sheetBinding.segFlowContinuous,
                chosenScrollMode == NotebookScrollMode.CONTINUOUS,
            )
        }
        sheetBinding.segFlowPaged.setOnClickListener {
            chosenScrollMode = NotebookScrollMode.PAGED
            syncFlowSegments()
            EditorialSheetHelper.invalidateSheetOnEink(sheetBinding.root)
        }
        sheetBinding.segFlowContinuous.setOnClickListener {
            chosenScrollMode = NotebookScrollMode.CONTINUOUS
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
        val kind = if (notebook.isPdfNotebook) "PDF" else notebook.defaultTemplate.label
        EditorialSheetHelper.buildActionSheetDialog(
            activity = this,
            title = notebook.title,
            subtitle = "$kind  •  ${notebook.pageCount} page(s)  •  ${notebook.scrollMode.label}",
            actions = listOf(
                EditorialSheetHelper.SheetAction(title = "Open Notebook") { openNotebook(notebook) },
                EditorialSheetHelper.SheetAction(
                    title = "Share PDF via QR Code",
                    subtitle = "100% private local Wi-Fi download to phone or laptop",
                    badge = "QR",
                ) { exportNotebookPdfViaQr(notebook) },
                EditorialSheetHelper.SheetAction(
                    title = "Export / Save PDF",
                    subtitle = "Save to device, default folder, or Quick Share",
                ) { exportNotebookPdfFromLibrary(notebook) },
                EditorialSheetHelper.SheetAction(title = "Rename Notebook") { showRenameNotebookDialog(notebook) },
                EditorialSheetHelper.SheetAction(title = "Move to Folder") { showMoveNotebookDialog(notebook) },
                EditorialSheetHelper.SheetAction(
                    title = "Move to Trash",
                    subtitle = "Recoverable for ${NoteRepository.TRASH_RETENTION_DAYS} days",
                    destructive = true,
                ) {
                    EditorialSheetHelper.buildConfirmSheetDialog(
                        activity = this,
                        title = "Move Notebook to Trash",
                        message = "Move \"${notebook.title}\" to Trash? You can restore it anytime within ${NoteRepository.TRASH_RETENTION_DAYS} days.",
                        confirmText = "Move to Trash",
                    ) {
                        repository.deleteNotebook(notebook.id)
                        NotebookThumbnailCache.invalidateNotebook(this, notebook.id)
                        reloadData()
                        Toast.makeText(this, "Moved \"${notebook.title}\" to Trash", Toast.LENGTH_SHORT).show()
                    }.show()
                },
            ),
            closeText = "Close",
        ).show()
    }

    // ---- Paper Editorial Storage, Display, Full Backup (.zip) & Updates Sheet ----

    private fun showStorageSettingsDialog() {
        val sheetBinding = DialogStorageSettingsBinding.inflate(layoutInflater)
        val dialog = EditorialSheetHelper.createSheetDialog(this, sheetBinding.root, maxWidthDp = 580)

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
            sheetBinding.sectionLibraryBackup.visibility = View.VISIBLE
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
        sheetBinding.btnExportZipBackup.setOnClickListener {
            dialog.dismiss()
            val stamp = backupDateFormat.format(Date())
            exportZipBackupLauncher.launch("NotesAlternative-Backup-$stamp.zip")
        }
        sheetBinding.btnRestoreZipBackup.setOnClickListener {
            dialog.dismiss()
            restoreZipBackupLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
        }

        syncSheetState()
        dialog.show()
    }

    // ---- Full Library ZIP Backup & Restore ----

    private fun exportFullZipBackup(destUri: Uri) {
        setStatusBanner("Creating full library .zip backup...")
        ioExecutor.execute {
            try {
                val stats = LibraryBackupManager.exportFullBackupToUri(this, repository, destUri)
                mainHandler.post {
                    setStatusBanner(null)
                    Toast.makeText(
                        this,
                        "Backup saved (${stats.notebookCount} notes, ${stats.folderCount} folders, ${stats.mediaFileCount} media files)",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            } catch (t: Throwable) {
                t.printStackTrace()
                mainHandler.post {
                    setStatusBanner(null)
                    Toast.makeText(this, "Backup failed: ${t.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun confirmAndRestoreZipBackup(sourceUri: Uri) {
        val fileName = queryDisplayName(sourceUri) ?: "selected backup"
        EditorialSheetHelper.buildConfirmSheetDialog(
            activity = this,
            title = "Restore Full Backup",
            message = "Restore library from \"$fileName\"?\n\nThis replaces your current library with all notebooks, folders, images, and PDFs stored inside the backup archive.",
            confirmText = "Restore Backup",
        ) {
            setStatusBanner("Validating & restoring \"$fileName\"...")
            ioExecutor.execute {
                try {
                    val stats = LibraryBackupManager.restoreFullBackupFromUri(this, repository, sourceUri)
                    mainHandler.post {
                        setStatusBanner(null)
                        activeFolder = null
                        reloadData()
                        Toast.makeText(
                            this,
                            "Restored ${stats.notebookCount} notebook(s) & ${stats.folderCount} folder(s)!",
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                } catch (t: Throwable) {
                    t.printStackTrace()
                    mainHandler.post {
                        setStatusBanner(null)
                        Toast.makeText(this, "Restore failed: ${t.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }.show()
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
                        "Notes Alternative v${result.release.versionName} is available on GitHub (installed: v${BuildConfig.VERSION_NAME})"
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
                            "Notes Alternative v${result.release.versionName} is available on GitHub"
                        binding.updateBanner.visibility = View.VISIBLE
                        showUpdateAvailableDialog(result.release)
                    }
                    is AppUpdateManager.CheckResult.UpToDate -> {
                        Toast.makeText(
                            this,
                            "Notes Alternative v${result.currentVersion} is up to date",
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
        EditorialSheetHelper.buildConfirmSheetDialog(
            activity = this,
            title = "Update Available: v${release.versionName}$sizeMb",
            message = "Installed: v${BuildConfig.VERSION_NAME}\nLatest: v${release.versionName}\n\n$notes",
            confirmText = "Download & Install",
            cancelText = "Later",
        ) {
            downloadAndInstallUpdate(release)
        }.show()
    }

    private fun downloadAndInstallUpdate(release: AppUpdateManager.ReleaseInfo) {
        setStatusBanner("Downloading Notes Alternative v${release.versionName}...")
        updateExecutor.execute {
            try {
                val apkFile = AppUpdateManager.downloadReleaseApk(this, release) { pct ->
                    mainHandler.post {
                        if (!isFinishing && !isDestroyed) {
                            setStatusBanner("Downloading Notes Alternative v${release.versionName}... $pct%")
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
                            "Enable 'Allow from this source' for Notes Alternative to install updates directly",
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
        EditorialSheetHelper.buildInputSheetDialog(
            activity = this,
            title = "GitHub Update Repository",
            subtitle = "Format: owner/repo",
            initialText = current,
            hint = "theunseen357/notes-alternative",
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
            confirmText = "Save",
        ) { raw ->
            val saved = AppUpdateManager.setConfiguredRepo(this, raw)
            Toast.makeText(this, "Update repo set to $saved", Toast.LENGTH_SHORT).show()
            onUpdated()
        }.show()
    }

    private fun onNotebookFolderSelected() {
        val label = StorageSettings.getNotebookFolderLabel(this)
        setStatusBanner("Checking selected notebook folder...")
        ioExecutor.execute {
            val existingCount = repository.countArchivesInCustomFolder()
            mainHandler.post {
                setStatusBanner(null)
                if (existingCount > 0) {
                    EditorialSheetHelper.buildActionSheetDialog(
                        activity = this,
                        title = "Existing Backups Found",
                        subtitle = "Found $existingCount Notes Alternative notebook file(s) in $label",
                        actions = listOf(
                            EditorialSheetHelper.SheetAction(
                                title = "Restore & Sync All",
                                subtitle = "Import notebooks from folder and sync current library",
                                badge = "RECOMMENDED",
                            ) {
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
                            },
                            EditorialSheetHelper.SheetAction(
                                title = "Sync Current Library Only",
                                subtitle = "Push existing notebooks to folder without importing",
                            ) { syncAllNotebooksNow() },
                        ),
                        closeText = "Cancel",
                    ).show()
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
        val pageStats = repository.getNotebookExportComplexity(notebook.id)
        val initialQuality = AppUiPrefs.getPdfExportQuality(this)
        val actions = mutableListOf<EditorialSheetHelper.PdfExportAction>()
        actions += EditorialSheetHelper.PdfExportAction(
            title = "Share PDF via QR Code",
            subtitle = "Private local Wi-Fi server — scan from phone or laptop",
            badge = "QR",
        ) { q -> exportNotebookPdfViaQr(notebook, q) }
        if (defaultTree != null) {
            actions += EditorialSheetHelper.PdfExportAction(
                title = "Save PDF to Default Folder",
                subtitle = StorageSettings.getPdfExportFolderLabel(this),
            ) { q -> exportNotebookPdfToDefaultFolder(notebook, defaultTree, q) }
        }
        actions += EditorialSheetHelper.PdfExportAction(
            title = "Save PDF to Device...",
            subtitle = "Choose any folder or filename",
        ) { q ->
            pendingExportNotebook = notebook
            pendingExportQuality = q
            savePdfDocumentLauncher.launch("${notebook.title}.pdf")
        }
        actions += EditorialSheetHelper.PdfExportAction(
            title = "Export & Share PDF",
            subtitle = "Quick Share, email, messaging, or Drive",
        ) { q -> exportNotebookPdfAndShare(notebook, q) }
        actions += EditorialSheetHelper.PdfExportAction(
            title = if (defaultTree != null) "Change Default PDF Folder" else "Set Default PDF Folder",
        ) { pickPdfExportFolderLauncher.launch(defaultTree) }

        EditorialSheetHelper.buildPdfExportSheetDialog(
            activity = this,
            title = "Export \"${notebook.title}\"",
            subtitle = "${notebook.pageCount} page(s)",
            pageStats = pageStats,
            initialQuality = initialQuality,
            onQualityChanged = { q -> AppUiPrefs.setPdfExportQuality(this, q) },
            actions = actions,
            closeText = "Cancel",
        ).show()
    }

    private fun exportNotebookPdfViaQr(
        notebook: NotebookRecord,
        quality: PdfExportQuality = AppUiPrefs.getPdfExportQuality(this),
    ) {
        setStatusBanner("Preparing \"${notebook.title}.pdf\" (${quality.label}) for QR sharing...")
        ioExecutor.execute {
            try {
                val file = NoteExporter.exportNotebookPdf(
                    context = this,
                    repository = repository,
                    notebookId = notebook.id,
                    notebookTitle = notebook.title,
                    fallbackWidthPx = 1754,
                    fallbackHeightPx = 2480,
                    quality = quality,
                )
                mainHandler.post {
                    setStatusBanner(null)
                    if (isFinishing || isDestroyed || file == null) return@post
                    activeQrSession?.close()
                    val session = QrShareSheetHelper.buildQrPdfShareSession(
                        activity = this,
                        pdfFile = file,
                        notebookTitle = notebook.title,
                    ) { sharePdfFileSystemChooser(file) }
                    activeQrSession = session
                    session.dialog.show()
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

    private fun exportNotebookPdfToDefaultFolder(
        notebook: NotebookRecord,
        treeUri: Uri,
        quality: PdfExportQuality = AppUiPrefs.getPdfExportQuality(this),
    ) {
        val label = StorageSettings.getPdfExportFolderLabel(this)
        setStatusBanner("Exporting \"${notebook.title}\" (${quality.label}) to $label...")
        ioExecutor.execute {
            try {
                val fileName = NoteExporter.exportNotebookPdfToTree(
                    context = this,
                    repository = repository,
                    notebookId = notebook.id,
                    notebookTitle = notebook.title,
                    fallbackWidthPx = 1754,
                    fallbackHeightPx = 2480,
                    treeUri = treeUri,
                    quality = quality,
                )
                mainHandler.post {
                    setStatusBanner(null)
                    Toast.makeText(this, "Saved $fileName (${quality.label}) to $label", Toast.LENGTH_LONG).show()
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

    private fun exportNotebookPdfToCustomUri(
        notebook: NotebookRecord,
        destUri: Uri,
        quality: PdfExportQuality = AppUiPrefs.getPdfExportQuality(this),
    ) {
        setStatusBanner("Saving \"${notebook.title}.pdf\" (${quality.label})...")
        ioExecutor.execute {
            try {
                NoteExporter.exportNotebookPdf(
                    context = this,
                    repository = repository,
                    notebookId = notebook.id,
                    notebookTitle = notebook.title,
                    fallbackWidthPx = 1754,
                    fallbackHeightPx = 2480,
                    destinationUri = destUri,
                    quality = quality,
                )
                mainHandler.post {
                    setStatusBanner(null)
                    Toast.makeText(this, "PDF saved (${quality.label})", Toast.LENGTH_LONG).show()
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

    private fun exportNotebookPdfAndShare(
        notebook: NotebookRecord,
        quality: PdfExportQuality = AppUiPrefs.getPdfExportQuality(this),
    ) {
        setStatusBanner("Exporting \"${notebook.title}\" (${quality.label}) to PDF...")
        ioExecutor.execute {
            try {
                val file = NoteExporter.exportNotebookPdf(
                    context = this,
                    repository = repository,
                    notebookId = notebook.id,
                    notebookTitle = notebook.title,
                    fallbackWidthPx = 1754,
                    fallbackHeightPx = 2480,
                    quality = quality,
                )
                mainHandler.post {
                    setStatusBanner(null)
                    if (file != null) sharePdfFileSystemChooser(file)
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

    private fun sharePdfFileSystemChooser(file: File) {
        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "Share ${file.name}"))
    }

    private fun showRenameNotebookDialog(notebook: NotebookRecord) {
        EditorialSheetHelper.buildInputSheetDialog(
            activity = this,
            title = "Rename Notebook",
            initialText = notebook.title,
            hint = "Notebook title",
            confirmText = "Save",
        ) { raw ->
            val trimmed = raw.trim()
            if (trimmed.isNotEmpty()) {
                repository.renameNotebook(notebook.id, trimmed)
                reloadData()
            }
        }.show()
    }

    private fun showMoveNotebookDialog(notebook: NotebookRecord) {
        val actions = mutableListOf<EditorialSheetHelper.SheetAction>()
        actions += EditorialSheetHelper.SheetAction(
            title = "Library (Root)",
            selected = notebook.folderId == null,
            badge = if (notebook.folderId == null) "CURRENT" else null,
        ) {
            repository.moveNotebookToFolder(notebook.id, null)
            reloadData()
        }
        for (f in allFolders) {
            val isCurrent = notebook.folderId == f.id
            actions += EditorialSheetHelper.SheetAction(
                title = f.name,
                subtitle = "${f.notebookCount} note(s)",
                selected = isCurrent,
                badge = if (isCurrent) "CURRENT" else null,
            ) {
                repository.moveNotebookToFolder(notebook.id, f.id)
                reloadData()
            }
        }
        EditorialSheetHelper.buildActionSheetDialog(
            activity = this,
            title = "Move to Folder",
            subtitle = notebook.title,
            actions = actions,
            closeText = "Cancel",
        ).show()
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }

    private inner class LibraryGridAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        override fun getItemViewType(position: Int): Int {
            val isFolder = entries[position] is GridEntry.FolderEntry
            return when (currentViewMode) {
                LibraryViewMode.LARGE_GRID -> if (isFolder) TYPE_FOLDER_LARGE else TYPE_NOTEBOOK_LARGE
                LibraryViewMode.COMPACT_GRID -> if (isFolder) TYPE_FOLDER_COMPACT else TYPE_NOTEBOOK_COMPACT
                LibraryViewMode.LIST -> if (isFolder) TYPE_FOLDER_ROW else TYPE_NOTEBOOK_ROW
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return when (viewType) {
                TYPE_FOLDER_LARGE -> {
                    val b = ItemFolderCardBinding.inflate(inflater, parent, false)
                    FolderVH(b.root, b.folderCountPill, b.folderTitle, b.folderSubtitle, b.folderMenuBtn)
                }
                TYPE_FOLDER_COMPACT -> {
                    val b = ItemFolderCardCompactBinding.inflate(inflater, parent, false)
                    FolderVH(b.root, b.folderCountPill, b.folderTitle, b.folderSubtitle, b.folderMenuBtn)
                }
                TYPE_FOLDER_ROW -> {
                    val b = ItemFolderRowBinding.inflate(inflater, parent, false)
                    FolderVH(b.root, b.folderCountPill, b.folderTitle, b.folderSubtitle, b.folderMenuBtn)
                }
                TYPE_NOTEBOOK_COMPACT -> {
                    val b = ItemNotebookCardCompactBinding.inflate(inflater, parent, false)
                    NotebookVH(b.root, b.notebookCoverFrame, b.notebookThumb, b.notebookPdfBadge, b.notebookPageBadge, b.notebookTitle, b.notebookMeta, b.notebookMenuBtn)
                }
                TYPE_NOTEBOOK_ROW -> {
                    val b = ItemNotebookRowBinding.inflate(inflater, parent, false)
                    NotebookVH(b.root, b.notebookCoverFrame, b.notebookThumb, b.notebookPdfBadge, b.notebookPageBadge, b.notebookTitle, b.notebookMeta, b.notebookMenuBtn)
                }
                else -> {
                    val b = ItemNotebookCardBinding.inflate(inflater, parent, false)
                    NotebookVH(b.root, b.notebookCoverFrame, b.notebookThumb, b.notebookPdfBadge, b.notebookPageBadge, b.notebookTitle, b.notebookMeta, b.notebookMenuBtn)
                }
            }
        }

        override fun getItemCount(): Int = entries.size

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val entry = entries[position]) {
                is GridEntry.FolderEntry -> {
                    val h = holder as FolderVH
                    val f = entry.folder
                    val countWord = if (f.notebookCount == 1) "1 note" else "${f.notebookCount} notes"
                    h.countPill.text = countWord
                    h.title.text = f.name
                    h.subtitle.text = if (currentViewMode == LibraryViewMode.LIST) "Folder" else "Folder  •  $countWord"
                    h.itemView.setOnClickListener { openFolder(f) }
                    h.menuBtn.setOnClickListener { showFolderMenu(f) }
                }
                is GridEntry.NotebookEntry -> {
                    val h = holder as NotebookVH
                    val nb = entry.notebook

                    h.title.text = nb.title
                    h.pdfBadge.visibility = if (nb.isPdfNotebook) View.VISIBLE else View.GONE
                    h.pageBadge.text = if (nb.isContinuousScroll) "${nb.pageCount}p ∞" else "${nb.pageCount}p"
                    val kind = if (nb.isPdfNotebook) "PDF" else nb.defaultTemplate.label
                    h.meta.text = "$kind  •  ${dateFormat.format(Date(nb.updatedAt))}"

                    h.coverFrame.clipToOutline = true
                    val cacheKey = NotebookThumbnailCache.buildNotebookKey(nb)
                    h.thumb.tag = cacheKey
                    val cached = NotebookThumbnailCache.getCached(cacheKey)
                    if (cached != null) {
                        h.thumb.setImageBitmap(cached)
                    } else {
                        h.thumb.setImageDrawable(null)
                        h.thumb.setBackgroundColor(Color.WHITE)
                        NotebookThumbnailCache.loadNotebookCoverAsync(
                            context = this@LibraryActivity,
                            repository = repository,
                            notebook = nb,
                        ) { loadedKey, bmp ->
                            if (h.thumb.tag == loadedKey && bmp != null && !bmp.isRecycled) {
                                h.thumb.setImageBitmap(bmp)
                            }
                        }
                    }

                    h.itemView.setOnClickListener { openNotebook(nb) }
                    h.menuBtn.setOnClickListener { showNotebookMenu(nb) }
                }
            }
        }

        inner class FolderVH(
            root: View,
            val countPill: TextView,
            val title: TextView,
            val subtitle: TextView,
            val menuBtn: ImageButton,
        ) : RecyclerView.ViewHolder(root)

        inner class NotebookVH(
            root: View,
            val coverFrame: FrameLayout,
            val thumb: ImageView,
            val pdfBadge: TextView,
            val pageBadge: TextView,
            val title: TextView,
            val meta: TextView,
            val menuBtn: ImageButton,
        ) : RecyclerView.ViewHolder(root)
    }

    companion object {
        private const val TYPE_FOLDER_LARGE = 0
        private const val TYPE_NOTEBOOK_LARGE = 1
        private const val TYPE_FOLDER_COMPACT = 2
        private const val TYPE_NOTEBOOK_COMPACT = 3
        private const val TYPE_FOLDER_ROW = 4
        private const val TYPE_NOTEBOOK_ROW = 5
    }
}
