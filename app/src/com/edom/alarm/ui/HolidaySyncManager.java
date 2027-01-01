package com.edom.alarm.ui;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import com.edom.alarm.R;
import com.edom.alarm.core.scheduler.DirectBootStorage;
import com.edom.alarm.ui.HolidaySyncCoordinator.FailurePhase;
import com.edom.alarm.ui.HolidaySyncCoordinator.SyncSnapshot;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Manages remote statutory holiday and compensatory workday synchronization,
 * validation against HolidaySyncModel, local persistence, and auto-sync cadence.
 */
public class HolidaySyncManager {

    public static final String PREFS_NAME = "smart_alarm_prefs";
    public static final String DEFAULT_SYNC_URL = "https://raw.githubusercontent.com/edompeng/alarm/master/app/res/raw/statutory_holidays_baseline.json";
    private static final String PREVIOUS_SYNC_URL = "https://raw.githubusercontent.com/edompeng/alarm/master/core/src/assets/holidays_2026.json";
    public static final String LEGACY_SYNC_URL = "https://raw.githubusercontent.com/edom/alarm/main/core/src/assets/holidays_2026.json";

    public static final String KEY_HOLIDAY_SYNC_URL = "holiday_sync_url";
    public static final String KEY_LAST_SYNC_TIME = "last_holiday_sync_timestamp";
    public static final String KEY_LAST_SYNC_STATUS = "last_holiday_sync_status";
    public static final String KEY_LAST_SYNC_FAILURE_PHASE = "last_holiday_sync_failure_phase";
    public static final String KEY_CACHED_HOLIDAYS = "cached_holiday_dates";
    public static final String KEY_CACHED_WORKDAYS = "cached_workday_dates";

    private static final long SEVEN_DAYS_MS = 7 * 24 * 60 * 60 * 1000L;
    private static final String KEY_BASELINE_VERSION = "holiday_baseline_version";
    private static final String BASELINE_VERSION = "2027.1";
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final ExecutorService CANCEL_EXECUTOR = Executors.newCachedThreadPool(r -> {
        Thread thread = new Thread(r, "holiday-sync-cancel");
        thread.setDaemon(true);
        return thread;
    });
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final Map<OnHolidayRulesUpdatedListener, Runnable> LISTENER_ADAPTERS =
            new ConcurrentHashMap<>();
    private static final HolidaySyncCoordinator COORDINATOR = new HolidaySyncCoordinator(
            EXECUTOR,
            MAIN_HANDLER::post,
            System::currentTimeMillis,
            failure -> android.util.Log.w("SmartAlarm:Calendar", "Keeping the previous calendar", failure),
            DEFAULT_SYNC_URL,
            BASELINE_VERSION,
            SEVEN_DAYS_MS);

    public interface OnSyncCallback {
        void onSuccess(int year, int holidayCount, int workdayCount);
        void onError(String errorMessage);

        default void onError(FailurePhase failurePhase, String errorMessage) {
            onError(errorMessage);
        }
    }

    /**
     * Notified on the main thread only after fetched holiday rules have been
     * persisted successfully. Composition roots can use this to reconcile
     * enabled alarms against the updated workday calendar.
     */
    public interface OnHolidayRulesUpdatedListener {
        void onHolidayRulesUpdated();
    }

    /**
     * Registers an active listener notified on the main thread whenever cached
     * holiday rules are updated by async baseline preload or remote sync.
     */
    public static void addRulesUpdatedListener(OnHolidayRulesUpdatedListener listener) {
        if (listener == null) {
            return;
        }
        Runnable adapter = LISTENER_ADAPTERS.computeIfAbsent(listener, l -> l::onHolidayRulesUpdated);
        COORDINATOR.addListener(adapter);
    }

    /**
     * Unregisters a previously registered rules update listener.
     */
    public static void removeRulesUpdatedListener(OnHolidayRulesUpdatedListener listener) {
        if (listener == null) {
            return;
        }
        Runnable adapter = LISTENER_ADAPTERS.remove(listener);
        if (adapter != null) {
            COORDINATOR.removeListener(adapter);
        }
    }

    /**
     * Asynchronously preloads and merges the bundled statutory holiday baseline off the main thread.
     */
    public static void preloadAsync(Context context) {
        preloadAsync(context, null);
    }

