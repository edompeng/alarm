package com.edom.alarm.core.scheduler;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import com.edom.alarm.core.audio.AlarmAudioCrescendo;
import com.edom.alarm.core.audio.HapticWaveformFactory;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ClaimResult;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedAlarmOutcome;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedState;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Android SharedPreferences adapter for durable alarm and missed-outcome state. */
public final class SharedPreferencesAlarmScheduleStore implements AlarmScheduleStore {
    public static final String PREFERENCES_NAME = "smart_alarm_prefs";
    public static final String ALARMS_KEY = "alarms_list";
    public static final String MISSED_OUTCOMES_KEY = AutoBackupRestorePolicy.KEY_MISSED_OUTCOMES;

    private static final String TAG = "SmartAlarm:ScheduleStore";
    private static final String EMPTY_JSON_ARRAY = "[]";
    private static final Object PREFERENCES_LOCK = new Object();
    private static final String[] NON_DURABLE_ALARM_KEYS = {
        "exact_alarm_available",
        "notifications_available",
        "full_screen_available",
        "evaluated_at_ms",
        "protection_level",
        "registration_mode",
        "failed_alarm_ids",
        "exactAlarmAvailable",
        "notificationsAvailable",
        "fullScreenAvailable",
        "evaluatedAtMs",
        "protectionLevel",
        "registrationMode",
        "failedAlarmIds"
    };

    private final SharedPreferences preferences;
    private final AlarmSnapshotCache<JSONArray> snapshotCache = new AlarmSnapshotCache<>();

    public SharedPreferencesAlarmScheduleStore(Context context) {
        this(DirectBootStorage.alarmPreferences(Objects.requireNonNull(context, "context")));
    }

    /** Injection constructor for Android integration tests and alternate Context owners. */
    public SharedPreferencesAlarmScheduleStore(SharedPreferences preferences) {
        this.preferences = Objects.requireNonNull(preferences, "preferences");
    }

    @Override
    public List<StoredAlarm> loadAll() {
        synchronized (PREFERENCES_LOCK) {
            return ensureSnapshot().copyAlarms();
        }
    }

    @Override
    public StoredAlarm findById(long alarmId) {
        synchronized (PREFERENCES_LOCK) {
            return ensureSnapshot().findById(alarmId);
        }
    }

    @Override
    public void save(StoredAlarm alarm) {
        Objects.requireNonNull(alarm, "alarm");
        synchronized (PREFERENCES_LOCK) {
            AlarmSnapshotCache.Snapshot<JSONArray> snapshot = ensureSnapshot();
            AlarmMutation mutation = upsertAlarm(snapshot, alarm);
            commitAlarmsSnapshot(mutation.json, mutation.alarms);
        }
    }

    @Override
    public void delete(long alarmId) {
        synchronized (PREFERENCES_LOCK) {
            AlarmSnapshotCache.Snapshot<JSONArray> snapshot = ensureSnapshot();
            RemovalResult result = removeAlarm(snapshot, alarmId);
            if (result.removed) {
                commitAlarmsSnapshot(result.json, result.alarms);
            }
        }
    }

    /**
     * Replaces all persisted alarms and clears pending missed-alarm outcomes in one durable commit.
     * Used by manual JSON backup import.
     */
    public void replaceAll(List<StoredAlarm> alarms) {
        replaceAllAtomically(alarms, null);
    }

    /**
     * Replaces all persisted alarms, clears pending missed-alarm outcomes, and applies optional
     * preference edits in a single atomic {@link SharedPreferences.Editor#commit()} transaction.
     */
    public void replaceAllAtomically(
            List<StoredAlarm> alarms,
            java.util.function.Consumer<SharedPreferences.Editor> additionalEdits) {
        Objects.requireNonNull(alarms, "alarms");
        synchronized (PREFERENCES_LOCK) {
            JSONArray encoded = new JSONArray();
            List<StoredAlarm> decoded = new ArrayList<>(alarms.size());
            for (StoredAlarm alarm : alarms) {
                JSONObject encodedAlarm = encodeAlarm(Objects.requireNonNull(alarm, "alarm"), null);
                encoded.put(encodedAlarm);
                try {
                    decoded.add(decodeAlarm(encodedAlarm));
                } catch (JSONException exception) {
                    throw invalidStoredJson(ALARMS_KEY, exception);
                }
            }
            String serialized = encoded.toString();
            SharedPreferences.Editor editor = preferences.edit()
                    .putString(ALARMS_KEY, serialized)
                    .putString(MISSED_OUTCOMES_KEY, EMPTY_JSON_ARRAY);
            if (additionalEdits != null) {
                additionalEdits.accept(editor);
            }
            if (!editor.commit()) {
                snapshotCache.invalidate();
                throw new IllegalStateException("Unable to durably write restored alarm state");
            }
            snapshotCache.update(serialized, encoded, decoded);
        }
    }

    @Override
    public AlarmBackupCodec.ImportCommitResult applyBackupImportAtomically(
            List<StoredAlarm> importedAlarms,
            AlarmBackupCodec.ImportMode mode,
            List<StoredAlarm> expectedExisting,
            java.util.function.Predicate<String> isRingtoneAvailable,
            String defaultRingtoneTitle) {
        return applyBackupImportAtomically(
                importedAlarms, mode, expectedExisting, isRingtoneAvailable, defaultRingtoneTitle, null);
    }

