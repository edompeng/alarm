package com.edom.alarm.ui;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.provider.Settings;
import com.edom.alarm.R;
import com.edom.alarm.core.challenge.MathChallenge;
import com.edom.alarm.core.challenge.RingingKeyPolicy;
import com.edom.alarm.core.scheduler.AlarmBackupCodec;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.BackupDocument;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.BackupFormatException;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.BackupSettings;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.ImportCommitResult;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.ImportMode;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.NapPreset;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import com.edom.alarm.core.scheduler.AlarmRingtoneMode;
import com.edom.alarm.core.scheduler.AlarmRegistrationGateway;
import com.edom.alarm.core.scheduler.AlarmScheduleReconciler;
import com.edom.alarm.core.scheduler.AlarmScheduleStore;
import com.edom.alarm.core.scheduler.CrescendoPolicy;
import com.edom.alarm.core.scheduler.DirectBootStorage;
import com.edom.alarm.core.scheduler.NapDuration;
import com.edom.alarm.core.scheduler.RingTimeoutPolicy;
import com.edom.alarm.core.scheduler.SharedPreferencesAlarmScheduleStore;
import com.edom.alarm.core.scheduler.SnoozePolicy;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Android Storage Access Framework and SharedPreferences bridge for manual JSON backup and restore.
 */
final class AlarmBackupStorage {
    private AlarmBackupStorage() {}

    static final class ImportResult {
        final boolean conflictDetected;
        final List<StoredAlarm> latestExistingAlarms;
        final int importedAlarmCount;
        final int totalAlarmCount;
        final int ringtoneFallbackCount;
        final boolean languageChanged;
        final boolean holidayUrlChanged;

        private ImportResult(
                boolean conflictDetected,
                List<StoredAlarm> latestExistingAlarms,
                int importedAlarmCount,
                int totalAlarmCount,
                int ringtoneFallbackCount,
                boolean languageChanged,
                boolean holidayUrlChanged) {
            this.conflictDetected = conflictDetected;
            this.latestExistingAlarms = Collections.unmodifiableList(
                    new ArrayList<>(latestExistingAlarms));
            this.importedAlarmCount = importedAlarmCount;
            this.totalAlarmCount = totalAlarmCount;
            this.ringtoneFallbackCount = ringtoneFallbackCount;
            this.languageChanged = languageChanged;
            this.holidayUrlChanged = holidayUrlChanged;
        }

        static ImportResult success(
                int importedAlarmCount,
                int totalAlarmCount,
                int ringtoneFallbackCount,
                boolean languageChanged,
                boolean holidayUrlChanged) {
            return new ImportResult(
                    false,
                    Collections.emptyList(),
                    importedAlarmCount,
                    totalAlarmCount,
                    ringtoneFallbackCount,
                    languageChanged,
                    holidayUrlChanged);
        }

        static ImportResult conflict(List<StoredAlarm> latestExistingAlarms) {
            return new ImportResult(
                    true,
                    latestExistingAlarms == null ? Collections.emptyList() : latestExistingAlarms,
                    0,
                    latestExistingAlarms == null ? 0 : latestExistingAlarms.size(),
                    0,
                    false,
                    false);
        }
    }

    static String suggestedFileName() {
        return "smart-alarm-backup-" + LocalDate.now() + ".json";
    }

    static String exportJson(Context context, AlarmScheduleStore store) {
        SharedPreferences prefs = DirectBootStorage.alarmPreferences(context);
        BackupSettings settings = readSettings(context, prefs);
        List<StoredAlarm> alarms = store.loadAll();
        BackupDocument document = new BackupDocument(
                AlarmBackupCodec.SCHEMA_VERSION,
                System.currentTimeMillis(),
                settings,
                alarms);
        return AlarmBackupCodec.encode(document);
    }

    static void writeUtf8(Context context, Uri uri, String content) throws IOException {
        OutputStream out = null;
        try {
            out = context.getContentResolver().openOutputStream(uri, "wt");
        } catch (IllegalArgumentException | UnsupportedOperationException fallback) {
            out = context.getContentResolver().openOutputStream(uri, "w");
        }
        if (out == null) {
            throw new IOException("Unable to open destination file for writing");
        }
        try (OutputStream stream = out) {
            stream.write(content.getBytes(StandardCharsets.UTF_8));
            stream.flush();
        }
    }