    /**
     * Asynchronously preloads and merges the bundled statutory holiday baseline off the main thread,
     * notifying {@code rulesUpdatedListener} and any active listeners on the main thread if the
     * baseline updates the cached rules.
     */
    public static void preloadAsync(
            Context context, OnHolidayRulesUpdatedListener rulesUpdatedListener) {
        final Context appContext = resolveAppContext(context);
        COORDINATOR.preloadAsync(
                storageFor(appContext),
                baselineLoaderFor(appContext),
                adaptListener(rulesUpdatedListener));
    }

    /**
     * Executes manual synchronization in a background thread.
     * Posts success or error callback to UI thread.
     *
     * @return a cancel handle that cooperatively disconnects any active HTTP request
     *         and suppresses callbacks.
     */
    public static Runnable syncManual(Context context, String urlString, OnSyncCallback callback) {
        return syncManual(context, urlString, callback, null);
    }

    /**
     * Executes manual synchronization and optionally notifies a composition
     * root after the new rules are durable.
     *
     * @return a cancel handle that cooperatively disconnects any active HTTP request
     *         and suppresses callbacks.
     */
    public static Runnable syncManual(
            Context context,
            String urlString,
            OnSyncCallback callback,
            OnHolidayRulesUpdatedListener rulesUpdatedListener) {
        if (urlString == null || urlString.trim().isEmpty()) {
            if (callback != null) {
                String msg = context.getString(R.string.toast_sync_url_empty);
                MAIN_HANDLER.post(() -> callback.onError(FailurePhase.INVALID_URL, msg));
            }
            return () -> { };
        }

        final Context appContext = resolveAppContext(context);
        final Context localizedContext = LocalizationManager.wrapContext(appContext);
        final HolidaySyncCoordinator.Storage storage = storageFor(appContext);
        final HolidaySyncCoordinator.ManualSyncContext syncContext =
                COORDINATOR.captureManualSync(storage);
        final Runnable adaptedListener = adaptListener(rulesUpdatedListener);
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final AtomicReference<HttpURLConnection> activeConnection = new AtomicReference<>();

        Runnable cancelHandle = () -> {
            if (!cancelled.compareAndSet(false, true)) {
                return;
            }
            HttpURLConnection conn = activeConnection.getAndSet(null);
            if (conn != null) {
                CANCEL_EXECUTOR.execute(() -> {
                    try {
                        conn.disconnect();
                    } catch (Exception ignored) {
                        // Best-effort abort.
                    }
                });
            }
        };

        EXECUTOR.execute(() -> {
            if (cancelled.get()) {
                return;
            }
            try {
                SyncResult result = executeFetchAndParse(urlString, cancelled, activeConnection);
                if (cancelled.get()) {
                    return;
                }
                if (!persistSyncResult(
                        storage,
                        result,
                        syncContext.originalUrl,
                        urlString,
                        syncContext.capturedGeneration)) {
                    if (!cancelled.get() && callback != null) {
                        String msg = localizedFailureMessage(
                                localizedContext, FailurePhase.SOURCE_CHANGED, false);
                        MAIN_HANDLER.post(() -> {
                            if (!cancelled.get()) {
                                callback.onError(FailurePhase.SOURCE_CHANGED, msg);
                            }
                        });
                    }
                    return;
                }
                if (cancelled.get()) {
                    return;
                }
                MAIN_HANDLER.post(() -> {
                    if (cancelled.get()) {
                        return;
                    }
                    COORDINATOR.notifyListenersDirectly(adaptedListener);
                    if (callback != null) {
                        callback.onSuccess(result.year, result.holidays.size(), result.workdays.size());
                    }
                });
            } catch (Exception e) {
                if (cancelled.get()) {
                    return;
                }
                FailurePhase phase = classifyFailure(e);
                COORDINATOR.recordSyncFailure(storage, syncContext.capturedGeneration, phase);
                android.util.Log.w("SmartAlarm:Calendar", SyncError.formatLogSummary(e));

                if (callback != null) {
                    final String msg = localizedFailureMessage(
                            localizedContext, phase, SyncError.httpStatus(e), false);
                    MAIN_HANDLER.post(() -> {
                        if (!cancelled.get()) {
                            callback.onError(phase, msg);
                        }
                    });
                }
            } finally {
                activeConnection.set(null);
            }
        });

        return cancelHandle;
    }

    /**
     * Checks if auto-sync is due upon cold launch (never synced, previous failed,
     * or >= 7 days elapsed). If due, runs sync asynchronously and silently updates cache.
     */
    public static void checkAndSyncAuto(Context context) {
        checkAndSyncAuto(context, null);
    }

