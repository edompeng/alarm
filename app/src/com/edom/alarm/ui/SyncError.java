package com.edom.alarm.ui;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URISyntaxException;
import java.time.format.DateTimeParseException;

/**
 * Typed categories for statutory holiday synchronization failures so UI layers
 * can display localized plain-language messages instead of raw exception text.
 */
public enum SyncError {
    URL,
    NETWORK,
    HTTP,
    REDIRECT,
    PAYLOAD,
    STORAGE;

    /** Carries a classified sync failure along with diagnostic details for logging. */
    public static final class SyncException extends Exception {
        private final SyncError error;
        private final int httpStatus;

        public SyncException(SyncError error, String detailMessage) {
            this(error, 0, detailMessage, null);
        }

        public SyncException(SyncError error, String detailMessage, Throwable cause) {
            this(error, 0, detailMessage, cause);
        }

        public SyncException(SyncError error, int httpStatus, String detailMessage) {
            this(error, httpStatus, detailMessage, null);
        }

        public SyncException(SyncError error, int httpStatus, String detailMessage, Throwable cause) {
            super(detailMessage, cause);
            this.error = error != null ? error : NETWORK;
            this.httpStatus = httpStatus;
        }

        public SyncError error() {
            return error;
        }

        public int httpStatus() {
            return httpStatus;
        }
    }

    /** Classifies any exception thrown during holiday synchronization into a {@link SyncError}. */
    public static SyncError classify(Throwable error) {
        if (error instanceof SyncException) {
            return ((SyncException) error).error();
        }
        if (error instanceof MalformedURLException || error instanceof URISyntaxException) {
            return URL;
        }
        if (error instanceof IllegalStateException) {
            return STORAGE;
        }
        if (error instanceof IOException) {
            String message = error.getMessage();
            if (message != null && message.contains("1 MiB")) {
                return PAYLOAD;
            }
            return NETWORK;
        }
        if (error instanceof IllegalArgumentException || error instanceof DateTimeParseException) {
            return PAYLOAD;
        }
        if (error != null && "org.json.JSONException".equals(error.getClass().getName())) {
            return PAYLOAD;
        }
        return NETWORK;
    }

    /** Extracts an HTTP status code when the failure is a typed {@link #HTTP} error, or 0 otherwise. */
    public static int httpStatus(Throwable error) {
        if (error instanceof SyncException) {
            return ((SyncException) error).httpStatus();
        }
        return 0;
    }

    /**
     * Formats a sanitized log message containing only the controlled {@link SyncError}
     * category and optional HTTP status code, omitting raw exception messages and causes
     * that may include untrusted subscription payloads, dates, or URLs.
     */
    public static String formatLogSummary(Throwable error) {
        SyncError kind = classify(error);
        int status = httpStatus(error);
        if (kind == HTTP && status > 0) {
            return "Manual holiday sync failed: category=" + kind.name() + " status=" + status;
        }
        return "Manual holiday sync failed: category=" + kind.name();
    }
}