    static BackupDocument readAndValidate(Context context, Uri uri)
            throws IOException, BackupFormatException {
        InputStream in = context.getContentResolver().openInputStream(uri);
        if (in == null) {
            throw new IOException("Unable to open selected backup file");
        }
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int read;
        try (InputStream stream = in) {
            while ((read = stream.read(chunk)) != -1) {
                if (buffer.size() + read > AlarmBackupCodec.MAX_BACKUP_BYTES) {
                    throw new BackupFormatException(
                            BackupFormatException.Reason.PAYLOAD_TOO_LARGE,
                            "Backup file exceeds 2 MiB limit");
                }
                buffer.write(chunk, 0, read);
            }
        }
        String json = new String(buffer.toByteArray(), StandardCharsets.UTF_8);
        return AlarmBackupCodec.decode(json);
    }

    static ImportResult applyImport(
            Context context,
            AlarmScheduleStore store,
            AlarmRegistrationGateway gateway,
            BackupDocument document,
            ImportMode mode) {
        return applyImport(context, store, gateway, document, mode, null);
    }

    static ImportResult applyImport(
            Context context,
            AlarmScheduleStore store,
            AlarmRegistrationGateway gateway,
            BackupDocument document,
            ImportMode mode,
            List<StoredAlarm> expectedExisting) {
        // Perform external ringtone I/O before entering the store's critical section.
        String defaultTitle = context.getString(R.string.default_alarm_sound);
        Map<String, Boolean> ringtoneAvailability = AlarmBackupCodec.resolveRingtoneAvailability(
                document.alarms, uriStr -> isRingtoneAvailable(context, uriStr));
        Predicate<String> inMemoryRingtoneCheck =
                uriStr -> Boolean.TRUE.equals(ringtoneAvailability.get(uriStr));

        SharedPreferences prefs = DirectBootStorage.alarmPreferences(context);
        BackupSettings settings = document.settings;
        List<NapPreset> presets = settings.quickNapPresets;
        String targetUrl = settings.holidaySyncUrl.isEmpty()
                ? HolidaySyncManager.DEFAULT_SYNC_URL : settings.holidaySyncUrl;
        boolean hasCachedCalendar = !settings.cachedHolidayDates.isEmpty()
                || !settings.cachedWorkdayDates.isEmpty();
        AtomicBoolean languageChangedRef = new AtomicBoolean(false);
        AtomicBoolean holidayUrlChangedRef = new AtomicBoolean(false);

        Consumer<SharedPreferences.Editor> applySettingsEdits = editor -> {
            String previousLang = LocalizationManager.getLanguage(context);
            boolean languageChanged = !settings.language.equals(previousLang);
            boolean holidayUrlChanged = !targetUrl.equals(HolidaySyncManager.getSyncUrl(prefs));
            languageChangedRef.set(languageChanged);
            holidayUrlChangedRef.set(holidayUrlChanged);

            editor.putBoolean(SettingsActivity.KEY_ADVANCE_ENABLED, settings.advanceNotificationEnabled)
                    .putInt(SettingsActivity.KEY_ADVANCE_MINUTES, settings.advanceNotificationMinutes)
                    .putInt(SnoozePolicy.KEY_MINUTES, settings.snoozeIntervalMinutes)
                    .putInt(SnoozePolicy.KEY_LIMIT, settings.snoozeMaxCount)
                    .putInt(RingTimeoutPolicy.KEY_MINUTES, settings.ringTimeoutMinutes)
                    .putBoolean(SettingsActivity.KEY_POWER_DISMISS, settings.powerButtonDismissEnabled)
                    .putString(SettingsActivity.KEY_VOLUME_KEY_ACTION, settings.volumeKeyAction)
                    .putBoolean(
                            SettingsActivity.KEY_MATH_CHALLENGE_ENABLED, settings.mathChallengeEnabled)
                    .putInt(
                            SettingsActivity.KEY_MATH_CHALLENGE_DIFFICULTY,
                            settings.mathChallengeDifficulty)
                    .putBoolean(SettingsActivity.KEY_DELETE_EXPIRED_ALARMS, settings.deleteExpiredAlarmsEnabled)
                    .putInt(CrescendoPolicy.KEY_CRESCENDO_SECONDS, settings.crescendoSeconds)
                    .putInt(SettingsActivity.KEY_NAP_SLOT_1_VAL, presets.get(0).value)
                    .putString(SettingsActivity.KEY_NAP_SLOT_1_UNIT, presets.get(0).unit)
                    .putInt(SettingsActivity.KEY_NAP_SLOT_2_VAL, presets.get(1).value)
                    .putString(SettingsActivity.KEY_NAP_SLOT_2_UNIT, presets.get(1).unit)
                    .putInt(SettingsActivity.KEY_NAP_SLOT_3_VAL, presets.get(2).value)
                    .putString(SettingsActivity.KEY_NAP_SLOT_3_UNIT, presets.get(2).unit)
                    .putInt(SettingsActivity.KEY_NAP_SLOT_4_VAL, presets.get(3).value)
                    .putString(SettingsActivity.KEY_NAP_SLOT_4_UNIT, presets.get(3).unit)
                    .putString(LocalizationManager.KEY_APP_LANGUAGE, settings.language);
            if (holidayUrlChanged) {
                editor.putString(HolidaySyncManager.KEY_HOLIDAY_SYNC_URL, targetUrl)
                        .remove(HolidaySyncManager.KEY_LAST_SYNC_TIME)
                        .putBoolean(HolidaySyncManager.KEY_LAST_SYNC_STATUS, false);
            }
            if (hasCachedCalendar) {
                editor.putStringSet(
                                HolidaySyncManager.KEY_CACHED_HOLIDAYS,
                                new HashSet<>(settings.cachedHolidayDates))
                        .putStringSet(
                                HolidaySyncManager.KEY_CACHED_WORKDAYS,
                                new HashSet<>(settings.cachedWorkdayDates));
            }
        };

        ImportCommitResult commitResult;
        if (store instanceof SharedPreferencesAlarmScheduleStore) {
            commitResult = ((SharedPreferencesAlarmScheduleStore) store)
                    .applyBackupImportAtomically(
                            document.alarms,
                            mode,
                            expectedExisting,
                            inMemoryRingtoneCheck,
                            defaultTitle,
                            applySettingsEdits);
        } else {
            commitResult = store.applyBackupImportAtomically(
                    document.alarms,
                    mode,
                    expectedExisting,
                    inMemoryRingtoneCheck,
                    defaultTitle);
            if (commitResult.committed) {
                SharedPreferences.Editor editor = prefs.edit();
                applySettingsEdits.accept(editor);
                if (!editor.commit()) {
                    throw new IllegalStateException("Unable to durably write imported settings");
                }
            }
        }

        if (commitResult.conflictDetected) {
            return ImportResult.conflict(commitResult.previousAlarms);
        }

        if (hasCachedCalendar) {
            HolidaySyncManager.invalidateCache();
        }
        if (languageChangedRef.get()) {
            LocalizationManager.applySystemLocale(context, settings.language);
        }
        if (mode == ImportMode.REPLACE) {
            Set<Long> retainedIds = new HashSet<>();
            for (StoredAlarm alarm : commitResult.committedAlarms) {
                retainedIds.add(alarm.id);
            }
            for (StoredAlarm old : commitResult.previousAlarms) {
                if (!retainedIds.contains(old.id)) {
                    synchronized (AlarmScheduleReconciler.gatewayLockFor(old.id)) {
                        StoredAlarm current = store.findById(old.id);
                        if (current == null || !current.enabled) {
                            gateway.cancel(old.id);
                            gateway.cancelAdvanceNotification(old.id);
                        }
                    }
                }
            }
        }

        return ImportResult.success(
                document.alarms.size(),
                commitResult.committedAlarms.size(),
                commitResult.ringtoneFallbackCount,
                languageChangedRef.get(),
                holidayUrlChangedRef.get());
    }

