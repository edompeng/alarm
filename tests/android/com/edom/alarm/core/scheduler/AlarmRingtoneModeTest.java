package com.edom.alarm.core.scheduler;

import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedState;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

public final class AlarmRingtoneModeTest {
    private static final String DEFAULT_ALARM_URI = "content://settings/system/alarm_alert";
    private static final String CUSTOM_AUDIO_URI =
            "content://com.android.externalstorage.documents/document/primary%3AMusic%2Fmorning.mp3";

    private AlarmRingtoneModeTest() {}

    public static void main(String[] args) {
        System.exit(AlarmDeliveryTestSupport.runSuite(
                "AlarmRingtoneModeTest", AlarmRingtoneModeTest::run));
    }

    private static void run() {
        silentSentinelSkipsAudioPlayback();
        storageUriNormalizationPreservesSilentAndCustomWhileKeepingDefaultNull();
        customUriPlaysWhenReadableAndFallsBackToDefaultWhenUnreadable();
        backupMergePreservesSilentSentinelAndFallsBackMissingCustomUri();
    }

    private static void silentSentinelSkipsAudioPlayback() {
        AlarmDeliveryTestSupport.assertEquals("silent", AlarmRingtoneMode.SILENT_RINGTONE_URI,
                "silent ringtone sentinel has expected value");
        AlarmDeliveryTestSupport.assertTrue(
                AlarmRingtoneMode.isSilent(AlarmRingtoneMode.SILENT_RINGTONE_URI),
                "isSilent recognizes silent sentinel");
        AlarmDeliveryTestSupport.assertTrue(
                !AlarmRingtoneMode.isSilent(null)
                        && !AlarmRingtoneMode.isSilent("")
                        && !AlarmRingtoneMode.isSilent(DEFAULT_ALARM_URI)
                        && !AlarmRingtoneMode.isSilent(CUSTOM_AUDIO_URI),
                "null, empty, default, and custom URIs are not treated as silent");
        AlarmDeliveryTestSupport.assertTrue(
                !AlarmRingtoneMode.shouldPlayAudio(AlarmRingtoneMode.SILENT_RINGTONE_URI),
                "silent alarms skip audio playback");
        AlarmDeliveryTestSupport.assertTrue(
                AlarmRingtoneMode.shouldPlayAudio(null)
                        && AlarmRingtoneMode.shouldPlayAudio("")
                        && AlarmRingtoneMode.shouldPlayAudio(CUSTOM_AUDIO_URI),
                "default and custom alarms allow audio playback");
        AlarmDeliveryTestSupport.assertEquals(
                Collections.emptyList(),
                AlarmRingtoneMode.resolveAudioFallbackSequence(
                        AlarmRingtoneMode.SILENT_RINGTONE_URI, DEFAULT_ALARM_URI),
                "silent alarm produces no audio fallback candidates");

        AtomicInteger prepareCalls = new AtomicInteger();
        String selected = AlarmRingtoneMode.selectPlayableUri(
                AlarmRingtoneMode.SILENT_RINGTONE_URI, DEFAULT_ALARM_URI, uri -> {
                    prepareCalls.incrementAndGet();
                    return true;
                });
        AlarmDeliveryTestSupport.assertEquals(null, selected,
                "silent alarm selects no audio URI");
        AlarmDeliveryTestSupport.assertEquals(0L, prepareCalls.get(),
                "silent alarm never attempts to prepare audio");
    }