    /**
     * Checks whether automatic synchronization is due and optionally notifies
     * a composition root after durable success. Automatic failures remain
     * silent and do not invoke the listener.
     */
    public static void checkAndSyncAuto(
            Context context, OnHolidayRulesUpdatedListener rulesUpdatedListener) {
        final Context appContext = resolveAppContext(context);
        final HolidaySyncCoordinator.Storage storage = storageFor(appContext);
        final HolidaySyncCoordinator.AutoSyncPlan plan = COORDINATOR.planAutoSync(storage);
        if (!plan.due) {
            return;
        }

        final String effectiveSyncUrl = plan.effectiveSyncUrl;
        final long capturedGeneration = plan.capturedGeneration;
        final Runnable adaptedListener = adaptListener(rulesUpdatedListener);
        EXECUTOR.execute(() -> {
            try {
                SyncResult result = executeFetchAndParse(effectiveSyncUrl, null, null);
                if (!persistSyncResult(
                        storage,
                        result,
                        effectiveSyncUrl,
                        effectiveSyncUrl,
                        capturedGeneration)) {
                    return;
                }
                COORDINATOR.notifyListeners(adaptedListener);
            } catch (Exception failure) {
                // Auto-sync failure is silent; record typed failure phase and retry next launch
                COORDINATOR.recordSyncFailure(storage, capturedGeneration, classifyFailure(failure));
            }
        });
    }

    private static Runnable adaptListener(OnHolidayRulesUpdatedListener listener) {
        if (listener == null) {
            return null;
        }
        Runnable existing = LISTENER_ADAPTERS.get(listener);
        return existing != null ? existing : listener::onHolidayRulesUpdated;
    }

    private static Context resolveAppContext(Context context) {
        Context appContext = context.getApplicationContext();
        return appContext != null ? appContext : context;
    }

    private static String normalizeSyncUrl(String url) {
        if (url == null || LEGACY_SYNC_URL.equals(url) || PREVIOUS_SYNC_URL.equals(url)) {
            return DEFAULT_SYNC_URL;
        }
        return url;
    }

    static String getSyncUrl(SharedPreferences prefs) {
        return COORDINATOR.getSyncUrl(storageFor(prefs));
    }

    static boolean saveSubscription(SharedPreferences prefs, String url) {
        return COORDINATOR.saveSubscription(storageFor(prefs), url);
    }

    public static boolean isStatutoryWorkday(Context context, LocalDate date) {
        return rules(context).isWorkday(date);
    }

    public static SyncSnapshot getSyncSnapshot(Context context) {
        final Context appContext = resolveAppContext(context);
        return COORDINATOR.snapshot(storageFor(appContext), baselineLoaderFor(appContext));
    }

    public static String localizedFailureMessage(
            Context context, FailurePhase phase, boolean isAutoSync) {
        return localizedFailureMessage(context, phase, 0, isAutoSync);
    }

    public static String localizedFailureMessage(
            Context context, FailurePhase phase, int httpStatus, boolean isAutoSync) {
        if (phase == null || phase == FailurePhase.NONE) {
            return context.getString(R.string.sync_error_network);
        }
        if (isAutoSync && phase == FailurePhase.NETWORK) {
            return context.getString(R.string.sync_auto_error_network);
        }
        switch (phase) {
            case INVALID_URL:
                return context.getString(R.string.sync_https_required);
            case HTTP_ERROR:
                return httpStatus > 0
                        ? context.getString(R.string.sync_error_http_code, httpStatus)
                        : context.getString(R.string.sync_error_http);
            case INSECURE_REDIRECT:
                return context.getString(R.string.sync_error_redirect);
            case PAYLOAD_TOO_LARGE:
                return context.getString(R.string.sync_error_payload_too_large);
            case INVALID_JSON:
                return context.getString(R.string.sync_error_invalid_json);
            case VALIDATION_ERROR:
                return context.getString(R.string.sync_error_validation);
            case STORAGE_ERROR:
                return context.getString(R.string.sync_error_storage);
            case SOURCE_CHANGED:
                return context.getString(R.string.sync_source_changed);
            case NETWORK:
            default:
                return context.getString(R.string.sync_error_network);
        }
    }

    /** Clears the in-memory holiday rules cache so the next read reloads from storage. */
    public static void invalidateCache() {
        COORDINATOR.invalidateCache();
    }

    static HolidayRules rules(Context context) {
        final Context appContext = resolveAppContext(context);
        return COORDINATOR.rules(storageFor(appContext), baselineLoaderFor(appContext));
    }

