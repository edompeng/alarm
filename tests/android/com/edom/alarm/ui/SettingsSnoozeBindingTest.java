package com.edom.alarm.ui;

import com.edom.alarm.core.challenge.RingingKeyPolicy;
import com.edom.alarm.core.scheduler.SnoozePolicy;
import com.edom.alarm.ui.SettingsSnoozeBinding.OptionList;
import com.edom.alarm.ui.SettingsSnoozeBinding.SpinnerSelectionGuard;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Unit tests for SettingsActivity spinner custom-value preservation,
 * open/rotate/leave non-mutation guarantees, and user-only persistence.
 */
public final class SettingsSnoozeBindingTest {
    public static void main(String[] args) {
        preservesCustomIntervalAndLimitValues();
        preservesCustomCrescendoAndRingTimeoutValues();
        preservesAllFourVolumeKeyOptionsAndGuardsRotation();
        invalidValuesDisplayDefaultsWithoutMutatingStoredPrefs();
        openRotateLeaveDoesNotModifyOriginalCustomValues();
        postLayoutCallbackAfterBindingClearedDoesNotOverwrite();
        explicitUserSelectionPersistsAndUpdatesBoundPosition();
        System.out.println("SettingsSnoozeBindingTest passed");
    }

    private static void preservesCustomIntervalAndLimitValues() {
        OptionList interval7 = SettingsSnoozeBinding.buildIntervalOptions(7);
        assertTrue(interval7.includesCustomValue, "7 minutes should be marked as custom");
        assertEqual(7, interval7.selectedValue(), "7 minutes should remain selected");
        assertArrayEqual(
                new int[]{1, 5, 7, 10, 15, 20, 30, 60},
                interval7.values,
                "7 minutes should be inserted in ascending order");
        assertEqual(2, interval7.selectedIndex, "7 minutes index");

        OptionList limit4 = SettingsSnoozeBinding.buildLimitOptions(4);
        assertTrue(limit4.includesCustomValue, "4 times should be marked as custom");
        assertEqual(4, limit4.selectedValue(), "4 times should remain selected");
        assertArrayEqual(
                new int[]{0, 1, 2, 3, 4, 5, -1},
                limit4.values,
                "4 times should be inserted in ascending order before unlimited (-1)");
        assertEqual(4, limit4.selectedIndex, "4 times index");

        OptionList limit10 = SettingsSnoozeBinding.buildLimitOptions(10);
        assertTrue(limit10.includesCustomValue, "10 times should be marked as custom");
        assertArrayEqual(
                new int[]{0, 1, 2, 3, 5, 10, -1},
                limit10.values,
                "10 times should appear before unlimited (-1)");
        assertEqual(5, limit10.selectedIndex, "10 times index");

        OptionList presetInterval = SettingsSnoozeBinding.buildIntervalOptions(15);
        assertFalse(presetInterval.includesCustomValue, "preset 15m is not custom");
        assertEqual(15, presetInterval.selectedValue(), "preset 15m selected");

        OptionList presetUnlimited = SettingsSnoozeBinding.buildLimitOptions(-1);
        assertFalse(presetUnlimited.includesCustomValue, "preset unlimited is not custom");
        assertEqual(-1, presetUnlimited.selectedValue(), "preset unlimited selected");
    }

    private static void preservesCustomCrescendoAndRingTimeoutValues() {
        OptionList crescendoPreset = SettingsSnoozeBinding.buildCrescendoOptions(15);
        assertFalse(crescendoPreset.includesCustomValue, "preset 15s crescendo is not custom");
        assertEqual(15, crescendoPreset.selectedValue(), "preset 15s crescendo selected");

        OptionList crescendoCustom = SettingsSnoozeBinding.buildCrescendoOptions(20);
        assertTrue(crescendoCustom.includesCustomValue, "20s crescendo should be marked as custom");
        assertEqual(20, crescendoCustom.selectedValue(), "20s crescendo should remain selected");
        assertArrayEqual(
                new int[]{0, 5, 10, 15, 20, 30, 60},
                crescendoCustom.values,
                "20s crescendo should be inserted in ascending order");
        assertEqual(4, crescendoCustom.selectedIndex, "20s crescendo index");

        OptionList timeoutPreset = SettingsSnoozeBinding.buildRingTimeoutOptions(10);
        assertFalse(timeoutPreset.includesCustomValue, "preset 10m timeout is not custom");
        assertEqual(10, timeoutPreset.selectedValue(), "preset 10m timeout selected");

        OptionList timeoutCustom = SettingsSnoozeBinding.buildRingTimeoutOptions(45);
        assertTrue(timeoutCustom.includesCustomValue, "45m timeout should be marked as custom");
        assertEqual(45, timeoutCustom.selectedValue(), "45m timeout should remain selected");
        assertArrayEqual(
                new int[]{1, 5, 10, 15, 20, 30, 45},
                timeoutCustom.values,
                "45m timeout should be appended in ascending order");
        assertEqual(6, timeoutCustom.selectedIndex, "45m timeout index");
    }

