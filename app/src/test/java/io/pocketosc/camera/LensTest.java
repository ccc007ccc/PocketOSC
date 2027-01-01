package io.pocketosc.camera;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import io.pocketosc.camera.Lens.Kind;
import io.pocketosc.camera.Lens.Optics;

public final class LensTest {
    private static final Optics MAIN_OPTICS = new Optics(0.75, 1);
    private static final Optics WIDE_OPTICS = new Optics(0.5, 2.0 / 3);
    private static final Lens MAIN = new Lens("18", null, Kind.MAIN, 1, MAIN_OPTICS);
    private static final Lens WIDE = new Lens("18", "5", Kind.ULTRA_WIDE, 1, WIDE_OPTICS);
    private static final Lens ZOOM = new Lens("18", null, Kind.WIDE_ZOOM, 0.65f, MAIN_OPTICS);
    private static final Lens FRONT = new Lens("0", null, Kind.FRONT, 1, Optics.UNKNOWN);
    private static final Lens TELE = new Lens("18", "12", Kind.OTHER_REAR, 1, new Optics(2, 2.7));

    @Test public void firstRunUsesWideThenLogicalZoomThenMainWithoutRetryLoops() {
        List<Lens> options = Arrays.asList(FRONT, TELE, ZOOM, MAIN, WIDE);
        Set<Integer> failed = new HashSet<>();
        for (Lens expected : Arrays.asList(WIDE, ZOOM, MAIN, TELE, FRONT)) {
            int selected = Lens.choose(options, null, failed);
            assertEquals(expected, options.get(selected));
            assertTrue(failed.add(selected));
        }
        assertEquals(-1, Lens.choose(options, WIDE.key(), failed));
        assertEquals(-1, Lens.choose(Collections.emptyList(), null, failed));
    }

    @Test public void preferenceIsIndependentOfListOrderAndLensSharingOneLogicalId() {
        List<Lens> options = Arrays.asList(WIDE, ZOOM, MAIN, FRONT);
        assertEquals(2, Lens.choose(options, MAIN.key(), Collections.emptySet()));
        assertEquals(1, Lens.choose(options, ZOOM.key(), Collections.emptySet()));
        assertEquals(3, Lens.choose(options, FRONT.key(), Collections.emptySet()));
        assertEquals(0, Lens.choose(options, MAIN.key(), Collections.singleton(2)));
        assertEquals(0, Lens.choose(options, "unavailable", Collections.emptySet()));
        assertNotEquals(TELE.key(), WIDE.key());
    }

    @Test public void noWideSensorFallsBackToTheMainAndAvailableCameras() {
        assertEquals(1, Lens.choose(Arrays.asList(FRONT, MAIN), null, Collections.emptySet()));
        assertEquals(0, Lens.choose(Collections.singletonList(FRONT), null, Collections.emptySet()));
    }

    @Test public void identifiesWideOnlyWhenBothSensorsHaveUsableMeasurements() {
        assertTrue(WIDE_OPTICS.widerThan(MAIN_OPTICS));
        assertFalse(TELE.optics().widerThan(MAIN_OPTICS));
        assertFalse(new Optics(0.74, 0.99).widerThan(MAIN_OPTICS));
        assertFalse(Optics.UNKNOWN.widerThan(MAIN_OPTICS));
        assertFalse(WIDE_OPTICS.widerThan(Optics.UNKNOWN));
        assertFalse(ZOOM.label().contains("超广角"));
        assertTrue(ZOOM.label().contains("0.65×"));
    }

    @Test public void focalEstimateUsesActiveAreaCenterCropAndOnlyOneZoomFactor() {
        assertEquals(960, MAIN_OPTICS.pixels(1280, 720, 1), 1e-6);
        assertEquals(960, MAIN_OPTICS.pixels(720, 1280, 1), 1e-6);
        assertEquals(720, MAIN_OPTICS.pixels(720, 720, 1), 1e-6);
        assertEquals(624, MAIN_OPTICS.pixels(1280, 720, 0.65f), 1e-4);
        assertEquals(640, WIDE_OPTICS.pixels(1280, 720, 1), 1e-6);
        assertEquals(0, Optics.UNKNOWN.pixels(1280, 720, 1), 0);
        assertEquals(0, new Optics(0.4, Double.NaN).pixels(1280, 720, 1), 0);
        assertEquals(0, MAIN_OPTICS.pixels(1280, 720, Float.NaN), 0);
    }

    @Test public void desktopDefaultsToFrontWhileBodyKeepsItsOwnPreference() {
        var lenses = List.of(WIDE, MAIN, FRONT);
        assertEquals(2, Lens.choose(lenses, null, Set.of(), true));
        assertEquals(0, Lens.choose(lenses, null, Set.of(), false));
        assertEquals(1, Lens.choose(lenses, MAIN.key(), Set.of(), true));
        assertEquals(0, Lens.choose(lenses, FRONT.key(), Set.of(2), true));
        assertEquals(-1, Lens.choose(lenses, null, Set.of(0, 1, 2), true));
    }
}
