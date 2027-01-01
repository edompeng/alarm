package com.edom.alarm.core.scheduler;

import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedState;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import com.edom.alarm.core.scheduler.RingtoneUriPermissionManager.PermissionGateway;
import com.edom.alarm.core.scheduler.RingtoneUriPermissionManager.SaveStatus;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

public final class RingtoneUriPermissionManagerTest {
    private static final String URI_A =
            "content://com.android.externalstorage.documents/document/primary%3AMusic%2Falpha.mp3";
    private static final String URI_B =
            "content://com.android.externalstorage.documents/document/primary%3AMusic%2Fbeta.mp3";
    private static final String URI_C =
            "content://com.android.externalstorage.documents/document/primary%3AMusic%2Fgamma.mp3";

    private RingtoneUriPermissionManagerTest() {}

    public static void main(String[] args) {
        System.exit(AlarmDeliveryTestSupport.runSuite(
                "RingtoneUriPermissionManagerTest", RingtoneUriPermissionManagerTest::run));
    }

    private static void run() {
        cancelNeverPersistsOrReleasesExistingGrants();
        saveFailurePermissionDeniedDoesNotPersistAlarm();
        saveFailureStoreRejectsOrThrowsRollsBackNewGrant();
        saveFailureOnSharedUriPreservesExistingSharedGrant();
        reselectReleasesPreviousUnreferencedUriAcrossCustomSilentAndDefault();
        deleteReleasesUnreferencedUriAndBackupReplacePrunesOrphans();
        sharedUriPreservedUntilLastReferencingAlarmChangesOrDeletes();
    }

    private static void cancelNeverPersistsOrReleasesExistingGrants() {
        FakeGateway gateway = new FakeGateway();
        FakeStore store = new FakeStore();
        RingtoneUriPermissionManager manager = new RingtoneUriPermissionManager(gateway);

        // Existing saved alarm holds URI_A.
        StoredAlarm existing = alarm(1L, URI_A);
        SaveStatus initial = manager.commitAlarmRingtoneSave(
                URI_A, true, () -> {
                    store.save(existing);
                    return true;
                }, store::loadAll);
        AlarmDeliveryTestSupport.assertEquals(SaveStatus.SAVED, initial,
                "initial alarm with custom URI saves cleanly");
        gateway.clearHistory();

        // User opens picker, chooses URI_B, then cancels before saving: commitAlarmRingtoneSave
        // is never invoked, so no take/release happens and only URI_A stays persisted.
        Set<String> pruned = manager.pruneUnreferencedPermissions(store.loadAll());
        AlarmDeliveryTestSupport.assertEquals(Collections.emptySet(), pruned,
                "canceling an unsaved selection leaves no unreferenced grants to prune");
        AlarmDeliveryTestSupport.assertEquals(Collections.emptyList(), gateway.takenHistory,
                "cancel never acquires persistable URI permission");
        AlarmDeliveryTestSupport.assertEquals(Collections.emptyList(), gateway.releasedHistory,
                "cancel never releases existing alarm URI permission");
        AlarmDeliveryTestSupport.assertEquals(setOf(URI_A), gateway.persistedReadUris(),
                "existing saved alarm retains its persisted URI permission");
    }

    private static void saveFailurePermissionDeniedDoesNotPersistAlarm() {
        FakeGateway gateway = new FakeGateway();
        gateway.denyOnTake.add(URI_B);
        FakeStore store = new FakeStore();
        RingtoneUriPermissionManager manager = new RingtoneUriPermissionManager(gateway);

        store.save(alarm(1L, URI_A));
        gateway.persisted.add(URI_A);

        AtomicBoolean persistCalled = new AtomicBoolean(false);
        SaveStatus status = manager.commitAlarmRingtoneSave(
                URI_B,
                true,
                () -> {
                    persistCalled.set(true);
                    store.save(alarm(1L, URI_B));
                    return true;
                },
                store::loadAll);

        AlarmDeliveryTestSupport.assertEquals(SaveStatus.PERMISSION_DENIED, status,
                "SecurityException from takePersistableReadPermission reports PERMISSION_DENIED");
        AlarmDeliveryTestSupport.assertTrue(!persistCalled.get(),
                "alarm is not written to store when persistable permission is denied");
        AlarmDeliveryTestSupport.assertEquals(URI_A, store.findById(1L).ringtoneUri,
                "existing alarm keeps previous ringtone URI on permission denial");
        AlarmDeliveryTestSupport.assertEquals(setOf(URI_A), gateway.persistedReadUris(),
                "existing persisted URI grant remains intact and denied URI is not persisted");
    }