    /**
     * Re-reads current alarms, verifies REPLACE snapshot consistency, merges imported alarms using
     * pre-resolved ringtone availability (no external I/O), and commits alarms plus optional
     * preference edits in a single atomic {@link SharedPreferences.Editor#commit()} under
     * {@code PREFERENCES_LOCK}.
     */
    public AlarmBackupCodec.ImportCommitResult applyBackupImportAtomically(
            List<StoredAlarm> importedAlarms,
            AlarmBackupCodec.ImportMode mode,
            List<StoredAlarm> expectedExisting,
            java.util.function.Predicate<String> isRingtoneAvailable,
            String defaultRingtoneTitle,
            java.util.function.Consumer<SharedPreferences.Editor> additionalEdits) {
        Objects.requireNonNull(importedAlarms, "importedAlarms");
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(isRingtoneAvailable, "isRingtoneAvailable");
        synchronized (PREFERENCES_LOCK) {
            AlarmSnapshotCache.Snapshot<JSONArray> snapshot = ensureSnapshot();
            List<StoredAlarm> currentExisting = snapshot.copyAlarms();
            if (mode == AlarmBackupCodec.ImportMode.REPLACE
                    && expectedExisting != null
                    && !AlarmBackupCodec.hasSameAlarmState(expectedExisting, currentExisting)) {
                return AlarmBackupCodec.ImportCommitResult.conflict(currentExisting);
            }
            AlarmBackupCodec.MergeResult mergeResult = AlarmBackupCodec.mergeAlarmsWithReport(
                    currentExisting, importedAlarms, mode, isRingtoneAvailable, defaultRingtoneTitle);
            JSONArray encoded = new JSONArray();
            List<StoredAlarm> decoded = new ArrayList<>(mergeResult.alarms.size());
            for (StoredAlarm alarm : mergeResult.alarms) {
                JSONObject encodedAlarm = encodeAlarm(Objects.requireNonNull(alarm, "alarm"), null);
                encoded.put(encodedAlarm);
                try {
                    decoded.add(decodeAlarm(encodedAlarm));
                } catch (JSONException exception) {
                    throw invalidStoredJson(ALARMS_KEY, exception);
                }
            }
            String serialized = encoded.toString();
            SharedPreferences.Editor editor = preferences.edit()
                    .putString(ALARMS_KEY, serialized);
            if (mode == AlarmBackupCodec.ImportMode.REPLACE) {
                editor.putString(MISSED_OUTCOMES_KEY, EMPTY_JSON_ARRAY);
            }
            if (additionalEdits != null) {
                additionalEdits.accept(editor);
            }
            if (!editor.commit()) {
                snapshotCache.invalidate();
                throw new IllegalStateException("Unable to durably write restored alarm state");
            }
            snapshotCache.update(serialized, encoded, decoded);
            return AlarmBackupCodec.ImportCommitResult.committed(
                    currentExisting, decoded, mergeResult.ringtoneFallbackCount);
        }
    }

    /**
     * Clears transient runtime delivery state after an Auto Backup restore so stale occurrences,
     * ephemeral quick-naps, device-specific permission markers, and missed-alarm outcomes cannot
     * misfire on the new device or reinstall, and records a pending-reconcile flag until
     * reconciliation succeeds.
     */
    public void sanitizeRestoredState() {
        synchronized (PREFERENCES_LOCK) {
            JSONArray alarms;
            try {
                alarms = readJsonArray(ALARMS_KEY);
            } catch (IllegalStateException invalid) {
                alarms = new JSONArray();
            }
            List<StoredAlarm> decodedAlarms = new ArrayList<>(alarms.length());
            for (int i = 0; i < alarms.length(); i++) {
                try {
                    decodedAlarms.add(decodeAlarm(alarms.getJSONObject(i)));
                } catch (JSONException | IllegalArgumentException ignored) {
                    // Skip corrupted individual records rather than crashing restore.
                }
            }
            List<StoredAlarm> cleanAlarms =
                    AutoBackupRestorePolicy.sanitizeRestoredAlarms(decodedAlarms);
            JSONArray sanitized = new JSONArray();
            List<StoredAlarm> sanitizedDecoded = new ArrayList<>(cleanAlarms.size());
            for (StoredAlarm clean : cleanAlarms) {
                JSONObject encodedAlarm = encodeAlarm(clean, null);
                sanitized.put(encodedAlarm);
                try {
                    sanitizedDecoded.add(decodeAlarm(encodedAlarm));
                } catch (JSONException exception) {
                    throw invalidStoredJson(ALARMS_KEY, exception);
                }
            }
            String serialized = sanitized.toString();
            if (!preferences.edit()
                    .putString(ALARMS_KEY, serialized)
                    .remove(MISSED_OUTCOMES_KEY)
                    .remove(AutoBackupRestorePolicy.KEY_NOTIFICATIONS_REQUESTED)
                    .putBoolean(AutoBackupRestorePolicy.KEY_PENDING_RESTORE_RECONCILE, true)
                    .commit()) {
                snapshotCache.invalidate();
                throw new IllegalStateException("Unable to durably sanitize restored alarm state");
            }
            snapshotCache.update(serialized, sanitized, sanitizedDecoded);
        }
    }

    /** Returns true when an Auto Backup restore still requires schedule reconciliation. */
    public boolean hasPendingRestoreReconcile() {
        synchronized (PREFERENCES_LOCK) {
            return preferences.getBoolean(
                    AutoBackupRestorePolicy.KEY_PENDING_RESTORE_RECONCILE, false);
        }
    }

    /**
     * Attempts to clear the pending Auto Backup restore reconciliation flag once scheduling
     * succeeds. Returns {@code false} without throwing if the SharedPreferences commit fails so
     * callers can log and retry on a subsequent lifecycle pass.
     */
    public boolean clearPendingRestoreReconcile() {
        synchronized (PREFERENCES_LOCK) {
            boolean cleared = preferences.edit()
                    .remove(AutoBackupRestorePolicy.KEY_PENDING_RESTORE_RECONCILE)
                    .commit();
            if (!cleared) {
                Log.e(TAG, "Unable to clear pending restore reconciliation flag");
            }
            return cleared;
        }
    }

    public static boolean hasPendingRestoreReconcile(Context context) {
        return new SharedPreferencesAlarmScheduleStore(context).hasPendingRestoreReconcile();
    }

    public static boolean clearPendingRestoreReconcile(Context context) {
        return new SharedPreferencesAlarmScheduleStore(context).clearPendingRestoreReconcile();
    }

