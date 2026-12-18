package com.inkcraft.onyx.pen;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.SurfaceView;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;

import com.inkcraft.onyx.data.PdfPageRenderer;
import com.inkcraft.onyx.model.PageHistory;
import com.inkcraft.onyx.model.PageImage;
import com.inkcraft.onyx.model.PageTemplate;
import com.inkcraft.onyx.model.TemplateRenderer;
import com.inkcraft.onyx.model.ViewportState;
import com.inkcraft.onyx.pen.data.InteractiveMode;
import com.inkcraft.onyx.pen.data.ShapeFactory;
import com.inkcraft.onyx.pen.data.StrokeColor;
import com.inkcraft.onyx.pen.erase.data.EraseTypes;
import com.inkcraft.onyx.pen.erase.util.EraserTrackHelper;
import com.inkcraft.onyx.pen.helper.RendererHelper;
import com.inkcraft.onyx.pen.shape.Shape;
import com.inkcraft.onyx.pen.util.PenInfoUtils;
import com.onyx.android.sdk.api.device.epd.EpdController;
import com.onyx.android.sdk.api.device.epd.UpdateMode;
import com.onyx.android.sdk.data.PenConstant;
import com.onyx.android.sdk.data.note.TouchPoint;
import com.onyx.android.sdk.device.Device;
import com.onyx.android.sdk.pen.RawInputCallback;
import com.onyx.android.sdk.pen.TouchHelper;
import com.onyx.android.sdk.pen.data.TouchPointList;
import com.onyx.android.sdk.pen.style.StrokeStyle;
import com.onyx.android.sdk.rx.RxScheduler;
import com.onyx.android.sdk.utils.BitmapUtils;
import com.onyx.android.sdk.utils.CanvasUtils;
import com.onyx.android.sdk.utils.Debug;
import com.onyx.android.sdk.utils.ResManager;
import com.onyx.android.sdk.utils.ViewUtils;

import org.greenrobot.eventbus.EventBus;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.reactivex.Observable;
import io.reactivex.Scheduler;

public class PenManager {
    private static final float PARTIAL_REFRESH_MAX_AREA_RATIO = 0.90f;
    private static final Float ERASE_PEN_OPACITY = 0.5F;
    private static final Float ERASE_PEN_BLACK_OPACITY = 0.1F;

    private EventBus eventBus;
    private RxScheduler rxScheduler;
    private RendererHelper rendererHelper;

    private SurfaceView surfaceView;
    private TouchHelper touchHelper;
    private boolean hostSurfaceAttached;
    private boolean rawSessionNeedsRestart;
    private final Rect lastAttachedGlobalRect = new Rect();
    private volatile int logicalPageHeightPx = 0;

    private InteractiveMode currentMode = InteractiveMode.SCRIBBLE;

    private List<Shape> drawShape = new ArrayList<>();
    private final PageHistory<Shape> pageHistory = new PageHistory<>();
    private volatile PageTemplate pageTemplate = PageTemplate.BLANK;
    private volatile String currentPdfPath = null;
    private volatile int currentPdfPageIndex = -1;
    private final List<PageImage> pageImages = new ArrayList<>();
    private final Map<String, Bitmap> imageBitmapCache = new HashMap<>();
    private volatile ViewportState viewportState = ViewportState.Companion.getIDENTITY();
    private volatile PageStateListener pageStateListener;

    // Hardware-blit dirty-rect Lasso drag preview cache (30fps monochrome E-Ink smoothness)
    private static final float LASSO_FLOAT_PAD_PX = 16f;
    private static final float LASSO_HANDLE_HALF_PX = 11f;
    private Bitmap lassoDragBaseBitmap;
    private Bitmap lassoDragFloatBitmap;
    private final RectF lassoOrigSelScreenRect = new RectF();
    private final RectF lassoLastBlittedScreenRect = new RectF();
    private final Paint lassoDragBoxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lassoDragHandleFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lassoDragHandleStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lassoDragImgPaint = new Paint(Paint.FILTER_BITMAP_FLAG);

    public interface PageStateListener {
        void onPageStateChanged(boolean canUndo, boolean canRedo, int shapeCount, boolean mutated);
    }

    public PenManager(EventBus eventBus) {
        this.eventBus = eventBus;
        lassoDragBoxPaint.setColor(Color.BLACK);
        lassoDragBoxPaint.setStyle(Paint.Style.STROKE);
        lassoDragBoxPaint.setStrokeWidth(3f);
        lassoDragHandleFill.setColor(Color.BLACK);
        lassoDragHandleFill.setStyle(Paint.Style.FILL);
        lassoDragHandleStroke.setColor(Color.WHITE);
        lassoDragHandleStroke.setStyle(Paint.Style.STROKE);
        lassoDragHandleStroke.setStrokeWidth(2.5f);
    }

    public void setPageStateListener(PageStateListener listener) {
        this.pageStateListener = listener;
    }

    public PageTemplate getPageTemplate() {
        return pageTemplate;
    }

    public void setPageTemplate(PageTemplate template) {
        this.pageTemplate = template != null ? template : PageTemplate.BLANK;
    }

    public void setPdfBackground(@Nullable String pdfPath, int pdfPageIndex) {
        this.currentPdfPath = pdfPath;
        this.currentPdfPageIndex = pdfPageIndex;
    }

    public void setLogicalPageHeightPx(int heightPx) {
        this.logicalPageHeightPx = Math.max(0, heightPx);
    }

    public int getLogicalPageHeightPx() {
        return logicalPageHeightPx;
    }

    public int getLogicalPageHeight(int fallbackHeight) {
        return Math.max(fallbackHeight, logicalPageHeightPx);
    }

    public ViewportState getViewportState() {
        return viewportState;
    }

    public float getViewportScale() {
        return viewportState.getScale();
    }

    public TouchPoint screenToPagePoint(TouchPoint src) {
        if (src == null) {
            return null;
        }
        ViewportState vp = viewportState;
        TouchPoint copy = new TouchPoint(src);
        if (vp.isZoomed()) {
            copy.x = vp.screenToPageX(src.x);
            copy.y = vp.screenToPageY(src.y);
        }
        return copy;
    }

    public TouchPointList screenToPagePoints(TouchPointList src) {
        TouchPointList out = new TouchPointList();
        if (src == null) {
            return out;
        }
        ViewportState vp = viewportState;
        boolean zoomed = vp.isZoomed();
        for (TouchPoint p : src.getPoints()) {
            if (p == null) {
                continue;
            }
            TouchPoint copy = new TouchPoint(p);
            if (zoomed) {
                copy.x = vp.screenToPageX(p.x);
                copy.y = vp.screenToPageY(p.y);
            }
            out.add(copy);
        }
        return out;
    }

    public RectF pageRectToScreen(@Nullable RectF pageRect) {
        if (pageRect == null) {
            return null;
        }
        ViewportState vp = viewportState;
        if (!vp.isZoomed()) {
            return new RectF(pageRect);
        }
        return vp.pageRectToScreen(pageRect);
    }

    public List<PageImage> getPageImagesSnapshot() {
        synchronized (pageImages) {
            return new ArrayList<>(pageImages);
        }
    }

    /**
     * Commits a Hold-to-Snap geometric shape, clears the rough raw overlay ink ONLY in the shape's
     * dirty rectangle via refreshPartial(), and optionally keeps raw drawing live.
     */
    @WorkerThread
    public void commitSnappedShapeAndRefresh(@NonNull Shape snappedShape, @Nullable RectF roughPageBounds) {
        commitSnappedShapeAndRefresh(snappedShape, roughPageBounds, true);
    }