    static boolean isRingtoneAvailable(Context context, String uriString) {
        if (uriString == null || uriString.trim().isEmpty()
                || AlarmRingtoneMode.isSilent(uriString)) {
            return true;
        }
        Uri defaultUri = Settings.System.DEFAULT_ALARM_ALERT_URI;
        if (defaultUri != null && defaultUri.toString().equals(uriString)) {
            return true;
        }
        try {
            Uri uri = Uri.parse(uriString);
            if (uri == null || uri.getScheme() == null) {
                return false;
            }
            try (AssetFileDescriptor afd = context.getContentResolver().openAssetFileDescriptor(uri, "r")) {
                return afd != null;
            }
        } catch (IOException | RuntimeException unavailable) {
            return false;
        }
    }

    private static BackupSettings readSettings(Context context, SharedPreferences prefs) {
        String language = LocalizationManager.getLanguage(context);
        if (!AlarmBackupCodec.LANG_ZH.equals(language)
                && !AlarmBackupCodec.LANG_EN.equals(language)) {
            language = AlarmBackupCodec.LANG_SYSTEM;
        }
        boolean advEnabled = prefs.getBoolean(SettingsActivity.KEY_ADVANCE_ENABLED, true);
        int advMinutes = prefs.getInt(SettingsActivity.KEY_ADVANCE_MINUTES, 30);
        if (advMinutes != 15 && advMinutes != 30 && advMinutes != 45 && advMinutes != 60) {
            advMinutes = 30;
        }
        int snoozeMinutes = prefs.getInt(SnoozePolicy.KEY_MINUTES, SnoozePolicy.DEFAULT_MINUTES);
        if (snoozeMinutes < 1 || snoozeMinutes > 60) {
            snoozeMinutes = SnoozePolicy.DEFAULT_MINUTES;
        }
        int snoozeLimit = prefs.getInt(SnoozePolicy.KEY_LIMIT, SnoozePolicy.DEFAULT_LIMIT);
        if (snoozeLimit < -1) {
            snoozeLimit = SnoozePolicy.DEFAULT_LIMIT;
        }
        int ringTimeoutMinutes = RingTimeoutPolicy.minutes(context);
        boolean powerDismiss = prefs.getBoolean(
                SettingsActivity.KEY_POWER_DISMISS, SettingsActivity.DEFAULT_POWER_DISMISS);
        String rawVolumeAction;
        try {
            rawVolumeAction = prefs.getString(
                    SettingsActivity.KEY_VOLUME_KEY_ACTION,
                    SettingsActivity.DEFAULT_VOLUME_KEY_ACTION);
        } catch (ClassCastException ignored) {
            rawVolumeAction = SettingsActivity.DEFAULT_VOLUME_KEY_ACTION;
        }
        String volumeKeyAction =
                RingingKeyPolicy.VolumeAction.fromPreference(rawVolumeAction).toPreference();
        boolean mathChallengeEnabled = prefs.getBoolean(
                SettingsActivity.KEY_MATH_CHALLENGE_ENABLED,
                SettingsActivity.DEFAULT_MATH_CHALLENGE_ENABLED);
        int mathChallengeDifficulty = MathChallenge.normalizeDifficulty(
                prefs.getInt(
                        SettingsActivity.KEY_MATH_CHALLENGE_DIFFICULTY,
                        SettingsActivity.DEFAULT_MATH_CHALLENGE_DIFFICULTY));
        boolean deleteExpired = prefs.getBoolean(
                SettingsActivity.KEY_DELETE_EXPIRED_ALARMS,
                SettingsActivity.DEFAULT_DELETE_EXPIRED_ALARMS);
        String holidayUrl = HolidaySyncManager.getSyncUrl(prefs);
        if (!HolidayRules.validSubscription(holidayUrl)) {
            holidayUrl = HolidaySyncManager.DEFAULT_SYNC_URL;
        }

        List<NapPreset> presets = new ArrayList<>(AlarmBackupCodec.NAP_PRESET_COUNT);
        presets.add(readPreset(prefs, SettingsActivity.KEY_NAP_SLOT_1_VAL,
                SettingsActivity.KEY_NAP_SLOT_1_UNIT, 15));
        presets.add(readPreset(prefs, SettingsActivity.KEY_NAP_SLOT_2_VAL,
                SettingsActivity.KEY_NAP_SLOT_2_UNIT, 30));
        presets.add(readPreset(prefs, SettingsActivity.KEY_NAP_SLOT_3_VAL,
                SettingsActivity.KEY_NAP_SLOT_3_UNIT, 45));
        presets.add(readPreset(prefs, SettingsActivity.KEY_NAP_SLOT_4_VAL,
                SettingsActivity.KEY_NAP_SLOT_4_UNIT, 60));

        int crescendoSeconds = CrescendoPolicy.normalizeGlobalDefault(
                prefs.getInt(CrescendoPolicy.KEY_CRESCENDO_SECONDS, CrescendoPolicy.DEFAULT_SECONDS));
        HolidayRules holidayRules = HolidaySyncManager.rules(context);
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
                holidayRules.holidays,
                holidayRules.workdays,
                crescendoSeconds);
    }

    private static NapPreset readPreset(
            SharedPreferences prefs, String valKey, String unitKey, int defaultMinutes) {
        int val = prefs.getInt(valKey, defaultMinutes);
        String unit = prefs.getString(unitKey, SettingsActivity.UNIT_MINUTES);
        boolean hours = SettingsActivity.UNIT_HOURS.equals(unit);
        if ((!hours && !SettingsActivity.UNIT_MINUTES.equals(unit)) || !NapDuration.valid(val, hours)) {
            return new NapPreset(defaultMinutes, SettingsActivity.UNIT_MINUTES);
        }
        return new NapPreset(val, hours ? SettingsActivity.UNIT_HOURS : SettingsActivity.UNIT_MINUTES);
    }
}
