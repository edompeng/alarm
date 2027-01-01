package com.edom.alarm.core.scheduler;

import com.edom.alarm.core.audio.AlarmAudioCrescendo;
import com.edom.alarm.core.audio.HapticWaveformFactory;
import com.edom.alarm.core.challenge.MathChallenge;
import com.edom.alarm.core.challenge.RingingKeyPolicy;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedState;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;

/**
 * Framework-free versioned JSON backup serializer, validator, and alarm merge policy.
 *
 * <p>Exports durable alarm schedules and user settings while stripping transient runtime
 * delivery state ({@code missed_alarm_outcomes}, {@code next_trigger_at_ms},
 * {@code occurrence_id}, {@code last_claimed_occurrence_id}, {@code snooze_count}).
 */
public final class AlarmBackupCodec {
    public static final int SCHEMA_VERSION = 1;
    public static final int MAX_BACKUP_BYTES = 2 * 1024 * 1024;
    public static final String APP_ID = "com.edom.alarm";
    public static final String UNIT_MINUTES = "MINUTES";
    public static final String UNIT_HOURS = "HOURS";
    public static final String LANG_SYSTEM = "system";
    public static final String LANG_ZH = "zh";
    public static final String LANG_EN = "en";
    public static final int NAP_PRESET_COUNT = 4;
    public static final String SILENT_RINGTONE_URI = AlarmRingtoneMode.SILENT_RINGTONE_URI;

    private AlarmBackupCodec() {}

    public static boolean isSilentRingtone(String ringtoneUri) {
        return AlarmRingtoneMode.isSilent(ringtoneUri);
    }

    public enum ImportMode {
        MERGE,
        REPLACE
    }

    public static final class BackupFormatException extends Exception {
        public enum Reason {
            PAYLOAD_TOO_LARGE,
            MALFORMED_JSON,
            UNSUPPORTED_VERSION,
            INVALID_SCHEMA
        }

        public final Reason reason;

        public BackupFormatException(Reason reason, String message) {
            super(message);
            this.reason = Objects.requireNonNull(reason, "reason");
        }
    }

    public static final class NapPreset {
        public final int value;
        public final String unit;

        public NapPreset(int value, String unit) {
            boolean hours = UNIT_HOURS.equals(unit);
            if (!hours && !UNIT_MINUTES.equals(unit)) {
                throw new IllegalArgumentException("Invalid nap preset unit: " + unit);
            }
            if (!NapDuration.valid(value, hours)) {
                throw new IllegalArgumentException("Invalid nap preset duration: " + value + " " + unit);
            }
            this.value = value;
            this.unit = unit;
        }
    }

    public static final class BackupSettings {
        public final String language;
        public final boolean advanceNotificationEnabled;
        public final int advanceNotificationMinutes;
        public final int snoozeIntervalMinutes;
        public final int snoozeMaxCount;
        public final int ringTimeoutMinutes;
        public final boolean powerButtonDismissEnabled;
        public final String volumeKeyAction;
        public final boolean mathChallengeEnabled;
        public final int mathChallengeDifficulty;
        public final boolean deleteExpiredAlarmsEnabled;
        public final String holidaySyncUrl;
        public final List<NapPreset> quickNapPresets;
        public final Set<String> cachedHolidayDates;
        public final Set<String> cachedWorkdayDates;
        public final int crescendoSeconds;

        public BackupSettings(
                String language,
                boolean advanceNotificationEnabled,
                int advanceNotificationMinutes,
                int snoozeIntervalMinutes,
                int snoozeMaxCount,
                boolean powerButtonDismissEnabled,
                boolean deleteExpiredAlarmsEnabled,
                String holidaySyncUrl,
                List<NapPreset> quickNapPresets) {
            this(
                    language,
                    advanceNotificationEnabled,
                    advanceNotificationMinutes,
                    snoozeIntervalMinutes,
                    snoozeMaxCount,
                    RingTimeoutPolicy.DEFAULT_MINUTES,
                    powerButtonDismissEnabled,
                    deleteExpiredAlarmsEnabled,
                    holidaySyncUrl,
                    quickNapPresets,
                    Collections.emptySet(),
                    Collections.emptySet());
        }

        public BackupSettings(
                String language,
                boolean advanceNotificationEnabled,
                int advanceNotificationMinutes,
                int snoozeIntervalMinutes,
                int snoozeMaxCount,
                int ringTimeoutMinutes,
                boolean powerButtonDismissEnabled,
                boolean deleteExpiredAlarmsEnabled,
                String holidaySyncUrl,
                List<NapPreset> quickNapPresets) {
            this(
                    language,
                    advanceNotificationEnabled,
                    advanceNotificationMinutes,
                    snoozeIntervalMinutes,
                    snoozeMaxCount,
                    ringTimeoutMinutes,
                    powerButtonDismissEnabled,
                    RingingKeyPolicy.DEFAULT_VOLUME_ACTION,
                    MathChallenge.DEFAULT_ENABLED,
                    MathChallenge.DEFAULT_DIFFICULTY,
                    deleteExpiredAlarmsEnabled,
                    holidaySyncUrl,
                    quickNapPresets,
                    Collections.emptySet(),
                    Collections.emptySet(),
                    CrescendoPolicy.DEFAULT_SECONDS);
        }

        public BackupSettings(
                String language,
                boolean advanceNotificationEnabled,
                int advanceNotificationMinutes,
                int snoozeIntervalMinutes,
                int snoozeMaxCount,
                boolean powerButtonDismissEnabled,
                boolean deleteExpiredAlarmsEnabled,
                String holidaySyncUrl,
                List<NapPreset> quickNapPresets,
                int crescendoSeconds) {
            this(
                    language,
                    advanceNotificationEnabled,
                    advanceNotificationMinutes,
                    snoozeIntervalMinutes,
                    snoozeMaxCount,
                    RingTimeoutPolicy.DEFAULT_MINUTES,
                    powerButtonDismissEnabled,
                    deleteExpiredAlarmsEnabled,
                    holidaySyncUrl,
                    quickNapPresets,
                    Collections.emptySet(),
                    Collections.emptySet(),
                    crescendoSeconds);
        }

        public BackupSettings(
                String language,
                boolean advanceNotificationEnabled,
                int advanceNotificationMinutes,
                int snoozeIntervalMinutes,
                int snoozeMaxCount,
                boolean powerButtonDismissEnabled,
                boolean deleteExpiredAlarmsEnabled,
                String holidaySyncUrl,
                List<NapPreset> quickNapPresets,
                Set<String> cachedHolidayDates,
                Set<String> cachedWorkdayDates) {
            this(
                    language,
                    advanceNotificationEnabled,
                    advanceNotificationMinutes,
                    snoozeIntervalMinutes,
                    snoozeMaxCount,
                    RingTimeoutPolicy.DEFAULT_MINUTES,
                    powerButtonDismissEnabled,
                    RingingKeyPolicy.DEFAULT_VOLUME_ACTION,
                    MathChallenge.DEFAULT_ENABLED,
                    MathChallenge.DEFAULT_DIFFICULTY,
                    deleteExpiredAlarmsEnabled,
                    holidaySyncUrl,
                    quickNapPresets,
                    cachedHolidayDates,
                    cachedWorkdayDates,
                    CrescendoPolicy.DEFAULT_SECONDS);
        }

        public BackupSettings(
                String language,
                boolean advanceNotificationEnabled,
                int advanceNotificationMinutes,
                int snoozeIntervalMinutes,
                int snoozeMaxCount,
                int ringTimeoutMinutes,
                boolean powerButtonDismissEnabled,
                boolean deleteExpiredAlarmsEnabled,
                String holidaySyncUrl,
                List<NapPreset> quickNapPresets,
                Set<String> cachedHolidayDates,
                Set<String> cachedWorkdayDates) {
            this(
                    language,
                    advanceNotificationEnabled,
                    advanceNotificationMinutes,
                    snoozeIntervalMinutes,
                    snoozeMaxCount,
                    ringTimeoutMinutes,
                    powerButtonDismissEnabled,
                    RingingKeyPolicy.DEFAULT_VOLUME_ACTION,
                    MathChallenge.DEFAULT_ENABLED,
                    MathChallenge.DEFAULT_DIFFICULTY,
                    deleteExpiredAlarmsEnabled,
                    holidaySyncUrl,
                    quickNapPresets,
                    cachedHolidayDates,
                    cachedWorkdayDates,
                    CrescendoPolicy.DEFAULT_SECONDS);
        }

