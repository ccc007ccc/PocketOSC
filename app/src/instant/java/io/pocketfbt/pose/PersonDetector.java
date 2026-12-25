package io.pocketfbt.pose;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;

import org.tensorflow.lite.Interpreter;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipInputStream;

/** The detector inside the verified Lite asset, without a second landmark network. */
final class PersonDetector implements AutoCloseable {
    record Region(double x, double y, double radius, double score) {}
    private static final int SIDE = 224;
    private static final int COUNT = 2254;
    private static final int[] STRIDES = {8, 16, 32};
    private final Bitmap letterbox = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888);
    private final Canvas canvas = new Canvas(letterbox);
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final int[] pixels = new int[SIDE * SIDE];
    private final float[] rgb = new float[SIDE * SIDE * 3];
    private final FloatBuffer input = floats(rgb.length);
    private final FloatBuffer boxes = floats(COUNT * 12);
    private final FloatBuffer scores = floats(COUNT);
    private final Map<Integer, Object> outputs = new HashMap<>();
    private final Interpreter model;

    private static FloatBuffer floats(int n) {
        return ByteBuffer.allocateDirect(4*n).order(ByteOrder.nativeOrder()).asFloatBuffer();
    }

    PersonDetector(Context context) throws IOException {
        try (var asset = context.getAssets().open("pose_landmarker_lite.task");
             var zip = new ZipInputStream(asset)) {
            // Lite float16/v1 aligns its stored TFLite payloads with two bytes before the ZIP header.
            if (asset.read() != 0 || asset.read() != 0) throw new IOException("Unexpected Lite bundle prefix");
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if (!"pose_detector.tflite".equals(entry.getName())) continue;
                var bytes = new ByteArrayOutputStream();
                byte[] buffer = new byte[65536];
                int read;
                while ((read = zip.read(buffer)) > 0) bytes.write(buffer, 0, read);
                var graph = ByteBuffer.allocateDirect(bytes.size()).order(ByteOrder.nativeOrder());
                graph.put(bytes.toByteArray()).rewind();
                model = new Interpreter(graph, new Interpreter.Options().setUseXNNPACK(true).setNumThreads(4));
                for (int i = 0; i < model.getOutputTensorCount(); i++) {
                    int size = model.getOutputTensor(i).numElements();
                    if (size == boxes.capacity()) outputs.put(i, boxes);
                    else if (size == scores.capacity()) outputs.put(i, scores);
                }
                if (outputs.size() == 2) return;
                model.close();
                throw new IOException("Unexpected detector tensors");
            }
        }
        throw new IOException("Missing pose detector");
    }

    Region detect(Bitmap image) {
        float scale = (float) SIDE / Math.max(image.getWidth(), image.getHeight());
        float x0 = (SIDE - image.getWidth() * scale) * 0.5f;
        float y0 = (SIDE - image.getHeight() * scale) * 0.5f;
        canvas.drawColor(Color.BLACK);
        canvas.drawBitmap(image, null, new RectF(x0, y0, SIDE - x0, SIDE - y0), paint);
        letterbox.getPixels(pixels, 0, SIDE, 0, 0, SIDE, SIDE);
        int i = 0;
        for (int p : pixels) {
            rgb[i++] = ((p >> 16) & 255) / 127.5f - 1;
            rgb[i++] = ((p >> 8) & 255) / 127.5f - 1;
            rgb[i++] = (p & 255) / 127.5f - 1;
        }
        input.rewind();
        input.put(rgb).rewind();
        boxes.rewind();
        scores.rewind();
        model.runForMultipleInputsOutputs(new Object[]{input}, outputs);
        int best = 0;
        for (int k = 1; k < COUNT; k++) if (scores.get(k) > scores.get(best)) best = k;
        float logit = scores.get(best);
        if (!Float.isFinite(logit) || logit < 0) return null;
        // MediaPipe pose_detector_graph.cc uses two anchors per cell at 8 and 16, six at 32.
        int offset = best;
        for (int stride : STRIDES) {
            int grid = SIDE / stride;
            int perCell = stride == 32 ? 6 : 2;
            int count = grid * grid * perCell;
            if (offset >= count) { offset -= count; continue; }
            int cell = offset / perCell;
            int p = 12 * best + 4;
            double x = (cell % grid + 0.5) * stride + boxes.get(p);
            double y = (cell / grid + 0.5) * stride + boxes.get(p+1);
            double r = Math.hypot(boxes.get(p+2)-boxes.get(p), boxes.get(p+3)-boxes.get(p+1));
            if (!(r > 10 && r < SIDE && x > x0 && x < SIDE-x0 && y > y0 && y < SIDE-y0)) return null;
            return new Region((x-x0)/scale, (y-y0)/scale, r/scale, 1.0/(1+Math.exp(-logit)));
        }
        return null;
    }

    @Override public void close() {
        model.close();
        letterbox.recycle();
    }
}