    private static void preservesAllFourVolumeKeyOptionsAndGuardsRotation() {
        RingingKeyPolicy.VolumeAction[] expected = {
                RingingKeyPolicy.VolumeAction.SNOOZE,
                RingingKeyPolicy.VolumeAction.DISMISS,
                RingingKeyPolicy.VolumeAction.VOLUME,
                RingingKeyPolicy.VolumeAction.NONE
        };
        assertEqual(4, SettingsSnoozeBinding.VOLUME_KEY_ACTIONS.length, "must expose all 4 volume actions");
        for (int i = 0; i < expected.length; i++) {
            OptionList opts = SettingsSnoozeBinding.buildVolumeKeyOptions(expected[i]);
            assertEqual(4, opts.values.length, "volume action option count");
            assertEqual(i, opts.selectedIndex, "selected index for " + expected[i]);
            assertTrue(
                    SettingsSnoozeBinding.volumeActionAt(opts.selectedValue()) == expected[i],
                    "resolved action matches " + expected[i]);
        }

        // Open/rotate/leave with VOLUME selected must not overwrite stored preference.
        AtomicInteger prefVolumeIdx = new AtomicInteger(2);
        AtomicInteger writes = new AtomicInteger(0);
        OptionList opts1 = SettingsSnoozeBinding.buildVolumeKeyOptions(RingingKeyPolicy.VolumeAction.VOLUME);
        SpinnerSelectionGuard guard1 = new SpinnerSelectionGuard();
        guard1.bind(opts1);
        simulateCallback(guard1, opts1.selectedIndex, false, prefVolumeIdx, writes);
        simulateCallback(guard1, 0, false, prefVolumeIdx, writes);
        assertEqual(0, writes.get(), "post-layout/spurious callbacks must not mutate volume key pref");
        assertEqual(2, prefVolumeIdx.get(), "VOLUME action index must remain intact");

        // Explicit user selection to NONE (index 3) persists once.
        guard1.onUserInteraction();
        simulateCallback(guard1, 3, false, prefVolumeIdx, writes);
        assertEqual(1, writes.get(), "explicit volume key selection should write once");
        assertTrue(
                SettingsSnoozeBinding.volumeActionAt(prefVolumeIdx.get()) == RingingKeyPolicy.VolumeAction.NONE,
                "NONE action should be persisted");
    }

    private static void invalidValuesDisplayDefaultsWithoutMutatingStoredPrefs() {
        AtomicInteger storedMinutes = new AtomicInteger(0);
        AtomicInteger storedLimit = new AtomicInteger(-5);
        AtomicInteger writes = new AtomicInteger(0);

        OptionList intervalOptions = SettingsSnoozeBinding.buildIntervalOptions(storedMinutes.get());
        OptionList limitOptions = SettingsSnoozeBinding.buildLimitOptions(storedLimit.get());

        assertEqual(SnoozePolicy.DEFAULT_MINUTES, intervalOptions.selectedValue(), "invalid interval displays default");
        assertEqual(SnoozePolicy.DEFAULT_LIMIT, limitOptions.selectedValue(), "invalid limit displays default");

        SpinnerSelectionGuard minutesGuard = new SpinnerSelectionGuard();
        SpinnerSelectionGuard limitGuard = new SpinnerSelectionGuard();
        minutesGuard.bind(intervalOptions);
        limitGuard.bind(limitOptions);

        // Post-layout callbacks arrive AFTER mBindingViews has been cleared (false).
        if (minutesGuard.onItemSelected(intervalOptions.selectedIndex, false) != null) {
            writes.incrementAndGet();
        }
        if (limitGuard.onItemSelected(limitOptions.selectedIndex, false) != null) {
            writes.incrementAndGet();
        }
        // Even a spurious callback to position 0 without user interaction must not write.
        if (minutesGuard.onItemSelected(0, false) != null) {
            writes.incrementAndGet();
        }
        if (limitGuard.onItemSelected(0, false) != null) {
            writes.incrementAndGet();
        }

        assertEqual(0, writes.get(), "opening/leaving with invalid values must not write prefs");
        assertEqual(0, storedMinutes.get(), "original invalid minutes untouched");
        assertEqual(-5, storedLimit.get(), "original invalid limit untouched");
    }

