package com.inkcraft.onyx.ui

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.View
import com.inkcraft.onyx.data.NotebookThumbnailCache
import com.inkcraft.onyx.model.PageTemplate

/**
 * Lightweight monochrome View that renders a crisp miniature paper template preview
 * (Blank, Ruled, Wide Ruled, Grid, Dot Grid, Cornell) inside Paper Editorial sheets.
 */
class TemplatePreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    var template: PageTemplate = PageTemplate.BLANK
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        NotebookThumbnailCache.drawMiniTemplate(canvas, width, height, template)
    }
}
