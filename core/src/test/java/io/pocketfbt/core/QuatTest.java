package io.pocketfbt.core;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class QuatTest {
    private static final Vec3 RIGHT = new Vec3(1, 0, 0);
    private static final Vec3 UP = new Vec3(0, 1, 0);
    private static final Vec3 FORWARD = new Vec3(0, 0, 1);

    @Test public void reconstructsRotationsAcrossAllDiagonalBranches() {
        for (Quat q : new Quat[]{new Quat(0.95, 0.1, -0.2, 0.1), new Quat(0, 1, 0, 0),
                new Quat(-0.22, 0, -0.9, 0.13), new Quat(0.2, 0.03, -0.03, 0.83)}) {
            Quat rotation = q.normalized();
            Quat derived = Quat.fromBasis(rotation.rotate(RIGHT), rotation.rotate(UP), rotation.rotate(FORWARD));
            for (Vec3 axis : new Vec3[]{RIGHT, UP, FORWARD}) {
                assertEquals(0, rotation.rotate(axis).subtract(derived.rotate(axis)).length(), 1e-10);
            }
        }
    }

    @Test public void interpolatesWithoutFlippingWhenSignChanges() {
        Quat yaw = new Quat(0, -Math.sqrt(0.5), 0, -Math.sqrt(0.5));
        Vec3 half = Quat.IDENTITY.slerp(yaw, 0.5).rotate(FORWARD);
        assertEquals(Math.sqrt(0.5), half.x(), 1e-10);
        assertEquals(Math.sqrt(0.5), half.z(), 1e-10);
        assertEquals(Quat.IDENTITY, Quat.IDENTITY.slerp(new Quat(0, 0, 0, -1), 0.5));
    }
}
