package com.edom.alarm.core.scheduler;

import com.edom.alarm.core.challenge.MathChallenge;
import com.edom.alarm.core.challenge.RingingKeyPolicy;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.BackupDocument;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.BackupFormatException;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.BackupSettings;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.ImportCommitResult;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.ImportMode;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.MergeResult;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.NapPreset;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ClaimResult;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedAlarmOutcome;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedState;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReason;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReport;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.Registration;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.RegistrationMode;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class AlarmBackupCodecTest {
    public static void main(String[] args) {
        System.exit(AlarmDeliveryTestSupport.runSuite(
                "AlarmBackupCodecTest", AlarmBackupCodecTest::run));
    }

    private static void run() throws Exception {
        roundTripExportAndImport();
        roundTripTargetDateAndIntervalAlarmsAndVerifyRestoredNextTrigger();
        roundTripPerAlarmSnoozeOverridesAndGlobalRingTimeout();
        roundTripCombinedRingTimeoutSnoozeChallengeAndVolumeKeySettings();
        legacyBackupWithoutRecurrenceFieldsRemainsCompatible();
        legacyBackupWithoutSnoozeOverridesOrRingTimeoutRemainsCompatible();
        invalidVolumeAndMathSettingsFallBackToDefaults();
        volumeKeyActionBackupRoundTripAndFallback();
        stripsTransientDeliveryFieldsOnExportAndImport();
        excludesQuickNapAlarmsOnExportAndImport();
        mergeAndReplaceModesWithRingtoneFallback();
        silentSentinelRoundTripAndMergePreservation();
        dateAndIntervalFieldsRoundTripValidationAndReconcile();
        mergePreservesAndDeduplicatesTargetDateAndIntervalFields();
        mergeAndReplaceDeduplicateAndDetectSnoozeOverrideChanges();
        roundTripAndDeduplicateCombinedSnoozeAudioHapticsAndDateIntervalFields();
        rejectsMalformedAndUnsupportedInputs();
        restoredSanitizedAlarmsReconcileWithoutMissedOutcomes();
        concurrentMergePreservesAdditionsEditsClaimsAndOutcomes();
        concurrentReplaceDetectsConflictAndRequiresReconfirmation();
        concurrentCleanInstallReplaceDetectsNewlyAddedAlarm();
        multiThreadedWritersAndMergeImportsLoseNoAlarms();
        audioHapticsRoundTripDeduplicationAndSnapshotComparison();
        resolveRingtoneAvailabilityMemoizesFiftyAlarmsAcrossThreeCustomUris();
        snoozeOverridesSnapshotComparisonAndReplaceConflictDetection();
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
                20,
                false,
                RingingKeyPolicy.VOLUME_ACTION_DISMISS,
                true,
                MathChallenge.DIFFICULTY_MEDIUM,
                false,
                "https://example.com/holidays.json",
                presets,
                new LinkedHashSet<>(Arrays.asList("2026-01-01", "2026-10-01")),
                new LinkedHashSet<>(Collections.singletonList("2026-02-14")),
                30);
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
        AlarmDeliveryTestSupport.assertEquals(20, decoded.settings.ringTimeoutMinutes, "ring timeout mins");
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
        AlarmDeliveryTestSupport.assertEquals(30, decoded.settings.crescendoSeconds, "global crescendoSeconds");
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
        assertDecodeFails(
                "{\"schemaVersion\": 1, \"settings\": {\"ringTimeoutMinutes\": 0}, \"alarms\": []}",
                BackupFormatException.Reason.INVALID_SCHEMA,
                "ringTimeoutMinutes below minimum");
        assertDecodeFails(
                "{\"schemaVersion\": 1, \"settings\": {\"ringTimeoutMinutes\": 61}, \"alarms\": []}",
                BackupFormatException.Reason.INVALID_SCHEMA,
                "ringTimeoutMinutes above maximum");
        assertDecodeFails(
                "{\"schemaVersion\": 1, \"settings\": {\"ringTimeoutMinutes\": \"10\"}, \"alarms\": []}",
                BackupFormatException.Reason.INVALID_SCHEMA,
                "ringTimeoutMinutes wrong type");
        assertDecodeFails(
                "{\"schemaVersion\": 1, \"settings\": {}, \"alarms\": [{\"hour\": 8, \"minute\": 0, \"snoozeIntervalMinutes\": 0}]}",
                BackupFormatException.Reason.INVALID_SCHEMA,
                "alarm snoozeIntervalMinutes below minimum");
        assertDecodeFails(
                "{\"schemaVersion\": 1, \"settings\": {}, \"alarms\": [{\"hour\": 8, \"minute\": 0, \"snoozeIntervalMinutes\": 61}]}",
                BackupFormatException.Reason.INVALID_SCHEMA,
                "alarm snoozeIntervalMinutes above maximum");
        assertDecodeFails(
                "{\"schemaVersion\": 1, \"settings\": {}, \"alarms\": [{\"hour\": 8, \"minute\": 0, \"snoozeIntervalMinutes\": \"5\"}]}",
                BackupFormatException.Reason.INVALID_SCHEMA,
                "alarm snoozeIntervalMinutes wrong type");
        assertDecodeFails(
                "{\"schemaVersion\": 1, \"settings\": {}, \"alarms\": [{\"hour\": 8, \"minute\": 0, \"snoozeMaxCount\": -2}]}",
                BackupFormatException.Reason.INVALID_SCHEMA,
                "alarm snoozeMaxCount below minimum");
        assertDecodeFails(
                "{\"schemaVersion\": 1, \"settings\": {}, \"alarms\": [{\"hour\": 8, \"minute\": 0, \"snoozeMaxCount\": \"3\"}]}",
                BackupFormatException.Reason.INVALID_SCHEMA,
                "alarm snoozeMaxCount wrong type");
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

    private static void roundTripPerAlarmSnoozeOverridesAndGlobalRingTimeout() throws Exception {
        StoredAlarm disabledSnoozeTarget = new StoredAlarm(
                501L, 6, 30, true, AlarmDeliveryModels.REPEAT_ONCE, 0, "Early Flight", false,
                "content://media/internal/audio/media/42", "Argon", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "",
                "2026-09-01", 0, "")
                .withSnoozeOverrides(Integer.valueOf(5), Integer.valueOf(0));

        StoredAlarm unlimitedSnoozeInterval = new StoredAlarm(
                502L, 7, 15, true, AlarmDeliveryModels.REPEAT_CUSTOM_INTERVAL, 0, "Shift", false,
                null, "Default Alarm Sound", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "",
                "", 4, "2026-06-10")
                .withSnoozeOverrides(Integer.valueOf(15), Integer.valueOf(-1));

        StoredAlarm partialOverride = new StoredAlarm(
                503L, 8, 0, true, AlarmDeliveryModels.REPEAT_STATUTORY_WORKDAYS, 0, "Standup", false,
                null, "Default Alarm Sound", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "")
                .withSnoozeOverrides(Integer.valueOf(20), null);

        StoredAlarm followDefault = new StoredAlarm(
                504L, 9, 0, false, AlarmDeliveryModels.REPEAT_CUSTOM_WEEKDAYS, 0x1F, "Default Snooze", false,
                null, "Default Alarm Sound", false,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "");

        List<NapPreset> presets = AlarmBackupCodec.defaultNapPresets();
        BackupSettings settings = new BackupSettings(
                AlarmBackupCodec.LANG_EN, true, 30, 10, 3, 25, true, true, "", presets);
        BackupDocument original = new BackupDocument(
                AlarmBackupCodec.SCHEMA_VERSION,
                1_750_000_000_000L,
                settings,
                Arrays.asList(disabledSnoozeTarget, unlimitedSnoozeInterval, partialOverride, followDefault));

        String json = AlarmBackupCodec.encode(original);
        AlarmDeliveryTestSupport.assertTrue(
                json.contains("\"ringTimeoutMinutes\": 25"), "encoded JSON includes ringTimeoutMinutes");
        AlarmDeliveryTestSupport.assertTrue(
                json.contains("\"snoozeIntervalMinutes\": 5"), "encoded JSON includes alarm snoozeIntervalMinutes");
        AlarmDeliveryTestSupport.assertTrue(
                json.contains("\"snoozeMaxCount\": 0"), "encoded JSON includes alarm snoozeMaxCount");

        BackupDocument decoded = AlarmBackupCodec.decode(json);
        AlarmDeliveryTestSupport.assertEquals(
                25, decoded.settings.ringTimeoutMinutes, "global ringTimeoutMinutes round-trips");
        AlarmDeliveryTestSupport.assertEquals(4, decoded.alarms.size(), "all 4 alarms round-trip");

        StoredAlarm r1 = decoded.alarms.get(0);
        AlarmDeliveryTestSupport.assertEquals(Integer.valueOf(5), r1.snoozeIntervalMinutes, "r1 snooze interval");
        AlarmDeliveryTestSupport.assertEquals(Integer.valueOf(0), r1.snoozeMaxCount, "r1 snooze disabled");
        AlarmDeliveryTestSupport.assertEquals("2026-09-01", r1.targetDate, "r1 targetDate preserved");

        StoredAlarm r2 = decoded.alarms.get(1);
        AlarmDeliveryTestSupport.assertEquals(Integer.valueOf(15), r2.snoozeIntervalMinutes, "r2 snooze interval");
        AlarmDeliveryTestSupport.assertEquals(Integer.valueOf(-1), r2.snoozeMaxCount, "r2 snooze unlimited");
        AlarmDeliveryTestSupport.assertEquals(4, r2.intervalDays, "r2 intervalDays preserved");
        AlarmDeliveryTestSupport.assertEquals("2026-06-10", r2.anchorDate, "r2 anchorDate preserved");

        StoredAlarm r3 = decoded.alarms.get(2);
        AlarmDeliveryTestSupport.assertEquals(Integer.valueOf(20), r3.snoozeIntervalMinutes, "r3 interval override");
        AlarmDeliveryTestSupport.assertEquals(null, r3.snoozeMaxCount, "r3 max count follows default");

        StoredAlarm r4 = decoded.alarms.get(3);
        AlarmDeliveryTestSupport.assertEquals(null, r4.snoozeIntervalMinutes, "r4 interval follows default");
        AlarmDeliveryTestSupport.assertEquals(null, r4.snoozeMaxCount, "r4 max count follows default");
    }

    private static void roundTripCombinedRingTimeoutSnoozeChallengeAndVolumeKeySettings()
            throws Exception {
        StoredAlarm alarmWithSnooze = new StoredAlarm(
                511L, 6, 45, true, AlarmDeliveryModels.REPEAT_CUSTOM_WEEKDAYS, 0x7F, "Wake Up", false,
                null, "Default Alarm Sound", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "")
                .withSnoozeOverrides(Integer.valueOf(12), Integer.valueOf(4))
                .withAudioHaptics(30, 85, "HEARTBEAT", 75);

        BackupSettings combinedSettings = new BackupSettings(
                AlarmBackupCodec.LANG_ZH,
                true,
                30,
                10,
                3,
                18,
                false,
                RingingKeyPolicy.VOLUME_ACTION_DISMISS,
                true,
                MathChallenge.DIFFICULTY_MEDIUM,
                true,
                "",
                AlarmBackupCodec.defaultNapPresets(),
                Collections.emptySet(),
                Collections.emptySet(),
                45);

        BackupDocument original = new BackupDocument(
                AlarmBackupCodec.SCHEMA_VERSION,
                1_750_000_000_500L,
                combinedSettings,
                Collections.singletonList(alarmWithSnooze));

        BackupDocument decoded = AlarmBackupCodec.decode(AlarmBackupCodec.encode(original));
        AlarmDeliveryTestSupport.assertEquals(
                18, decoded.settings.ringTimeoutMinutes, "combined ringTimeoutMinutes preserved");
        AlarmDeliveryTestSupport.assertEquals(
                45, decoded.settings.crescendoSeconds, "combined global crescendoSeconds preserved");
        AlarmDeliveryTestSupport.assertEquals(
                RingingKeyPolicy.VOLUME_ACTION_DISMISS,
                decoded.settings.volumeKeyAction,
                "combined volumeKeyAction preserved");
        AlarmDeliveryTestSupport.assertTrue(
                decoded.settings.mathChallengeEnabled, "combined mathChallengeEnabled preserved");
        AlarmDeliveryTestSupport.assertEquals(
                MathChallenge.DIFFICULTY_MEDIUM,
                decoded.settings.mathChallengeDifficulty,
                "combined mathChallengeDifficulty preserved");
        AlarmDeliveryTestSupport.assertEquals(1, decoded.alarms.size(), "combined alarm count");
        AlarmDeliveryTestSupport.assertEquals(
                Integer.valueOf(12),
                decoded.alarms.get(0).snoozeIntervalMinutes,
                "combined per-alarm snoozeIntervalMinutes preserved");
        AlarmDeliveryTestSupport.assertEquals(
                Integer.valueOf(4),
                decoded.alarms.get(0).snoozeMaxCount,
                "combined per-alarm snoozeMaxCount preserved");
        AlarmDeliveryTestSupport.assertEquals(
                30,
                decoded.alarms.get(0).crescendoSeconds,
                "combined per-alarm crescendoSeconds preserved");
    }

    private static void legacyBackupWithoutSnoozeOverridesOrRingTimeoutRemainsCompatible() throws Exception {
        String legacyJson = "{\n"
                + "  \"schemaVersion\": 1,\n"
                + "  \"app\": \"com.edom.alarm\",\n"
                + "  \"exportedAtMs\": 1700000000000,\n"
                + "  \"settings\": {\n"
                + "    \"language\": \"en\",\n"
                + "    \"snoozeIntervalMinutes\": 10,\n"
                + "    \"snoozeMaxCount\": 3\n"
                + "  },\n"
                + "  \"alarms\": [{\n"
                + "    \"id\": 11,\n"
                + "    \"hour\": 7,\n"
                + "    \"minute\": 0,\n"
                + "    \"isEnabled\": true,\n"
                + "    \"repeatMode\": 0,\n"
                + "    \"daysBitmask\": 0,\n"
                + "    \"label\": \"Legacy\",\n"
                + "    \"isQuickNap\": false,\n"
                + "    \"ringtoneUri\": \"\",\n"
                + "    \"ringtoneTitle\": \"Default Alarm Sound\",\n"
                + "    \"vibrateEnabled\": true,\n"
                + "    \"skippedDates\": []\n"
                + "  }, {\n"
                + "    \"id\": 12,\n"
                + "    \"hour\": 8,\n"
                + "    \"minute\": 30,\n"
                + "    \"snoozeIntervalMinutes\": null,\n"
                + "    \"snoozeMaxCount\": null\n"
                + "  }]\n"
                + "}";
        BackupDocument decoded = AlarmBackupCodec.decode(legacyJson);
        AlarmDeliveryTestSupport.assertEquals(
                RingTimeoutPolicy.DEFAULT_MINUTES,
                decoded.settings.ringTimeoutMinutes,
                "missing ringTimeoutMinutes defaults to RingTimeoutPolicy.DEFAULT_MINUTES");
        AlarmDeliveryTestSupport.assertEquals(
                RingingKeyPolicy.DEFAULT_VOLUME_ACTION,
                decoded.settings.volumeKeyAction,
                "missing volumeKeyAction defaults to RingingKeyPolicy.DEFAULT_VOLUME_ACTION");
        AlarmDeliveryTestSupport.assertEquals(
                MathChallenge.DEFAULT_ENABLED,
                decoded.settings.mathChallengeEnabled,
                "missing mathChallengeEnabled defaults to false");
        AlarmDeliveryTestSupport.assertEquals(
                MathChallenge.DEFAULT_DIFFICULTY,
                decoded.settings.mathChallengeDifficulty,
                "missing mathChallengeDifficulty defaults to easy");
        AlarmDeliveryTestSupport.assertEquals(2, decoded.alarms.size(), "both legacy alarms decoded");
        AlarmDeliveryTestSupport.assertEquals(
                null, decoded.alarms.get(0).snoozeIntervalMinutes, "omitted snoozeIntervalMinutes is null");
        AlarmDeliveryTestSupport.assertEquals(
                null, decoded.alarms.get(0).snoozeMaxCount, "omitted snoozeMaxCount is null");
        AlarmDeliveryTestSupport.assertEquals(
                null, decoded.alarms.get(1).snoozeIntervalMinutes, "explicit null snoozeIntervalMinutes is null");
        AlarmDeliveryTestSupport.assertEquals(
                null, decoded.alarms.get(1).snoozeMaxCount, "explicit null snoozeMaxCount is null");

        String snakeCaseJson = "{\n"
                + "  \"schemaVersion\": 1,\n"
                + "  \"app\": \"com.edom.alarm\",\n"
                + "  \"settings\": {\"ring_timeout_minutes\": 15},\n"
                + "  \"alarms\": [{\n"
                + "    \"id\": 13,\n"
                + "    \"hour\": 9,\n"
                + "    \"minute\": 0,\n"
                + "    \"snooze_interval_minutes\": 7,\n"
                + "    \"snooze_max_count\": 2\n"
                + "  }]\n"
                + "}";
        BackupDocument snakeDecoded = AlarmBackupCodec.decode(snakeCaseJson);
        AlarmDeliveryTestSupport.assertEquals(
                15, snakeDecoded.settings.ringTimeoutMinutes, "snake_case ring_timeout_minutes decoded");
        AlarmDeliveryTestSupport.assertEquals(
                Integer.valueOf(7), snakeDecoded.alarms.get(0).snoozeIntervalMinutes,
                "snake_case snooze_interval_minutes decoded");
        AlarmDeliveryTestSupport.assertEquals(
                Integer.valueOf(2), snakeDecoded.alarms.get(0).snoozeMaxCount,
                "snake_case snooze_max_count decoded");
    }

    private static void volumeKeyActionBackupRoundTripAndFallback() throws Exception {
        for (String action : new String[] {
            RingingKeyPolicy.VOLUME_ACTION_SNOOZE,
            RingingKeyPolicy.VOLUME_ACTION_DISMISS,
            RingingKeyPolicy.VOLUME_ACTION_VOLUME,
            RingingKeyPolicy.VOLUME_ACTION_NONE
        }) {
            BackupSettings settings = new BackupSettings(
                    AlarmBackupCodec.LANG_EN,
                    true,
                    30,
                    10,
                    3,
                    15,
                    false,
                    action,
                    true,
                    "",
                    AlarmBackupCodec.defaultNapPresets(),
                    Collections.emptySet(),
                    Collections.emptySet());
            String json = AlarmBackupCodec.encode(new BackupDocument(
                    AlarmBackupCodec.SCHEMA_VERSION,
                    1700000000000L,
                    settings,
                    Collections.emptyList()));
            BackupDocument decoded = AlarmBackupCodec.decode(json);
            AlarmDeliveryTestSupport.assertEquals(
                    action,
                    decoded.settings.volumeKeyAction,
                    "volumeKeyAction round-trips cleanly: " + action);
            AlarmDeliveryTestSupport.assertEquals(
                    15,
                    decoded.settings.ringTimeoutMinutes,
                    "ringTimeoutMinutes is preserved alongside volumeKeyAction");
        }

        String invalidJson = "{\n"
                + "  \"schemaVersion\": 1,\n"
                + "  \"app\": \"com.edom.alarm\",\n"
                + "  \"settings\": {\"volumeKeyAction\": \"invalid_action\"},\n"
                + "  \"alarms\": []\n"
                + "}";
        AlarmDeliveryTestSupport.assertEquals(
                RingingKeyPolicy.DEFAULT_VOLUME_ACTION,
                AlarmBackupCodec.decode(invalidJson).settings.volumeKeyAction,
                "invalid volumeKeyAction falls back to default snooze");

        String numericTypeJson = "{\n"
                + "  \"schemaVersion\": 1,\n"
                + "  \"app\": \"com.edom.alarm\",\n"
                + "  \"settings\": {\"volumeKeyAction\": 123},\n"
                + "  \"alarms\": []\n"
                + "}";
        AlarmDeliveryTestSupport.assertEquals(
                RingingKeyPolicy.DEFAULT_VOLUME_ACTION,
                AlarmBackupCodec.decode(numericTypeJson).settings.volumeKeyAction,
                "wrong-type volumeKeyAction falls back to default snooze");

        String snakeCaseVolumeJson = "{\n"
                + "  \"schemaVersion\": 1,\n"
                + "  \"app\": \"com.edom.alarm\",\n"
                + "  \"settings\": {\"volume_key_action\": \"volume\"},\n"
                + "  \"alarms\": []\n"
                + "}";
        AlarmDeliveryTestSupport.assertEquals(
                RingingKeyPolicy.VOLUME_ACTION_VOLUME,
                AlarmBackupCodec.decode(snakeCaseVolumeJson).settings.volumeKeyAction,
                "snake_case volume_key_action alias is decoded");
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
                CrescendoPolicy.DEFAULT_SECONDS,
                decoded.settings.crescendoSeconds,
                "legacy settings crescendoSeconds defaults to 15");
        AlarmDeliveryTestSupport.assertEquals(
                CrescendoPolicy.USE_GLOBAL_DEFAULT,
                alarm.crescendoSeconds,
                "legacy alarm crescendoSeconds defaults to USE_GLOBAL_DEFAULT (-1)");
        AlarmDeliveryTestSupport.assertEquals(
                100, alarm.targetVolumePercent, "legacy targetVolumePercent defaults to 100");
        AlarmDeliveryTestSupport.assertEquals(
                "CONTINUOUS", alarm.vibrationPattern, "legacy vibrationPattern defaults to CONTINUOUS");
        AlarmDeliveryTestSupport.assertEquals(
                100, alarm.vibrationIntensity, "legacy vibrationIntensity defaults to 100");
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

    private static void mergeAndReplaceDeduplicateAndDetectSnoozeOverrideChanges() {
        StoredAlarm existing = new StoredAlarm(
                70L, 7, 30, true, AlarmDeliveryModels.REPEAT_ONCE, 0, "Commute", false,
                "content://media/valid/1", "Valid Tone", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "",
                "2026-09-10", 0, "")
                .withSnoozeOverrides(Integer.valueOf(15), Integer.valueOf(2));
        StoredAlarm exactDuplicate = AlarmBackupCodec.sanitizeAlarm(existing);
        StoredAlarm differentIntervalSameIdMissingTone = new StoredAlarm(
                70L, 7, 30, true, AlarmDeliveryModels.REPEAT_ONCE, 0, "Commute", false,
                "content://media/missing/1", "Missing Tone", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "",
                "2026-09-10", 0, "")
                .withSnoozeOverrides(Integer.valueOf(20), Integer.valueOf(2));
        StoredAlarm differentMaxCountSameId = new StoredAlarm(
                70L, 7, 30, true, AlarmDeliveryModels.REPEAT_ONCE, 0, "Commute", false,
                "content://media/valid/1", "Valid Tone", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "",
                "2026-09-10", 0, "")
                .withSnoozeOverrides(Integer.valueOf(15), Integer.valueOf(0));
        StoredAlarm followDefaultSameId = new StoredAlarm(
                70L, 7, 30, true, AlarmDeliveryModels.REPEAT_ONCE, 0, "Commute", false,
                "content://media/valid/1", "Valid Tone", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "",
                "2026-09-10", 0, "");

        List<StoredAlarm> merged = AlarmBackupCodec.mergeAlarms(
                Collections.singletonList(existing),
                Arrays.asList(
                        exactDuplicate,
                        differentIntervalSameIdMissingTone,
                        differentMaxCountSameId,
                        followDefaultSameId),
                ImportMode.MERGE,
                uri -> "content://media/valid/1".equals(uri),
                "Default Alarm Sound");

        // 1 existing + 3 distinct snooze-override variants (1 exact duplicate skipped) = 4.
        AlarmDeliveryTestSupport.assertEquals(
                4, merged.size(), "merge deduplicates exact snooze match and keeps override diffs");
        AlarmDeliveryTestSupport.assertEquals(Integer.valueOf(15), merged.get(0).snoozeIntervalMinutes,
                "existing interval preserved");
        AlarmDeliveryTestSupport.assertEquals(Integer.valueOf(2), merged.get(0).snoozeMaxCount,
                "existing maxCount preserved");

        StoredAlarm remappedInterval = merged.get(1);
        AlarmDeliveryTestSupport.assertTrue(remappedInterval.id != 70L, "interval diff remapped");
        AlarmDeliveryTestSupport.assertEquals(null, remappedInterval.ringtoneUri, "ringtone fell back");
        AlarmDeliveryTestSupport.assertEquals(Integer.valueOf(20), remappedInterval.snoozeIntervalMinutes,
                "snoozeIntervalMinutes preserved across ringtone fallback and ID remap");
        AlarmDeliveryTestSupport.assertEquals(Integer.valueOf(2), remappedInterval.snoozeMaxCount,
                "snoozeMaxCount preserved across ringtone fallback and ID remap");
        AlarmDeliveryTestSupport.assertEquals("2026-09-10", remappedInterval.targetDate,
                "targetDate preserved alongside snooze override diff");

        StoredAlarm remappedLimit = merged.get(2);
        AlarmDeliveryTestSupport.assertTrue(remappedLimit.id != 70L, "maxCount diff remapped");
        AlarmDeliveryTestSupport.assertEquals(Integer.valueOf(0), remappedLimit.snoozeMaxCount,
                "disabled snooze override preserved");

        StoredAlarm remappedDefault = merged.get(3);
        AlarmDeliveryTestSupport.assertTrue(remappedDefault.id != 70L, "follow-default diff remapped");
        AlarmDeliveryTestSupport.assertEquals(null, remappedDefault.snoozeIntervalMinutes,
                "null snoozeIntervalMinutes preserved");
        AlarmDeliveryTestSupport.assertEquals(null, remappedDefault.snoozeMaxCount,
                "null snoozeMaxCount preserved");

        // Replacement mode: importing an alarm with changed snooze overrides replaces the existing
        // record with the same ID and preserves both snooze overrides and #29 recurrence fields.
        StoredAlarm existingInterval = new StoredAlarm(
                80L, 6, 45, true, AlarmDeliveryModels.REPEAT_CUSTOM_INTERVAL, 0, "Medicine", false,
                "content://media/valid/1", "Valid Tone", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "",
                "", 3, "2026-06-01")
                .withSnoozeOverrides(Integer.valueOf(10), Integer.valueOf(3));
        StoredAlarm replacementImport = new StoredAlarm(
                80L, 6, 45, true, AlarmDeliveryModels.REPEAT_CUSTOM_INTERVAL, 0, "Medicine", false,
                "content://media/missing/2", "Missing Tone", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "",
                "", 3, "2026-06-01")
                .withSnoozeOverrides(Integer.valueOf(5), Integer.valueOf(0));

        List<StoredAlarm> replaced = AlarmBackupCodec.mergeAlarms(
                Collections.singletonList(existingInterval),
                Collections.singletonList(replacementImport),
                ImportMode.REPLACE,
                uri -> "content://media/valid/1".equals(uri),
                "Default Alarm Sound");

        AlarmDeliveryTestSupport.assertEquals(1, replaced.size(), "replace keeps only imported alarm");
        StoredAlarm replacedAlarm = replaced.get(0);
        AlarmDeliveryTestSupport.assertEquals(80L, replacedAlarm.id, "replace keeps imported ID");
        AlarmDeliveryTestSupport.assertEquals(null, replacedAlarm.ringtoneUri, "replace ringtone fallback");
        AlarmDeliveryTestSupport.assertEquals(Integer.valueOf(5), replacedAlarm.snoozeIntervalMinutes,
                "replace applies new snoozeIntervalMinutes");
        AlarmDeliveryTestSupport.assertEquals(Integer.valueOf(0), replacedAlarm.snoozeMaxCount,
                "replace applies new snoozeMaxCount");
        AlarmDeliveryTestSupport.assertEquals(3, replacedAlarm.intervalDays,
                "replace preserves intervalDays");
        AlarmDeliveryTestSupport.assertEquals("2026-06-01", replacedAlarm.anchorDate,
                "replace preserves anchorDate");
    }

    private static void roundTripAndDeduplicateCombinedSnoozeAudioHapticsAndDateIntervalFields()
            throws Exception {
        StoredAlarm onceCombined = new StoredAlarm(
                901L, 6, 30, true, AlarmDeliveryModels.REPEAT_ONCE, 0, "Flight", false,
                "content://media/valid/1", "Valid Tone", true,
                Collections.singleton("2026-10-14"), 0L, 0L, "", "", MissedState.NONE, "",
                "2026-10-15", 0, "")
                .withSnoozeOverrides(Integer.valueOf(15), Integer.valueOf(2))
                .withAudioHaptics(30, 75, "HEARTBEAT", 60);

        StoredAlarm intervalCombined = new StoredAlarm(
                902L, 7, 45, true, AlarmDeliveryModels.REPEAT_CUSTOM_INTERVAL, 0, "Shift", false,
                "content://media/valid/1", "Valid Tone", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "",
                "", 4, "2026-06-10")
                .withSnoozeOverrides(Integer.valueOf(5), Integer.valueOf(0))
                .withAudioHaptics(15, 85, "STACCATO", 40);

        BackupSettings settings = new BackupSettings(
                AlarmBackupCodec.LANG_EN, true, 30, 10, 3, 25, true, true, "",
                AlarmBackupCodec.defaultNapPresets());
        BackupDocument exported = new BackupDocument(
                AlarmBackupCodec.SCHEMA_VERSION,
                1_755_000_000_000L,
                settings,
                Arrays.asList(onceCombined, intervalCombined));

        String json = AlarmBackupCodec.encode(exported);
        BackupDocument decoded = AlarmBackupCodec.decode(json);

        AlarmDeliveryTestSupport.assertEquals(25, decoded.settings.ringTimeoutMinutes,
                "combined round-trip preserves ringTimeoutMinutes");
        AlarmDeliveryTestSupport.assertEquals(2, decoded.alarms.size(),
                "combined round-trip decodes both alarms");

        StoredAlarm decodedOnce = decoded.alarms.get(0);
        AlarmDeliveryTestSupport.assertEquals("2026-10-15", decodedOnce.targetDate,
                "combined once preserves targetDate");
        AlarmDeliveryTestSupport.assertEquals(Integer.valueOf(15), decodedOnce.snoozeIntervalMinutes,
                "combined once preserves snoozeIntervalMinutes");
        AlarmDeliveryTestSupport.assertEquals(Integer.valueOf(2), decodedOnce.snoozeMaxCount,
                "combined once preserves snoozeMaxCount");
        AlarmDeliveryTestSupport.assertEquals(30, decodedOnce.crescendoSeconds,
                "combined once preserves crescendoSeconds");
        AlarmDeliveryTestSupport.assertEquals(75, decodedOnce.targetVolumePercent,
                "combined once preserves targetVolumePercent");
        AlarmDeliveryTestSupport.assertEquals("HEARTBEAT", decodedOnce.vibrationPattern,
                "combined once preserves vibrationPattern");
        AlarmDeliveryTestSupport.assertEquals(60, decodedOnce.vibrationIntensity,
                "combined once preserves vibrationIntensity");

        StoredAlarm decodedInterval = decoded.alarms.get(1);
        AlarmDeliveryTestSupport.assertEquals(4, decodedInterval.intervalDays,
                "combined interval preserves intervalDays");
        AlarmDeliveryTestSupport.assertEquals("2026-06-10", decodedInterval.anchorDate,
                "combined interval preserves anchorDate");
        AlarmDeliveryTestSupport.assertEquals(Integer.valueOf(5), decodedInterval.snoozeIntervalMinutes,
                "combined interval preserves snoozeIntervalMinutes");
        AlarmDeliveryTestSupport.assertEquals(Integer.valueOf(0), decodedInterval.snoozeMaxCount,
                "combined interval preserves snoozeMaxCount");
        AlarmDeliveryTestSupport.assertEquals(15, decodedInterval.crescendoSeconds,
                "combined interval preserves crescendoSeconds");
        AlarmDeliveryTestSupport.assertEquals(85, decodedInterval.targetVolumePercent,
                "combined interval preserves targetVolumePercent");
        AlarmDeliveryTestSupport.assertEquals("STACCATO", decodedInterval.vibrationPattern,
                "combined interval preserves vibrationPattern");
        AlarmDeliveryTestSupport.assertEquals(40, decodedInterval.vibrationIntensity,
                "combined interval preserves vibrationIntensity");

        // MERGE deduplication: exact combined match is skipped; diffs in snooze, audio/haptics,
        // or date/interval are retained with all other combined fields intact across fallback/remap.
        StoredAlarm exactOnceDup = AlarmBackupCodec.sanitizeAlarm(onceCombined);
        StoredAlarm audioDiffMissingTone = new StoredAlarm(
                901L, 6, 30, true, AlarmDeliveryModels.REPEAT_ONCE, 0, "Flight", false,
                "content://media/missing/901", "Missing", true,
                Collections.singleton("2026-10-14"), 0L, 0L, "", "", MissedState.NONE, "",
                "2026-10-15", 0, "")
                .withSnoozeOverrides(Integer.valueOf(15), Integer.valueOf(2))
                .withAudioHaptics(30, 50, "WAVE", 80);
        StoredAlarm snoozeDiff = onceCombined.withSnoozeOverrides(Integer.valueOf(20), Integer.valueOf(2));
        StoredAlarm dateDiff = onceCombined.withTargetDate("2026-10-20");

        StoredAlarm exactIntervalDup = AlarmBackupCodec.sanitizeAlarm(intervalCombined);
        StoredAlarm intervalAudioDiff = intervalCombined.withAudioHaptics(60, 85, "STACCATO", 40);
        StoredAlarm intervalDaysDiff = intervalCombined.withIntervalSchedule(5, "2026-06-10");

        List<StoredAlarm> merged = AlarmBackupCodec.mergeAlarms(
                Arrays.asList(onceCombined, intervalCombined),
                Arrays.asList(
                        exactOnceDup,
                        audioDiffMissingTone,
                        snoozeDiff,
                        dateDiff,
                        exactIntervalDup,
                        intervalAudioDiff,
                        intervalDaysDiff),
                ImportMode.MERGE,
                uri -> "content://media/valid/1".equals(uri),
                "Default Alarm Sound");

        // 2 existing + 5 distinct variants (2 exact duplicates skipped) = 7.
        AlarmDeliveryTestSupport.assertEquals(7, merged.size(),
                "combined merge skips exact duplicates and retains every single-field diff");

        StoredAlarm remappedAudio = merged.get(2);
        AlarmDeliveryTestSupport.assertTrue(remappedAudio.id != 901L, "audio diff remapped");
        AlarmDeliveryTestSupport.assertEquals(null, remappedAudio.ringtoneUri,
                "missing ringtone fell back to default");
        AlarmDeliveryTestSupport.assertEquals("2026-10-15", remappedAudio.targetDate,
                "targetDate preserved across fallback/remap");
        AlarmDeliveryTestSupport.assertEquals(Integer.valueOf(15), remappedAudio.snoozeIntervalMinutes,
                "snoozeIntervalMinutes preserved across fallback/remap");
        AlarmDeliveryTestSupport.assertEquals(Integer.valueOf(2), remappedAudio.snoozeMaxCount,
                "snoozeMaxCount preserved across fallback/remap");
        AlarmDeliveryTestSupport.assertEquals(50, remappedAudio.targetVolumePercent,
                "changed targetVolumePercent preserved");
        AlarmDeliveryTestSupport.assertEquals("WAVE", remappedAudio.vibrationPattern,
                "changed vibrationPattern preserved");
        AlarmDeliveryTestSupport.assertEquals(80, remappedAudio.vibrationIntensity,
                "changed vibrationIntensity preserved");

        StoredAlarm remappedIntervalAudio = merged.get(5);
        AlarmDeliveryTestSupport.assertEquals(60, remappedIntervalAudio.crescendoSeconds,
                "interval crescendo diff retained");
        AlarmDeliveryTestSupport.assertEquals(4, remappedIntervalAudio.intervalDays,
                "intervalDays preserved alongside crescendo diff");
        AlarmDeliveryTestSupport.assertEquals("2026-06-10", remappedIntervalAudio.anchorDate,
                "anchorDate preserved alongside crescendo diff");
        AlarmDeliveryTestSupport.assertEquals(Integer.valueOf(5), remappedIntervalAudio.snoozeIntervalMinutes,
                "snoozeIntervalMinutes preserved alongside crescendo diff");
        AlarmDeliveryTestSupport.assertEquals(Integer.valueOf(0), remappedIntervalAudio.snoozeMaxCount,
                "snoozeMaxCount preserved alongside crescendo diff");

        // REPLACE mode preserves all combined fields across ringtone fallback.
        List<StoredAlarm> replaced = AlarmBackupCodec.mergeAlarms(
                Collections.singletonList(onceCombined),
                Collections.singletonList(audioDiffMissingTone),
                ImportMode.REPLACE,
                uri -> "content://media/valid/1".equals(uri),
                "Default Alarm Sound");
        AlarmDeliveryTestSupport.assertEquals(1, replaced.size(), "replace keeps imported alarm");
        StoredAlarm replacedCombined = replaced.get(0);
        AlarmDeliveryTestSupport.assertEquals(901L, replacedCombined.id, "replace keeps ID");
        AlarmDeliveryTestSupport.assertEquals(null, replacedCombined.ringtoneUri, "replace ringtone fallback");
        AlarmDeliveryTestSupport.assertEquals("2026-10-15", replacedCombined.targetDate,
                "replace keeps targetDate");
        AlarmDeliveryTestSupport.assertEquals(Integer.valueOf(15), replacedCombined.snoozeIntervalMinutes,
                "replace keeps snoozeIntervalMinutes");
        AlarmDeliveryTestSupport.assertEquals(Integer.valueOf(2), replacedCombined.snoozeMaxCount,
                "replace keeps snoozeMaxCount");
        AlarmDeliveryTestSupport.assertEquals(30, replacedCombined.crescendoSeconds,
                "replace keeps crescendoSeconds");
        AlarmDeliveryTestSupport.assertEquals(50, replacedCombined.targetVolumePercent,
                "replace keeps targetVolumePercent");
        AlarmDeliveryTestSupport.assertEquals("WAVE", replacedCombined.vibrationPattern,
                "replace keeps vibrationPattern");
        AlarmDeliveryTestSupport.assertEquals(80, replacedCombined.vibrationIntensity,
                "replace keeps vibrationIntensity");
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
        AlarmDeliveryTestSupport.assertEquals(
                fakeStore.findById(303L).nextTriggerAtMs > nowMs, true, "scheduled in future");
    }

    private static void silentSentinelRoundTripAndMergePreservation() throws Exception {
        StoredAlarm silentAlarm = new StoredAlarm(
                401L, 6, 30, true, AlarmDeliveryModels.REPEAT_ONCE, 0, "Silent Wake", false,
                AlarmBackupCodec.SILENT_RINGTONE_URI, "Silent", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "");
        BackupDocument original = new BackupDocument(
                AlarmBackupCodec.SCHEMA_VERSION,
                1_750_000_000_000L,
                sampleSettings(),
                Collections.singletonList(silentAlarm));
        String json = AlarmBackupCodec.encode(original);
        BackupDocument decoded = AlarmBackupCodec.decode(json);
        AlarmDeliveryTestSupport.assertEquals(1, decoded.alarms.size(), "silent alarm decoded");
        AlarmDeliveryTestSupport.assertEquals(
                AlarmBackupCodec.SILENT_RINGTONE_URI,
                decoded.alarms.get(0).ringtoneUri,
                "silent sentinel survives encode/decode round-trip");

        AtomicInteger availabilityChecks = new AtomicInteger();
        Map<String, Boolean> preResolved = AlarmBackupCodec.resolveRingtoneAvailability(
                decoded.alarms, uri -> {
                    availabilityChecks.incrementAndGet();
                    return false;
                });
        AlarmDeliveryTestSupport.assertEquals(
                0, availabilityChecks.get(), "silent sentinel skips external availability I/O");
        AlarmDeliveryTestSupport.assertTrue(preResolved.isEmpty(), "no external URI checked for silent");

        StoredAlarm existingDefault = new StoredAlarm(
                401L, 6, 30, true, AlarmDeliveryModels.REPEAT_ONCE, 0, "Silent Wake", false,
                null, "Default Alarm Sound", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "");
        MergeResult mergeResult = AlarmBackupCodec.mergeAlarmsWithReport(
                Collections.singletonList(existingDefault),
                decoded.alarms,
                ImportMode.MERGE,
                uri -> {
                    availabilityChecks.incrementAndGet();
                    return false;
                },
                "Default Alarm Sound");
        AlarmDeliveryTestSupport.assertEquals(
                0, availabilityChecks.get(), "merge skips availability check for silent sentinel");
        AlarmDeliveryTestSupport.assertEquals(
                0, mergeResult.ringtoneFallbackCount, "silent sentinel does not count as fallback");
        AlarmDeliveryTestSupport.assertEquals(
                2, mergeResult.alarms.size(), "silent alarm not falsely deduped against default alarm");
        AlarmDeliveryTestSupport.assertEquals(
                AlarmBackupCodec.SILENT_RINGTONE_URI,
                mergeResult.alarms.get(1).ringtoneUri,
                "silent sentinel preserved after merge and ID remap");
    }

    private static void dateAndIntervalFieldsRoundTripValidationAndReconcile() throws Exception {
        StoredAlarm targetDateAlarm = new StoredAlarm(
                501L, 8, 15, true, AlarmDeliveryModels.REPEAT_ONCE, 0, "Flight", false,
                "content://media/missing/1", "Missing", true,
                Collections.emptySet(), 1_700_000_000_000L, 3L, "501:3:1700000000000", "",
                MissedState.MISSED_ONCE, "", "2026-07-10", 0, "");
        StoredAlarm restDayAlarm = new StoredAlarm(
                502L, 9, 30, true, AlarmDeliveryModels.REPEAT_STATUTORY_REST_DAYS, 0, "Rest", false,
                null, "Default Alarm Sound", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "", "", 0, "");
        StoredAlarm intervalAlarm = new StoredAlarm(
                503L, 7, 45, true, AlarmDeliveryModels.REPEAT_CUSTOM_INTERVAL, 0, "Med", false,
                "content://media/missing/2", "Missing", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "", "", 3, "2026-06-01");

        BackupDocument doc = new BackupDocument(
                AlarmBackupCodec.SCHEMA_VERSION,
                1_750_000_000_000L,
                sampleSettings(),
                Arrays.asList(targetDateAlarm, restDayAlarm, intervalAlarm));
        String encoded = AlarmBackupCodec.encode(doc);
        BackupDocument decoded = AlarmBackupCodec.decode(encoded);
        AlarmDeliveryTestSupport.assertEquals(3, decoded.alarms.size(), "all 3 recurrence alarms decoded");
        AlarmDeliveryTestSupport.assertEquals("2026-07-10", decoded.alarms.get(0).targetDate, "targetDate round-trip");
        AlarmDeliveryTestSupport.assertEquals(
                AlarmDeliveryModels.REPEAT_STATUTORY_REST_DAYS,
                decoded.alarms.get(1).repeatMode,
                "rest day repeatMode round-trip");
        AlarmDeliveryTestSupport.assertEquals(
                AlarmDeliveryModels.REPEAT_CUSTOM_INTERVAL,
                decoded.alarms.get(2).repeatMode,
                "interval repeatMode round-trip");
        AlarmDeliveryTestSupport.assertEquals(3, decoded.alarms.get(2).intervalDays, "intervalDays round-trip");
        AlarmDeliveryTestSupport.assertEquals("2026-06-01", decoded.alarms.get(2).anchorDate, "anchorDate round-trip");

        // Verify ID collision remap, ringtone fallback, and dedupe preserve/distinguish date & interval fields.
        StoredAlarm existingSameIdDifferentDate = new StoredAlarm(
                501L, 8, 15, true, AlarmDeliveryModels.REPEAT_ONCE, 0, "Flight", false,
                null, "Default Alarm Sound", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "", "2026-07-11", 0, "");
        MergeResult merged = AlarmBackupCodec.mergeAlarmsWithReport(
                Collections.singletonList(existingSameIdDifferentDate),
                decoded.alarms,
                ImportMode.MERGE,
                uri -> false,
                "Default Alarm Sound");
        AlarmDeliveryTestSupport.assertEquals(4, merged.alarms.size(), "different targetDate not deduped");
        AlarmDeliveryTestSupport.assertEquals(2, merged.ringtoneFallbackCount, "2 missing tones fell back");
        AlarmDeliveryTestSupport.assertTrue(merged.alarms.get(1).id != 501L, "colliding targetDate alarm remapped");
        AlarmDeliveryTestSupport.assertEquals(
                "2026-07-10", merged.alarms.get(1).targetDate, "targetDate preserved across fallback and remap");
        AlarmDeliveryTestSupport.assertEquals(
                3, merged.alarms.get(3).intervalDays, "intervalDays preserved across fallback");
        AlarmDeliveryTestSupport.assertEquals(
                "2026-06-01", merged.alarms.get(3).anchorDate, "anchorDate preserved across fallback");

        // Legacy v1 JSON without targetDate/intervalDays/anchorDate decodes cleanly.
        String legacyJson = "{\n"
                + "  \"schemaVersion\": 1,\n"
                + "  \"settings\": {},\n"
                + "  \"alarms\": [{\"id\": 1, \"hour\": 7, \"minute\": 0, \"isEnabled\": true, \"repeatMode\": 0}]\n"
                + "}";
        BackupDocument legacyDecoded = AlarmBackupCodec.decode(legacyJson);
        AlarmDeliveryTestSupport.assertEquals("", legacyDecoded.alarms.get(0).targetDate, "legacy targetDate default");
        AlarmDeliveryTestSupport.assertEquals(0, legacyDecoded.alarms.get(0).intervalDays, "legacy intervalDays default");
        AlarmDeliveryTestSupport.assertEquals("", legacyDecoded.alarms.get(0).anchorDate, "legacy anchorDate default");

        // Validation rejects invalid date/interval fields.
        assertDecodeFails(
                "{\"schemaVersion\":1,\"settings\":{},\"alarms\":[{\"hour\":8,\"minute\":0,\"targetDate\":\"2026-02-30\"}]}",
                BackupFormatException.Reason.INVALID_SCHEMA,
                "invalid targetDate");
        assertDecodeFails(
                "{\"schemaVersion\":1,\"settings\":{},\"alarms\":[{\"hour\":8,\"minute\":0,\"repeatMode\":4,\"intervalDays\":1,\"anchorDate\":\"2026-06-01\"}]}",
                BackupFormatException.Reason.INVALID_SCHEMA,
                "intervalDays below minimum");
        assertDecodeFails(
                "{\"schemaVersion\":1,\"settings\":{},\"alarms\":[{\"hour\":8,\"minute\":0,\"repeatMode\":4,\"intervalDays\":3}]}",
                BackupFormatException.Reason.INVALID_SCHEMA,
                "missing anchorDate for interval alarm");
        assertDecodeFails(
                "{\"schemaVersion\":1,\"settings\":{},\"alarms\":[{\"hour\":8,\"minute\":0,\"repeatMode\":5}]}",
                BackupFormatException.Reason.INVALID_SCHEMA,
                "repeatMode out of range");

        // Verify post-restore reconciliation schedules exact nextTriggerAtMs for targetDate & interval alarms.
        InMemoryPersistence persistence = new InMemoryPersistence();
        SynchronizedAlarmScheduleStore store = new SynchronizedAlarmScheduleStore(persistence);
        store.applyBackupImportAtomically(
                decoded.alarms, ImportMode.REPLACE, Collections.emptyList(), uri -> true, "Default Alarm Sound");

        ZoneId utc = ZoneId.of("UTC");
        long nowMs = Instant.parse("2026-06-02T09:00:00Z").toEpochMilli();
        AlarmScheduleReconciler reconciler = new AlarmScheduleReconciler(
                store,
                new DefaultNextOccurrenceCalculator(date -> date.getDayOfWeek().getValue() <= 5),
                noopGateway(),
                () -> nowMs,
                () -> utc);
        ReconcileReport report = reconciler.reconcile(ReconcileReason.BACKUP_RESTORED);
        AlarmDeliveryTestSupport.assertTrue(report.completed, "reconcile completed for #29 alarms");

        long expectedTargetMs = ZonedDateTime.of(
                LocalDateTime.of(LocalDate.of(2026, 7, 10), LocalTime.of(8, 15)), utc)
                .toInstant().toEpochMilli();
        long expectedIntervalMs = ZonedDateTime.of(
                LocalDateTime.of(LocalDate.of(2026, 6, 4), LocalTime.of(7, 45)), utc)
                .toInstant().toEpochMilli();
        AlarmDeliveryTestSupport.assertEquals(
                expectedTargetMs,
                store.findById(501L).nextTriggerAtMs,
                "restored targetDate alarm scheduled on exact target date");
        AlarmDeliveryTestSupport.assertEquals(
                expectedIntervalMs,
                store.findById(503L).nextTriggerAtMs,
                "restored custom interval alarm scheduled on anchor + intervalDays");
    }

    private static void concurrentMergePreservesAdditionsEditsClaimsAndOutcomes() throws Exception {
        InMemoryPersistence persistence = new InMemoryPersistence();
        SynchronizedAlarmScheduleStore store = new SynchronizedAlarmScheduleStore(persistence);

        StoredAlarm existingToEdit = new StoredAlarm(
                10L, 7, 0, true, 0, 0, "Original", false,
                null, "Default Alarm Sound", true,
                Collections.emptySet(), 1_800_000_000_000L, 1L, "10:1:1800000000000", "",
                MissedState.NONE, "");
        StoredAlarm existingToClaim = new StoredAlarm(
                11L, 8, 0, true, 1, 0x3E, "Ringing", false,
                null, "Default Alarm Sound", true,
                Collections.emptySet(), 1_800_000_060_000L, 2L, "11:2:1800000060000", "",
                MissedState.NONE, "");
        store.save(existingToEdit);
        store.save(existingToClaim);
        MissedAlarmOutcome pendingOutcome = MissedAlarmOutcome.create(
                existingToEdit, MissedState.MISSED_ONCE, 1_800_000_000_500L);
        store.applyMissedTransition(pendingOutcome, null, false);

        StoredAlarm imported = new StoredAlarm(
                10L, 6, 15, true, 0, 0, "Imported", false,
                "content://media/custom/1", "Custom", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "");

        CountDownLatch inRingtoneIo = new CountDownLatch(1);
        CountDownLatch concurrentWritesDone = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<ImportCommitResult> importFuture = executor.submit(() -> {
                // External ringtone I/O runs outside the store lock.
                Map<String, Boolean> availability = AlarmBackupCodec.resolveRingtoneAvailability(
                        Collections.singletonList(imported), uri -> {
                            inRingtoneIo.countDown();
                            try {
                                concurrentWritesDone.await(5, TimeUnit.SECONDS);
                            } catch (InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                            }
                            return true;
                        });
                return store.applyBackupImportAtomically(
                        Collections.singletonList(imported),
                        ImportMode.MERGE,
                        null,
                        uri -> Boolean.TRUE.equals(availability.get(uri)),
                        "Default Alarm Sound");
            });

            AlarmDeliveryTestSupport.assertTrue(
                    inRingtoneIo.await(5, TimeUnit.SECONDS), "ringtone I/O started outside lock");

            // While ringtone I/O is blocked outside the lock, concurrent writers must NOT block
            // and their mutations must survive the MERGE commit.
            StoredAlarm edited = new StoredAlarm(
                    10L, 7, 45, true, 0, 0, "Edited Concurrently", false,
                    null, "Default Alarm Sound", true,
                    Collections.emptySet(), 1_800_000_120_000L, 2L, "10:2:1800000120000", "",
                    MissedState.NONE, "");
            StoredAlarm added = new StoredAlarm(
                    500L, 21, 0, true, 0, 0, "Added Concurrently", false,
                    null, "Default Alarm Sound", true,
                    Collections.emptySet(), 1_800_000_180_000L, 1L, "500:1:1800000180000", "",
                    MissedState.NONE, "");
            store.save(edited);
            store.save(added);
            ClaimResult claimResult = store.claimOccurrence(
                    11L, "11:2:1800000060000", 1_800_000_060_000L, "2026-06-01");
            AlarmDeliveryTestSupport.assertEquals(ClaimResult.CLAIMED, claimResult, "concurrent claim succeeded");
            concurrentWritesDone.countDown();

            ImportCommitResult commitResult = importFuture.get(5, TimeUnit.SECONDS);
            AlarmDeliveryTestSupport.assertTrue(commitResult.committed, "merge committed");
            AlarmDeliveryTestSupport.assertFalse(commitResult.conflictDetected, "merge never conflicts");

            List<StoredAlarm> finalAlarms = store.loadAll();
            AlarmDeliveryTestSupport.assertEquals(4, finalAlarms.size(), "3 concurrent/existing + 1 imported");
            AlarmDeliveryTestSupport.assertEquals(
                    "Edited Concurrently", store.findById(10L).label, "concurrent edit preserved");
            AlarmDeliveryTestSupport.assertEquals(
                    45, store.findById(10L).minute, "concurrent edit time preserved");
            AlarmDeliveryTestSupport.assertEquals(
                    "11:2:1800000060000",
                    store.findById(11L).lastClaimedOccurrenceId,
                    "concurrent claim preserved");
            AlarmDeliveryTestSupport.assertEquals(
                    "Added Concurrently", store.findById(500L).label, "concurrently added alarm preserved");
            AlarmDeliveryTestSupport.assertEquals(
                    1, store.loadPendingMissedOutcomes().size(), "merge preserves pending missed outcomes");
        } finally {
            executor.shutdownNow();
        }
    }

    private static void concurrentReplaceDetectsConflictAndRequiresReconfirmation() {
        InMemoryPersistence persistence = new InMemoryPersistence();
        SynchronizedAlarmScheduleStore store = new SynchronizedAlarmScheduleStore(persistence);

        StoredAlarm initial = new StoredAlarm(
                10L, 7, 0, true, 0, 0, "Initial", false,
                null, "Default Alarm Sound", true,
                Collections.emptySet(), 1_800_000_000_000L, 1L, "10:1:1800000000000", "",
                MissedState.NONE, "");
        store.save(initial);
        List<StoredAlarm> confirmedSnapshot = store.loadAll();

        // Concurrently add another alarm after user opened Replace prompt.
        StoredAlarm concurrentAdd = new StoredAlarm(
                20L, 9, 0, true, 0, 0, "Concurrent New", false,
                null, "Default Alarm Sound", true,
                Collections.emptySet(), 1_800_000_060_000L, 1L, "20:1:1800000060000", "",
                MissedState.NONE, "");
        store.save(concurrentAdd);
        store.applyMissedTransition(
                MissedAlarmOutcome.create(initial, MissedState.MISSED_ONCE, 1_800_000_000_500L),
                null, false);

        StoredAlarm imported = new StoredAlarm(
                99L, 6, 0, true, 0, 0, "Backup Alarm", false,
                null, "Default Alarm Sound", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "");

        ImportCommitResult firstAttempt = store.applyBackupImportAtomically(
                Collections.singletonList(imported),
                ImportMode.REPLACE,
                confirmedSnapshot,
                uri -> true,
                "Default Alarm Sound");
        AlarmDeliveryTestSupport.assertTrue(firstAttempt.conflictDetected, "replace detects concurrent add");
        AlarmDeliveryTestSupport.assertFalse(firstAttempt.committed, "conflicting replace does not commit");
        AlarmDeliveryTestSupport.assertEquals(2, store.loadAll().size(), "existing alarms untouched on conflict");
        AlarmDeliveryTestSupport.assertEquals(
                1, store.loadPendingMissedOutcomes().size(), "missed outcomes untouched on conflict");
        AlarmDeliveryTestSupport.assertEquals(
                2, firstAttempt.previousAlarms.size(), "conflict returns refreshed snapshot");

        // User re-confirms Replace with the refreshed snapshot.
        ImportCommitResult secondAttempt = store.applyBackupImportAtomically(
                Collections.singletonList(imported),
                ImportMode.REPLACE,
                firstAttempt.previousAlarms,
                uri -> true,
                "Default Alarm Sound");
        AlarmDeliveryTestSupport.assertTrue(secondAttempt.committed, "re-confirmed replace commits");
        AlarmDeliveryTestSupport.assertFalse(secondAttempt.conflictDetected, "no conflict on fresh snapshot");
        AlarmDeliveryTestSupport.assertEquals(1, store.loadAll().size(), "store now has only imported alarm");
        AlarmDeliveryTestSupport.assertEquals(99L, store.loadAll().get(0).id, "imported alarm stored");
        AlarmDeliveryTestSupport.assertEquals(
                0, store.loadPendingMissedOutcomes().size(), "replace clears missed outcomes on commit");
    }

    private static void concurrentCleanInstallReplaceDetectsNewlyAddedAlarm() {
        InMemoryPersistence persistence = new InMemoryPersistence();
        SynchronizedAlarmScheduleStore store = new SynchronizedAlarmScheduleStore(persistence);
        List<StoredAlarm> emptySnapshot = store.loadAll();

        // A new alarm is added before the clean-install direct REPLACE executes.
        StoredAlarm newlyAdded = new StoredAlarm(
                77L, 10, 0, true, 0, 0, "Added While Importing", false,
                null, "Default Alarm Sound", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "");
        store.save(newlyAdded);

        StoredAlarm imported = new StoredAlarm(
                88L, 6, 30, true, 0, 0, "Backup Alarm", false,
                null, "Default Alarm Sound", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "");

        ImportCommitResult result = store.applyBackupImportAtomically(
                Collections.singletonList(imported),
                ImportMode.REPLACE,
                emptySnapshot,
                uri -> true,
                "Default Alarm Sound");
        AlarmDeliveryTestSupport.assertTrue(
                result.conflictDetected, "clean-install replace detects concurrently added alarm");
        AlarmDeliveryTestSupport.assertFalse(result.committed, "clean-install replace aborts on conflict");
        AlarmDeliveryTestSupport.assertEquals(
                1, store.loadAll().size(), "concurrently added alarm is not overwritten");
        AlarmDeliveryTestSupport.assertEquals(77L, store.loadAll().get(0).id, "added alarm retained");
    }

    private static void multiThreadedWritersAndMergeImportsLoseNoAlarms() throws Exception {
        InMemoryPersistence persistence = new InMemoryPersistence();
        SynchronizedAlarmScheduleStore store = new SynchronizedAlarmScheduleStore(persistence);
        int writerCount = 20;
        int importCount = 10;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            Future<?> writerFuture = pool.submit(() -> {
                try {
                    start.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                for (int i = 1; i <= writerCount; i++) {
                    store.save(new StoredAlarm(
                            1000L + i, i % 24, i % 60, true, 0, 0, "Writer " + i, false,
                            null, "Default Alarm Sound", true,
                            Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, ""));
                }
            });
            Future<?> importerFuture = pool.submit(() -> {
                try {
                    start.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                for (int i = 1; i <= importCount; i++) {
                    StoredAlarm imported = new StoredAlarm(
                            2000L + i, (i + 5) % 24, i % 60, true, 0, 0, "Imported " + i, false,
                            null, "Default Alarm Sound", true,
                            Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "");
                    ImportCommitResult res = store.applyBackupImportAtomically(
                            Collections.singletonList(imported),
                            ImportMode.MERGE,
                            null,
                            uri -> true,
                            "Default Alarm Sound");
                    if (!res.committed) {
                        throw new AssertionError("MERGE import failed to commit");
                    }
                }
            });
            start.countDown();
            writerFuture.get(10, TimeUnit.SECONDS);
            importerFuture.get(10, TimeUnit.SECONDS);

            List<StoredAlarm> all = store.loadAll();
            AlarmDeliveryTestSupport.assertEquals(
                    writerCount + importCount, all.size(), "zero alarms lost under concurrent writes and MERGE");
            for (int i = 1; i <= writerCount; i++) {
                AlarmDeliveryTestSupport.assertTrue(
                        store.findById(1000L + i) != null, "writer alarm " + i + " survived");
            }
            for (int i = 1; i <= importCount; i++) {
                AlarmDeliveryTestSupport.assertTrue(
                        store.findById(2000L + i) != null, "imported alarm " + i + " survived");
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private static void audioHapticsRoundTripDeduplicationAndSnapshotComparison() throws Exception {
        StoredAlarm base = new StoredAlarm(
                501L, 7, 15, true, 1, 0x1F, "Crescendo Alarm", false,
                null, "Default Alarm Sound", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "")
                .withAudioHaptics(30, 80, "HEARTBEAT", 70);

        // 1. Round-trip encode/decode preserves inherit (-1), explicit off (0), explicit 0..300s
        //    values from #58, and all target volume / vibration parameters.
        StoredAlarm inheritAlarm = new StoredAlarm(
                502L, 7, 30, true, 1, 0x1F, "Inherit Global", false,
                null, "Default Alarm Sound", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "")
                .withAudioHaptics(CrescendoPolicy.USE_GLOBAL_DEFAULT, 65, "WAVE", 55);
        StoredAlarm explicitOffAlarm = new StoredAlarm(
                503L, 7, 30, true, 1, 0x1F, "Explicit Off", false,
                null, "Default Alarm Sound", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "")
                .withAudioHaptics(CrescendoPolicy.OFF_SECONDS, 65, "WAVE", 55);
        StoredAlarm maxExplicitAlarm = new StoredAlarm(
                504L, 8, 0, true, 1, 0x1F, "Max 300s Ramp", false,
                "content://media/missing/audio/99", "Missing Tone", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "")
                .withAudioHaptics(300, 85, "STACCATO", 90);

        BackupDocument encodedDoc = new BackupDocument(
                AlarmBackupCodec.SCHEMA_VERSION,
                1_750_000_000_000L,
                sampleSettings(),
                Arrays.asList(base, inheritAlarm, explicitOffAlarm, maxExplicitAlarm));
        BackupDocument decodedDoc = AlarmBackupCodec.decode(AlarmBackupCodec.encode(encodedDoc));
        AlarmDeliveryTestSupport.assertEquals(4, decodedDoc.alarms.size(), "decoded audio/haptics count");
        StoredAlarm decoded = decodedDoc.alarms.get(0);
        AlarmDeliveryTestSupport.assertEquals(30, decoded.crescendoSeconds, "decoded crescendoSeconds");
        AlarmDeliveryTestSupport.assertEquals(80, decoded.targetVolumePercent, "decoded targetVolumePercent");
        AlarmDeliveryTestSupport.assertEquals("HEARTBEAT", decoded.vibrationPattern, "decoded vibrationPattern");
        AlarmDeliveryTestSupport.assertEquals(70, decoded.vibrationIntensity, "decoded vibrationIntensity");

        StoredAlarm decodedInherit = decodedDoc.alarms.get(1);
        StoredAlarm decodedExplicitOff = decodedDoc.alarms.get(2);
        StoredAlarm decodedMaxExplicit = decodedDoc.alarms.get(3);
        AlarmDeliveryTestSupport.assertEquals(
                CrescendoPolicy.USE_GLOBAL_DEFAULT,
                decodedInherit.crescendoSeconds,
                "inherit (-1) survives encode/decode");
        AlarmDeliveryTestSupport.assertEquals(65, decodedInherit.targetVolumePercent, "inherit volume");
        AlarmDeliveryTestSupport.assertEquals("WAVE", decodedInherit.vibrationPattern, "inherit pattern");
        AlarmDeliveryTestSupport.assertEquals(55, decodedInherit.vibrationIntensity, "inherit intensity");
        AlarmDeliveryTestSupport.assertEquals(
                CrescendoPolicy.OFF_SECONDS,
                decodedExplicitOff.crescendoSeconds,
                "explicit off (0) survives encode/decode");
        AlarmDeliveryTestSupport.assertEquals(
                300,
                decodedMaxExplicit.crescendoSeconds,
                "explicit 300s crescendo from #58 survives encode/decode");
        AlarmDeliveryTestSupport.assertEquals(85, decodedMaxExplicit.targetVolumePercent, "300s volume");
        AlarmDeliveryTestSupport.assertEquals("STACCATO", decodedMaxExplicit.vibrationPattern, "300s pattern");
        AlarmDeliveryTestSupport.assertEquals(90, decodedMaxExplicit.vibrationIntensity, "300s intensity");

        // Ringtone fallback + ID remap preserve crescendo (0..300), target volume, and vibration params.
        MergeResult fallbackMerge = AlarmBackupCodec.mergeAlarmsWithReport(
                Collections.singletonList(base.withAudioHaptics(45, 50, "CONTINUOUS", 20)),
                Collections.singletonList(new StoredAlarm(
                        base.id, 8, 0, true, 1, 0x1F, "Max 300s Ramp", false,
                        "content://media/missing/audio/99", "Missing Tone", true,
                        Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "")
                        .withAudioHaptics(300, 85, "STACCATO", 90)),
                ImportMode.MERGE,
                uri -> false,
                "Default Alarm Sound");
        AlarmDeliveryTestSupport.assertEquals(1, fallbackMerge.ringtoneFallbackCount, "fallback count");
        AlarmDeliveryTestSupport.assertEquals(2, fallbackMerge.alarms.size(), "merged with remap");
        StoredAlarm remappedMax = fallbackMerge.alarms.get(1);
        AlarmDeliveryTestSupport.assertTrue(remappedMax.id != base.id, "colliding id remapped");
        AlarmDeliveryTestSupport.assertEquals(null, remappedMax.ringtoneUri, "missing tone fell back");
        AlarmDeliveryTestSupport.assertEquals(300, remappedMax.crescendoSeconds, "300s preserved across fallback");
        AlarmDeliveryTestSupport.assertEquals(85, remappedMax.targetVolumePercent, "volume preserved across fallback");
        AlarmDeliveryTestSupport.assertEquals("STACCATO", remappedMax.vibrationPattern, "pattern preserved across fallback");
        AlarmDeliveryTestSupport.assertEquals(90, remappedMax.vibrationIntensity, "intensity preserved across fallback");

        // 2. MERGE deduplicates exact match (including all four audio/haptics fields).
        MergeResult exactMerge = AlarmBackupCodec.mergeAlarmsWithReport(
                Collections.singletonList(base),
                Collections.singletonList(decoded),
                ImportMode.MERGE,
                uri -> true,
                "Default Alarm Sound");
        AlarmDeliveryTestSupport.assertEquals(
                1, exactMerge.alarms.size(), "identical audio/haptics alarm is deduplicated");

        // 3. Inherit (-1) and explicit off (0) are strictly distinct in MERGE and REPLACE snapshots.
        StoredAlarm baseInherit = base.withAudioHaptics(CrescendoPolicy.USE_GLOBAL_DEFAULT, 80, "HEARTBEAT", 70);
        StoredAlarm baseExplicitOff = base.withAudioHaptics(CrescendoPolicy.OFF_SECONDS, 80, "HEARTBEAT", 70);
        MergeResult inheritVsOffMerge = AlarmBackupCodec.mergeAlarmsWithReport(
                Collections.singletonList(baseInherit),
                Collections.singletonList(baseExplicitOff),
                ImportMode.MERGE,
                uri -> true,
                "Default Alarm Sound");
        AlarmDeliveryTestSupport.assertEquals(
                2, inheritVsOffMerge.alarms.size(), "MERGE must not deduplicate inherit (-1) vs explicit off (0)");
        AlarmDeliveryTestSupport.assertEquals(
                CrescendoPolicy.USE_GLOBAL_DEFAULT, inheritVsOffMerge.alarms.get(0).crescendoSeconds, "inherit kept");
        AlarmDeliveryTestSupport.assertEquals(
                CrescendoPolicy.OFF_SECONDS, inheritVsOffMerge.alarms.get(1).crescendoSeconds, "explicit off kept");
        AlarmDeliveryTestSupport.assertFalse(
                AlarmBackupCodec.hasSameAlarmState(
                        Collections.singletonList(baseInherit),
                        Collections.singletonList(baseExplicitOff)),
                "hasSameAlarmState must distinguish inherit (-1) from explicit off (0)");
        {
            InMemoryPersistence persistence = new InMemoryPersistence();
            SynchronizedAlarmScheduleStore store = new SynchronizedAlarmScheduleStore(persistence);
            store.save(baseInherit);
            List<StoredAlarm> confirmedSnapshot = store.loadAll();
            store.save(baseExplicitOff);
            ImportCommitResult conflictResult = store.applyBackupImportAtomically(
                    Collections.singletonList(base),
                    ImportMode.REPLACE,
                    confirmedSnapshot,
                    uri -> true,
                    "Default Alarm Sound");
            AlarmDeliveryTestSupport.assertTrue(
                    conflictResult.conflictDetected,
                    "REPLACE must detect concurrent switch from inherit (-1) to explicit off (0)");
            AlarmDeliveryTestSupport.assertFalse(
                    conflictResult.committed,
                    "REPLACE must not commit when inherit (-1) changed to explicit off (0)");
        }

        // 4. Differing in any of the four audio/haptics parameters must NOT be deduplicated
        //    and must be detected by hasSameAlarmState / REPLACE conflict detection.
        StoredAlarm diffCrescendo = base.withAudioHaptics(60, 80, "HEARTBEAT", 70);
        StoredAlarm diffVolume = base.withAudioHaptics(30, 95, "HEARTBEAT", 70);
        StoredAlarm diffPattern = base.withAudioHaptics(30, 80, "WAVE", 70);
        StoredAlarm diffIntensity = base.withAudioHaptics(30, 80, "HEARTBEAT", 40);

        List<StoredAlarm> variants = Arrays.asList(diffCrescendo, diffVolume, diffPattern, diffIntensity);
        String[] variantNames = {"crescendoSeconds", "targetVolumePercent", "vibrationPattern", "vibrationIntensity"};
        for (int i = 0; i < variants.size(); i++) {
            StoredAlarm variant = variants.get(i);
            String name = variantNames[i];

            MergeResult mergeResult = AlarmBackupCodec.mergeAlarmsWithReport(
                    Collections.singletonList(base),
                    Collections.singletonList(variant),
                    ImportMode.MERGE,
                    uri -> true,
                    "Default Alarm Sound");
            AlarmDeliveryTestSupport.assertEquals(
                    2, mergeResult.alarms.size(),
                    "MERGE must not deduplicate when " + name + " differs");
            AlarmDeliveryTestSupport.assertTrue(
                    mergeResult.alarms.get(1).id != base.id,
                    "non-duplicate variant with differing " + name + " receives new ID");

            AlarmDeliveryTestSupport.assertFalse(
                    AlarmBackupCodec.hasSameAlarmState(
                            Collections.singletonList(base),
                            Collections.singletonList(variant)),
                    "hasSameAlarmState must detect change in " + name);

            InMemoryPersistence persistence = new InMemoryPersistence();
            SynchronizedAlarmScheduleStore store = new SynchronizedAlarmScheduleStore(persistence);
            store.save(base);
            List<StoredAlarm> confirmedSnapshot = store.loadAll();
            // Concurrent edit changes only this single audio/haptic parameter.
            store.save(variant);

            ImportCommitResult conflictResult = store.applyBackupImportAtomically(
                    Collections.singletonList(base),
                    ImportMode.REPLACE,
                    confirmedSnapshot,
                    uri -> true,
                    "Default Alarm Sound");
            AlarmDeliveryTestSupport.assertTrue(
                    conflictResult.conflictDetected,
                    "REPLACE must detect concurrent edit to " + name);
            AlarmDeliveryTestSupport.assertFalse(
                    conflictResult.committed,
                    "REPLACE must not commit when " + name + " changed concurrently");
        }
    }

    private static void resolveRingtoneAvailabilityMemoizesFiftyAlarmsAcrossThreeCustomUris() {
        String[] customUris = {
                "content://media/external/audio/media/101",
                "content://media/external/audio/media/102",
                "content://media/external/audio/media/103"
        };
        List<StoredAlarm> imported = new ArrayList<>(50);
        int unavailableExpected = 0;
        for (int i = 0; i < 50; i++) {
            String uri;
            if (i == 0) {
                uri = null;
            } else if (i == 1) {
                uri = AlarmBackupCodec.SILENT_RINGTONE_URI;
            } else {
                uri = customUris[(i - 2) % customUris.length];
                if (customUris[2].equals(uri)) {
                    unavailableExpected++;
                }
            }
            imported.add(new StoredAlarm(
                    5000L + i,
                    (7 + (i / 5)) % 24,
                    (i * 3) % 60,
                    true,
                    1,
                    0x1F,
                    "Memoized " + i,
                    false,
                    uri,
                    "Tone " + i,
                    true,
                    Collections.emptySet(),
                    0L,
                    0L,
                    "",
                    "",
                    MissedState.NONE,
                    ""));
        }

        AtomicInteger resolverCalls = new AtomicInteger();
        Map<String, Boolean> availability = AlarmBackupCodec.resolveRingtoneAvailability(
                imported,
                uri -> {
                    resolverCalls.incrementAndGet();
                    return !customUris[2].equals(uri);
                });

        AlarmDeliveryTestSupport.assertEquals(
                3,
                resolverCalls.get(),
                "50 alarms sharing 3 custom URIs must invoke ringtone availability check exactly 3 times");
        AlarmDeliveryTestSupport.assertEquals(
                3, availability.size(), "memoized availability map has 3 entries");
        AlarmDeliveryTestSupport.assertTrue(
                Boolean.TRUE.equals(availability.get(customUris[0])), "uri 1 available");
        AlarmDeliveryTestSupport.assertTrue(
                Boolean.TRUE.equals(availability.get(customUris[1])), "uri 2 available");
        AlarmDeliveryTestSupport.assertTrue(
                Boolean.FALSE.equals(availability.get(customUris[2])), "uri 3 unavailable");

        MergeResult merged = AlarmBackupCodec.mergeAlarmsWithReport(
                Collections.emptyList(),
                imported,
                ImportMode.REPLACE,
                uri -> Boolean.TRUE.equals(availability.get(uri)),
                "Default Alarm Sound");
        AlarmDeliveryTestSupport.assertEquals(50, merged.alarms.size(), "all 50 alarms merged");
        AlarmDeliveryTestSupport.assertEquals(
                unavailableExpected,
                merged.ringtoneFallbackCount,
                "fallback count matches alarms referencing unavailable custom URI");
    }

    private static void snoozeOverridesSnapshotComparisonAndReplaceConflictDetection()
            throws Exception {
        StoredAlarm base = new StoredAlarm(
                601L, 7, 30, true, AlarmDeliveryModels.REPEAT_ONCE, 0, "Snooze Guard", false,
                null, "Default Alarm Sound", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "",
                "2026-11-01", 0, "")
                .withSnoozeOverrides(Integer.valueOf(15), Integer.valueOf(3))
                .withAudioHaptics(30, 80, "HEARTBEAT", 70);

        StoredAlarm same = AlarmBackupCodec.sanitizeAlarm(base);
        AlarmDeliveryTestSupport.assertTrue(
                AlarmBackupCodec.hasSameAlarmState(
                        Collections.singletonList(base),
                        Collections.singletonList(same)),
                "hasSameAlarmState matches when per-alarm snooze overrides are identical");

        StoredAlarm diffInterval = base.withSnoozeOverrides(Integer.valueOf(20), Integer.valueOf(3));
        StoredAlarm clearedInterval = base.withSnoozeOverrides(null, Integer.valueOf(3));
        StoredAlarm diffMaxCount = base.withSnoozeOverrides(Integer.valueOf(15), Integer.valueOf(0));
        StoredAlarm clearedMaxCount = base.withSnoozeOverrides(Integer.valueOf(15), null);

        List<StoredAlarm> variants = Arrays.asList(
                diffInterval, clearedInterval, diffMaxCount, clearedMaxCount);
        String[] variantNames = {
                "snoozeIntervalMinutes(15->20)",
                "snoozeIntervalMinutes(15->null)",
                "snoozeMaxCount(3->0)",
                "snoozeMaxCount(3->null)"
        };
        for (int i = 0; i < variants.size(); i++) {
            StoredAlarm variant = variants.get(i);
            String name = variantNames[i];

            AlarmDeliveryTestSupport.assertFalse(
                    AlarmBackupCodec.hasSameAlarmState(
                            Collections.singletonList(base),
                            Collections.singletonList(variant)),
                    "hasSameAlarmState must detect change in " + name);

            InMemoryPersistence persistence = new InMemoryPersistence();
            SynchronizedAlarmScheduleStore store = new SynchronizedAlarmScheduleStore(persistence);
            store.save(base);
            List<StoredAlarm> confirmedSnapshot = store.loadAll();
            // Concurrent edit changes only a per-alarm snooze override field.
            store.save(variant);

            ImportCommitResult conflictResult = store.applyBackupImportAtomically(
                    Collections.singletonList(base),
                    ImportMode.REPLACE,
                    confirmedSnapshot,
                    uri -> true,
                    "Default Alarm Sound");
            AlarmDeliveryTestSupport.assertTrue(
                    conflictResult.conflictDetected,
                    "REPLACE must detect concurrent edit to " + name);
            AlarmDeliveryTestSupport.assertFalse(
                    conflictResult.committed,
                    "REPLACE must not commit when " + name + " changed concurrently");
            AlarmDeliveryTestSupport.assertEquals(
                    variant.snoozeIntervalMinutes,
                    store.findById(601L).snoozeIntervalMinutes,
                    "concurrent snoozeIntervalMinutes untouched on conflict for " + name);
            AlarmDeliveryTestSupport.assertEquals(
                    variant.snoozeMaxCount,
                    store.findById(601L).snoozeMaxCount,
                    "concurrent snoozeMaxCount untouched on conflict for " + name);

            // Re-confirming with refreshed snapshot succeeds and commits atomically.
            ImportCommitResult retryResult = store.applyBackupImportAtomically(
                    Collections.singletonList(base),
                    ImportMode.REPLACE,
                    conflictResult.previousAlarms,
                    uri -> true,
                    "Default Alarm Sound");
            AlarmDeliveryTestSupport.assertTrue(
                    retryResult.committed,
                    "re-confirmed REPLACE commits after " + name);
            AlarmDeliveryTestSupport.assertFalse(
                    retryResult.conflictDetected,
                    "re-confirmed REPLACE has no conflict after " + name);
        }

        // Verify BackupSettings 12-arg round-trip preserves both ringTimeoutMinutes and cached dates.
        Set<String> cachedHolidays = new LinkedHashSet<>(Arrays.asList("2026-10-01", "2026-10-02"));
        Set<String> cachedWorkdays = new LinkedHashSet<>(Collections.singletonList("2026-10-10"));
        BackupSettings combinedSettings = new BackupSettings(
                AlarmBackupCodec.LANG_ZH,
                true,
                30,
                10,
                3,
                25,
                false,
                true,
                "https://example.com/holidays.json",
                AlarmBackupCodec.defaultNapPresets(),
                cachedHolidays,
                cachedWorkdays);
        BackupDocument doc = new BackupDocument(
                AlarmBackupCodec.SCHEMA_VERSION,
                1_755_000_000_000L,
                combinedSettings,
                Collections.singletonList(base));
        BackupDocument decoded = AlarmBackupCodec.decode(AlarmBackupCodec.encode(doc));
        AlarmDeliveryTestSupport.assertEquals(
                25, decoded.settings.ringTimeoutMinutes, "12-arg round-trip preserves ringTimeoutMinutes");
        AlarmDeliveryTestSupport.assertEquals(
                cachedHolidays, decoded.settings.cachedHolidayDates, "12-arg round-trip preserves cachedHolidayDates");
        AlarmDeliveryTestSupport.assertEquals(
                cachedWorkdays, decoded.settings.cachedWorkdayDates, "12-arg round-trip preserves cachedWorkdayDates");
    }

    private static AlarmRegistrationGateway noopGateway() {
        return new AlarmRegistrationGateway() {
            @Override public Registration schedule(StoredAlarm alarm) {
                return new Registration(alarm.id, alarm.occurrenceId, alarm.nextTriggerAtMs,
                        RegistrationMode.EXACT_ALARM_CLOCK, 1, "act", "uri", "");
            }
            @Override public void cancel(long alarmId) {}
            @Override public void scheduleAdvanceNotification(StoredAlarm alarm, long triggerAtMs) {}
            @Override public void cancelAdvanceNotification(long alarmId) {}
        };
    }

    private static final class InMemoryPersistence implements SynchronizedAlarmScheduleStore.Persistence {
        private List<StoredAlarm> alarms = new ArrayList<>();
        private List<MissedAlarmOutcome> outcomes = new ArrayList<>();

        @Override public List<StoredAlarm> readAlarms() { return new ArrayList<>(alarms); }
        @Override public void writeAlarms(List<StoredAlarm> next) { alarms = new ArrayList<>(next); }
        @Override public List<MissedAlarmOutcome> readOutcomes() { return new ArrayList<>(outcomes); }
        @Override public void writeOutcomes(List<MissedAlarmOutcome> next) { outcomes = new ArrayList<>(next); }
    }
}
