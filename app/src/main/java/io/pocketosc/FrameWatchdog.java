package io.pocketosc;

/** Main-thread preview state. All timestamps and deadlines use System.nanoTime(). */
final class FrameWatchdog {
    enum State { IDLE, FRESH, LATE, STALLED }
    private static final long MAX_AGE_NS = 250_000_000L;
    private static final long STALL_NS = 2_500_000_000L;

    private State state = State.IDLE;
    private long expires, stallAt;

    static long deadline(long now, long delivery) {
        // Physical camera streams can lack a timestamp on the system clock.
        return now + MAX_AGE_NS - Math.max(0, Math.min(MAX_AGE_NS, delivery));
    }

    static long capturedAt(long deadline) { return deadline - MAX_AGE_NS; }

    static boolean expired(long now, long deadline) { return now - deadline >= 0; }

    void reset() { state = State.IDLE; }
    State state() { return state; }
    boolean ready(long now) { return state == State.FRESH && !expired(now, expires); }

    void observe(long now, long deadline) {
        if (!expired(now, deadline)) {
            state = State.FRESH;
            expires = deadline;
            stallAt = now + STALL_NS;
        } else if (state != State.STALLED) {
            // A stale frame is evidence of delay. Only a fresh frame can defer a stall.
            if (state == State.IDLE) stallAt = now + STALL_NS;
            state = State.LATE;
        }
        tick(now);
    }

    void tick(long now) {
        if (state == State.FRESH && expired(now, expires)) state = State.LATE;
        if (state == State.LATE && expired(now, stallAt)) state = State.STALLED;
    }

    /** Delay until a fresh preview expires or tracking must stop. Negative means disarmed. */
    long nextDelayMs(long now) {
        if (state != State.FRESH && state != State.LATE) return -1;
        long remaining = (state == State.FRESH ? expires : stallAt) - now;
        return Math.max(0, (remaining + 999_999L) / 1_000_000L);
    }
}