    private static void storageUriNormalizationPreservesSilentAndCustomWhileKeepingDefaultNull() {
        AlarmDeliveryTestSupport.assertEquals(
                AlarmRingtoneMode.SILENT_RINGTONE_URI,
                AlarmRingtoneMode.resolveStorageUri(
                        AlarmRingtoneMode.SILENT_RINGTONE_URI, DEFAULT_ALARM_URI),
                "silent sentinel is preserved for storage");
        AlarmDeliveryTestSupport.assertEquals(
                CUSTOM_AUDIO_URI,
                AlarmRingtoneMode.resolveStorageUri(CUSTOM_AUDIO_URI, DEFAULT_ALARM_URI),
                "custom content:// URI is preserved for storage");
        AlarmDeliveryTestSupport.assertEquals(
                null,
                AlarmRingtoneMode.resolveStorageUri(null, DEFAULT_ALARM_URI),
                "null URI stays null for system default");
        AlarmDeliveryTestSupport.assertEquals(
                null,
                AlarmRingtoneMode.resolveStorageUri("", DEFAULT_ALARM_URI),
                "empty URI maps to null for system default");
        AlarmDeliveryTestSupport.assertEquals(
                null,
                AlarmRingtoneMode.resolveStorageUri(DEFAULT_ALARM_URI, DEFAULT_ALARM_URI),
                "system default alarm URI maps to null for storage");
    }

    private static void customUriPlaysWhenReadableAndFallsBackToDefaultWhenUnreadable() {
        AlarmDeliveryTestSupport.assertEquals(
                Collections.singletonList(DEFAULT_ALARM_URI),
                AlarmRingtoneMode.resolveAudioFallbackSequence(null, DEFAULT_ALARM_URI),
                "null URI resolves to system default alarm tone");
        AlarmDeliveryTestSupport.assertEquals(
                Collections.singletonList(DEFAULT_ALARM_URI),
                AlarmRingtoneMode.resolveAudioFallbackSequence("", DEFAULT_ALARM_URI),
                "empty URI resolves to system default alarm tone");
        AlarmDeliveryTestSupport.assertEquals(
                Arrays.asList(CUSTOM_AUDIO_URI, DEFAULT_ALARM_URI),
                AlarmRingtoneMode.resolveAudioFallbackSequence(CUSTOM_AUDIO_URI, DEFAULT_ALARM_URI),
                "custom URI tries custom file first then system default fallback");

        String readableSelected = AlarmRingtoneMode.selectPlayableUri(
                CUSTOM_AUDIO_URI, DEFAULT_ALARM_URI, CUSTOM_AUDIO_URI::equals);
        AlarmDeliveryTestSupport.assertEquals(CUSTOM_AUDIO_URI, readableSelected,
                "readable custom audio URI is selected without falling back");

        String fallbackSelected = AlarmRingtoneMode.selectPlayableUri(
                CUSTOM_AUDIO_URI, DEFAULT_ALARM_URI, DEFAULT_ALARM_URI::equals);
        AlarmDeliveryTestSupport.assertEquals(DEFAULT_ALARM_URI, fallbackSelected,
                "unreadable custom audio URI falls back to system default tone");
    }

    private static void backupMergePreservesSilentSentinelAndFallsBackMissingCustomUri() {
        StoredAlarm silentAlarm = new StoredAlarm(
                1L, 6, 30, true, 0, 0, "Silent", false,
                AlarmRingtoneMode.SILENT_RINGTONE_URI, "Silent", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "");
        StoredAlarm missingCustomAlarm = new StoredAlarm(
                2L, 7, 0, true, 0, 0, "Custom", false,
                CUSTOM_AUDIO_URI, "morning.mp3", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "");

        List<StoredAlarm> merged = AlarmBackupCodec.mergeAlarms(
                Collections.emptyList(),
                Arrays.asList(silentAlarm, missingCustomAlarm),
                AlarmBackupCodec.ImportMode.REPLACE,
                uri -> false,
                "Default Alarm Sound");

        AlarmDeliveryTestSupport.assertEquals(2L, merged.size(),
                "both alarms are restored");
        AlarmDeliveryTestSupport.assertEquals(
                AlarmRingtoneMode.SILENT_RINGTONE_URI, merged.get(0).ringtoneUri,
                "backup merge preserves silent ringtone sentinel");
        AlarmDeliveryTestSupport.assertEquals(
                null, merged.get(1).ringtoneUri,
                "backup merge falls back missing custom audio URI to default");
    }
}
