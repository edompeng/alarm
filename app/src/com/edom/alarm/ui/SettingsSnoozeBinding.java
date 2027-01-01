package com.edom.alarm.ui;

import com.edom.alarm.core.challenge.RingingKeyPolicy;
import com.edom.alarm.core.scheduler.CrescendoPolicy;
import com.edom.alarm.core.scheduler.RingTimeoutPolicy;
import com.edom.alarm.core.scheduler.SnoozePolicy;

/**
 * Framework-free helpers for SettingsActivity spinner option preservation and
 * user-only spinner selection persistence.
 */
final class SettingsSnoozeBinding {
    static final int[] SNOOZE_INTERVALS = {1, 5, 10, 15, 20, 30, 60};
    static final int[] SNOOZE_LIMITS = {0, 1, 2, 3, 5, -1};
    static final RingingKeyPolicy.VolumeAction[] VOLUME_KEY_ACTIONS = {
            RingingKeyPolicy.VolumeAction.SNOOZE,
            RingingKeyPolicy.VolumeAction.DISMISS,
            RingingKeyPolicy.VolumeAction.VOLUME,
            RingingKeyPolicy.VolumeAction.NONE
    };

    private SettingsSnoozeBinding() {}

    static final class OptionList {
        final int[] values;
        final int selectedIndex;
        final int storedValue;
        final boolean includesCustomValue;

        OptionList(int[] values, int selectedIndex, int storedValue, boolean includesCustomValue) {
            this.values = values.clone();
            this.selectedIndex = selectedIndex;
            this.storedValue = storedValue;
            this.includesCustomValue = includesCustomValue;
        }

        int selectedValue() {
            return values[selectedIndex];
        }
    }

    /**
     * Builds snooze interval options, preserving any valid non-preset value (1..60 minutes,
     * such as 7 minutes) in ascending order instead of coercing the display to the default.
     */
    static OptionList buildIntervalOptions(int storedMinutes) {
        if (storedMinutes < 1 || storedMinutes > 60) {
            return new OptionList(
                    SNOOZE_INTERVALS,
                    indexOf(SNOOZE_INTERVALS, SnoozePolicy.DEFAULT_MINUTES),
                    storedMinutes,
                    false);
        }
        int existing = indexOf(SNOOZE_INTERVALS, storedMinutes);
        if (existing >= 0) {
            return new OptionList(SNOOZE_INTERVALS, existing, storedMinutes, false);
        }
        int[] expanded = new int[SNOOZE_INTERVALS.length + 1];
        int insertAt = 0;
        while (insertAt < SNOOZE_INTERVALS.length && SNOOZE_INTERVALS[insertAt] < storedMinutes) {
            expanded[insertAt] = SNOOZE_INTERVALS[insertAt];
            insertAt++;
        }
        expanded[insertAt] = storedMinutes;
        System.arraycopy(
                SNOOZE_INTERVALS,
                insertAt,
                expanded,
                insertAt + 1,
                SNOOZE_INTERVALS.length - insertAt);
        return new OptionList(expanded, insertAt, storedMinutes, true);
    }

    /**
     * Builds snooze limit options, preserving any valid non-preset value (>= -1, such as 4 times)
     * in ascending order before the trailing unlimited (-1) sentinel.
     */
    static OptionList buildLimitOptions(int storedLimit) {
        if (storedLimit < -1) {
            return new OptionList(
                    SNOOZE_LIMITS,
                    indexOf(SNOOZE_LIMITS, SnoozePolicy.DEFAULT_LIMIT),
                    storedLimit,
                    false);
        }
        int existing = indexOf(SNOOZE_LIMITS, storedLimit);
        if (existing >= 0) {
            return new OptionList(SNOOZE_LIMITS, existing, storedLimit, false);
        }
        int[] expanded = new int[SNOOZE_LIMITS.length + 1];
        int insertAt = 0;
        while (insertAt < SNOOZE_LIMITS.length
                && SNOOZE_LIMITS[insertAt] >= 0
                && SNOOZE_LIMITS[insertAt] < storedLimit) {
            expanded[insertAt] = SNOOZE_LIMITS[insertAt];
            insertAt++;
        }
        expanded[insertAt] = storedLimit;
        System.arraycopy(
                SNOOZE_LIMITS,
                insertAt,
                expanded,
                insertAt + 1,
                SNOOZE_LIMITS.length - insertAt);
        return new OptionList(expanded, insertAt, storedLimit, true);
    }

