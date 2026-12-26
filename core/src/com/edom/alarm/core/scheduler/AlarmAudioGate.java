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
    private boolean ringing;

    public boolean isRinging() {
        return ringing;
    }

    public void observe(Runnable listener) {
        listeners.add(listener);
        listener.run();
    }

    public void remove(Runnable listener) {
        listeners.remove(listener);
    }

    void setRinging(boolean playing) {
        if (ringing == playing) return;
        ringing = playing;
        interruptPreviews();
    }

    // A fallback notification owns no player in this process. Stop any active
    // preview without leaving a lasting lock after the notification is posted.
    void interruptPreviews() {
        for (Runnable listener : new ArrayList<>(listeners)) {
            listener.run();
        }
    }
}
