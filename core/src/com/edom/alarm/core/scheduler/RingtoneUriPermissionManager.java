package com.edom.alarm.core.scheduler;

import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Framework-free lifecycle manager for persistable ringtone URI read permissions.
 *
 * <p>Persistable grants are acquired only when an alarm save is committed, rolled back if the
 * save fails, and pruned whenever no stored alarm references a previously persisted URI.
 */
public final class RingtoneUriPermissionManager {
    public interface PermissionGateway {
        /** Returns all currently persisted read-permission URI strings held by the app. */
        Set<String> persistedReadUris();

        /**
         * Persists read access for {@code uri}. Implementations should allow
         * {@link SecurityException} to propagate when the provider denies persistable access.
         */
        void takePersistableReadPermission(String uri);

        /** Releases previously persisted read access for {@code uri}. */
        void releasePersistableReadPermission(String uri);
    }

    public enum SaveStatus {
        SAVED,
        PERMISSION_DENIED,
        SAVE_FAILED
    }

    private final PermissionGateway gateway;

    public RingtoneUriPermissionManager(PermissionGateway gateway) {
        this.gateway = Objects.requireNonNull(gateway, "gateway");
    }

    public static boolean isCustomRingtoneUri(String ringtoneUri) {
        return ringtoneUri != null
                && !ringtoneUri.isEmpty()
                && !AlarmRingtoneMode.isSilent(ringtoneUri);
    }

    public static Set<String> referencedRingtoneUris(List<StoredAlarm> storedAlarms) {
        if (storedAlarms == null || storedAlarms.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> referenced = new LinkedHashSet<>();
        for (StoredAlarm alarm : storedAlarms) {
            if (alarm != null && isCustomRingtoneUri(alarm.ringtoneUri)) {
                referenced.add(alarm.ringtoneUri);
            }
        }
        return Collections.unmodifiableSet(referenced);
    }

    /**
     * Ties persistable URI permission acquisition and cleanup to an alarm save operation.
     *
     * <p>When {@code requiresPersistableGrant} is true for a custom URI that is not already
     * persisted, this acquires the persistable read grant immediately before {@code persistAlarm}
     * runs. If acquiring the grant throws {@link SecurityException}, {@code persistAlarm} is not
     * invoked and {@link SaveStatus#PERMISSION_DENIED} is returned. If {@code persistAlarm}
     * returns {@code false} or throws a {@link RuntimeException}, any newly acquired grant is
     * released (unless another stored alarm references it) and {@link SaveStatus#SAVE_FAILED} is
     * returned. On success, any persisted URI no longer referenced by any stored alarm is
     * released.
     */
    public SaveStatus commitAlarmRingtoneSave(
            String targetRingtoneUri,
            boolean requiresPersistableGrant,
            BooleanSupplier persistAlarm,
            Supplier<List<StoredAlarm>> loadStoredAlarms) {
        Objects.requireNonNull(persistAlarm, "persistAlarm");
        Objects.requireNonNull(loadStoredAlarms, "loadStoredAlarms");

        boolean tookNewGrant = false;
        if (requiresPersistableGrant && isCustomRingtoneUri(targetRingtoneUri)) {
            Set<String> alreadyPersisted = safePersistedReadUris();
            if (!alreadyPersisted.contains(targetRingtoneUri)) {
                try {
                    gateway.takePersistableReadPermission(targetRingtoneUri);
                    tookNewGrant = true;
                } catch (SecurityException denied) {
                    return SaveStatus.PERMISSION_DENIED;
                }
            }
        }

        boolean persisted;
        try {
            persisted = persistAlarm.getAsBoolean();
        } catch (RuntimeException failed) {
            if (tookNewGrant) {
                releaseNewGrantIfUnreferenced(targetRingtoneUri, loadStoredAlarms);
            }
            return SaveStatus.SAVE_FAILED;
        }

        if (!persisted) {
            if (tookNewGrant) {
                releaseNewGrantIfUnreferenced(targetRingtoneUri, loadStoredAlarms);
            }
            return SaveStatus.SAVE_FAILED;
        }

        pruneUnreferencedPermissions(loadStoredAlarms.get());
        return SaveStatus.SAVED;
    }

    /**
     * Releases every persisted read URI permission that is no longer referenced by any alarm in
     * {@code storedAlarms}, preserving URIs still shared by remaining alarms.
     *
     * @return the set of URI strings whose persisted read permissions were released
     */
    public Set<String> pruneUnreferencedPermissions(List<StoredAlarm> storedAlarms) {
        Set<String> referenced = referencedRingtoneUris(storedAlarms);
        Set<String> persisted = safePersistedReadUris();
        if (persisted.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> released = new LinkedHashSet<>();
        for (String uri : persisted) {
            if (uri != null && !uri.isEmpty() && !referenced.contains(uri)) {
                gateway.releasePersistableReadPermission(uri);
                released.add(uri);
            }
        }
        return Collections.unmodifiableSet(released);
    }

    private void releaseNewGrantIfUnreferenced(
            String uri, Supplier<List<StoredAlarm>> loadStoredAlarms) {
        Set<String> referenced;
        try {
            referenced = referencedRingtoneUris(loadStoredAlarms.get());
        } catch (RuntimeException unavailable) {
            referenced = Collections.emptySet();
        }
        if (!referenced.contains(uri)) {
            gateway.releasePersistableReadPermission(uri);
        }
    }

    private Set<String> safePersistedReadUris() {
        Set<String> persisted = gateway.persistedReadUris();
        return persisted == null ? Collections.emptySet() : persisted;
    }
}
