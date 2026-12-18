package com.inkcraft.onyx.pen.request;

import androidx.annotation.NonNull;

import com.inkcraft.onyx.pen.PenBundle;
import com.inkcraft.onyx.pen.PenManager;
import com.inkcraft.onyx.pen.data.ShapeFactory;
import com.inkcraft.onyx.pen.data.StrokeColor;

public class StrokeStyleChangeRequest extends BaseRequest {
    private int shapeType;
    private int texture;

    public StrokeStyleChangeRequest(@NonNull PenManager penManager) {
        super(penManager);
    }

    public StrokeStyleChangeRequest setShapeType(int shapeType) {
        this.shapeType = shapeType;
        return this;
    }

    public StrokeStyleChangeRequest setTexture(int texture) {
        this.texture = texture;
        return this;
    }

    @Override
    public void execute(PenManager penManager) throws Exception {
        int strokeStyle = ShapeFactory.getStrokeStyle(shapeType, texture);
        getPenManager().setStrokeStyle(strokeStyle);
        boolean isMarker = (shapeType == ShapeFactory.SHAPE_MARKER_SCRIBBLE);
        getPenManager().setStrokeColor(
                StrokeColor.toEinkDisplayColor(PenBundle.getInstance().getCurrentStrokeColor(), isMarker));
        getPenManager().applyStrokeParameters(shapeType, strokeStyle);
    }
}
