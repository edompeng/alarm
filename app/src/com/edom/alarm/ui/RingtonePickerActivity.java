package com.edom.alarm.ui;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import com.edom.alarm.R;
import com.edom.alarm.AlarmApplication;
import com.edom.alarm.core.scheduler.AlarmAudioGate;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Lists actual alarm tones on this device. Only an explicit confirmation edits the draft. */
public final class RingtonePickerActivity extends Activity {
    public static final String EXTRA_SELECTED_URI = "extra_selected_uri";
    static final String EXTRA_SELECTED_TITLE = "extra_selected_title";
    static final int PICK_SOUND = 2001;
    private static final long PREVIEW_MS = 5_000L;

    private static final class Tone {
        final String title;
        final Uri uri;

        Tone(String title, Uri uri) {
            this.title = title;
            this.uri = uri;
        }

        @Override public String toString() {
            return title;
        }
    }

    private final List<Tone> tones = new ArrayList<>();
    private final Runnable endPreview = this::stopPreview;
    private String selectedUri;
    private ListView list;
    private Button preview;
    private Button confirm;
    private TextView status;
    private MediaPlayer player;
    private Thread loader;
    private AlarmAudioGate audioGate;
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
        setContentView(R.layout.activity_ringtone_picker);
        audioGate = AlarmApplication.from(this).audioGate();
        list = findViewById(R.id.ringtone_list);
        preview = findViewById(R.id.btn_preview_ringtone);
        confirm = findViewById(R.id.btn_confirm_ringtone);
        status = findViewById(R.id.ringtone_status);
        selectedUri = state == null ? getIntent().getStringExtra(EXTRA_SELECTED_URI)
                : state.getString(EXTRA_SELECTED_URI);
        findViewById(R.id.btn_cancel_ringtone).setOnClickListener(v -> finish());
        preview.setOnClickListener(v -> {
            if (audioGate.isRinging()) {
                RingingActivity.openCurrent(this);
                return;
            }
            if (player == null) {
                playPreview(tones.get(list.getCheckedItemPosition()).uri);
            } else {
                stopPreview();
            }
        });
        confirm.setOnClickListener(v -> {
            Tone tone = tones.get(list.getCheckedItemPosition());
            setResult(RESULT_OK, new Intent()
                    .putExtra(EXTRA_SELECTED_URI, tone.uri.toString())
                    .putExtra(EXTRA_SELECTED_TITLE, tone.title));
            finish();
        });
        list.setOnItemClickListener((parent, view, position, id) -> {
            stopPreview();
            selectedUri = tones.get(position).uri.toString();
            hint = R.string.ringtone_hint;
            updatePlayback();
        });
        // MediaStore can be slow on large devices. Never query it on the UI thread.
        loader = new Thread(this::loadTones, "AlarmToneList");
        loader.start();
    }

    private void loadTones() {
        List<Tone> available = new ArrayList<>();
        Uri defaultUri = Settings.System.DEFAULT_ALARM_ALERT_URI;
        available.add(new Tone(getString(R.string.default_alarm_sound), defaultUri));
        Set<Uri> seen = new HashSet<>();
        seen.add(defaultUri);
        try {
            RingtoneManager manager = new RingtoneManager(getApplicationContext());
            manager.setType(RingtoneManager.TYPE_ALARM);
            try (Cursor cursor = manager.getCursor()) {
                while (cursor != null && cursor.moveToNext()) {
                    if (Thread.currentThread().isInterrupted()) return;
                    String title = cursor.getString(RingtoneManager.TITLE_COLUMN_INDEX);
                    Uri uri = manager.getRingtoneUri(cursor.getPosition());
                    if (title != null && !title.trim().isEmpty() && uri != null
                            && "content".equals(uri.getScheme()) && seen.add(uri)) {
                        available.add(new Tone(title, uri));
                    }
                }
            }
        } catch (RuntimeException unavailable) {
            // Some system media providers expose only the default alarm URI.
        }
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            tones.addAll(available);
            list.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_single_choice, tones));
            int selected = 0;
            for (int i = 0; i < tones.size(); i++) {
                if (tones.get(i).uri.toString().equals(selectedUri)) {
                    selected = i;
                    break;
                }
            }
            list.setItemChecked(selected, true);
            list.setSelection(selected);
            boolean missing = selectedUri != null && !selectedUri.isEmpty()
                    && !tones.get(selected).uri.toString().equals(selectedUri);
            hint = missing ? R.string.ringtone_missing
                    : tones.size() == 1 ? R.string.ringtone_default_only : R.string.ringtone_hint;
            updatePlayback();
            confirm.setEnabled(true);
        });
    }

    private void playPreview(Uri uri) {
        try {
            player = new MediaPlayer();
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
            player.setVolume(0.5f, 0.5f);
            player.setDataSource(this, uri);
            player.setOnPreparedListener(ready -> {
                if (ready == player) {
                    try {
                        ready.start();
                        preview.postDelayed(endPreview, PREVIEW_MS);
                    } catch (IllegalStateException failed) {
                        previewFailed();
                    }
                }
            });
            player.setOnErrorListener((failed, what, extra) -> {
                if (failed == player) previewFailed();
                return true;
            });
            player.setOnCompletionListener(done -> {
                if (done == player) stopPreview();
            });
            preview.setText(R.string.ringtone_stop);
            player.prepareAsync();
        } catch (IOException | RuntimeException unavailable) {
            previewFailed();
        }
    }

    private void previewFailed() {
        stopPreview();
        Toast.makeText(this, R.string.ringtone_preview_error, Toast.LENGTH_SHORT).show();
    }

    private void stopPreview() {
        preview.removeCallbacks(endPreview);
        if (player != null) {
            MediaPlayer old = player;
            player = null;
            try {
                old.release();
            } catch (RuntimeException ignored) {
                // A failed preview cleanup must never interrupt a real alarm.
            }
        }
        preview.setText(R.string.ringtone_preview);
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString(EXTRA_SELECTED_URI, selectedUri);
    }

    private void updatePlayback() {
        status.setText(audioGate.isRinging() ? R.string.ringtone_busy : hint);
        preview.setText(audioGate.isRinging() ? R.string.view_active_ring : R.string.ringtone_preview);
        preview.setEnabled(!tones.isEmpty() || audioGate.isRinging());
        preview.setAlpha(preview.isEnabled() ? 1f : 0.45f);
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