    /**
     * Replaces the currently scheduled occurrence with a durable snooze occurrence.
     *
     * <p>The record may already point at the next recurring occurrence, or the user
     * may have edited the schedule while ringing. Validate the claim under the lock.
     */
    StoredAlarm createSnoozedOccurrence(long alarmId, String occurrenceId, long nowMs) {
        synchronized (PREFERENCES_LOCK) {
            AlarmSnapshotCache.Snapshot<JSONArray> snapshot = ensureSnapshot();
            int index = snapshot.indexOf(alarmId);
            if (index < 0) {
                return null;
            }
            StoredAlarm alarm = snapshot.alarms.get(index);
            if (!AlarmDeliveryPolicy.ownsClaim(alarm, occurrenceId)) {
                return null;
            }
            try {
                JSONObject persisted = snapshot.document.getJSONObject(index);
                SnoozePolicy policy = snoozePolicy(preferences, persisted, alarm.snoozeCount);
                if (!policy.available()) {
                    return null;
                }
                StoredAlarm snoozed = AlarmDeliveryPolicy.createNextOccurrence(
                        alarm.withEnabled(true), policy.nextTrigger(nowMs))
                        .withSnoozeCount(policy.count + 1);
                JSONObject updatedJson = encodeAlarm(snoozed, persisted);
                StoredAlarm decoded = decodeAlarm(updatedJson);
                AlarmMutation mutation = replaceAlarmAt(snapshot, index, updatedJson, decoded);
                commitAlarmsSnapshot(mutation.json, mutation.alarms);
                return decoded;
            } catch (JSONException | ArithmeticException exception) {
                throw invalidStoredJson(ALARMS_KEY, exception);
            }
        }
    }

    /**
     * Applies the completed-occurrence lifecycle and resets its per-ring snooze counter.
     *
     * @param deleteExpired when true a finished one-time alarm is removed instead of being
     *                      kept as a disabled record (Quick Naps are always removed).
     */
    void completeRingingOccurrence(long alarmId, String occurrenceId, boolean deleteExpired) {
        synchronized (PREFERENCES_LOCK) {
            AlarmSnapshotCache.Snapshot<JSONArray> snapshot = ensureSnapshot();
            int index = snapshot.indexOf(alarmId);
            if (index < 0) {
                return;
            }
            StoredAlarm alarm = snapshot.alarms.get(index);
            if (!AlarmDeliveryPolicy.ownsClaim(alarm, occurrenceId)) {
                return;
            }
            if (alarm.quickNap || (deleteExpired && alarm.repeatMode == 0)) {
                RemovalResult result = removeAlarm(snapshot, alarmId);
                if (result.removed) {
                    commitAlarmsSnapshot(result.json, result.alarms);
                }
                return;
            }
            try {
                JSONObject persisted = snapshot.document.getJSONObject(index);
                StoredAlarm completed = alarm.repeatMode == 0
                        ? alarm.withEnabled(false) : alarm;
                JSONObject updatedJson = encodeAlarm(
                        completed.withSnoozeCount(0).withClaimedOccurrence(""), persisted);
                StoredAlarm decoded = decodeAlarm(updatedJson);
                AlarmMutation mutation = replaceAlarmAt(snapshot, index, updatedJson, decoded);
                commitAlarmsSnapshot(mutation.json, mutation.alarms);
            } catch (JSONException exception) {
                throw invalidStoredJson(ALARMS_KEY, exception);
            }
        }
    }

    @Override
    public ClaimResult claimOccurrence(
            long alarmId, String occurrenceId, long triggerAtMs, String localDate) {
        synchronized (PREFERENCES_LOCK) {
            AlarmSnapshotCache.Snapshot<JSONArray> snapshot = ensureSnapshot();
            int index = snapshot.indexOf(alarmId);
            if (index < 0) {
                return ClaimResult.MISSING;
            }
            StoredAlarm alarm = snapshot.alarms.get(index);
            if (alarm.nextTriggerAtMs != triggerAtMs) {
                return ClaimResult.STALE;
            }
            boolean skipped = localDate != null && alarm.skippedDates.contains(localDate);
            AlarmDeliveryPolicy.ClaimDecision decision =
                    AlarmDeliveryPolicy.claimOccurrence(alarm, occurrenceId, skipped);
            if (decision.result == ClaimResult.CLAIMED) {
                AlarmMutation mutation = upsertAlarm(snapshot, decision.updatedAlarm);
                commitAlarmsSnapshot(mutation.json, mutation.alarms);
            }
            return decision.result;
        }
    }

    @Override
    public void applyMissedTransition(
            MissedAlarmOutcome outcome, StoredAlarm updatedAlarm, boolean deleteAlarm) {
        Objects.requireNonNull(outcome, "outcome");
        if (deleteAlarm && updatedAlarm != null) {
            throw new IllegalArgumentException("A missed transition cannot update and delete");
        }
        if (updatedAlarm != null && updatedAlarm.id != outcome.alarmId) {
            throw new IllegalArgumentException("Missed outcome and alarm IDs differ");
        }

        synchronized (PREFERENCES_LOCK) {
            JSONArray outcomes = readJsonArray(MISSED_OUTCOMES_KEY);
            if (!containsOutcome(outcomes, outcome.outcomeId)) {
                outcomes.put(encodeOutcome(outcome));
                // This commit must succeed before an alarm can be disabled, advanced, or deleted.
                commitJson(MISSED_OUTCOMES_KEY, outcomes);
            }

            if (deleteAlarm) {
                AlarmSnapshotCache.Snapshot<JSONArray> snapshot = ensureSnapshot();
                RemovalResult result = removeAlarm(snapshot, outcome.alarmId);
                if (result.removed) {
                    commitAlarmsSnapshot(result.json, result.alarms);
                }
            } else if (updatedAlarm != null) {
                AlarmSnapshotCache.Snapshot<JSONArray> snapshot = ensureSnapshot();
                AlarmMutation mutation = upsertAlarm(snapshot, updatedAlarm);
                commitAlarmsSnapshot(mutation.json, mutation.alarms);
            }
        }
    }

