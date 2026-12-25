package io.pocketfbt;

import io.pocketfbt.core.Landmark;
import io.pocketfbt.core.Observation;
import io.pocketfbt.core.Vec3;
import java.util.Map;
import org.junit.Test;
import static io.pocketfbt.core.Joint.LEFT_HIP;
import static org.junit.Assert.*;

public class SkeletonTest {
    @Test public void noGhostsAfterOcclusionAndRotation() {
        var s = new Skeleton();
        var p = new Landmark(0.25, 0.35, Vec3.ZERO, 1);
        s.update(new Observation(0, 720, 1280, 900, Map.of(LEFT_HIP, p)));
        assertTrue(s.visible(LEFT_HIP));
        s.update(new Observation(33_000_000, 720, 1280, 900, Map.of()));
        assertFalse(s.visible(LEFT_HIP));
        s.update(new Observation(66_000_000, 720, 1280, 900, Map.of(LEFT_HIP, p)));
        s.update(new Observation(99_000_000, 1280, 720, 900,
                Map.of(LEFT_HIP, new Landmark(0.26, 0.37, Vec3.ZERO, 1))));
        assertEquals(0.26, s.x(LEFT_HIP), 1e-6);
        assertEquals(0.37, s.y(LEFT_HIP), 1e-6);
        s.clear();
        assertFalse(s.visible(LEFT_HIP));
    }
}
