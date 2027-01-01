package com.edom.alarm.ui;

import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Lock-free in-memory state coordinator for statutory holiday rules and sync metadata.
 *
 * <p>Snapshot reads ({@link #rules}, {@link #getSyncUrl}) are wait-free and never block
 * on background disk commits or baseline JSON parsing. Subscription changes atomically
 * advance a monotonic generation counter so stale in-flight sync responses are discarded
 * both before and after disk commits.
 */
public final class HolidaySyncCoordinator {

    public enum FailurePhase {
        NONE,
        INVALID_URL,
        NETWORK,
        HTTP_ERROR,
        INSECURE_REDIRECT,
        PAYLOAD_TOO_LARGE,
        INVALID_JSON,
        VALIDATION_ERROR,
        STORAGE_ERROR,
        SOURCE_CHANGED;

        public static FailurePhase fromName(String raw) {
            if (raw == null || raw.isEmpty()) {
                return NONE;
            }
            try {
                return FailurePhase.valueOf(raw);
            } catch (IllegalArgumentException ignored) {
                return NONE;
            }
        }
    }

    public static final class SyncSnapshot {
        public final long lastSyncTimeMs;
        public final boolean lastSyncSucceeded;
        public final FailurePhase lastFailurePhase;
        public final List<Integer> coveredYears;
        public final int holidayCount;
        public final int workdayCount;

        public SyncSnapshot(
                long lastSyncTimeMs,
                boolean lastSyncSucceeded,
                FailurePhase lastFailurePhase,
                List<Integer> coveredYears,
                int holidayCount,
                int workdayCount) {
            this.lastSyncTimeMs = lastSyncTimeMs;
            this.lastSyncSucceeded = lastSyncSucceeded;
            this.lastFailurePhase = lastFailurePhase != null ? lastFailurePhase : FailurePhase.NONE;
            this.coveredYears = coveredYears != null
                    ? Collections.unmodifiableList(coveredYears)
                    : Collections.emptyList();
            this.holidayCount = holidayCount;
            this.workdayCount = workdayCount;
        }

        public boolean hasSynced() {
            return lastSyncTimeMs > 0L;
        }

        public boolean hasFailure() {
            return !lastSyncSucceeded && lastFailurePhase != FailurePhase.NONE;
        }

        public String yearRangeText() {
            return HolidayRules.formatYearRange(coveredYears);
        }
    }

    interface Storage {
        String readSyncUrl();
        long readLastSyncTime();
        boolean readLastSyncStatus();
        default String readLastSyncFailurePhase() {
            return "";
        }
        HolidayRules readCachedRules();
        String readBaselineVersion();
        void writeSubscriptionReset(String url, HolidayRules effectiveRules);
        void writeSyncFailure();
        default void writeSyncFailure(String failurePhase) {
            writeSyncFailure();
        }
        boolean commitSyncResult(HolidayRules merged, long syncTimeMs);
        void writeBaselineRules(HolidayRules merged, String baselineVersion);
    }

    interface BaselineLoader {
        ParsedRules loadBaseline() throws Exception;
    }

    interface FailureLogger {
        void onBaselineFailure(Exception failure);
    }

    interface Clock {
        long currentTimeMillis();
    }

    static final class ParsedRules {
        final int year;
        final boolean complete;
        final Set<String> holidays;
        final Set<String> workdays;
        final Set<String> years;

        ParsedRules(
                int year,
                boolean complete,
                Set<String> holidays,
                Set<String> workdays,
                Set<String> years) {
            this.year = year;
            this.complete = complete;
            this.holidays = Collections.unmodifiableSet(new HashSet<>(holidays));
            this.workdays = Collections.unmodifiableSet(new HashSet<>(workdays));
            this.years = Collections.unmodifiableSet(new HashSet<>(years));
        }

        HolidayRules snapshot() {
            return new HolidayRules(holidays, workdays);
        }
    }

    static final class AutoSyncPlan {
        final boolean due;
        final String effectiveSyncUrl;
        final long capturedGeneration;

        AutoSyncPlan(boolean due, String effectiveSyncUrl, long capturedGeneration) {
            this.due = due;
            this.effectiveSyncUrl = effectiveSyncUrl;
            this.capturedGeneration = capturedGeneration;
        }
    }

    static final class ManualSyncContext {
        final String originalUrl;
        final long capturedGeneration;

        ManualSyncContext(String originalUrl, long capturedGeneration) {
            this.originalUrl = originalUrl;
            this.capturedGeneration = capturedGeneration;
        }
    }

    static final class State {
        final HolidayRules rules;
        final String syncUrl;
        final long generation;
        final boolean syncStatusKnown;
        final long lastSyncTime;
        final boolean lastSyncStatus;
        final FailurePhase lastFailurePhase;
        final boolean baselineLoaded;

        State(
                HolidayRules rules,
                String syncUrl,
                long generation,
                boolean syncStatusKnown,
                long lastSyncTime,
                boolean lastSyncStatus,
                FailurePhase lastFailurePhase,
                boolean baselineLoaded) {
            this.rules = rules;
            this.syncUrl = syncUrl;
            this.generation = generation;
            this.syncStatusKnown = syncStatusKnown;
            this.lastSyncTime = lastSyncTime;
            this.lastSyncStatus = lastSyncStatus;
            this.lastFailurePhase = lastFailurePhase != null ? lastFailurePhase : FailurePhase.NONE;
            this.baselineLoaded = baselineLoaded;
        }

        static State initial() {
            return new State(null, null, 0L, false, 0L, false, FailurePhase.NONE, false);
        }

        State withSyncUrlIfAbsent(String resolvedUrl) {
            return new State(
                    rules,
                    syncUrl != null ? syncUrl : resolvedUrl,
                    generation,
                    syncStatusKnown,
                    lastSyncTime,
                    lastSyncStatus,
                    lastFailurePhase,
                    baselineLoaded);
        }

        State withSubscriptionChanged(String newUrl, long nextGeneration) {
            return new State(
                    rules,
                    newUrl,
                    nextGeneration,
                    true,
                    0L,
                    false,
                    FailurePhase.NONE,
                    baselineLoaded);
        }

        State withRulesIfAbsent(HolidayRules cachedRules) {
            return new State(
                    rules != null ? rules : cachedRules,
                    syncUrl,
                    generation,
                    syncStatusKnown,
                    lastSyncTime,
                    lastSyncStatus,
                    lastFailurePhase,
                    baselineLoaded);
        }

        State withBaseline(HolidayRules baselineRules, String resolvedUrl) {
            return new State(
                    baselineRules,
                    syncUrl != null ? syncUrl : resolvedUrl,
                    generation,
                    syncStatusKnown,
                    lastSyncTime,
                    lastSyncStatus,
                    lastFailurePhase,
                    true);
        }

        State withSyncedRules(HolidayRules merged, long syncTimeMs) {
            return new State(
                    merged,
                    syncUrl,
                    generation,
                    true,
                    syncTimeMs,
                    true,
                    FailurePhase.NONE,
                    baselineLoaded);
        }

        State withSyncFailed(FailurePhase failurePhase) {
            FailurePhase phase = failurePhase != null && failurePhase != FailurePhase.NONE
                    ? failurePhase : FailurePhase.NETWORK;
            return new State(
                    rules,
                    syncUrl,
                    generation,
                    true,
                    lastSyncTime,
                    false,
                    phase,
                    baselineLoaded);
        }
    }

    private final AtomicReference<State> stateRef = new AtomicReference<>(State.initial());
    private final AtomicBoolean preloadScheduled = new AtomicBoolean(false);
    private final CopyOnWriteArraySet<Runnable> activeListeners = new CopyOnWriteArraySet<>();
    private final Executor executor;
    private final Executor mainThreadExecutor;
    private final Clock clock;
    private final FailureLogger failureLogger;
    private final String defaultSyncUrl;
    private final String baselineVersion;
    private final long autoSyncIntervalMs;

    HolidaySyncCoordinator(
            Executor executor,
            Executor mainThreadExecutor,
            Clock clock,
            FailureLogger failureLogger,
            String defaultSyncUrl,
            String baselineVersion,
            long autoSyncIntervalMs) {
        this.executor = executor;
        this.mainThreadExecutor = mainThreadExecutor;
        this.clock = clock;
        this.failureLogger = failureLogger;
        this.defaultSyncUrl = defaultSyncUrl;
        this.baselineVersion = baselineVersion;
        this.autoSyncIntervalMs = autoSyncIntervalMs;
    }

    String getSyncUrl(Storage storage) {
        State current = stateRef.get();
        if (current.syncUrl != null) {
            return current.syncUrl;
        }
        String persisted = storage.readSyncUrl();
        while (true) {
            current = stateRef.get();
            if (current.syncUrl != null) {
                return current.syncUrl;
            }
            if (stateRef.compareAndSet(current, current.withSyncUrlIfAbsent(persisted))) {
                return persisted;
            }
        }
    }

    boolean saveSubscription(Storage storage, String url) {
        while (true) {
            State current = stateRef.get();
            String currentUrl = current.syncUrl != null ? current.syncUrl : storage.readSyncUrl();
            if (url.equals(currentUrl)) {
                if (current.syncUrl == null) {
                    stateRef.compareAndSet(current, current.withSyncUrlIfAbsent(currentUrl));
                }
                return false;
            }
            long nextGeneration = current.generation + 1;
            State next = current.withSubscriptionChanged(url, nextGeneration);
            if (stateRef.compareAndSet(current, next)) {
                executor.execute(() -> {
                    State latest = stateRef.get();
                    if (latest.generation == nextGeneration) {
                        HolidayRules effectiveRules = latest.rules != null
                                ? latest.rules
                                : storage.readCachedRules();
                        storage.writeSubscriptionReset(url, effectiveRules);
                    }
                });
                return true;
            }
        }
    }

    HolidayRules rules(Storage storage, BaselineLoader baselineLoader) {
        State current = stateRef.get();
        if (current.rules != null) {
            if (!current.baselineLoaded && baselineLoader != null) {
                schedulePreloadIfNeeded(storage, baselineLoader, null);
            }
            return current.rules;
        }
        HolidayRules cachedFromPrefs = storage.readCachedRules();
        HolidayRules published;
        while (true) {
            current = stateRef.get();
            if (current.rules != null) {
                published = current.rules;
                break;
            }
            if (stateRef.compareAndSet(current, current.withRulesIfAbsent(cachedFromPrefs))) {
                published = cachedFromPrefs;
                break;
            }
        }
        if (!stateRef.get().baselineLoaded && baselineLoader != null) {
            schedulePreloadIfNeeded(storage, baselineLoader, null);
        }
        return published;
    }

    void preloadAsync(Storage storage, BaselineLoader baselineLoader, Runnable onUpdated) {
        if (stateRef.get().baselineLoaded) {
            return;
        }
        preloadScheduled.set(true);
        enqueuePreload(storage, baselineLoader, onUpdated);
    }

    private void schedulePreloadIfNeeded(
            Storage storage, BaselineLoader baselineLoader, Runnable onUpdated) {
        if (preloadScheduled.compareAndSet(false, true)) {
            enqueuePreload(storage, baselineLoader, onUpdated);
        }
    }

    private void enqueuePreload(
            Storage storage, BaselineLoader baselineLoader, Runnable onUpdated) {
        executor.execute(() -> runPreload(storage, baselineLoader, onUpdated));
    }

    private void runPreload(
            Storage storage, BaselineLoader baselineLoader, Runnable onUpdated) {
        State initialState = stateRef.get();
        if (initialState.baselineLoaded) {
            return;
        }
        HolidayRules existing = storage.readCachedRules();
        String persistedUrl = storage.readSyncUrl();
        if (baselineVersion.equals(storage.readBaselineVersion())) {
            publishBaselineState(existing, persistedUrl, false);
            return;
        }

        HolidayRules merged = existing;
        try {
            ParsedRules baseline = baselineLoader.loadBaseline();
            State current = stateRef.get();
            String effectiveUrl = current.syncUrl != null ? current.syncUrl : persistedUrl;
            boolean hasRemoteSync = current.syncStatusKnown
                    && current.lastSyncStatus
                    && current.lastSyncTime > 0L;
            if (defaultSyncUrl.equals(effectiveUrl) && !hasRemoteSync) {
                merged = existing.replaceYears(baseline.years, baseline.snapshot());
            } else {
                // Preserve subscribed or already-synced years while filling gaps on offline upgrades.
                Set<String> covered = new HashSet<>();
                for (String date : existing.holidays) {
                    if (date.length() >= 4) covered.add(date.substring(0, 4));
                }
                for (String date : existing.workdays) {
                    if (date.length() >= 4) covered.add(date.substring(0, 4));
                }
                merged = baseline.snapshot().replaceYears(covered, existing);
            }
            storage.writeBaselineRules(merged, baselineVersion);
        } catch (Exception failure) {
            if (failureLogger != null) {
                failureLogger.onBaselineFailure(failure);
            }
            publishBaselineState(existing, persistedUrl, false);
            return;
        }

        boolean changed = !merged.holidays.equals(existing.holidays)
                || !merged.workdays.equals(existing.workdays);
        publishBaselineState(merged, persistedUrl, true);
        if (changed) {
            notifyListeners(onUpdated);
        }
    }

    private void publishBaselineState(
            HolidayRules rules, String persistedUrl, boolean replaceExistingRules) {
        while (true) {
            State current = stateRef.get();
            HolidayRules targetRules = replaceExistingRules || current.rules == null
                    ? rules
                    : current.rules;
            State next = current.withBaseline(targetRules, persistedUrl);
            if (stateRef.compareAndSet(current, next)) {
                return;
            }
        }
    }

    AutoSyncPlan planAutoSync(Storage storage) {
        String effectiveSyncUrl = getSyncUrl(storage);
        State current = stateRef.get();
        long lastSyncTime = current.syncStatusKnown
                ? current.lastSyncTime
                : storage.readLastSyncTime();
        boolean lastSyncStatus = current.syncStatusKnown
                ? current.lastSyncStatus
                : storage.readLastSyncStatus();
        long now = clock.currentTimeMillis();

        boolean isDue = lastSyncTime == 0L
                || !lastSyncStatus
                || now < lastSyncTime
                || now - lastSyncTime >= autoSyncIntervalMs;
        return new AutoSyncPlan(isDue, effectiveSyncUrl, current.generation);
    }

    ManualSyncContext captureManualSync(Storage storage) {
        String originalUrl = getSyncUrl(storage);
        long capturedGeneration = stateRef.get().generation;
        return new ManualSyncContext(originalUrl, capturedGeneration);
    }

    boolean persistSyncResult(
            Storage storage,
            ParsedRules result,
            String originalUrl,
            String requestUrl,
            long capturedGeneration) {
        State preState = stateRef.get();
        String currentUrl = preState.syncUrl != null ? preState.syncUrl : storage.readSyncUrl();
        if (preState.generation != capturedGeneration
                || !HolidayRules.acceptsResponse(originalUrl, requestUrl, currentUrl)) {
            return false;
        }

        HolidayRules base = preState.rules != null ? preState.rules : storage.readCachedRules();
        if (preState.rules == null) {
            while (true) {
                State latest = stateRef.get();
                String latestUrl = latest.syncUrl != null ? latest.syncUrl : currentUrl;
                if (latest.generation != capturedGeneration
                        || !HolidayRules.acceptsResponse(originalUrl, requestUrl, latestUrl)) {
                    return false;
                }
                if (latest.rules != null) {
                    base = latest.rules;
                    break;
                }
                if (stateRef.compareAndSet(latest, latest.withRulesIfAbsent(base))) {
                    break;
                }
            }
        }
        HolidayRules merged = result.complete
                ? base.replaceYears(result.years, result.snapshot())
                : base.overlay(result.snapshot());

        long syncTime = clock.currentTimeMillis();
        boolean saved = storage.commitSyncResult(merged, syncTime);
        if (!saved) {
            throw new IllegalStateException("Cannot save holiday calendar");
        }

        while (true) {
            State postState = stateRef.get();
            String postUrl = postState.syncUrl != null ? postState.syncUrl : currentUrl;
            if (postState.generation != capturedGeneration
                    || !HolidayRules.acceptsResponse(originalUrl, requestUrl, postUrl)) {
                return false;
            }
            State next = postState.withSyncedRules(merged, syncTime);
            if (stateRef.compareAndSet(postState, next)) {
                return true;
            }
        }
    }

    SyncSnapshot snapshot(Storage storage, BaselineLoader baselineLoader) {
        HolidayRules currentRules = rules(storage, baselineLoader);
        State current = stateRef.get();
        long lastSyncTime = current.syncStatusKnown
                ? current.lastSyncTime
                : storage.readLastSyncTime();
        boolean lastSyncStatus = current.syncStatusKnown
                ? current.lastSyncStatus
                : storage.readLastSyncStatus();
        FailurePhase lastFailurePhase = current.syncStatusKnown
                ? current.lastFailurePhase
                : FailurePhase.fromName(storage.readLastSyncFailurePhase());
        if (!lastSyncStatus && lastSyncTime > 0L && lastFailurePhase == FailurePhase.NONE) {
            lastFailurePhase = FailurePhase.NETWORK;
        }
        return new SyncSnapshot(
                lastSyncTime,
                lastSyncStatus,
                lastFailurePhase,
                currentRules.coveredYears(),
                currentRules.holidayCount(),
                currentRules.workdayCount());
    }

    void recordSyncFailure(Storage storage, long capturedGeneration) {
        recordSyncFailure(storage, capturedGeneration, FailurePhase.NETWORK);
    }

    void recordSyncFailure(Storage storage, long capturedGeneration, FailurePhase failurePhase) {
        FailurePhase effectivePhase = failurePhase != null && failurePhase != FailurePhase.NONE
                ? failurePhase : FailurePhase.NETWORK;
        while (true) {
            State current = stateRef.get();
            if (current.generation != capturedGeneration) {
                return;
            }
            if (stateRef.compareAndSet(current, current.withSyncFailed(effectivePhase))) {
                storage.writeSyncFailure(effectivePhase.name());
                return;
            }
        }
    }

    void invalidateCache() {
        while (true) {
            State current = stateRef.get();
            State cleared = new State(
                    null, null, current.generation + 1, false, 0L, false, FailurePhase.NONE, false);
            if (stateRef.compareAndSet(current, cleared)) {
                preloadScheduled.set(false);
                return;
            }
        }
    }

    void addListener(Runnable listener) {
        if (listener != null) {
            activeListeners.add(listener);
        }
    }

    void removeListener(Runnable listener) {
        if (listener != null) {
            activeListeners.remove(listener);
        }
    }

    void notifyListeners(Runnable extraListener) {
        Set<Runnable> targets = collectListeners(extraListener);
        if (targets.isEmpty()) {
            return;
        }
        mainThreadExecutor.execute(() -> {
            for (Runnable target : targets) {
                target.run();
            }
        });
    }

    void notifyListenersDirectly(Runnable extraListener) {
        for (Runnable target : collectListeners(extraListener)) {
            target.run();
        }
    }

    private Set<Runnable> collectListeners(Runnable extraListener) {
        Set<Runnable> targets = new LinkedHashSet<>(activeListeners);
        if (extraListener != null) {
            targets.add(extraListener);
        }
        return targets;
    }

    long currentGeneration() {
        return stateRef.get().generation;
    }

    boolean isBaselineLoaded() {
        return stateRef.get().baselineLoaded;
    }
}
