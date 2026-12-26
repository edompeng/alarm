package com.edom.alarm.core.scheduler;

/** Positive duration of a quick nap, including presets read from older installations. */
public final class NapDuration {
    public static final int MAX_HOURS = 7 * 24;
    public static final int MAX_MINUTES = MAX_HOURS * 60;

    private NapDuration() {}

    /** Zero denotes invalid input. Never substitute an unrelated preset on a parse error. */
    public static int parse(String text, boolean hours) {
        if (text == null) return 0;
        try {
            int value = Integer.parseInt(text.trim());
            return valid(value, hours) ? value : 0;
        } catch (NumberFormatException invalid) {
            return 0;
        }
    }

    public static boolean valid(int value, boolean hours) {
        return value > 0 && value <= (hours ? MAX_HOURS : MAX_MINUTES);
    }

    public static long triggerAt(long nowMs, int value, boolean hours) {
        if (!valid(value, hours)) {
            throw new IllegalArgumentException("Invalid nap duration");
        }
        return Math.addExact(nowMs, value * (hours ? 3_600_000L : 60_000L));
    }
}