    @WorkerThread
    public void commitSnappedShapeAndRefresh(
            @NonNull Shape snappedShape,
            @Nullable RectF roughPageBounds,
            boolean resumeRawRenderAfter) {
        List<Shape> before = new ArrayList<>(drawShape);
        drawShape.add(snappedShape);
        RectF dirty = null;
        if (roughPageBounds != null && !roughPageBounds.isEmpty()) {
            dirty = new RectF(roughPageBounds);
        }
        if (snappedShape.getBoundingRect() != null) {
            if (dirty == null) {
                dirty = new RectF(snappedShape.getBoundingRect());
            } else {
                dirty.union(snappedShape.getBoundingRect());
            }
        }
        float pad = Math.max(24f, snappedShape.getRenderStrokeWidth() + 14f);
        if (dirty != null) {
            dirty.inset(-pad, -pad);
        }
        setRawDrawingRenderEnabled(false);
        getRenderContext().eraseArgs = null;
        if (dirty != null && getRenderContext().bitmap != null) {
            RectF screenRefresh = redrawDirtyRegionToBitmap(dirty);
            try {
                if (screenRefresh != null) {
                    refreshPartial(screenRefresh);
                } else {
                    redrawAllShapesToBitmap();
                    renderToScreen();
                }
            } catch (Exception e) {
                e.printStackTrace();
                redrawAllShapesToBitmap();
                renderToScreen();
            }
        } else {
            redrawAllShapesToBitmap();
            renderToScreen();
        }
        if (resumeRawRenderAfter) {
            setRawDrawingRenderEnabled(true);
        }
        recordHistoryBeforeMutation(before);
    }

    /**
     * Atomically evaluates a detected Scribble-to-Erase gesture against existing strokes on the page.
     *  - If the scribble intersects >= 1 existing strokes: erases them, clears the raw scribble ink
     *    via partial E-Ink refresh, records Undo history, and returns true.
     *  - If the scribble touched NO existing strokes (empty paper): commits [fallbackShape] as normal ink
     *    and returns false (preventing false positives when doodling or shading on blank space).
     */
    @WorkerThread
    public boolean tryScribbleEraseOrCommitShape(
            @NonNull TouchPointList scribblePagePoints,
            @NonNull Shape fallbackShape) {
        List<TouchPoint> raw = scribblePagePoints.getPoints();
        if (raw == null || raw.isEmpty()) {
            commitShapeDirectly(fallbackShape);
            return false;
        }
        RectF scribbleBox = null;
        TouchPointList sampled = new TouchPointList();
        int step = Math.max(1, raw.size() / 64);
        for (int i = 0; i < raw.size(); i += step) {
            TouchPoint p = raw.get(i);
            if (p == null) continue;
            sampled.add(p);
            if (scribbleBox == null) {
                scribbleBox = new RectF(p.x, p.y, p.x, p.y);
            } else {
                scribbleBox.union(p.x, p.y);
            }
        }
        TouchPoint lastPt = raw.get(raw.size() - 1);
        if (lastPt != null && sampled.size() > 0 && sampled.get(sampled.size() - 1) != lastPt) {
            sampled.add(lastPt);
            if (scribbleBox == null) {
                scribbleBox = new RectF(lastPt.x, lastPt.y, lastPt.x, lastPt.y);
            } else {
                scribbleBox.union(lastPt.x, lastPt.y);
            }
        }
        if (scribbleBox == null || drawShape.isEmpty()) {
            commitShapeDirectly(fallbackShape);
            return false;
        }

        float hitRadius = Math.max(20f, fallbackShape.getRenderStrokeWidth() * 1.4f);
        RectF expandedBox = new RectF(scribbleBox);
        expandedBox.inset(-hitRadius, -hitRadius);

        List<Shape> erased = new ArrayList<>();
        for (Shape existing : drawShape) {
            if (existing == null || existing.getBoundingRect() == null) continue;
            RectF sr = new RectF(existing.getBoundingRect());
            float pad = Math.max(8f, existing.getRenderStrokeWidth() * 0.5f + hitRadius);
            sr.inset(-pad, -pad);
            if (!RectF.intersects(sr, expandedBox)) continue;
            if (existing.hitTestPoints(sampled, hitRadius)) {
                erased.add(existing);
            }
        }

        if (erased.isEmpty()) {
            commitShapeDirectly(fallbackShape);
            return false;
        }

        List<Shape> before = new ArrayList<>(drawShape);
        drawShape.removeAll(erased);

        RectF dirty = new RectF(scribbleBox);
        for (Shape s : erased) {
            if (s.getBoundingRect() != null) {
                dirty = unionShapeRect(dirty, s);
            }
        }
        float dirtyPad = Math.max(24f, fallbackShape.getRenderStrokeWidth() + 14f);
        dirty.inset(-dirtyPad, -dirtyPad);

        setRawDrawingRenderEnabled(false);
        getRenderContext().eraseArgs = null;
        if (getRenderContext().bitmap != null) {
            RectF screenRefresh = redrawDirtyRegionToBitmap(dirty);
            try {
                if (screenRefresh != null) {
                    refreshPartial(screenRefresh);
                } else {
                    redrawAllShapesToBitmap();
                    renderToScreen();
                }
            } catch (Exception e) {
                e.printStackTrace();
                redrawAllShapesToBitmap();
                renderToScreen();
            }
        }
        setRawDrawingRenderEnabled(true);
        recordHistoryBeforeMutation(before);
        return true;
    }

    @WorkerThread
    private void commitShapeDirectly(@NonNull Shape shape) {
        List<Shape> before = new ArrayList<>(drawShape);
        activeRenderMode(InteractiveMode.SCRIBBLE);
        drawShape.add(shape);
        List<Shape> single = new ArrayList<>(1);
        single.add(shape);
        renderShapesWithViewport(single);
        recordHistoryBeforeMutation(before);
    }

    /**
     * Arms zero-latency Onyx hardware raw drawing with STROKE_STYLE_DASH for instant Lasso loops!
     */
    @WorkerThread
    public void applyLassoDashParams(@Nullable List<Rect> excludeRects) {
        if (getTouchHelper() == null || getSurfaceView() == null) {
            return;
        }
        if (!getTouchHelper().isRawDrawingCreated()) {
            getTouchHelper().restartRawDrawing();
        }
        Rect limitRect = ViewUtils.localVisibleRect(getSurfaceView());
        List<Rect> excludes = excludeRects != null ? new ArrayList<>(excludeRects) : new ArrayList<>();
        PenBundle.getInstance().setExcludeRectList(excludes);
        getTouchHelper().setLimitRect(limitRect, excludes);
        setBrushRawDrawingEnabled(true);
        setRawDrawingEnabled(true);
        setStrokeStyle(TouchHelper.STROKE_STYLE_DASH);
        setStrokeWidthPx(PenConstant.DASH_STROKE_WIDTH);
        setStrokeColor(Color.BLACK);
        setRawDrawingRenderEnabled(true);
        setRawInputReaderEnable(true);
        forceRawDrawingEnabled();
    }

    @WorkerThread
    public void clearHardwareRawOverlay() {
        setRawDrawingRenderEnabled(false);
    }

    @WorkerThread
    public void restoreNormalExcludeRect(@Nullable View floatMenuLayout) {
        if (getTouchHelper() == null || getSurfaceView() == null) {
            return;
        }
        Rect limitRect = ViewUtils.localVisibleRect(getSurfaceView());
        List<Rect> excludeRectList = new ArrayList<>();
        if (floatMenuLayout != null && floatMenuLayout.getVisibility() == View.VISIBLE) {
            Rect funcMenuExcludeRect = ViewUtils.relativelyParentRect(floatMenuLayout);
            if (funcMenuExcludeRect != null && !funcMenuExcludeRect.isEmpty()) {
                excludeRectList.add(funcMenuExcludeRect);
            }
        }
        PenBundle.getInstance().setExcludeRectList(excludeRectList);
        getTouchHelper().setLimitRect(limitRect, excludeRectList);
    }