    @Override
    public void applyBatch(
            List<MissedAlarmOutcome> outcomes,
            List<StoredAlarm> updatedAlarms,
            List<Long> deletedAlarmIds) {
        applyBatchInternal(null, outcomes, updatedAlarms, deletedAlarmIds);
    }

    @Override
    public boolean applyBatchIfUnchanged(
            List<StoredAlarm> expectedAlarms,
            List<MissedAlarmOutcome> outcomes,
            List<StoredAlarm> updatedAlarms,
            List<Long> deletedAlarmIds) {
        Objects.requireNonNull(expectedAlarms, "expectedAlarms");
        return applyBatchInternal(expectedAlarms, outcomes, updatedAlarms, deletedAlarmIds);
    }

    @Override
    public boolean applyAlarmIfUnchanged(
            StoredAlarm expectedAlarm,
            StoredAlarm updatedAlarm,
            boolean deleteAlarm) {
        Objects.requireNonNull(expectedAlarm, "expectedAlarm");
        if (!deleteAlarm) {
            Objects.requireNonNull(updatedAlarm, "updatedAlarm");
            if (updatedAlarm.id != expectedAlarm.id) {
                throw new IllegalArgumentException(
                        "updatedAlarm.id must match expectedAlarm.id");
            }
        }
        synchronized (PREFERENCES_LOCK) {
            AlarmSnapshotCache.Snapshot<JSONArray> snapshot = ensureSnapshot();
            StoredAlarm current = snapshot.findById(expectedAlarm.id);
            if (current == null || !AlarmBackupCodec.hasSameAlarmState(expectedAlarm, current)) {
                return false;
            }
            if (deleteAlarm) {
                RemovalResult result = removeAlarm(snapshot, expectedAlarm.id);
                if (result.removed) {
                    commitAlarmsSnapshot(result.json, result.alarms);
                }
            } else {
                AlarmMutation mutation = upsertAlarm(snapshot, updatedAlarm);
                commitAlarmsSnapshot(mutation.json, mutation.alarms);
            }
            return true;
        }
    }

    private boolean applyBatchInternal(
            List<StoredAlarm> expectedAlarms,
            List<MissedAlarmOutcome> outcomes,
            List<StoredAlarm> updatedAlarms,
            List<Long> deletedAlarmIds) {
        List<MissedAlarmOutcome> outcomeList =
                outcomes == null ? Collections.emptyList() : outcomes;
        List<StoredAlarm> upsertList =
                updatedAlarms == null ? Collections.emptyList() : updatedAlarms;
        List<Long> deleteList =
                deletedAlarmIds == null ? Collections.emptyList() : deletedAlarmIds;

        for (MissedAlarmOutcome outcome : outcomeList) {
            Objects.requireNonNull(outcome, "outcome");
        }
        Map<Long, StoredAlarm> upsertsById = new LinkedHashMap<>();
        for (StoredAlarm alarm : upsertList) {
            Objects.requireNonNull(alarm, "alarm");
            upsertsById.put(alarm.id, alarm);
        }
        Set<Long> deleteIds = new LinkedHashSet<>();
        for (Long alarmId : deleteList) {
            Objects.requireNonNull(alarmId, "alarmId");
            if (upsertsById.containsKey(alarmId)) {
                throw new IllegalArgumentException(
                        "A batch cannot update and delete the same alarm: " + alarmId);
            }
            deleteIds.add(alarmId);
        }

        if (expectedAlarms == null
                && outcomeList.isEmpty()
                && upsertList.isEmpty()
                && deleteList.isEmpty()) {
            return true;
        }

        synchronized (PREFERENCES_LOCK) {
            AlarmSnapshotCache.Snapshot<JSONArray> snapshot = null;
            if (expectedAlarms != null) {
                snapshot = ensureSnapshot();
                if (!AlarmBackupCodec.hasSameAlarmState(expectedAlarms, snapshot.alarms)) {
                    return false;
                }
                if (outcomeList.isEmpty() && upsertList.isEmpty() && deleteList.isEmpty()) {
                    return true;
                }
            }

            boolean outcomesChanged = false;
            JSONArray outcomesJson = null;
            if (!outcomeList.isEmpty()) {
                outcomesJson = readJsonArray(MISSED_OUTCOMES_KEY);
                Set<String> existingOutcomeIds = new LinkedHashSet<>(outcomesJson.length());
                for (int i = 0; i < outcomesJson.length(); i++) {
                    try {
                        JSONObject existing = outcomesJson.getJSONObject(i);
                        existingOutcomeIds.add(existing.optString("outcome_id", ""));
                    } catch (JSONException exception) {
                        throw invalidStoredJson(MISSED_OUTCOMES_KEY, exception);
                    }
                }
                for (MissedAlarmOutcome outcome : outcomeList) {
                    if (existingOutcomeIds.add(outcome.outcomeId)) {
                        outcomesJson.put(encodeOutcome(outcome));
                        outcomesChanged = true;
                    }
                }
            }

            boolean alarmsChanged = false;
            JSONArray alarmsJson = null;
            List<StoredAlarm> nextAlarms = null;
            if (!upsertsById.isEmpty() || !deleteIds.isEmpty()) {
                if (snapshot == null) {
                    snapshot = ensureSnapshot();
                }
                JSONArray currentAlarms = snapshot.document;
                JSONArray updated = new JSONArray();
                nextAlarms = new ArrayList<>(snapshot.alarms.size() + upsertsById.size());
                Set<Long> handledUpserts = new LinkedHashSet<>();
                for (int i = 0; i < currentAlarms.length(); i++) {
                    try {
                        JSONObject json = currentAlarms.getJSONObject(i);
                        StoredAlarm existing = snapshot.alarms.get(i);
                        long id = existing.id;
                        if (deleteIds.contains(id)) {
                            alarmsChanged = true;
                            continue;
                        }
                        StoredAlarm replacement = upsertsById.get(id);
                        if (replacement != null) {
                            if (handledUpserts.add(id)) {
                                JSONObject encoded = encodeAlarm(replacement, json);
                                updated.put(encoded);
                                nextAlarms.add(decodeAlarm(encoded));
                            }
                            alarmsChanged = true;
                        } else {
                            updated.put(json);
                            nextAlarms.add(existing);
                        }
                    } catch (JSONException exception) {
                        throw invalidStoredJson(ALARMS_KEY, exception);
                    }
                }
                for (StoredAlarm alarm : upsertsById.values()) {
                    if (!handledUpserts.contains(alarm.id)) {
                        try {
                            JSONObject encoded = encodeAlarm(alarm, null);
                            updated.put(encoded);
                            nextAlarms.add(decodeAlarm(encoded));
                            alarmsChanged = true;
                        } catch (JSONException exception) {
                            throw invalidStoredJson(ALARMS_KEY, exception);
                        }
                    }
                }
                alarmsJson = updated;
            }

            if (outcomesChanged || alarmsChanged) {
                SharedPreferences.Editor editor = preferences.edit();
                if (outcomesChanged) {
                    editor.putString(MISSED_OUTCOMES_KEY, outcomesJson.toString());
                }
                String serializedAlarms = null;
                if (alarmsChanged) {
                    serializedAlarms = alarmsJson.toString();
                    editor.putString(ALARMS_KEY, serializedAlarms);
                }
                if (!editor.commit()) {
                    if (alarmsChanged) {
                        snapshotCache.invalidate();
                    }
                    throw new IllegalStateException(
                            "Unable to durably write SharedPreferences batch");
                }
                if (alarmsChanged) {
                    snapshotCache.update(serializedAlarms, alarmsJson, nextAlarms);
                }
            }
            return true;
        }
    }

