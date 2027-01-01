package com.edom.alarm.ui;

import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertEquals;
import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertFalse;
import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertTrue;

import com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public final class CustomRingtoneResolverTest {
    private static final String FALLBACK = "Custom audio";

    public static void main(String[] args) {
        System.exit(AlarmDeliveryTestSupport.runSuite(
                "CustomRingtoneResolverTest", CustomRingtoneResolverTest::run));
    }

    private static void run() {
        testDisplayNameFromOpenableColumns();
        testFallbackNamingFromUriPathSegments();
        testFallbackLabelWhenMetadataAndPathEmpty();
        testShouldRestoreCustomUri();
        testMissingUriDetection();
        testCustomToneInsertIndex();
    }

    private static void testDisplayNameFromOpenableColumns() {
        assertEquals("rain-on-roof.mp3",
                CustomRingtoneResolver.resolveDisplayName(
                        "rain-on-roof.mp3", "primary:Music/other.mp3", FALLBACK),
                "prefers OpenableColumns.DISPLAY_NAME over URI path segment");
        assertEquals("Morning Piano.ogg",
                CustomRingtoneResolver.resolveDisplayName(
                        "  Morning Piano.ogg  ", "audio:42", FALLBACK),
                "trims whitespace around queried display name");
        assertEquals("rain-on-roof.mp3",
                CustomRingtoneResolver.resolveDisplayName(
                        "   ", "primary:Music/rain-on-roof.mp3", FALLBACK),
                "ignores blank display name and falls back to URI segment");
    }

    private static void testFallbackNamingFromUriPathSegments() {
        assertEquals("rain-on-roof.mp3",
                CustomRingtoneResolver.resolveDisplayName(
                        null, "primary:Music/rain-on-roof.mp3", FALLBACK),
                "extracts filename from SAF document ID with directory path");
        assertEquals("alarm_chime.wav",
                CustomRingtoneResolver.resolveDisplayName(
                        null, "primary:alarm_chime.wav", FALLBACK),
                "extracts filename from SAF document ID with volume prefix");
        assertEquals("custom_bell.mp3",
                CustomRingtoneResolver.resolveDisplayName(
                        null, "custom_bell.mp3", FALLBACK),
                "uses plain last path segment directly");
        assertEquals("Downloads",
                CustomRingtoneResolver.resolveDisplayName(
                        null, "primary:Downloads/", FALLBACK),
                "strips trailing slashes before extracting segment name");
        assertEquals("1234",
                CustomRingtoneResolver.resolveDisplayName(
                        null, "audio:1234", FALLBACK),
                "strips provider prefix from numeric document ID");
    }

    private static void testFallbackLabelWhenMetadataAndPathEmpty() {
        assertEquals(FALLBACK,
                CustomRingtoneResolver.resolveDisplayName(null, null, FALLBACK),
                "returns fallback label when both display name and path segment are null");
        assertEquals(FALLBACK,
                CustomRingtoneResolver.resolveDisplayName("", "   ", FALLBACK),
                "returns fallback label when display name and path segment are blank");
        assertEquals(FALLBACK,
                CustomRingtoneResolver.resolveDisplayName(null, "primary:", FALLBACK),
                "returns fallback label when SAF document ID has nothing after colon");
        assertEquals(FALLBACK,
                CustomRingtoneResolver.resolveDisplayName(null, "///", FALLBACK),
                "returns fallback label when path segment contains only slashes");
    }

    private static void testShouldRestoreCustomUri() {
        List<String> systemUris = Arrays.asList(
                "silent",
                "content://settings/system/alarm_alert",
                "content://media/internal/audio/media/1");
        String customUri = "content://com.android.externalstorage.documents/document/primary%3Arain.mp3";

        assertTrue(CustomRingtoneResolver.shouldRestoreCustomUri(
                customUri, false, systemUris, true),
                "restores readable custom URI not present in system list");
        assertFalse(CustomRingtoneResolver.shouldRestoreCustomUri(
                customUri, false, systemUris, false),
                "does not restore custom URI when read access fails");
        assertFalse(CustomRingtoneResolver.shouldRestoreCustomUri(
                "content://media/internal/audio/media/1", false, systemUris, true),
                "does not duplicate URI already present in system list");
        assertFalse(CustomRingtoneResolver.shouldRestoreCustomUri(
                "silent", true, systemUris, true),
                "never treats silent sentinel as a custom local audio URI");
        assertFalse(CustomRingtoneResolver.shouldRestoreCustomUri(
                null, false, systemUris, true),
                "ignores null selectedUri");
        assertFalse(CustomRingtoneResolver.shouldRestoreCustomUri(
                "", false, systemUris, true),
                "ignores empty selectedUri");
    }

    private static void testMissingUriDetection() {
        List<String> availableUris = Arrays.asList(
                "silent",
                "content://settings/system/alarm_alert",
                "content://media/internal/audio/media/1");
        String missingCustomUri =
                "content://com.android.externalstorage.documents/document/primary%3Adeleted.mp3";

        assertTrue(CustomRingtoneResolver.isSelectedUriMissing(missingCustomUri, availableUris),
                "detects missing custom URI when absent from loaded tones");
        assertTrue(CustomRingtoneResolver.isSelectedUriMissing(
                missingCustomUri, Collections.emptyList()),
                "detects missing URI when loaded list is empty");
        assertFalse(CustomRingtoneResolver.isSelectedUriMissing(
                "content://media/internal/audio/media/1", availableUris),
                "reports available system tone as not missing");
        assertFalse(CustomRingtoneResolver.isSelectedUriMissing(null, availableUris),
                "null selectedUri uses default sound and is not missing");
        assertFalse(CustomRingtoneResolver.isSelectedUriMissing("", availableUris),
                "empty selectedUri uses default sound and is not missing");
    }

    private static void testCustomToneInsertIndex() {
        assertEquals(2, CustomRingtoneResolver.customToneInsertIndex(1, 5),
                "inserts directly below default sound at index 1");
        assertEquals(1, CustomRingtoneResolver.customToneInsertIndex(0, 3),
                "inserts below index 0 when default sound is at index 0");
        assertEquals(2, CustomRingtoneResolver.customToneInsertIndex(1, 2),
                "appends at end when only silent and default exist");
        assertEquals(0, CustomRingtoneResolver.customToneInsertIndex(1, 0),
                "clamps safely to 0 for empty list");
    }
}
