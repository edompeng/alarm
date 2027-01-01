package com.edom.alarm.ui;

import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertEquals;
import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertFalse;
import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertTrue;

import com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public final class UpdateReleaseTest {
    private static final String APP = "com.edom.alarm";
    private static final String VERSION = "1.0.0-20261226195707";
    private static final String SHA = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

    public static void main(String[] args) {
        System.exit(AlarmDeliveryTestSupport.runSuite("UpdateReleaseTest", UpdateReleaseTest::run));
    }

    private static void run() throws IOException {
        UpdateRelease release = new UpdateRelease(APP, VERSION, 100, 3L, SHA);
        assertTrue(release.isNewerThan(99), "newer build");
        assertFalse(release.isNewerThan(100), "same build");
        assertFalse(release.isNewerThan(101), "never downgrade");
        assertEquals("https://github.com/edompeng/alarm/releases/download/v" + VERSION
                + "/SmartAlarm-v" + VERSION + "-android-universal.apk", release.downloadUrl(),
                "the APK path must be pinned to the checked release");
        invalid(() -> new UpdateRelease("other.app", VERSION, 100, 3, SHA));
        for (Object name : List.of("", "../other", "1/2", "a#b", "a?b", "x".repeat(101), 123)) {
            invalid(() -> new UpdateRelease(APP, name, 100, 3, SHA));
        }
        for (Object code : List.of(-1, 0, 1.01, "100", 2147483648L)) {
            invalid(() -> new UpdateRelease(APP, VERSION, code, 3, SHA));
        }
        for (Object size : List.of(0, -1, 64 * 1024 * 1024 + 1, 3.5, "3")) {
            invalid(() -> new UpdateRelease(APP, VERSION, 100, size, SHA));
        }
        invalid(() -> new UpdateRelease(APP, VERSION, 100, 3, "z".repeat(64)));
        invalid(() -> new UpdateRelease(APP, VERSION, 100, 3, SHA.substring(1)));

        String cdn = "https://release-assets.githubusercontent.com/github-production-release-asset/123/";
        for (String url : List.of(UpdateRelease.MANIFEST, release.downloadUrl(), cdn + "file?token=test",
                UpdateRelease.RELEASES + "download/v" + VERSION + "/update.json")) {
            assertTrue(UpdateRelease.trusted(URI.create(url)), "expected release endpoint");
        }
        for (String url : List.of("http://github.com/edompeng/alarm/releases/latest/download/update.json",
                "file:///other.apk", "https://github.com@other.example/release", cdn + "../../path",
                "https://other.example@github.com/edompeng/alarm/releases/latest/download/update.json",
                "https://github.com:9443/edompeng/alarm/releases/latest/download/update.json",
                "https://github.com/another/alarm/releases/latest/download/update.json",
                "https://release-assets.githubusercontent.com.example/github-production-release-asset/1/",
                UpdateRelease.MANIFEST + "#extra", UpdateRelease.MANIFEST + "?path=other")) {
            assertFalse(UpdateRelease.trusted(URI.create(url)), "reject redirect " + url);
        }

        ByteArrayOutputStream output = new ByteArrayOutputStream();
        List<Integer> progress = new ArrayList<>();
        release.copyVerified(input("abc"), output, progress::add);
        assertEquals("abc", output.toString("UTF-8"), "exact verified content");
        assertEquals(List.of(100), progress, "a complete download reaches 100 percent");
        for (String input : List.of("", "ab", "abcd", "abd")) {
            output.reset();
            invalid(() -> release.copyVerified(input(input), output, progress::add));
            assertTrue(output.size() <= release.sizeBytes, "disk use cannot exceed the declared size");
        }
        Thread.currentThread().interrupt();
        try {
            release.copyVerified(input("abc"), output, progress::add);
            throw new AssertionError("cancelled download must stop");
        } catch (InterruptedIOException expected) {
            assertTrue(Thread.interrupted(), "the caller can still see the cancellation");
        }

        release.verifyStream(input("abc"));
        for (String input : List.of("", "ab", "abcd", "abd")) {
            invalid(() -> release.verifyStream(input(input)));
        }
        byte[] multiChunk = new byte[40 * 1024];
        for (int i = 0; i < multiChunk.length; i++) {
            multiChunk[i] = (byte) (i * 31 + 7);
        }
        UpdateRelease multiChunkRelease = new UpdateRelease(
                APP, VERSION, 100, (long) multiChunk.length, sha256(multiChunk));
        multiChunkRelease.verifyStream(new ByteArrayInputStream(multiChunk));
        byte[] tamperedChunk = multiChunk.clone();
        tamperedChunk[multiChunk.length - 1] ^= 0x01;
        invalid(() -> multiChunkRelease.verifyStream(new ByteArrayInputStream(tamperedChunk)));
        byte[] oversizedChunk = new byte[multiChunk.length + 1];
        System.arraycopy(multiChunk, 0, oversizedChunk, 0, multiChunk.length);
        invalid(() -> multiChunkRelease.verifyStream(new ByteArrayInputStream(oversizedChunk)));
        Thread.currentThread().interrupt();
        try {
            release.verifyStream(input("abc"));
            throw new AssertionError("cancelled stream verification must stop");
        } catch (InterruptedIOException expected) {
            assertTrue(Thread.interrupted(), "the caller can still see the cancellation");
        }
    }

    private static String sha256(byte[] body) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            return String.format(java.util.Locale.ROOT, "%064x",
                    new java.math.BigInteger(1, digest.digest(body)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ByteArrayInputStream input(String body) {
        return new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8));
    }

    private interface Operation {
        void run() throws IOException;
    }

    private static void invalid(Operation operation) throws IOException {
        try {
            operation.run();
            throw new AssertionError("expected a rejected update");
        } catch (UpdateRelease.Invalid expected) {
            // Only validation failures count. Unrelated I/O failures must fail the suite.
        }
    }
}
