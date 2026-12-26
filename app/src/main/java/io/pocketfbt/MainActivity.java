package io.pocketfbt;

import android.Manifest;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.net.Uri;
import android.hardware.display.DisplayManager;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import io.pocketfbt.core.Joint;
import io.pocketfbt.core.TrackingFrame;
import io.pocketfbt.solve.PoseSolver.Smoothing;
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
import androidx.camera.core.ImageProxy;
import androidx.camera.view.PreviewView;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.lifecycle.Lifecycle;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import io.pocketfbt.camera.CameraController;
import io.pocketfbt.pose.PoseModels;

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
    String settingsName = "pocketfbt";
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
    private Button smoothing, web, pointButton;
    private static final int[] MODES = {3, 5, 6};
    private int pointCount = 5;
    private String[] trackerNames;
    private Smoothing profile = Smoothing.STABLE;
    private String[] profiles;
    private int outputMask;
    RemotePanel remote;
    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override public void onDisplayChanged(int id) { rotationChanged(); }
        @Override public void onDisplayAdded(int id) { }
        @Override public void onDisplayRemoved(int id) { }
    };
    private final androidx.activity.result.ActivityResultLauncher<String> requestWeb =
            registerForActivityResult(new RequestPermission(), granted -> {
                if (granted && camera != null) remote.openWifi();
                else if (!granted) showError(getString(R.string.local_permission));
            });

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
        preferences = getSharedPreferences(settingsName, MODE_PRIVATE);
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
        smoothing = findViewById(R.id.smoothing);
        pointButton = findViewById(R.id.points);
        trackerNames = getResources().getStringArray(R.array.tracker_names);
        String savedPoints = preferences.getString("trackingPoints", "5");
        for (int n : MODES) if (Integer.toString(n).equals(savedPoints)) pointCount = n;
        pointButton.setText(getString(R.string.point_label, pointCount));
        pointButton.setOnClickListener(v -> new AlertDialog.Builder(this).setTitle(R.string.point_title)
                .setSingleChoiceItems(R.array.point_modes, pointCount == 3 ? 0 : pointCount == 5 ? 1 : 2,
                        (dialog, index) -> { dialog.dismiss(); if (session == null) setPoints(MODES[index]); }).show());
        web = findViewById(R.id.remote);
        remote = new RemotePanel(web, findViewById(R.id.remoteInfo), this::dispatch);
        profiles = getResources().getStringArray(R.array.profiles);
        for (Smoothing mode : Smoothing.values()) {
            if (mode.name().equals(preferences.getString("smoothing", ""))) profile = mode;
        }
        smoothing.setText(getString(R.string.smoothing, profiles[profile.ordinal()]));
        smoothing.setOnClickListener(v -> new AlertDialog.Builder(this).setTitle(R.string.smooth_title)
                .setSingleChoiceItems(profiles, profile.ordinal(), (dialog, index) -> {
                    dialog.dismiss();
                    smooth(Smoothing.values()[index]);
                }).show());
        web.setOnClickListener(v -> {
            if (remote.enabled()) { remote.close(); return; }
            new AlertDialog.Builder(this).setTitle(R.string.remote).setMessage(R.string.remote_confirm)
                    .setNegativeButton(android.R.string.cancel, null).setPositiveButton(R.string.enable, (d, i) -> {
                        if (camera == null) return;
                        if (Build.VERSION.SDK_INT >= 37 && !granted(Manifest.permission.ACCESS_LOCAL_NETWORK))
                            requestWeb.launch(Manifest.permission.ACCESS_LOCAL_NETWORK);
                        else remote.openWifi();
                    }).show();
        });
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
        } else {
            root.setOrientation(LinearLayout.VERTICAL);
            findViewById(R.id.viewfinder).setLayoutParams(new LinearLayout.LayoutParams(-1, 0, 1));
            findViewById(R.id.panel).setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
        }
    }

    @Override protected void onStart() {
        super.onStart();
        getSystemService(DisplayManager.class).registerDisplayListener(displayListener, main);
    }

    @Override public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        layoutPanel();
        preview.post(this::rotationChanged);
    }

    private void rotationChanged() {
        if (camera != null && camera.updateRotation()) status.setText(R.string.rotation_note);
    }

    private void setPoints(int count) {
        if (session != null || (count != 3 && count != 5 && count != 6)) throw new IllegalArgumentException();
        pointCount = count;
        pointButton.setText(getString(R.string.point_label, count));
        preferences.edit().putString("trackingPoints", Integer.toString(count)).apply();
    }

    private String labels(int mask) {
        StringBuilder names = new StringBuilder();
        for (int i = 0; i < pointCount; i++) {
            if ((mask & (1 << i)) == 0) continue;
            if (names.length() > 0) names.append('、');
            names.append(trackerNames[i]);
        }
        return names.toString();
    }

    private void smooth(Smoothing mode) {
        profile = mode;
        if (session != null) session.setSmoothing(mode);
        preferences.edit().putString("smoothing", mode.name()).apply();
        smoothing.setText(getString(R.string.smoothing, profiles[mode.ordinal()]));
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
        camera = new CameraController(this, preview, this, getSharedPreferences(settingsName + ".camera", MODE_PRIVATE));
        controls();
        camera.start();
        preview.setKeepScreenOn(true);
    }

    private void closeCamera() {
        remote.close();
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

    void measureFrames(FrameAnalyzer.TimingListener listener) { analyzer.timings = listener; }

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
            var settings = new TrackingSession.Settings(number(height), ip, ip.isEmpty() ? 9000 : number(port), pointCount);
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
            session.setSmoothing(profile);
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
        outputMask = 0;
        progress.setProgress(0);
        controls();
    }

    private void controls() {
        boolean active = session != null;
        pointButton.setEnabled(!active);
        web.setEnabled(camera != null);
        web.setAlpha(camera != null ? 1 : 0.45f);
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
        outputMask = 0;
        if (frame.expired()) overlay.clear();
        else overlay.show(pose, frame.crop(), camera.isFrontFacing());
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
            var s = overlay.skeleton;
            boolean hips = s.visible(Joint.LEFT_HIP) && s.visible(Joint.RIGHT_HIP);
            boolean feet = s.visible(Joint.LEFT_ANKLE) && s.visible(Joint.RIGHT_ANKLE);
            boolean shoulders = s.visible(Joint.LEFT_SHOULDER) && s.visible(Joint.RIGHT_SHOULDER);
            String message = getString(pose.joints().isEmpty() ? R.string.empty
                    : hips && feet ? R.string.detected : hips && shoulders ? R.string.body_only : R.string.framing);
            if (!message.contentEquals(status.getText())) status.setText(message);
        } else if (result != null) {
            int percent = (int) (100 * result.progress());
            progress.setProgress(percent);
            if (!result.calibrated()) {
                String message = switch (result.hint()) {
                    case FRAME -> getString(pose.joints().isEmpty() ? R.string.empty : R.string.framing);
                    case FACE -> getString(R.string.face_camera);
                    case LEGS -> getString(R.string.straight_legs);
                    case STANCE -> getString(R.string.even_stance);
                    case MOTION -> getString(R.string.hold_still);
                    case HOLD -> getString(R.string.calibrating, percent);
                };
                if (!message.contentEquals(status.getText())) status.setText(message);
            } else if (result.trackers() == null) status.setText(R.string.lost);
            else {
                TrackingFrame t = result.trackers();
                outputMask = t.mask();
                String labels = labels(outputMask);
                String transport = session.settings.local() ? getString(R.string.tracking)
                        : getString(R.string.sending, session.settings.address(), session.settings.port());
                String msg = getString(R.string.output_mask, transport, labels,
                        result.estimatedFloor() ? getString(R.string.floor_note) : "");
                if (!msg.contentEquals(status.getText())) status.setText(msg);
            }
        }
    }

    /** Remote controller requests are serialized with all physical controls on the UI thread. */
    private JSONObject dispatch(JSONObject request) throws JSONException {
        if (camera == null || !getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.STARTED))
            throw new IllegalArgumentException();
        String action = request.getString("action");
        int index = request.optInt("index", -1);
        PoseModels[] models = action.equals("model") || request.optBoolean("full")
                ? PoseModels.available() : null;
        switch (action) {
            case "state" -> { }
            case "start" -> {
                if (!hasFrame || session != null) throw new IllegalArgumentException();
                String ip = request.getString("address").trim();
                int cm = request.getInt("height"), udp = request.getInt("port");
                new TrackingSession.Settings(cm, ip, udp, pointCount);
                if (!ip.isEmpty() && !io.pocketfbt.osc.OscSender.validateEndpoint(ip, udp)
                        .getAddress().isSiteLocalAddress()) {
                    return new JSONObject().put("error", "网页只允许局域网 IPv4。留空可在手机本机追踪。");
                }
                address.setText(ip);
                height.setText(String.valueOf(cm));
                port.setText(String.valueOf(udp));
                begin();
            }
            case "stop" -> { stopTracking(); status.setText(R.string.instruction); }
            case "restart" -> {
                if (!hasFrame || session == null) throw new IllegalArgumentException();
                stopTracking();
                begin();
            }
            case "points" -> setPoints(request.getInt("points"));
            case "model" -> {
                if (index < 0 || index >= models.length) throw new IllegalArgumentException();
                selectModel(models[index]);
            }
            case "lens" -> {
                if (index < 0 || index > lenses.size() || lenses.isEmpty()) throw new IllegalArgumentException();
                selectLens(index);
            }
            case "smoothing" -> {
                if (index < 0 || index >= profiles.length) throw new IllegalArgumentException();
                smooth(Smoothing.values()[index]);
            }
            default -> throw new IllegalArgumentException();
        }
        boolean full = request.optBoolean("full");
        JSONArray joints = new JSONArray();
        Skeleton s = overlay.skeleton;
        for (Joint joint : Joint.values()) {
            if (!s.visible(joint)) { joints.put(JSONObject.NULL); continue; }
            joints.put(new JSONArray().put(s.x(joint)).put(s.y(joint)));
        }
        JSONObject response = new JSONObject().put("status", status.getText().toString())
                .put("stats", hasFrame ? stats.getText().toString() : "")
                .put("ready", hasFrame).put("active", session != null).put("mask", outputMask)
                .put("points", pointCount)
                .put("progress", progress.getProgress()).put("width", s.width()).put("heightPx", s.height())
                .put("front", camera.isFrontFacing()).put("joints", joints)
                .put("model", choice.ordinal()).put("lens", selected).put("smoothing", profile.ordinal())
                .put("height", height.getText().toString()).put("address", address.getText().toString())
                .put("port", port.getText().toString());
        if (full) {
            JSONArray names = new JSONArray(), lines = new JSONArray();
            for (var value : models) names.put(value.label);
            for (var edge : PoseOverlay.BONES) {
                lines.put(new JSONArray().put(edge[0].ordinal()).put(edge[1].ordinal())
                        .put(edge[0].name().startsWith("RIGHT_")));
            }
            response.put("names", new JSONArray(trackerNames)).put("bones", lines).put("models", names)
                    .put("lenses", new JSONArray(lenses).put(getString(R.string.restore)))
                    .put("profiles", new JSONArray(profiles));
        }
        return response;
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
        getSystemService(DisplayManager.class).unregisterDisplayListener(displayListener);
        saveSettings();
        boolean wasOpen = resumeCamera;
        closeCamera();
        resumeCamera = wasOpen;
        super.onStop();
    }
}
