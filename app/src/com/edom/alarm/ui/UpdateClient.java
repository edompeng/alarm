package com.edom.alarm.ui;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.function.IntConsumer;
import org.json.JSONException;
import org.json.JSONObject;

/** Blocking I/O, only called by the serial updates worker. */
final class UpdateClient {
    static final class DifferentSigner extends IOException {}

    private final Context app;
    private final File pending;
    private final SharedPreferences preferences;

    UpdateClient(Context app, SharedPreferences preferences) {
        this.app = app;
        this.preferences = preferences;
        // A single private staging file bounds leftover data even after process death.
        pending = new File(app.getCacheDir(), "alarm-update.apk");
    }

    UpdateRelease check(UpdateCancellation cancellation) throws IOException {
        HttpURLConnection connection = open(UpdateRelease.MANIFEST, cancellation);
        try (InputStream in = connection.getInputStream()) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[2048];
            int count;
            while ((count = in.read(buffer)) != -1) {
                cancellation.checkCancelled();
                if (bytes.size() + count > UpdateRelease.MAX_MANIFEST_BYTES) {
                    throw new UpdateRelease.Invalid();
                }
                bytes.write(buffer, 0, count);
            }
            cancellation.checkCancelled();
            JSONObject json = new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
            return new UpdateRelease(json.get("packageName"), json.get("versionName"),
                    json.get("versionCode"), json.get("sizeBytes"), json.get("sha256"));
        } catch (JSONException e) {
            throw new UpdateRelease.Invalid();
        } finally {
            cancellation.clear(connection);
            connection.disconnect();
        }
    }

    void download(UpdateRelease release, IntConsumer progress, UpdateCancellation cancellation) throws IOException {
        HttpURLConnection connection = open(release.downloadUrl(), cancellation);
        try (InputStream in = connection.getInputStream();
                OutputStream out = new FileOutputStream(pending)) {
            release.copyVerified(in, out, progress);
        } finally {
            cancellation.clear(connection);
            connection.disconnect();
        }
    }

    private static HttpURLConnection open(String address, UpdateCancellation cancellation) throws IOException {
        URI uri = URI.create(address);
        for (int redirects = 0; redirects <= 4; redirects++) {
            cancellation.checkCancelled();
            if (!UpdateRelease.trusted(uri)) throw new UpdateRelease.Invalid();
            HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
            boolean connected = false;
            try {
                cancellation.attach(connection);
                connection.setInstanceFollowRedirects(false);
                connection.setUseCaches(false);
                connection.setConnectTimeout(10000);
                connection.setReadTimeout(15000);
                connection.setRequestProperty("User-Agent", "SmartAlarm-Android");
                connection.setRequestProperty("Accept-Encoding", "identity");
                int code = connection.getResponseCode();
                if (code == HttpURLConnection.HTTP_OK) {
                    connected = true;
                    return connection;
                }
                String location = connection.getHeaderField("Location");
                if (location == null || !(code == 301 || code == 302 || code == 303
                        || code == 307 || code == 308)) throw new IOException("Release unavailable");
                uri = uri.resolve(location);
            } catch (IllegalArgumentException e) {
                throw new UpdateRelease.Invalid();
            } finally {
                if (!connected) {
                    cancellation.clear(connection);
                    connection.disconnect();
                }
            }
        }
        throw new UpdateRelease.Invalid();
    }

    void verifyPackage(UpdateRelease release) throws UpdateRelease.Invalid, DifferentSigner {
        PackageManager pm = app.getPackageManager();
        PackageInfo archive = pm.getPackageArchiveInfo(pending.getPath(), PackageManager.GET_SIGNING_CERTIFICATES);
        PackageInfo installed;
        try {
            installed = pm.getPackageInfo(app.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
        } catch (PackageManager.NameNotFoundException e) {
            throw new UpdateRelease.Invalid();
        }
        if (archive == null || archive.applicationInfo == null || archive.signingInfo == null
                || installed.signingInfo == null || !installed.packageName.equals(archive.packageName)
                || !release.versionName.equals(archive.versionName)
                || archive.getLongVersionCode() != release.versionCode
                || !release.isNewerThan(installed.getLongVersionCode())
                || (archive.applicationInfo.flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            throw new UpdateRelease.Invalid();
        }
        Signature[] local = installed.signingInfo.getApkContentsSigners();
        Signature[] remote = archive.signingInfo.getApkContentsSigners();
        if (local == null || remote == null || local.length != 1 || remote.length != 1
                || !local[0].equals(remote[0])) throw new DifferentSigner();
    }

    String save(UpdateRelease release) throws IOException {
        ContentResolver resolver = app.getContentResolver();
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, release.fileName());
        values.put(MediaStore.MediaColumns.MIME_TYPE, "application/vnd.android.package-archive");
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri target = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        if (target == null) throw new IOException("Cannot create download");
        boolean published = false;
        try {
            try (OutputStream out = resolver.openOutputStream(target)) {
                if (out == null || Files.copy(pending.toPath(), out) != release.sizeBytes) {
                    throw new IOException("Cannot save download");
                }
            }
            values.clear();
            values.put(MediaStore.MediaColumns.IS_PENDING, 0);
            if (resolver.update(target, values, null, null) != 1) throw new IOException("Cannot publish");
            published = true;
            preferences.edit().putLong("saved_id", ContentUris.parseId(target))
                    .putString("saved_sha256", release.sha256)
                    .putLong("saved_version_code", release.versionCode)
                    .putString("saved_version_name", release.versionName)
                    .apply();
            // Duplicate names receive their final suffix only after IS_PENDING is cleared.
            String name = displayName(target, 0);
            return name == null ? release.fileName() : name;
        } finally {
            if (!published) resolver.delete(target, null, null);
        }
    }

    String findSaved(UpdateRelease release) {
        long id = preferences.getLong("saved_id", -1);
        if (id < 0 || !release.sha256.equals(preferences.getString("saved_sha256", null))
                || preferences.getLong("saved_version_code", -1) != release.versionCode
                || !release.versionName.equals(preferences.getString("saved_version_name", null))) {
            return null;
        }
        Uri uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id);
        // The user can move, replace or delete a public download. Stream-verify its bytes directly.
        try {
            String name = displayName(uri, release.sizeBytes);
            if (name == null) return null;
            try (InputStream in = app.getContentResolver().openInputStream(uri)) {
                if (in == null) return null;
                release.verifyStream(in);
            }
            return name;
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
    }

    private String displayName(Uri target, long expectedSize) {
        String[] columns = {
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.IS_PENDING,
        };
        try (Cursor cursor = app.getContentResolver().query(target, columns, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()
                    && (Environment.DIRECTORY_DOWNLOADS + "/").equals(cursor.getString(1))) {
                if (!cursor.isNull(3) && cursor.getInt(3) != 0) return null;
                if (expectedSize > 0 && !cursor.isNull(2)) {
                    long reportedSize = cursor.getLong(2);
                    if (reportedSize > 0 && reportedSize != expectedSize) return null;
                }
                return cursor.getString(0);
            }
        } catch (RuntimeException ignored) {
            // The file was published even if a provider cannot supply the display name.
        }
        return null;
    }

    void discard() {
        pending.delete();
    }
}