    private static HolidaySyncCoordinator.Storage storageFor(Context appContext) {
        return new SharedPrefsStorage(DirectBootStorage.alarmPreferences(appContext));
    }

    private static HolidaySyncCoordinator.Storage storageFor(SharedPreferences prefs) {
        return new SharedPrefsStorage(prefs);
    }

    private static HolidaySyncCoordinator.BaselineLoader baselineLoaderFor(Context appContext) {
        return () -> {
            try (InputStream stream = appContext.getResources().openRawResource(
                    R.raw.statutory_holidays_baseline)) {
                return parsePayload(HolidayRules.readPayload(stream)).toParsedRules();
            }
        };
    }

    private static final class SharedPrefsStorage implements HolidaySyncCoordinator.Storage {
        private final SharedPreferences prefs;

        SharedPrefsStorage(SharedPreferences prefs) {
            this.prefs = prefs;
        }

        @Override
        public String readSyncUrl() {
            return normalizeSyncUrl(prefs.getString(KEY_HOLIDAY_SYNC_URL, DEFAULT_SYNC_URL));
        }

        @Override
        public long readLastSyncTime() {
            return prefs.getLong(KEY_LAST_SYNC_TIME, 0L);
        }

        @Override
        public boolean readLastSyncStatus() {
            return prefs.getBoolean(KEY_LAST_SYNC_STATUS, false);
        }

        @Override
        public String readLastSyncFailurePhase() {
            return prefs.getString(KEY_LAST_SYNC_FAILURE_PHASE, "");
        }

        @Override
        public HolidayRules readCachedRules() {
            return new HolidayRules(
                    prefs.getStringSet(KEY_CACHED_HOLIDAYS, Collections.emptySet()),
                    prefs.getStringSet(KEY_CACHED_WORKDAYS, Collections.emptySet()));
        }

        @Override
        public String readBaselineVersion() {
            return prefs.getString(KEY_BASELINE_VERSION, "");
        }

        @Override
        public void writeSubscriptionReset(String url, HolidayRules effectiveRules) {
            SharedPreferences.Editor editor = prefs.edit()
                    .putString(KEY_HOLIDAY_SYNC_URL, url)
                    .remove(KEY_LAST_SYNC_TIME)
                    .putBoolean(KEY_LAST_SYNC_STATUS, false)
                    .remove(KEY_LAST_SYNC_FAILURE_PHASE);
            if (effectiveRules != null) {
                editor.putStringSet(KEY_CACHED_HOLIDAYS, effectiveRules.holidays)
                        .putStringSet(KEY_CACHED_WORKDAYS, effectiveRules.workdays);
            }
            editor.commit();
        }

        @Override
        public void writeSyncFailure() {
            writeSyncFailure(FailurePhase.NETWORK.name());
        }

        @Override
        public void writeSyncFailure(String failurePhase) {
            prefs.edit()
                    .putBoolean(KEY_LAST_SYNC_STATUS, false)
                    .putString(KEY_LAST_SYNC_FAILURE_PHASE,
                            failurePhase != null ? failurePhase : FailurePhase.NETWORK.name())
                    .apply();
        }

        @Override
        public boolean commitSyncResult(HolidayRules merged, long syncTimeMs) {
            return prefs.edit()
                    .putStringSet(KEY_CACHED_HOLIDAYS, merged.holidays)
                    .putStringSet(KEY_CACHED_WORKDAYS, merged.workdays)
                    .putLong(KEY_LAST_SYNC_TIME, syncTimeMs)
                    .putBoolean(KEY_LAST_SYNC_STATUS, true)
                    .remove(KEY_LAST_SYNC_FAILURE_PHASE)
                    .commit();
        }

        @Override
        public void writeBaselineRules(HolidayRules merged, String baselineVersion) {
            prefs.edit()
                    .putStringSet(KEY_CACHED_HOLIDAYS, merged.holidays)
                    .putStringSet(KEY_CACHED_WORKDAYS, merged.workdays)
                    .putString(KEY_BASELINE_VERSION, baselineVersion)
                    .commit();
        }
    }

    private static class SyncResult {
        int year;
        boolean complete;
        Set<String> holidays = new HashSet<>();
        Set<String> workdays = new HashSet<>();
        Set<String> years = new HashSet<>();

        HolidaySyncCoordinator.ParsedRules toParsedRules() {
            return new HolidaySyncCoordinator.ParsedRules(year, complete, holidays, workdays, years);
        }
    }

