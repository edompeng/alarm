package com.edom.alarm.core.scheduler;

import com.edom.alarm.core.challenge.MathChallenge;
import com.edom.alarm.core.challenge.RingingKeyPolicy;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.BackupDocument;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.BackupFormatException;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.BackupSettings;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.ImportMode;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.NapPreset;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedState;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReason;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReport;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.Registration;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.RegistrationMode;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public final class AlarmBackupCodecTest {
    public static void main(String[] args) {
        System.exit(AlarmDeliveryTestSupport.runSuite(
                "AlarmBackupCodecTest", AlarmBackupCodecTest::run));
    }

    private static void run() throws Exception {
        roundTripExportAndImport();
        roundTripTargetDateAndIntervalAlarmsAndVerifyRestoredNextTrigger();
        legacyBackupWithoutRecurrenceFieldsRemainsCompatible();
        invalidVolumeAndMathSettingsFallBackToDefaults();
        stripsTransientDeliveryFieldsOnExportAndImport();
        mergeAndReplaceModesWithRingtoneFallback();
        mergePreservesAndDeduplicatesTargetDateAndIntervalFields();
        rejectsMalformedAndUnsupportedInputs();
        restoredSanitizedAlarmsReconcileWithoutMissedOutcomes();
    }

    private static BackupSettings sampleSettings() {
        List<NapPreset> presets = Arrays.asList(
                new NapPreset(10, AlarmBackupCodec.UNIT_MINUTES),
                new NapPreset(25, AlarmBackupCodec.UNIT_MINUTES),
                new NapPreset(2, AlarmBackupCodec.UNIT_HOURS),
                new NapPreset(90, AlarmBackupCodec.UNIT_MINUTES));
        return new BackupSettings(
                AlarmBackupCodec.LANG_ZH,
                false,
                45,
                15,
                5,
                false,
                RingingKeyPolicy.VOLUME_ACTION_DISMISS,
                true,
                MathChallenge.DIFFICULTY_MEDIUM,
                false,
                "https://example.com/holidays.json",
                presets);
    }

    private static StoredAlarm alarmWithTransientState(long id, int hour, int minute, String label) {
        Set<String> skips = new LinkedHashSet<>(Arrays.asList("2026-05-01", "2026-10-01"));
        return new StoredAlarm(
                id,
                hour,
                minute,
                true,
                2,
                0,
                label,
                false,
                "content://media/internal/audio/media/42",
                "Argon",
                false,
                skips,
                1_700_000_000_000L,
                7L,
                id + ":7:1700000000000",
                id + ":7:1700000000000",
                MissedState.MISSED_RECURRING,
                "{\"snooze_count\":2,\"extra\":true}").withSnoozeCount(2);
    }

    private static void roundTripExportAndImport() throws Exception {
        StoredAlarm alarm = alarmWithTransientState(101L, 7, 30, "起床 \"Work\" \\ \nMorning");
        BackupDocument original = new BackupDocument(
                AlarmBackupCodec.SCHEMA_VERSION,
                1_750_000_000_000L,
                sampleSettings(),
                Collections.singletonList(alarm));

        String json = AlarmBackupCodec.encode(original);
        BackupDocument decoded = AlarmBackupCodec.decode(json);

        AlarmDeliveryTestSupport.assertEquals(
                AlarmBackupCodec.SCHEMA_VERSION, decoded.schemaVersion, "schema version");
        AlarmDeliveryTestSupport.assertEquals(1_750_000_000_000L, decoded.exportedAtMs, "exportedAtMs");
        AlarmDeliveryTestSupport.assertEquals(AlarmBackupCodec.LANG_ZH, decoded.settings.language, "language");
        AlarmDeliveryTestSupport.assertFalse(decoded.settings.advanceNotificationEnabled, "adv enabled");
        AlarmDeliveryTestSupport.assertEquals(45, decoded.settings.advanceNotificationMinutes, "adv mins");
        AlarmDeliveryTestSupport.assertEquals(15, decoded.settings.snoozeIntervalMinutes, "snooze mins");
        AlarmDeliveryTestSupport.assertEquals(5, decoded.settings.snoozeMaxCount, "snooze max");
        AlarmDeliveryTestSupport.assertFalse(decoded.settings.powerButtonDismissEnabled, "power dismiss");
        AlarmDeliveryTestSupport.assertEquals(
                RingingKeyPolicy.VOLUME_ACTION_DISMISS,
                decoded.settings.volumeKeyAction,
                "volumeKeyAction round-trip");
        AlarmDeliveryTestSupport.assertTrue(
                decoded.settings.mathChallengeEnabled, "mathChallengeEnabled round-trip");
        AlarmDeliveryTestSupport.assertEquals(
                MathChallenge.DIFFICULTY_MEDIUM,
                decoded.settings.mathChallengeDifficulty,
                "mathChallengeDifficulty round-trip");
        AlarmDeliveryTestSupport.assertFalse(decoded.settings.deleteExpiredAlarmsEnabled, "delete expired");
        AlarmDeliveryTestSupport.assertEquals(
                "https://example.com/holidays.json", decoded.settings.holidaySyncUrl, "holiday url");
        AlarmDeliveryTestSupport.assertEquals(4, decoded.settings.quickNapPresets.size(), "nap preset count");
        AlarmDeliveryTestSupport.assertEquals(2, decoded.settings.quickNapPresets.get(2).value, "nap slot 3 val");
        AlarmDeliveryTestSupport.assertEquals(
                AlarmBackupCodec.UNIT_HOURS, decoded.settings.quickNapPresets.get(2).unit, "nap slot 3 unit");

        AlarmDeliveryTestSupport.assertEquals(1, decoded.alarms.size(), "alarm count");
        StoredAlarm restored = decoded.alarms.get(0);
        AlarmDeliveryTestSupport.assertEquals(101L, restored.id, "alarm id");
        AlarmDeliveryTestSupport.assertEquals(7, restored.hour, "hour");
        AlarmDeliveryTestSupport.assertEquals(30, restored.minute, "minute");
        AlarmDeliveryTestSupport.assertEquals("起床 \"Work\" \\ \nMorning", restored.label, "escaped label");
        AlarmDeliveryTestSupport.assertEquals(2, restored.repeatMode, "repeatMode");
        AlarmDeliveryTestSupport.assertEquals(
                "content://media/internal/audio/media/42", restored.ringtoneUri, "ringtoneUri");
        AlarmDeliveryTestSupport.assertEquals("Argon", restored.ringtoneTitle, "ringtoneTitle");
        AlarmDeliveryTestSupport.assertFalse(restored.vibrateEnabled, "vibrate");
        AlarmDeliveryTestSupport.assertEquals(2, restored.skippedDates.size(), "skippedDates size");
        AlarmDeliveryTestSupport.assertTrue(restored.skippedDates.contains("2026-05-01"), "skipped date 1");

        // Also verify round-trip for volumeKeyAction="none" and Easy difficulty.
        BackupSettings noneEasySettings = new BackupSettings(
                AlarmBackupCodec.LANG_EN,
                true,
                30,
                10,
                3,
                true,
                RingingKeyPolicy.VOLUME_ACTION_NONE,
                false,
                MathChallenge.DIFFICULTY_EASY,
                true,
                "",
                AlarmBackupCodec.defaultNapPresets());
        BackupDocument noneEasyDecoded = AlarmBackupCodec.decode(AlarmBackupCodec.encode(
                new BackupDocument(
                        AlarmBackupCodec.SCHEMA_VERSION,
                        1_750_000_000_001L,
                        noneEasySettings,
                        Collections.emptyList())));
        AlarmDeliveryTestSupport.assertEquals(
                RingingKeyPolicy.VOLUME_ACTION_NONE,
                noneEasyDecoded.settings.volumeKeyAction,
                "volumeKeyAction none round-trip");
        AlarmDeliveryTestSupport.assertFalse(
                noneEasyDecoded.settings.mathChallengeEnabled, "mathChallengeEnabled false round-trip");
        AlarmDeliveryTestSupport.assertEquals(
                MathChallenge.DIFFICULTY_EASY,
                noneEasyDecoded.settings.mathChallengeDifficulty,
                "mathChallengeDifficulty easy round-trip");
    }

    private static void stripsTransientDeliveryFieldsOnExportAndImport() throws Exception {
        StoredAlarm dirty = alarmWithTransientState(202L, 6, 15, "Early");
        String encoded = AlarmBackupCodec.encode(new BackupDocument(
                AlarmBackupCodec.SCHEMA_VERSION,
                1000L,
                sampleSettings(),
                Collections.singletonList(dirty)));

        AlarmDeliveryTestSupport.assertFalse(
                encoded.contains("next_trigger_at_ms"), "export omits next_trigger_at_ms");
        AlarmDeliveryTestSupport.assertFalse(
                encoded.contains("occurrence_id"), "export omits occurrence_id");
        AlarmDeliveryTestSupport.assertFalse(
                encoded.contains("last_claimed_occurrence_id"), "export omits last_claimed_occurrence_id");
        AlarmDeliveryTestSupport.assertFalse(
                encoded.contains("snooze_count"), "export omits snooze_count");
        AlarmDeliveryTestSupport.assertFalse(
                encoded.contains("missed_alarm_outcomes"), "export omits missed_alarm_outcomes");

        // Even if a hand-crafted import JSON injects transient fields, decode must strip them.
        String injected = "{\n"
                + "  \"schemaVersion\": 1,\n"
                + "  \"app\": \"com.edom.alarm\",\n"
                + "  \"settings\": {},\n"
                + "  \"missed_alarm_outcomes\": [{\"outcome_id\": \"stale\"}],\n"
                + "  \"alarms\": [{\n"
                + "    \"id\": 202,\n"
                + "    \"hour\": 6,\n"
                + "    \"minute\": 15,\n"
                + "    \"isEnabled\": true,\n"
                + "    \"repeatMode\": 0,\n"
                + "    \"next_trigger_at_ms\": 123456789,\n"
                + "    \"occurrence_id\": \"202:1:123456789\",\n"
                + "    \"last_claimed_occurrence_id\": \"202:1:123456789\",\n"
                + "    \"snooze_count\": 3,\n"
                + "    \"missed_state\": \"MISSED_ONCE\"\n"
                + "  }]\n"
                + "}";
        BackupDocument decoded = AlarmBackupCodec.decode(injected);
        StoredAlarm clean = decoded.alarms.get(0);
        AlarmDeliveryTestSupport.assertEquals(0L, clean.nextTriggerAtMs, "nextTriggerAtMs reset");
        AlarmDeliveryTestSupport.assertEquals(0L, clean.occurrenceGeneration, "generation reset");
        AlarmDeliveryTestSupport.assertEquals("", clean.occurrenceId, "occurrenceId reset");
        AlarmDeliveryTestSupport.assertEquals("", clean.lastClaimedOccurrenceId, "claimed reset");
        AlarmDeliveryTestSupport.assertEquals(0, clean.snoozeCount, "snoozeCount reset");
        AlarmDeliveryTestSupport.assertEquals(MissedState.NONE, clean.missedState, "missedState reset");
    }

    private static void mergeAndReplaceModesWithRingtoneFallback() {
        StoredAlarm existing1 = AlarmBackupCodec.sanitizeAlarm(
                alarmWithTransientState(10L, 7, 0, "Existing Morning"));
        StoredAlarm importedSame = AlarmBackupCodec.sanitizeAlarm(
                alarmWithTransientState(10L, 7, 0, "Existing Morning"));
        StoredAlarm importedCollision = AlarmBackupCodec.sanitizeAlarm(
                alarmWithTransientState(10L, 8, 30, "Different Schedule Same ID"));
        StoredAlarm importedUnavailableTone = new StoredAlarm(
                20L, 9, 0, true, 1, 0x1F, "Meeting", false,
                "content://media/missing/999", "Missing Tone", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "");

        List<StoredAlarm> merged = AlarmBackupCodec.mergeAlarms(
                Collections.singletonList(existing1),
                Arrays.asList(importedSame, importedCollision, importedUnavailableTone),
                ImportMode.MERGE,
                uri -> "content://media/internal/audio/media/42".equals(uri),
                "Default Alarm Sound");

        AlarmDeliveryTestSupport.assertEquals(3, merged.size(), "merge keeps existing, skips duplicate, adds 2");
        AlarmDeliveryTestSupport.assertEquals(10L, merged.get(0).id, "existing ID preserved");
        AlarmDeliveryTestSupport.assertTrue(merged.get(1).id != 10L, "colliding ID remapped");
        AlarmDeliveryTestSupport.assertEquals("Different Schedule Same ID", merged.get(1).label, "colliding label");
        AlarmDeliveryTestSupport.assertEquals(
                "content://media/internal/audio/media/42", merged.get(1).ringtoneUri, "available ringtone kept");
        AlarmDeliveryTestSupport.assertEquals(null, merged.get(2).ringtoneUri, "unavailable ringtone falls back");
        AlarmDeliveryTestSupport.assertEquals(
                "Default Alarm Sound", merged.get(2).ringtoneTitle, "fallback ringtone title");

        List<StoredAlarm> replaced = AlarmBackupCodec.mergeAlarms(
                Collections.singletonList(existing1),
                Collections.singletonList(importedUnavailableTone),
                ImportMode.REPLACE,
                uri -> false,
                "Default Alarm Sound");
        AlarmDeliveryTestSupport.assertEquals(1, replaced.size(), "replace discards previous alarms");
        AlarmDeliveryTestSupport.assertEquals(20L, replaced.get(0).id, "replaced alarm id");
        AlarmDeliveryTestSupport.assertEquals(null, replaced.get(0).ringtoneUri, "replaced ringtone fallback");
    }

    private static void rejectsMalformedAndUnsupportedInputs() {
        assertDecodeFails("", BackupFormatException.Reason.MALFORMED_JSON, "empty");
        assertDecodeFails("{not json", BackupFormatException.Reason.MALFORMED_JSON, "syntax error");
        assertDecodeFails("[]", BackupFormatException.Reason.INVALID_SCHEMA, "array root");
        assertDecodeFails(
                "{\"schemaVersion\": 99, \"settings\": {}, \"alarms\": []}",
                BackupFormatException.Reason.UNSUPPORTED_VERSION,
                "unsupported schemaVersion");
        assertDecodeFails(
                "{\"schemaVersion\": 1, \"app\": \"com.other.app\", \"settings\": {}, \"alarms\": []}",
                BackupFormatException.Reason.INVALID_SCHEMA,
                "wrong app id");
        assertDecodeFails(
                "{\"schemaVersion\": 1, \"settings\": {}, \"alarms\": [{\"hour\": 25, \"minute\": 0}]}",
                BackupFormatException.Reason.INVALID_SCHEMA,
                "invalid hour");
        assertDecodeFails(
                "{\"schemaVersion\": 1, \"settings\": {\"holidaySyncUrl\": \"http://insecure.example/a.json\"}, \"alarms\": []}",
                BackupFormatException.Reason.INVALID_SCHEMA,
                "insecure holiday url");
        assertDecodeFails(
                "{\"schemaVersion\": 1, \"settings\": {\"language\": \"fr\"}, \"alarms\": []}",
                BackupFormatException.Reason.INVALID_SCHEMA,
                "invalid language");
        assertDecodeFails(
                "{\"schemaVersion\": 1, \"settings\": {\"quickNapPresets\": [{\"value\": 15, \"unit\": \"MINUTES\"}]}, \"alarms\": []}",
                BackupFormatException.Reason.INVALID_SCHEMA,
                "wrong quickNapPresets length");
        assertDecodeFails(
                "{\"schemaVersion\": 1, \"settings\": {}, \"alarms\": [{\"hour\": 8, \"minute\": 0, \"skippedDates\": [\"2026-02-30\"]}]}",
                BackupFormatException.Reason.INVALID_SCHEMA,
                "invalid skipped date");
        assertDecodeFails(
                "{\"schemaVersion\": 1, \"settings\": {}, \"alarms\": [{\"hour\": 8, \"minute\": 0, \"repeatMode\": 0, \"targetDate\": \"2026-02-30\"}]}",
                BackupFormatException.Reason.INVALID_SCHEMA,
                "invalid targetDate calendar date");
        assertDecodeFails(
                "{\"schemaVersion\": 1, \"settings\": {}, \"alarms\": [{\"hour\": 8, \"minute\": 0, \"repeatMode\": 0, \"targetDate\": \"not-a-date\"}]}",
                BackupFormatException.Reason.INVALID_SCHEMA,
                "malformed targetDate");
        assertDecodeFails(
                "{\"schemaVersion\": 1, \"settings\": {}, \"alarms\": [{\"hour\": 8, \"minute\": 0, \"repeatMode\": 4, \"intervalDays\": 1, \"anchorDate\": \"2026-06-01\"}]}",
                BackupFormatException.Reason.INVALID_SCHEMA,
                "intervalDays below minimum");
        assertDecodeFails(
                "{\"schemaVersion\": 1, \"settings\": {}, \"alarms\": [{\"hour\": 8, \"minute\": 0, \"repeatMode\": 4, \"intervalDays\": 366, \"anchorDate\": \"2026-06-01\"}]}",
                BackupFormatException.Reason.INVALID_SCHEMA,
                "intervalDays above maximum");
        assertDecodeFails(
                "{\"schemaVersion\": 1, \"settings\": {}, \"alarms\": [{\"hour\": 8, \"minute\": 0, \"repeatMode\": 4, \"anchorDate\": \"2026-06-01\"}]}",
                BackupFormatException.Reason.INVALID_SCHEMA,
                "missing intervalDays for custom interval alarm");
        assertDecodeFails(
                "{\"schemaVersion\": 1, \"settings\": {}, \"alarms\": [{\"hour\": 8, \"minute\": 0, \"repeatMode\": 4, \"intervalDays\": 3}]}",
                BackupFormatException.Reason.INVALID_SCHEMA,
                "missing anchorDate for custom interval alarm");
        assertDecodeFails(
                "{\"schemaVersion\": 1, \"settings\": {}, \"alarms\": [{\"hour\": 8, \"minute\": 0, \"repeatMode\": 4, \"intervalDays\": 3, \"anchorDate\": \"2026-02-30\"}]}",
                BackupFormatException.Reason.INVALID_SCHEMA,
                "invalid anchorDate calendar date");
        assertDecodeFails(
                "{\"schemaVersion\": 1, \"settings\": {}, \"alarms\": [{\"hour\": 8, \"minute\": 0, \"repeatMode\": 5}]}",
                BackupFormatException.Reason.INVALID_SCHEMA,
                "repeatMode out of range");
    }

    private static void roundTripTargetDateAndIntervalAlarmsAndVerifyRestoredNextTrigger()
            throws Exception {
        StoredAlarm targetDateAlarm = new StoredAlarm(
                401L,
                9,
                30,
                true,
                AlarmDeliveryModels.REPEAT_ONCE,
                0,
                "Flight",
                false,
                "content://media/internal/audio/media/42",
                "Argon",
                true,
                Collections.emptySet(),
                1_700_000_000_000L,
                3L,
                "401:3:1700000000000",
                "401:3:1700000000000",
                MissedState.MISSED_ONCE,
                "{\"stale\":true}",
                "2026-08-15",
                0,
                "").withSnoozeCount(1);

        StoredAlarm intervalAlarm = new StoredAlarm(
                402L,
                7,
                45,
                true,
                AlarmDeliveryModels.REPEAT_CUSTOM_INTERVAL,
                0,
                "Medication",
                false,
                "content://media/internal/audio/media/42",
                "Argon",
                true,
                Collections.emptySet(),
                1_700_000_000_000L,
                5L,
                "402:5:1700000000000",
                "402:5:1700000000000",
                MissedState.MISSED_RECURRING,
                "{\"stale\":true}",
                "",
                3,
                "2026-06-01").withSnoozeCount(2);

        StoredAlarm restDaysAlarm = new StoredAlarm(
                403L,
                10,
                0,
                true,
                AlarmDeliveryModels.REPEAT_STATUTORY_REST_DAYS,
                0,
                "Sleep In",
                false,
                null,
                "Default Alarm Sound",
                true,
                Collections.emptySet(),
                0L,
                0L,
                "",
                "",
                MissedState.NONE,
                "",
                "",
                0,
                "");

        BackupDocument original = new BackupDocument(
                AlarmBackupCodec.SCHEMA_VERSION,
                1_750_000_000_000L,
                sampleSettings(),
                Arrays.asList(targetDateAlarm, intervalAlarm, restDaysAlarm));

        String json = AlarmBackupCodec.encode(original);
        BackupDocument decoded = AlarmBackupCodec.decode(json);

        AlarmDeliveryTestSupport.assertEquals(3, decoded.alarms.size(), "decoded alarm count");
        StoredAlarm restoredTarget = decoded.alarms.get(0);
        StoredAlarm restoredInterval = decoded.alarms.get(1);
        StoredAlarm restoredRestDays = decoded.alarms.get(2);

        AlarmDeliveryTestSupport.assertEquals("2026-08-15", restoredTarget.targetDate, "targetDate preserved");
        AlarmDeliveryTestSupport.assertEquals(0, restoredTarget.intervalDays, "targetDate intervalDays");
        AlarmDeliveryTestSupport.assertEquals("", restoredTarget.anchorDate, "targetDate anchorDate");
        AlarmDeliveryTestSupport.assertEquals(0L, restoredTarget.nextTriggerAtMs, "targetDate runtime cleared");
        AlarmDeliveryTestSupport.assertEquals(0, restoredTarget.snoozeCount, "targetDate snooze cleared");

        AlarmDeliveryTestSupport.assertEquals(
                AlarmDeliveryModels.REPEAT_CUSTOM_INTERVAL, restoredInterval.repeatMode, "interval repeatMode");
        AlarmDeliveryTestSupport.assertEquals("", restoredInterval.targetDate, "interval targetDate");
        AlarmDeliveryTestSupport.assertEquals(3, restoredInterval.intervalDays, "intervalDays preserved");
        AlarmDeliveryTestSupport.assertEquals("2026-06-01", restoredInterval.anchorDate, "anchorDate preserved");
        AlarmDeliveryTestSupport.assertEquals(0L, restoredInterval.nextTriggerAtMs, "interval runtime cleared");
        AlarmDeliveryTestSupport.assertEquals(0, restoredInterval.snoozeCount, "interval snooze cleared");

        AlarmDeliveryTestSupport.assertEquals(
                AlarmDeliveryModels.REPEAT_STATUTORY_REST_DAYS, restoredRestDays.repeatMode, "rest days mode");

        // Reconcile restored alarms on 2026-06-02T08:00:00Z (UTC) and verify exact next trigger times.
        List<StoredAlarm> stored = new ArrayList<>(Arrays.asList(restoredTarget, restoredInterval));
        List<AlarmDeliveryModels.MissedAlarmOutcome> missed = new ArrayList<>();
        AlarmScheduleStore fakeStore = new AlarmScheduleStore() {
            @Override public List<StoredAlarm> loadAll() { return new ArrayList<>(stored); }
            @Override public StoredAlarm findById(long id) {
                for (StoredAlarm a : stored) if (a.id == id) return a;
                return null;
            }
            @Override public void save(StoredAlarm alarm) {
                stored.removeIf(a -> a.id == alarm.id);
                stored.add(alarm);
            }
            @Override public void delete(long id) { stored.removeIf(a -> a.id == id); }
            @Override public AlarmDeliveryModels.ClaimResult claimOccurrence(
                    long id, String occ, long trigger, String date) {
                return AlarmDeliveryModels.ClaimResult.INVALID;
            }
            @Override public void applyMissedTransition(
                    AlarmDeliveryModels.MissedAlarmOutcome outcome, StoredAlarm updated, boolean del) {
                missed.add(outcome);
            }
            @Override public List<AlarmDeliveryModels.MissedAlarmOutcome> loadPendingMissedOutcomes() {
                return new ArrayList<>(missed);
            }
            @Override public void acknowledgeMissedOutcome(String id) {}
        };
        AlarmRegistrationGateway fakeGateway = new AlarmRegistrationGateway() {
            @Override public Registration schedule(StoredAlarm alarm) {
                return new Registration(alarm.id, alarm.occurrenceId, alarm.nextTriggerAtMs,
                        RegistrationMode.EXACT_ALARM_CLOCK, 1, "act", "uri", "");
            }
            @Override public void cancel(long alarmId) {}
            @Override public void scheduleAdvanceNotification(StoredAlarm alarm, long triggerAtMs) {}
            @Override public void cancelAdvanceNotification(long alarmId) {}
        };

        long nowMs = Instant.parse("2026-06-02T08:00:00Z").toEpochMilli();
        AlarmScheduleReconciler reconciler = new AlarmScheduleReconciler(
                fakeStore,
                new DefaultNextOccurrenceCalculator(date -> true),
                fakeGateway,
                () -> nowMs,
                () -> ZoneId.of("UTC"));

        ReconcileReport report = reconciler.reconcile(ReconcileReason.BACKUP_RESTORED);
        AlarmDeliveryTestSupport.assertTrue(report.completed, "reconcile completed");
        AlarmDeliveryTestSupport.assertEquals(0, missed.size(), "no missed outcomes");

        long expectedTargetTrigger = Instant.parse("2026-08-15T09:30:00Z").toEpochMilli();
        AlarmDeliveryTestSupport.assertEquals(
                expectedTargetTrigger,
                fakeStore.findById(401L).nextTriggerAtMs,
                "targetDate alarm must ring on 2026-08-15, not early");

        long expectedIntervalTrigger = Instant.parse("2026-06-04T07:45:00Z").toEpochMilli();
        AlarmDeliveryTestSupport.assertEquals(
                expectedIntervalTrigger,
                fakeStore.findById(402L).nextTriggerAtMs,
                "interval alarm must compute next occurrence from anchorDate + intervalDays");
    }

    private static void legacyBackupWithoutRecurrenceFieldsRemainsCompatible() throws Exception {
        String legacyJson = "{\n"
                + "  \"schemaVersion\": 1,\n"
                + "  \"app\": \"com.edom.alarm\",\n"
                + "  \"exportedAtMs\": 1700000000000,\n"
                + "  \"settings\": {},\n"
                + "  \"alarms\": [{\n"
                + "    \"id\": 1,\n"
                + "    \"hour\": 7,\n"
                + "    \"minute\": 0,\n"
                + "    \"isEnabled\": true,\n"
                + "    \"repeatMode\": 0,\n"
                + "    \"daysBitmask\": 0,\n"
                + "    \"label\": \"Legacy Once\",\n"
                + "    \"isQuickNap\": false,\n"
                + "    \"ringtoneUri\": \"\",\n"
                + "    \"ringtoneTitle\": \"Default Alarm Sound\",\n"
                + "    \"vibrateEnabled\": true,\n"
                + "    \"skippedDates\": []\n"
                + "  }]\n"
                + "}";
        BackupDocument decoded = AlarmBackupCodec.decode(legacyJson);
        AlarmDeliveryTestSupport.assertEquals(1, decoded.alarms.size(), "legacy alarm decoded");
        StoredAlarm alarm = decoded.alarms.get(0);
        AlarmDeliveryTestSupport.assertEquals("", alarm.targetDate, "legacy targetDate defaults empty");
        AlarmDeliveryTestSupport.assertEquals(0, alarm.intervalDays, "legacy intervalDays defaults 0");
        AlarmDeliveryTestSupport.assertEquals("", alarm.anchorDate, "legacy anchorDate defaults empty");
        AlarmDeliveryTestSupport.assertEquals(
                RingingKeyPolicy.DEFAULT_VOLUME_ACTION,
                decoded.settings.volumeKeyAction,
                "legacy backup defaults volumeKeyAction to snooze");
        AlarmDeliveryTestSupport.assertEquals(
                MathChallenge.DEFAULT_ENABLED,
                decoded.settings.mathChallengeEnabled,
                "legacy backup defaults mathChallengeEnabled to false");
        AlarmDeliveryTestSupport.assertEquals(
                MathChallenge.DEFAULT_DIFFICULTY,
                decoded.settings.mathChallengeDifficulty,
                "legacy backup defaults mathChallengeDifficulty to easy");
    }

    private static void invalidVolumeAndMathSettingsFallBackToDefaults() throws Exception {
        String invalidValuesJson = "{\n"
                + "  \"schemaVersion\": 1,\n"
                + "  \"app\": \"com.edom.alarm\",\n"
                + "  \"settings\": {\n"
                + "    \"volumeKeyAction\": \"mute_everything\",\n"
                + "    \"mathChallengeEnabled\": \"yes\",\n"
                + "    \"mathChallengeDifficulty\": 99\n"
                + "  },\n"
                + "  \"alarms\": []\n"
                + "}";
        BackupDocument decodedInvalid = AlarmBackupCodec.decode(invalidValuesJson);
        AlarmDeliveryTestSupport.assertEquals(
                RingingKeyPolicy.DEFAULT_VOLUME_ACTION,
                decodedInvalid.settings.volumeKeyAction,
                "unknown volumeKeyAction falls back to snooze");
        AlarmDeliveryTestSupport.assertEquals(
                MathChallenge.DEFAULT_ENABLED,
                decodedInvalid.settings.mathChallengeEnabled,
                "non-boolean mathChallengeEnabled falls back to false");
        AlarmDeliveryTestSupport.assertEquals(
                MathChallenge.DEFAULT_DIFFICULTY,
                decodedInvalid.settings.mathChallengeDifficulty,
                "out-of-range mathChallengeDifficulty falls back to easy");

        String wrongTypesAndNullsJson = "{\n"
                + "  \"schemaVersion\": 1,\n"
                + "  \"app\": \"com.edom.alarm\",\n"
                + "  \"settings\": {\n"
                + "    \"volumeKeyAction\": 123,\n"
                + "    \"mathChallengeEnabled\": null,\n"
                + "    \"mathChallengeDifficulty\": \"hard\"\n"
                + "  },\n"
                + "  \"alarms\": []\n"
                + "}";
        BackupDocument decodedWrongTypes = AlarmBackupCodec.decode(wrongTypesAndNullsJson);
        AlarmDeliveryTestSupport.assertEquals(
                RingingKeyPolicy.DEFAULT_VOLUME_ACTION,
                decodedWrongTypes.settings.volumeKeyAction,
                "non-string volumeKeyAction falls back to snooze");
        AlarmDeliveryTestSupport.assertEquals(
                MathChallenge.DEFAULT_ENABLED,
                decodedWrongTypes.settings.mathChallengeEnabled,
                "null mathChallengeEnabled falls back to false");
        AlarmDeliveryTestSupport.assertEquals(
                MathChallenge.DEFAULT_DIFFICULTY,
                decodedWrongTypes.settings.mathChallengeDifficulty,
                "non-integer mathChallengeDifficulty falls back to easy");

        String negativeDifficultyJson = "{\n"
                + "  \"schemaVersion\": 1,\n"
                + "  \"app\": \"com.edom.alarm\",\n"
                + "  \"settings\": {\n"
                + "    \"volumeKeyAction\": null,\n"
                + "    \"mathChallengeEnabled\": true,\n"
                + "    \"mathChallengeDifficulty\": -2\n"
                + "  },\n"
                + "  \"alarms\": []\n"
                + "}";
        BackupDocument decodedNegative = AlarmBackupCodec.decode(negativeDifficultyJson);
        AlarmDeliveryTestSupport.assertEquals(
                RingingKeyPolicy.DEFAULT_VOLUME_ACTION,
                decodedNegative.settings.volumeKeyAction,
                "null volumeKeyAction falls back to snooze");
        AlarmDeliveryTestSupport.assertTrue(
                decodedNegative.settings.mathChallengeEnabled,
                "valid true mathChallengeEnabled preserved alongside fallback fields");
        AlarmDeliveryTestSupport.assertEquals(
                MathChallenge.DEFAULT_DIFFICULTY,
                decodedNegative.settings.mathChallengeDifficulty,
                "negative mathChallengeDifficulty falls back to easy");

        BackupSettings normalizedDirect = new BackupSettings(
                AlarmBackupCodec.LANG_SYSTEM,
                true,
                30,
                10,
                3,
                false,
                "bogus",
                true,
                0,
                true,
                "",
                AlarmBackupCodec.defaultNapPresets());
        AlarmDeliveryTestSupport.assertEquals(
                RingingKeyPolicy.DEFAULT_VOLUME_ACTION,
                normalizedDirect.volumeKeyAction,
                "BackupSettings constructor normalizes invalid volumeKeyAction");
        AlarmDeliveryTestSupport.assertEquals(
                MathChallenge.DEFAULT_DIFFICULTY,
                normalizedDirect.mathChallengeDifficulty,
                "BackupSettings constructor normalizes invalid mathChallengeDifficulty");
    }

    private static void mergePreservesAndDeduplicatesTargetDateAndIntervalFields() {
        StoredAlarm existingTarget = new StoredAlarm(
                50L, 9, 0, true, AlarmDeliveryModels.REPEAT_ONCE, 0, "Dentist", false,
                "content://media/valid/1", "Valid Tone", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "",
                "2026-08-10", 0, "");
        StoredAlarm duplicateTarget = AlarmBackupCodec.sanitizeAlarm(existingTarget);
        StoredAlarm differentTargetSameIdMissingTone = new StoredAlarm(
                50L, 9, 0, true, AlarmDeliveryModels.REPEAT_ONCE, 0, "Dentist", false,
                "content://media/missing/99", "Missing Tone", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "",
                "2026-08-20", 0, "");

        StoredAlarm existingInterval = new StoredAlarm(
                60L, 7, 30, true, AlarmDeliveryModels.REPEAT_CUSTOM_INTERVAL, 0, "Shift", false,
                "content://media/valid/1", "Valid Tone", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "",
                "", 3, "2026-06-01");
        StoredAlarm duplicateInterval = AlarmBackupCodec.sanitizeAlarm(existingInterval);
        StoredAlarm differentIntervalSameIdMissingTone = new StoredAlarm(
                60L, 7, 30, true, AlarmDeliveryModels.REPEAT_CUSTOM_INTERVAL, 0, "Shift", false,
                "content://media/missing/100", "Missing Tone", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "",
                "", 4, "2026-06-01");
        StoredAlarm differentAnchorSameId = new StoredAlarm(
                60L, 7, 30, true, AlarmDeliveryModels.REPEAT_CUSTOM_INTERVAL, 0, "Shift", false,
                "content://media/valid/1", "Valid Tone", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "",
                "", 3, "2026-06-02");

        List<StoredAlarm> merged = AlarmBackupCodec.mergeAlarms(
                Arrays.asList(existingTarget, existingInterval),
                Arrays.asList(
                        duplicateTarget,
                        differentTargetSameIdMissingTone,
                        duplicateInterval,
                        differentIntervalSameIdMissingTone,
                        differentAnchorSameId),
                ImportMode.MERGE,
                uri -> "content://media/valid/1".equals(uri),
                "Default Alarm Sound");

        // 2 existing + 3 non-duplicate imported (2 exact duplicates skipped) = 5.
        AlarmDeliveryTestSupport.assertEquals(5, merged.size(), "merge deduplicates exact matches only");

        StoredAlarm remappedTarget = merged.get(2);
        AlarmDeliveryTestSupport.assertTrue(remappedTarget.id != 50L, "targetDate alarm ID remapped");
        AlarmDeliveryTestSupport.assertEquals(null, remappedTarget.ringtoneUri, "targetDate ringtone fell back");
        AlarmDeliveryTestSupport.assertEquals("2026-08-20", remappedTarget.targetDate,
                "targetDate preserved across ringtone fallback and ID remap");

        StoredAlarm remappedInterval = merged.get(3);
        AlarmDeliveryTestSupport.assertTrue(remappedInterval.id != 60L, "interval alarm ID remapped");
        AlarmDeliveryTestSupport.assertEquals(null, remappedInterval.ringtoneUri, "interval ringtone fell back");
        AlarmDeliveryTestSupport.assertEquals(4, remappedInterval.intervalDays,
                "intervalDays preserved across ringtone fallback and ID remap");
        AlarmDeliveryTestSupport.assertEquals("2026-06-01", remappedInterval.anchorDate,
                "anchorDate preserved across ringtone fallback and ID remap");

        StoredAlarm remappedAnchor = merged.get(4);
        AlarmDeliveryTestSupport.assertTrue(remappedAnchor.id != 60L, "different anchorDate not deduplicated");
        AlarmDeliveryTestSupport.assertEquals(3, remappedAnchor.intervalDays, "intervalDays kept");
        AlarmDeliveryTestSupport.assertEquals("2026-06-02", remappedAnchor.anchorDate, "anchorDate kept");
    }

    private static void assertDecodeFails(
            String json, BackupFormatException.Reason expectedReason, String label) {
        try {
            AlarmBackupCodec.decode(json);
            throw new AssertionError("Expected decode to fail for: " + label);
        } catch (BackupFormatException expected) {
            AlarmDeliveryTestSupport.assertEquals(
                    expectedReason, expected.reason, "failure reason for " + label);
        }
    }

    private static void restoredSanitizedAlarmsReconcileWithoutMissedOutcomes() {
        StoredAlarm dirtyPast = alarmWithTransientState(303L, 8, 0, "Restored");
        StoredAlarm clean = AlarmBackupCodec.sanitizeAlarm(dirtyPast);

        List<StoredAlarm> stored = new ArrayList<>();
        stored.add(clean);
        List<AlarmDeliveryModels.MissedAlarmOutcome> missed = new ArrayList<>();

        AlarmScheduleStore fakeStore = new AlarmScheduleStore() {
            @Override public List<StoredAlarm> loadAll() { return new ArrayList<>(stored); }
            @Override public StoredAlarm findById(long id) {
                for (StoredAlarm a : stored) if (a.id == id) return a;
                return null;
            }
            @Override public void save(StoredAlarm alarm) {
                stored.removeIf(a -> a.id == alarm.id);
                stored.add(alarm);
            }
            @Override public void delete(long id) { stored.removeIf(a -> a.id == id); }
            @Override public AlarmDeliveryModels.ClaimResult claimOccurrence(
                    long id, String occ, long trigger, String date) {
                return AlarmDeliveryModels.ClaimResult.INVALID;
            }
            @Override public void applyMissedTransition(
                    AlarmDeliveryModels.MissedAlarmOutcome outcome, StoredAlarm updated, boolean del) {
                missed.add(outcome);
            }
            @Override public List<AlarmDeliveryModels.MissedAlarmOutcome> loadPendingMissedOutcomes() {
                return new ArrayList<>(missed);
            }
            @Override public void acknowledgeMissedOutcome(String id) {}
        };

        List<Long> scheduledIds = new ArrayList<>();
        AlarmRegistrationGateway fakeGateway = new AlarmRegistrationGateway() {
            @Override public Registration schedule(StoredAlarm alarm) {
                scheduledIds.add(alarm.id);
                return new Registration(alarm.id, alarm.occurrenceId, alarm.nextTriggerAtMs,
                        RegistrationMode.EXACT_ALARM_CLOCK, 1, "act", "uri", "");
            }
            @Override public void cancel(long alarmId) {}
            @Override public void scheduleAdvanceNotification(StoredAlarm alarm, long triggerAtMs) {}
            @Override public void cancelAdvanceNotification(long alarmId) {}
        };

        long nowMs = Instant.parse("2026-06-01T07:00:00Z").toEpochMilli();
        AlarmScheduleReconciler reconciler = new AlarmScheduleReconciler(
                fakeStore,
                new DefaultNextOccurrenceCalculator(date -> true),
                fakeGateway,
                () -> nowMs,
                () -> ZoneId.of("UTC"));

        ReconcileReport report = reconciler.reconcile(ReconcileReason.BACKUP_RESTORED);
        AlarmDeliveryTestSupport.assertTrue(report.completed, "reconcile completed");
        AlarmDeliveryTestSupport.assertEquals(0, missed.size(), "no stale missed outcomes recorded");
        AlarmDeliveryTestSupport.assertEquals(1, scheduledIds.size(), "restored alarm scheduled");
        AlarmDeliveryTestSupport.assertEquals(303L, scheduledIds.get(0).longValue(), "scheduled alarm id");
        AlarmDeliveryTestSupport.assertTrue(
                fakeStore.findById(303L).nextTriggerAtMs > nowMs, "scheduled in future");
    }
}
