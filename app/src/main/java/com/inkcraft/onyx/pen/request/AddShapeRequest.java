package com.inkcraft.onyx.pen.request;

import androidx.annotation.NonNull;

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
        penManager.renderShapesWithViewport(shapes);
        penManager.recordHistoryBeforeMutation(before);
    }
}
