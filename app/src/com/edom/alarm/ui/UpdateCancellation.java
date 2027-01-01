package com.edom.alarm.ui;

import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Per-request cancellation handle that disconnects the active HTTP connection off the UI thread. */
final class UpdateCancellation {
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final AtomicReference<HttpURLConnection> active = new AtomicReference<>();

    boolean isCancelled() {
        return cancelled.get();
    }

    void checkCancelled() throws InterruptedIOException {
        if (cancelled.get() || Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("Update cancelled");
        }
    }

    void attach(HttpURLConnection connection) throws InterruptedIOException {
        Objects.requireNonNull(connection, "connection");
        active.set(connection);
        if (cancelled.get() || Thread.currentThread().isInterrupted()) {
            if (active.compareAndSet(connection, null)) {
                disconnectQuietly(connection);
            }
            throw new InterruptedIOException("Update cancelled");
        }
    }

    void clear(HttpURLConnection connection) {
        if (connection != null) {
            active.compareAndSet(connection, null);
        }
    }

    void cancel(Executor disconnector) {
        Objects.requireNonNull(disconnector, "disconnector");
        cancelled.set(true);
        HttpURLConnection connection = active.getAndSet(null);
        if (connection != null) {
            disconnector.execute(() -> disconnectQuietly(connection));
        }
    }

    private static void disconnectQuietly(HttpURLConnection connection) {
        try {
            connection.disconnect();
        } catch (RuntimeException ignored) {
            // Best-effort abort: the socket may already be closed or not yet connected.
        }
    }
}
