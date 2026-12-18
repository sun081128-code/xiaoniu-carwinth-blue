package com.example.carwithin;

/** Shared cadence subtracts processing time, without queueing catch-up work. */
public final class FramePacing {
    private FramePacing() {}
    public static long intervalMs(int fps) {
        if(fps<5 || fps>30)throw new IllegalArgumentException("FPS须为5–30");
        return Math.round(1000.0/fps);
    }
    public static long delayMs(long start,long end,int fps) {
        return Math.max(1,intervalMs(fps)-Math.max(0,end-start));
    }
    /** Leave an idle slot for a late fresh frame instead of filling it with stale content. */
    public static boolean shouldSubmit(long now,long nextDue,long lastSubmitted,boolean fresh,int fps) {
        long repeatAfter=Math.max(100,intervalMs(fps)*2);
        return now>=nextDue && (fresh || lastSubmitted<0 || now-lastSubmitted>=repeatAfter);
    }
    /** Small scheduler jitter keeps the cadence grid; a long stall starts a new grid. */
    public static long nextDeadline(long now,long due,int fps) {
        long interval=intervalMs(fps);
        return now-due>interval/2?now+interval:due+interval;
    }
    public static int captureEdge(StreamProfile profile) {
        return profile.scale()==StreamProfile.Scale.CROP?1280:Math.min(1280,Math.max(640,Math.max(profile.width(),profile.height())));
    }

    /**
     * NIU supports the documented 10/13/15/20/30/40/50/60 FPS range. Nanoseconds keep
     * 60 FPS on a true 16.667 ms grid instead of rounding down to 58.8 FPS via 17 ms.
     */
    static long niuIntervalNanos(int fps) {
        if(fps<5 || fps>60)throw new IllegalArgumentException("小牛帧率须为5–60");
        return 1_000_000_000L/fps;
    }

    /** Keep the cadence grid for small jitter; a long stall starts a fresh grid without catch-up. */
    static long niuNextDeadline(long nowNanos,long dueNanos,int fps) {
        long interval=niuIntervalNanos(fps);
        return nowNanos-dueNanos>interval?nowNanos+interval:dueNanos+interval;
    }

    /**
     * Fresh NIU pictures pass at the configured rate; static pictures are deduplicated and
     * only refreshed to carry a periodic IDR keepalive or an explicit refresh request.
     */
    static boolean niuShouldSubmit(long nowNanos,long dueNanos,long nowMillis,long lastSubmittedMillis,
                                          boolean fresh,boolean force,long keepAliveMillis,boolean hasPicture) {
        if(!hasPicture || nowNanos<dueNanos)return false;
        if(fresh || force)return true;
        if(lastSubmittedMillis<0)return true;
        return nowMillis-lastSubmittedMillis>=Math.max(1,keepAliveMillis);
    }

    /** Drag/large-redraw motion settles for ~0.3 s, then refreshes at most every ~0.8 s. */
    static boolean niuMotionSettled(long nowMillis,long lastMotionAt,long lastMotionRefreshAt) {
        return nowMillis-lastMotionAt>=300 && nowMillis-lastMotionRefreshAt>=800;
    }

    static boolean niuAutoRefreshDue(long nowMillis,long lastAutoRefreshMillis,int autoRefreshMillis) {
        return autoRefreshMillis>0 && nowMillis-lastAutoRefreshMillis>=autoRefreshMillis;
    }
}