    @Override
    public List<MissedAlarmOutcome> loadPendingMissedOutcomes() {
        synchronized (PREFERENCES_LOCK) {
            JSONArray json = readJsonArray(MISSED_OUTCOMES_KEY);
            List<MissedAlarmOutcome> outcomes = new ArrayList<>(json.length());
            for (int i = 0; i < json.length(); i++) {
                try {
                    outcomes.add(decodeOutcome(json.getJSONObject(i)));
                } catch (JSONException | IllegalArgumentException exception) {
                    throw invalidStoredJson(MISSED_OUTCOMES_KEY, exception);
                }
            }
            return outcomes;
        }
    }

    @Override
    public void acknowledgeMissedOutcome(String outcomeId) {
        if (outcomeId == null) {
            return;
        }
        acknowledgeMissedOutcomes(Collections.singletonList(outcomeId));
    }

    @Override
    public void acknowledgeMissedOutcomes(Collection<String> outcomeIds) {
        if (outcomeIds == null || outcomeIds.isEmpty()) {
            return;
        }
        Set<String> targetIds = new HashSet<>(outcomeIds.size());
        for (String outcomeId : outcomeIds) {
            if (outcomeId != null) {
                targetIds.add(outcomeId);
            }
        }
        if (targetIds.isEmpty()) {
            return;
        }
        synchronized (PREFERENCES_LOCK) {
            JSONArray current = readJsonArray(MISSED_OUTCOMES_KEY);
            JSONArray retained = new JSONArray();
            boolean removed = false;
            for (int i = 0; i < current.length(); i++) {
                try {
                    JSONObject outcome = current.getJSONObject(i);
                    if (targetIds.contains(outcome.optString("outcome_id", ""))) {
                        removed = true;
                    } else {
                        retained.put(outcome);
                    }
                } catch (JSONException exception) {
                    throw invalidStoredJson(MISSED_OUTCOMES_KEY, exception);
                }
            }
            if (removed) {
                commitJson(MISSED_OUTCOMES_KEY, retained);
            }
        }
    }

    private AlarmSnapshotCache.Snapshot<JSONArray> ensureSnapshot() {
        String rawJson = AlarmSnapshotCache.normalizeRawJson(
                preferences.getString(ALARMS_KEY, EMPTY_JSON_ARRAY));
        AlarmSnapshotCache.Snapshot<JSONArray> cached = snapshotCache.getIfFresh(rawJson);
        if (cached != null) {
            return cached;
        }
        AlarmDocument document = parseAlarmDocument(rawJson);
        if (document.upgraded) {
            return commitAlarmsSnapshot(document.json, document.alarms);
        }
        return snapshotCache.update(rawJson, document.json, document.alarms);
    }

    private AlarmDocument parseAlarmDocument(String rawJson) {
        JSONArray json;
        try {
            json = new JSONArray(rawJson);
        } catch (JSONException exception) {
            throw invalidStoredJson(ALARMS_KEY, exception);
        }
        List<StoredAlarm> alarms = new ArrayList<>(json.length());
        boolean upgraded = false;
        for (int i = 0; i < json.length(); i++) {
            try {
                JSONObject alarmJson = json.getJSONObject(i);
                upgraded |= normalizeDurableSchema(alarmJson);
                alarms.add(decodeAlarm(alarmJson));
            } catch (JSONException | IllegalArgumentException exception) {
                throw invalidStoredJson(ALARMS_KEY, exception);
            }
        }
        return new AlarmDocument(json, alarms, upgraded);
    }

    private AlarmSnapshotCache.Snapshot<JSONArray> commitAlarmsSnapshot(
            JSONArray json, List<StoredAlarm> alarms) {
        String serialized = json.toString();
        if (!preferences.edit().putString(ALARMS_KEY, serialized).commit()) {
            snapshotCache.invalidate();
            throw new IllegalStateException(
                    "Unable to durably write SharedPreferences key: " + ALARMS_KEY);
        }
        return snapshotCache.update(serialized, json, alarms);
    }

    private JSONArray readJsonArray(String key) {
        String value = preferences.getString(key, EMPTY_JSON_ARRAY);
        if (value == null || value.isEmpty()) {
            return new JSONArray();
        }
        try {
            return new JSONArray(value);
        } catch (JSONException exception) {
            throw invalidStoredJson(key, exception);
        }
    }

