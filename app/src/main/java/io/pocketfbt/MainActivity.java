package io.pocketfbt;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.net.Uri;
import android.hardware.display.DisplayManager;

import org.json.JSONArray;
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
import android.util.Log;
import android.view.WindowManager;

import androidx.activity.ComponentActivity;
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission;
import androidx.camera.core.ImageProxy;
import androidx.camera.view.PreviewView;
import androidx.lifecycle.Lifecycle;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import io.pocketfbt.camera.CameraController;
import io.pocketfbt.pose.PoseModels;

public final class MainActivity extends ComponentActivity implements CameraController.Listener {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicReference<FrameAnalyzer.Frame> latest = new AtomicReference<>();
    PreviewView preview;
    PoseOverlay overlay;
    TrackingState ui;
    PocketSession tools;
    String settingsName = "pocketfbt";
    private CameraController camera;
    private List<String> lenses = Collections.emptyList();
    private int selected;
    private volatile FrameAnalyzer analyzer;
    private volatile FrameAnalyzer.Source source;
    private volatile TrackingSession session;
    private boolean stickyStatus;
    private boolean hasFrame, resumeCamera;
    private long nextStats;
    private String[] trackerNames;
    String[] profiles;
    private int outputMask;
    RemotePanel remote;
    ChatSession chat;
    OscSettings osc;
    QuestMonitor monitor;
    ModelLibrary models;
    boolean questWindow;
    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override public void onDisplayChanged(int id) { rotationChanged(); }
        @Override public void onDisplayAdded(int id) { }
        @Override public void onDisplayRemoved(int id) { }
    };
    private final Runnable stalled = () -> {
        stopTracking();
        clearFrame();
        ui.setStatus(getString(R.string.stalled));
    };
    private final androidx.activity.result.ActivityResultLauncher<String> requestCamera =
            registerForActivityResult(new RequestPermission(), granted -> {
                if (granted) openCamera();
                else {
                    ui.setIntro(getString(R.string.permission));
                    ui.setSettingsNeeded(!shouldShowRequestPermissionRationale(Manifest.permission.CAMERA));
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
        questWindow = DeviceProfile.isQuest(Build.MANUFACTURER, Build.MODEL);
        tools = PocketSession.get(this, settingsName);
        ui = tools.getUi();
        osc = tools.getOsc();
        monitor = tools.getMonitor();
        remote = tools.getRemote();
        chat = tools.getChat();
        models = tools.getModels();
        preview = new PreviewView(this);
        preview.setImplementationMode(PreviewView.ImplementationMode.COMPATIBLE);
        overlay = new PoseOverlay(this, null);
        trackerNames = getResources().getStringArray(R.array.tracker_names);
        profiles = getResources().getStringArray(R.array.profiles);
        ui.setIntro(getString(R.string.intro));
        ui.setStatus(getString(R.string.setup));
        analyzer = new FrameAnalyzer(this);
        resumeCamera = state != null && state.getBoolean("camera");
        controls();
        ToolboxKt.installToolbox(this);
    }

    boolean setOscTarget(OscTarget target) {
        return tools.setTarget(target);
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (!focused && tools != null) tools.cancelDictation();
    }

    void onModelsChanged() {
        if (models.getChecking()) return;
        if (!models.ready(ui.getModel())) {
            for (var model : PoseModels.values()) {
                if (models.ready(model)) { selectModel(model); break; }
            }
        }
        if (resumeCamera && getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED)) openCamera();
    }

    void removeModel(PoseModels model) {
        if (camera == null || model != ui.getModel()) models.remove(model);
    }

    void requestPreview() {
        if (!trackingCameraAvailable() || !models.ready(ui.getModel())) return;
        if (granted(Manifest.permission.CAMERA)) openCamera();
        else if (ui.getSettingsNeeded()) startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + getPackageName())));
        else requestCamera.launch(Manifest.permission.CAMERA);
    }

    void toggleTracking() {
        if (session == null) begin();
        else { stopTracking(); ui.setStatus(getString(R.string.instruction)); }
    }

    @Override protected void onStart() {
        super.onStart();
        tools.attach(this);
        onModelsChanged();
        getSystemService(DisplayManager.class).registerDisplayListener(displayListener, main);
    }

    @Override public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        main.post(this::rotationChanged);
    }

    private void rotationChanged() {
        if (camera != null && camera.updateRotation()) ui.setStatus(getString(R.string.rotation_note));
    }

    boolean trackingCameraAvailable() {
        return DeviceProfile.allowsTrackingCamera(questWindow,
                getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY));
    }

    void setPoints(int count) {
        if (session != null || (count != 3 && count != 5 && count != 6)) throw new IllegalArgumentException();
        ui.setPoints(count);
        tools.saveTracking();
    }

    private String labels(int mask) {
        StringBuilder names = new StringBuilder();
        for (int i = 0; i < ui.getPoints(); i++) {
            if ((mask & (1 << i)) == 0) continue;
            if (names.length() > 0) names.append('、');
            names.append(trackerNames[i]);
        }
        return names.toString();
    }

    void smooth(Smoothing mode) {
        if (session != null) session.setSmoothing(mode);
        ui.setProfile(mode);
        tools.saveTracking();
    }

    private boolean granted(String permission) {
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private void openCamera() {
        if (camera != null || !trackingCameraAvailable() || !models.ready(ui.getModel()) || !granted(Manifest.permission.CAMERA)) return;
        resumeCamera = true;
        ui.setStatus(getString(R.string.loading));
        camera = new CameraController(this, preview, this, getSharedPreferences(settingsName + ".camera", MODE_PRIVATE));
        controls();
        camera.start();
        preview.setKeepScreenOn(true);
    }

    void closeCamera() {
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

        ui.setStatus(getString(R.string.setup));
        clearFrame();
        preview.setKeepScreenOn(false);
    }

    void selectModel(PoseModels next) {
        if (ui.getModel() == next || !models.ready(next)) return;
        ui.setModel(next);
        tools.saveTracking();
        if (source != null) onLensChanged(source.generation());
    }

    List<String> lensLabels() { return lenses; }

    void measureFrames(FrameAnalyzer.TimingListener listener) { analyzer.timings = listener; }

    void selectLens(int index) {
        if (camera == null) return;
        if (index == lenses.size()) camera.resetSelection();
        else camera.select(index);
    }

    private static int number(String input) {
        try { return Integer.parseInt(input); }
        catch (NumberFormatException e) { return 0; }
    }

    private void begin() {
        if (!hasFrame || session != null || !getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.STARTED)) return;
        try {
            var settings = osc.getTarget().tracking(number(ui.getHeight()), ui.getPoints());
            if (!settings.local() && Build.VERSION.SDK_INT >= 37 && !granted(Manifest.permission.ACCESS_LOCAL_NETWORK)) {
                requestLocal.launch(Manifest.permission.ACCESS_LOCAL_NETWORK);
                return;
            }
            tools.saveTracking();
            stickyStatus = false;
            session = new TrackingSession(settings, message -> main.post(() -> {
                if (session == null || session.settings != settings) return;
                stopTracking();
                showError(getString(R.string.send_error, message));
            }));
            session.setSmoothing(ui.getProfile());
            ui.setStatus(getString(R.string.instruction));
            controls();
        } catch (IllegalArgumentException error) {
            showError(error.getMessage());
        }
    }

    private void showError(String message) {
        stickyStatus = true;
        ui.setStatus(message);
    }

    private void stopTracking() {
        var old = session;
        session = null;
        if (old != null) old.close();
        outputMask = 0;
        ui.setProgress(0);
        controls();
    }

    private void controls() {
        ui.setCameraOpen(camera != null);
        ui.setReady(hasFrame);
        ui.setActive(session != null);
        ui.setLenses(lenses);
        ui.setLensIndex(selected);
    }

    @Override public void onLenses(List<String> names, int index) {
        lenses = names;
        selected = index;
        controls();
        Log.i("PocketOSC", "Selected " + names.get(index) + " from " + names);
    }

    @Override public void onStatus(String message) {
        if (!lenses.contains(message) || ui.getModel() != PoseModels.FIT1) ui.setStatus(message);
    }

    @Override public void onLensChanged(long generation) {
        stopTracking();
        clearFrame();
        source = camera == null ? null : new FrameAnalyzer.Source(generation, ui.getModel());
        if (camera != null) {
            ui.setStatus(getString(ui.getModel() == PoseModels.FIT1 ? R.string.preparing_fit : R.string.loading));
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
            ui.setStatus(message);
        }));
    }

    private void clearFrame() {
        main.removeCallbacks(stalled);
        latest.set(null);
        overlay.clear();
        stickyStatus = false;
        hasFrame = false;
        nextStats = 0;
        ui.setStats("");
        ui.setApproximate(false);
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
            Log.i("PocketOSC", "Ready " + ui.getModel() + " " + pose.width() + "x" + pose.height()
                    + " f=" + Math.round(pose.focalPixels()) + " estimated=" + frame.approximate());
        }
        if (now >= nextStats && hasFrame) {
            nextStats = now + 500;
            String info = getString(R.string.status_line, pose.width(), pose.height(), frame.fps(), frame.analysisMs());
            if (frame.deliveryMs() >= 0) info += getString(R.string.delivery, frame.deliveryMs());
            if (session != null) info += getString(R.string.valid, frame.validFps());
            ui.setStats(info);
            ui.setApproximate(frame.approximate());
        }
        if (frame.expired()) {
            if (frame.result() != null) ui.setProgress((int) (100 * frame.result().progress()));
            if (!stickyStatus) ui.setStatus(getString(R.string.expired));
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
            ui.setStatus(message);
        } else if (result != null) {
            int percent = (int) (100 * result.progress());
            ui.setProgress(percent);
            if (!result.calibrated()) {
                String message = switch (result.hint()) {
                    case FRAME -> getString(pose.joints().isEmpty() ? R.string.empty : R.string.framing);
                    case FACE -> getString(R.string.face_camera);
                    case LEGS -> getString(R.string.straight_legs);
                    case STANCE -> getString(R.string.even_stance);
                    case MOTION -> getString(R.string.hold_still);
                    case HOLD -> getString(R.string.calibrating, percent);
                };
                ui.setStatus(message);
            } else if (result.trackers() == null) ui.setStatus(getString(R.string.lost));
            else {
                TrackingFrame t = result.trackers();
                outputMask = t.mask();
                String labels = labels(outputMask);
                String transport = session.settings.local() ? getString(R.string.tracking)
                        : getString(R.string.sending, session.settings.address(), session.settings.port());
                String msg = getString(R.string.output_mask, transport, labels,
                        result.estimatedFloor() ? getString(R.string.floor_note) : "");
                ui.setStatus(msg);
            }
        }
    }

    void startTracking() {
        if (session == null && hasFrame) begin();
    }

    void endTracking() {
        if (session != null) toggleTracking();
    }

    JSONObject skeletonState() throws org.json.JSONException {
        JSONArray joints = new JSONArray();
        Skeleton s = overlay.skeleton;
        for (Joint joint : Joint.values()) {
            if (!s.visible(joint)) { joints.put(JSONObject.NULL); continue; }
            joints.put(new JSONArray().put(s.x(joint)).put(s.y(joint)));
        }
        return new JSONObject().put("mask", outputMask).put("width", s.width()).put("heightPx", s.height())
                .put("front", camera != null && camera.isFrontFacing()).put("joints", joints);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putBoolean("camera", resumeCamera);
        super.onSaveInstanceState(state);
    }

    @Override protected void onResume() {
        super.onResume();
        tools.refreshDiscovery();
        if (granted(Manifest.permission.CAMERA)) {
            ui.setSettingsNeeded(false);
            ui.setIntro(getString(R.string.intro));
            if (resumeCamera) openCamera();
        }
    }

    @Override protected void onStop() {
        getSystemService(DisplayManager.class).unregisterDisplayListener(displayListener);
        tools.detach(this);
        boolean wasOpen = resumeCamera;
        closeCamera();
        resumeCamera = wasOpen;
        super.onStop();
    }
}