    private static void saveFailureStoreRejectsOrThrowsRollsBackNewGrant() {
        FakeGateway gateway = new FakeGateway();
        FakeStore store = new FakeStore();
        RingtoneUriPermissionManager manager = new RingtoneUriPermissionManager(gateway);

        store.save(alarm(1L, URI_A));
        gateway.persisted.add(URI_A);

        // Case 1: persistAlarm returns false (e.g. rejected write).
        SaveStatus rejected = manager.commitAlarmRingtoneSave(
                URI_B, true, () -> false, store::loadAll);
        AlarmDeliveryTestSupport.assertEquals(SaveStatus.SAVE_FAILED, rejected,
                "rejected alarm save reports SAVE_FAILED");
        AlarmDeliveryTestSupport.assertEquals(setOf(URI_A), gateway.persistedReadUris(),
                "newly taken grant for URI_B is rolled back when persistAlarm returns false");
        AlarmDeliveryTestSupport.assertTrue(gateway.releasedHistory.contains(URI_B),
                "URI_B was explicitly released on rejected save");

        gateway.clearHistory();

        // Case 2: persistAlarm throws RuntimeException (e.g. SharedPreferences commit failure).
        SaveStatus threw = manager.commitAlarmRingtoneSave(
                URI_C,
                true,
                () -> {
                    throw new IllegalStateException("disk full");
                },
                store::loadAll);
        AlarmDeliveryTestSupport.assertEquals(SaveStatus.SAVE_FAILED, threw,
                "exception during alarm persistence reports SAVE_FAILED");
        AlarmDeliveryTestSupport.assertEquals(setOf(URI_A), gateway.persistedReadUris(),
                "newly taken grant for URI_C is rolled back when persistAlarm throws");
        AlarmDeliveryTestSupport.assertTrue(gateway.releasedHistory.contains(URI_C),
                "URI_C was explicitly released after persistence exception");
    }

    private static void saveFailureOnSharedUriPreservesExistingSharedGrant() {
        FakeGateway gateway = new FakeGateway();
        FakeStore store = new FakeStore();
        RingtoneUriPermissionManager manager = new RingtoneUriPermissionManager(gateway);

        store.save(alarm(1L, URI_A));
        gateway.persisted.add(URI_A);

        SaveStatus failed = manager.commitAlarmRingtoneSave(
                URI_A,
                true,
                () -> {
                    throw new IllegalStateException("commit failed");
                },
                store::loadAll);

        AlarmDeliveryTestSupport.assertEquals(SaveStatus.SAVE_FAILED, failed,
                "failed save of second alarm sharing URI_A reports SAVE_FAILED");
        AlarmDeliveryTestSupport.assertEquals(setOf(URI_A), gateway.persistedReadUris(),
                "shared URI_A remains persisted for alarm 1 when alarm 2 fails to save");
        AlarmDeliveryTestSupport.assertEquals(Collections.emptyList(), gateway.releasedHistory,
                "shared URI_A is never released on another alarm's save failure");
    }

