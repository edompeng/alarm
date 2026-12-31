package com.edom.alarm.core.scheduler;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.UserManager;
import android.util.Log;
import com.edom.alarm.core.scheduler.DirectBootStoragePolicy.MigrationGateway;
import com.edom.alarm.core.scheduler.DirectBootStoragePolicy.MigrationOutcome;
import java.util.Map;
import java.util.Objects;

/**
 * Shared Android helper that routes {@code smart_alarm_prefs} through device-protected
 * storage and performs idempotent one-time migration from credential-encrypted storage.
 */
public final class DirectBootStorage {
    private static final String TAG = "SmartAlarm:DirectBoot";
    private static final Object MIGRATION_LOCK = new Object();

    private DirectBootStorage() {}

    /** Resolves a device-protected storage Context safe for Direct Boot reads and writes. */
    public static Context deviceProtectedContext(Context context) {
        Objects.requireNonNull(context, "context");
        Context appContext = context.getApplicationContext();
        Context base = appContext != null ? appContext : context;
        return base.isDeviceProtectedStorage() ? base : base.createDeviceProtectedStorageContext();
    }

    /** Opens {@code smart_alarm_prefs} in device-protected storage. */
    public static SharedPreferences alarmPreferences(Context context) {
        return deviceProtectedContext(context).getSharedPreferences(
                SharedPreferencesAlarmScheduleStore.PREFERENCES_NAME, Context.MODE_PRIVATE);
    }

    /** Returns true when credential-encrypted storage is unlocked for the current user. */
    public static boolean isUserUnlocked(Context context) {
        Objects.requireNonNull(context, "context");
        UserManager userManager = context.getSystemService(UserManager.class);
        return userManager != null && userManager.isUserUnlocked();
    }

    /**
     * Migrates {@code smart_alarm_prefs} from credential-encrypted storage to
     * device-protected storage once when the user is unlocked.
     */
    public static MigrationOutcome migrateIfNeeded(Context context) {
        Objects.requireNonNull(context, "context");
        synchronized (MIGRATION_LOCK) {
            return DirectBootStoragePolicy.migrateIfNeeded(createGateway(context));
        }
    }

    /**
     * Runs {@link #migrateIfNeeded(Context)} and then initializes device-protected
     * application dependencies so Direct Boot startup works while locked or unlocked.
     */
    public static MigrationOutcome initializeApplication(
            Context context, Runnable initializeDeviceProtectedDependencies) {
        Objects.requireNonNull(context, "context");
        synchronized (MIGRATION_LOCK) {
            return DirectBootStoragePolicy.initializeOnCreate(
                    createGateway(context), initializeDeviceProtectedDependencies);
        }
    }

    private static MigrationGateway createGateway(Context context) {
        Context appContext = context.getApplicationContext();
        Context ceContext = appContext != null ? appContext : context;
        Context deContext = deviceProtectedContext(ceContext);
        return new AndroidMigrationGateway(ceContext, deContext);
    }

    private static final class AndroidMigrationGateway implements MigrationGateway {
        private final Context ceContext;
        private final Context deContext;

        AndroidMigrationGateway(Context ceContext, Context deContext) {
            this.ceContext = ceContext;
            this.deContext = deContext;
        }

        private SharedPreferences dePrefs() {
            return deContext.getSharedPreferences(
                    SharedPreferencesAlarmScheduleStore.PREFERENCES_NAME, Context.MODE_PRIVATE);
        }

        @Override
        public boolean isUserUnlocked() {
            return DirectBootStorage.isUserUnlocked(deContext);
        }

        @Override
        public boolean isMigrationMarkerPresent() {
            return dePrefs().getBoolean(DirectBootStoragePolicy.KEY_DIRECT_BOOT_MIGRATED, false);
        }

        @Override
        public boolean hasExistingDeviceProtectedData() {
            Map<String, ?> entries = dePrefs().getAll();
            if (entries == null || entries.isEmpty()) {
                return false;
            }
            for (String key : entries.keySet()) {
                if (!DirectBootStoragePolicy.KEY_DIRECT_BOOT_MIGRATED.equals(key)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public boolean moveSharedPreferencesFromCredentialEncrypted() {
            if (ceContext.isDeviceProtectedStorage()) {
                return false;
            }
            try {
                return deContext.moveSharedPreferencesFrom(
                        ceContext, SharedPreferencesAlarmScheduleStore.PREFERENCES_NAME);
            } catch (IllegalStateException locked) {
                Log.w(TAG, "Deferred alarm storage migration while user is locked", locked);
                return false;
            }
        }

        @Override
        public boolean markMigrated() {
            // Re-open after moveSharedPreferencesFrom so the marker is written into the moved store.
            return dePrefs()
                    .edit()
                    .putBoolean(DirectBootStoragePolicy.KEY_DIRECT_BOOT_MIGRATED, true)
                    .commit();
        }
    }
}
