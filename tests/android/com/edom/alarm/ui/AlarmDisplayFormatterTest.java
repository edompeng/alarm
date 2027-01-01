package com.edom.alarm.ui;

import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertEquals;
import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertTrue;

import com.edom.alarm.core.scheduler.AlarmBackupCodec;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.BackupDocument;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.BackupSettings;
import com.edom.alarm.core.scheduler.AlarmBackupCodec.NapPreset;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReason;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReport;
import com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport;
import com.edom.alarm.core.scheduler.AutoBackupRestorePolicy;
import com.edom.alarm.core.scheduler.DirectBootStoragePolicy;
import com.edom.alarm.core.scheduler.DirectBootStoragePolicy.MigrationOutcome;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

public final class AlarmDisplayFormatterTest {

    public static void main(String[] args) {
        System.exit(AlarmDeliveryTestSupport.runSuite(
                "AlarmDisplayFormatterTest", AlarmDisplayFormatterTest::run));
    }

    private static void run() {
        testFormatterCacheReuse();
        testEnglishAndChineseParity();
        testTodayTomorrowAndFutureDate();
        testCustomWeekdayBitmask();
        testLanguageSwitchFormatting();
        testBackupImportLanguageFormatting();
        testRestoreAndMigrationLanguageFormatting();
    }

    private static void testFormatterCacheReuse() {
        DateTimeFormatter enTime1 = AlarmDisplayFormatter.timeFormatter(Locale.ENGLISH);
        DateTimeFormatter enTime2 = AlarmDisplayFormatter.timeFormatter(Locale.ENGLISH);
        DateTimeFormatter zhTime1 = AlarmDisplayFormatter.timeFormatter(Locale.SIMPLIFIED_CHINESE);
        DateTimeFormatter zhTime2 = AlarmDisplayFormatter.timeFormatter(Locale.SIMPLIFIED_CHINESE);

        assertTrue(enTime1 == enTime2, "English time formatter must be reused from cache");
        assertTrue(zhTime1 == zhTime2, "Chinese time formatter must be reused from cache");
        assertTrue(enTime1 != zhTime1, "Distinct locales must have distinct cached time formatters");

        DateTimeFormatter enDate1 = AlarmDisplayFormatter.dateFormatter(Locale.ENGLISH);
        DateTimeFormatter enDate2 = AlarmDisplayFormatter.dateFormatter(Locale.ENGLISH);
        DateTimeFormatter zhDate1 = AlarmDisplayFormatter.dateFormatter(Locale.SIMPLIFIED_CHINESE);
        DateTimeFormatter zhDate2 = AlarmDisplayFormatter.dateFormatter(Locale.SIMPLIFIED_CHINESE);

        assertTrue(enDate1 == enDate2, "English date formatter must be reused from cache");
        assertTrue(zhDate1 == zhDate2, "Chinese date formatter must be reused from cache");
        assertTrue(enDate1 != zhDate1, "Distinct locales must have distinct cached date formatters");
    }

    private static void testEnglishAndChineseParity() {
        ZoneId zone = ZoneId.of("Asia/Shanghai");
        ZonedDateTime sample = ZonedDateTime.of(2026, 12, 30, 7, 5, 0, 0, zone);
        long triggerMs = sample.toInstant().toEpochMilli();
        LocalDate sampleDate = sample.toLocalDate();

        String expectedEnTime = Instant.ofEpochMilli(triggerMs).atZone(zone)
                .format(DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH));
        assertEquals(expectedEnTime,
                AlarmDisplayFormatter.formatTime(triggerMs, zone, Locale.ENGLISH),
                "English formatted time must match uncached DateTimeFormatter");

        String expectedZhTime = Instant.ofEpochMilli(triggerMs).atZone(zone)
                .format(DateTimeFormatter.ofPattern("HH:mm", Locale.SIMPLIFIED_CHINESE));
        assertEquals(expectedZhTime,
                AlarmDisplayFormatter.formatTime(triggerMs, zone, Locale.SIMPLIFIED_CHINESE),
                "Chinese formatted time must match uncached DateTimeFormatter");

        String expectedEnDate = sampleDate.format(
                DateTimeFormatter.ofPattern("EEE, MMM d", Locale.ENGLISH));
        assertEquals(expectedEnDate,
                AlarmDisplayFormatter.formatDate(sampleDate, Locale.ENGLISH),
                "English formatted date must match uncached DateTimeFormatter");

