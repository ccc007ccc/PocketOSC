package io.pocketfbt;

import android.Manifest;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.activity.ComponentActivity;
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission;
import androidx.annotation.OptIn;
import androidx.camera.core.ImageProxy;
import androidx.camera.view.PreviewView;
import androidx.camera.view.TransformExperimental;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.lifecycle.Lifecycle;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import io.pocketfbt.camera.CameraController;
import io.pocketfbt.pose.PoseModels;

@OptIn(markerClass = TransformExperimental.class)
public final class MainActivity extends ComponentActivity implements CameraController.Listener {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicReference<FrameAnalyzer.Frame> latest = new AtomicReference<>();
    private PreviewView preview;
    private PoseOverlay overlay;
    private TextView status, stats, hint, introText;
    private Button lens, model, start, open, close;
    private View intro;
    private EditText address, port, height;
    private ProgressBar progress;
    private SharedPreferences preferences;
    private CameraController camera;
    private List<String> lenses = Collections.emptyList();
    private int selected;
    private PoseModels choice;
    private volatile FrameAnalyzer analyzer;
    private volatile FrameAnalyzer.Source source;
    private volatile TrackingSession session;
    private boolean stickyStatus;
    private boolean settingsNeeded, hasFrame, resumeCamera;
    private long nextStats;

