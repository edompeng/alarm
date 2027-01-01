package com.edom.alarm.ui;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.URI;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.function.IntConsumer;

/** Contract shared with scripts/package_releases.sh. Never accept a download URL from JSON. */
final class UpdateRelease {
    static final String RELEASES = "https://github.com/edompeng/alarm/releases/";
    static final String MANIFEST = RELEASES + "latest/download/update.json";
    static final int MAX_MANIFEST_BYTES = 16 * 1024;
    private static final long MAX_APK_BYTES = 64 * 1024 * 1024;
    private static final String VERSION = "[0-9A-Za-z][0-9A-Za-z._+-]{0,99}";

    static final class Invalid extends IOException {}

    final String versionName;
    final long versionCode;
    final long sizeBytes;
    final String sha256;

    UpdateRelease(Object packageName, Object name, Object code, Object size, Object hash) throws Invalid {
        if (!"com.edom.alarm".equals(packageName) || !(name instanceof String)
                || !((String) name).matches(VERSION) || !(hash instanceof String)
                || !((String) hash).matches("[0-9a-f]{64}")) {
            throw new Invalid();
        }
        versionName = (String) name;
        versionCode = positiveInteger(code, Integer.MAX_VALUE);
        sizeBytes = positiveInteger(size, MAX_APK_BYTES);
        sha256 = (String) hash;
    }

    private static long positiveInteger(Object value, long maximum) throws Invalid {
        if (!(value instanceof Integer || value instanceof Long)) throw new Invalid();
        long number = ((Number) value).longValue();
        if (number <= 0 || number > maximum) throw new Invalid();
        return number;
    }

    boolean isNewerThan(long installedCode) {
        return versionCode > installedCode;
    }

    String fileName() {
        return "SmartAlarm-v" + versionName + "-android-universal.apk";
    }

    String downloadUrl() {
        return RELEASES + "download/v" + versionName + "/" + fileName();
    }

    static boolean trusted(URI uri) {
        if (!"https".equals(uri.getScheme()) || uri.getUserInfo() != null
                || uri.getFragment() != null || uri.getPort() != -1) return false;
        String path = uri.getRawPath();
        if ("github.com".equals(uri.getRawAuthority())) {
            return uri.getRawQuery() == null && (MANIFEST.equals(uri.toString())
                    || path.matches("/edompeng/alarm/releases/download/v" + VERSION
                    + "/(update\\.json|SmartAlarm-v" + VERSION + "-android-universal\\.apk)"));
        }
        // GitHub issues temporary signed URLs for release assets.
        return ("release-assets.githubusercontent.com".equals(uri.getRawAuthority())
                || "objects.githubusercontent.com".equals(uri.getRawAuthority()))
                && path.startsWith("/github-production-release-asset/")
                && path.equals(uri.normalize().getRawPath());
    }

    void copyVerified(InputStream in, OutputStream out, IntConsumer progress) throws IOException {
        streamVerified(in, out, progress);
    }

    void verifyStream(InputStream in) throws IOException {
        streamVerified(in, null, null);
    }

    private void streamVerified(InputStream in, OutputStream out, IntConsumer progress)
            throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        byte[] buffer = new byte[16 * 1024];
        long total = 0;
        int lastPercent = -1;
        for (;;) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            int read = in.read(buffer);
            if (read == -1) break;
            total += read;
            if (total > sizeBytes) throw new Invalid();
            if (out != null) out.write(buffer, 0, read);
            digest.update(buffer, 0, read);
            if (progress != null) {
                int percent = (int) (total * 100 / sizeBytes);
                if (percent != lastPercent) progress.accept(percent);
                lastPercent = percent;
            }
        }
        String actual = String.format(Locale.ROOT, "%064x", new BigInteger(1, digest.digest()));
        if (total != sizeBytes || !actual.equals(sha256)) throw new Invalid();
    }
}
