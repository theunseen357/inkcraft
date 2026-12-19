package com.inkcraft.onyx;

import com.inkcraft.onyx.data.ShapeCodec;
import com.inkcraft.onyx.pen.data.ShapeFactory;
import com.inkcraft.onyx.pen.shape.Shape;
import com.onyx.android.sdk.data.note.TouchPoint;
import com.onyx.android.sdk.pen.data.TouchPointList;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class ShapeCodecTest {

    @Test
    public void emptyShapesRoundTripSafely() {
        byte[] encoded = ShapeCodec.encodeShapes(Collections.emptyList());
        assertEquals(0, encoded.length);
        assertTrue(ShapeCodec.decodeShapes(encoded).isEmpty());
        assertTrue(ShapeCodec.decodeShapes(null).isEmpty());
        assertTrue(ShapeCodec.decodeShapes(new byte[]{1, 2, 3}).isEmpty());
    }

    @Test
    public void preservesAllPenTypesAndTouchPointAttributes() {
        List<Shape> original = new ArrayList<>();
        int[] types = new int[]{
                ShapeFactory.SHAPE_PENCIL_SCRIBBLE,
                ShapeFactory.SHAPE_BRUSH_SCRIBBLE,
                ShapeFactory.SHAPE_MARKER_SCRIBBLE,
                ShapeFactory.SHAPE_NEO_BRUSH_SCRIBBLE,
                ShapeFactory.SHAPE_CHARCOAL_SCRIBBLE
        };
        for (int idx = 0; idx < types.length; idx++) {
            TouchPointList pts = new TouchPointList();
            TouchPoint p1 = new TouchPoint(10.5f + idx, 20.25f, 0.75f, 2.0f, 1000L + idx);
            p1.tiltX = 12;
            p1.tiltY = -8;
            TouchPoint p2 = new TouchPoint(55.0f + idx, 88.5f, 0.90f, 2.5f, 1015L + idx);
            p2.tiltX = 15;
            p2.tiltY = -4;
            pts.add(p1);
            pts.add(p2);

            Shape shape = ShapeFactory.createShape(types[idx])
                    .setShapeType(types[idx])
                    .setTexture(idx)
                    .setStrokeColor(0xFF000000 + idx * 17)
                    .setStrokeWidth(0.5f + idx * 0.25f)
                    .setTouchPointList(pts);
            original.add(shape);
        }

        byte[] encoded = ShapeCodec.encodeShapes(original);
        assertTrue(encoded.length > 0);

        List<Shape> decoded = ShapeCodec.decodeShapes(encoded);
        assertEquals(original.size(), decoded.size());

        for (int i = 0; i < original.size(); i++) {
            Shape exp = original.get(i);
            Shape act = decoded.get(i);
            assertEquals(exp.getShapeType(), act.getShapeType());
            assertEquals(exp.getTexture(), act.getTexture());
            assertEquals(exp.getStrokeColor(), act.getStrokeColor());
            assertEquals(exp.getStrokeWidth(), act.getStrokeWidth(), 0.0001f);
            assertEquals(2, act.getTouchPointList().size());

            TouchPoint ep0 = exp.getTouchPointList().get(0);
            TouchPoint ap0 = act.getTouchPointList().get(0);
            assertEquals(ep0.x, ap0.x, 0.0001f);
            assertEquals(ep0.y, ap0.y, 0.0001f);
            assertEquals(ep0.pressure, ap0.pressure, 0.0001f);
            assertEquals(ep0.size, ap0.size, 0.0001f);
            assertEquals(ep0.tiltX, ap0.tiltX);
            assertEquals(ep0.tiltY, ap0.tiltY);
            assertEquals(ep0.timestamp, ap0.timestamp);
        }
    }

    @Test
    public void compressesDensePageWithGzipAndDecodesLegacyInk2BackwardsCompatibly() {
        List<Shape> densePage = new ArrayList<>();
        for (int s = 0; s < 60; s++) {
            TouchPointList pts = new TouchPointList();
            for (int p = 0; p < 40; p++) {
                TouchPoint tp = new TouchPoint(100f + p * 3.5f, 80f + s * 28f, 0.5f, 1.0f, 1000L + p * 8L);
                tp.tiltX = 4;
                tp.tiltY = -2;
                pts.add(tp);
            }
            densePage.add(ShapeFactory.createShape(ShapeFactory.SHAPE_PENCIL_SCRIBBLE)
                    .setShapeType(ShapeFactory.SHAPE_PENCIL_SCRIBBLE)
                    .setStrokeColor(0xFF000000)
                    .setStrokeWidth(0.35f)
                    .setTouchPointList(pts));
        }

        byte[] rawLegacy = ShapeCodec.encodeShapesRaw(densePage);
        byte[] compressed = ShapeCodec.encodeShapes(densePage);
        assertTrue("Expected GZIP compression >50% (raw=" + rawLegacy.length + ", gz=" + compressed.length + ")",
                compressed.length < rawLegacy.length / 2);

        List<Shape> decodedLegacy = ShapeCodec.decodeShapes(rawLegacy);
        List<Shape> decodedGzip = ShapeCodec.decodeShapes(compressed);
        assertEquals(60, decodedLegacy.size());
        assertEquals(60, decodedGzip.size());
        assertEquals(40, decodedGzip.get(59).getTouchPointList().size());
        assertEquals(100f + 39 * 3.5f, decodedGzip.get(59).getTouchPointList().get(39).x, 0.001f);
        assertEquals(80f + 59 * 28f, decodedGzip.get(59).getTouchPointList().get(39).y, 0.001f);
    }
}
