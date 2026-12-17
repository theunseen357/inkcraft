package com.inkcraft.onyx.ui

import android.app.Activity
import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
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
 * Shared helpers for rendering crisp monochrome Paper Editorial modal sheets and controls on E-Ink.
 */
object EditorialSheetHelper {

    fun createSheetDialog(
        activity: Activity,
        contentView: View,
        maxWidthDp: Int = 560,
        widthFraction: Float = 0.88f,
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
                win.setLayout(desiredW, WindowManager.LayoutParams.WRAP_CONTENT)
                runCatching { EpdController.invalidate(win.decorView, UpdateMode.DU) }
            }
        }
        return dialog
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