        public BackupSettings(
                String language,
                boolean advanceNotificationEnabled,
                int advanceNotificationMinutes,
                int snoozeIntervalMinutes,
                int snoozeMaxCount,
                boolean powerButtonDismissEnabled,
                String volumeKeyAction,
                boolean mathChallengeEnabled,
                int mathChallengeDifficulty,
                boolean deleteExpiredAlarmsEnabled,
                String holidaySyncUrl,
                List<NapPreset> quickNapPresets) {
            this(
                    language,
                    advanceNotificationEnabled,
                    advanceNotificationMinutes,
                    snoozeIntervalMinutes,
                    snoozeMaxCount,
                    RingTimeoutPolicy.DEFAULT_MINUTES,
                    powerButtonDismissEnabled,
                    volumeKeyAction,
                    mathChallengeEnabled,
                    mathChallengeDifficulty,
                    deleteExpiredAlarmsEnabled,
                    holidaySyncUrl,
                    quickNapPresets,
                    Collections.emptySet(),
                    Collections.emptySet(),
                    CrescendoPolicy.DEFAULT_SECONDS);
        }

        public BackupSettings(
                String language,
                boolean advanceNotificationEnabled,
                int advanceNotificationMinutes,
                int snoozeIntervalMinutes,
                int snoozeMaxCount,
                int ringTimeoutMinutes,
                boolean powerButtonDismissEnabled,
                boolean deleteExpiredAlarmsEnabled,
                String holidaySyncUrl,
                List<NapPreset> quickNapPresets,
                Set<String> cachedHolidayDates,
                Set<String> cachedWorkdayDates,
                int crescendoSeconds) {
            this(
                    language,
                    advanceNotificationEnabled,
                    advanceNotificationMinutes,
                    snoozeIntervalMinutes,
                    snoozeMaxCount,
                    ringTimeoutMinutes,
                    powerButtonDismissEnabled,
                    RingingKeyPolicy.DEFAULT_VOLUME_ACTION,
                    MathChallenge.DEFAULT_ENABLED,
                    MathChallenge.DEFAULT_DIFFICULTY,
                    deleteExpiredAlarmsEnabled,
                    holidaySyncUrl,
                    quickNapPresets,
                    cachedHolidayDates,
                    cachedWorkdayDates,
                    crescendoSeconds);
        }

        public BackupSettings(
                String language,
                boolean advanceNotificationEnabled,
                int advanceNotificationMinutes,
                int snoozeIntervalMinutes,
                int snoozeMaxCount,
                int ringTimeoutMinutes,
                boolean powerButtonDismissEnabled,
                String volumeKeyAction,
                boolean deleteExpiredAlarmsEnabled,
                String holidaySyncUrl,
                List<NapPreset> quickNapPresets,
                Set<String> cachedHolidayDates,
                Set<String> cachedWorkdayDates) {
            this(
                    language,
                    advanceNotificationEnabled,
                    advanceNotificationMinutes,
                    snoozeIntervalMinutes,
                    snoozeMaxCount,
                    ringTimeoutMinutes,
                    powerButtonDismissEnabled,
                    volumeKeyAction,
                    MathChallenge.DEFAULT_ENABLED,
                    MathChallenge.DEFAULT_DIFFICULTY,
                    deleteExpiredAlarmsEnabled,
                    holidaySyncUrl,
                    quickNapPresets,
                    cachedHolidayDates,
                    cachedWorkdayDates,
                    CrescendoPolicy.DEFAULT_SECONDS);
        }

        public BackupSettings(
                String language,
                boolean advanceNotificationEnabled,
                int advanceNotificationMinutes,
                int snoozeIntervalMinutes,
                int snoozeMaxCount,
                boolean powerButtonDismissEnabled,
                String volumeKeyAction,
                boolean mathChallengeEnabled,
                int mathChallengeDifficulty,
                boolean deleteExpiredAlarmsEnabled,
                String holidaySyncUrl,
                List<NapPreset> quickNapPresets,
                Set<String> cachedHolidayDates,
                Set<String> cachedWorkdayDates) {
            this(
                    language,
                    advanceNotificationEnabled,
                    advanceNotificationMinutes,
                    snoozeIntervalMinutes,
                    snoozeMaxCount,
                    RingTimeoutPolicy.DEFAULT_MINUTES,
                    powerButtonDismissEnabled,
                    volumeKeyAction,
                    mathChallengeEnabled,
                    mathChallengeDifficulty,
                    deleteExpiredAlarmsEnabled,
                    holidaySyncUrl,
                    quickNapPresets,
                    cachedHolidayDates,
                    cachedWorkdayDates,
                    CrescendoPolicy.DEFAULT_SECONDS);
        }

        public BackupSettings(
                String language,
                boolean advanceNotificationEnabled,
                int advanceNotificationMinutes,
                int snoozeIntervalMinutes,
                int snoozeMaxCount,
                int ringTimeoutMinutes,
                boolean powerButtonDismissEnabled,
                String volumeKeyAction,
                boolean mathChallengeEnabled,
                int mathChallengeDifficulty,
                boolean deleteExpiredAlarmsEnabled,
                String holidaySyncUrl,
                List<NapPreset> quickNapPresets,
                Set<String> cachedHolidayDates,
                Set<String> cachedWorkdayDates) {
            this(
                    language,
                    advanceNotificationEnabled,
                    advanceNotificationMinutes,
                    snoozeIntervalMinutes,
                    snoozeMaxCount,
                    ringTimeoutMinutes,
                    powerButtonDismissEnabled,
                    volumeKeyAction,
                    mathChallengeEnabled,
                    mathChallengeDifficulty,
                    deleteExpiredAlarmsEnabled,
                    holidaySyncUrl,
                    quickNapPresets,
                    cachedHolidayDates,
                    cachedWorkdayDates,
                    CrescendoPolicy.DEFAULT_SECONDS);
        }

        public BackupSettings(
                String language,
                boolean advanceNotificationEnabled,
                int advanceNotificationMinutes,
                int snoozeIntervalMinutes,
                int snoozeMaxCount,
                int ringTimeoutMinutes,
                boolean powerButtonDismissEnabled,
                String volumeKeyAction,
                boolean mathChallengeEnabled,
                int mathChallengeDifficulty,
                boolean deleteExpiredAlarmsEnabled,
                String holidaySyncUrl,
                List<NapPreset> quickNapPresets,
                Set<String> cachedHolidayDates,
                Set<String> cachedWorkdayDates,
                int crescendoSeconds) {
            this.language = validateLanguage(language);
            this.advanceNotificationEnabled = advanceNotificationEnabled;
            this.advanceNotificationMinutes = validateAdvanceMinutes(advanceNotificationMinutes);
            this.snoozeIntervalMinutes = validateSnoozeMinutes(snoozeIntervalMinutes);
            this.snoozeMaxCount = validateSnoozeLimit(snoozeMaxCount);
            this.ringTimeoutMinutes = validateRingTimeoutMinutes(ringTimeoutMinutes);
            this.powerButtonDismissEnabled = powerButtonDismissEnabled;
            this.volumeKeyAction =
                    RingingKeyPolicy.VolumeAction.fromPreference(volumeKeyAction).toPreference();
            this.mathChallengeEnabled = mathChallengeEnabled;
            this.mathChallengeDifficulty =
                    MathChallenge.normalizeDifficulty(mathChallengeDifficulty);
            this.deleteExpiredAlarmsEnabled = deleteExpiredAlarmsEnabled;
            this.holidaySyncUrl = validateHolidayUrl(holidaySyncUrl);
            if (quickNapPresets == null || quickNapPresets.size() != NAP_PRESET_COUNT) {
                throw new IllegalArgumentException("Expected " + NAP_PRESET_COUNT + " Quick Nap presets");
            }
            List<NapPreset> copy = new ArrayList<>(NAP_PRESET_COUNT);
            for (NapPreset preset : quickNapPresets) {
                copy.add(Objects.requireNonNull(preset, "preset"));
            }
            this.quickNapPresets = Collections.unmodifiableList(copy);
            Set<String> holidays = validateIsoDateSet(cachedHolidayDates, "cachedHolidayDates");
            Set<String> workdays = validateIsoDateSet(cachedWorkdayDates, "cachedWorkdayDates");
            for (String date : holidays) {
                if (workdays.contains(date)) {
                    throw new IllegalArgumentException(
                            "Overlapping date between cachedHolidayDates and cachedWorkdayDates: " + date);
                }
            }
            this.cachedHolidayDates = holidays;
            this.cachedWorkdayDates = workdays;
            this.crescendoSeconds = CrescendoPolicy.normalizeGlobalDefault(crescendoSeconds);
        }
    }

    public static final class MergeResult {
        public final List<StoredAlarm> alarms;
        public final int ringtoneFallbackCount;

