package com.edom.alarm.core.scheduler;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.UriPermission;
import android.net.Uri;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/** Android {@link ContentResolver}-backed gateway for persistable ringtone URI permissions. */
public final class AndroidRingtoneUriPermissionGateway
        implements RingtoneUriPermissionManager.PermissionGateway {
    private final Context appContext;

    public AndroidRingtoneUriPermissionGateway(Context context) {
        this.appContext = Objects.requireNonNull(context, "context").getApplicationContext();
    }

    @Override
    public Set<String> persistedReadUris() {
        try {
            ContentResolver resolver = appContext.getContentResolver();
            Set<String> uris = new LinkedHashSet<>();
            for (UriPermission permission : resolver.getPersistedUriPermissions()) {
                if (permission != null && permission.isReadPermission()
                        && permission.getUri() != null) {
                    uris.add(permission.getUri().toString());
                }
            }
            return uris;
        } catch (RuntimeException unavailable) {
            return Collections.emptySet();
        }
    }

    @Override
    public void takePersistableReadPermission(String uriString) {
        Uri uri = Uri.parse(uriString);
        appContext.getContentResolver().takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
    }

    @Override
    public void releasePersistableReadPermission(String uriString) {
        try {
            Uri uri = Uri.parse(uriString);
            appContext.getContentResolver().releasePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (RuntimeException ignored) {
            // Best-effort cleanup; the provider or system may have already revoked the grant.
        }
    }
}
