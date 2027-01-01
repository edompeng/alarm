package com.edom.alarm.ui;

import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertEquals;
import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertFalse;
import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertTrue;

import com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport;
import java.io.IOException;
import java.net.MalformedURLException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Locale;

public final class UiFormattingTest {
    public static void main(String[] args) {
        System.exit(AlarmDeliveryTestSupport.runSuite("UiFormattingTest", UiFormattingTest::run));
    }

    private static void run() {
        testSyncErrorClassification();
        testSyncErrorLogSummaryRedactsUntrustedDetails();
        testDefaultAlarmLabelResolution();
        testClockTimeFormatting();
        testCustomDayFormatting();
        testSkippedDateFormatting();
    }

    private static void testSyncErrorClassification() {
        assertEquals(SyncError.URL,
                SyncError.classify(new SyncError.SyncException(SyncError.URL, "Expected an HTTPS calendar URL")),
                "typed URL exception maps to URL");
        assertEquals(SyncError.URL,
                SyncError.classify(new MalformedURLException("bad url")),
                "MalformedURLException maps to URL");

        SyncError.SyncException http503 = new SyncError.SyncException(SyncError.HTTP, 503, "HTTP 503");
        assertEquals(SyncError.HTTP, SyncError.classify(http503), "typed HTTP exception maps to HTTP");
        assertEquals(503, SyncError.httpStatus(http503), "HTTP status code preserved");
        assertEquals(0, SyncError.httpStatus(new IOException("offline")), "non-HTTP error has status 0");

        assertEquals(SyncError.REDIRECT,
                SyncError.classify(new SyncError.SyncException(SyncError.REDIRECT, "Insecure redirect")),
                "typed redirect exception maps to REDIRECT");

        assertEquals(SyncError.NETWORK,
                SyncError.classify(new UnknownHostException("raw.githubusercontent.com")),
                "UnknownHostException maps to NETWORK");
        assertEquals(SyncError.NETWORK,
                SyncError.classify(new SocketTimeoutException("timed out")),
                "SocketTimeoutException maps to NETWORK");

        assertEquals(SyncError.PAYLOAD,
                SyncError.classify(new IOException("Holiday payload exceeds 1 MiB")),
                "oversized payload IOException maps to PAYLOAD");
        assertEquals(SyncError.PAYLOAD,
                SyncError.classify(new IllegalArgumentException("No holiday rules found")),
                "IllegalArgumentException maps to PAYLOAD");
        assertEquals(SyncError.PAYLOAD,
                SyncError.classify(new DateTimeParseException("bad date", "2026-02-30", 0)),
                "DateTimeParseException maps to PAYLOAD");

        assertEquals(SyncError.STORAGE,
                SyncError.classify(new IllegalStateException("Cannot save holiday calendar")),
                "IllegalStateException maps to STORAGE");
    }

    private static void testSyncErrorLogSummaryRedactsUntrustedDetails() {
        String rawDate = "2026-02-30";
        SyncError.SyncException dateError = new SyncError.SyncException(
                SyncError.PAYLOAD,
                "Invalid calendar date: " + rawDate,
                new DateTimeParseException("Text '" + rawDate + "' could not be parsed", rawDate, 0));
        String dateLog = SyncError.formatLogSummary(dateError);
        assertEquals("Manual holiday sync failed: category=PAYLOAD", dateLog,
                "payload date error logs only controlled category");
        assertFalse(dateLog.contains(rawDate), "log summary must not contain raw subscription date");

        String rawJson = "{\"secret_token\":\"tok_123\",\"holidays\":[\"bad-9999\"]}";
        SyncError.SyncException jsonError = new SyncError.SyncException(
                SyncError.PAYLOAD,
                "Invalid holiday JSON",
                new RuntimeException("Unterminated object at " + rawJson));
        String jsonLog = SyncError.formatLogSummary(jsonError);
        assertEquals("Manual holiday sync failed: category=PAYLOAD", jsonLog,
                "payload JSON error logs only controlled category");
        assertFalse(jsonLog.contains("secret_token") || jsonLog.contains("tok_123") || jsonLog.contains("bad-9999"),
                "log summary must not contain raw subscription JSON");

        SyncError.SyncException http503 = new SyncError.SyncException(
                SyncError.HTTP, 503, "HTTP 503 {\"upstream\":\"internal-host\"}");
        String httpLog = SyncError.formatLogSummary(http503);
        assertEquals("Manual holiday sync failed: category=HTTP status=503", httpLog,
                "HTTP error logs controlled category and status code");
        assertFalse(httpLog.contains("internal-host"),
                "HTTP log summary must not contain raw response or host text");

        SyncError.SyncException httpNoStatus = new SyncError.SyncException(SyncError.HTTP, 0, "HTTP error");
        assertEquals("Manual holiday sync failed: category=HTTP", SyncError.formatLogSummary(httpNoStatus),
                "HTTP error without positive status omits status field");

        MalformedURLException urlError = new MalformedURLException("https://private.example/cal.json?token=abc");
        String urlLog = SyncError.formatLogSummary(urlError);
        assertEquals("Manual holiday sync failed: category=URL", urlLog,
                "URL error logs only controlled category");
        assertFalse(urlLog.contains("private.example") || urlLog.contains("token=abc"),
                "URL log summary must not contain subscription URL or query token");

        UnknownHostException networkError = new UnknownHostException("internal.corp.example");
        String networkLog = SyncError.formatLogSummary(networkError);
        assertEquals("Manual holiday sync failed: category=NETWORK", networkLog,
                "network error logs only controlled category");
        assertFalse(networkLog.contains("internal.corp.example"),
                "network log summary must not contain hostnames");

        assertEquals("Manual holiday sync failed: category=REDIRECT",
                SyncError.formatLogSummary(new SyncError.SyncException(SyncError.REDIRECT, "http://evil.example")),
                "redirect error logs only controlled category");
        assertEquals("Manual holiday sync failed: category=STORAGE",
                SyncError.formatLogSummary(new IllegalStateException("prefs write failed")),
                "storage error logs only controlled category");
        assertEquals("Manual holiday sync failed: category=NETWORK",
                SyncError.formatLogSummary(null),
                "null error safely logs NETWORK category");
    }

