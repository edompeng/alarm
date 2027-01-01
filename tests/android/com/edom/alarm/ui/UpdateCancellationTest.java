package com.edom.alarm.ui;

import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertEquals;
import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertFalse;
import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertTrue;

import com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public final class UpdateCancellationTest {
    private static final int READ_TIMEOUT_MS = 15_000;
    private static final long MAX_ABORT_LATENCY_MS = 2_000L;

    public static void main(String[] args) {
        System.exit(AlarmDeliveryTestSupport.runSuite(
                "UpdateCancellationTest", UpdateCancellationTest::run));
    }

    private static void run() throws Exception {
        activeDisconnectRunsOnExecutorOnce();
        preCancelledAttachDisconnectsAndThrows();
        detachIsolationPreventsDisconnect();
        abortsStalledResponseCodeImmediately();
    }

    private static void activeDisconnectRunsOnExecutorOnce() throws Exception {
        UpdateCancellation cancellation = new UpdateCancellation();
        RecordingConnection connection = new RecordingConnection();
        cancellation.attach(connection);
        assertFalse(cancellation.isCancelled(), "not cancelled before cancel()");

        AtomicReference<String> disconnectThread = new AtomicReference<>();
        CountDownLatch disconnected = new CountDownLatch(1);
        ExecutorService disconnector = newDaemonExecutor("test-cancel-active");
        try {
            Executor wrapped = task -> disconnector.execute(() -> {
                disconnectThread.set(Thread.currentThread().getName());
                task.run();
                disconnected.countDown();
            });
            cancellation.cancel(wrapped);
            assertTrue(cancellation.isCancelled(), "cancel() marks handle cancelled");
            assertTrue(disconnected.await(5, TimeUnit.SECONDS), "disconnect runs asynchronously");
            assertEquals("test-cancel-active", disconnectThread.get(),
                    "disconnect must execute on the dedicated executor");
            assertEquals(1L, connection.disconnectCount(), "active connection disconnected once");

            cancellation.cancel(Runnable::run);
            assertEquals(1L, connection.disconnectCount(), "repeated cancel is idempotent");
        } finally {
            disconnector.shutdownNow();
        }
    }

    private static void preCancelledAttachDisconnectsAndThrows() throws Exception {
        UpdateCancellation cancellation = new UpdateCancellation();
        cancellation.cancel(Runnable::run);
        assertTrue(cancellation.isCancelled(), "handle is marked cancelled");

        RecordingConnection connection = new RecordingConnection();
        try {
            cancellation.attach(connection);
            throw new AssertionError("attach() on a cancelled handle must throw");
        } catch (InterruptedIOException expected) {
            assertEquals(1L, connection.disconnectCount(),
                    "pre-cancelled attach must disconnect the connection");
        }
    }

    private static void detachIsolationPreventsDisconnect() throws Exception {
        // Clearing an attached connection prevents a later cancel() from disconnecting it.
        UpdateCancellation first = new UpdateCancellation();
        RecordingConnection completed = new RecordingConnection();
        first.attach(completed);
        first.clear(completed);
        first.cancel(Runnable::run);
        assertEquals(0L, completed.disconnectCount(), "cleared connection must not be disconnected");

        // Clearing an older hop must not detach a newer hop on the same handle.
        UpdateCancellation hops = new UpdateCancellation();
        RecordingConnection hop1 = new RecordingConnection();
        RecordingConnection hop2 = new RecordingConnection();
        hops.attach(hop1);
        hops.attach(hop2);
        hops.clear(hop1);
        hops.cancel(Runnable::run);
        assertEquals(0L, hop1.disconnectCount(), "stale hop should remain untouched");
        assertEquals(1L, hop2.disconnectCount(), "current hop should be disconnected");

        // Cancelling an old request handle must never disconnect a retry's handle.
        UpdateCancellation oldRequest = new UpdateCancellation();
        UpdateCancellation retryRequest = new UpdateCancellation();
        RecordingConnection oldConn = new RecordingConnection();
        RecordingConnection retryConn = new RecordingConnection();
        oldRequest.attach(oldConn);
        retryRequest.attach(retryConn);
        oldRequest.cancel(Runnable::run);
        assertEquals(1L, oldConn.disconnectCount(), "old request connection is disconnected");
        assertEquals(0L, retryConn.disconnectCount(), "retry connection must stay active");
        retryRequest.clear(retryConn);
    }

    private static void abortsStalledResponseCodeImmediately() throws Exception {
        UpdateCancellation cancellation = new UpdateCancellation();
        ExecutorService worker = newDaemonExecutor("test-worker-headers");
        ExecutorService disconnector = newDaemonExecutor("test-disconnector-headers");
        CountDownLatch requestReceived = new CountDownLatch(1);
        CountDownLatch releaseServer = new CountDownLatch(1);

        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            int port = server.getLocalPort();
            Thread serverThread = new Thread(() -> {
                try (Socket client = server.accept()) {
                    readRequestHeaders(client.getInputStream());
                    requestReceived.countDown();
                    releaseServer.await(5, TimeUnit.SECONDS);
                } catch (IOException | InterruptedException ignored) {
                    // Server exits when test finishes.
                }
            }, "test-stalled-header-server");
            serverThread.setDaemon(true);
            serverThread.start();

            AtomicReference<Throwable> workerFailure = new AtomicReference<>();
            Future<?> task = worker.submit(() -> {
                HttpURLConnection connection = null;
                try {
                    connection = (HttpURLConnection) URI.create(
                            "http://127.0.0.1:" + port + "/update.json").toURL().openConnection();
                    cancellation.attach(connection);
                    connection.setConnectTimeout(10_000);
                    connection.setReadTimeout(READ_TIMEOUT_MS);
                    connection.getResponseCode();
                } catch (Throwable t) {
                    workerFailure.set(t);
                } finally {
                    cancellation.clear(connection);
                    if (connection != null) connection.disconnect();
                }
            });

            assertTrue(requestReceived.await(5, TimeUnit.SECONDS),
                    "server should receive HTTP request before cancellation");
            long startNanos = System.nanoTime();
            cancellation.cancel(disconnector);
            task.get(5, TimeUnit.SECONDS);
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);

            assertTrue(workerFailure.get() instanceof IOException,
                    "blocked getResponseCode() must fail with IOException on cancel");
            assertTrue(elapsedMs < MAX_ABORT_LATENCY_MS,
                    "cancel() must unblock stalled response before read timeout, elapsedMs=" + elapsedMs);
        } finally {
            releaseServer.countDown();
            worker.shutdownNow();
            disconnector.shutdownNow();
        }
    }

    private static void readRequestHeaders(InputStream in) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.US_ASCII));
        String line;
        while ((line = reader.readLine()) != null && !line.isEmpty()) {
            // Drain HTTP request headers.
        }
    }

    private static ExecutorService newDaemonExecutor(String name) {
        return Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, name);
            thread.setDaemon(true);
            return thread;
        });
    }

    private static final class RecordingConnection extends HttpURLConnection {
        private final AtomicInteger disconnects = new AtomicInteger();

        RecordingConnection() throws IOException {
            super(URI.create("https://github.com/edompeng/alarm/releases/latest/download/update.json").toURL());
        }

        int disconnectCount() {
            return disconnects.get();
        }

        @Override
        public void disconnect() {
            disconnects.incrementAndGet();
        }

        @Override
        public boolean usingProxy() {
            return false;
        }

        @Override
        public void connect() {}
    }
}