        public MergeResult(List<StoredAlarm> alarms, int ringtoneFallbackCount) {
            this.alarms = Collections.unmodifiableList(new ArrayList<>(Objects.requireNonNull(alarms, "alarms")));
            this.ringtoneFallbackCount = Math.max(0, ringtoneFallbackCount);
        }
    }

    public static final class ImportCommitResult {
        public final boolean committed;
        public final boolean conflictDetected;
        public final List<StoredAlarm> previousAlarms;
        public final List<StoredAlarm> committedAlarms;
        public final int ringtoneFallbackCount;

        private ImportCommitResult(
                boolean committed,
                boolean conflictDetected,
                List<StoredAlarm> previousAlarms,
                List<StoredAlarm> committedAlarms,
                int ringtoneFallbackCount) {
            this.committed = committed;
            this.conflictDetected = conflictDetected;
            this.previousAlarms = Collections.unmodifiableList(
                    new ArrayList<>(Objects.requireNonNull(previousAlarms, "previousAlarms")));
            this.committedAlarms = Collections.unmodifiableList(
                    new ArrayList<>(Objects.requireNonNull(committedAlarms, "committedAlarms")));
            this.ringtoneFallbackCount = Math.max(0, ringtoneFallbackCount);
        }

        public static ImportCommitResult committed(
                List<StoredAlarm> previousAlarms,
                List<StoredAlarm> committedAlarms,
                int ringtoneFallbackCount) {
            return new ImportCommitResult(
                    true, false, previousAlarms, committedAlarms, ringtoneFallbackCount);
        }

        public static ImportCommitResult conflict(List<StoredAlarm> currentAlarms) {
            return new ImportCommitResult(
                    false, true, currentAlarms, currentAlarms, 0);
        }
    }

    public static final class BackupDocument {
        public final int schemaVersion;
        public final long exportedAtMs;
        public final BackupSettings settings;
        public final List<StoredAlarm> alarms;

        public BackupDocument(
                int schemaVersion,
                long exportedAtMs,
                BackupSettings settings,
                List<StoredAlarm> alarms) {
            if (schemaVersion != SCHEMA_VERSION) {
                throw new IllegalArgumentException("Unsupported schemaVersion: " + schemaVersion);
            }
            this.schemaVersion = schemaVersion;
            this.exportedAtMs = Math.max(0L, exportedAtMs);
            this.settings = Objects.requireNonNull(settings, "settings");
            Objects.requireNonNull(alarms, "alarms");
            List<StoredAlarm> sanitized = new ArrayList<>(alarms.size());
            for (StoredAlarm alarm : alarms) {
                StoredAlarm nonNull = Objects.requireNonNull(alarm, "alarm");
                if (nonNull.quickNap) {
                    continue;
                }
                sanitized.add(sanitizeAlarm(nonNull));
            }
            this.alarms = Collections.unmodifiableList(sanitized);
        }
    }

    /** Strips transient runtime delivery fields from an alarm so stale occurrences cannot misfire. */
    public static StoredAlarm sanitizeAlarm(StoredAlarm alarm) {
        Objects.requireNonNull(alarm, "alarm");
        String uri = alarm.ringtoneUri;
        if (uri != null && uri.trim().isEmpty()) {
            uri = null;
        }
        String targetDate = alarm.repeatMode == AlarmDeliveryModels.REPEAT_ONCE
                ? alarm.targetDate : "";
        int intervalDays = alarm.repeatMode == AlarmDeliveryModels.REPEAT_CUSTOM_INTERVAL
                ? alarm.intervalDays : 0;
        String anchorDate = alarm.repeatMode == AlarmDeliveryModels.REPEAT_CUSTOM_INTERVAL
                ? alarm.anchorDate : "";
        Integer snoozeInterval = alarm.snoozeIntervalMinutes != null
                && alarm.snoozeIntervalMinutes >= 1
                && alarm.snoozeIntervalMinutes <= 60
                ? alarm.snoozeIntervalMinutes : null;
        Integer snoozeLimit = alarm.snoozeMaxCount != null
                && alarm.snoozeMaxCount >= -1
                ? alarm.snoozeMaxCount : null;
        return new StoredAlarm(
                alarm.id,
                alarm.hour,
                alarm.minute,
                alarm.enabled,
                alarm.repeatMode,
                alarm.daysBitmask,
                alarm.label,
                alarm.quickNap,
                uri,
                alarm.ringtoneTitle,
                alarm.vibrateEnabled,
                alarm.skippedDates,
                0L,
                0L,
                "",
                "",
                MissedState.NONE,
                "",
                targetDate,
                intervalDays,
                anchorDate)
                .withSnoozeCount(0)
                .withSnoozeOverrides(snoozeInterval, snoozeLimit)
                .withAudioHaptics(
                        alarm.crescendoSeconds,
                        alarm.targetVolumePercent,
                        alarm.vibrationPattern,
                        alarm.vibrationIntensity);
    }

    /**
     * Pre-resolves ringtone availability outside the schedule store's critical section so
     * external I/O never runs under the store lock.
     */
    public static Map<String, Boolean> resolveRingtoneAvailability(
            List<StoredAlarm> imported, Predicate<String> isRingtoneAvailable) {
        Objects.requireNonNull(imported, "imported");
        Objects.requireNonNull(isRingtoneAvailable, "isRingtoneAvailable");
        Map<String, Boolean> availability = new LinkedHashMap<>();
        for (StoredAlarm alarm : imported) {
            if (alarm == null || alarm.quickNap) {
                continue;
            }
            String uri = alarm.ringtoneUri;
            if (uri == null || uri.trim().isEmpty() || isSilentRingtone(uri)) {
                continue;
            }
            if (!availability.containsKey(uri)) {
                availability.put(uri, isRingtoneAvailable.test(uri));
            }
        }
        return Collections.unmodifiableMap(availability);
    }

    /**
     * Returns true when both alarm snapshots contain identical durable and runtime alarm state.
     * Used in REPLACE mode to detect concurrent additions, edits, deletions, or triggers.
     */
    public static boolean hasSameAlarmState(List<StoredAlarm> expected, List<StoredAlarm> actual) {
        Objects.requireNonNull(expected, "expected");
        Objects.requireNonNull(actual, "actual");
        if (expected.size() != actual.size()) {
            return false;
        }
        for (int i = 0; i < expected.size(); i++) {
            if (!sameAlarmState(expected.get(i), actual.get(i))) {
                return false;
            }
        }
        return true;
    }

    public static boolean hasSameAlarmState(StoredAlarm expected, StoredAlarm actual) {
        if (expected == actual) {
            return true;
        }
        if (expected == null || actual == null) {
            return false;
        }
        return sameAlarmState(expected, actual);
    }

    private static boolean sameAlarmState(StoredAlarm a, StoredAlarm b) {
        return a.id == b.id
                && a.hour == b.hour
                && a.minute == b.minute
                && a.enabled == b.enabled
                && a.repeatMode == b.repeatMode
                && a.daysBitmask == b.daysBitmask
                && a.quickNap == b.quickNap
                && a.vibrateEnabled == b.vibrateEnabled
                && a.crescendoSeconds == b.crescendoSeconds
                && a.targetVolumePercent == b.targetVolumePercent
                && Objects.equals(a.vibrationPattern, b.vibrationPattern)
                && a.vibrationIntensity == b.vibrationIntensity
                && a.intervalDays == b.intervalDays
                && a.nextTriggerAtMs == b.nextTriggerAtMs
                && a.occurrenceGeneration == b.occurrenceGeneration
                && a.snoozeCount == b.snoozeCount
                && a.missedState == b.missedState
                && Objects.equals(a.label, b.label)
                && Objects.equals(a.ringtoneUri, b.ringtoneUri)
                && Objects.equals(a.ringtoneTitle, b.ringtoneTitle)
                && Objects.equals(a.skippedDates, b.skippedDates)
                && Objects.equals(a.targetDate, b.targetDate)
                && Objects.equals(a.anchorDate, b.anchorDate)
                && Objects.equals(a.snoozeIntervalMinutes, b.snoozeIntervalMinutes)
                && Objects.equals(a.snoozeMaxCount, b.snoozeMaxCount)
                && Objects.equals(a.occurrenceId, b.occurrenceId)
                && Objects.equals(a.lastClaimedOccurrenceId, b.lastClaimedOccurrenceId);
    }