    private static FailurePhase classifyFailure(Throwable error) {
        if (error instanceof HolidayRules.PayloadTooLargeException) {
            return FailurePhase.PAYLOAD_TOO_LARGE;
        }
        if (error instanceof SyncError.SyncException) {
            SyncError.SyncException syncEx = (SyncError.SyncException) error;
            switch (syncEx.error()) {
                case URL:
                    return FailurePhase.INVALID_URL;
                case HTTP:
                    return FailurePhase.HTTP_ERROR;
                case REDIRECT:
                    return FailurePhase.INSECURE_REDIRECT;
                case STORAGE:
                    return FailurePhase.STORAGE_ERROR;
                case PAYLOAD:
                    if (syncEx.getCause() instanceof JSONException
                            || "Empty response received from server".equals(syncEx.getMessage())
                            || "Invalid JSON format".equals(syncEx.getMessage())) {
                        return FailurePhase.INVALID_JSON;
                    }
                    return FailurePhase.VALIDATION_ERROR;
                case NETWORK:
                default:
                    return FailurePhase.NETWORK;
            }
        }
        if (error instanceof JSONException) {
            return FailurePhase.INVALID_JSON;
        }
        if (error instanceof IllegalStateException) {
            return FailurePhase.STORAGE_ERROR;
        }
        if (error instanceof IllegalArgumentException || error instanceof DateTimeParseException) {
            return FailurePhase.VALIDATION_ERROR;
        }
        if (error instanceof java.net.MalformedURLException
                || error instanceof java.net.URISyntaxException) {
            return FailurePhase.INVALID_URL;
        }
        if (error instanceof IOException) {
            return FailurePhase.NETWORK;
        }
        return FailurePhase.NETWORK;
    }

    private static SyncResult executeFetchAndParse(
            String urlString,
            AtomicBoolean cancelled,
            AtomicReference<HttpURLConnection> activeConnection) throws Exception {
        if (!HolidayRules.validSubscription(urlString)) {
            throw new SyncError.SyncException(SyncError.URL, "Expected an HTTPS calendar URL");
        }
        URL url = new URL(urlString);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(10000);
        conn.setRequestProperty("Accept", "application/json");
        conn.setRequestProperty("User-Agent", "SmartAlarm-Android/1.0");
        if (activeConnection != null) {
            activeConnection.set(conn);
        }
        if (cancelled != null && cancelled.get()) {
            conn.disconnect();
            throw new IOException("Sync cancelled");
        }

        try {
            int responseCode = conn.getResponseCode();
            if (responseCode != HttpURLConnection.HTTP_OK) {
                throw new SyncError.SyncException(SyncError.HTTP, responseCode, "HTTP " + responseCode);
            }
            if (!"https".equalsIgnoreCase(conn.getURL().getProtocol())) {
                throw new SyncError.SyncException(SyncError.REDIRECT, "Insecure holiday redirect");
            }
            try (InputStream stream = conn.getInputStream()) {
                SyncResult result = parsePayload(HolidayRules.readPayload(stream));
                if (DEFAULT_SYNC_URL.equals(urlString) && !result.complete) {
                    throw new SyncError.SyncException(SyncError.PAYLOAD, "Incomplete calendar snapshot");
                }
                return result;
            }
        } finally {
            if (activeConnection != null) {
                activeConnection.compareAndSet(conn, null);
            }
            conn.disconnect();
        }
    }