    private void commitJson(String key, JSONArray value) {
        if (!preferences.edit().putString(key, value.toString()).commit()) {
            throw new IllegalStateException(
                    "Unable to durably write SharedPreferences key: " + key);
        }
    }

    private static StoredAlarm decodeAlarm(JSONObject json) throws JSONException {
        int hour = getIntOrDefault(json, "hour", 8);
        int minute = getIntOrDefault(json, "minute", 0);
        int repeatMode = getIntOrDefault(json, "repeatMode", 0);
        int intervalDays = getIntOrDefault(json, "intervalDays", 0);
        validateAlarmFields(hour, minute, repeatMode, intervalDays);

        String targetDate = json.optString("targetDate", "");
        String anchorDate = json.optString("anchorDate", "");

        Set<String> skippedDates = new LinkedHashSet<>();
        JSONArray skippedJson = json.optJSONArray("skippedDates");
        if (json.has("skippedDates") && !json.isNull("skippedDates") && skippedJson == null) {
            throw new JSONException("skippedDates must be an array");
        }
        if (skippedJson != null) {
            for (int i = 0; i < skippedJson.length(); i++) {
                skippedDates.add(skippedJson.getString(i));
            }
        }

        String ringtoneUri = json.optString("ringtoneUri", null);
        if (ringtoneUri != null && ringtoneUri.isEmpty()) {
            ringtoneUri = null;
        }
        Integer snoozeIntervalMinutes =
                getNullableInt(json, SnoozePolicy.KEY_MINUTES, "snoozeIntervalMinutes");
        Integer snoozeMaxCount =
                getNullableInt(json, SnoozePolicy.KEY_LIMIT, "snoozeMaxCount");
        int crescendoSeconds = CrescendoPolicy.normalizeAlarmOverride(
                json.optInt("crescendoSeconds",
                        json.optInt("crescendo_seconds",
                                CrescendoPolicy.USE_GLOBAL_DEFAULT)));
        int targetVolumePercent = AlarmAudioCrescendo.clampVolumePercent(
                json.optInt("targetVolumePercent",
                        json.optInt("target_volume_percent",
                                AlarmAudioCrescendo.DEFAULT_TARGET_VOLUME_PERCENT)));
        String rawPattern = json.has("vibrationPattern") && !json.isNull("vibrationPattern")
                ? json.optString("vibrationPattern", "")
                : json.optString("vibration_pattern", "");
        String vibrationPattern = HapticWaveformFactory.normalizePatternName(rawPattern);
        int vibrationIntensity = HapticWaveformFactory.clampIntensityPercent(
                json.optInt("vibrationIntensity",
                        json.optInt("vibration_intensity",
                                HapticWaveformFactory.DEFAULT_VIBRATION_INTENSITY)));
        return new StoredAlarm(
                json.optLong("id", 0L),
                hour,
                minute,
                json.optBoolean("isEnabled", true),
                repeatMode,
                json.optInt("daysBitmask", 0),
                json.optString("label", "Alarm"),
                json.optBoolean("isQuickNap", false),
                ringtoneUri,
                json.optString("ringtoneTitle", "Default Alarm Sound"),
                json.optBoolean("vibrateEnabled", true),
                skippedDates,
                json.optLong("next_trigger_at_ms", 0L),
                json.optLong("occurrence_generation", 0L),
                json.optString("occurrence_id", ""),
                json.optString("last_claimed_occurrence_id", ""),
                parseMissedState(json.optString("missed_state", MissedState.NONE.name())),
                json.toString(),
                targetDate,
                intervalDays,
                anchorDate)
                .withSnoozeCount(json.optInt("snooze_count", json.optInt("snoozeCount", 0)))
                .withSnoozeOverrides(snoozeIntervalMinutes, snoozeMaxCount)
                .withAudioHaptics(
                        crescendoSeconds,
                        targetVolumePercent,
                        vibrationPattern,
                        vibrationIntensity);
    }

    private static void validateAlarmFields(int hour, int minute, int repeatMode, int intervalDays) {
        if (hour < 0 || hour > 23) {
            throw new IllegalArgumentException("hour must be between 0 and 23");
        }
        if (minute < 0 || minute > 59) {
            throw new IllegalArgumentException("minute must be between 0 and 59");
        }
        if (repeatMode < AlarmDeliveryModels.REPEAT_ONCE
                || repeatMode > AlarmDeliveryModels.REPEAT_CUSTOM_INTERVAL) {
            throw new IllegalArgumentException("repeatMode must be between 0 and 4");
        }
        if (intervalDays != 0
                && (intervalDays < AlarmDeliveryModels.MIN_INTERVAL_DAYS
                        || intervalDays > AlarmDeliveryModels.MAX_INTERVAL_DAYS)) {
            throw new IllegalArgumentException("intervalDays must be between 2 and 365");
        }
    }

    private static int getIntOrDefault(JSONObject json, String key, int defaultValue)
            throws JSONException {
        return json.has(key) && !json.isNull(key) ? json.getInt(key) : defaultValue;
    }

    private static Integer getNullableInt(JSONObject json, String primaryKey, String legacyKey)
            throws JSONException {
        if (json.has(primaryKey) && !json.isNull(primaryKey)) {
            return json.getInt(primaryKey);
        }
        if (json.has(legacyKey) && !json.isNull(legacyKey)) {
            return json.getInt(legacyKey);
        }
        return null;
    }

    public static SnoozePolicy snoozePolicy(Context context, StoredAlarm alarm) {
        SharedPreferences prefs = DirectBootStorage.alarmPreferences(context);
        if (alarm == null) {
            return new SnoozePolicy(
                    prefs.getInt(SnoozePolicy.KEY_MINUTES, SnoozePolicy.DEFAULT_MINUTES),
                    prefs.getInt(SnoozePolicy.KEY_LIMIT, SnoozePolicy.DEFAULT_LIMIT),
                    0);
        }
        int minutes = alarm.snoozeIntervalMinutes != null
                ? alarm.snoozeIntervalMinutes
                : prefs.getInt(SnoozePolicy.KEY_MINUTES, SnoozePolicy.DEFAULT_MINUTES);
        int max = alarm.snoozeMaxCount != null
                ? alarm.snoozeMaxCount
                : prefs.getInt(SnoozePolicy.KEY_LIMIT, SnoozePolicy.DEFAULT_LIMIT);
        return new SnoozePolicy(minutes, max, alarm.snoozeCount);
    }

