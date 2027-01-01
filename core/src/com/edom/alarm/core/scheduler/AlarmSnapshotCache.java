package com.edom.alarm.core.scheduler;

import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Framework-free versioned in-memory snapshot cache keyed by the raw persisted alarms JSON string.
 *
 * <p>Callers must synchronize all access externally (for example under {@code PREFERENCES_LOCK}).
 * Staleness is detected on every read or write by comparing the current persisted raw string
 * against {@link Snapshot#rawJson}, without registering preference listeners.
 *
 * @param <D> parsed document representation associated with the raw JSON (for example {@code
 *     org.json.JSONArray}).
 */
public final class AlarmSnapshotCache<D> {
    public static final String EMPTY_JSON_ARRAY = "[]";

    /** Immutable snapshot of a parsed alarms payload and its ID lookup indexes. */
    public static final class Snapshot<D> {
        public final String rawJson;
        public final D document;
        public final List<StoredAlarm> alarms;
        public final Map<Long, StoredAlarm> alarmsById;
        public final Map<Long, Integer> indexById;

        Snapshot(String rawJson, D document, List<StoredAlarm> alarms) {
            this.rawJson = normalizeRawJson(rawJson);
            this.document = Objects.requireNonNull(document, "document");
            List<StoredAlarm> copied = new ArrayList<>(Objects.requireNonNull(alarms, "alarms"));
            this.alarms = Collections.unmodifiableList(copied);
            Map<Long, StoredAlarm> byId = new LinkedHashMap<>(copied.size());
            Map<Long, Integer> idxById = new LinkedHashMap<>(copied.size());
            for (int i = 0; i < copied.size(); i++) {
                StoredAlarm alarm = copied.get(i);
                byId.putIfAbsent(alarm.id, alarm);
                idxById.putIfAbsent(alarm.id, i);
            }
            this.alarmsById = Collections.unmodifiableMap(byId);
            this.indexById = Collections.unmodifiableMap(idxById);
        }

        /** Returns a defensive mutable copy of the cached alarm list. */
        public List<StoredAlarm> copyAlarms() {
            return new ArrayList<>(alarms);
        }

        /** Returns the first cached alarm with {@code alarmId}, or {@code null} if absent. */
        public StoredAlarm findById(long alarmId) {
            return alarmsById.get(alarmId);
        }

        /** Returns the index of the first cached alarm with {@code alarmId}, or {@code -1}. */
        public int indexOf(long alarmId) {
            Integer index = indexById.get(alarmId);
            return index == null ? -1 : index;
        }
    }

    private Snapshot<D> cached;

    /** Normalizes {@code null} or empty persisted strings to {@link #EMPTY_JSON_ARRAY}. */
    public static String normalizeRawJson(String rawJson) {
        return rawJson == null || rawJson.isEmpty() ? EMPTY_JSON_ARRAY : rawJson;
    }

    /**
     * Returns the cached snapshot when {@code currentRawJson} matches the cached raw string.
     * Otherwise clears the stale entry and returns {@code null}.
     */
    public Snapshot<D> getIfFresh(String currentRawJson) {
        String normalized = normalizeRawJson(currentRawJson);
        if (cached != null && cached.rawJson.equals(normalized)) {
            return cached;
        }
        cached = null;
        return null;
    }

    /** Replaces the cached snapshot after a cold parse or a durable commit. */
    public Snapshot<D> update(String rawJson, D document, List<StoredAlarm> alarms) {
        cached = new Snapshot<>(rawJson, document, alarms);
        return cached;
    }

    /** Clears the cached snapshot (for example after a failed durable commit). */
    public void invalidate() {
        cached = null;
    }
}
