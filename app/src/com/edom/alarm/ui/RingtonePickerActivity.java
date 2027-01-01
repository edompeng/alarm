package com.edom.alarm.ui;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ImageSpan;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.TextView;
import android.widget.Toast;
import com.edom.alarm.R;
import com.edom.alarm.AlarmApplication;
import com.edom.alarm.core.scheduler.AlarmAudioGate;
import com.edom.alarm.core.scheduler.AlarmRingingService;
import com.edom.alarm.core.scheduler.AlarmRingtoneMode;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Lists actual alarm tones on this device. Only an explicit confirmation edits the draft. */
public final class RingtonePickerActivity extends Activity {
    public static final String EXTRA_SELECTED_URI = "extra_selected_uri";
    static final String EXTRA_SELECTED_TITLE = "extra_selected_title";
    static final String EXTRA_REQUIRES_PERSISTABLE_GRANT = "extra_requires_persistable_grant";
    static final int PICK_SOUND = 2001;
    private static final int PICK_LOCAL_AUDIO = 2002;
    private static final long PREVIEW_MS = 5_000L;
    private static final String STATE_PENDING_LOCAL_GRANTS = "pending_local_grants";

    private static final class Tone {
        final String title;
        final Uri uri;
        final boolean isLocalAudio;

        Tone(String title, Uri uri) {
            this(title, uri, false);
        }

        Tone(String title, Uri uri, boolean isLocalAudio) {
            this.title = title;
            this.uri = uri;
            this.isLocalAudio = isLocalAudio;
        }

        @Override public String toString() {
            return title;
        }
    }

