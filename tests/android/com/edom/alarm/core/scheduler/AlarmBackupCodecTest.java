package com.edom.alarm.core.scheduler;

import com.edom.alarm.core.scheduler.AlarmBackupCodec.BackupDocument;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.BackupFormatException;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.BackupSettings;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.ImportMode;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.MergeResult;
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
        stripsTransientDeliveryFieldsOnExportAndImport();
        excludesQuickNapAlarmsOnExportAndImport();
        mergeAndReplaceModesWithRingtoneFallback();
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
                false,
                "https://example.com/holidays.json",
                presets,
                new LinkedHashSet<>(Arrays.asList("2026-01-01", "2026-10-01")),
                new LinkedHashSet<>(Collections.singletonList("2026-02-14")));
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
        AlarmDeliveryTestSupport.assertFalse(decoded.settings.deleteExpiredAlarmsEnabled, "delete expired");
        AlarmDeliveryTestSupport.assertEquals(
                "https://example.com/holidays.json", decoded.settings.holidaySyncUrl, "holiday url");
        AlarmDeliveryTestSupport.assertEquals(4, decoded.settings.quickNapPresets.size(), "nap preset count");
        AlarmDeliveryTestSupport.assertEquals(2, decoded.settings.quickNapPresets.get(2).value, "nap slot 3 val");
        AlarmDeliveryTestSupport.assertEquals(
                AlarmBackupCodec.UNIT_HOURS, decoded.settings.quickNapPresets.get(2).unit, "nap slot 3 unit");
        AlarmDeliveryTestSupport.assertEquals(
                2, decoded.settings.cachedHolidayDates.size(), "cached holiday count");
        AlarmDeliveryTestSupport.assertTrue(
                decoded.settings.cachedHolidayDates.contains("2026-01-01"), "cached holiday 1");
        AlarmDeliveryTestSupport.assertEquals(
                1, decoded.settings.cachedWorkdayDates.size(), "cached workday count");
        AlarmDeliveryTestSupport.assertTrue(
                decoded.settings.cachedWorkdayDates.contains("2026-02-14"), "cached workday 1");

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

    private static void excludesQuickNapAlarmsOnExportAndImport() throws Exception {
        StoredAlarm regular = alarmWithTransientState(1L, 7, 0, "Workday");
        StoredAlarm quickNap = new StoredAlarm(
                2L, 14, 30, true, 0, 0, "Quick Nap (30m)", true,
                null, "Default Alarm Sound", true,
                Collections.emptySet(), 1_750_000_000_000L, 1L, "2:1:1750000000000", "",
                MissedState.NONE, "");

        BackupDocument document = new BackupDocument(
                AlarmBackupCodec.SCHEMA_VERSION,
                1000L,
                sampleSettings(),
                Arrays.asList(regular, quickNap));
        AlarmDeliveryTestSupport.assertEquals(1, document.alarms.size(), "quick nap excluded from document");
        AlarmDeliveryTestSupport.assertEquals(1L, document.alarms.get(0).id, "regular alarm kept");

        String encoded = AlarmBackupCodec.encode(document);
        AlarmDeliveryTestSupport.assertFalse(
                encoded.contains("Quick Nap (30m)"), "export omits quick-nap timer");

        String importedWithQuickNap = "{\n"
                + "  \"schemaVersion\": 1,\n"
                + "  \"settings\": {},\n"
                + "  \"alarms\": [\n"
                + "    {\"id\": 1, \"hour\": 7, \"minute\": 0, \"isEnabled\": true, \"repeatMode\": 0, \"isQuickNap\": false},\n"
                + "    {\"id\": 2, \"hour\": 14, \"minute\": 30, \"isEnabled\": true, \"repeatMode\": 0, \"isQuickNap\": true}\n"
                + "  ]\n"
                + "}";
        BackupDocument decoded = AlarmBackupCodec.decode(importedWithQuickNap);
        AlarmDeliveryTestSupport.assertEquals(1, decoded.alarms.size(), "quick nap excluded on decode");
        AlarmDeliveryTestSupport.assertEquals(1L, decoded.alarms.get(0).id, "non-nap alarm kept on decode");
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

        MergeResult mergeResult = AlarmBackupCodec.mergeAlarmsWithReport(
                Collections.singletonList(existing1),
                Arrays.asList(importedSame, importedCollision, importedUnavailableTone),
                ImportMode.MERGE,
                uri -> "content://media/internal/audio/media/42".equals(uri),
                "Default Alarm Sound");
        List<StoredAlarm> merged = mergeResult.alarms;

        AlarmDeliveryTestSupport.assertEquals(1, mergeResult.ringtoneFallbackCount, "merge fallback count");
        AlarmDeliveryTestSupport.assertEquals(3, merged.size(), "merge keeps existing, skips duplicate, adds 2");
        AlarmDeliveryTestSupport.assertEquals(10L, merged.get(0).id, "existing ID preserved");
        AlarmDeliveryTestSupport.assertTrue(merged.get(1).id != 10L, "colliding ID remapped");
        AlarmDeliveryTestSupport.assertEquals("Different Schedule Same ID", merged.get(1).label, "colliding label");
        AlarmDeliveryTestSupport.assertEquals(
                "content://media/internal/audio/media/42", merged.get(1).ringtoneUri, "available ringtone kept");
        AlarmDeliveryTestSupport.assertEquals(null, merged.get(2).ringtoneUri, "unavailable ringtone falls back");
        AlarmDeliveryTestSupport.assertEquals(
                "Default Alarm Sound", merged.get(2).ringtoneTitle, "fallback ringtone title");

        MergeResult replaceResult = AlarmBackupCodec.mergeAlarmsWithReport(
                Collections.singletonList(existing1),
                Collections.singletonList(importedUnavailableTone),
                ImportMode.REPLACE,
                uri -> false,
                "Default Alarm Sound");
        List<StoredAlarm> replaced = replaceResult.alarms;
        AlarmDeliveryTestSupport.assertEquals(1, replaceResult.ringtoneFallbackCount, "replace fallback count");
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
                "{\"schemaVersion\": 1, \"settings\": {\"cachedHolidayDates\": [\"2026-02-30\"]}, \"alarms\": []}",
                BackupFormatException.Reason.INVALID_SCHEMA,
                "invalid cached holiday date");
        assertDecodeFails(
                "{\"schemaVersion\": 1, \"settings\": {\"cachedHolidayDates\": [\"2026-05-01\"], \"cachedWorkdayDates\": [\"2026-05-01\"]}, \"alarms\": []}",
                BackupFormatException.Reason.INVALID_SCHEMA,
                "overlapping cached holiday and workday date");
        StringBuilder huge = new StringBuilder(AlarmBackupCodec.MAX_BACKUP_BYTES + 128);
        huge.append("{\"schemaVersion\":1,\"settings\":{},\"alarms\":[],\"pad\":\"");
        while (huge.length() <= AlarmBackupCodec.MAX_BACKUP_BYTES + 16) {
            huge.append('a');
        }
        huge.append("\"}");
        assertDecodeFails(
                huge.toString(),
                BackupFormatException.Reason.PAYLOAD_TOO_LARGE,
                "payload exceeds 2 MiB limit");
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