    /**
     * Builds gradual volume ramp (crescendo) options from {@link CrescendoPolicy#GLOBAL_PRESETS_SECONDS},
     * preserving any valid non-preset duration in ascending order.
     */
    static OptionList buildCrescendoOptions(int storedSeconds) {
        int normalized = CrescendoPolicy.normalizeGlobalDefault(storedSeconds);
        int[] presets = CrescendoPolicy.GLOBAL_PRESETS_SECONDS;
        int existing = indexOf(presets, normalized);
        if (existing >= 0) {
            return new OptionList(presets, existing, normalized, false);
        }
        int[] expanded = new int[presets.length + 1];
        int insertAt = 0;
        while (insertAt < presets.length && presets[insertAt] < normalized) {
            expanded[insertAt] = presets[insertAt];
            insertAt++;
        }
        expanded[insertAt] = normalized;
        System.arraycopy(presets, insertAt, expanded, insertAt + 1, presets.length - insertAt);
        return new OptionList(expanded, insertAt, normalized, true);
    }

    /**
     * Builds ring auto-stop timeout options from {@link RingTimeoutPolicy#PRESET_MINUTES},
     * preserving any clamped non-preset duration in ascending order.
     */
    static OptionList buildRingTimeoutOptions(int storedMinutes) {
        int clamped = RingTimeoutPolicy.clampMinutes(storedMinutes);
        int[] presets = RingTimeoutPolicy.PRESET_MINUTES;
        int existing = indexOf(presets, clamped);
        if (existing >= 0) {
            return new OptionList(presets, existing, clamped, false);
        }
        int[] expanded = new int[presets.length + 1];
        int insertAt = 0;
        while (insertAt < presets.length && presets[insertAt] < clamped) {
            expanded[insertAt] = presets[insertAt];
            insertAt++;
        }
        expanded[insertAt] = clamped;
        System.arraycopy(presets, insertAt, expanded, insertAt + 1, presets.length - insertAt);
        return new OptionList(expanded, insertAt, clamped, true);
    }

    /**
     * Builds volume key action options (Snooze, Dismiss, Control volume, Do nothing) indexed
     * by {@link #VOLUME_KEY_ACTIONS} so the volume key spinner shares the same user-only
     * selection guard as other settings spinners.
     */
    static OptionList buildVolumeKeyOptions(RingingKeyPolicy.VolumeAction savedAction) {
        RingingKeyPolicy.VolumeAction effective =
                savedAction == null ? RingingKeyPolicy.VolumeAction.SNOOZE : savedAction;
        int[] indices = new int[VOLUME_KEY_ACTIONS.length];
        int selectedIndex = 0;
        for (int i = 0; i < VOLUME_KEY_ACTIONS.length; i++) {
            indices[i] = i;
            if (VOLUME_KEY_ACTIONS[i] == effective) {
                selectedIndex = i;
            }
        }
        return new OptionList(indices, selectedIndex, selectedIndex, false);
    }

    static RingingKeyPolicy.VolumeAction volumeActionAt(int index) {
        if (index < 0 || index >= VOLUME_KEY_ACTIONS.length) {
            return RingingKeyPolicy.VolumeAction.SNOOZE;
        }
        return VOLUME_KEY_ACTIONS[index];
    }

    private static int indexOf(int[] values, int target) {
        for (int i = 0; i < values.length; i++) {
            if (values[i] == target) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Ensures Spinner auto-save only persists values chosen via explicit user interaction.
     * Post-layout initial callbacks, rotation/recreation callbacks, and callbacks firing after
     * mBindingViews has cleared never overwrite stored preferences.
     */
    static final class SpinnerSelectionGuard {
        private int[] values = new int[0];
        private int boundPosition = -1;
        private boolean userActivated;

        void bind(OptionList options) {
            this.values = options.values.clone();
            this.boundPosition = options.selectedIndex;
            this.userActivated = false;
        }

        void onUserInteraction() {
            this.userActivated = true;
        }

        int boundPosition() {
            return boundPosition;
        }

        int valueAt(int position) {
            return values[position];
        }

        /**
         * Returns the selected value to persist if and only if this callback came from an
         * explicit user selection that changed the selection; returns {@code null} otherwise.
         */
        Integer onItemSelected(int position, boolean isBindingViews) {
            if (isBindingViews || position < 0 || position >= values.length) {
                return null;
            }
            if (position == boundPosition) {
                userActivated = false;
                return null;
            }
            if (!userActivated) {
                return null;
            }
            boundPosition = position;
            userActivated = false;
            return values[position];
        }
    }
}
