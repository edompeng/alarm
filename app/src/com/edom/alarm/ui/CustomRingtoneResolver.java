package com.edom.alarm.ui;

import java.util.Collection;

/**
 * Framework-free helpers for resolving custom local audio display names,
 * insertion positions, and missing-URI states in {@link RingtonePickerActivity}.
 */
public final class CustomRingtoneResolver {
    private CustomRingtoneResolver() {}

    /**
     * Resolves a human-readable title for a local audio URI.
     *
     * <p>Prefers a non-blank {@code OpenableColumns.DISPLAY_NAME} value, falls back
     * to extracting the trailing filename segment from {@code lastPathSegment}
     * (stripping directory and SAF volume prefixes such as {@code primary:Music/}),
     * and finally returns {@code fallbackLabel}.
     */
    public static String resolveDisplayName(
            String queriedDisplayName, String lastPathSegment, String fallbackLabel) {
        if (queriedDisplayName != null && !queriedDisplayName.trim().isEmpty()) {
            return queriedDisplayName.trim();
        }
        String fromSegment = extractSegmentName(lastPathSegment);
        if (fromSegment != null) {
            return fromSegment;
        }
        return fallbackLabel == null ? "" : fallbackLabel;
    }

    /**
     * Extracts a clean file or segment name from a URI's last path segment, or
     * returns {@code null} if no meaningful name can be extracted.
     */
    static String extractSegmentName(String lastPathSegment) {
        if (lastPathSegment == null) {
            return null;
        }
        String cleaned = lastPathSegment.trim();
        while (cleaned.endsWith("/")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1).trim();
        }
        if (cleaned.isEmpty()) {
            return null;
        }
        int slash = cleaned.lastIndexOf('/');
        if (slash >= 0) {
            cleaned = cleaned.substring(slash + 1).trim();
        }
        int colon = cleaned.lastIndexOf(':');
        if (colon >= 0) {
            cleaned = cleaned.substring(colon + 1).trim();
        }
        return cleaned.isEmpty() ? null : cleaned;
    }

    /**
     * Returns {@code true} when a previously selected custom URI is not already in
     * the system tone list, is not silent, and is currently readable.
     */
    public static boolean shouldRestoreCustomUri(
            String selectedUri,
            boolean isSilent,
            Collection<String> existingUris,
            boolean isReadable) {
        if (selectedUri == null || selectedUri.isEmpty() || isSilent || !isReadable) {
            return false;
        }
        return existingUris == null || !existingUris.contains(selectedUri);
    }

    /**
     * Returns {@code true} when a non-empty {@code selectedUri} is absent from the
     * loaded tone URIs (for example, because the external file was deleted or its
     * read permission was revoked).
     */
    public static boolean isSelectedUriMissing(
            String selectedUri, Collection<String> availableUris) {
        if (selectedUri == null || selectedUri.isEmpty()) {
            return false;
        }
        return availableUris == null || !availableUris.contains(selectedUri);
    }

    /**
     * Returns the insertion index directly below the default alarm sound entry.
     */
    public static int customToneInsertIndex(int defaultToneIndex, int toneCount) {
        if (toneCount <= 0) {
            return 0;
        }
        int desired = Math.max(0, defaultToneIndex + 1);
        return Math.min(desired, toneCount);
    }
}
