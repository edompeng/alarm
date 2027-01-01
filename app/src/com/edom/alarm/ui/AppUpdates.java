package com.edom.alarm.ui;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Main-thread state shared by version screens, including across recreation. */
public final class AppUpdates {
    enum Phase {
        IDLE, CHECKING, CURRENT, AVAILABLE, DOWNLOADING, VERIFYING, SAVED,
        CHECK_FAILED, MANIFEST_INVALID, DOWNLOAD_FAILED, APK_INVALID, INCOMPATIBLE, SAVE_FAILED
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService disconnector = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "alarm-update-cancel");
        thread.setDaemon(true);
        return thread;
    });
    private final Set<Runnable> observers = new LinkedHashSet<>();
    private final UpdateClient client;
    private final SharedPreferences preferences;
    private Future<?> request;
    private UpdateCancellation cancellation;
    private int generation;
    private Phase phase = Phase.IDLE;
    private UpdateRelease available;
    private String savedName;
    private String rejectedDigest;
    private int progress;

    public AppUpdates(Context context) {
        preferences = context.getSharedPreferences("app_updates", Context.MODE_PRIVATE);
        client = new UpdateClient(context.getApplicationContext(), preferences);
    }

    void observe(Runnable observer) {
        observers.add(observer);
        observer.run();
    }

    void remove(Runnable observer) {
        observers.remove(observer);
    }

    Phase phase() { return phase; }
    UpdateRelease available() { return available; }
    int progress() { return progress; }
    String savedName() { return savedName; }
    long lastChecked() { return preferences.getLong("last_checked", 0); }

    boolean canCancel() {
        return phase == Phase.CHECKING || phase == Phase.DOWNLOADING;
    }

    boolean busy() {
        return canCancel() || phase == Phase.VERIFYING;
    }

    void check(long installedCode) {
        if (busy() || installedCode <= 0) return;
        int id = ++generation;
        available = null;
        savedName = null;
        show(Phase.CHECKING);
        UpdateCancellation activeCancellation = new UpdateCancellation();
        cancellation = activeCancellation;
        request = worker.submit(() -> {
            client.discard();
            try {
                UpdateRelease latest = client.check(activeCancellation);
                UpdateRelease newer = latest.isNewerThan(installedCode) ? latest : null;
                String existing = newer == null ? null : client.findSaved(newer);
                post(id, () -> {
                    preferences.edit().putLong("last_checked", System.currentTimeMillis()).apply();
                    if (newer != null && newer.sha256.equals(rejectedDigest)) {
                        show(Phase.INCOMPATIBLE);
                        return;
                    }
                    available = newer;
                    savedName = existing;
                    if (existing != null) show(Phase.SAVED);
                    else show(newer == null ? Phase.CURRENT : Phase.AVAILABLE);
                });
            } catch (UpdateRelease.Invalid e) {
                post(id, () -> show(Phase.MANIFEST_INVALID));
            } catch (IOException | RuntimeException e) {
                post(id, () -> show(Phase.CHECK_FAILED));
            }
        });
    }

    void download() {
        if (busy() || available == null || phase == Phase.SAVED) return;
        int id = ++generation;
        UpdateRelease release = available;
        progress = 0;
        show(Phase.DOWNLOADING);
        UpdateCancellation activeCancellation = new UpdateCancellation();
        cancellation = activeCancellation;
        request = worker.submit(() -> {
            try {
                client.download(release, percent -> post(id, () -> {
                    progress = percent;
                    show(Phase.DOWNLOADING);
                }), activeCancellation);
                post(id, () -> verifyAndSave(id, release));
            } catch (UpdateRelease.Invalid e) {
                client.discard();
                post(id, () -> show(Phase.APK_INVALID));
            } catch (IOException | RuntimeException e) {
                client.discard();
                post(id, () -> show(Phase.DOWNLOAD_FAILED));
            }
        });
    }

    // Commit the transition on the UI thread so an accepted cancellation can never publish a file.
    private void verifyAndSave(int id, UpdateRelease release) {
        show(Phase.VERIFYING);
        worker.execute(() -> {
            try {
                client.verifyPackage(release);
                String name = client.save(release);
                post(id, () -> {
                    savedName = name;
                    show(Phase.SAVED);
                });
            } catch (UpdateClient.DifferentSigner e) {
                post(id, () -> {
                    rejectedDigest = release.sha256;
                    available = null;
                    show(Phase.INCOMPATIBLE);
                });
            } catch (UpdateRelease.Invalid e) {
                post(id, () -> show(Phase.APK_INVALID));
            } catch (IOException | RuntimeException e) {
                post(id, () -> show(Phase.SAVE_FAILED));
            } finally {
                client.discard();
            }
        });
    }

    void cancel() {
        if (!canCancel()) return;
        generation++;
        UpdateCancellation activeCancellation = cancellation;
        cancellation = null;
        if (activeCancellation != null) activeCancellation.cancel(disconnector);
        request.cancel(true);
        worker.execute(client::discard);
        show(available == null ? Phase.IDLE : Phase.AVAILABLE);
    }

    private void post(int id, Runnable action) {
        main.post(() -> {
            if (generation == id) action.run();
        });
    }

    private void show(Phase next) {
        phase = next;
        for (Runnable observer : new ArrayList<>(observers)) observer.run();
    }
}
