package io.pocketosc.solve;

import java.util.Arrays;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.*;

public class FaceDetailTest {
    private final float[] xy = new float[1458];
    private final float[] sigma = new float[729];
    private static final int[] TIP = {393, 394, 721, 381};
    private static final int[] LOWER = {233, 234, 603};

    private void set(float x, float y, int... ids) {
        for (int id : ids) {
            xy[id * 2] = x;
            xy[id * 2 + 1] = y;
        }
    }

    @Before public void landmarks() {
        Arrays.fill(sigma, 2);
        set(157, 176, 547);
        set(191, 176, 553);
        set(257, 176, 182);
        set(291, 176, 176);
        set(174, 170, 541);
        set(174, 182, 550);
        set(274, 170, 170);
        set(274, 182, 179);
        set(224, 300, 226, 227, 597);
        set(224, 338, LOWER);
        set(224, 328, 304, 659);
        set(224, 284, 376, 375, 717);
        set(224, 350, TIP);
    }

    @Test public void tongueAndRollUseTheUnmirroredLocalFrame() {
        var centered = FaceDetail.measure(xy, sigma);
        assertEquals(1, centered.tongueOut(), 0);
        assertEquals(0, centered.tongueX(), 0);
        assertEquals(-1, centered.tongueY(), 1e-5);
        set(202, 350, TIP);
        assertEquals(1, FaceDetail.measure(xy, sigma).tongueX(), 0);
        set(245, 350, TIP);
        for (int k = 0; k < xy.length; k += 2) {
            double x = xy[k] - 224, y = xy[k + 1] - 176;
            xy[k] = (float) (224 + .8 * (Math.cos(.2) * x - Math.sin(.2) * y));
            xy[k + 1] = (float) (176 + .8 * (Math.sin(.2) * x + Math.cos(.2) * y));
        }
        assertEquals(-1, FaceDetail.measure(xy, sigma).tongueX(), 1e-5);
        assertEquals(1, FaceDetail.measure(xy, sigma).tongueOut(), 1e-5);
    }

    @Test public void sideExtensionNeedsMoreThanAnUncertainTip() {
        set(224, 332, LOWER);
        set(224, 329, 304, 659);
        set(224, 292, 376, 375, 717);
        for (int i : TIP) sigma[i] = 5;
        for (int i : new int[]{376, 375, 717}) sigma[i] = 3;
        set(224, 329, TIP);
        assertEquals(0, FaceDetail.measure(xy, sigma).tongueOut(), 0);
        set(207, 329, TIP);
        var right = FaceDetail.measure(xy, sigma);
        assertTrue(right.tongueOut() > .75 && right.tongueX() > .65);
        set(241, 329, TIP);
        var left = FaceDetail.measure(xy, sigma);
        assertEquals(right.tongueOut(), left.tongueOut(), 1e-5);
        assertEquals(-right.tongueX(), left.tongueX(), 1e-5);
        set(241, 316, TIP);
        assertEquals(0, FaceDetail.measure(xy, sigma).tongueOut(), 0);
    }

    @Test public void hiddenTipAndOpenMouthAreNotProtrusion() {
        set(224, 300, LOWER);
        assertEquals(0, FaceDetail.measure(xy, sigma).tongueOut(), 0);
        set(224, 361, LOWER);
        set(224, 359, 304, 659);
        set(224, 358, TIP);
        var open = FaceDetail.measure(xy, sigma);
        assertEquals(1, open.jaw(), 0);
        assertEquals(0, open.tongueOut(), 0);
        assertEquals(0, open.tongueY(), 0);
        set(199, 314, TIP);
        for (int i : TIP) sigma[i] = 9;
        assertEquals(0, FaceDetail.measure(xy, sigma).tongueOut(), 0);
    }

    @Test public void malformedOrUnreliablePointsCannotDriveAnAvatar() {
        assertSame(FaceDetail.NONE, FaceDetail.measure(new float[0], sigma));
        assertSame(FaceDetail.NONE, FaceDetail.measure(xy, new float[728]));
        sigma[1] = Float.NaN;
        assertSame(FaceDetail.NONE, FaceDetail.measure(xy, sigma));
        sigma[1] = 2;
        for (int i : TIP) sigma[i] = 20;
        assertEquals(0, FaceDetail.measure(xy, sigma).tongueOut(), 0);
        sigma[233] = 30;
        assertSame(FaceDetail.NONE, FaceDetail.measure(xy, sigma));
        sigma[233] = 1;
        xy[0] = Float.POSITIVE_INFINITY;
        assertSame(FaceDetail.NONE, FaceDetail.measure(xy, sigma));
    }

    @Test public void lidsCanCloseIndependently() {
        set(274, 182, 170);
        var detail = FaceDetail.measure(xy, sigma);
        assertEquals(1, detail.blinkLeft(), 0);
        assertEquals(0, detail.blinkRight(), 0);
    }
}