    /**
     * Merges or replaces existing alarms with sanitized imported alarms, falling back to the
     * default alarm sound when an imported {@code ringtoneUri} is unavailable on the device.
     */
    public static List<StoredAlarm> mergeAlarms(
            List<StoredAlarm> existing,
            List<StoredAlarm> imported,
            ImportMode mode,
            Predicate<String> isRingtoneAvailable,
            String defaultRingtoneTitle) {
        return mergeAlarmsWithReport(
                existing, imported, mode, isRingtoneAvailable, defaultRingtoneTitle).alarms;
    }

    /**
     * Merges or replaces existing alarms with sanitized imported alarms and reports how many
     * imported alarms fell back to the default alarm sound.
     */
    public static MergeResult mergeAlarmsWithReport(
            List<StoredAlarm> existing,
            List<StoredAlarm> imported,
            ImportMode mode,
            Predicate<String> isRingtoneAvailable,
            String defaultRingtoneTitle) {
        Objects.requireNonNull(existing, "existing");
        Objects.requireNonNull(imported, "imported");
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(isRingtoneAvailable, "isRingtoneAvailable");
        String fallbackTitle = defaultRingtoneTitle == null || defaultRingtoneTitle.isEmpty()
                ? "Default Alarm Sound" : defaultRingtoneTitle;

        List<StoredAlarm> result = new ArrayList<>();
        Set<Long> usedIds = new HashSet<>();
        long maxId = 0L;
        int ringtoneFallbackCount = 0;

        if (mode == ImportMode.MERGE) {
            for (StoredAlarm alarm : existing) {
                result.add(alarm);
                usedIds.add(alarm.id);
                if (alarm.id > maxId) {
                    maxId = alarm.id;
                }
            }
        }

        for (StoredAlarm candidate : imported) {
            if (candidate.quickNap) {
                continue;
            }
            StoredAlarm sanitized = sanitizeAlarm(candidate);
            boolean fellBack = sanitized.ringtoneUri != null
                    && !sanitized.ringtoneUri.isEmpty()
                    && !isSilentRingtone(sanitized.ringtoneUri)
                    && !isRingtoneAvailable.test(sanitized.ringtoneUri);
            StoredAlarm resolved = fellBack
                    ? fallbackRingtone(sanitized, fallbackTitle)
                    : sanitized;

            if (mode == ImportMode.MERGE && hasEquivalentAlarm(result, resolved)) {
                continue;
            }

            if (fellBack) {
                ringtoneFallbackCount++;
            }

            long targetId = resolved.id;
            if (targetId <= 0L || usedIds.contains(targetId)) {
                maxId = Math.max(maxId, Math.max(0L, targetId)) + 1L;
                targetId = maxId;
            } else if (targetId > maxId) {
                maxId = targetId;
            }
            usedIds.add(targetId);

            if (targetId != resolved.id) {
                resolved = withId(resolved, targetId);
            }
            result.add(resolved);
        }

        return new MergeResult(result, ringtoneFallbackCount);
    }

    private static StoredAlarm fallbackRingtone(StoredAlarm alarm, String defaultRingtoneTitle) {
        return new StoredAlarm(
                alarm.id,
                alarm.hour,
                alarm.minute,
                alarm.enabled,
                alarm.repeatMode,
                alarm.daysBitmask,
                alarm.label,
                alarm.quickNap,
                null,
                defaultRingtoneTitle,
                alarm.vibrateEnabled,
                alarm.skippedDates,
                0L,
                0L,
                "",
                "",
                MissedState.NONE,
                "",
                alarm.targetDate,
                alarm.intervalDays,
                alarm.anchorDate)
                .withSnoozeCount(0)
                .withSnoozeOverrides(alarm.snoozeIntervalMinutes, alarm.snoozeMaxCount)
                .withAudioHaptics(
                        alarm.crescendoSeconds,
                        alarm.targetVolumePercent,
                        alarm.vibrationPattern,
                        alarm.vibrationIntensity);
    }

    private static StoredAlarm withId(StoredAlarm alarm, long newId) {
        return new StoredAlarm(
                newId,
                alarm.hour,
                alarm.minute,
                alarm.enabled,
                alarm.repeatMode,
                alarm.daysBitmask,
                alarm.label,
                alarm.quickNap,
                alarm.ringtoneUri,
                alarm.ringtoneTitle,
                alarm.vibrateEnabled,
                alarm.skippedDates,
                alarm.nextTriggerAtMs,
                alarm.occurrenceGeneration,
                alarm.occurrenceId,
                alarm.lastClaimedOccurrenceId,
                alarm.missedState,
                alarm.sourceJson,
                alarm.targetDate,
                alarm.intervalDays,
                alarm.anchorDate)
                .withSnoozeCount(alarm.snoozeCount)
                .withSnoozeOverrides(alarm.snoozeIntervalMinutes, alarm.snoozeMaxCount)
                .withAudioHaptics(
                        alarm.crescendoSeconds,
                        alarm.targetVolumePercent,
                        alarm.vibrationPattern,
                        alarm.vibrationIntensity);
    }

    private static boolean hasEquivalentAlarm(List<StoredAlarm> existing, StoredAlarm candidate) {
        for (StoredAlarm alarm : existing) {
            if (alarm.id == candidate.id
                    && alarm.hour == candidate.hour
                    && alarm.minute == candidate.minute
                    && alarm.enabled == candidate.enabled
                    && alarm.repeatMode == candidate.repeatMode
                    && alarm.daysBitmask == candidate.daysBitmask
                    && alarm.quickNap == candidate.quickNap
                    && alarm.vibrateEnabled == candidate.vibrateEnabled
                    && alarm.crescendoSeconds == candidate.crescendoSeconds
                    && alarm.targetVolumePercent == candidate.targetVolumePercent
                    && Objects.equals(alarm.vibrationPattern, candidate.vibrationPattern)
                    && alarm.vibrationIntensity == candidate.vibrationIntensity
                    && alarm.intervalDays == candidate.intervalDays
                    && Objects.equals(alarm.label, candidate.label)
                    && Objects.equals(alarm.ringtoneUri, candidate.ringtoneUri)
                    && Objects.equals(alarm.skippedDates, candidate.skippedDates)
                    && Objects.equals(alarm.targetDate, candidate.targetDate)
                    && Objects.equals(alarm.anchorDate, candidate.anchorDate)
                    && Objects.equals(alarm.snoozeIntervalMinutes, candidate.snoozeIntervalMinutes)
                    && Objects.equals(alarm.snoozeMaxCount, candidate.snoozeMaxCount)) {
                return true;
            }
        }
        return false;
    }