    private static void openRotateLeaveDoesNotModifyOriginalCustomValues() {
        AtomicInteger prefMinutes = new AtomicInteger(7);
        AtomicInteger prefLimit = new AtomicInteger(4);
        AtomicInteger prefCrescendo = new AtomicInteger(20);
        AtomicInteger prefTimeout = new AtomicInteger(45);
        AtomicInteger writeCount = new AtomicInteger(0);

        // 1. Open SettingsActivity
        SpinnerSelectionGuard minutesGuard = new SpinnerSelectionGuard();
        SpinnerSelectionGuard limitGuard = new SpinnerSelectionGuard();
        SpinnerSelectionGuard crescendoGuard = new SpinnerSelectionGuard();
        SpinnerSelectionGuard timeoutGuard = new SpinnerSelectionGuard();
        OptionList minOpts1 = SettingsSnoozeBinding.buildIntervalOptions(prefMinutes.get());
        OptionList limOpts1 = SettingsSnoozeBinding.buildLimitOptions(prefLimit.get());
        OptionList cresOpts1 = SettingsSnoozeBinding.buildCrescendoOptions(prefCrescendo.get());
        OptionList timeOpts1 = SettingsSnoozeBinding.buildRingTimeoutOptions(prefTimeout.get());
        minutesGuard.bind(minOpts1);
        limitGuard.bind(limOpts1);
        crescendoGuard.bind(cresOpts1);
        timeoutGuard.bind(timeOpts1);

        // Post-layout callbacks fire after mBindingViews == false.
        simulateCallback(minutesGuard, minOpts1.selectedIndex, false, prefMinutes, writeCount);
        simulateCallback(limitGuard, limOpts1.selectedIndex, false, prefLimit, writeCount);
        simulateCallback(crescendoGuard, cresOpts1.selectedIndex, false, prefCrescendo, writeCount);
        simulateCallback(timeoutGuard, timeOpts1.selectedIndex, false, prefTimeout, writeCount);

        // 2. Rotate / recreate SettingsActivity
        SpinnerSelectionGuard rotatedMinutesGuard = new SpinnerSelectionGuard();
        SpinnerSelectionGuard rotatedLimitGuard = new SpinnerSelectionGuard();
        SpinnerSelectionGuard rotatedCrescendoGuard = new SpinnerSelectionGuard();
        SpinnerSelectionGuard rotatedTimeoutGuard = new SpinnerSelectionGuard();
        OptionList minOpts2 = SettingsSnoozeBinding.buildIntervalOptions(prefMinutes.get());
        OptionList limOpts2 = SettingsSnoozeBinding.buildLimitOptions(prefLimit.get());
        OptionList cresOpts2 = SettingsSnoozeBinding.buildCrescendoOptions(prefCrescendo.get());
        OptionList timeOpts2 = SettingsSnoozeBinding.buildRingTimeoutOptions(prefTimeout.get());
        rotatedMinutesGuard.bind(minOpts2);
        rotatedLimitGuard.bind(limOpts2);
        rotatedCrescendoGuard.bind(cresOpts2);
        rotatedTimeoutGuard.bind(timeOpts2);

        // Simulated binding callback + post-layout callback + framework restore callback.
        simulateCallback(rotatedMinutesGuard, 0, true, prefMinutes, writeCount);
        simulateCallback(rotatedMinutesGuard, minOpts2.selectedIndex, false, prefMinutes, writeCount);
        simulateCallback(rotatedMinutesGuard, 0, false, prefMinutes, writeCount);
        simulateCallback(rotatedLimitGuard, 0, true, prefLimit, writeCount);
        simulateCallback(rotatedLimitGuard, limOpts2.selectedIndex, false, prefLimit, writeCount);
        simulateCallback(rotatedLimitGuard, 0, false, prefLimit, writeCount);
        simulateCallback(rotatedCrescendoGuard, 0, true, prefCrescendo, writeCount);
        simulateCallback(rotatedCrescendoGuard, cresOpts2.selectedIndex, false, prefCrescendo, writeCount);
        simulateCallback(rotatedCrescendoGuard, 0, false, prefCrescendo, writeCount);
        simulateCallback(rotatedTimeoutGuard, 0, true, prefTimeout, writeCount);
        simulateCallback(rotatedTimeoutGuard, timeOpts2.selectedIndex, false, prefTimeout, writeCount);
        simulateCallback(rotatedTimeoutGuard, 0, false, prefTimeout, writeCount);

        // 3. Leave SettingsActivity without selecting anything
        assertEqual(0, writeCount.get(), "open/rotate/leave must produce zero pref writes");
        assertEqual(7, prefMinutes.get(), "custom 7 minutes must remain intact");
        assertEqual(4, prefLimit.get(), "custom 4 times must remain intact");
        assertEqual(20, prefCrescendo.get(), "custom 20 seconds crescendo must remain intact");
        assertEqual(45, prefTimeout.get(), "custom 45 minutes ring timeout must remain intact");
    }