    private static void reselectReleasesPreviousUnreferencedUriAcrossCustomSilentAndDefault() {
        FakeGateway gateway = new FakeGateway();
        FakeStore store = new FakeStore();
        RingtoneUriPermissionManager manager = new RingtoneUriPermissionManager(gateway);

        // Save alarm 1 with URI_A.
        SaveStatus first = manager.commitAlarmRingtoneSave(
                URI_A, true, () -> {
                    store.save(alarm(1L, URI_A));
                    return true;
                }, store::loadAll);
        AlarmDeliveryTestSupport.assertEquals(SaveStatus.SAVED, first, "initial save succeeds");
        AlarmDeliveryTestSupport.assertEquals(setOf(URI_A), gateway.persistedReadUris(),
                "URI_A is persisted after save");

        // Re-select alarm 1 to URI_B: URI_B is taken, URI_A is released.
        SaveStatus toB = manager.commitAlarmRingtoneSave(
                URI_B, true, () -> {
                    store.save(alarm(1L, URI_B));
                    return true;
                }, store::loadAll);
        AlarmDeliveryTestSupport.assertEquals(SaveStatus.SAVED, toB, "reselect to URI_B succeeds");
        AlarmDeliveryTestSupport.assertEquals(setOf(URI_B), gateway.persistedReadUris(),
                "reselecting from URI_A to URI_B releases URI_A and keeps URI_B");

        // Re-select alarm 1 to Silent: URI_B is released, no new grant taken.
        gateway.clearHistory();
        SaveStatus toSilent = manager.commitAlarmRingtoneSave(
                AlarmRingtoneMode.SILENT_RINGTONE_URI,
                false,
                () -> {
                    store.save(alarm(1L, AlarmRingtoneMode.SILENT_RINGTONE_URI));
                    return true;
                },
                store::loadAll);
        AlarmDeliveryTestSupport.assertEquals(SaveStatus.SAVED, toSilent,
                "reselect to silent succeeds");
        AlarmDeliveryTestSupport.assertEquals(Collections.emptySet(), gateway.persistedReadUris(),
                "reselecting from URI_B to silent releases URI_B");
        AlarmDeliveryTestSupport.assertEquals(Collections.emptyList(), gateway.takenHistory,
                "silent ringtone never requests a persistable URI permission");

        // Re-select alarm 1 to URI_C, then to System Default (null): URI_C is released.
        manager.commitAlarmRingtoneSave(
                URI_C, true, () -> {
                    store.save(alarm(1L, URI_C));
                    return true;
                }, store::loadAll);
        AlarmDeliveryTestSupport.assertEquals(setOf(URI_C), gateway.persistedReadUris(),
                "URI_C is persisted");

        SaveStatus toDefault = manager.commitAlarmRingtoneSave(
                null,
                false,
                () -> {
                    store.save(alarm(1L, null));
                    return true;
                },
                store::loadAll);
        AlarmDeliveryTestSupport.assertEquals(SaveStatus.SAVED, toDefault,
                "reselect to system default succeeds");
        AlarmDeliveryTestSupport.assertEquals(Collections.emptySet(), gateway.persistedReadUris(),
                "reselecting from URI_C to system default releases URI_C");
    }

    private static void deleteReleasesUnreferencedUriAndBackupReplacePrunesOrphans() {
        FakeGateway gateway = new FakeGateway();
        FakeStore store = new FakeStore();
        RingtoneUriPermissionManager manager = new RingtoneUriPermissionManager(gateway);

        manager.commitAlarmRingtoneSave(URI_A, true, () -> {
            store.save(alarm(1L, URI_A));
            return true;
        }, store::loadAll);
        manager.commitAlarmRingtoneSave(URI_B, true, () -> {
            store.save(alarm(2L, URI_B));
            return true;
        }, store::loadAll);
        AlarmDeliveryTestSupport.assertEquals(setOf(URI_A, URI_B), gateway.persistedReadUris(),
                "both alarms hold their respective persisted URI grants");

        // Delete alarm 1: URI_A is released, URI_B remains.
        store.delete(1L);
        Set<String> releasedOnDelete = manager.pruneUnreferencedPermissions(store.loadAll());
        AlarmDeliveryTestSupport.assertEquals(setOf(URI_A), releasedOnDelete,
                "deleting alarm 1 releases unreferenced URI_A");
        AlarmDeliveryTestSupport.assertEquals(setOf(URI_B), gateway.persistedReadUris(),
                "URI_B remains persisted for alarm 2");

        // Simulate backup REPLACE removing alarm 2: URI_B is released.
        store.delete(2L);
        Set<String> releasedOnReplace = manager.pruneUnreferencedPermissions(store.loadAll());
        AlarmDeliveryTestSupport.assertEquals(setOf(URI_B), releasedOnReplace,
                "removing remaining alarm releases URI_B");
        AlarmDeliveryTestSupport.assertEquals(Collections.emptySet(), gateway.persistedReadUris(),
                "no persisted URI permissions remain when no alarms reference custom URIs");
    }