    public static CrescendoPolicy crescendoPolicy(Context context, StoredAlarm alarm) {
        SharedPreferences prefs = DirectBootStorage.alarmPreferences(context);
        int globalSeconds = prefs.getInt(
                CrescendoPolicy.KEY_CRESCENDO_SECONDS, CrescendoPolicy.DEFAULT_SECONDS);
        int overrideSeconds = alarm == null
                ? CrescendoPolicy.USE_GLOBAL_DEFAULT : alarm.crescendoSeconds;
        return new CrescendoPolicy(overrideSeconds, globalSeconds);
    }

    private static SnoozePolicy snoozePolicy(SharedPreferences prefs, JSONObject source, int count) {
        // Retain per-alarm settings written by previous releases. Global settings
        // control alarms without a per-alarm override.
        int minutes = source.optInt(SnoozePolicy.KEY_MINUTES, source.optInt("snoozeIntervalMinutes",
                prefs.getInt(SnoozePolicy.KEY_MINUTES, SnoozePolicy.DEFAULT_MINUTES)));
        int max = source.optInt(SnoozePolicy.KEY_LIMIT, source.optInt("snoozeMaxCount",
                prefs.getInt(SnoozePolicy.KEY_LIMIT, SnoozePolicy.DEFAULT_LIMIT)));
        return new SnoozePolicy(minutes, max, count);
    }

    private static MissedState parseMissedState(String value) {
        try {
            return MissedState.valueOf(value);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("Invalid missed_state: " + value, exception);
        }
    }

    private static boolean normalizeDurableSchema(JSONObject json) throws JSONException {
        boolean changed = false;
        changed |= putDefault(json, "next_trigger_at_ms", 0L);
        changed |= putDefault(json, "occurrence_generation", 0L);
        changed |= putDefault(json, "occurrence_id", "");
        changed |= putDefault(json, "last_claimed_occurrence_id", "");
        changed |= putDefault(json, "missed_state", MissedState.NONE.name());
        for (String key : NON_DURABLE_ALARM_KEYS) {
            if (json.has(key)) {
                json.remove(key);
                changed = true;
            }
        }
        return changed;
    }

    private static boolean putDefault(JSONObject json, String key, Object value)
            throws JSONException {
        if (json.has(key) && !json.isNull(key)) {
            return false;
        }
        json.put(key, value);
        return true;
    }

    private static AlarmMutation upsertAlarm(
            AlarmSnapshotCache.Snapshot<JSONArray> snapshot, StoredAlarm alarm) {
        JSONArray current = snapshot.document;
        JSONArray updated = new JSONArray();
        List<StoredAlarm> nextAlarms = new ArrayList<>(snapshot.alarms.size() + 1);
        boolean replaced = false;
        for (int i = 0; i < current.length(); i++) {
            try {
                JSONObject json = current.getJSONObject(i);
                StoredAlarm existing = snapshot.alarms.get(i);
                if (existing.id == alarm.id) {
                    if (!replaced) {
                        JSONObject encoded = encodeAlarm(alarm, json);
                        updated.put(encoded);
                        nextAlarms.add(decodeAlarm(encoded));
                        replaced = true;
                    }
                } else {
                    updated.put(json);
                    nextAlarms.add(existing);
                }
            } catch (JSONException exception) {
                throw invalidStoredJson(ALARMS_KEY, exception);
            }
        }
        if (!replaced) {
            try {
                JSONObject encoded = encodeAlarm(alarm, null);
                updated.put(encoded);
                nextAlarms.add(decodeAlarm(encoded));
            } catch (JSONException exception) {
                throw invalidStoredJson(ALARMS_KEY, exception);
            }
        }
        return new AlarmMutation(updated, nextAlarms);
    }

    private static AlarmMutation replaceAlarmAt(
            AlarmSnapshotCache.Snapshot<JSONArray> snapshot,
            int replacementIndex,
            JSONObject replacementJson,
            StoredAlarm replacementAlarm) {
        JSONArray current = snapshot.document;
        JSONArray updated = new JSONArray();
        List<StoredAlarm> nextAlarms = new ArrayList<>(snapshot.alarms.size());
        for (int i = 0; i < current.length(); i++) {
            try {
                if (i == replacementIndex) {
                    updated.put(replacementJson);
                    nextAlarms.add(replacementAlarm);
                } else {
                    updated.put(current.getJSONObject(i));
                    nextAlarms.add(snapshot.alarms.get(i));
                }
            } catch (JSONException exception) {
                throw invalidStoredJson(ALARMS_KEY, exception);
            }
        }
        return new AlarmMutation(updated, nextAlarms);
    }

