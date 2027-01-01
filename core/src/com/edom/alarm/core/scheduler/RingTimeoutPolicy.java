package com.edom.alarm.core.scheduler;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Single source for the configurable alarm ring auto-stop timeout so the settings UI,
 * ringing service, and unattended claim cleanup all agree on the same bounded duration.
 */
public final class RingTimeoutPolicy {
    public static final String KEY_MINUTES = "ring_timeout_minutes";
    public static final int DEFAULT_MINUTES = 10;
    public static final int MIN_MINUTES = 1;
    public static final int MAX_MINUTES = 60;
    public static final int[] PRESET_MINUTES = {1, 5, 10, 15, 20, 30};

    private RingTimeoutPolicy() {}

    /** Clamps a ring timeout duration in minutes to the supported [1, 60] minute range. */
    public static int clampMinutes(int minutes) {
        return Math.max(MIN_MINUTES, Math.min(MAX_MINUTES, minutes));
    }

    /** Converts a ring timeout duration in minutes to milliseconds after clamping. */
    public static long timeoutMs(int minutes) {
        return clampMinutes(minutes) * 60_000L;
    }

    /** Reads the configured ring timeout in minutes from device-protected alarm preferences. */
    public static int minutes(Context context) {
        if (context == null) {
            return DEFAULT_MINUTES;
        }
        Context appContext = context.getApplicationContext();
        Context base = appContext != null ? appContext : context;
        Context deContext = base.isDeviceProtectedStorage()
                ? base : base.createDeviceProtectedStorageContext();
        SharedPreferences preferences = deContext.getSharedPreferences(
                DirectBootStoragePolicy.PREFERENCES_NAME, Context.MODE_PRIVATE);
        try {
            return clampMinutes(preferences.getInt(KEY_MINUTES, DEFAULT_MINUTES));
        } catch (ClassCastException ignored) {
            return DEFAULT_MINUTES;
        }
    }

    /** Reads the configured ring timeout in milliseconds from device-protected alarm preferences. */
    public static long timeoutMs(Context context) {
        return timeoutMs(minutes(context));
    }
}