    private static void sharedUriPreservedUntilLastReferencingAlarmChangesOrDeletes() {
        FakeGateway gateway = new FakeGateway();
        FakeStore store = new FakeStore();
        RingtoneUriPermissionManager manager = new RingtoneUriPermissionManager(gateway);

        // Alarm 1 and Alarm 2 both use URI_A.
        manager.commitAlarmRingtoneSave(URI_A, true, () -> {
            store.save(alarm(1L, URI_A));
            return true;
        }, store::loadAll);
        gateway.clearHistory();
        manager.commitAlarmRingtoneSave(URI_A, true, () -> {
            store.save(alarm(2L, URI_A));
            return true;
        }, store::loadAll);
        AlarmDeliveryTestSupport.assertEquals(Collections.emptyList(), gateway.takenHistory,
                "saving a second alarm with already-persisted URI_A does not re-take grant");
        AlarmDeliveryTestSupport.assertEquals(setOf(URI_A), gateway.persistedReadUris(),
                "URI_A is persisted once for both alarms");

        // Changing Alarm 1 to URI_B preserves URI_A (still used by Alarm 2).
        manager.commitAlarmRingtoneSave(URI_B, true, () -> {
            store.save(alarm(1L, URI_B));
            return true;
        }, store::loadAll);
        AlarmDeliveryTestSupport.assertEquals(setOf(URI_A, URI_B), gateway.persistedReadUris(),
                "changing alarm 1 to URI_B keeps shared URI_A for alarm 2");

        // Changing Alarm 1 back to URI_A releases URI_B and keeps URI_A.
        manager.commitAlarmRingtoneSave(URI_A, false, () -> {
            store.save(alarm(1L, URI_A));
            return true;
        }, store::loadAll);
        AlarmDeliveryTestSupport.assertEquals(setOf(URI_A), gateway.persistedReadUris(),
                "changing alarm 1 back to URI_A releases unreferenced URI_B");

        // Deleting Alarm 1 preserves URI_A (still used by Alarm 2).
        store.delete(1L);
        Set<String> releasedAfterFirstDelete =
                manager.pruneUnreferencedPermissions(store.loadAll());
        AlarmDeliveryTestSupport.assertEquals(Collections.emptySet(), releasedAfterFirstDelete,
                "deleting alarm 1 does not release URI_A shared with alarm 2");
        AlarmDeliveryTestSupport.assertEquals(setOf(URI_A), gateway.persistedReadUris(),
                "URI_A stays persisted while alarm 2 references it");

        // Deleting Alarm 2 (last reference) releases URI_A.
        store.delete(2L);
        Set<String> releasedAfterLastDelete =
                manager.pruneUnreferencedPermissions(store.loadAll());
        AlarmDeliveryTestSupport.assertEquals(setOf(URI_A), releasedAfterLastDelete,
                "deleting last alarm referencing URI_A releases URI_A");
        AlarmDeliveryTestSupport.assertEquals(Collections.emptySet(), gateway.persistedReadUris(),
                "no persisted URI permissions remain after last referencing alarm is deleted");
    }

    private static StoredAlarm alarm(long id, String ringtoneUri) {
        return new StoredAlarm(
                id, 7, 30, true, 0, 0, "Alarm " + id, false,
                ringtoneUri, ringtoneUri == null ? "Default" : "Custom", true,
                Collections.emptySet(), 0L, 0L, "", "", MissedState.NONE, "");
    }

    private static Set<String> setOf(String... values) {
        Set<String> set = new LinkedHashSet<>();
        Collections.addAll(set, values);
        return set;
    }

    private static final class FakeGateway implements PermissionGateway {
        final Set<String> persisted = new LinkedHashSet<>();
        final Set<String> denyOnTake = new LinkedHashSet<>();
        final List<String> takenHistory = new ArrayList<>();
        final List<String> releasedHistory = new ArrayList<>();

        void clearHistory() {
            takenHistory.clear();
            releasedHistory.clear();
        }

        @Override
        public Set<String> persistedReadUris() {
            return Collections.unmodifiableSet(new LinkedHashSet<>(persisted));
        }

        @Override
        public void takePersistableReadPermission(String uri) {
            if (denyOnTake.contains(uri)) {
                throw new SecurityException("Persistable permission denied for " + uri);
            }
            takenHistory.add(uri);
            persisted.add(uri);
        }

        @Override
        public void releasePersistableReadPermission(String uri) {
            releasedHistory.add(uri);
            persisted.remove(uri);
        }
    }

    private static final class FakeStore {
        private final Map<Long, StoredAlarm> alarms = new LinkedHashMap<>();

        void save(StoredAlarm alarm) {
            alarms.put(alarm.id, alarm);
        }

        void delete(long id) {
            alarms.remove(id);
        }

        StoredAlarm findById(long id) {
            return alarms.get(id);
        }

        List<StoredAlarm> loadAll() {
            return new ArrayList<>(alarms.values());
        }
    }
}