    private static JSONObject encodeAlarm(StoredAlarm alarm, JSONObject persistedJson) {
        try {
            JSONObject json = new JSONObject();
            if (!alarm.sourceJson.isEmpty()) {
                copyKeys(new JSONObject(alarm.sourceJson), json);
            }
            if (persistedJson != null) {
                copyKeys(persistedJson, json);
            }
            for (String key : NON_DURABLE_ALARM_KEYS) {
                json.remove(key);
            }

            json.put("id", alarm.id);
            json.put("hour", alarm.hour);
            json.put("minute", alarm.minute);
            json.put("isEnabled", alarm.enabled);
            json.put("repeatMode", alarm.repeatMode);
            json.put("daysBitmask", alarm.daysBitmask);
            json.put("label", alarm.label);
            json.put("isQuickNap", alarm.quickNap);
            json.put("ringtoneUri", alarm.ringtoneUri == null ? "" : alarm.ringtoneUri);
            json.put("ringtoneTitle", alarm.ringtoneTitle);
            json.put("vibrateEnabled", alarm.vibrateEnabled);
            json.put("crescendoSeconds", alarm.crescendoSeconds);
            json.put("targetVolumePercent", alarm.targetVolumePercent);
            json.put("vibrationPattern", alarm.vibrationPattern);
            json.put("vibrationIntensity", alarm.vibrationIntensity);
            json.remove("crescendo_seconds");
            json.remove("target_volume_percent");
            json.remove("vibration_pattern");
            json.remove("vibration_intensity");
            JSONArray skippedDates = new JSONArray();
            for (String skippedDate : alarm.skippedDates) {
                skippedDates.put(skippedDate);
            }
            json.put("skippedDates", skippedDates);
            json.put("next_trigger_at_ms", alarm.nextTriggerAtMs);
            json.put("occurrence_generation", alarm.occurrenceGeneration);
            json.put("occurrence_id", alarm.occurrenceId);
            json.put("last_claimed_occurrence_id", alarm.lastClaimedOccurrenceId);
            json.put("missed_state", alarm.missedState.name());
            json.put("snooze_count", alarm.snoozeCount);
            json.remove("snoozeCount");
            json.remove("snoozeIntervalMinutes");
            json.remove("snoozeMaxCount");
            if (alarm.snoozeIntervalMinutes != null) {
                json.put(SnoozePolicy.KEY_MINUTES, alarm.snoozeIntervalMinutes.intValue());
            } else {
                json.remove(SnoozePolicy.KEY_MINUTES);
            }
            if (alarm.snoozeMaxCount != null) {
                json.put(SnoozePolicy.KEY_LIMIT, alarm.snoozeMaxCount.intValue());
            } else {
                json.remove(SnoozePolicy.KEY_LIMIT);
            }
            if (alarm.targetDate.isEmpty()) {
                json.remove("targetDate");
            } else {
                json.put("targetDate", alarm.targetDate);
            }
            if (alarm.intervalDays <= 0) {
                json.remove("intervalDays");
            } else {
                json.put("intervalDays", alarm.intervalDays);
            }
            if (alarm.anchorDate.isEmpty()) {
                json.remove("anchorDate");
            } else {
                json.put("anchorDate", alarm.anchorDate);
            }
            return json;
        } catch (JSONException exception) {
            throw new IllegalArgumentException("Invalid alarm source JSON", exception);
        }
    }

    private static void copyKeys(JSONObject source, JSONObject destination) throws JSONException {
        Iterator<String> keys = source.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            destination.put(key, source.get(key));
        }
    }

    private static RemovalResult removeAlarm(
            AlarmSnapshotCache.Snapshot<JSONArray> snapshot, long alarmId) {
        JSONArray current = snapshot.document;
        JSONArray retained = new JSONArray();
        List<StoredAlarm> nextAlarms = new ArrayList<>(snapshot.alarms.size());
        boolean removed = false;
        for (int i = 0; i < current.length(); i++) {
            try {
                JSONObject json = current.getJSONObject(i);
                StoredAlarm existing = snapshot.alarms.get(i);
                if (existing.id == alarmId) {
                    removed = true;
                } else {
                    retained.put(json);
                    nextAlarms.add(existing);
                }
            } catch (JSONException exception) {
                throw invalidStoredJson(ALARMS_KEY, exception);
            }
        }
        return new RemovalResult(retained, nextAlarms, removed);
    }

    private static boolean containsOutcome(JSONArray outcomes, String outcomeId) {
        for (int i = 0; i < outcomes.length(); i++) {
            try {
                JSONObject outcome = outcomes.getJSONObject(i);
                if (Objects.equals(outcome.optString("outcome_id", ""), outcomeId)) {
                    return true;
                }
            } catch (JSONException exception) {
                throw invalidStoredJson(MISSED_OUTCOMES_KEY, exception);
            }
        }
        return false;
    }

    private static JSONObject encodeOutcome(MissedAlarmOutcome outcome) {
        try {
            JSONObject json = new JSONObject();
            json.put("outcome_id", outcome.outcomeId);
            json.put("alarm_id", outcome.alarmId);
            json.put("occurrence_id", outcome.occurrenceId);
            json.put("missed_state", outcome.missedState.name());
            json.put("missed_at_ms", outcome.missedAtMs);
            json.put("label", outcome.label);
            return json;
        } catch (JSONException exception) {
            throw new IllegalArgumentException("Unable to encode missed outcome", exception);
        }
    }

    private static MissedAlarmOutcome decodeOutcome(JSONObject json) throws JSONException {
        return new MissedAlarmOutcome(
                json.getString("outcome_id"),
                json.getLong("alarm_id"),
                json.optString("occurrence_id", ""),
                parseMissedState(json.getString("missed_state")),
                json.getLong("missed_at_ms"),
                json.optString("label", ""));
    }

    private static IllegalStateException invalidStoredJson(String key, Exception cause) {
        return new IllegalStateException("Invalid SharedPreferences JSON for key: " + key, cause);
    }

    private static final class AlarmDocument {
        final JSONArray json;
        final List<StoredAlarm> alarms;
        final boolean upgraded;

        AlarmDocument(JSONArray json, List<StoredAlarm> alarms, boolean upgraded) {
            this.json = json;
            this.alarms = alarms;
            this.upgraded = upgraded;
        }
    }

    private static final class AlarmMutation {
        final JSONArray json;
        final List<StoredAlarm> alarms;

        AlarmMutation(JSONArray json, List<StoredAlarm> alarms) {
            this.json = json;
            this.alarms = alarms;
        }
    }

    private static final class RemovalResult {
        final JSONArray json;
        final List<StoredAlarm> alarms;
        final boolean removed;

        RemovalResult(JSONArray json, List<StoredAlarm> alarms, boolean removed) {
            this.json = json;
            this.alarms = alarms;
            this.removed = removed;
        }
    }
}