    /** Encodes a backup document into UTF-8 JSON with transient delivery fields omitted. */
    public static String encode(BackupDocument document) {
        Objects.requireNonNull(document, "document");
        StringBuilder out = new StringBuilder(1024);
        out.append("{\n");
        appendField(out, 2, "schemaVersion", document.schemaVersion, true);
        appendStringField(out, 2, "app", APP_ID, true);
        appendField(out, 2, "exportedAtMs", document.exportedAtMs, true);

        // Settings
        out.append("  \"settings\": {\n");
        BackupSettings s = document.settings;
        appendStringField(out, 4, "language", s.language, true);
        appendBoolField(out, 4, "advanceNotificationEnabled", s.advanceNotificationEnabled, true);
        appendField(out, 4, "advanceNotificationMinutes", s.advanceNotificationMinutes, true);
        appendField(out, 4, "snoozeIntervalMinutes", s.snoozeIntervalMinutes, true);
        appendField(out, 4, "snoozeMaxCount", s.snoozeMaxCount, true);
        appendField(out, 4, "ringTimeoutMinutes", s.ringTimeoutMinutes, true);
        appendBoolField(out, 4, "powerButtonDismissEnabled", s.powerButtonDismissEnabled, true);
        appendStringField(out, 4, "volumeKeyAction", s.volumeKeyAction, true);
        appendBoolField(out, 4, "mathChallengeEnabled", s.mathChallengeEnabled, true);
        appendField(out, 4, "mathChallengeDifficulty", s.mathChallengeDifficulty, true);
        appendBoolField(out, 4, "deleteExpiredAlarmsEnabled", s.deleteExpiredAlarmsEnabled, true);
        appendField(out, 4, "crescendoSeconds", s.crescendoSeconds, true);
        appendStringField(out, 4, "holidaySyncUrl", s.holidaySyncUrl, true);
        out.append("    \"quickNapPresets\": [\n");
        for (int i = 0; i < s.quickNapPresets.size(); i++) {
            NapPreset preset = s.quickNapPresets.get(i);
            out.append("      {\"value\": ").append(preset.value)
                    .append(", \"unit\": ");
            appendJsonString(out, preset.unit);
            out.append('}');
            if (i + 1 < s.quickNapPresets.size()) {
                out.append(',');
            }
            out.append('\n');
        }
        out.append("    ],\n");
        appendStringArrayField(out, 4, "cachedHolidayDates", s.cachedHolidayDates, true);
        appendStringArrayField(out, 4, "cachedWorkdayDates", s.cachedWorkdayDates, false);
        out.append("  },\n");

        // Alarms
        out.append("  \"alarms\": [");
        if (!document.alarms.isEmpty()) {
            out.append('\n');
            for (int i = 0; i < document.alarms.size(); i++) {
                StoredAlarm alarm = sanitizeAlarm(document.alarms.get(i));
                out.append("    {\n");
                appendField(out, 6, "id", alarm.id, true);
                appendField(out, 6, "hour", alarm.hour, true);
                appendField(out, 6, "minute", alarm.minute, true);
                appendBoolField(out, 6, "isEnabled", alarm.enabled, true);
                appendField(out, 6, "repeatMode", alarm.repeatMode, true);
                appendField(out, 6, "daysBitmask", alarm.daysBitmask, true);
                appendStringField(out, 6, "label", alarm.label, true);
                appendBoolField(out, 6, "isQuickNap", alarm.quickNap, true);
                appendStringField(out, 6, "ringtoneUri",
                        alarm.ringtoneUri == null ? "" : alarm.ringtoneUri, true);
                appendStringField(out, 6, "ringtoneTitle", alarm.ringtoneTitle, true);
                appendBoolField(out, 6, "vibrateEnabled", alarm.vibrateEnabled, true);
                appendField(out, 6, "crescendoSeconds", alarm.crescendoSeconds, true);
                appendField(out, 6, "targetVolumePercent", alarm.targetVolumePercent, true);
                appendStringField(out, 6, "vibrationPattern", alarm.vibrationPattern, true);
                appendField(out, 6, "vibrationIntensity", alarm.vibrationIntensity, true);
                out.append("      \"skippedDates\": [");
                int idx = 0;
                for (String date : alarm.skippedDates) {
                    if (idx++ > 0) {
                        out.append(", ");
                    }
                    appendJsonString(out, date);
                }
                out.append("],\n");
                appendStringField(out, 6, "targetDate", alarm.targetDate, true);
                appendField(out, 6, "intervalDays", alarm.intervalDays, true);
                appendStringField(out, 6, "anchorDate", alarm.anchorDate, true);
                appendNullableIntField(
                        out, 6, "snoozeIntervalMinutes", alarm.snoozeIntervalMinutes, true);
                appendNullableIntField(
                        out, 6, "snoozeMaxCount", alarm.snoozeMaxCount, false);
                out.append("    }");
                if (i + 1 < document.alarms.size()) {
                    out.append(',');
                }
                out.append('\n');
            }
            out.append("  ");
        }
        out.append("]\n");
        out.append("}\n");
        return out.toString();
    }

    /** Parses and strictly validates a UTF-8 JSON backup string before any state is modified. */
    public static BackupDocument decode(String json) throws BackupFormatException {
        if (json == null || json.trim().isEmpty()) {
            throw new BackupFormatException(BackupFormatException.Reason.MALFORMED_JSON,
                    "Backup file is empty");
        }
        if (json.getBytes(StandardCharsets.UTF_8).length > MAX_BACKUP_BYTES) {
            throw new BackupFormatException(BackupFormatException.Reason.PAYLOAD_TOO_LARGE,
                    "Backup file exceeds maximum supported size");
        }
        Object parsed = new JsonParser(json).parse();
        Map<String, Object> root = requireObject(parsed, "root");

        if (!root.containsKey("schemaVersion")) {
            throw new BackupFormatException(BackupFormatException.Reason.INVALID_SCHEMA,
                    "Missing schemaVersion");
        }
        int schemaVersion = requireInt(root.get("schemaVersion"), "schemaVersion");
        if (schemaVersion != SCHEMA_VERSION) {
            throw new BackupFormatException(BackupFormatException.Reason.UNSUPPORTED_VERSION,
                    "Unsupported backup schemaVersion: " + schemaVersion);
        }

        if (root.containsKey("app") && root.get("app") != null) {
            String app = requireString(root.get("app"), "app");
            if (!APP_ID.equals(app)) {
                throw new BackupFormatException(BackupFormatException.Reason.INVALID_SCHEMA,
                        "Backup file belongs to another application: " + app);
            }
        }

        long exportedAtMs = 0L;
        if (root.containsKey("exportedAtMs") && root.get("exportedAtMs") != null) {
            exportedAtMs = requireLong(root.get("exportedAtMs"), "exportedAtMs");
        }

        if (!root.containsKey("settings")) {
            throw new BackupFormatException(BackupFormatException.Reason.INVALID_SCHEMA,
                    "Missing settings object");
        }
        BackupSettings settings = decodeSettings(requireObject(root.get("settings"), "settings"));

        if (!root.containsKey("alarms")) {
            throw new BackupFormatException(BackupFormatException.Reason.INVALID_SCHEMA,
                    "Missing alarms array");
        }
        List<Object> alarmsRaw = requireArray(root.get("alarms"), "alarms");
        List<StoredAlarm> alarms = new ArrayList<>(alarmsRaw.size());
        for (int i = 0; i < alarmsRaw.size(); i++) {
            alarms.add(decodeAlarm(requireObject(alarmsRaw.get(i), "alarms[" + i + "]"), i));
        }

        return new BackupDocument(schemaVersion, exportedAtMs, settings, alarms);
    }

    private static BackupSettings decodeSettings(Map<String, Object> map)
            throws BackupFormatException {
        try {
            String language = map.containsKey("language") && map.get("language") != null
                    ? requireString(map.get("language"), "settings.language")
                    : LANG_SYSTEM;
            boolean advEnabled = map.containsKey("advanceNotificationEnabled")
                    ? requireBoolean(map.get("advanceNotificationEnabled"),
                            "settings.advanceNotificationEnabled")
                    : true;
            int advMinutes = map.containsKey("advanceNotificationMinutes")
                    ? requireInt(map.get("advanceNotificationMinutes"),
                            "settings.advanceNotificationMinutes")
                    : 30;
            int snoozeMinutes = map.containsKey("snoozeIntervalMinutes")
                    ? requireInt(map.get("snoozeIntervalMinutes"),
                            "settings.snoozeIntervalMinutes")
                    : SnoozePolicy.DEFAULT_MINUTES;
            int snoozeLimit = map.containsKey("snoozeMaxCount")
                    ? requireInt(map.get("snoozeMaxCount"), "settings.snoozeMaxCount")
                    : SnoozePolicy.DEFAULT_LIMIT;
            int ringTimeoutMinutes;
            if (map.containsKey("ringTimeoutMinutes")) {
                ringTimeoutMinutes = requireInt(
                        map.get("ringTimeoutMinutes"), "settings.ringTimeoutMinutes");
            } else if (map.containsKey(RingTimeoutPolicy.KEY_MINUTES)) {
                ringTimeoutMinutes = requireInt(
                        map.get(RingTimeoutPolicy.KEY_MINUTES),
                        "settings." + RingTimeoutPolicy.KEY_MINUTES);
            } else {
                ringTimeoutMinutes = RingTimeoutPolicy.DEFAULT_MINUTES;
            }
            boolean powerDismiss = map.containsKey("powerButtonDismissEnabled")
                    ? requireBoolean(map.get("powerButtonDismissEnabled"),
                            "settings.powerButtonDismissEnabled")
                    : true;
            Object rawVolumeKeyAction = map.containsKey("volumeKeyAction")
                    ? map.get("volumeKeyAction")
                    : map.get(RingingKeyPolicy.KEY_VOLUME_ACTION);
            String volumeKeyAction = decodeVolumeKeyAction(rawVolumeKeyAction);
            boolean mathChallengeEnabled =
                    decodeMathChallengeEnabled(map.get("mathChallengeEnabled"));
            int mathChallengeDifficulty =
                    decodeMathChallengeDifficulty(map.get("mathChallengeDifficulty"));
            boolean deleteExpired = map.containsKey("deleteExpiredAlarmsEnabled")
                    ? requireBoolean(map.get("deleteExpiredAlarmsEnabled"),
                            "settings.deleteExpiredAlarmsEnabled")
                    : true;
            String holidayUrl = map.containsKey("holidaySyncUrl") && map.get("holidaySyncUrl") != null
                    ? requireString(map.get("holidaySyncUrl"), "settings.holidaySyncUrl")
                    : "";

            List<NapPreset> presets;
            if (map.containsKey("quickNapPresets")) {
                List<Object> rawPresets = requireArray(
                        map.get("quickNapPresets"), "settings.quickNapPresets");
                if (rawPresets.size() != NAP_PRESET_COUNT) {
                    throw new BackupFormatException(BackupFormatException.Reason.INVALID_SCHEMA,
                            "settings.quickNapPresets must contain " + NAP_PRESET_COUNT + " items");
                }
                presets = new ArrayList<>(NAP_PRESET_COUNT);
                for (int i = 0; i < rawPresets.size(); i++) {
                    Map<String, Object> item = requireObject(
                            rawPresets.get(i), "settings.quickNapPresets[" + i + "]");
                    int val = requireInt(item.get("value"),
                            "settings.quickNapPresets[" + i + "].value");
                    String unit = requireString(item.get("unit"),
                            "settings.quickNapPresets[" + i + "].unit");
                    presets.add(new NapPreset(val, unit));
                }
            } else {
                presets = defaultNapPresets();
            }

            int crescendoSeconds = map.containsKey("crescendoSeconds") && map.get("crescendoSeconds") != null
                    ? requireInt(map.get("crescendoSeconds"), "settings.crescendoSeconds")
                    : CrescendoPolicy.DEFAULT_SECONDS;
            Set<String> cachedHolidayDates = decodeIsoDateArray(
                    map, "cachedHolidayDates", "settings.cachedHolidayDates");
            Set<String> cachedWorkdayDates = decodeIsoDateArray(
                    map, "cachedWorkdayDates", "settings.cachedWorkdayDates");

            return new BackupSettings(
                    language,
                    advEnabled,
                    advMinutes,
                    snoozeMinutes,
                    snoozeLimit,
                    ringTimeoutMinutes,
                    powerDismiss,
                    volumeKeyAction,
                    mathChallengeEnabled,
                    mathChallengeDifficulty,
                    deleteExpired,
                    holidayUrl,
                    presets,
                    cachedHolidayDates,
                    cachedWorkdayDates,
                    crescendoSeconds);
        } catch (IllegalArgumentException invalid) {
            throw new BackupFormatException(
                    BackupFormatException.Reason.INVALID_SCHEMA, invalid.getMessage());
        }
    }