    /**
     * Renders the clean page WITHOUT the selected items ONCE directly to SurfaceView when a Lasso
     * drag/resize starts, so the lightweight UI-thread floating ImageView glides at 60Hz on top
     * with zero per-frame SurfaceView locks or 18MB bitmap copies.
     */
    @WorkerThread
    public void liftSelectedOffSurface(
            @NonNull List<Shape> unselectedShapes,
            @NonNull List<PageImage> unselectedImages) {
        int w = getCanvasWidth();
        int h = getCanvasHeight();
        SurfaceView sv = getSurfaceView();
        if (w <= 0 || h <= 0 || sv == null || !isHostSurfaceValid(sv)) {
            return;
        }
        setRawDrawingRenderEnabled(false);
        Bitmap baseBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        try {
            Canvas baseCanvas = new Canvas(baseBmp);
            drawBackgroundAndSpecificImages(baseCanvas, w, h, unselectedImages);
            if (!unselectedShapes.isEmpty()) {
                renderShapesIntoCanvas(baseBmp, baseCanvas, unselectedShapes, viewportState);
            }
            Canvas svCanvas = CanvasUtils.lockHardwareCanvas(sv.getHolder(), null);
            if (svCanvas != null) {
                try {
                    svCanvas.drawBitmap(baseBmp, 0f, 0f, null);
                } finally {
                    EpdController.enablePost(sv, 1);
                    CanvasUtils.unlockCanvasAndPost(sv, svCanvas);
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        } finally {
            BitmapUtils.recycle(baseBmp);
        }
    }

    /**
     * Pre-renders unselected background + tightly cropped floating selection once on ACTION_DOWN,
     * then switches ONLY SurfaceView to UpdateMode.ANIMATION_MONO for silky-smooth ~30fps dirty-rect blitting.
     */
    @WorkerThread
    public void beginLassoDragPreview(
            @NonNull List<Shape> unselectedShapes,
            @NonNull List<PageImage> unselectedImages,
            @NonNull List<Shape> selectedShapes,
            @NonNull List<PageImage> selectedImages,
            @NonNull RectF selectionPageBounds) {
        int w = getCanvasWidth();
        int h = getCanvasHeight();
        SurfaceView sv = getSurfaceView();
        if (w <= 0 || h <= 0 || sv == null || !isHostSurfaceValid(sv)) {
            return;
        }
        recycleLassoDragBitmaps();

        ViewportState vp = viewportState;

        // 1. Pre-render clean background WITH selected strokes/images lifted off it
        Bitmap baseBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas baseCanvas = new Canvas(baseBmp);
        drawBackgroundAndSpecificImages(baseCanvas, w, h, unselectedImages);
        if (!unselectedShapes.isEmpty()) {
            renderShapesIntoCanvas(baseBmp, baseCanvas, unselectedShapes, vp);
        }
        lassoDragBaseBitmap = baseBmp;

        // 2. Pre-render ONLY the selected items into a tightly cropped transparent bitmap using real Onyx renderers
        RectF selScreen = pageRectToScreen(selectionPageBounds);
        if (selScreen == null || selScreen.isEmpty()) {
            selScreen = new RectF(0f, 0f, 100f, 100f);
        }
        lassoOrigSelScreenRect.set(selScreen);
        RectF padded = new RectF(selScreen);
        padded.inset(-LASSO_FLOAT_PAD_PX, -LASSO_FLOAT_PAD_PX);

        float paddedW = Math.max(4f, padded.width());
        float paddedH = Math.max(4f, padded.height());
        int fw = Math.max(4, Math.min(w, (int) Math.ceil(paddedW)));
        int fh = Math.max(4, Math.min(h, (int) Math.ceil(paddedH)));

        Bitmap floatBmp = Bitmap.createBitmap(fw, fh, Bitmap.Config.ARGB_8888);
        Canvas floatCanvas = new Canvas(floatBmp);
        int save = floatCanvas.save();
        floatCanvas.scale(fw / paddedW, fh / paddedH);
        floatCanvas.translate(-padded.left, -padded.top);
        if (vp.isZoomed()) {
            floatCanvas.translate(vp.getOffsetX(), vp.getOffsetY());
            floatCanvas.scale(vp.getScale(), vp.getScale());
        }
        if (!selectedImages.isEmpty()) {
            for (PageImage img : selectedImages) {
                Bitmap imgBmp = getOrLoadImageBitmap(img.getFilePath());
                if (imgBmp != null && !imgBmp.isRecycled()) {
                    RectF dst = new RectF(img.getX(), img.getY(), img.getX() + img.getWidth(), img.getY() + img.getHeight());
                    floatCanvas.drawBitmap(imgBmp, null, dst, lassoDragImgPaint);
                }
            }
        }
        if (!selectedShapes.isEmpty()) {
            RendererHelper helper = new RendererHelper();
            RendererHelper.RenderContext ctx = helper.getRenderContext();
            ctx.bitmap = floatBmp;
            ctx.canvas = floatCanvas;
            ctx.viewPoint = new Point(0, 0);
            for (Shape s : selectedShapes) {
                if (s != null) {
                    s.setTransparent(false);
                    s.render(ctx);
                }
            }
        }
        floatCanvas.restoreToCount(save);
        lassoDragFloatBitmap = floatBmp;
        lassoLastBlittedScreenRect.set(padded);

        try {
            EpdController.setViewDefaultUpdateMode(sv, UpdateMode.ANIMATION_MONO);
        } catch (Throwable ignored) {
        }
        blitLassoDragFrame(selScreen);
    }

    /**
     * Blits ONLY the dirty union rectangle of the moved/resized selection directly to SurfaceView (~0.4ms/frame).
     */
    @WorkerThread
    public void updateLassoDragPreview(@NonNull RectF currentSelectionPageBounds) {
        RectF dstSelScreen = pageRectToScreen(currentSelectionPageBounds);
        if (dstSelScreen == null) {
            return;
        }
        blitLassoDragFrame(dstSelScreen);
    }

    @WorkerThread
    public void endLassoDragPreview() {
        SurfaceView sv = getSurfaceView();
        if (sv != null) {
            try {
                EpdController.resetViewUpdateMode(sv);
            } catch (Throwable ignored) {
            }
        }
        recycleLassoDragBitmaps();
    }

    private void blitLassoDragFrame(@NonNull RectF dstSelScreen) {
        SurfaceView sv = getSurfaceView();
        if (lassoDragBaseBitmap == null || lassoDragBaseBitmap.isRecycled()
                || lassoDragFloatBitmap == null || lassoDragFloatBitmap.isRecycled()
                || sv == null || !isHostSurfaceValid(sv)) {
            return;
        }
        int w = lassoDragBaseBitmap.getWidth();
        int h = lassoDragBaseBitmap.getHeight();

        float sx = dstSelScreen.width() / Math.max(1f, lassoOrigSelScreenRect.width());
        float sy = dstSelScreen.height() / Math.max(1f, lassoOrigSelScreenRect.height());
        RectF paddedDst = new RectF(
                dstSelScreen.left - LASSO_FLOAT_PAD_PX * sx,
                dstSelScreen.top - LASSO_FLOAT_PAD_PX * sy,
                dstSelScreen.right + LASSO_FLOAT_PAD_PX * sx,
                dstSelScreen.bottom + LASSO_FLOAT_PAD_PX * sy
        );
        RectF boxDst = new RectF(dstSelScreen);
        boxDst.inset(-6f, -6f);

        RectF currentUnion = new RectF(paddedDst);
        currentUnion.union(boxDst);

        RectF dirtyF = new RectF(lassoLastBlittedScreenRect);
        dirtyF.union(currentUnion);
        dirtyF.inset(-22f, -22f);
        Rect dirty = new Rect(
                Math.max(0, (int) Math.floor(dirtyF.left)),
                Math.max(0, (int) Math.floor(dirtyF.top)),
                Math.min(w, (int) Math.ceil(dirtyF.right)),
                Math.min(h, (int) Math.ceil(dirtyF.bottom))
        );
        if (dirty.isEmpty()) {
            return;
        }

        Canvas canvas = CanvasUtils.lockHardwareCanvas(sv.getHolder(), dirty);
        if (canvas == null) {
            return;
        }
        try {
            CanvasUtils.clipRect(canvas, dirty);
            canvas.drawBitmap(lassoDragBaseBitmap, 0f, 0f, null);
            canvas.drawBitmap(lassoDragFloatBitmap, null, paddedDst, lassoDragImgPaint);
            canvas.drawRect(boxDst, lassoDragBoxPaint);
            drawLassoHandle(canvas, boxDst.left, boxDst.top);
            drawLassoHandle(canvas, boxDst.right, boxDst.top);
            drawLassoHandle(canvas, boxDst.left, boxDst.bottom);
            drawLassoHandle(canvas, boxDst.right, boxDst.bottom);
        } catch (Exception e) {
            e.printStackTrace();
        } finally {
            sv.getHolder().unlockCanvasAndPost(canvas);
        }
        lassoLastBlittedScreenRect.set(currentUnion);
    }

    private void drawLassoHandle(Canvas canvas, float cx, float cy) {
        float r = LASSO_HANDLE_HALF_PX;
        canvas.drawRect(cx - r, cy - r, cx + r, cy + r, lassoDragHandleFill);
        canvas.drawRect(cx - r, cy - r, cx + r, cy + r, lassoDragHandleStroke);
    }

    private void drawBackgroundAndSpecificImages(Canvas canvas, int width, int height, List<PageImage> imgs) {
        int save = canvas.save();
        Paint white = new Paint();
        white.setColor(Color.WHITE);
        white.setStyle(Paint.Style.FILL);
        canvas.drawRect(0f, 0f, width, height, white);

        ViewportState vp = viewportState;
        if (vp.isZoomed()) {
            canvas.translate(vp.getOffsetX(), vp.getOffsetY());
            canvas.scale(vp.getScale(), vp.getScale());
        }

        int pageH = getLogicalPageHeight(height);
        boolean drewPdf = false;
        String pdfPath = currentPdfPath;
        int pdfIdx = currentPdfPageIndex;
        if (pdfPath != null && !pdfPath.isEmpty() && pdfIdx >= 0) {
            drewPdf = PdfPageRenderer.INSTANCE.drawPdfPageOnCanvas(canvas, pdfPath, pdfIdx, width, pageH);
        }
        if (!drewPdf) {
            TemplateRenderer.drawTemplate(canvas, width, pageH, pageTemplate, null);
        }

        if (imgs != null && !imgs.isEmpty()) {
            for (PageImage img : imgs) {
                Bitmap bmp = getOrLoadImageBitmap(img.getFilePath());
                if (bmp != null && !bmp.isRecycled()) {
                    RectF dst = new RectF(img.getX(), img.getY(), img.getX() + img.getWidth(), img.getY() + img.getHeight());
                    canvas.drawBitmap(bmp, null, dst, lassoDragImgPaint);
                }
            }
        }
        canvas.restoreToCount(save);
    }

    private void renderShapesIntoCanvas(Bitmap targetBmp, Canvas canvas, List<Shape> shapes, ViewportState vp) {
        int save = canvas.save();
        if (vp.isZoomed()) {
            canvas.translate(vp.getOffsetX(), vp.getOffsetY());
            canvas.scale(vp.getScale(), vp.getScale());
        }
        RendererHelper helper = new RendererHelper();
        RendererHelper.RenderContext ctx = helper.getRenderContext();
        ctx.bitmap = targetBmp;
        ctx.canvas = canvas;
        ctx.viewPoint = new Point(0, 0);
        for (Shape s : shapes) {
            if (s != null) {
                s.setTransparent(false);
                s.render(ctx);
            }
        }
        canvas.restoreToCount(save);
    }

    private void recycleLassoDragBitmaps() {
        BitmapUtils.recycle(lassoDragBaseBitmap);
        lassoDragBaseBitmap = null;
        BitmapUtils.recycle(lassoDragFloatBitmap);
        lassoDragFloatBitmap = null;
    }

    /**
     * Atomically applies a Lasso transformation/deletion/duplication across shapes and images.
     */
    @WorkerThread
    public void applyLassoMutationAndRender(
            @NonNull List<Shape> updatedShapes,
            @NonNull List<PageImage> updatedImages,
            boolean shapesChanged) {
        List<Shape> before = shapesChanged ? new ArrayList<>(drawShape) : null;
        setRawDrawingRenderEnabled(false);
        getRenderContext().eraseArgs = null;
        if (shapesChanged) {
            drawShape.clear();
            for (Shape s : updatedShapes) {
                if (s != null) {
                    s.setTransparent(false);
                    drawShape.add(s);
                }
            }
        }
        synchronized (pageImages) {
            pageImages.clear();
            pageImages.addAll(updatedImages);
        }
        clearImageBitmapCache();
        redrawAllShapesToBitmap();
        renderToScreen();
        if (shapesChanged) {
            recordHistoryBeforeMutation(before);
        }
    }

    /**
     * Captures the current full page bitmap (at 1x full page space, including template/PDF + images + ink)
     * to a PNG file for Notebook Page Snipping.
     */
    @WorkerThread
    public boolean capturePageBitmapToFile(@NonNull File destFile) {
        int w = getCanvasWidth();
        int h = getLogicalPageHeight(getCanvasHeight());
        if (w <= 0 || h <= 0) {
            return false;
        }
        Bitmap snapshot = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        try {
            Canvas c = new Canvas(snapshot);
            ViewportState prevVp = viewportState;
            viewportState = ViewportState.Companion.getIDENTITY();
            try {
                drawPageBackgroundAndImages(c, w, h, null);
                if (!drawShape.isEmpty()) {
                    RendererHelper helper = new RendererHelper();
                    RendererHelper.RenderContext ctx = helper.getRenderContext();
                    ctx.bitmap = snapshot;
                    ctx.canvas = c;
                    ctx.viewPoint = new Point(0, 0);
                    for (Shape s : drawShape) {
                        if (s != null) {
                            s.setTransparent(false);
                            s.render(ctx);
                        }
                    }
                }
            } finally {
                viewportState = prevVp;
            }
            try (FileOutputStream fos = new FileOutputStream(destFile)) {
                snapshot.compress(Bitmap.CompressFormat.PNG, 100, fos);
            }
            return true;
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        } finally {
            snapshot.recycle();
        }
    }

    @WorkerThread
    public void updatePageImagesAndRender(@Nullable List<PageImage> images) {
        synchronized (pageImages) {
            pageImages.clear();
            if (images != null) {
                pageImages.addAll(images);
            }
        }
        setRawDrawingRenderEnabled(false);
        getRenderContext().eraseArgs = null;
        redrawAllShapesToBitmap();
        renderToScreen();
    }

    /**
     * Fast 30-60fps viewport preview blitted directly to SurfaceView during active pinch/pan
     * while EpdController ANIMATION_X transient mode is active.
     */
    @WorkerThread
    public void previewViewportOnScreen(@NonNull ViewportState base, @NonNull ViewportState current) {
        Bitmap bitmap = getRenderContext().bitmap;
        SurfaceView sv = getSurfaceView();
        if (bitmap == null || bitmap.isRecycled() || sv == null || !isHostSurfaceValid(sv)) {
            return;
        }
        Canvas canvas = CanvasUtils.lockHardwareCanvas(sv.getHolder(), null);
        if (canvas == null) {
            return;
        }
        try {
            canvas.drawColor(Color.WHITE);
            float relScale = current.getScale() / Math.max(0.01f, base.getScale());
            float relDx = current.getOffsetX() - base.getOffsetX() * relScale;
            float relDy = current.getOffsetY() - base.getOffsetY() * relScale;
            Matrix m = new Matrix();
            m.postScale(relScale, relScale);
            m.postTranslate(relDx, relDy);
            Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
            canvas.drawBitmap(bitmap, m, p);
        } catch (Exception e) {
            e.printStackTrace();
        } finally {
            EpdController.enablePost(sv, 1);
            CanvasUtils.unlockCanvasAndPost(sv, canvas);
        }
    }

    /**
     * Commits final zoom/pan viewport, re-renders crisp PDF/template + images + vector strokes,
     * posts to screen, and updates hardware pen stroke width to match zoom scale.
     */
    @WorkerThread
    public void commitViewportAndRender(@NonNull ViewportState nextViewport) {
        int w = getCanvasWidth();
        int h = getCanvasHeight();
        this.viewportState = nextViewport.clamped(w, h, getLogicalPageHeight(h));
        setRawDrawingRenderEnabled(false);
        getRenderContext().eraseArgs = null;
        redrawAllShapesToBitmap();
        renderToScreen();
        applyErasePenParams();
    }

    public boolean canUndo() {
        return pageHistory.canUndo();
    }

    public boolean canRedo() {
        return pageHistory.canRedo();
    }

    @WorkerThread
    public void recordHistoryBeforeMutation(List<Shape> beforeSnapshot) {
        if (beforeSnapshot != null) {
            pageHistory.recordBeforeState(beforeSnapshot);
        }
        notifyPageState(true);
    }

    private void notifyPageState(boolean mutated) {
        PageStateListener listener = pageStateListener;
        if (listener != null) {
            listener.onPageStateChanged(
                    pageHistory.canUndo(),
                    pageHistory.canRedo(),
                    drawShape.size(),
                    mutated);
        }
    }

    @WorkerThread
    public boolean undoAndRender() {
        List<Shape> restored = pageHistory.undo(drawShape);
        if (restored == null) {
            return false;
        }
        applyRestoredShapes(restored, true);
        return true;
    }

    @WorkerThread
    public boolean redoAndRender() {
        List<Shape> restored = pageHistory.redo(drawShape);
        if (restored == null) {
            return false;
        }
        applyRestoredShapes(restored, true);
        return true;
    }

    @WorkerThread
    public boolean clearPageAndRender() {
        if (drawShape.isEmpty()) {
            return false;
        }
        List<Shape> before = new ArrayList<>(drawShape);
        pageHistory.recordBeforeState(before);
        setRawDrawingRenderEnabled(false);
        getRenderContext().eraseArgs = null;
        drawShape.clear();
        redrawAllShapesToBitmap();
        renderToScreen();
        notifyPageState(true);
        return true;
    }

    @WorkerThread
    public void applyTemplateAndRender(PageTemplate template) {
        this.pageTemplate = template != null ? template : PageTemplate.BLANK;
        setRawDrawingRenderEnabled(false);
        getRenderContext().eraseArgs = null;
        redrawAllShapesToBitmap();
        renderToScreen();
    }

    @WorkerThread
    public void loadPageContent(List<Shape> shapes, PageTemplate template) {
        loadPageContent(shapes, template, null, -1, null);
    }

    @WorkerThread
    public void loadPageContent(
            List<Shape> shapes,
            PageTemplate template,
            @Nullable String pdfPath,
            int pdfPageIndex,
            @Nullable List<PageImage> images) {
        this.pageTemplate = template != null ? template : PageTemplate.BLANK;
        this.currentPdfPath = pdfPath;
        this.currentPdfPageIndex = pdfPageIndex;
        this.viewportState = ViewportState.Companion.getIDENTITY();
        clearImageBitmapCache();
        synchronized (pageImages) {
            pageImages.clear();
            if (images != null) {
                pageImages.addAll(images);
            }
        }
        pageHistory.clear();
        drawShape.clear();
        if (shapes != null) {
            for (Shape s : shapes) {
                if (s != null) {
                    s.setTransparent(false);
                    drawShape.add(s);
                }
            }
        }
        getRenderContext().eraseArgs = null;
        if (getRenderContext().bitmap != null) {
            setRawDrawingRenderEnabled(false);
            redrawAllShapesToBitmap();
            renderToScreen();
        }
        notifyPageState(false);
    }

    private void clearImageBitmapCache() {
        for (Bitmap b : imageBitmapCache.values()) {
            if (b != null && !b.isRecycled()) {
                b.recycle();
            }
        }
        imageBitmapCache.clear();
    }

    private Bitmap getOrLoadImageBitmap(String filePath) {
        if (filePath == null || filePath.isEmpty()) {
            return null;
        }
        Bitmap cached = imageBitmapCache.get(filePath);
        if (cached != null && !cached.isRecycled()) {
            return cached;
        }
        File f = new File(filePath);
        if (!f.exists()) {
            return null;
        }
        Bitmap decoded = BitmapFactory.decodeFile(f.getAbsolutePath());
        if (decoded != null) {
            imageBitmapCache.put(filePath, decoded);
        }
        return decoded;
    }

    @WorkerThread
    public void drawPageBackgroundAndImages(@NonNull Canvas canvas, int width, int height, @Nullable RectF screenClipRect) {
        int clipSave = canvas.save();
        if (screenClipRect != null) {
            canvas.clipRect(screenClipRect);
        }
        Paint white = new Paint();
        white.setColor(Color.WHITE);
        white.setStyle(Paint.Style.FILL);
        if (screenClipRect != null) {
            canvas.drawRect(screenClipRect, white);
        } else {
            canvas.drawRect(0f, 0f, width, height, white);
        }

        ViewportState vp = viewportState;
        if (vp.isZoomed()) {
            canvas.translate(vp.getOffsetX(), vp.getOffsetY());
            canvas.scale(vp.getScale(), vp.getScale());
        }

        int pageH = getLogicalPageHeight(height);
        boolean drewPdf = false;
        String pdfPath = currentPdfPath;
        int pdfIdx = currentPdfPageIndex;
        if (pdfPath != null && !pdfPath.isEmpty() && pdfIdx >= 0) {
            drewPdf = PdfPageRenderer.INSTANCE.drawPdfPageOnCanvas(canvas, pdfPath, pdfIdx, width, pageH);
        }
        if (!drewPdf) {
            TemplateRenderer.drawTemplate(canvas, width, pageH, pageTemplate, null);
        }

        List<PageImage> imgs = getPageImagesSnapshot();
        if (!imgs.isEmpty()) {
            Paint imgPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
            for (PageImage img : imgs) {
                Bitmap bmp = getOrLoadImageBitmap(img.getFilePath());
                if (bmp != null && !bmp.isRecycled()) {
                    RectF dst = new RectF(img.getX(), img.getY(), img.getX() + img.getWidth(), img.getY() + img.getHeight());
                    canvas.drawBitmap(bmp, null, dst, imgPaint);
                }
            }
        }
        canvas.restoreToCount(clipSave);
    }

    @WorkerThread
    public void renderShapesWithViewport(@NonNull List<Shape> shapes) {
        if (shapes.isEmpty() || getRenderContext().bitmap == null) {
            return;
        }
        Canvas c = getCanvas();
        ViewportState vp = viewportState;
        int save = c.save();
        if (vp.isZoomed()) {
            c.translate(vp.getOffsetX(), vp.getOffsetY());
            c.scale(vp.getScale(), vp.getScale());
        }
        renderToBitmap(shapes);
        c.restoreToCount(save);
    }

    @WorkerThread
    public List<Shape> snapshotShapesForSave() {
        return new ArrayList<>(drawShape);
    }

    public int getCanvasWidth() {
        if (getRenderContext().bitmap != null) {
            return getRenderContext().bitmap.getWidth();
        }
        return surfaceView != null ? surfaceView.getWidth() : 0;
    }

    public int getCanvasHeight() {
        if (getRenderContext().bitmap != null) {
            return getRenderContext().bitmap.getHeight();
        }
        return surfaceView != null ? surfaceView.getHeight() : 0;
    }

    private void applyRestoredShapes(List<Shape> restored, boolean mutated) {
        RectF dirty = computeDiffDirtyRect(drawShape, restored);
        setRawDrawingRenderEnabled(false);
        getRenderContext().eraseArgs = null;
        drawShape.clear();
        for (Shape s : restored) {
            if (s != null) {
                s.setTransparent(false);
                drawShape.add(s);
            }
        }
        Bitmap bitmap = getRenderContext().bitmap;
        RectF screenDirty = pageRectToScreen(dirty);
        if (dirty != null && screenDirty != null && bitmap != null
                && !shouldUseFullRefresh(screenDirty, bitmap.getWidth(), bitmap.getHeight())) {
            RectF refreshScreenRect = redrawDirtyRegionToBitmap(dirty);
            try {
                if (refreshScreenRect != null) {
                    refreshPartial(refreshScreenRect);
                }
            } catch (Exception e) {
                e.printStackTrace();
                redrawAllShapesToBitmap();
                renderToScreen();
            }
        } else {
            redrawAllShapesToBitmap();
            renderToScreen();
        }
        notifyPageState(mutated);
    }

    /**
     * Redraws a Page-Space dirty rect (background + images + intersecting shapes) into bitmap
     * and returns the corresponding Screen-Space refresh rect.
     */
    @WorkerThread
    @Nullable
    public RectF redrawDirtyRegionToBitmap(@NonNull RectF pageDirty) {
        Bitmap bitmap = getRenderContext().bitmap;
        if (bitmap == null) {
            return null;
        }
        RectF screenFill = pageRectToScreen(pageDirty);
        if (screenFill == null || !screenFill.intersect(0f, 0f, bitmap.getWidth(), bitmap.getHeight()) || screenFill.isEmpty()) {
            return null;
        }
        drawPageBackgroundAndImages(getCanvas(), bitmap.getWidth(), bitmap.getHeight(), screenFill);
        List<Shape> intersecting = new ArrayList<>();
        for (Shape s : drawShape) {
            if (s == null || s.getBoundingRect() == null) {
                continue;
            }
            RectF sr = new RectF(s.getBoundingRect());
            float pad = s.getRenderStrokeWidth() / 2f + 6f;
            sr.inset(-pad, -pad);
            if (RectF.intersects(sr, pageDirty)) {
                intersecting.add(s);
            }
        }
        if (!intersecting.isEmpty()) {
            Canvas c = getCanvas();
            int save = c.save();
            c.clipRect(screenFill);
            ViewportState vp = viewportState;
            if (vp.isZoomed()) {
                c.translate(vp.getOffsetX(), vp.getOffsetY());
                c.scale(vp.getScale(), vp.getScale());
            }
            activeRenderMode(InteractiveMode.SCRIBBLE);
            renderToBitmap(intersecting);
            c.restoreToCount(save);
        }
        return screenFill;
    }

    private RectF computeDiffDirtyRect(List<Shape> oldList, List<Shape> newList) {
        RectF dirty = null;
        for (Shape s : oldList) {
            if (s != null && !newList.contains(s) && s.getBoundingRect() != null) {
                dirty = unionShapeRect(dirty, s);
            }
        }
        for (Shape s : newList) {
            if (s != null && !oldList.contains(s) && s.getBoundingRect() != null) {
                dirty = unionShapeRect(dirty, s);
            }
        }
        if (dirty != null) {
            dirty.inset(-16f, -16f);
        }
        return dirty;
    }

    private RectF unionShapeRect(RectF target, Shape shape) {
        RectF sr = new RectF(shape.getBoundingRect());
        float pad = Math.max(8f, shape.getRenderStrokeWidth() / 2f + 6f);
        sr.inset(-pad, -pad);
        if (target == null) {
            return sr;
        }
        target.union(sr);
        return target;
    }

    public void destroy() {
        getRenderContext().eraseArgs = null;
        getRenderContext().recycleBitmap();
        if (touchHelper != null) {
            touchHelper.closeRawDrawing();
            touchHelper = null;
        }
        drawShape.clear();
        pageHistory.clear();
        synchronized (pageImages) {
            pageImages.clear();
        }
        clearImageBitmapCache();
        recycleLassoDragBitmaps();
        viewportState = ViewportState.Companion.getIDENTITY();
        currentPdfPath = null;
        currentPdfPageIndex = -1;
        pageStateListener = null;
        surfaceView = null;
        hostSurfaceAttached = false;
        rawSessionNeedsRestart = false;
        lastAttachedGlobalRect.setEmpty();
        logicalPageHeightPx = 0;
        currentMode = InteractiveMode.SCRIBBLE;
    }

    @WorkerThread
    public void releaseRawSession() {
        rawSessionNeedsRestart = true;
        hostSurfaceAttached = false;
        lastAttachedGlobalRect.setEmpty();
        if (touchHelper != null) {
            try {
                touchHelper.closeRawDrawing();
            } catch (Throwable ignored) {
            }
            touchHelper = null;
        }
    }

    public boolean needsRawSessionRestart() {
        return rawSessionNeedsRestart;
    }

    public void attachHostView(@NonNull SurfaceView view, View floatMenuLayout, boolean hostViewFocused, RawInputCallback callback) {
        if (view.getWidth() == 0 || view.getHeight() == 0) {
            throw new IllegalStateException("can not start when view width or height is 0");
        }
        Rect currentGlobalRect = ViewUtils.globalVisibleRect(view);
        boolean sameGlobalRect = !currentGlobalRect.isEmpty() && currentGlobalRect.equals(lastAttachedGlobalRect);
        Bitmap existingBitmap = getRenderContext().bitmap;
        boolean sameSize = existingBitmap != null
                && existingBitmap.getWidth() == view.getWidth()
                && existingBitmap.getHeight() == view.getHeight();
        boolean preserveBitmap = surfaceView != null
                && surfaceView == view
                && BitmapUtils.isValid(existingBitmap)
                && sameSize
                && sameGlobalRect
                && !rawSessionNeedsRestart
                && touchHelper != null;
        if (hostSurfaceAttached && preserveBitmap && isHostSurfaceValid(view)) {
            Debug.i(getClass(), "not attach for note view not changed");
            return;
        }
        surfaceView = view;
        if (!preserveBitmap) {
            viewportState = viewportState.clamped(
                    view.getWidth(),
                    view.getHeight(),
                    getLogicalPageHeight(view.getHeight()));
            getRenderContext().recycleBitmap();
            getRenderContext().bitmap = createBitmap();
            bindCanvasToBitmap();
        }
        if (touchHelper != null) {
            try {
                touchHelper.closeRawDrawing();
            } catch (Throwable ignored) {
            }
            touchHelper = null;
        }
        touchHelper = TouchHelper.create(view, callback);
        touchHelper.setPostInputEvent(true);

        Rect limitRect = new Rect(0, 0, view.getWidth(), view.getHeight());
        List<Rect> excludeRectList = new ArrayList<>();
        if (floatMenuLayout != null && floatMenuLayout.getVisibility() == View.VISIBLE) {
            Rect funcMenuExcludeRect = ViewUtils.relativelyParentRect(floatMenuLayout);
            if (funcMenuExcludeRect != null && !funcMenuExcludeRect.isEmpty()) {
                excludeRectList.add(funcMenuExcludeRect);
            }
        }
        PenBundle.getInstance().setExcludeRectList(excludeRectList);
        touchHelper.setLimitRect(limitRect, excludeRectList);

        touchHelper.openRawDrawing();
        // Re-apply limit rect right after openRawDrawing() so native reader & EPD limit match the moved/resized SurfaceView
        touchHelper.setLimitRect(limitRect, excludeRectList);
        touchHelper.setPenUpRefreshEnabled(PenBundle.getInstance().isEnablePenUpRefresh());
        touchHelper.setPenUpRefreshTimeMs(PenBundle.getInstance().getPenUpRefreshTimeMs());
        lastAttachedGlobalRect.set(currentGlobalRect);
        hostSurfaceAttached = true;
        rawSessionNeedsRestart = false;
        if (hostViewFocused) {
            touchHelper.forceSetRawDrawingEnabled(false);
        }
        if (!preserveBitmap) {
            restoreDrawShapesToBitmap();
        }
    }

    @WorkerThread
    public void syncCurrentLimitAndExcludeRects() {
        TouchHelper th = getTouchHelper();
        SurfaceView sv = getSurfaceView();
        if (th == null || sv == null || sv.getWidth() <= 0 || sv.getHeight() <= 0) {
            return;
        }
        Rect limitRect = new Rect(0, 0, sv.getWidth(), sv.getHeight());
        List<Rect> excludes = PenBundle.getInstance().getExcludeRectList();
        th.setLimitRect(limitRect, excludes != null ? new ArrayList<>(excludes) : new ArrayList<>());
    }

    private static boolean isHostSurfaceValid(SurfaceView view) {
        if (view == null) {
            return false;
        }
        try {
            return view.getHolder().getSurface().isValid();
        } catch (Exception e) {
            return false;
        }
    }

    public void setViewPoint(View renderView) {
        Rect rect = ViewUtils.globalVisibleRect(renderView);
        getRenderContext().viewPoint = new Point(rect.left, rect.top);
    }

    public void setSurfaceView(SurfaceView surfaceView) {
        this.surfaceView = surfaceView;
    }

    public TouchHelper getTouchHelper() {
        return touchHelper;
    }

    public SurfaceView getSurfaceView() {
        return surfaceView;
    }

    public Rect getViewRect() {
        Rect rect = new Rect();
        if (surfaceView == null) {
            return rect;
        }
        getSurfaceView().getLocalVisibleRect(rect);
        return rect;
    }

    public Bitmap createBitmap() {
        SurfaceView sv = getSurfaceView();
        if (sv == null) {
            return null;
        }
        int w = sv.getWidth();
        int h = sv.getHeight();
        if (w <= 0 || h <= 0) {
            Rect limitRect = new Rect();
            sv.getLocalVisibleRect(limitRect);
            w = limitRect.width();
            h = limitRect.height();
        }
        if (w <= 0 || h <= 0) {
            return null;
        }
        Bitmap bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bitmap);
        drawPageBackgroundAndImages(c, bitmap.getWidth(), bitmap.getHeight(), null);
        return bitmap;
    }

    public Canvas getCanvas() {
        Canvas canvas = getRenderContext().canvas;
        if (canvas == null) {
            bindCanvasToBitmap();
            return getRenderContext().canvas;
        }
        return canvas;
    }

    private void bindCanvasToBitmap() {
        Bitmap bitmap = getRenderContext().bitmap;
        if (bitmap == null) {
            getRenderContext().canvas = null;
            return;
        }
        getRenderContext().canvas = new Canvas(bitmap);
    }

    @WorkerThread
    public void restoreDrawShapesToBitmap() {
        if (getRenderContext().bitmap == null) {
            return;
        }
        redrawAllShapesToBitmap();
    }

    public EventBus getEventBus() {
        return eventBus;
    }

    public RendererHelper getRendererHelper() {
        if (rendererHelper == null) {
            rendererHelper = new RendererHelper();
        }
        return rendererHelper;
    }

    public Observable<PenManager> createObservable() {
        return Observable.just(this)
                .observeOn(getObserveOn());
    }

    public Scheduler getObserveOn() {
        return getRxScheduler().getObserveOn();
    }

    private RxScheduler getRxScheduler() {
        if (rxScheduler == null) {
            rxScheduler = RxScheduler.sharedSingleThreadManager();
        }
        return rxScheduler;
    }

    public List<Shape> getDrawShape() {
        return drawShape;
    }

    @WorkerThread
    public Rect getLimitNoteRect() {
        return getViewRect();
    }

    @WorkerThread
    public void setDrawLimitRect(List<Rect> limitRectList) {
        if (getTouchHelper() == null) {
            return;
        }
        getTouchHelper().setLimitRect(limitRectList);
    }

    @WorkerThread
    public void setDrawExcludeRect(List<Rect> excludeRectList) {
        if (getTouchHelper() == null) {
            return;
        }
        getTouchHelper().setExcludeRect(excludeRectList);
    }

    @WorkerThread
    public void setStrokeWidth(float penWidth) {
        if (getTouchHelper() == null) {
            return;
        }
        // Convert mm to px and scale by current viewport zoom so live Onyx ink matches zoomed vector ink
        float penWidthPx = mmToPx(penWidth) * viewportState.getScale();
        getTouchHelper().setStrokeWidth(penWidthPx);
    }

    private static final float MM_OF_ONE_INCH = 25.4f;

    private float mmToPx(float mm) {
        return mm * ResManager.getAppContext().getResources().getDisplayMetrics().densityDpi / MM_OF_ONE_INCH;
    }

    @WorkerThread
    public void setStrokeStyle(int style) {
        if (getTouchHelper() == null) {
            return;
        }
        getTouchHelper().setStrokeStyle(style);
    }

    @WorkerThread
    public void setStrokeColor(int color) {
        if (getTouchHelper() == null) {
            return;
        }
        getTouchHelper().setStrokeColor(color);
    }

    @WorkerThread
    public void setPenUpRefreshEnabled(boolean enabled) {
        if (getTouchHelper() == null) {
            return;
        }
        getTouchHelper().setPenUpRefreshEnabled(enabled);
    }

    @WorkerThread
    public void setPenUpRefreshTimeMs(int time) {
        if (getTouchHelper() == null) {
            return;
        }
        getTouchHelper().setPenUpRefreshTimeMs(time);
    }

    @WorkerThread
    public void setRawDrawingEnabled(final boolean enable) {
        if (getTouchHelper() == null) {
            return;
        }
        getTouchHelper().setRawDrawingEnabled(enable);
        android.util.Log.e("zzzzwb", "setRawDrawingEnabled:  enable = " + enable);
    }

    @WorkerThread
    public void setRawDrawingRenderEnabled(final boolean enable) {
        if (getTouchHelper() == null) {
            return;
        }
        getTouchHelper().setRawDrawingRenderEnabled(enable);
        android.util.Log.e("zzzzwb", "setRawDrawingRenderEnabled:  enable = " + enable);
    }

    @WorkerThread
    public void setEraserRawDrawingEnabled(boolean enabled, int eraserStrokeStyle) {
        if (getTouchHelper() == null) {
            return;
        }
        getTouchHelper().setEraserRawDrawingEnabled(enabled, eraserStrokeStyle);
    }

    @WorkerThread
    public void setErasePathDrawing(boolean drawing, int eraseType) {
        setEraserRawDrawingEnabled(drawing, EraserTrackHelper.eraserStrokeStyle(eraseType));
    }

    @WorkerThread
    public void prepareAppTrackEraseBegin() {
        if (!isRawDrawingRenderEnabled()) {
            return;
        }
        activeRenderMode(InteractiveMode.SCRIBBLE);
        getRenderContext().eraseArgs = null;
        renderToScreen();
    }

    @WorkerThread
    public void applyAreaErasePreviewParams() {
        PenBundle penBundle = PenBundle.getInstance();
        if (EraserTrackHelper.useSfTrack(penBundle, EraseTypes.ERASER_AREA)) {
            applySfAreaTouchHelperParams();
            warmDashDeviceParameters(penBundle);
            applyCapEraseStrokeConfig(penBundle);
            forceRawDrawingEnabled();
        } else {
            applyLegacyEraseTouchHelperParams();
            warmDashDeviceParameters(penBundle);
            setRawInputReaderEnable(true);
        }
    }

    @WorkerThread
    public void applyStrokeMoveErasePreviewParams() {
        PenBundle penBundle = PenBundle.getInstance();
        applyEraseTouchHelperParams(penBundle);
        warmDashDeviceParameters(penBundle);
        applyCapEraseStrokeConfig(penBundle);
        if (EraserTrackHelper.shouldForceRawDrawing(penBundle, penBundle.getCurrentEraseType())) {
            forceRawDrawingEnabled();
        }
    }

    @WorkerThread
    public void applyErasePenParams() {
        activeRenderMode(InteractiveMode.SCRIBBLE);
        PenBundle penBundle = PenBundle.getInstance();
        if (!penBundle.isEraseTool()) {
            applyBrushTouchHelperParams(penBundle);
            warmDashDeviceParameters(penBundle);
            applyCapEraseStrokeConfig(penBundle);
            return;
        }
        applyEraseTouchHelperParams(penBundle);
        warmDashDeviceParameters(penBundle);
        applyEraseResumeAttrs(penBundle);
        if (EraserTrackHelper.shouldForceRawDrawing(penBundle, penBundle.getCurrentEraseType())) {
            forceRawDrawingEnabled();
        }
    }

    @WorkerThread
    public void applyCurrentPenState() {
        if (getTouchHelper() == null) {
            return;
        }
        if (!getTouchHelper().isRawDrawingCreated()) {
            getTouchHelper().restartRawDrawing();
        }
        syncCurrentLimitAndExcludeRects();
        PenBundle penBundle = PenBundle.getInstance();
        setPenUpRefreshEnabled(penBundle.isEnablePenUpRefresh());
        setPenUpRefreshTimeMs(penBundle.getPenUpRefreshTimeMs());
        setRawDrawingEnabled(true);
        applyErasePenParams();
        setRawInputReaderEnable(true);
        if (!penBundle.isEraseTool()
                || EraserTrackHelper.shouldForceRawDrawing(penBundle, penBundle.getCurrentEraseType())) {
            forceRawDrawingEnabled();
        }
    }

    /**
     * Tool brush/erase switch: keep shape bitmap, apply current pen attrs, then blit to screen.
     */
    @WorkerThread
    public void applyToolSwitchWithRefresh() {
        setRawDrawingRenderEnabled(false);
        getRenderContext().eraseArgs = null;
        activeRenderMode(InteractiveMode.SCRIBBLE);
        redrawAllShapesToBitmap();
        applyErasePenParams();
        renderToScreen();
    }

    @WorkerThread
    public void redrawAllShapesToBitmap() {
        Bitmap bitmap = getRenderContext().bitmap;
        if (bitmap == null) {
            return;
        }
        activeRenderMode(InteractiveMode.SCRIBBLE);
        drawPageBackgroundAndImages(getCanvas(), bitmap.getWidth(), bitmap.getHeight(), null);
        if (!drawShape.isEmpty()) {
            renderShapesWithViewport(new ArrayList<>(drawShape));
        }
    }

    @WorkerThread
    public void refreshPartial(@NonNull RectF refreshRect) throws Exception {
        RendererHelper.RenderContext context = getRenderContext();
        Bitmap bitmap = context.bitmap;
        if (bitmap == null) {
            return;
        }
        RectF padded = new RectF(refreshRect);
        float pad = Math.max(18f, mmToPx(PenBundle.getInstance().getCurrentStrokeWidth()) + 12f);
        padded.inset(-pad, -pad);
        if (!padded.intersect(0f, 0f, bitmap.getWidth(), bitmap.getHeight()) || padded.isEmpty()) {
            return;
        }
        if (shouldUseFullRefresh(padded, bitmap.getWidth(), bitmap.getHeight())) {
            context.clipRect = null;
            activeRenderMode(InteractiveMode.SCRIBBLE);
            renderToScreen();
            return;
        }
        try {
            EpdController.setViewDefaultUpdateMode(getSurfaceView(), UpdateMode.HAND_WRITING_REPAINT_MODE);
            context.clipRect = padded;
            activeRenderMode(InteractiveMode.SCRIBBLE_PARTIAL_REFRESH);
            renderToScreen();
        } finally {
            context.clipRect = null;
            EpdController.resetViewUpdateMode(getSurfaceView());
            activeRenderMode(InteractiveMode.SCRIBBLE);
        }
    }

    private static boolean shouldUseFullRefresh(RectF refreshRect, int bitmapW, int bitmapH) {
        if (bitmapW <= 0 || bitmapH <= 0) {
            return true;
        }
        RectF clipped = new RectF(refreshRect);
        clipped.intersect(0, 0, bitmapW, bitmapH);
        if (clipped.isEmpty()) {
            return true;
        }
        float bitmapArea = bitmapW * (float) bitmapH;
        return (clipped.width() * clipped.height()) / bitmapArea >= PARTIAL_REFRESH_MAX_AREA_RATIO;
    }

    private void applySfAreaTouchHelperParams() {
        setBrushRawDrawingEnabled(true);
        setRawDrawingEnabled(true);
        setStrokeStyle(TouchHelper.STROKE_STYLE_DASH);
        setStrokeWidthPx(PenConstant.DASH_STROKE_WIDTH);
        setStrokeColor(Color.BLACK);
        setRawDrawingRenderEnabled(true);
    }

    private void applyEraseTouchHelperParams(PenBundle penBundle) {
        int eraseType = penBundle.getCurrentEraseType();
        if (!EraserTrackHelper.useSfTrack(penBundle, eraseType)) {
            applyLegacyEraseTouchHelperParams();
            return;
        }
        if (eraseType == EraseTypes.ERASER_AREA) {
            applySfAreaTouchHelperParams();
        } else {
            applySfMoveStrokeTouchHelperParams(penBundle);
        }
    }

    private void applySfMoveStrokeTouchHelperParams(PenBundle penBundle) {
        int eraseType = penBundle.getCurrentEraseType();
        float eraseWidth = penBundle.getEraseWidth(eraseType);
        setBrushRawDrawingEnabled(true);
        setRawDrawingEnabled(true);
        setStrokeStyle(StrokeStyle.SOFT_ERASER);
        setStrokeWidthPx(eraseWidth);
        setStrokeColor(Color.BLACK);
        setRawDrawingRenderEnabled(true);
        setRawInputReaderEnable(true);
        setEraserRawDrawingEnabled(true, StrokeStyle.SOFT_ERASER);
    }

    private void applyLegacyEraseTouchHelperParams() {
        setEraserRawDrawingEnabled(false, StrokeStyle.SOFT_ERASER);
        setBrushRawDrawingEnabled(false);
        setRawDrawingRenderEnabled(false);
        setRawInputReaderEnable(true);
    }

    private void applyBrushTouchHelperParams(PenBundle penBundle) {
        setBrushRawDrawingEnabled(true);
        int shapeType = penBundle.getCurrentShapeType();
        int strokeStyle = ShapeFactory.getStrokeStyle(shapeType, penBundle.getCurrentTexture());
        setStrokeStyle(strokeStyle);
        setStrokeWidth(penBundle.getCurrentStrokeWidth());
        boolean isMarker = (shapeType == ShapeFactory.SHAPE_MARKER_SCRIBBLE);
        setStrokeColor(StrokeColor.toEinkDisplayColor(penBundle.getCurrentStrokeColor(), isMarker));
        applyStrokeParameters(shapeType, strokeStyle);
        setRawDrawingRenderEnabled(true);
        setRawInputReaderEnable(true);
    }

    public void applyStrokeParameters(int shapeType, int strokeStyle) {
        float[] merged = PenInfoUtils.mergeStrokeParameters(
                shapeType, Device.currentDevice().getStrokeParameters(strokeStyle));
        if (merged == null) {
            return;
        }
        Device.currentDevice().setStrokeParameters(strokeStyle, merged);
    }

    private void applyCapEraseStrokeConfig(PenBundle penBundle) {
        int eraseType = penBundle.getCurrentEraseType();
        // While brush is selected, SF track still arms side-button Soft Eraser.
        setEraserRawDrawingEnabled(
                EraserTrackHelper.useSfTrack(penBundle, eraseType),
                EraserTrackHelper.eraserStrokeStyle(eraseType));
    }

    private void applyEraseResumeAttrs(PenBundle penBundle) {
        int eraseType = penBundle.getCurrentEraseType();
        boolean sfTrack = EraserTrackHelper.useSfTrack(penBundle, eraseType);
        setErasePathDrawing(sfTrack, eraseType);
        if (!sfTrack) {
            setBrushRawDrawingEnabled(false);
        }
    }

    @WorkerThread
    public void setBrushRawDrawingEnabled(boolean enabled) {
        if (getTouchHelper() == null) {
            return;
        }
        getTouchHelper().setBrushRawDrawingEnabled(enabled);
    }

    private void warmDashDeviceParameters(PenBundle penBundle) {
        Device.currentDevice().setStrokeParameters(
                TouchHelper.STROKE_STYLE_DASH, new float[]{PenConstant.DASH_STROKE_WIDTH});
        int eraseType = penBundle.getCurrentEraseType();
        float eraseWidth = penBundle.getEraseWidth(
                EraseTypes.isMoveOrStrokeErase(eraseType) ? eraseType : EraseTypes.ERASER_MOVE);
        Device.currentDevice().setStrokeParameters(StrokeStyle.SOFT_ERASER,
                new float[]{eraseWidth, ERASE_PEN_OPACITY, ERASE_PEN_BLACK_OPACITY});
    }

    private void setStrokeWidthPx(float strokeWidthPx) {
        if (getTouchHelper() == null) {
            return;
        }
        getTouchHelper().setStrokeWidth(strokeWidthPx);
    }

    private void forceRawDrawingEnabled() {
        if (getTouchHelper() == null) {
            return;
        }
        getTouchHelper().forceSetRawDrawingEnabled(true);
    }

    @WorkerThread
    public void setRawInputReaderEnable(boolean enable) {
        if (getTouchHelper() == null) {
            return;
        }
        getTouchHelper().setRawInputReaderEnable(enable);
        android.util.Log.e("zzzzwb", "setRawInputReaderEnable:  enable = " + enable);
    }

    @WorkerThread
    public boolean isRawDrawingInputEnabled() {
        return getTouchHelper() != null && getTouchHelper().isRawDrawingInputEnabled();
    }

    @WorkerThread
    public boolean isRawDrawingRenderEnabled() {
        return getTouchHelper() != null && getTouchHelper().isRawDrawingRenderEnabled();
    }

    @WorkerThread
    public void activeRenderMode(InteractiveMode mode) {
        if (currentMode.equals(mode)) {
            return;
        }
        getRendererHelper().getRenderer(currentMode).onDeactivate(surfaceView);
        this.currentMode = mode;
        getRendererHelper().getRenderer(currentMode).onActive(surfaceView);
    }

    @WorkerThread
    public InteractiveMode getCurrentMode() {
        return currentMode;
    }

    @WorkerThread
    public RendererHelper.RenderContext getRenderContext() {
        return getRendererHelper().getRenderContext();
    }

    @WorkerThread
    public void renderToScreen() {
        getRendererHelper().renderToScreen(getCurrentMode(), getSurfaceView(), getRenderContext());
    }

    @WorkerThread
    public void renderToBitmap() {
        getRendererHelper().renderToBitmap(getCurrentMode(), getSurfaceView(), getRenderContext());
    }

    @WorkerThread
    public void renderToBitmap(List<Shape> shapes) {
        getRendererHelper().renderToBitmap(getCurrentMode(), shapes);
    }

}
