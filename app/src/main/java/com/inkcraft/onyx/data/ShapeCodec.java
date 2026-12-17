package com.inkcraft.onyx.data;

import com.inkcraft.onyx.pen.data.ShapeFactory;
import com.inkcraft.onyx.pen.shape.Shape;
import com.inkcraft.onyx.pen.util.ShapeUtils;
import com.onyx.android.sdk.data.note.TouchPoint;
import com.onyx.android.sdk.pen.data.TouchPointList;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Compact binary serializer for Onyx Shapes & TouchPoints.
 * Preserves shapeType, texture, strokeColor, strokeWidth, and every TouchPoint field
 * (x, y, pressure, size, tiltX, tiltY, timestamp) so reloaded pages render identically.
 */
public final class ShapeCodec {

    private static final int MAGIC = 0x494E4B32; // "INK2"
    private static final int FORMAT_VERSION = 1;

    private ShapeCodec() {
    }

    public static byte[] encodeShapes(List<Shape> shapes) {
        if (shapes == null || shapes.isEmpty()) {
            return new byte[0];
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream(shapes.size() * 256);
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.writeInt(MAGIC);
            out.writeInt(FORMAT_VERSION);
            out.writeInt(shapes.size());
            for (Shape shape : shapes) {
                int shapeType = ShapeUtils.resolveShapeType(shape);
                out.writeInt(shapeType);
                out.writeInt(shape.getTexture());
                out.writeInt(shape.getStrokeColor());
                out.writeFloat(shape.getStrokeWidth());

                TouchPointList list = shape.getTouchPointList();
                List<TouchPoint> pts = list != null ? list.getPoints() : null;
                int count = pts != null ? pts.size() : 0;
                out.writeInt(count);
                if (pts != null) {
                    for (TouchPoint p : pts) {
                        if (p == null) {
                            out.writeFloat(0f);
                            out.writeFloat(0f);
                            out.writeFloat(0f);
                            out.writeFloat(0f);
                            out.writeInt(0);
                            out.writeInt(0);
                            out.writeLong(0L);
                        } else {
                            out.writeFloat(p.x);
                            out.writeFloat(p.y);
                            out.writeFloat(p.pressure);
                            out.writeFloat(p.size);
                            out.writeInt(p.tiltX);
                            out.writeInt(p.tiltY);
                            out.writeLong(p.timestamp);
                        }
                    }
                }
            }
            out.flush();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to encode shapes", e);
        }
        return baos.toByteArray();
    }

    public static List<Shape> decodeShapes(byte[] bytes) {
        List<Shape> result = new ArrayList<>();
        if (bytes == null || bytes.length == 0) {
            return result;
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            int magic = in.readInt();
            int version = in.readInt();
            if (magic != MAGIC || version != FORMAT_VERSION) {
                return result;
            }
            int shapeCount = in.readInt();
            if (shapeCount <= 0 || shapeCount > 200_000) {
                return result;
            }
            for (int i = 0; i < shapeCount; i++) {
                int shapeType = in.readInt();
                int texture = in.readInt();
                int strokeColor = in.readInt();
                float strokeWidth = in.readFloat();
                int pointCount = in.readInt();
                if (pointCount < 0 || pointCount > 500_000) {
                    break;
                }
                TouchPointList pointList = new TouchPointList();
                for (int j = 0; j < pointCount; j++) {
                    float x = in.readFloat();
                    float y = in.readFloat();
                    float pressure = in.readFloat();
                    float size = in.readFloat();
                    int tiltX = in.readInt();
                    int tiltY = in.readInt();
                    long timestamp = in.readLong();
                    TouchPoint tp = new TouchPoint(x, y, pressure, size, timestamp);
                    tp.tiltX = tiltX;
                    tp.tiltY = tiltY;
                    pointList.add(tp);
                }
                if (pointList.size() > 0) {
                    Shape shape = ShapeFactory.createShape(shapeType)
                            .setShapeType(shapeType)
                            .setTexture(texture)
                            .setStrokeColor(strokeColor)
                            .setStrokeWidth(strokeWidth)
                            .setTouchPointList(pointList);
                    shape.updateShapeRect();
                    result.add(shape);
                }
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
        return result;
    }
}