    private static StoredAlarm decodeAlarm(Map<String, Object> map, int index)
            throws BackupFormatException {
        String prefix = "alarms[" + index + "]";
        try {
            long id = map.containsKey("id") && map.get("id") != null
                    ? requireLong(map.get("id"), prefix + ".id") : 0L;
            int hour = requireInt(map.get("hour"), prefix + ".hour");
            int minute = requireInt(map.get("minute"), prefix + ".minute");
            boolean enabled = map.containsKey("isEnabled")
                    ? requireBoolean(map.get("isEnabled"), prefix + ".isEnabled") : true;
            int repeatMode = map.containsKey("repeatMode")
                    ? requireInt(map.get("repeatMode"), prefix + ".repeatMode") : 0;
            int daysBitmask = map.containsKey("daysBitmask")
                    ? requireInt(map.get("daysBitmask"), prefix + ".daysBitmask") : 0;
            if (daysBitmask < 0 || daysBitmask > 0x7F) {
                throw new BackupFormatException(BackupFormatException.Reason.INVALID_SCHEMA,
                        prefix + ".daysBitmask out of range");
            }
            String label = map.containsKey("label") && map.get("label") != null
                    ? requireString(map.get("label"), prefix + ".label") : "Alarm";
            boolean quickNap = map.containsKey("isQuickNap")
                    ? requireBoolean(map.get("isQuickNap"), prefix + ".isQuickNap") : false;
            String ringtoneUri = map.containsKey("ringtoneUri") && map.get("ringtoneUri") != null
                    ? requireString(map.get("ringtoneUri"), prefix + ".ringtoneUri") : null;
            if (ringtoneUri != null && ringtoneUri.trim().isEmpty()) {
                ringtoneUri = null;
            }
            String ringtoneTitle = map.containsKey("ringtoneTitle") && map.get("ringtoneTitle") != null
                    ? requireString(map.get("ringtoneTitle"), prefix + ".ringtoneTitle")
                    : "Default Alarm Sound";
            boolean vibrateEnabled = map.containsKey("vibrateEnabled")
                    ? requireBoolean(map.get("vibrateEnabled"), prefix + ".vibrateEnabled") : true;
            int crescendoSeconds = CrescendoPolicy.normalizeAlarmOverride(
                    map.containsKey("crescendoSeconds") && map.get("crescendoSeconds") != null
                            ? requireInt(map.get("crescendoSeconds"), prefix + ".crescendoSeconds")
                            : CrescendoPolicy.USE_GLOBAL_DEFAULT);
            int targetVolumePercent = AlarmAudioCrescendo.clampVolumePercent(
                    map.containsKey("targetVolumePercent") && map.get("targetVolumePercent") != null
                            ? requireInt(map.get("targetVolumePercent"), prefix + ".targetVolumePercent")
                            : AlarmAudioCrescendo.DEFAULT_TARGET_VOLUME_PERCENT);
            String vibrationPattern = HapticWaveformFactory.normalizePatternName(
                    map.containsKey("vibrationPattern") && map.get("vibrationPattern") != null
                            ? requireString(map.get("vibrationPattern"), prefix + ".vibrationPattern")
                            : null);
            int vibrationIntensity = HapticWaveformFactory.clampIntensityPercent(
                    map.containsKey("vibrationIntensity") && map.get("vibrationIntensity") != null
                            ? requireInt(map.get("vibrationIntensity"), prefix + ".vibrationIntensity")
                            : HapticWaveformFactory.DEFAULT_VIBRATION_INTENSITY);

            Set<String> skippedDates = new LinkedHashSet<>();
            if (map.containsKey("skippedDates") && map.get("skippedDates") != null) {
                List<Object> rawDates = requireArray(
                        map.get("skippedDates"), prefix + ".skippedDates");
                for (int i = 0; i < rawDates.size(); i++) {
                    String date = requireString(
                            rawDates.get(i), prefix + ".skippedDates[" + i + "]");
                    validateIsoDate(date, prefix + ".skippedDates[" + i + "]");
                    skippedDates.add(date);
                }
            }

            String targetDate = map.containsKey("targetDate") && map.get("targetDate") != null
                    ? requireString(map.get("targetDate"), prefix + ".targetDate").trim() : "";
            if (!targetDate.isEmpty()) {
                validateIsoDate(targetDate, prefix + ".targetDate");
            }
            int intervalDays = map.containsKey("intervalDays") && map.get("intervalDays") != null
                    ? requireInt(map.get("intervalDays"), prefix + ".intervalDays") : 0;
            if (intervalDays != 0
                    && (intervalDays < AlarmDeliveryModels.MIN_INTERVAL_DAYS
                            || intervalDays > AlarmDeliveryModels.MAX_INTERVAL_DAYS)) {
                throw new BackupFormatException(BackupFormatException.Reason.INVALID_SCHEMA,
                        prefix + ".intervalDays must be between "
                                + AlarmDeliveryModels.MIN_INTERVAL_DAYS + " and "
                                + AlarmDeliveryModels.MAX_INTERVAL_DAYS);
            }

            String anchorDate = map.containsKey("anchorDate") && map.get("anchorDate") != null
                    ? requireString(map.get("anchorDate"), prefix + ".anchorDate").trim() : "";
            if (!anchorDate.isEmpty()) {
                validateIsoDate(anchorDate, prefix + ".anchorDate");
            }

            if (repeatMode == AlarmDeliveryModels.REPEAT_CUSTOM_INTERVAL) {
                if (intervalDays < AlarmDeliveryModels.MIN_INTERVAL_DAYS
                        || intervalDays > AlarmDeliveryModels.MAX_INTERVAL_DAYS) {
                    throw new BackupFormatException(BackupFormatException.Reason.INVALID_SCHEMA,
                            prefix + ".intervalDays must be between "
                                    + AlarmDeliveryModels.MIN_INTERVAL_DAYS + " and "
                                    + AlarmDeliveryModels.MAX_INTERVAL_DAYS
                                    + " for custom interval alarms");
                }
                if (anchorDate.isEmpty()) {
                    throw new BackupFormatException(BackupFormatException.Reason.INVALID_SCHEMA,
                            prefix + ".anchorDate is required for custom interval alarms");
                }
            }

            String effectiveTargetDate = repeatMode == AlarmDeliveryModels.REPEAT_ONCE
                    ? targetDate : "";
            int effectiveIntervalDays = repeatMode == AlarmDeliveryModels.REPEAT_CUSTOM_INTERVAL
                    ? intervalDays : 0;
            String effectiveAnchorDate = repeatMode == AlarmDeliveryModels.REPEAT_CUSTOM_INTERVAL
                    ? anchorDate : "";

            Integer snoozeIntervalMinutes = decodeOptionalSnoozeMinutes(map, prefix);
            Integer snoozeMaxCount = decodeOptionalSnoozeLimit(map, prefix);

            // Always strip transient delivery fields regardless of whether they appeared in JSON.
            return new StoredAlarm(
                    id,
                    hour,
                    minute,
                    enabled,
                    repeatMode,
                    daysBitmask,
                    label,
                    quickNap,
                    ringtoneUri,
                    ringtoneTitle,
                    vibrateEnabled,
                    skippedDates,
                    0L,
                    0L,
                    "",
                    "",
                    MissedState.NONE,
                    "",
                    effectiveTargetDate,
                    effectiveIntervalDays,
                    effectiveAnchorDate)
                    .withSnoozeCount(0)
                    .withSnoozeOverrides(snoozeIntervalMinutes, snoozeMaxCount)
                    .withAudioHaptics(
                            crescendoSeconds,
                            targetVolumePercent,
                            vibrationPattern,
                            vibrationIntensity);
        } catch (IllegalArgumentException invalid) {
            throw new BackupFormatException(
                    BackupFormatException.Reason.INVALID_SCHEMA, prefix + ": " + invalid.getMessage());
        }
    }