    private static SyncResult parsePayload(String body) throws Exception {
        if (body.isEmpty()) {
            throw new SyncError.SyncException(SyncError.PAYLOAD, "Empty response received from server");
        }

        SyncResult result = new SyncResult();

        try {
            if (body.startsWith("[")) {
                // Multi-year array: parse all years
                JSONArray arr = new JSONArray(body);
                if (arr.length() == 0) {
                    throw new SyncError.SyncException(SyncError.PAYLOAD, "Empty holiday JSON array");
                }
                for (int i = 0; i < arr.length(); i++) {
                    parseYearObject(arr.getJSONObject(i), result);
                }
            } else if (body.startsWith("{")) {
                JSONObject obj = new JSONObject(body);
                result.complete = Boolean.TRUE.equals(obj.opt("complete"));
                if (obj.has("years")) {
                    JSONArray yearsArr = obj.getJSONArray("years");
                    for (int i = 0; i < yearsArr.length(); i++) {
                        parseYearObject(yearsArr.getJSONObject(i), result);
                    }
                } else if (obj.has("rules")) {
                    // Baseline schema
                    parseBaselineObject(obj, result);
                } else {
                    // Standard single year object conforming to HolidaySyncModel
                    parseYearObject(obj, result);
                }
            } else {
                throw new SyncError.SyncException(SyncError.PAYLOAD, "Invalid JSON format");
            }
        } catch (JSONException e) {
            throw new SyncError.SyncException(SyncError.PAYLOAD, "Invalid holiday JSON", e);
        }

        if (result.holidays.isEmpty() && result.workdays.isEmpty()) {
            throw new SyncError.SyncException(SyncError.PAYLOAD, "No holiday rules found");
        }
        // Validate intersection
        Set<String> overlap = new HashSet<>(result.holidays);
        overlap.retainAll(result.workdays);
        if (!overlap.isEmpty()) {
            throw new SyncError.SyncException(
                    SyncError.PAYLOAD,
                    "Validation error: Dates overlap between holidays and workdays: " + overlap);
        }

        return result;
    }

    private static void parseYearObject(JSONObject obj, SyncResult result) throws Exception {
        int y = obj.getInt("year");
        if (y < 2020 || y > 2099) {
            throw new SyncError.SyncException(SyncError.PAYLOAD, "Invalid year in holiday config: " + y);
        }
        if (!result.years.add(String.valueOf(y))) {
            throw new SyncError.SyncException(SyncError.PAYLOAD, "Duplicate year in holiday config");
        }
        result.year = Math.max(result.year, y);
        JSONArray hArr = obj.getJSONArray("holidays");
        JSONArray wArr = obj.getJSONArray("workdays");
        if (hArr.length() + wArr.length() == 0) {
            throw new SyncError.SyncException(SyncError.PAYLOAD, "Empty holiday year");
        }
        for (int i = 0; i < hArr.length(); i++) {
            String d = hArr.getString(i);
            validateDateFormat(d, y);
            result.holidays.add(d);
        }

        for (int i = 0; i < wArr.length(); i++) {
            String d = wArr.getString(i);
            validateDateFormat(d, y);
            result.workdays.add(d);
        }
    }

    private static void parseBaselineObject(JSONObject obj, SyncResult result) throws Exception {
        JSONArray rules = obj.getJSONArray("rules");
        for (int i = 0; i < rules.length(); i++) {
            JSONObject r = rules.getJSONObject(i);
            String d = r.getString("date");
            int type = r.getInt("type");
            int y;
            try {
                y = Integer.parseInt(d.substring(0, 4));
            } catch (IndexOutOfBoundsException | NumberFormatException e) {
                throw new SyncError.SyncException(SyncError.PAYLOAD, "Invalid baseline date: " + d, e);
            }
            if (y < 2020 || y > 2099 || (type != 2 && type != 3)) {
                throw new SyncError.SyncException(SyncError.PAYLOAD, "Invalid baseline year or rule type");
            }
            result.years.add(String.valueOf(y));
            result.year = Math.max(result.year, y);
            validateDateFormat(d, y);
            if (type == 2) {
                result.holidays.add(d);
            } else if (type == 3) {
                result.workdays.add(d);
            }
        }
    }

    private static void validateDateFormat(String dateStr, int expectedYear) throws Exception {
        if (!dateStr.matches("^\\d{4}-\\d{2}-\\d{2}$")) {
            throw new SyncError.SyncException(
                    SyncError.PAYLOAD,
                    "Invalid date format: " + dateStr + " (expected YYYY-MM-DD)");
        }
        if (!dateStr.startsWith(String.valueOf(expectedYear))) {
            throw new SyncError.SyncException(
                    SyncError.PAYLOAD,
                    "Date " + dateStr + " does not match specified year " + expectedYear);
        }
        try {
            // Reject impossible calendar dates such as 2026-02-30 or 2026-13-01.
            LocalDate.parse(dateStr);
        } catch (DateTimeParseException exception) {
            throw new SyncError.SyncException(
                    SyncError.PAYLOAD, "Invalid calendar date: " + dateStr, exception);
        }
    }

    private static boolean persistSyncResult(
            HolidaySyncCoordinator.Storage storage,
            SyncResult result,
            String originalUrl,
            String requestUrl,
            long capturedGeneration) {
        return COORDINATOR.persistSyncResult(
                storage,
                result.toParsedRules(),
                originalUrl,
                requestUrl,
                capturedGeneration);
    }
}