        String expectedZhDate = sampleDate.format(
                DateTimeFormatter.ofPattern("M月d日 E", Locale.SIMPLIFIED_CHINESE));
        assertEquals(expectedZhDate,
                AlarmDisplayFormatter.formatDate(sampleDate, Locale.SIMPLIFIED_CHINESE),
                "Chinese formatted date must match uncached DateTimeFormatter");
    }

    private static void testTodayTomorrowAndFutureDate() {
        ZoneId zone = ZoneId.of("Asia/Shanghai");
        long nowMs = ZonedDateTime.of(2026, 12, 30, 8, 0, 0, 0, zone).toInstant().toEpochMilli();
        long sameDayMs = ZonedDateTime.of(2026, 12, 30, 21, 30, 0, 0, zone).toInstant().toEpochMilli();
        long tomorrowMs = ZonedDateTime.of(2026, 12, 31, 6, 45, 0, 0, zone).toInstant().toEpochMilli();
        long futureMs = ZonedDateTime.of(2027, 1, 3, 9, 0, 0, 0, zone).toInstant().toEpochMilli();

        assertEquals("Today",
                AlarmDisplayFormatter.formatDate(nowMs, sameDayMs, zone, Locale.ENGLISH, "Today", "Tomorrow"),
                "Same-day trigger returns today label");
        assertEquals("Tomorrow",
                AlarmDisplayFormatter.formatDate(nowMs, tomorrowMs, zone, Locale.ENGLISH, "Today", "Tomorrow"),
                "Next-day trigger returns tomorrow label");
        assertEquals(LocalDate.of(2027, 1, 3).format(DateTimeFormatter.ofPattern("EEE, MMM d", Locale.ENGLISH)),
                AlarmDisplayFormatter.formatDate(nowMs, futureMs, zone, Locale.ENGLISH, "Today", "Tomorrow"),
                "Future English trigger uses cached English date pattern");
        assertEquals(LocalDate.of(2027, 1, 3).format(DateTimeFormatter.ofPattern("M月d日 E", Locale.SIMPLIFIED_CHINESE)),
                AlarmDisplayFormatter.formatDate(nowMs, futureMs, zone, Locale.SIMPLIFIED_CHINESE, "今天", "明天"),
                "Future Chinese trigger uses cached Chinese date pattern");
    }

    private static void testCustomWeekdayBitmask() {
        String[] enDays = {"Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"};
        String[] zhDays = {"周日", "周一", "周二", "周三", "周四", "周五", "周六"};

        assertEquals(null,
                AlarmDisplayFormatter.formatCustomDaysBitmask(0, enDays),
                "Empty bitmask returns null so adapter falls back to repeat_once");
        assertEquals("Mon",
                AlarmDisplayFormatter.formatCustomDaysBitmask(1 << 1, enDays),
                "Single-day bitmask formats without trailing comma");
        assertEquals("Mon, Wed, Fri",
                AlarmDisplayFormatter.formatCustomDaysBitmask((1 << 1) | (1 << 3) | (1 << 5), enDays),
                "Custom English weekday bitmask formats in Sunday..Saturday order");
        assertEquals("周日, 周二, 周六",
                AlarmDisplayFormatter.formatCustomDaysBitmask((1 << 0) | (1 << 2) | (1 << 6), zhDays),
                "Custom Chinese weekday bitmask formats in Sunday..Saturday order");
        assertEquals("Sun, Mon, Tue, Wed, Thu, Fri, Sat",
                AlarmDisplayFormatter.formatCustomDaysBitmask(0x7F, enDays),
                "All 7 bits set formats every weekday");
    }

    private static Locale resolveLocale(String langCode) {
        if ("zh".equals(langCode)) {
            return Locale.SIMPLIFIED_CHINESE;
        }
        if ("en".equals(langCode)) {
            return Locale.ENGLISH;
        }
        return Locale.getDefault();
    }

    private static void testLanguageSwitchFormatting() {
        ZoneId zone = ZoneId.of("Asia/Shanghai");
        long nowMs = ZonedDateTime.of(2026, 12, 30, 8, 0, 0, 0, zone).toInstant().toEpochMilli();
        long futureMs = ZonedDateTime.of(2027, 1, 3, 9, 5, 0, 0, zone).toInstant().toEpochMilli();
        LocalDate futureDate = LocalDate.of(2027, 1, 3);
        String expectedEnDate = futureDate.format(DateTimeFormatter.ofPattern("EEE, MMM d", Locale.ENGLISH));
        String expectedZhDate = futureDate.format(DateTimeFormatter.ofPattern("M月d日 E", Locale.SIMPLIFIED_CHINESE));

        // Simulate switching app_language: en -> zh -> en -> system.
        String currentLang = "en";
        assertEquals(expectedEnDate,
                AlarmDisplayFormatter.formatDate(nowMs, futureMs, zone, resolveLocale(currentLang), "Today", "Tomorrow"),
                "Initial English language formats future date in English");

        currentLang = "zh";
        assertEquals(expectedZhDate,
                AlarmDisplayFormatter.formatDate(nowMs, futureMs, zone, resolveLocale(currentLang), "今天", "明天"),
                "Switching to Chinese immediately formats future date in Chinese");

        currentLang = "en";
        assertEquals(expectedEnDate,
                AlarmDisplayFormatter.formatDate(nowMs, futureMs, zone, resolveLocale(currentLang), "Today", "Tomorrow"),
                "Switching back to English immediately formats future date in English");
        assertTrue(AlarmDisplayFormatter.dateFormatter(Locale.ENGLISH)
                        == AlarmDisplayFormatter.dateFormatter(resolveLocale(currentLang)),
                "Cached English formatter is still reused after language switches");

        Locale previousDefault = Locale.getDefault();
        try {
            Locale.setDefault(Locale.SIMPLIFIED_CHINESE);
            currentLang = "system";
            assertEquals(expectedZhDate,
                    AlarmDisplayFormatter.formatDate(nowMs, futureMs, zone, resolveLocale(currentLang), "今天", "明天"),
                    "System language follows updated default locale");
        } finally {
            Locale.setDefault(previousDefault);
        }
    }

    private static void testBackupImportLanguageFormatting() {
        ZoneId zone = ZoneId.of("Asia/Shanghai");
        long nowMs = ZonedDateTime.of(2026, 12, 30, 8, 0, 0, 0, zone).toInstant().toEpochMilli();
        long futureMs = ZonedDateTime.of(2027, 1, 3, 9, 5, 0, 0, zone).toInstant().toEpochMilli();
        LocalDate futureDate = LocalDate.of(2027, 1, 3);
        String expectedEnDate = futureDate.format(DateTimeFormatter.ofPattern("EEE, MMM d", Locale.ENGLISH));
        String expectedZhDate = futureDate.format(DateTimeFormatter.ofPattern("M月d日 E", Locale.SIMPLIFIED_CHINESE));

        // Simulate exporting and importing a backup that changes app_language from en to zh, then back to en.
        BackupDocument zhDoc = new BackupDocument(
                AlarmBackupCodec.SCHEMA_VERSION,
                nowMs,
                sampleBackupSettings(AlarmBackupCodec.LANG_ZH),
                Collections.emptyList());
        BackupDocument importedZh;
        try {
            importedZh = AlarmBackupCodec.decode(AlarmBackupCodec.encode(zhDoc));
        } catch (AlarmBackupCodec.BackupFormatException e) {
            throw new AssertionError("Failed to decode Chinese backup document", e);
        }
        assertEquals(AlarmBackupCodec.LANG_ZH, importedZh.settings.language, "Imported backup carries zh language");
        assertEquals(expectedZhDate,
                AlarmDisplayFormatter.formatDate(
                        nowMs, futureMs, zone, resolveLocale(importedZh.settings.language), "今天", "明天"),
                "Formatting with imported zh language produces Chinese date");

        BackupDocument enDoc = new BackupDocument(
                AlarmBackupCodec.SCHEMA_VERSION,
                nowMs,
                sampleBackupSettings(AlarmBackupCodec.LANG_EN),
                Collections.emptyList());
        BackupDocument importedEn;
        try {
            importedEn = AlarmBackupCodec.decode(AlarmBackupCodec.encode(enDoc));
        } catch (AlarmBackupCodec.BackupFormatException e) {
            throw new AssertionError("Failed to decode English backup document", e);
        }
        assertEquals(AlarmBackupCodec.LANG_EN, importedEn.settings.language, "Imported backup carries en language");
        assertEquals(expectedEnDate,
                AlarmDisplayFormatter.formatDate(
                        nowMs, futureMs, zone, resolveLocale(importedEn.settings.language), "Today", "Tomorrow"),
                "Formatting with imported en language produces English date");
    }

    private static BackupSettings sampleBackupSettings(String language) {
        return new BackupSettings(
                language,
                true,
                30,
                10,
                3,
                true,
                false,
                "",
                Arrays.asList(
                        new NapPreset(15, AlarmBackupCodec.UNIT_MINUTES),
                        new NapPreset(30, AlarmBackupCodec.UNIT_MINUTES),
                        new NapPreset(45, AlarmBackupCodec.UNIT_MINUTES),
                        new NapPreset(60, AlarmBackupCodec.UNIT_MINUTES)));
    }

    private static void testRestoreAndMigrationLanguageFormatting() {
        ZoneId zone = ZoneId.of("Asia/Shanghai");
        long nowMs = ZonedDateTime.of(2026, 12, 30, 8, 0, 0, 0, zone).toInstant().toEpochMilli();
        long futureMs = ZonedDateTime.of(2027, 1, 3, 9, 5, 0, 0, zone).toInstant().toEpochMilli();
        LocalDate futureDate = LocalDate.of(2027, 1, 3);
        String expectedEnDate = futureDate.format(DateTimeFormatter.ofPattern("EEE, MMM d", Locale.ENGLISH));
        String expectedZhDate = futureDate.format(DateTimeFormatter.ofPattern("M月d日 E", Locale.SIMPLIFIED_CHINESE));

        // 1. Direct Boot CE -> DE migration writes app_language directly into DE preferences.
        Map<String, String> cePrefs = new HashMap<>();
        cePrefs.put("app_language", "zh");
        Map<String, String> dePrefs = new HashMap<>();
        boolean[] migratedMarker = {false};
        MigrationOutcome outcome = DirectBootStoragePolicy.migrateIfNeeded(
                new DirectBootStoragePolicy.MigrationGateway() {
                    @Override
                    public boolean isUserUnlocked() {
                        return true;
                    }

                    @Override
                    public boolean isMigrationMarkerPresent() {
                        return migratedMarker[0];
                    }

                    @Override
                    public boolean hasExistingDeviceProtectedData() {
                        return !dePrefs.isEmpty();
                    }

                    @Override
                    public boolean moveSharedPreferencesFromCredentialEncrypted() {
                        dePrefs.putAll(cePrefs);
                        return true;
                    }

                    @Override
                    public boolean markMigrated() {
                        migratedMarker[0] = true;
                        return true;
                    }
                });
        assertEquals(MigrationOutcome.MIGRATED, outcome, "CE-to-DE migration succeeds");
        assertEquals("zh", dePrefs.get("app_language"), "Migrated DE preferences contain zh");
        assertEquals(expectedZhDate,
                AlarmDisplayFormatter.formatDate(
                        nowMs, futureMs, zone, resolveLocale(dePrefs.get("app_language")), "今天", "明天"),
                "Formatting after CE-to-DE migration uses migrated zh language");

        // 2. Auto Backup restore writes app_language directly to preferences without calling setLanguage.
        dePrefs.put("app_language", "en");
        ReconcileReport report = AutoBackupRestorePolicy.finishRestore(
                new AutoBackupRestorePolicy.RestoreGateway() {
                    @Override
                    public void sanitizeRestoredState() {
                        dePrefs.remove(AutoBackupRestorePolicy.KEY_MISSED_OUTCOMES);
                        dePrefs.put(AutoBackupRestorePolicy.KEY_PENDING_RESTORE_RECONCILE, "true");
                    }

                    @Override
                    public boolean clearPendingRestoreReconcile() {
                        dePrefs.remove(AutoBackupRestorePolicy.KEY_PENDING_RESTORE_RECONCILE);
                        return true;
                    }
                },
                () -> new ReconcileReport(
                        ReconcileReason.BACKUP_RESTORED,
                        true,
                        Collections.emptyList(),
                        Collections.emptyList(),
                        nowMs));
        assertTrue(report.completed, "Auto Backup restore reconciliation completes");
        assertEquals("en", dePrefs.get("app_language"), "Restored preferences preserve en language");
        assertEquals(expectedEnDate,
                AlarmDisplayFormatter.formatDate(
                        nowMs, futureMs, zone, resolveLocale(dePrefs.get("app_language")), "Today", "Tomorrow"),
                "Formatting after Auto Backup restore immediately reflects restored en language");
    }
}