    public static List<NapPreset> defaultNapPresets() {
        List<NapPreset> defaults = new ArrayList<>(NAP_PRESET_COUNT);
        defaults.add(new NapPreset(15, UNIT_MINUTES));
        defaults.add(new NapPreset(30, UNIT_MINUTES));
        defaults.add(new NapPreset(45, UNIT_MINUTES));
        defaults.add(new NapPreset(60, UNIT_MINUTES));
        return Collections.unmodifiableList(defaults);
    }

    private static String decodeVolumeKeyAction(Object raw) {
        if (raw instanceof String) {
            return RingingKeyPolicy.VolumeAction.fromPreference((String) raw).toPreference();
        }
        return RingingKeyPolicy.DEFAULT_VOLUME_ACTION;
    }

    private static boolean decodeMathChallengeEnabled(Object raw) {
        if (raw instanceof Boolean) {
            return (Boolean) raw;
        }
        return MathChallenge.DEFAULT_ENABLED;
    }

    private static int decodeMathChallengeDifficulty(Object raw) {
        if (raw instanceof Long) {
            long value = (Long) raw;
            if (value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE) {
                return MathChallenge.normalizeDifficulty((int) value);
            }
        }
        return MathChallenge.DEFAULT_DIFFICULTY;
    }
    private static String validateLanguage(String value) {
        if (LANG_SYSTEM.equals(value) || LANG_ZH.equals(value) || LANG_EN.equals(value)) {
            return value;
        }
        throw new IllegalArgumentException("Invalid language: " + value);
    }

    private static int validateAdvanceMinutes(int minutes) {
        if (minutes == 15 || minutes == 30 || minutes == 45 || minutes == 60) {
            return minutes;
        }
        throw new IllegalArgumentException("Invalid advanceNotificationMinutes: " + minutes);
    }

    private static int validateSnoozeMinutes(int minutes) {
        if (minutes >= 1 && minutes <= 60) {
            return minutes;
        }
        throw new IllegalArgumentException("Invalid snoozeIntervalMinutes: " + minutes);
    }

    private static int validateSnoozeLimit(int limit) {
        if (limit >= -1) {
            return limit;
        }
        throw new IllegalArgumentException("Invalid snoozeMaxCount: " + limit);
    }

    private static int validateRingTimeoutMinutes(int minutes) {
        if (minutes >= RingTimeoutPolicy.MIN_MINUTES
                && minutes <= RingTimeoutPolicy.MAX_MINUTES) {
            return minutes;
        }
        throw new IllegalArgumentException("Invalid ringTimeoutMinutes: " + minutes);
    }

    private static Integer decodeOptionalSnoozeMinutes(Map<String, Object> map, String prefix)
            throws BackupFormatException {
        if (map.containsKey("snoozeIntervalMinutes")) {
            Object raw = map.get("snoozeIntervalMinutes");
            if (raw == null) {
                return null;
            }
            return Integer.valueOf(validateSnoozeMinutes(
                    requireInt(raw, prefix + ".snoozeIntervalMinutes")));
        }
        if (map.containsKey(SnoozePolicy.KEY_MINUTES)) {
            Object raw = map.get(SnoozePolicy.KEY_MINUTES);
            if (raw == null) {
                return null;
            }
            return Integer.valueOf(validateSnoozeMinutes(
                    requireInt(raw, prefix + "." + SnoozePolicy.KEY_MINUTES)));
        }
        return null;
    }

    private static Integer decodeOptionalSnoozeLimit(Map<String, Object> map, String prefix)
            throws BackupFormatException {
        if (map.containsKey("snoozeMaxCount")) {
            Object raw = map.get("snoozeMaxCount");
            if (raw == null) {
                return null;
            }
            return Integer.valueOf(validateSnoozeLimit(
                    requireInt(raw, prefix + ".snoozeMaxCount")));
        }
        if (map.containsKey(SnoozePolicy.KEY_LIMIT)) {
            Object raw = map.get(SnoozePolicy.KEY_LIMIT);
            if (raw == null) {
                return null;
            }
            return Integer.valueOf(validateSnoozeLimit(
                    requireInt(raw, prefix + "." + SnoozePolicy.KEY_LIMIT)));
        }
        return null;
    }

    private static String validateHolidayUrl(String value) {
        if (value == null || value.trim().isEmpty()) {
            return "";
        }
        String trimmed = value.trim();
        try {
            URI uri = URI.create(trimmed);
            if ("https".equalsIgnoreCase(uri.getScheme())
                    && uri.getHost() != null
                    && uri.getUserInfo() == null) {
                return trimmed;
            }
        } catch (IllegalArgumentException ignored) {
            // Fall through to exception below.
        }
        throw new IllegalArgumentException("Invalid holidaySyncUrl: must be HTTPS without credentials");
    }

    private static Set<String> decodeIsoDateArray(
            Map<String, Object> map, String key, String field) throws BackupFormatException {
        Set<String> dates = new LinkedHashSet<>();
        if (map.containsKey(key) && map.get(key) != null) {
            List<Object> rawDates = requireArray(map.get(key), field);
            for (int i = 0; i < rawDates.size(); i++) {
                String date = requireString(rawDates.get(i), field + "[" + i + "]");
                validateIsoDate(date, field + "[" + i + "]");
                dates.add(date);
            }
        }
        return dates;
    }

    private static Set<String> validateIsoDateSet(Set<String> dates, String field) {
        if (dates == null || dates.isEmpty()) {
            return Collections.emptySet();
        }
        TreeSet<String> sorted = new TreeSet<>();
        for (String date : dates) {
            if (date == null || !date.matches("^\\d{4}-\\d{2}-\\d{2}$")) {
                throw new IllegalArgumentException("Invalid date in " + field + ": " + date);
            }
            try {
                LocalDate.parse(date);
            } catch (DateTimeParseException invalid) {
                throw new IllegalArgumentException("Invalid calendar date in " + field + ": " + date);
            }
            sorted.add(date);
        }
        return Collections.unmodifiableSet(new LinkedHashSet<>(sorted));
    }

