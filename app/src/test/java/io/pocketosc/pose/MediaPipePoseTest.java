package io.pocketosc.pose;

import io.pocketosc.core.Joint;
import org.junit.Test;
import java.util.HashSet;
import static org.junit.Assert.*;

public class MediaPipePoseTest {
    @Test public void mapsAnatomicalSidesWithoutMirroringOrReusingFootPoints() {
        HashSet<Integer> indices = new HashSet<>();
        for (Joint joint : Joint.values()) {
            int index = MediaPipePose.indexOf(joint);
            assertTrue(index >= 0 && index < 33);
            assertTrue(indices.add(index));
            if (joint != Joint.NOSE) assertEquals(joint.name().startsWith("LEFT_"), index % 2 == 1);
        }
        assertEquals(23, MediaPipePose.indexOf(Joint.LEFT_HIP));
        assertEquals(28, MediaPipePose.indexOf(Joint.RIGHT_ANKLE));
        assertEquals(29, MediaPipePose.indexOf(Joint.LEFT_HEEL));
        assertEquals(32, MediaPipePose.indexOf(Joint.RIGHT_TOE));
    }
}
