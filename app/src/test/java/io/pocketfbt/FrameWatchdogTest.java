package io.pocketfbt;

import org.junit.Test;

import static io.pocketfbt.FrameWatchdog.State.*;
import static org.junit.Assert.*;

public class FrameWatchdogTest {
    private static final long MS = 1_000_000L;
    private final FrameWatchdog frames = new FrameWatchdog();

    @Test public void cameraDeliveryAnalysisAndMainQueueShareOneBudget() {
        long start = 12 * MS;
        assertEquals(start + 250 * MS, FrameWatchdog.deadline(start, -1));
        assertEquals(start, FrameWatchdog.deadline(start, 260 * MS));
        long deadline = FrameWatchdog.deadline(start, 200 * MS);
        assertFalse(FrameWatchdog.expired(start + 49 * MS, deadline));
        // A frame that completed inference on time can still age out before drawing.
        frames.observe(start + 50 * MS, deadline);
        assertEquals(LATE, frames.state());
        assertFalse(frames.ready(start + 50 * MS));
        assertEquals(2500, frames.nextDelayMs(start + 50 * MS));
    }

    @Test public void anInterruptedStreamHidesThePoseBeforeStoppingTheSession() {
        frames.observe(0, FrameWatchdog.deadline(0, 25 * MS));
        assertEquals(225, frames.nextDelayMs(0));
        assertTrue(frames.ready(225 * MS - 1));
        assertFalse(frames.ready(225 * MS));
        frames.tick(225 * MS);
        assertEquals(LATE, frames.state());
        assertEquals(2275, frames.nextDelayMs(225 * MS));
        frames.tick(2500 * MS);
        assertEquals(STALLED, frames.state());
        assertEquals(-1, frames.nextDelayMs(2500 * MS));
    }

    @Test public void repeatedExpiredFramesCannotPreventOrOverwriteAStall() {
        frames.observe(0, FrameWatchdog.deadline(0, 0));
        for (long now = 100 * MS; now < 2500 * MS; now += 100 * MS) {
            frames.observe(now, now);
            assertEquals(LATE, frames.state());
            assertEquals(2500 - now / MS, frames.nextDelayMs(now));
        }
        frames.observe(2500 * MS, 2499 * MS);
        assertEquals(STALLED, frames.state());
        frames.observe(2600 * MS, 2550 * MS);
        assertEquals(STALLED, frames.state());
        frames.observe(2700 * MS, 2800 * MS);
        assertEquals(FRESH, frames.state());
        assertTrue(frames.ready(2700 * MS));
    }

    @Test public void aNewFrameExtendsTheTimerAndAChangedSourceDisarmsIt() {
        frames.observe(0, 100 * MS);
        frames.observe(90 * MS, 300 * MS + 1);
        frames.tick(100 * MS);
        assertEquals(FRESH, frames.state());
        assertEquals(201, frames.nextDelayMs(100 * MS));
        frames.reset();
        frames.tick(3000 * MS);
        assertEquals(IDLE, frames.state());
        assertEquals(-1, frames.nextDelayMs(3000 * MS));
    }
}