    private static void postLayoutCallbackAfterBindingClearedDoesNotOverwrite() {
        OptionList opts = SettingsSnoozeBinding.buildIntervalOptions(7);
        SpinnerSelectionGuard guard = new SpinnerSelectionGuard();
        guard.bind(opts);

        // Even if mBindingViews is already false when layout finishes:
        assertTrue(
                guard.onItemSelected(opts.selectedIndex, false) == null,
                "post-layout callback at bound index must not persist");
        assertTrue(
                guard.onItemSelected(0, false) == null,
                "non-user callback at different index must not persist");
    }

    private static void explicitUserSelectionPersistsAndUpdatesBoundPosition() {
        AtomicInteger prefMinutes = new AtomicInteger(7);
        AtomicInteger writeCount = new AtomicInteger(0);

        OptionList opts = SettingsSnoozeBinding.buildIntervalOptions(prefMinutes.get());
        SpinnerSelectionGuard guard = new SpinnerSelectionGuard();
        guard.bind(opts);

        // User opens spinner and picks the same item (7 min, index 2) -> no write.
        guard.onUserInteraction();
        simulateCallback(guard, 2, false, prefMinutes, writeCount);
        assertEqual(0, writeCount.get(), "re-selecting bound item should not write");

        // User opens spinner and picks 15 min (index 4) -> persists 15.
        guard.onUserInteraction();
        simulateCallback(guard, 4, false, prefMinutes, writeCount);
        assertEqual(1, writeCount.get(), "explicit user selection should write once");
        assertEqual(15, prefMinutes.get(), "selected 15 minutes should be persisted");
        assertEqual(4, guard.boundPosition(), "bound position should advance to 4");

        // Subsequent non-user callback must not overwrite 15.
        simulateCallback(guard, 0, false, prefMinutes, writeCount);
        assertEqual(1, writeCount.get(), "spurious callback after user selection must be ignored");
        assertEqual(15, prefMinutes.get(), "value remains 15");

        // User opens spinner again and switches back to custom 7 min (index 2) -> persists 7.
        guard.onUserInteraction();
        simulateCallback(guard, 2, false, prefMinutes, writeCount);
        assertEqual(2, writeCount.get(), "switching back to custom value should write");
        assertEqual(7, prefMinutes.get(), "custom 7 minutes should be restored");
    }

    private static void simulateCallback(
            SpinnerSelectionGuard guard,
            int position,
            boolean isBindingViews,
            AtomicInteger pref,
            AtomicInteger writeCount) {
        Integer selected = guard.onItemSelected(position, isBindingViews);
        if (selected != null && selected != pref.get()) {
            pref.set(selected);
            writeCount.incrementAndGet();
        }
    }

    private static void assertEqual(int expected, int actual, String message) {
        if (expected != actual) {
            throw new AssertionError(message + ": expected=" + expected + ", actual=" + actual);
        }
    }

    private static void assertArrayEqual(int[] expected, int[] actual, String message) {
        if (!Arrays.equals(expected, actual)) {
            throw new AssertionError(
                    message
                            + ": expected="
                            + Arrays.toString(expected)
                            + ", actual="
                            + Arrays.toString(actual));
        }
    }

    private static void assertTrue(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void assertFalse(boolean condition, String message) {
        if (condition) {
            throw new AssertionError(message);
        }
    }
}