    private static void validateIsoDate(String value, String field) throws BackupFormatException {
        if (!value.matches("^\\d{4}-\\d{2}-\\d{2}$")) {
            throw new BackupFormatException(BackupFormatException.Reason.INVALID_SCHEMA,
                    "Invalid date in " + field + ": " + value);
        }
        try {
            LocalDate.parse(value);
        } catch (DateTimeParseException invalid) {
            throw new BackupFormatException(BackupFormatException.Reason.INVALID_SCHEMA,
                    "Invalid calendar date in " + field + ": " + value);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> requireObject(Object value, String field)
            throws BackupFormatException {
        if (!(value instanceof Map<?, ?>)) {
            throw new BackupFormatException(BackupFormatException.Reason.INVALID_SCHEMA,
                    field + " must be a JSON object");
        }
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> requireArray(Object value, String field)
            throws BackupFormatException {
        if (!(value instanceof List<?>)) {
            throw new BackupFormatException(BackupFormatException.Reason.INVALID_SCHEMA,
                    field + " must be a JSON array");
        }
        return (List<Object>) value;
    }

    private static String requireString(Object value, String field) throws BackupFormatException {
        if (!(value instanceof String)) {
            throw new BackupFormatException(BackupFormatException.Reason.INVALID_SCHEMA,
                    field + " must be a string");
        }
        return (String) value;
    }

    private static boolean requireBoolean(Object value, String field) throws BackupFormatException {
        if (!(value instanceof Boolean)) {
            throw new BackupFormatException(BackupFormatException.Reason.INVALID_SCHEMA,
                    field + " must be a boolean");
        }
        return (Boolean) value;
    }

    private static int requireInt(Object value, String field) throws BackupFormatException {
        long number = requireLong(value, field);
        if (number < Integer.MIN_VALUE || number > Integer.MAX_VALUE) {
            throw new BackupFormatException(BackupFormatException.Reason.INVALID_SCHEMA,
                    field + " out of int range");
        }
        return (int) number;
    }

    private static long requireLong(Object value, String field) throws BackupFormatException {
        if (!(value instanceof Long)) {
            throw new BackupFormatException(BackupFormatException.Reason.INVALID_SCHEMA,
                    field + " must be an integer");
        }
        return (Long) value;
    }

    private static void appendIndent(StringBuilder out, int indent) {
        for (int i = 0; i < indent; i++) {
            out.append(' ');
        }
    }

    private static void appendField(
            StringBuilder out, int indent, String key, long value, boolean comma) {
        appendIndent(out, indent);
        appendJsonString(out, key);
        out.append(": ").append(value);
        if (comma) out.append(',');
        out.append('\n');
    }

    private static void appendNullableIntField(
            StringBuilder out, int indent, String key, Integer value, boolean comma) {
        appendIndent(out, indent);
        appendJsonString(out, key);
        out.append(": ");
        if (value == null) {
            out.append("null");
        } else {
            out.append(value.intValue());
        }
        if (comma) out.append(',');
        out.append('\n');
    }

    private static void appendBoolField(
            StringBuilder out, int indent, String key, boolean value, boolean comma) {
        appendIndent(out, indent);
        appendJsonString(out, key);
        out.append(": ").append(value);
        if (comma) out.append(',');
        out.append('\n');
    }

    private static void appendStringField(
            StringBuilder out, int indent, String key, String value, boolean comma) {
        appendIndent(out, indent);
        appendJsonString(out, key);
        out.append(": ");
        appendJsonString(out, value == null ? "" : value);
        if (comma) out.append(',');
        out.append('\n');
    }

    private static void appendStringArrayField(
            StringBuilder out, int indent, String key, Set<String> values, boolean comma) {
        appendIndent(out, indent);
        appendJsonString(out, key);
        out.append(": [");
        int idx = 0;
        for (String value : values) {
            if (idx++ > 0) {
                out.append(", ");
            }
            appendJsonString(out, value);
        }
        out.append(']');
        if (comma) out.append(',');
        out.append('\n');
    }

    private static void appendJsonString(StringBuilder out, String value) {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"': out.append("\\\""); break;
                case '\\': out.append("\\\\"); break;
                case '\b': out.append("\\b"); break;
                case '\f': out.append("\\f"); break;
                case '\n': out.append("\\n"); break;
                case '\r': out.append("\\r"); break;
                case '\t': out.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                    break;
            }
        }
        out.append('"');
    }

    /** Minimal strict RFC 8259 JSON parser with depth limit and no Android framework dependency. */
    private static final class JsonParser {
        private static final int MAX_DEPTH = 32;
        private final String input;
        private int pos;

        JsonParser(String input) {
            this.input = input;
        }

        Object parse() throws BackupFormatException {
            skipWhitespace();
            Object value = parseValue(0);
            skipWhitespace();
            if (pos != input.length()) {
                throw malformed("Unexpected trailing content at position " + pos);
            }
            return value;
        }

        private Object parseValue(int depth) throws BackupFormatException {
            if (depth > MAX_DEPTH) {
                throw malformed("JSON nesting too deep");
            }
            skipWhitespace();
            if (pos >= input.length()) {
                throw malformed("Unexpected end of JSON");
            }
            char c = input.charAt(pos);
            switch (c) {
                case '{': return parseObject(depth + 1);
                case '[': return parseArray(depth + 1);
                case '"': return parseString();
                case 't': return parseLiteral("true", Boolean.TRUE);
                case 'f': return parseLiteral("false", Boolean.FALSE);
                case 'n': return parseLiteral("null", null);
                default:
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        return parseNumber();
                    }
                    throw malformed("Unexpected character '" + c + "' at position " + pos);
            }
        }

        private Map<String, Object> parseObject(int depth) throws BackupFormatException {
            pos++; // '{'
            Map<String, Object> map = new LinkedHashMap<>();
            skipWhitespace();
            if (peek('}')) {
                pos++;
                return map;
            }
            while (true) {
                skipWhitespace();
                if (!peek('"')) {
                    throw malformed("Expected object key at position " + pos);
                }
                String key = parseString();
                skipWhitespace();
                expect(':');
                Object value = parseValue(depth);
                map.put(key, value);
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                } else if (peek('}')) {
                    pos++;
                    return map;
                } else {
                    throw malformed("Expected ',' or '}' at position " + pos);
                }
            }
        }

        private List<Object> parseArray(int depth) throws BackupFormatException {
            pos++; // '['
            List<Object> list = new ArrayList<>();
            skipWhitespace();
            if (peek(']')) {
                pos++;
                return list;
            }
            while (true) {
                list.add(parseValue(depth));
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                } else if (peek(']')) {
                    pos++;
                    return list;
                } else {
                    throw malformed("Expected ',' or ']' at position " + pos);
                }
            }
        }

        private String parseString() throws BackupFormatException {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (pos < input.length()) {
                char c = input.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c < 0x20) {
                    throw malformed("Unescaped control character in string");
                }
                if (c == '\\') {
                    if (pos >= input.length()) {
                        throw malformed("Unterminated escape sequence");
                    }
                    char esc = input.charAt(pos++);
                    switch (esc) {
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u':
                            if (pos + 4 > input.length()) {
                                throw malformed("Incomplete unicode escape");
                            }
                            String hex = input.substring(pos, pos + 4);
                            try {
                                sb.append((char) Integer.parseInt(hex, 16));
                            } catch (NumberFormatException invalid) {
                                throw malformed("Invalid unicode escape: \\u" + hex);
                            }
                            pos += 4;
                            break;
                        default:
                            throw malformed("Invalid escape character: \\" + esc);
                    }
                } else {
                    sb.append(c);
                }
            }
            throw malformed("Unterminated string literal");
        }

        private Object parseNumber() throws BackupFormatException {
            int start = pos;
            if (peek('-')) {
                pos++;
            }
            if (pos >= input.length()) {
                throw malformed("Invalid number");
            }
            char first = input.charAt(pos);
            if (first == '0') {
                pos++;
            } else if (first >= '1' && first <= '9') {
                while (pos < input.length() && isDigit(input.charAt(pos))) {
                    pos++;
                }
            } else {
                throw malformed("Invalid number at position " + start);
            }
            boolean isFloat = false;
            if (peek('.')) {
                isFloat = true;
                pos++;
                if (pos >= input.length() || !isDigit(input.charAt(pos))) {
                    throw malformed("Invalid decimal number");
                }
                while (pos < input.length() && isDigit(input.charAt(pos))) {
                    pos++;
                }
            }
            if (peek('e') || peek('E')) {
                isFloat = true;
                pos++;
                if (peek('+') || peek('-')) {
                    pos++;
                }
                if (pos >= input.length() || !isDigit(input.charAt(pos))) {
                    throw malformed("Invalid exponent in number");
                }
                while (pos < input.length() && isDigit(input.charAt(pos))) {
                    pos++;
                }
            }
            String token = input.substring(start, pos);
            try {
                if (isFloat) {
                    return Double.valueOf(Double.parseDouble(token));
                }
                return Long.valueOf(Long.parseLong(token));
            } catch (NumberFormatException invalid) {
                throw malformed("Number out of range: " + token);
            }
        }

        private Object parseLiteral(String expected, Object value) throws BackupFormatException {
            if (!input.startsWith(expected, pos)) {
                throw malformed("Expected '" + expected + "' at position " + pos);
            }
            pos += expected.length();
            return value;
        }

        private void skipWhitespace() {
            while (pos < input.length()) {
                char c = input.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        private boolean peek(char expected) {
            return pos < input.length() && input.charAt(pos) == expected;
        }

        private void expect(char expected) throws BackupFormatException {
            if (!peek(expected)) {
                throw malformed("Expected '" + expected + "' at position " + pos);
            }
            pos++;
        }

        private static boolean isDigit(char c) {
            return c >= '0' && c <= '9';
        }

        private static BackupFormatException malformed(String message) {
            return new BackupFormatException(BackupFormatException.Reason.MALFORMED_JSON, message);
        }
    }
}
