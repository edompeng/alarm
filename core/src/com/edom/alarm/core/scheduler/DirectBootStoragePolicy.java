package com.edom.alarm.core.scheduler;

import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReason;
import java.util.Objects;

/**
 * Framework-free policy for Direct Boot action mapping and idempotent CE-to-DE
 * alarm storage migration.
 */
public final class DirectBootStoragePolicy {
    public static final String PREFERENCES_NAME = "smart_alarm_prefs";
    public static final String KEY_DIRECT_BOOT_MIGRATED = "direct_boot_storage_migrated";

    public static final String ACTION_LOCKED_BOOT_COMPLETED =
            "android.intent.action.LOCKED_BOOT_COMPLETED";
    public static final String ACTION_BOOT_COMPLETED =
            "android.intent.action.BOOT_COMPLETED";
    public static final String ACTION_TIME_CHANGED =
            "android.intent.action.TIME_SET";
    public static final String ACTION_TIMEZONE_CHANGED =
            "android.intent.action.TIMEZONE_CHANGED";
    public static final String ACTION_MY_PACKAGE_REPLACED =
            "android.intent.action.MY_PACKAGE_REPLACED";
    public static final String ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED =
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED";

    private DirectBootStoragePolicy() {}

    public enum MigrationOutcome {
        /** User credential storage is locked; migration must wait until unlock. */
        DEFERRED_USER_LOCKED,
        /** Migration marker is already present in device-protected storage. */
        ALREADY_MIGRATED,
        /** Device-protected storage already holds data; skipped destructive overwrite. */
        SKIPPED_EXISTING_DE_DATA,
        /** SharedPreferences moved from credential-encrypted to device-protected storage. */
        MIGRATED,
        /** Move failed; marker was not written so a future unlocked launch can retry. */
        FAILED
    }

    /** Platform boundary for checking lock state and migrating SharedPreferences. */
    public interface MigrationGateway {
        boolean isUserUnlocked();

        boolean isMigrationMarkerPresent();

        boolean hasExistingDeviceProtectedData();

        boolean moveSharedPreferencesFromCredentialEncrypted();

        boolean markMigrated();
    }

    /** Maps system lifecycle broadcast actions to reconciliation reasons. */
    public static ReconcileReason mapBootAction(String action) {
        if (ACTION_LOCKED_BOOT_COMPLETED.equals(action)) {
            return ReconcileReason.LOCKED_BOOT_COMPLETED;
        }
        if (ACTION_BOOT_COMPLETED.equals(action)) {
            return ReconcileReason.BOOT_COMPLETED;
        }
        if (ACTION_TIME_CHANGED.equals(action)) {
            return ReconcileReason.TIME_CHANGED;
        }
        if (ACTION_TIMEZONE_CHANGED.equals(action)) {
            return ReconcileReason.TIMEZONE_CHANGED;
        }
        if (ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            return ReconcileReason.PACKAGE_REPLACED;
        }
        if (ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED.equals(action)) {
            return ReconcileReason.EXACT_CAPABILITY_GRANTED;
        }
        return null;
    }

    /**
     * Performs idempotent one-time migration from credential-encrypted storage to
     * device-protected storage once the user is unlocked.
     */
    public static MigrationOutcome migrateIfNeeded(MigrationGateway gateway) {
        Objects.requireNonNull(gateway, "gateway");
        if (gateway.isMigrationMarkerPresent()) {
            return MigrationOutcome.ALREADY_MIGRATED;
        }
        if (!gateway.isUserUnlocked()) {
            return MigrationOutcome.DEFERRED_USER_LOCKED;
        }
        if (gateway.hasExistingDeviceProtectedData()) {
            gateway.markMigrated();
            return MigrationOutcome.SKIPPED_EXISTING_DE_DATA;
        }
        if (!gateway.moveSharedPreferencesFromCredentialEncrypted()) {
            return MigrationOutcome.FAILED;
        }
        gateway.markMigrated();
        return MigrationOutcome.MIGRATED;
    }

    /**
     * Runs storage migration if unlocked, then always initializes device-protected
     * application dependencies so Direct Boot startup succeeds even while locked.
     */
    public static MigrationOutcome initializeOnCreate(
            MigrationGateway gateway, Runnable initializeDeviceProtectedDependencies) {
        Objects.requireNonNull(initializeDeviceProtectedDependencies,
                "initializeDeviceProtectedDependencies");
        MigrationOutcome outcome = migrateIfNeeded(gateway);
        initializeDeviceProtectedDependencies.run();
        return outcome;
    }
}
