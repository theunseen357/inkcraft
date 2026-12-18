package com.inkcraft.onyx.ui

import android.app.Activity
import android.graphics.Typeface
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.inkcraft.onyx.R
import com.inkcraft.onyx.databinding.ItemTemplateOptionBinding
import com.inkcraft.onyx.model.PageTemplate
import com.onyx.android.sdk.api.device.epd.EpdController
import com.onyx.android.sdk.api.device.epd.UpdateMode
import kotlin.math.min

/**
 * Shared helpers & builders for rendering crisp monochrome Paper Editorial modal sheets,
 * action pickers, toggle sheets, input sheets, and confirmations on 300 PPI E-Ink.
 *
 * Guarantees bounded height (<= 88% of screen height) and generous width so NO dialog ever
 * clips vertically or horizontally at Standard (1.0x), Large (1.15x), or Extra Large (1.28x).
 */
object EditorialSheetHelper {

    data class SheetAction(
        val title: String,
        val subtitle: String? = null,
        val badge: String? = null,
        val destructive: Boolean = false,
        val selected: Boolean = false,
        val onClick: () -> Unit,
    )

    fun createSheetDialog(
        activity: Activity,
        contentView: View,
        maxWidthDp: Int = 620,
        widthFraction: Float = 0.90f,
        maxHeightFraction: Float = 0.88f,
    ): AlertDialog {
        val dialog = AlertDialog.Builder(activity)
            .setView(contentView)
            .create()
        dialog.setOnShowListener {
            dialog.window?.let { win ->
                win.setBackgroundDrawableResource(android.R.color.transparent)
                val dm = activity.resources.displayMetrics
                val maxW = (maxWidthDp * dm.density).toInt()
                val desiredW = min((dm.widthPixels * widthFraction).toInt(), maxW)
                val maxH = (dm.heightPixels * maxHeightFraction).toInt()

                contentView.measure(
                    View.MeasureSpec.makeMeasureSpec(desiredW, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                )
                val desiredH = if (contentView.measuredHeight > maxH) {
                    maxH
                } else {
                    WindowManager.LayoutParams.WRAP_CONTENT
                }
                win.setLayout(desiredW, desiredH)
                runCatching { EpdController.invalidate(win.decorView, UpdateMode.DU) }
            }
        }
        return dialog
    }

    /**
     * Builds a cohesive monochrome Paper Editorial Action Sheet (replaces unstyled AlertDialog lists).
     */
    fun buildActionSheetDialog(
        activity: Activity,
        title: String,
        subtitle: String? = null,
        actions: List<SheetAction>,
        closeText: String = "Close",
        footerPrimaryText: String? = null,
        onFooterPrimary: (() -> Unit)? = null,
    ): AlertDialog {
        val dp = activity.resources.displayMetrics.density
        val black = ContextCompat.getColor(activity, R.color.black)
        val white = ContextCompat.getColor(activity, R.color.white)
        val muted = ContextCompat.getColor(activity, R.color.eink_muted)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_sheet)
        }

        // Fixed sticky header
        val header = buildSheetHeader(activity, title, subtitle, closeText) {
            // dismissed below via tag
        }
        root.addView(header.first)
        root.addView(buildDivider(activity))