    private static void testDefaultAlarmLabelResolution() {
        assertTrue(AlarmUiFormatter.isDefaultAlarmLabel(null), "null label is default");
        assertTrue(AlarmUiFormatter.isDefaultAlarmLabel(""), "empty label is default");
        assertTrue(AlarmUiFormatter.isDefaultAlarmLabel("   "), "whitespace label is default");
        assertTrue(AlarmUiFormatter.isDefaultAlarmLabel("Alarm"), "legacy EN label is default");
        assertTrue(AlarmUiFormatter.isDefaultAlarmLabel("闹钟"), "legacy ZH label is default");
        assertFalse(AlarmUiFormatter.isDefaultAlarmLabel("Morning Run"), "custom label is not default");

        assertEquals("闹钟", AlarmUiFormatter.resolveDisplayLabel("", "闹钟"),
                "blank label resolves to active ZH default");
        assertEquals("闹钟", AlarmUiFormatter.resolveDisplayLabel("Alarm", "闹钟"),
                "legacy EN label resolves to active ZH default");
        assertEquals("Alarm", AlarmUiFormatter.resolveDisplayLabel("闹钟", "Alarm"),
                "legacy ZH label resolves to active EN default");
        assertEquals("Morning Run", AlarmUiFormatter.resolveDisplayLabel("  Morning Run  ", "Alarm"),
                "custom label is preserved and trimmed");
    }

    private static void testClockTimeFormatting() {
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG"));
            assertEquals("07:05", AlarmUiFormatter.formatClockTime(7, 5),
                    "clock time uses Locale.ROOT ASCII digits regardless of default locale");
            assertEquals("23:59", AlarmUiFormatter.formatClockTime(23, 59),
                    "24-hour clock formatting");
        } finally {
            Locale.setDefault(previous);
        }
    }

    private static void testCustomDayFormatting() {
        String[] enDays = {"Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"};
        String[] zhDays = {"日", "一", "二", "三", "四", "五", "六"};

        assertEquals("Every Day",
                AlarmUiFormatter.formatCustomDays(0x7F, enDays, ", ", "Every Day", "Mon - Fri", "Weekends", "Ring Once"),
                "0x7F maps to Every Day");
        assertEquals("Mon - Fri",
                AlarmUiFormatter.formatCustomDays(0x3E, enDays, ", ", "Every Day", "Mon - Fri", "Weekends", "Ring Once"),
                "0x3E maps to Mon - Fri");
        assertEquals("Weekends",
                AlarmUiFormatter.formatCustomDays(0x41, enDays, ", ", "Every Day", "Mon - Fri", "Weekends", "Ring Once"),
                "0x41 maps to Weekends");
        assertEquals("Ring Once",
                AlarmUiFormatter.formatCustomDays(0, enDays, ", ", "Every Day", "Mon - Fri", "Weekends", "Ring Once"),
                "empty bitmask falls back to Ring Once");

        int monWedFri = (1 << 1) | (1 << 3) | (1 << 5);
        assertEquals("Mon, Wed, Fri",
                AlarmUiFormatter.formatCustomDays(monWedFri, enDays, ", ", "Every Day", "Mon - Fri", "Weekends", "Ring Once"),
                "EN custom days use ', ' separator");
        assertEquals("一、三、五",
                AlarmUiFormatter.formatCustomDays(monWedFri, zhDays, "、", "每天", "周一至周五", "周末", "仅响一次"),
                "ZH custom days use '、' separator");
    }

    private static void testSkippedDateFormatting() {
        String enFormatted = AlarmUiFormatter.formatSkippedDate("2026-05-01", Locale.ENGLISH);
        assertFalse("2026-05-01".equals(enFormatted), "EN skipped date is not raw ISO format");
        assertTrue(enFormatted.contains("2026") && enFormatted.contains("May"),
                "EN skipped date uses localized month name: " + enFormatted);

        String zhFormatted = AlarmUiFormatter.formatSkippedDate("2026-05-01", Locale.SIMPLIFIED_CHINESE);
        assertFalse("2026-05-01".equals(zhFormatted), "ZH skipped date is not raw ISO format");
        assertTrue(zhFormatted.contains("2026") && zhFormatted.contains("5") && zhFormatted.contains("1"),
                "ZH skipped date contains year, month, and day: " + zhFormatted);

        assertEquals("not-a-date", AlarmUiFormatter.formatSkippedDate("not-a-date", Locale.ENGLISH),
                "malformed date falls back to raw string");
        assertEquals("", AlarmUiFormatter.formatSkippedDate(null, Locale.ENGLISH),
                "null date returns empty string");

        // Verify valid leap day parses cleanly
        String leap = AlarmUiFormatter.formatSkippedDate(LocalDate.of(2028, 2, 29).toString(), Locale.ENGLISH);
        assertTrue(leap.contains("2028") && leap.contains("29"), "leap day formats cleanly");
    }
}