    private final List<Tone> tones = new ArrayList<>();
    private final Set<String> pendingLocalGrantUris = new HashSet<>();
    private final Runnable endPreview = this::stopPreview;
    private volatile String selectedUri;
    private volatile String customToneTitle;
    private int defaultToneIndex = 1;
    private ArrayAdapter<Tone> adapter;
    private ListView list;
    private ProgressBar loadingProgress;
    private Button preview;
    private Button confirm;
    private TextView status;
    private Thread loader;
    private AlarmAudioGate audioGate;
    private RingtonePreviewAudioController previewController;
    private int hint = R.string.ringtone_loading;
    private final Runnable playbackChanged = () -> {
        stopPreview();
        updatePlayback();
    };

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(LocalizationManager.wrapContext(base));
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setVolumeControlStream(AudioManager.STREAM_ALARM);
        setContentView(R.layout.activity_ringtone_picker);
        audioGate = AlarmApplication.from(this).audioGate();
        list = findViewById(R.id.ringtone_list);
        loadingProgress = findViewById(R.id.ringtone_loading_progress);
        preview = findViewById(R.id.btn_preview_ringtone);
        confirm = findViewById(R.id.btn_confirm_ringtone);
        status = findViewById(R.id.ringtone_status);
        setConfirmEnabled(false);
        findViewById(R.id.btn_ringtone_back).setOnClickListener(v -> finish());
        previewController = new RingtonePreviewAudioController(
                audioGate,
                this::requestPreviewAudioFocus,
                new RingtonePreviewAudioController.UiCallbacks() {
                    @Override
                    public void onPreviewStarted() {
                        preview.setText(R.string.ringtone_stop);
                    }

                    @Override
                    public void onPreviewStopped() {
                        preview.removeCallbacks(endPreview);
                        preview.setText(audioGate.isRinging()
                                ? R.string.view_active_ring : R.string.ringtone_preview);
                    }

                    @Override
                    public void onFocusDenied() {
                        Toast.makeText(RingtonePickerActivity.this,
                                R.string.ringtone_preview_focus_denied, Toast.LENGTH_SHORT).show();
                    }

                    @Override
                    public void onPreviewError() {
                        Toast.makeText(RingtonePickerActivity.this,
                                R.string.ringtone_preview_error, Toast.LENGTH_SHORT).show();
                    }
                });
        selectedUri = state == null ? getIntent().getStringExtra(EXTRA_SELECTED_URI)
                : state.getString(EXTRA_SELECTED_URI);
        customToneTitle = state == null ? null : state.getString(EXTRA_SELECTED_TITLE);
        if (state == null) {
            if (getIntent().getBooleanExtra(EXTRA_REQUIRES_PERSISTABLE_GRANT, false)
                    && selectedUri != null && !selectedUri.isEmpty()) {
                pendingLocalGrantUris.add(selectedUri);
            }
        } else {
            ArrayList<String> savedGrants = state.getStringArrayList(STATE_PENDING_LOCAL_GRANTS);
            if (savedGrants != null) {
                pendingLocalGrantUris.addAll(savedGrants);
            }
        }
        Button browseButton = findViewById(R.id.btn_browse_ringtone);
        configureAddNewButton(browseButton);
        browseButton.setOnClickListener(v -> openLocalAudioPicker());
        findViewById(R.id.btn_cancel_ringtone).setOnClickListener(v -> finish());
        preview.setOnClickListener(v -> {
            if (audioGate.isRinging()) {
                RingingActivity.openCurrent(this);
                return;
            }
            int position = list.getCheckedItemPosition();
            if (position == ListView.INVALID_POSITION || position < 0
                    || position >= tones.size() || isSilentSelected()) {
                return;
            }
            if (!previewController.isActive()) {
                playPreview(tones.get(position).uri);
            } else {
                stopPreview();
            }
        });
        confirm.setOnClickListener(v -> {
            int position = list.getCheckedItemPosition();
            if (position == ListView.INVALID_POSITION || position < 0 || position >= tones.size()) {
                return;
            }
            Tone tone = tones.get(position);
            String uriString = tone.uri.toString();
            boolean requiresPersistableGrant = pendingLocalGrantUris.contains(uriString);
            Intent result = new Intent()
                    .putExtra(EXTRA_SELECTED_URI, uriString)
                    .putExtra(EXTRA_SELECTED_TITLE, tone.title)
                    .putExtra(EXTRA_REQUIRES_PERSISTABLE_GRANT, requiresPersistableGrant);
            if (requiresPersistableGrant) {
                // Forward the temporary persistable grant to MainActivity so it is persisted
                // only when the user confirms saving the alarm.
                result.setData(tone.uri);
                result.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            }
            setResult(RESULT_OK, result);
            finish();
        });
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= tones.size()) {
                return;
            }
            stopPreview();
            selectedUri = tones.get(position).uri.toString();
            hint = R.string.ringtone_hint;
            if (adapter != null) {
                adapter.notifyDataSetChanged();
            }
            updatePlayback();
        });
        // MediaStore can be slow on large devices. Never query it on the UI thread.
        loader = new Thread(this::loadTones, "AlarmToneList");
        loader.start();
    }

    private void openLocalAudioPicker() {
        stopPreview();
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("audio/*")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(intent, PICK_LOCAL_AUDIO);
        } catch (ActivityNotFoundException unavailable) {
            Toast.makeText(this, R.string.ringtone_picker_unavailable, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != PICK_LOCAL_AUDIO || resultCode != RESULT_OK
                || data == null || data.getData() == null) {
            return;
        }
        Uri uri = data.getData();
        if (!isUriReadable(uri)) {
            Toast.makeText(this, R.string.ringtone_permission_error, Toast.LENGTH_LONG).show();
            return;
        }
        String uriString = uri.toString();
        pendingLocalGrantUris.add(uriString);
        String title = resolveDisplayName(uri);
        stopPreview();
        selectedUri = uriString;
        customToneTitle = title;
        if (adapter != null) {
            int index = findToneIndex(selectedUri);
            if (index < 0) {
                index = CustomRingtoneResolver.customToneInsertIndex(
                        defaultToneIndex, tones.size());
                tones.add(index, new Tone(title, uri, true));
            }
            list.setItemChecked(index, true);
            list.setSelection(index);
            adapter.notifyDataSetChanged();
            hint = R.string.ringtone_hint;
            updatePlayback();
            setConfirmEnabled(true);
        }
    }

    private void loadTones() {
        String initialSelectedUri = selectedUri;
        List<Tone> available = new ArrayList<>();
        Uri silentUri = Uri.parse(AlarmRingingService.SILENT_RINGTONE_URI);
        available.add(new Tone(getString(R.string.ringtone_silent), silentUri));
        Uri defaultUri = Settings.System.DEFAULT_ALARM_ALERT_URI;
        int defaultIndex = defaultUri != null ? available.size() : 0;
        if (defaultUri != null) {
            available.add(new Tone(getString(R.string.default_alarm_sound), defaultUri));
        }
        Set<String> seenUris = new HashSet<>();
        seenUris.add(silentUri.toString());
        if (defaultUri != null) {
            seenUris.add(defaultUri.toString());
        }
        try {
            RingtoneManager manager = new RingtoneManager(getApplicationContext());
            manager.setType(RingtoneManager.TYPE_ALARM);
            try (Cursor cursor = manager.getCursor()) {
                while (cursor != null && cursor.moveToNext()) {
                    if (Thread.currentThread().isInterrupted()) return;
                    String title = cursor.getString(RingtoneManager.TITLE_COLUMN_INDEX);
                    Uri uri = manager.getRingtoneUri(cursor.getPosition());
                    if (title != null && !title.trim().isEmpty() && uri != null
                            && "content".equals(uri.getScheme())
                            && seenUris.add(uri.toString())) {
                        available.add(new Tone(title, uri));
                    }
                }
            }
        } catch (RuntimeException unavailable) {
            // Some system media providers expose only the default alarm URI.
        }
        if (initialSelectedUri != null && !initialSelectedUri.isEmpty()) {
            Uri customUri = Uri.parse(initialSelectedUri);
            boolean readable = customUri != null
                    && !AlarmRingtoneMode.isSilent(initialSelectedUri)
                    && !seenUris.contains(initialSelectedUri)
                    && isUriReadable(customUri);
            if (CustomRingtoneResolver.shouldRestoreCustomUri(
                    initialSelectedUri,
                    AlarmRingtoneMode.isSilent(initialSelectedUri),
                    seenUris,
                    readable)) {
                int insertIndex = CustomRingtoneResolver.customToneInsertIndex(
                        defaultIndex, available.size());
                available.add(insertIndex, new Tone(resolveDisplayName(customUri), customUri, true));
                seenUris.add(initialSelectedUri);
            }
        }
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            defaultToneIndex = defaultIndex;
            tones.clear();
            tones.addAll(available);
            if (selectedUri != null && !selectedUri.isEmpty()
                    && !selectedUri.equals(initialSelectedUri)
                    && !AlarmRingtoneMode.isSilent(selectedUri)
                    && findToneIndex(selectedUri) < 0) {
                Uri pickedUri = Uri.parse(selectedUri);
                String pickedTitle = customToneTitle != null && !customToneTitle.isEmpty()
                        ? customToneTitle : resolveDisplayName(pickedUri);
                int insertIndex = CustomRingtoneResolver.customToneInsertIndex(
                        defaultIndex, tones.size());
                tones.add(insertIndex, new Tone(pickedTitle, pickedUri, true));
            }
            adapter = createToneAdapter();
            list.setAdapter(adapter);
            int selected = Math.min(defaultIndex, tones.size() - 1);
            if (selectedUri != null && !selectedUri.isEmpty()) {
                int matched = findToneIndex(selectedUri);
                if (matched >= 0) {
                    selected = matched;
                }
            }
            list.setItemChecked(selected, true);
            list.setSelection(selected);
            adapter.notifyDataSetChanged();
            List<String> loadedUris = new ArrayList<>(tones.size());
            for (Tone tone : tones) {
                loadedUris.add(tone.uri.toString());
            }
            boolean missing = CustomRingtoneResolver.isSelectedUriMissing(selectedUri, loadedUris);
            boolean hasOnlyDefault = tones.size() <= defaultIndex + 1;
            hint = missing ? R.string.ringtone_missing
                    : hasOnlyDefault ? R.string.ringtone_default_only : R.string.ringtone_hint;
            loadingProgress.setVisibility(View.GONE);
            updatePlayback();
            setConfirmEnabled(!tones.isEmpty());
        });
    }

    private int findToneIndex(String uriString) {
        if (uriString == null || uriString.isEmpty()) {
            return -1;
        }
        for (int i = 0; i < tones.size(); i++) {
            if (tones.get(i).uri.toString().equals(uriString)) {
                return i;
            }
        }
        return -1;
    }

    private boolean isUriReadable(Uri uri) {
        if (uri == null || uri.getScheme() == null) {
            return false;
        }
        try (AssetFileDescriptor afd = getContentResolver().openAssetFileDescriptor(uri, "r")) {
            return afd != null;
        } catch (IOException | RuntimeException unavailable) {
            return false;
        }
    }

    private void configureAddNewButton(Button button) {
        String label = getString(R.string.ringtone_browse_local);
        button.setContentDescription(label);
        Drawable icon = getDrawable(R.drawable.ic_music_add);
        if (icon == null) {
            button.setText(label);
            return;
        }
        int iconSize = Math.round(20f * getResources().getDisplayMetrics().density);
        icon.setBounds(0, 0, iconSize, iconSize);
        SpannableStringBuilder text = new SpannableStringBuilder("  " + label);
        text.setSpan(new ImageSpan(icon, ImageSpan.ALIGN_CENTER), 0, 1,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        button.setText(text);
    }

    private ArrayAdapter<Tone> createToneAdapter() {
        int selectedBg = getColor(R.color.ringtone_selected_bg);
        return new ArrayAdapter<Tone>(this, R.layout.item_ringtone_option, tones) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                View row = convertView;
                if (row == null) {
                    row = LayoutInflater.from(getContext())
                            .inflate(R.layout.item_ringtone_option, parent, false);
                }
                Tone tone = getItem(position);
                TextView titleView = row.findViewById(R.id.ringtone_item_title);
                TextView subtitleView = row.findViewById(R.id.ringtone_item_subtitle);
                RadioButton radio = row.findViewById(R.id.ringtone_item_radio);
                if (tone != null) {
                    titleView.setText(tone.title);
                    subtitleView.setVisibility(tone.isLocalAudio ? View.VISIBLE : View.GONE);
                }
                boolean checked = list.isItemChecked(position);
                radio.setChecked(checked);
                row.setBackgroundColor(checked ? selectedBg : Color.TRANSPARENT);
                return row;
            }
        };
    }

    private String resolveDisplayName(Uri uri) {
        String queriedName = null;
        if (uri != null) {
            try (Cursor cursor = getContentResolver().query(
                    uri, new String[] { OpenableColumns.DISPLAY_NAME }, null, null, null)) {
                if (cursor != null && cursor.moveToFirst()) {
                    int nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    if (nameIndex >= 0) {
                        queriedName = cursor.getString(nameIndex);
                    }
                }
            } catch (RuntimeException ignored) {
                // Fall back to the URI segment or generic label below.
            }
        }
        return CustomRingtoneResolver.resolveDisplayName(
                queriedName,
                uri == null ? null : uri.getLastPathSegment(),
                getString(R.string.ringtone_custom_audio));
    }

    private boolean isSilentSelected() {
        int position = list.getCheckedItemPosition();
        return position != ListView.INVALID_POSITION && position >= 0 && position < tones.size()
                && AlarmRingtoneMode.isSilent(tones.get(position).uri.toString());
    }

    private static AudioAttributes previewAudioAttributes() {
        return new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
    }

    private static RingtonePreviewAudioController.FocusChange mapFocusChange(int focusChange) {
        switch (focusChange) {
            case AudioManager.AUDIOFOCUS_LOSS:
                return RingtonePreviewAudioController.FocusChange.LOSS;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
                return RingtonePreviewAudioController.FocusChange.LOSS_TRANSIENT;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK:
                return RingtonePreviewAudioController.FocusChange.LOSS_TRANSIENT_CAN_DUCK;
            case AudioManager.AUDIOFOCUS_GAIN:
                return RingtonePreviewAudioController.FocusChange.GAIN;
            default:
                return null;
        }
    }

    private RingtonePreviewAudioController.FocusSession requestPreviewAudioFocus(
            RingtonePreviewAudioController.FocusChangeListener listener) {
        AudioManager manager = getSystemService(AudioManager.class);
        if (manager == null) {
            return null;
        }
        AudioManager.OnAudioFocusChangeListener androidListener = focusChange -> {
            RingtonePreviewAudioController.FocusChange mapped = mapFocusChange(focusChange);
            if (mapped != null) {
                runOnUiThread(() -> listener.onFocusChange(mapped));
            }
        };
        AudioFocusRequest request = new AudioFocusRequest.Builder(
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(previewAudioAttributes())
                .setAcceptsDelayedFocusGain(false)
                .setOnAudioFocusChangeListener(androidListener)
                .build();
        try {
            int result = manager.requestAudioFocus(request);
            if (result != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                return null;
            }
        } catch (RuntimeException unavailable) {
            return null;
        }
        return () -> {
            AudioManager currentManager = getSystemService(AudioManager.class);
            if (currentManager != null) {
                try {
                    currentManager.abandonAudioFocusRequest(request);
                } catch (RuntimeException ignored) {
                    // Best-effort cleanup during preview teardown.
                }
            }
        };
    }

    private void playPreview(Uri uri) {
        AudioAttributes attributes = previewAudioAttributes();
        previewController.start(sessionId -> {
            MediaPlayer mediaPlayer = new MediaPlayer();
            try {
                mediaPlayer.setAudioAttributes(attributes);
                mediaPlayer.setVolume(0.5f, 0.5f);
                mediaPlayer.setDataSource(this, uri);
                mediaPlayer.setOnPreparedListener(ready -> {
                    if (!previewController.canStartPrepared(sessionId)) {
                        return;
                    }
                    try {
                        ready.start();
                        preview.postDelayed(endPreview, PREVIEW_MS);
                    } catch (IllegalStateException failed) {
                        previewController.failSession(sessionId);
                    }
                });
                mediaPlayer.setOnErrorListener((failed, what, extra) -> {
                    previewController.failSession(sessionId);
                    return true;
                });
                mediaPlayer.setOnCompletionListener(
                        done -> previewController.completeSession(sessionId));
                mediaPlayer.prepareAsync();
                return mediaPlayer::release;
            } catch (IOException | RuntimeException unavailable) {
                try {
                    mediaPlayer.release();
                } catch (RuntimeException ignored) {
                    // Best-effort cleanup if setup fails before registration.
                }
                throw unavailable;
            }
        });
    }

    private void stopPreview() {
        if (previewController != null) {
            previewController.stop();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString(EXTRA_SELECTED_URI, selectedUri);
        out.putString(EXTRA_SELECTED_TITLE, customToneTitle);
        out.putStringArrayList(STATE_PENDING_LOCAL_GRANTS, new ArrayList<>(pendingLocalGrantUris));
    }

    private void setConfirmEnabled(boolean enabled) {
        confirm.setEnabled(enabled);
        confirm.setAlpha(enabled ? 1f : 0.45f);
    }

    private void updatePlayback() {
        boolean ringing = audioGate.isRinging();
        status.setText(ringing ? R.string.ringtone_busy : hint);
        preview.setText(ringing ? R.string.view_active_ring : R.string.ringtone_preview);
        boolean canPreview = ringing || (!tones.isEmpty() && !isSilentSelected());
        preview.setEnabled(canPreview);
        preview.setAlpha(canPreview ? 1f : 0.45f);
        confirm.setAlpha(confirm.isEnabled() ? 1f : 0.45f);
    }

    @Override
    protected void onResume() {
        super.onResume();
        audioGate.observe(playbackChanged);
    }

    @Override
    protected void onPause() {
        audioGate.remove(playbackChanged);
        stopPreview();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        loader.interrupt();
        super.onDestroy();
    }
}
