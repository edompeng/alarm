package com.edom.alarm.core.scheduler;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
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
            AlarmDocument document = readAlarmDocument();
            persistUpgradeIfNeeded(document);
            return new ArrayList<>(document.alarms);
        }
    }

    @Override
    public StoredAlarm findById(long alarmId) {
        synchronized (PREFERENCES_LOCK) {
            AlarmDocument document = readAlarmDocument();
            persistUpgradeIfNeeded(document);
            for (StoredAlarm alarm : document.alarms) {
                if (alarm.id == alarmId) {
                    return alarm;
                }
            }
            return null;
        }
    }

    @Override
    public void save(StoredAlarm alarm) {
        Objects.requireNonNull(alarm, "alarm");
        synchronized (PREFERENCES_LOCK) {
            JSONArray alarms = readJsonArray(ALARMS_KEY);
            commitJson(ALARMS_KEY, upsertAlarm(alarms, alarm));
        }
    }

    @Override
    public void delete(long alarmId) {
        synchronized (PREFERENCES_LOCK) {
            JSONArray alarms = readJsonArray(ALARMS_KEY);
            RemovalResult result = removeAlarm(alarms, alarmId);
            if (result.removed) {
                commitJson(ALARMS_KEY, result.alarms);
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
            for (StoredAlarm alarm : alarms) {
                encoded.put(encodeAlarm(Objects.requireNonNull(alarm, "alarm"), null));
            }
            SharedPreferences.Editor editor = preferences.edit()
                    .putString(ALARMS_KEY, encoded.toString())
                    .putString(MISSED_OUTCOMES_KEY, EMPTY_JSON_ARRAY);
            if (additionalEdits != null) {
                additionalEdits.accept(editor);
            }
            if (!editor.commit()) {
                throw new IllegalStateException("Unable to durably write restored alarm state");
            }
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
            AlarmDocument currentDocument = readAlarmDocument();
            List<StoredAlarm> currentExisting = currentDocument.alarms;
            if (mode == AlarmBackupCodec.ImportMode.REPLACE
                    && expectedExisting != null
                    && !AlarmBackupCodec.hasSameAlarmState(expectedExisting, currentExisting)) {
                return AlarmBackupCodec.ImportCommitResult.conflict(currentExisting);
            }
            AlarmBackupCodec.MergeResult mergeResult = AlarmBackupCodec.mergeAlarmsWithReport(
                    currentExisting, importedAlarms, mode, isRingtoneAvailable, defaultRingtoneTitle);
            JSONArray encoded = new JSONArray();
            for (StoredAlarm alarm : mergeResult.alarms) {
                encoded.put(encodeAlarm(Objects.requireNonNull(alarm, "alarm"), null));
            }
            SharedPreferences.Editor editor = preferences.edit()
                    .putString(ALARMS_KEY, encoded.toString());
            if (mode == AlarmBackupCodec.ImportMode.REPLACE) {
                editor.putString(MISSED_OUTCOMES_KEY, EMPTY_JSON_ARRAY);
            }
            if (additionalEdits != null) {
                additionalEdits.accept(editor);
            }
            if (!editor.commit()) {
                throw new IllegalStateException("Unable to durably write restored alarm state");
            }
            return AlarmBackupCodec.ImportCommitResult.committed(
                    currentExisting, mergeResult.alarms, mergeResult.ringtoneFallbackCount);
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
            JSONArray sanitized = new JSONArray();
            for (StoredAlarm clean : AutoBackupRestorePolicy.sanitizeRestoredAlarms(decodedAlarms)) {
                sanitized.put(encodeAlarm(clean, null));
            }
            if (!preferences.edit()
                    .putString(ALARMS_KEY, sanitized.toString())
                    .remove(MISSED_OUTCOMES_KEY)
                    .remove(AutoBackupRestorePolicy.KEY_NOTIFICATIONS_REQUESTED)
                    .putBoolean(AutoBackupRestorePolicy.KEY_PENDING_RESTORE_RECONCILE, true)
                    .commit()) {
                throw new IllegalStateException("Unable to durably sanitize restored alarm state");
            }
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
            AlarmDocument document = readAlarmDocument();
            persistUpgradeIfNeeded(document);
            for (int i = 0; i < document.alarms.size(); i++) {
                StoredAlarm alarm = document.alarms.get(i);
                if (alarm.id != alarmId) {
                    continue;
                }
                if (!AlarmDeliveryPolicy.ownsClaim(alarm, occurrenceId)) {
                    return null;
                }
                try {
                    JSONObject persisted = document.json.getJSONObject(i);
                    SnoozePolicy policy = snoozePolicy(preferences, persisted, alarm.snoozeCount);
                    if (!policy.available()) {
                        return null;
                    }
                    StoredAlarm snoozed = AlarmDeliveryPolicy.createNextOccurrence(
                            alarm.withEnabled(true), policy.nextTrigger(nowMs))
                            .withSnoozeCount(policy.count + 1);
                    JSONObject updatedJson = encodeAlarm(snoozed, persisted);
                    commitJson(ALARMS_KEY, replaceAlarmAt(document.json, i, updatedJson));
                    return decodeAlarm(updatedJson);
                } catch (JSONException | ArithmeticException exception) {
                    throw invalidStoredJson(ALARMS_KEY, exception);
                }
            }
            return null;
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
            AlarmDocument document = readAlarmDocument();
            persistUpgradeIfNeeded(document);
            for (int i = 0; i < document.alarms.size(); i++) {
                StoredAlarm alarm = document.alarms.get(i);
                if (alarm.id != alarmId) {
                    continue;
                }
                if (!AlarmDeliveryPolicy.ownsClaim(alarm, occurrenceId)) {
                    return;
                }
                if (alarm.quickNap || (deleteExpired && alarm.repeatMode == 0)) {
                    RemovalResult result = removeAlarm(document.json, alarmId);
                    if (result.removed) {
                        commitJson(ALARMS_KEY, result.alarms);
                    }
                    return;
                }
                try {
                    JSONObject persisted = document.json.getJSONObject(i);
                    StoredAlarm completed = alarm.repeatMode == 0
                            ? alarm.withEnabled(false) : alarm;
                    JSONObject updatedJson = encodeAlarm(
                            completed.withSnoozeCount(0).withClaimedOccurrence(""), persisted);
                    commitJson(ALARMS_KEY, replaceAlarmAt(document.json, i, updatedJson));
                    return;
                } catch (JSONException exception) {
                    throw invalidStoredJson(ALARMS_KEY, exception);
                }
            }
        }
    }

    @Override
    public ClaimResult claimOccurrence(
            long alarmId, String occurrenceId, long triggerAtMs, String localDate) {
        synchronized (PREFERENCES_LOCK) {
            AlarmDocument document = readAlarmDocument();
            persistUpgradeIfNeeded(document);
            for (int i = 0; i < document.alarms.size(); i++) {
                StoredAlarm alarm = document.alarms.get(i);
                if (alarm.id != alarmId) {
                    continue;
                }
                if (alarm.nextTriggerAtMs != triggerAtMs) {
                    return ClaimResult.STALE;
                }
                boolean skipped = localDate != null && alarm.skippedDates.contains(localDate);
                AlarmDeliveryPolicy.ClaimDecision decision =
                        AlarmDeliveryPolicy.claimOccurrence(alarm, occurrenceId, skipped);
                if (decision.result == ClaimResult.CLAIMED) {
                    commitJson(ALARMS_KEY, upsertAlarm(document.json, decision.updatedAlarm));
                }
                return decision.result;
            }
            return ClaimResult.MISSING;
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
                JSONArray alarms = readJsonArray(ALARMS_KEY);
                RemovalResult result = removeAlarm(alarms, outcome.alarmId);
                if (result.removed) {
                    commitJson(ALARMS_KEY, result.alarms);
                }
            } else if (updatedAlarm != null) {
                commitJson(ALARMS_KEY,
                        upsertAlarm(readJsonArray(ALARMS_KEY), updatedAlarm));
            }
        }
    }

    @Override
    public void applyBatch(
            List<MissedAlarmOutcome> outcomes,
            List<StoredAlarm> updatedAlarms,
            List<Long> deletedAlarmIds) {
        List<MissedAlarmOutcome> outcomeList =
                outcomes == null ? Collections.emptyList() : outcomes;
        List<StoredAlarm> upsertList =
                updatedAlarms == null ? Collections.emptyList() : updatedAlarms;
        List<Long> deleteList =
                deletedAlarmIds == null ? Collections.emptyList() : deletedAlarmIds;
        if (outcomeList.isEmpty() && upsertList.isEmpty() && deleteList.isEmpty()) {
            return;
        }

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

        synchronized (PREFERENCES_LOCK) {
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
            if (!upsertsById.isEmpty() || !deleteIds.isEmpty()) {
                JSONArray currentAlarms = readJsonArray(ALARMS_KEY);
                JSONArray updated = new JSONArray();
                Set<Long> handledUpserts = new LinkedHashSet<>();
                for (int i = 0; i < currentAlarms.length(); i++) {
                    try {
                        JSONObject json = currentAlarms.getJSONObject(i);
                        long id = json.optLong("id", Long.MIN_VALUE);
                        if (deleteIds.contains(id)) {
                            alarmsChanged = true;
                            continue;
                        }
                        StoredAlarm replacement = upsertsById.get(id);
                        if (replacement != null) {
                            if (handledUpserts.add(id)) {
                                updated.put(encodeAlarm(replacement, json));
                            }
                            alarmsChanged = true;
                        } else {
                            updated.put(json);
                        }
                    } catch (JSONException exception) {
                        throw invalidStoredJson(ALARMS_KEY, exception);
                    }
                }
                for (StoredAlarm alarm : upsertsById.values()) {
                    if (!handledUpserts.contains(alarm.id)) {
                        updated.put(encodeAlarm(alarm, null));
                        alarmsChanged = true;
                    }
                }
                alarmsJson = updated;
            }

            if (outcomesChanged || alarmsChanged) {
                SharedPreferences.Editor editor = preferences.edit();
                if (outcomesChanged) {
                    editor.putString(MISSED_OUTCOMES_KEY, outcomesJson.toString());
                }
                if (alarmsChanged) {
                    editor.putString(ALARMS_KEY, alarmsJson.toString());
                }
                if (!editor.commit()) {
                    throw new IllegalStateException(
                            "Unable to durably write SharedPreferences batch");
                }
            }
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

    private AlarmDocument readAlarmDocument() {
        JSONArray json = readJsonArray(ALARMS_KEY);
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

    private void persistUpgradeIfNeeded(AlarmDocument document) {
        if (document.upgraded) {
            commitJson(ALARMS_KEY, document.json);
        }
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
                anchorDate).withSnoozeCount(
                        json.optInt("snooze_count", json.optInt("snoozeCount", 0)));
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

    public static SnoozePolicy snoozePolicy(Context context, StoredAlarm alarm) {
        SharedPreferences prefs = DirectBootStorage.alarmPreferences(context);
        try {
            JSONObject source = alarm == null || alarm.sourceJson.isEmpty()
                    ? new JSONObject() : new JSONObject(alarm.sourceJson);
            return snoozePolicy(prefs, source, alarm == null ? 0 : alarm.snoozeCount);
        } catch (JSONException invalid) {
            return snoozePolicy(prefs, new JSONObject(), 0);
        }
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

    private static JSONArray upsertAlarm(JSONArray current, StoredAlarm alarm) {
        JSONArray updated = new JSONArray();
        boolean replaced = false;
        for (int i = 0; i < current.length(); i++) {
            try {
                JSONObject json = current.getJSONObject(i);
                if (json.optLong("id", Long.MIN_VALUE) == alarm.id) {
                    if (!replaced) {
                        updated.put(encodeAlarm(alarm, json));
                        replaced = true;
                    }
                } else {
                    updated.put(json);
                }
            } catch (JSONException exception) {
                throw invalidStoredJson(ALARMS_KEY, exception);
            }
        }
        if (!replaced) {
            updated.put(encodeAlarm(alarm, null));
        }
        return updated;
    }

    private static JSONArray replaceAlarmAt(
            JSONArray current, int replacementIndex, JSONObject replacement) {
        JSONArray updated = new JSONArray();
        for (int i = 0; i < current.length(); i++) {
            try {
                updated.put(i == replacementIndex ? replacement : current.getJSONObject(i));
            } catch (JSONException exception) {
                throw invalidStoredJson(ALARMS_KEY, exception);
            }
        }
        return updated;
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

    private static RemovalResult removeAlarm(JSONArray current, long alarmId) {
        JSONArray retained = new JSONArray();
        boolean removed = false;
        for (int i = 0; i < current.length(); i++) {
            try {
                JSONObject json = current.getJSONObject(i);
                if (json.optLong("id", Long.MIN_VALUE) == alarmId) {
                    removed = true;
                } else {
                    retained.put(json);
                }
            } catch (JSONException exception) {
                throw invalidStoredJson(ALARMS_KEY, exception);
            }
        }
        return new RemovalResult(retained, removed);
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

    private static final class RemovalResult {
        final JSONArray alarms;
        final boolean removed;

        RemovalResult(JSONArray alarms, boolean removed) {
            this.alarms = alarms;
            this.removed = removed;
        }
    }
}