    private final Runnable stalled = () -> {
        stopTracking();
        clearFrame();
        status.setText(R.string.stalled);
    };
    private final androidx.activity.result.ActivityResultLauncher<String> requestCamera =
            registerForActivityResult(new RequestPermission(), granted -> {
                if (granted) openCamera();
                else {
                    introText.setText(R.string.permission);
                    if (!shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
                        open.setText(R.string.open_settings);
                        settingsNeeded = true;
                    }
                }
            });
    private final androidx.activity.result.ActivityResultLauncher<String> requestLocal =
            registerForActivityResult(new RequestPermission(), granted -> {
                if (granted && hasFrame && camera != null) begin();
                else if (!granted) showError(getString(R.string.local_permission));
            });

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        setContentView(R.layout.activity_main);
        layoutPanel();
        preferences = getSharedPreferences("pocketfbt", MODE_PRIVATE);
        preview = findViewById(R.id.preview);
        preview.setImplementationMode(PreviewView.ImplementationMode.COMPATIBLE);
        overlay = findViewById(R.id.overlay);
        status = findViewById(R.id.status);
        stats = findViewById(R.id.stats);
        hint = findViewById(R.id.hint);
        progress = findViewById(R.id.progress);
        start = findViewById(R.id.start);
        intro = findViewById(R.id.intro);
        introText = findViewById(R.id.introText);
        open = findViewById(R.id.open);
        close = findViewById(R.id.camera);
        lens = findViewById(R.id.lens);
        model = findViewById(R.id.model);
        address = findViewById(R.id.address);
        port = findViewById(R.id.port);
        height = findViewById(R.id.height);
        address.setText(preferences.getString("address", ""));
        height.setText(preferences.getString("height", ""));
        port.setText(preferences.getString("port", "9000"));
        choice = PoseModels.FULL;
        for (var item : PoseModels.available()) {
            if (item.name().equals(preferences.getString("model", ""))) choice = item;
        }
        model.setText(choice.label);
        analyzer = new FrameAnalyzer(this);
        address.addTextChangedListener(new TextWatcher() {
            @Override public void afterTextChanged(Editable text) { controls(); }
            @Override public void beforeTextChanged(CharSequence s, int i, int n, int c) {}
            @Override public void onTextChanged(CharSequence s, int i, int n, int c) {}
        });
        open.setOnClickListener(v -> {
            if (granted(Manifest.permission.CAMERA)) openCamera();
            else if (settingsNeeded) startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
            else requestCamera.launch(Manifest.permission.CAMERA);
        });
        close.setOnClickListener(v -> closeCamera());
        lens.setOnClickListener(v -> chooseLens());
        model.setOnClickListener(v -> chooseModel());
        start.setOnClickListener(v -> {
            if (session == null) begin();
            else { stopTracking(); status.setText(R.string.instruction); }
        });
        resumeCamera = state != null && state.getBoolean("camera");
        controls();
    }

    private void layoutPanel() {
        LinearLayout root = findViewById(R.id.root);
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            var edges = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout() | WindowInsetsCompat.Type.ime());
            view.setPadding(edges.left, edges.top, edges.right, edges.bottom);
            return insets;
        });
        var config = getResources().getConfiguration();
        if (config.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            root.setOrientation(LinearLayout.HORIZONTAL);
            findViewById(R.id.viewfinder).setLayoutParams(new LinearLayout.LayoutParams(0, -1, 1));
            int panelWidth = Math.round(Math.min(390, config.screenWidthDp / 2f) * getResources().getDisplayMetrics().density);
            findViewById(R.id.panel).setLayoutParams(new LinearLayout.LayoutParams(panelWidth, -1));
        }
    }

    private boolean granted(String permission) {
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private void openCamera() {
        if (camera != null || !granted(Manifest.permission.CAMERA)) return;
        resumeCamera = true;
        intro.setVisibility(View.GONE);
        close.setVisibility(View.VISIBLE);
        status.setText(R.string.loading);
        camera = new CameraController(this, preview, this);
        camera.start();
        preview.setKeepScreenOn(true);
    }

    private void closeCamera() {
        resumeCamera = false;
        if (camera == null) return;
        var old = camera;
        camera = null;
        source = null;
        stopTracking();
        old.afterFrame(analyzer::close);
        old.close();
        analyzer = new FrameAnalyzer(this);
        lenses = Collections.emptyList();
        lens.setText(R.string.automatic);
        status.setText(R.string.setup);
        clearFrame();
        close.setVisibility(View.GONE);
        intro.setVisibility(View.VISIBLE);
        preview.setKeepScreenOn(false);
    }

    private void chooseLens() {
        if (camera == null || lenses.isEmpty()) return;
        String[] labels = lenses.toArray(new String[lenses.size() + 1]);
        labels[lenses.size()] = getString(R.string.restore);
        new AlertDialog.Builder(this).setTitle(R.string.lens_title)
                .setSingleChoiceItems(labels, selected, (dialog, index) -> {
                    dialog.dismiss();
                    selectLens(index);
                }).show();
    }

    private void chooseModel() {
        var values = PoseModels.available();
        String[] labels = new String[values.length];
        for (int i = 0; i < values.length; i++) labels[i] = values[i].label;
        new AlertDialog.Builder(this).setTitle(R.string.model_title)
                .setSingleChoiceItems(labels, choice.ordinal(), (dialog, index) -> {
                    dialog.dismiss();
                    selectModel(values[index]);
                }).show();
    }

    void selectModel(PoseModels next) {
        if (choice == next) return;
        choice = next;
        preferences.edit().putString("model", choice.name()).apply();
        model.setText(choice.label);
        if (source != null) onLensChanged(source.generation());
    }

    List<String> lensLabels() { return lenses; }

    void selectLens(int index) {
        if (camera == null) return;
        if (index == lenses.size()) camera.resetSelection();
        else camera.select(index);
    }

    private void saveSettings() {
        preferences.edit().putString("height", height.getText().toString())
                .putString("port", port.getText().toString()).putString("address", address.getText().toString()).apply();
    }

    private static int number(EditText input) {
        try { return Integer.parseInt(input.getText().toString()); }
        catch (NumberFormatException e) { return 0; }
    }

    private void begin() {
        if (!hasFrame || session != null || !getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.STARTED)) return;
        hideKeyboard();
        String ip = address.getText().toString().trim();
        try {
            var settings = new TrackingSession.Settings(number(height), ip, ip.isEmpty() ? 9000 : number(port));
            if (!settings.local() && Build.VERSION.SDK_INT >= 37 && !granted(Manifest.permission.ACCESS_LOCAL_NETWORK)) {
                requestLocal.launch(Manifest.permission.ACCESS_LOCAL_NETWORK);
                return;
            }
            saveSettings();
            stickyStatus = false;
            session = new TrackingSession(settings, message -> main.post(() -> {
                if (session == null || session.settings != settings) return;
                stopTracking();
                showError(getString(R.string.send_error, message));
            }));
            status.setText(R.string.instruction);
            controls();
        } catch (IllegalArgumentException error) {
            showError(error.getMessage());
        }
    }

    private void showError(String message) {
        stickyStatus = true;
        status.setText(message);
    }

    private void hideKeyboard() {
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(start.getWindowToken(), 0);
        start.requestFocus();
    }

    private void stopTracking() {
        var old = session;
        session = null;
        if (old != null) old.close();
        progress.setProgress(0);
        controls();
    }

    private void controls() {
        boolean active = session != null;
        address.setEnabled(!active);
        port.setEnabled(!active);
        height.setEnabled(!active);
        lens.setEnabled(camera != null && !lenses.isEmpty());
        lens.setAlpha(lens.isEnabled() ? 1f : 0.5f);
        start.setEnabled(active || hasFrame);
        start.setAlpha(start.isEnabled() ? 1f : 0.45f);
        start.setBackgroundResource(active ? R.drawable.stop : R.drawable.primary);
        start.setText(active ? R.string.stop : address.length() == 0 ? R.string.start : R.string.start_network);
        hint.setText(active ? R.string.switch_warning : R.string.privacy);
    }

    @Override public void onLenses(List<String> names, int index) {
        lenses = names;
        selected = index;
        lens.setText(names.get(index));
        controls();
        Log.i("PocketFBT", "Selected " + names.get(index) + " from " + names);
    }

    @Override public void onStatus(String message) {
        if (!lenses.contains(message) || choice != PoseModels.FIT1) status.setText(message);
    }

    @Override public void onLensChanged(long generation) {
        stopTracking();
        clearFrame();
        source = camera == null ? null : new FrameAnalyzer.Source(generation, choice);
        if (camera != null) {
            status.setText(choice == PoseModels.FIT1 ? R.string.preparing_fit : R.string.loading);
        }
    }

    @Override public void onFrame(ImageProxy image, double focal, long generation, long deliveryNanos) {
        var input = source;
        var tracking = session;
        var worker = analyzer;
        if (input == null || input.generation() != generation || source != input) return;
        worker.analyze(image, focal, input, tracking, deliveryNanos, frame -> {
            if (source != input || frame.session() != session) return;
            if (latest.getAndSet(frame) == null) main.post(this::render);
        }, message -> main.post(() -> {
            if (source != input) return;
            stopTracking();
            clearFrame();
            status.setText(message);
        }));
    }

    private void clearFrame() {
        main.removeCallbacks(stalled);
        latest.set(null);
        overlay.clear();
        stickyStatus = false;
        hasFrame = false;
        nextStats = 0;
        stats.setVisibility(View.GONE);
        controls();
    }

    private void render() {
        var frame = latest.getAndSet(null);
        if (frame == null || source != frame.source() || frame.session() != session) return;
        main.removeCallbacks(stalled);
        main.postDelayed(stalled, 2500);
        var pose = frame.pose();
        if (frame.expired()) overlay.clear();
        else overlay.show(pose, frame.transform(), preview.getOutputTransform());
        long now = SystemClock.uptimeMillis();
        if (!hasFrame && !frame.expired()) {
            hasFrame = true;
            controls();
            Log.i("PocketFBT", "Ready " + choice + " " + pose.width() + "x" + pose.height()
                    + " f=" + Math.round(pose.focalPixels()) + " estimated=" + frame.approximate());
        }
        if (now >= nextStats && hasFrame) {
            nextStats = now + 500;
            stats.setVisibility(View.VISIBLE);
            String info = getString(R.string.status_line, pose.width(), pose.height(), frame.fps(), frame.analysisMs());
            if (frame.deliveryMs() >= 0) info += getString(R.string.delivery, frame.deliveryMs());
            if (session != null) info += getString(R.string.valid, frame.validFps());
            stats.setText(info);
            if (frame.approximate()) hint.setText(R.string.estimated_focal);
        }
        if (frame.expired()) {
            if (frame.result() != null) progress.setProgress((int) (100 * frame.result().progress()));
            if (!stickyStatus) status.setText(R.string.expired);
            return;
        }
        var result = frame.result();
        if (session == null) {
            if (stickyStatus) return;
            String message = getString(pose.joints().isEmpty() ? R.string.empty : R.string.detected);
            if (!message.contentEquals(status.getText())) status.setText(message);
        } else if (result != null) {
            int percent = (int) (100 * result.progress());
            progress.setProgress(percent);
            if (!result.calibrated()) status.setText(percent == 0 ? getString(R.string.instruction)
                    : getString(R.string.calibrating, percent));
            else if (result.trackers() == null) status.setText(R.string.lost);
            else if (session.settings.local()) status.setText(R.string.tracking);
            else status.setText(getString(R.string.sending, session.settings.address(), session.settings.port()));
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putBoolean("camera", resumeCamera);
        super.onSaveInstanceState(state);
    }

    @Override protected void onResume() {
        super.onResume();
        if (granted(Manifest.permission.CAMERA)) {
            settingsNeeded = false;
            open.setText(R.string.open);
            introText.setText(R.string.intro);
            if (resumeCamera) openCamera();
        }
    }

    @Override protected void onStop() {
        saveSettings();
        boolean wasOpen = resumeCamera;
        closeCamera();
        resumeCamera = wasOpen;
        super.onStop();
    }
}
