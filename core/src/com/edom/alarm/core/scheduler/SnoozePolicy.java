package com.edom.alarm.core.scheduler;

/** One source for snooze availability, labels and scheduling. */
public final class SnoozePolicy {
    public static final int DEFAULT_MINUTES = 10;
    public static final int DEFAULT_LIMIT = 3;
    public static final String KEY_MINUTES = "snooze_interval_minutes";
    public static final String KEY_LIMIT = "snooze_max_count";

    public final int minutes;
    public final int limit;
    public final int count;

    public SnoozePolicy(int minutes, int limit, int count) {
        this.minutes = minutes >= 1 && minutes <= 60 ? minutes : DEFAULT_MINUTES;
        this.limit = limit >= -1 ? limit : DEFAULT_LIMIT;
        this.count = Math.max(0, count);
    }

    public boolean available() {
        return count < Integer.MAX_VALUE && (limit == -1 || count < limit);
    }

    public long nextTrigger(long nowMs) {
        return available() ? Math.addExact(nowMs, minutes * 60_000L) : 0L;
    }
}
