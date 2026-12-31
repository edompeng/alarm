package com.edom.alarm.core.scheduler;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * In-process, main-thread coordination between ringtone previews and the ringing service.
 * A persistent claim may outlive its player, so use the live service session for audio priority.
 */
public final class AlarmAudioGate {
    private final Set<Runnable> listeners = new LinkedHashSet<>();
    public static final class Ring {
        public final long alarmId;
        public final String occurrenceId;
        public final long triggerAtMs;
        public final boolean audioFailed;

        Ring(long alarmId, String occurrenceId, long triggerAtMs, boolean audioFailed) {
            this.alarmId = alarmId;
            this.occurrenceId = occurrenceId;
            this.triggerAtMs = triggerAtMs;
            this.audioFailed = audioFailed;
        }
    }

    private Ring current;

    public Ring currentRing() {
        return current;
    }

    public boolean isRinging() {
        return current != null;
    }

    public boolean isAudioFailed() {
        return current != null && current.audioFailed;
    }

    public boolean isAudioFailed(long alarmId, String occurrenceId) {
        return matches(alarmId, occurrenceId) && current.audioFailed;
    }

    public void observe(Runnable listener) {
        listeners.add(listener);
        listener.run();
    }

    public void remove(Runnable listener) {
        listeners.remove(listener);
    }

    void begin(long alarmId, String occurrenceId, long triggerAtMs) {
        if (matches(alarmId, occurrenceId)) return;
        current = new Ring(alarmId, occurrenceId, triggerAtMs, false);
        interruptPreviews();
    }

    void markAudioFailed(long alarmId, String occurrenceId) {
        if (!matches(alarmId, occurrenceId) || current.audioFailed) return;
        current = new Ring(current.alarmId, current.occurrenceId, current.triggerAtMs, true);
        interruptPreviews();
    }

    void end(long alarmId, String occurrenceId) {
        if (!matches(alarmId, occurrenceId)) return;
        current = null;
        interruptPreviews();
    }

    private boolean matches(long alarmId, String occurrenceId) {
        return current != null && current.alarmId == alarmId
                && current.occurrenceId.equals(occurrenceId);
    }

    // A fallback notification owns no player in this process. Stop any active
    // preview without leaving a lasting lock after the notification is posted.
    void interruptPreviews() {
        for (Runnable listener : new ArrayList<>(listeners)) {
            listener.run();
        }
    }
}
