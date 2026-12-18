package com.example.carwithin;

/**
 * Pure NIU dynamic-cadence schedule (10–60 FPS). It only consumes "did the sampled
 * picture change?" and a caller-supplied monotonic millisecond clock; it never reads
 * the system clock, holds a bitmap or triggers a refresh.
 *
 * <p>Idle stays at 10 FPS, a changed frame targets 30 FPS, four changes within 120 ms
 * of each other target 60 FPS, and the target decays to 30 after 200 ms of quiet and
 * back to 10 after 600 ms. The caller clamps the result to the resolved CarLife source
 * frame rate.
 */
final class NiuAutoFrameRateSchedule {
    static final int IDLE_FPS = 10;
    static final int CHANGED_FPS = 30;
    static final int SUSTAINED_FPS = 60;
    static final long HIGH_HOLD_MS = 200;
    static final long QUIET_HYSTERESIS_MS = 600;
    static final long CHANGE_GAP_MS = 120;
    static final int SUSTAINED_CHANGES = 4;
    static final int MAXIMUM_FPS = 60;

    private boolean seenChange;
    private long lastChangeAt;
    private int changes;

    int record(boolean changed, long nowMillis) {
        if (changed) {
            boolean continuesBurst = seenChange && nowMillis - lastChangeAt <= CHANGE_GAP_MS;
            if (!continuesBurst) changes = 0;
            changes++;
            lastChangeAt = nowMillis;
            seenChange = true;
        }
        return target(nowMillis);
    }

    int target(long nowMillis) {
        if (!seenChange) return IDLE_FPS;
        long quiet = nowMillis - lastChangeAt;
        if (quiet >= QUIET_HYSTERESIS_MS) return IDLE_FPS;
        if (quiet < HIGH_HOLD_MS && changes >= SUSTAINED_CHANGES) return SUSTAINED_FPS;
        return CHANGED_FPS;
    }

    static int capped(int fps, int sourceFps) {
        int source = Math.max(1, Math.min(MAXIMUM_FPS, sourceFps));
        return Math.max(1, Math.min(fps, source));
    }
}
