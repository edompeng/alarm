package com.edom.alarm.core.scheduler;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * Framework-free ringtone mode resolution for silent alarms, system defaults,
 * and custom local audio URIs.
 */
public final class AlarmRingtoneMode {
    public static final String SILENT_RINGTONE_URI = "silent";

    private AlarmRingtoneMode() {}

    public static boolean isSilent(String ringtoneUri) {
        return SILENT_RINGTONE_URI.equals(ringtoneUri);
    }

    public static boolean shouldPlayAudio(String ringtoneUri) {
        return !isSilent(ringtoneUri);
    }

    /**
     * Normalizes a selected ringtone URI for durable storage.
     *
     * <p>Preserves {@link #SILENT_RINGTONE_URI} and custom URIs, while mapping null,
     * empty, or the system default alarm URI to {@code null} for backward compatibility.
     */
    public static String resolveStorageUri(String ringtoneUri, String defaultAlarmUri) {
        if (isSilent(ringtoneUri)) {
            return SILENT_RINGTONE_URI;
        }
        if (ringtoneUri == null || ringtoneUri.isEmpty()) {
            return null;
        }
        if (defaultAlarmUri != null && defaultAlarmUri.equals(ringtoneUri)) {
            return null;
        }
        return ringtoneUri;
    }

    /**
     * Returns the ordered list of audio URIs to attempt when ringing an alarm.
     *
     * <p>Silent alarms return an empty list so audio playback is skipped completely.
     * Custom URIs list the custom URI first followed by {@code defaultAlarmUri} for fallback.
     */
    public static List<String> resolveAudioFallbackSequence(
            String ringtoneUri, String defaultAlarmUri) {
        if (isSilent(ringtoneUri)) {
            return Collections.emptyList();
        }
        List<String> targets = new ArrayList<>(2);
        String primary = ringtoneUri == null || ringtoneUri.isEmpty()
                ? defaultAlarmUri : ringtoneUri;
        if (primary != null && !primary.isEmpty()) {
            targets.add(primary);
        }
        if (defaultAlarmUri != null && !defaultAlarmUri.isEmpty()
                && !defaultAlarmUri.equals(primary)) {
            targets.add(defaultAlarmUri);
        }
        return Collections.unmodifiableList(targets);
    }

    /**
     * Selects the first playable URI from {@link #resolveAudioFallbackSequence},
     * or returns {@code null} when the alarm is silent or no candidate can be prepared.
     */
    public static String selectPlayableUri(
            String ringtoneUri, String defaultAlarmUri, Predicate<String> canPrepare) {
        Objects.requireNonNull(canPrepare, "canPrepare");
        for (String candidate : resolveAudioFallbackSequence(ringtoneUri, defaultAlarmUri)) {
            if (canPrepare.test(candidate)) {
                return candidate;
            }
        }
        return null;
    }
}
