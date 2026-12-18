package com.inkcraft.onyx.pen.request;

import android.graphics.RectF;

import androidx.annotation.NonNull;

import com.inkcraft.onyx.model.ShapeLayerOrder;
import com.inkcraft.onyx.pen.PenManager;
import com.inkcraft.onyx.pen.data.InteractiveMode;
import com.inkcraft.onyx.pen.shape.Shape;

import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

public class AddShapeRequest extends BaseRequest {
    private List<Shape> shapes = new ArrayList<>();

    public AddShapeRequest(@NonNull @NotNull PenManager penManager) {
        super(penManager);
    }

    public AddShapeRequest setShape(Shape shape) {
        shapes.add(shape);
        return this;
    }

    public AddShapeRequest setShapes(List<Shape> shapes){
        this.shapes.addAll(shapes);
        return this;
    }

    @Override
    public void execute(PenManager penManager) throws Exception {
        if (shapes.isEmpty()) {
            return;
        }
        List<Shape> before = new ArrayList<>(penManager.getDrawShape());
        penManager.activeRenderMode(InteractiveMode.SCRIBBLE);
        penManager.getDrawShape().addAll(shapes);
        RectF markerDirty = null;
        for (Shape s : shapes) {
            if (ShapeLayerOrder.isHighlighter(s) && s.getBoundingRect() != null) {
                if (markerDirty == null) {
                    markerDirty = new RectF(s.getBoundingRect());
                } else {
                    markerDirty.union(s.getBoundingRect());
                }
            }
        }
        if (markerDirty != null) {
            // Re-composite just the highlighted strip so regular ink ALWAYS stays sharp ON TOP of highlighter!
            markerDirty.inset(-28f, -28f);
            penManager.redrawDirtyRegionToBitmap(markerDirty);
        } else {
            penManager.renderShapesWithViewport(shapes);
        }
        penManager.recordHistoryBeforeMutation(before);
    }
}