        // Scrollable action list
        val scroll = ScrollView(activity).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = false
        }
        val listCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val padH = (20 * dp).toInt()
            val padV = (14 * dp).toInt()
            setPadding(padH, padV, padH, padV)
        }

        val dialogHolder = arrayOfNulls<AlertDialog>(1)
        header.second.setOnClickListener { dialogHolder[0]?.dismiss() }

        actions.forEachIndexed { index, action ->
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(
                    if (action.selected) R.drawable.bg_island_active else R.drawable.bg_editorial_tile,
                )
                val pH = (14 * dp).toInt()
                val pV = (12 * dp).toInt()
                setPadding(pH, pV, pH, pV)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    if (index > 0) topMargin = (8 * dp).toInt()
                }
            }

            val textCol = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val titleView = TextView(activity).apply {
                text = action.title
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                setTextColor(if (action.selected) white else black)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            textCol.addView(titleView)

            if (!action.subtitle.isNullOrBlank()) {
                val subView = TextView(activity).apply {
                    text = action.subtitle
                    textSize = 11.5f
                    setTextColor(if (action.selected) 0xFFDDDDDD.toInt() else muted)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = (2 * dp).toInt() }
                }
                textCol.addView(subView)
            }
            row.addView(textCol)

            if (!action.badge.isNullOrBlank()) {
                val badgeView = TextView(activity).apply {
                    text = action.badge
                    textSize = 11f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(if (action.selected) black else white)
                    setBackgroundResource(
                        if (action.selected) R.drawable.bg_editorial_pill_btn else R.drawable.bg_island_active,
                    )
                    gravity = Gravity.CENTER
                    setPadding((9 * dp).toInt(), (4 * dp).toInt(), (9 * dp).toInt(), (4 * dp).toInt())
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { marginStart = (8 * dp).toInt() }
                }
                row.addView(badgeView)
            } else if (action.destructive) {
                val tagView = TextView(activity).apply {
                    text = "DELETE"
                    textSize = 10f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(black)
                    setBackgroundResource(R.drawable.bg_seg_normal)
                    gravity = Gravity.CENTER
                    setPadding((8 * dp).toInt(), (3 * dp).toInt(), (8 * dp).toInt(), (3 * dp).toInt())
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { marginStart = (8 * dp).toInt() }
                }
                row.addView(tagView)
            }

            row.setOnClickListener {
                dialogHolder[0]?.dismiss()
                action.onClick()
            }
            listCol.addView(row)
        }

        scroll.addView(listCol)
        root.addView(
            scroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )

        if (!footerPrimaryText.isNullOrBlank() && onFooterPrimary != null) {
            root.addView(buildDivider(activity))
            val footer = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                val p = (16 * dp).toInt()
                setPadding((20 * dp).toInt(), (12 * dp).toInt(), (20 * dp).toInt(), p)
            }
            val btn = TextView(activity).apply {
                text = footerPrimaryText
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setTextColor(white)
                setBackgroundResource(R.drawable.bg_island_active)
                gravity = Gravity.CENTER
                setPadding((18 * dp).toInt(), (10 * dp).toInt(), (18 * dp).toInt(), (10 * dp).toInt())
                setOnClickListener {
                    dialogHolder[0]?.dismiss()
                    onFooterPrimary()
                }
            }
            footer.addView(btn)
            root.addView(footer)
        }

        val dialog = createSheetDialog(activity, root, maxWidthDp = 520, widthFraction = 0.86f)
        dialogHolder[0] = dialog
        return dialog
    }

    /**
     * Builds a Paper Editorial Multi-Toggle Sheet (with crisp ON/OFF pills per row).
     */
    fun buildMultiChoiceSheetDialog(
        activity: Activity,
        title: String,
        subtitle: String? = null,
        items: List<Pair<String, Boolean>>,
        saveText: String = "Save",
        onSave: (BooleanArray) -> Unit,
    ): AlertDialog {
        val dp = activity.resources.displayMetrics.density
        val black = ContextCompat.getColor(activity, R.color.black)
        val white = ContextCompat.getColor(activity, R.color.white)
        val states = BooleanArray(items.size) { items[it].second }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_sheet)
        }
        val dialogHolder = arrayOfNulls<AlertDialog>(1)
        val header = buildSheetHeader(activity, title, subtitle, "Cancel") {
            dialogHolder[0]?.dismiss()
        }
        root.addView(header.first)
        root.addView(buildDivider(activity))

        val scroll = ScrollView(activity).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val listCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (14 * dp).toInt(), (20 * dp).toInt(), (14 * dp).toInt())
        }

        items.forEachIndexed { idx, (label, _) ->
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_editorial_tile)
                setPadding((14 * dp).toInt(), (11 * dp).toInt(), (14 * dp).toInt(), (11 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    if (idx > 0) topMargin = (8 * dp).toInt()
                }
            }
            val txt = TextView(activity).apply {
                text = label
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                setTextColor(black)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val pill = TextView(activity).apply {
                gravity = Gravity.CENTER
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams((62 * dp).toInt(), (32 * dp).toInt())
            }
            styleTogglePill(pill, states[idx])
            row.setOnClickListener {
                states[idx] = !states[idx]
                styleTogglePill(pill, states[idx])
                invalidateSheetOnEink(root)
            }
            row.addView(txt)
            row.addView(pill)
            listCol.addView(row)
        }

        scroll.addView(listCol)
        root.addView(
            scroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        root.addView(buildDivider(activity))

        val footer = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding((20 * dp).toInt(), (12 * dp).toInt(), (20 * dp).toInt(), (16 * dp).toInt())
        }
        val btnSave = TextView(activity).apply {
            text = saveText
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(white)
            setBackgroundResource(R.drawable.bg_island_active)
            gravity = Gravity.CENTER
            setPadding((22 * dp).toInt(), (10 * dp).toInt(), (22 * dp).toInt(), (10 * dp).toInt())
            setOnClickListener {
                dialogHolder[0]?.dismiss()
                onSave(states)
            }
        }
        footer.addView(btnSave)
        root.addView(footer)

        val dialog = createSheetDialog(activity, root, maxWidthDp = 500, widthFraction = 0.86f)
        dialogHolder[0] = dialog
        return dialog
    }

    /**
     * Builds a Paper Editorial Input Sheet (replaces unstyled EditText AlertDialogs).
     */
    fun buildInputSheetDialog(
        activity: Activity,
        title: String,
        subtitle: String? = null,
        initialText: String = "",
        hint: String = "",
        inputType: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
        confirmText: String = "Save",
        onConfirm: (String) -> Unit,
    ): AlertDialog {
        val dp = activity.resources.displayMetrics.density
        val black = ContextCompat.getColor(activity, R.color.black)
        val white = ContextCompat.getColor(activity, R.color.white)
        val muted = ContextCompat.getColor(activity, R.color.eink_muted)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_sheet)
        }
        val dialogHolder = arrayOfNulls<AlertDialog>(1)
        val header = buildSheetHeader(activity, title, subtitle, "Cancel") {
            dialogHolder[0]?.dismiss()
        }
        root.addView(header.first)
        root.addView(buildDivider(activity))

        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (16 * dp).toInt(), (20 * dp).toInt(), (16 * dp).toInt())
        }
        val edit = EditText(activity).apply {
            setText(initialText)
            setSelection(initialText.length)
            this.hint = hint
            this.inputType = inputType
            setSingleLine(true)
            textSize = 15f
            setTextColor(black)
            setHintTextColor(muted)
            setBackgroundResource(R.drawable.bg_editorial_tile)
            setPadding((14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        body.addView(edit)

        val btnRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (16 * dp).toInt() }
        }
        val btnConfirm = TextView(activity).apply {
            text = confirmText
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(white)
            setBackgroundResource(R.drawable.bg_island_active)
            gravity = Gravity.CENTER
            setPadding((22 * dp).toInt(), (10 * dp).toInt(), (22 * dp).toInt(), (10 * dp).toInt())
            setOnClickListener {
                val value = edit.text?.toString().orEmpty()
                dialogHolder[0]?.dismiss()
                onConfirm(value)
            }
        }
        btnRow.addView(btnConfirm)
        body.addView(btnRow)
        root.addView(body)

        val dialog = createSheetDialog(activity, root, maxWidthDp = 480, widthFraction = 0.86f)
        dialogHolder[0] = dialog
        return dialog
    }

    /**
     * Builds a Paper Editorial Confirmation Sheet (replaces unstyled confirmation AlertDialogs).
     */
    fun buildConfirmSheetDialog(
        activity: Activity,
        title: String,
        message: String,
        confirmText: String = "Confirm",
        cancelText: String = "Cancel",
        onConfirm: () -> Unit,
    ): AlertDialog {
        val dp = activity.resources.displayMetrics.density
        val black = ContextCompat.getColor(activity, R.color.black)
        val white = ContextCompat.getColor(activity, R.color.white)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_sheet)
        }
        val dialogHolder = arrayOfNulls<AlertDialog>(1)
        val header = buildSheetHeader(activity, title, null, null) {}
        root.addView(header.first)
        root.addView(buildDivider(activity))

        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (16 * dp).toInt(), (20 * dp).toInt(), (18 * dp).toInt())
        }
        val msgView = TextView(activity).apply {
            text = message
            textSize = 14f
            setTextColor(black)
            setLineSpacing(4 * dp, 1f)
        }
        body.addView(msgView)

        val btnRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (18 * dp).toInt() }
        }
        val btnCancel = TextView(activity).apply {
            text = cancelText
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            setBackgroundResource(R.drawable.bg_editorial_pill_btn)
            gravity = Gravity.CENTER
            setPadding((18 * dp).toInt(), (10 * dp).toInt(), (18 * dp).toInt(), (10 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = (10 * dp).toInt() }
            setOnClickListener { dialogHolder[0]?.dismiss() }
        }
        val btnOk = TextView(activity).apply {
            text = confirmText
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(white)
            setBackgroundResource(R.drawable.bg_island_active)
            gravity = Gravity.CENTER
            setPadding((20 * dp).toInt(), (10 * dp).toInt(), (20 * dp).toInt(), (10 * dp).toInt())
            setOnClickListener {
                dialogHolder[0]?.dismiss()
                onConfirm()
            }
        }
        btnRow.addView(btnCancel)
        btnRow.addView(btnOk)
        body.addView(btnRow)
        root.addView(body)

        val dialog = createSheetDialog(activity, root, maxWidthDp = 460, widthFraction = 0.84f)
        dialogHolder[0] = dialog
        return dialog
    }

    private fun buildSheetHeader(
        activity: Activity,
        title: String,
        subtitle: String?,
        closeText: String?,
        onClose: () -> Unit,
    ): Pair<LinearLayout, TextView> {
        val dp = activity.resources.displayMetrics.density
        val black = ContextCompat.getColor(activity, R.color.black)
        val muted = ContextCompat.getColor(activity, R.color.eink_muted)

        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((20 * dp).toInt(), (16 * dp).toInt(), (20 * dp).toInt(), (14 * dp).toInt())
        }
        val titleCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (10 * dp).toInt()
            }
        }
        val txtTitle = TextView(activity).apply {
            text = title
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        titleCol.addView(txtTitle)
        if (!subtitle.isNullOrBlank()) {
            val txtSub = TextView(activity).apply {
                text = subtitle
                textSize = 12f
                setTextColor(muted)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = (2 * dp).toInt() }
            }
            titleCol.addView(txtSub)
        }
        row.addView(titleCol)

        val btnClose = TextView(activity).apply {
            text = closeText ?: ""
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(black)
            setBackgroundResource(R.drawable.bg_editorial_pill_btn)
            gravity = Gravity.CENTER
            setPadding((14 * dp).toInt(), (8 * dp).toInt(), (14 * dp).toInt(), (8 * dp).toInt())
            visibility = if (closeText.isNullOrBlank()) View.GONE else View.VISIBLE
            setOnClickListener { onClose() }
        }
        row.addView(btnClose)
        return row to btnClose
    }

    private fun buildDivider(activity: Activity): View {
        val dp = activity.resources.displayMetrics.density
        return View(activity).apply {
            setBackgroundColor(0xFFD4D4D4.toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (1 * dp).toInt().coerceAtLeast(1),
            )
        }
    }

    fun styleSegment(view: TextView, selected: Boolean) {
        val ctx = view.context
        view.setBackgroundResource(if (selected) R.drawable.bg_seg_selected else R.drawable.bg_seg_normal)
        view.setTextColor(ContextCompat.getColor(ctx, if (selected) R.color.white else R.color.black))
    }

    fun styleTogglePill(view: TextView, enabled: Boolean) {
        val ctx = view.context
        view.text = if (enabled) "ON" else "OFF"
        view.setBackgroundResource(if (enabled) R.drawable.bg_seg_selected else R.drawable.bg_seg_normal)
        view.setTextColor(ContextCompat.getColor(ctx, if (enabled) R.color.white else R.color.black))
    }

    /**
     * Populates a horizontal container with miniature monochrome paper preview cards for every [PageTemplate].
     */
    fun populateTemplatePicker(
        inflater: LayoutInflater,
        container: LinearLayout,
        initialSelection: PageTemplate,
        onSelected: (PageTemplate) -> Unit,
    ) {
        container.removeAllViews()
        val templates = PageTemplate.values()
        var current = initialSelection
        val bindings = mutableListOf<Pair<PageTemplate, ItemTemplateOptionBinding>>()

        fun syncSelection() {
            val ctx = container.context
            val black = ContextCompat.getColor(ctx, R.color.black)
            val muted = ContextCompat.getColor(ctx, R.color.eink_muted)
            val padPx = (3 * ctx.resources.displayMetrics.density).toInt()
            for ((tpl, b) in bindings) {
                val active = tpl == current
                b.tplCardFrame.setBackgroundResource(
                    if (active) R.drawable.bg_editorial_card_selected else R.drawable.bg_editorial_thumb,
                )
                b.tplCardFrame.setPadding(padPx, padPx, padPx, padPx)
                b.tplLabel.setTextColor(if (active) black else muted)
                b.tplLabel.setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
            }
        }

        for (tpl in templates) {
            val itemBinding = ItemTemplateOptionBinding.inflate(inflater, container, false)
            itemBinding.tplPreview.template = tpl
            itemBinding.tplLabel.text = tpl.label
            itemBinding.root.setOnClickListener {
                current = tpl
                syncSelection()
                onSelected(tpl)
            }
            bindings += tpl to itemBinding
            container.addView(itemBinding.root)
        }
        syncSelection()
    }

    fun invalidateSheetOnEink(root: View) {
        root.invalidate()
        runCatching { EpdController.invalidate(root, UpdateMode.DU) }
    }
}
