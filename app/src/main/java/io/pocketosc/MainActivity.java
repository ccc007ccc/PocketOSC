package io.pocketosc;

import io.pocketosc.chat.ChatSession;
import io.pocketosc.components.ModelLibrary;
import io.pocketosc.i18n.LocalePreferences;
import io.pocketosc.network.OscSettings;
import io.pocketosc.network.OscTarget;
import io.pocketosc.quest.QuestMonitor;
import io.pocketosc.ui.ToolboxKt;
import io.pocketosc.web.RemotePanel;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.hardware.display.DisplayManager;

import org.json.JSONArray;
import org.json.JSONObject;

import io.pocketosc.core.Joint;
import io.pocketosc.core.TrackingFrame;
import io.pocketosc.solve.PoseSolver.Smoothing;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import androidx.activity.ComponentActivity;
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission;
import androidx.camera.core.ImageProxy;
import androidx.camera.view.PreviewView;
import androidx.lifecycle.Lifecycle;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import io.pocketosc.camera.CameraController;
import io.pocketosc.pose.PoseModels;
import io.pocketosc.core.TrackerSelection;
import io.pocketosc.core.FaceFrame;
import io.pocketosc.osc.FaceOutput;
import io.pocketosc.solve.FaceCalibration;

public final class MainActivity extends ComponentActivity implements CameraController.Listener {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicReference<FrameAnalyzer.Frame> latest = new AtomicReference<>();
    private PreviewView preview;
    private DisplayManager cameraDisplays;
    PoseOverlay overlay;
    TrackingState ui;
    PocketSession tools;
    String settingsName = "pocketosc";
    private CameraController camera;
    private List<String> lenses = Collections.emptyList();
    private int selected;
    private volatile FrameAnalyzer analyzer;
    private volatile FrameAnalyzer.Source source;
    private volatile TrackingSession session;
    private boolean stickyStatus;
    private FaceOutput faceOutput;
    private OscTarget faceTarget;
    private long faceRun, faceStarted;
    private final FaceCalibration neutral = new FaceCalibration();
    // A browser may switch tabs or change the output while Android is showing a permission dialog.
    private record StartRequest(FrameAnalyzer.Source source, OscTarget target, FaceOutput.Options face,
                                FaceCalibration.State calibration, TrackerSelection selection, String height) {}
    private StartRequest localRequest;
    private String cameraRequestModel, resumeModel;
    private final FrameWatchdog frames = new FrameWatchdog();
    private long nextStats;
    private String[] trackerNames;
    String[] profiles;
    private int outputMask;
    private interface TrackingText { String render(Context context); }
    private TrackingText statusText = context -> "";
    private TrackingText statsText = context -> "";
    private Context browserContext;
    private String browserLanguage;
    RemotePanel remote;
    ChatSession chat;
    OscSettings osc;
    QuestMonitor monitor;
    ModelLibrary models;
    DeviceProfile deviceProfile;
    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override public void onDisplayChanged(int id) { rotationChanged(); }
        @Override public void onDisplayAdded(int id) { }
        @Override public void onDisplayRemoved(int id) { }
    };
    private final Runnable checkFrames = () -> updatePreview(null);
    private final androidx.activity.result.ActivityResultLauncher<String> requestCamera =
            registerForActivityResult(new RequestPermission(), granted -> {
                String requested = cameraRequestModel;
                cameraRequestModel = null;
                if (ui.getPage() != Page.TRACKING || !ui.getCameraModel().equals(requested)) return;
                if (granted) openCamera();
                else {
                    ui.setIntro(getString(R.string.permission));
                    ui.setSettingsNeeded(!shouldShowRequestPermissionRationale(Manifest.permission.CAMERA));
                }
            });
    private final androidx.activity.result.ActivityResultLauncher<String> requestLocal =
            registerForActivityResult(new RequestPermission(), granted -> {
                boolean current = camera != null && source != null && localRequest != null
                        && source == localRequest.source() && localRequest.equals(startRequest());
                localRequest = null;
                if (current && granted) begin();
                else if (current) showError(context -> context.getString(R.string.local_permission));
            });

    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(LocalePreferences.localized(base));
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LocalePreferences.migrate(this);
        deviceProfile = DeviceProfile.current(getPackageManager(), getResources().getConfiguration());
        tools = PocketSession.get(this, settingsName);
        ui = tools.getUi();
        osc = tools.getOsc();
        monitor = tools.getMonitor();
        remote = tools.getRemote();
        chat = tools.getChat();
        models = tools.getModels();
        overlay = new PoseOverlay(this, null);
        trackerNames = getResources().getStringArray(R.array.tracker_names);
        profiles = getResources().getStringArray(R.array.profiles);
        ui.setIntro(getString(R.string.intro));
        status(R.string.setup);
        analyzer = new FrameAnalyzer(this);
        resumeModel = state == null ? null : state.getString("cameraModel");
        controls();
        ToolboxKt.installToolbox(this);
    }

    // Read-only bindings for the Compose shell. Camera commands stay on the activity.
    public PocketSession getTools() { return tools; }
    public TrackingState getUi() { return ui; }
    public ModelLibrary getModels() { return models; }
    public OscSettings getOsc() { return osc; }
    public DeviceProfile getDeviceProfile() { return deviceProfile; }
    public PreviewView getPreview() {
        if (preview == null) {
            preview = new PreviewView(this);
            preview.setImplementationMode(PreviewView.ImplementationMode.COMPATIBLE);
        }
        return preview;
    }
    public PoseOverlay getOverlay() { return overlay; }

    boolean setOscTarget(OscTarget target) {
        return tools.setTarget(target);
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (!focused && tools != null) tools.cancelDictation();
    }

    public void onModelsChanged() {
        if (models.getChecking()) return;
        if (!ui.getFaceMode() && !models.ready(ui.getModel())) {
            for (var model : PoseModels.values()) {
                if (models.ready(model)) { selectModel(model); break; }
            }
        }
        if (getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED)) resumePreview();
    }

    public boolean trackingModelReady() {
        return ui.getFaceMode() ? models.faceReady(ui.getEnhancedFace(), ui.getFaceDevices()) : models.ready(ui.getModel());
    }

    public void setFaceMode(boolean face) {
        if (ui.getActive() || face == ui.getFaceMode()) return;
        closeCamera();
        ui.setFaceMode(face);
        tools.saveTracking();
        onModelsChanged();
    }

    public void selectFaceModel(boolean enhanced) {
        if (ui.getActive() || !ui.getFaceMode() || ui.getEnhancedFace() == enhanced) return;
        if (!models.faceReady(enhanced, ui.getFaceDevices()) || camera == null) closeCamera();
        ui.setEnhancedFace(enhanced);
        if (camera != null) resumeModel = ui.getCameraModel();
        tools.saveTracking();
        if (source != null) onLensChanged(source.generation());
    }

    public void reloadFaceDevice() {
        if (source != null && ui.getFaceMode() && !ui.getActive()) onLensChanged(source.generation());
    }

    public void faceOptions(boolean nativeFace, boolean expressions, boolean hands, boolean upper) {
        if (ui.getActive() || !ui.getFaceMode()) return;
        ui.setNativeFace(nativeFace);
        ui.setExpressions(expressions);
        ui.setFaceHands(hands);
        ui.setFaceUpper(upper);
        tools.saveTracking();
    }

    public void requestPreview() {
        if (tools.getBenchmarkRunning() || !trackingCameraAvailable() || !trackingModelReady()) return;
        if (granted(Manifest.permission.CAMERA)) openCamera();
        else if (ui.getSettingsNeeded()) AppSettings.show(this, deviceProfile);
        else if (cameraRequestModel == null) {
            cameraRequestModel = ui.getCameraModel();
            requestCamera.launch(Manifest.permission.CAMERA);
        }
    }

    public void toggleTracking() {
        if (!ui.getActive()) begin();
        else { stopTracking(); status(ui.getFaceMode() ? R.string.face_preview : R.string.instruction); }
    }

    @Override protected void onStart() {
        super.onStart();
        tools.attach(this);
        onModelsChanged();
    }

    @Override public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        main.post(this::rotationChanged);
    }

    private void rotationChanged() {
        if (camera != null && camera.updateRotation())
            status(ui.getFaceMode() ? R.string.loading : R.string.rotation_note);
    }

    public boolean trackingCameraAvailable() {
        return deviceProfile.allowsTrackingCamera(
                getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY));
    }

    public void setPoints(int count) {
        if (ui.getActive()) return;
        TrackerSelection.preset(count);
        ui.setPoints(count);
        tools.saveTracking();
    }

    public void setCustomPoints(int mask) {
        if (ui.getActive()) return;
        ui.setCustomMask(new TrackerSelection(mask).mask());
        ui.setPoints(0);
        tools.saveTracking();
    }

    /** Keep source values for the browser, whose display language is independent. */
    private Context browser(String language) {
        if (!language.equals(browserLanguage)) {
            browserContext = LocalePreferences.forLanguage(this, language);
            browserLanguage = language;
        }
        return browserContext;
    }

    public String trackingStatus(String language) { return statusText.render(browser(language)); }
    public String trackingStats(String language) { return statsText.render(browser(language)); }

    private void status(int id) { status(context -> context.getString(id)); }

    private void status(TrackingText text) {
        statusText = text;
        ui.setStatus(text.render(this));
    }

    private String labels(Context context, int mask) {
        String[] labels = context == this ? trackerNames : context.getResources().getStringArray(R.array.tracker_names);
        String separator = context.getString(R.string.tracker_separator);
        StringBuilder names = new StringBuilder();
        for (int i = 0; i < labels.length; i++) {
            if ((mask & (1 << i)) == 0) continue;
            if (names.length() > 0) names.append(separator);
            names.append(labels[i]);
        }
        return names.toString();
    }

    public void smooth(Smoothing mode) {
        if (session != null) session.setSmoothing(mode);
        analyzer.smoothing = mode;
        ui.setProfile(mode);
        tools.saveTracking();
    }

    private boolean granted(String permission) {
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private void resumePreview() {
        if (camera != null || resumeModel == null) return;
        if (resumeModel.equals(ui.getCameraModel())) openCamera();
        else resumeModel = null;
    }

    private void openCamera() {
        if (tools.getBenchmarkRunning() || camera != null || !trackingCameraAvailable() || !trackingModelReady() || !granted(Manifest.permission.CAMERA)) return;
        resumeModel = ui.getCameraModel();
        status(R.string.loading);
        analyzer.smoothing = ui.getProfile();
        String suffix = ui.getFaceMode() ? ".faceCamera" : ".camera";
        camera = new CameraController(this, getPreview(), this,
                getSharedPreferences(settingsName + suffix, MODE_PRIVATE), ui.getFaceMode());
        cameraDisplays = getSystemService(DisplayManager.class);
        if (cameraDisplays != null) cameraDisplays.registerDisplayListener(displayListener, main);
        controls();
        camera.start();
        preview.setKeepScreenOn(true);
    }

    public void closeCamera() {
        cameraRequestModel = resumeModel = null;
        if (camera == null) return;
        var old = camera;
        camera = null;
        if (cameraDisplays != null) cameraDisplays.unregisterDisplayListener(displayListener);
        cameraDisplays = null;
        source = null;
        stopTracking();
        old.afterFrame(analyzer::close);
        old.close();
        analyzer = new FrameAnalyzer(this);
        lenses = Collections.emptyList();

        status(R.string.setup);
        clearFrame();
        preview.setKeepScreenOn(false);
    }

    public void selectModel(PoseModels next) {
        if (ui.getFaceMode() || ui.getActive() || ui.getModel() == next || !models.ready(next)) return;
        ui.setModel(next);
        if (camera != null) resumeModel = ui.getCameraModel();
        tools.saveTracking();
        if (source != null) onLensChanged(source.generation());
    }

    List<String> lensLabels() { return lenses; }

    void measureFrames(FrameAnalyzer.TimingListener listener) { analyzer.timings = listener; }

    public void selectLens(int index) {
        if (camera == null) return;
        if (index == lenses.size()) camera.resetSelection();
        else camera.select(index);
    }

    private static int number(String input) {
        try { return Integer.parseInt(input); }
        catch (NumberFormatException e) { return 0; }
    }

    private void neutralState() {
        ui.setNeutral(neutral.state());
        ui.setNeutralProgress(neutral.progress());
    }

    public void adjustNeutral() {
        if (ui.getActive() || !ui.getFaceMode() || camera == null) return;
        if (neutral.state() == FaceCalibration.State.SAMPLING || neutral.state() == FaceCalibration.State.READY) {
            neutral.clear();
        } else {
            if (!frames.ready(System.nanoTime()) || !ui.getFaceFrame().detected(FaceFrame.FACE)) return;
            neutral.start(System.nanoTime());
        }
        neutralState();
    }

    private StartRequest startRequest() {
        var options = ui.getFaceMode() ? new FaceOutput.Options(ui.getNativeFace(), ui.getExpressions(),
                ui.getFaceHands(), ui.getFaceUpper()) : null;
        return new StartRequest(source, osc.getTarget(), options, neutral.state(), ui.getSelection(), ui.getHeight());
    }

    private void begin() {
        if (neutral.state() == FaceCalibration.State.SAMPLING) return;
        if (tools.getBenchmarkRunning() || !frames.ready(System.nanoTime()) || ui.getActive() || source == null ||
                !getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.STARTED)) return;
        try {
            var request = startRequest();
            var target = request.target();
            if (target.getEndpoint() != null && Build.VERSION.SDK_INT >= 37 && !granted(Manifest.permission.ACCESS_LOCAL_NETWORK)) {
                if (localRequest != null) return;
                localRequest = request;
                requestLocal.launch(Manifest.permission.ACCESS_LOCAL_NETWORK);
                return;
            }
            tools.saveTracking();
            stickyStatus = false;
            if (ui.getFaceMode()) {
                long run = ++faceRun;
                if (target.getEndpoint() != null) {
                    faceOutput = new FaceOutput(target.getHost(), target.getPort(), request.face(), message -> main.post(() -> {
                        if (run != faceRun) return;
                        stopTracking();
                        showError(context -> context.getString(R.string.send_error, message));
                    }));
                }
                faceStarted = System.nanoTime();
                faceTarget = target;
                controls();
                faceStatus(ui.getFaceFrame());
                return;
            }
            var settings = target.tracking(number(request.height()), request.selection());
            session = new TrackingSession(settings, message -> main.post(() -> {
                if (session == null || session.settings != settings) return;
                stopTracking();
                showError(context -> context.getString(R.string.send_error, message));
            }));
            session.setSmoothing(ui.getProfile());
            status(R.string.instruction);
            controls();
        } catch (IllegalArgumentException error) {
            String message = error.getMessage();
            showError(context -> message);
        }
    }

    private void showError(TrackingText message) {
        stickyStatus = true;
        status(message);
    }

    private void faceStatus(FaceFrame frame) {
        if (stickyStatus) return;
        if (frame.visible() == 0) status(R.string.face_lost);
        else if (!frame.detected(FaceFrame.FACE) && !(ui.getFaceHands() &&
                frame.detected(FaceFrame.LEFT | FaceFrame.RIGHT)) &&
                !(ui.getFaceUpper() && frame.detected(FaceFrame.UPPER))) status(R.string.face_waiting);
        else if (faceTarget == null) status(R.string.face_preview);
        else if (faceOutput == null) status(R.string.tracking);
        else {
            String host = faceTarget.getHost();
            int port = faceTarget.getPort();
            status(context -> context.getString(R.string.sending, host, port));
        }
    }

    private void stopTracking() {
        localRequest = null;
        faceRun++;
        faceTarget = null;
        ui.setAvatarFace(null);
        if (faceOutput != null) faceOutput.close();
        faceOutput = null;
        var old = session;
        session = null;
        if (old != null) old.close();
        outputMask = 0;
        ui.setProgress(0);
        controls();
    }

    private void controls() {
        ui.setCameraOpen(camera != null);
        ui.setReady(frames.state() == FrameWatchdog.State.FRESH);
        ui.setActive(session != null || faceTarget != null);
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
        if (ui.getFaceMode() || !lenses.contains(message) || ui.getModel() != PoseModels.FIT1) status(context -> message);
    }

    @Override public void onLensChanged(long generation) {
        stopTracking();
        clearFrame();
        source = camera == null ? null : new FrameAnalyzer.Source(generation, ui.getModel(),
                ui.getFaceMode(), ui.getEnhancedFace(), ui.getFaceDevices());
        if (camera != null) {
            status(ui.getFaceMode() ? R.string.face_preparing :
                    ui.getModel() == PoseModels.FIT1 ? R.string.preparing_fit : R.string.loading);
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
            if (input.face()) status(R.string.face_failed);
            else status(context -> message);
        }));
    }

    private void clearFrame() {
        main.removeCallbacks(checkFrames);
        frames.reset();
        latest.set(null);
        stickyStatus = false;
        neutral.clear();
        neutralState();
        clearPreview();
    }

    private void clearPreview() {
        outputMask = 0;
        ui.setFaceFrame(FaceFrame.EMPTY);
        ui.setFaceBackend("");
        overlay.clear();
        nextStats = 0;
        statsText = context -> "";
        ui.setStats("");
        ui.setApproximate(false);
        controls();
    }

    /** A timer also ages the last visible pose when CameraX stops calling us entirely. */
    private void updatePreview(FrameAnalyzer.Frame frame) {
        long now = System.nanoTime();
        var previous = frames.state();
        if (frame == null) frames.tick(now);
        else frames.observe(now, frame.deadline());
        var state = frames.state();
        // Keep the existing timer during a steady stream. Its next tick reads the
        // latest deadline, so the main thread need not churn callbacks at camera FPS.
        if (frame == null || previous != state) {
            main.removeCallbacks(checkFrames);
            long delay = frames.nextDelayMs(now);
            if (delay >= 0) main.postDelayed(checkFrames, delay);
        }
        if (state == previous) return;
        switch (state) {
            case FRESH -> controls();
            case LATE -> {
                clearPreview();
                if (!stickyStatus) status(R.string.expired);
            }
            case STALLED -> {
                neutral.clear();
                neutralState();
                stopTracking();
                clearPreview();
                stickyStatus = false;
                status(ui.getFaceMode() && ui.getEnhancedFace()
                        ? R.string.face_stalled : R.string.stalled);
            }
            case IDLE -> {}
        }
    }

    private void render() {
        var frame = latest.getAndSet(null);
        if (frame == null || source != frame.source() || frame.session() != session) return;
        boolean first = frames.state() != FrameWatchdog.State.FRESH;
        updatePreview(frame);
        if (frames.state() != FrameWatchdog.State.FRESH) {
            if (session != null && frame.result() != null) ui.setProgress((int) (100 * frame.result().progress()));
            return;
        }
        var pose = frame.pose();
        outputMask = 0;
        overlay.show(pose, frame.crop(), camera.isFrontFacing(), frame.face());
        long now = SystemClock.uptimeMillis();
        if (first) {
            Log.i("PocketOSC", "Ready " + ui.getCameraModel() + " " + pose.width() + "x" + pose.height()
                    + " f=" + Math.round(pose.focalPixels()) + " estimated=" + frame.approximate());
        }
        if (now >= nextStats) {
            nextStats = now + 500;
            // Capture numbers only. Do not retain the frame or tracking session.
            int width = pose.width(), height = pose.height(), fps = frame.fps(), analysis = frame.analysisMs();
            int delivery = frame.deliveryMs(), valid = session == null ? -1 : frame.validFps();
            statsText = context -> {
                String info = context.getString(R.string.status_line, width, height, fps, analysis);
                if (delivery >= 0) info += context.getString(R.string.delivery, delivery);
                if (valid >= 0) info += context.getString(R.string.valid, valid);
                return info;
            };
            ui.setStats(statsText.render(this));
            ui.setApproximate(!ui.getFaceMode() && frame.approximate());
        }
        if (frame.face() != null) {
            long captured = FrameWatchdog.capturedAt(frame.deadline());
            var face = neutral.apply(frame.face().getControls(), captured);
            neutralState();
            // A frame still being analyzed when Start was pressed belongs to the previous preview.
            if (faceOutput != null && captured - faceStarted >= 0) faceOutput.submit(face, frame.deadline());
            ui.setFaceFrame(face);
            ui.setFaceBackend(frame.face().getBackend());
            faceStatus(face);
            return;
        }
        var result = frame.result();
        if (session == null) {
            if (stickyStatus) return;
            var s = overlay.skeleton;
            boolean hips = s.visible(Joint.LEFT_HIP) && s.visible(Joint.RIGHT_HIP);
            boolean feet = s.visible(Joint.LEFT_ANKLE) && s.visible(Joint.RIGHT_ANKLE);
            boolean shoulders = s.visible(Joint.LEFT_SHOULDER) && s.visible(Joint.RIGHT_SHOULDER);
            status(pose.joints().isEmpty() ? R.string.empty
                    : hips && feet ? R.string.detected : hips && shoulders ? R.string.body_only : R.string.framing);
        } else if (result != null) {
            int percent = (int) (100 * result.progress());
            ui.setProgress(percent);
            if (!result.calibrated()) {
                switch (result.hint()) {
                    case FRAME -> status(pose.joints().isEmpty() ? R.string.empty : R.string.framing);
                    case FACE -> status(R.string.face_camera);
                    case LEGS -> status(R.string.straight_legs);
                    case STANCE -> status(R.string.even_stance);
                    case MOTION -> status(R.string.hold_still);
                    case HOLD -> status(context -> context.getString(R.string.calibrating, percent));
                }
            } else if (result.trackers() == null) status(R.string.lost);
            else {
                TrackingFrame t = result.trackers();
                outputMask = t.mask();
                int mask = outputMask;
                boolean estimated = result.estimatedFloor();
                var settings = session.settings;
                status(context -> {
                    String transport = settings.local() ? context.getString(R.string.tracking)
                            : context.getString(R.string.sending, settings.address(), settings.port());
                    return context.getString(R.string.output_mask, transport, labels(context, mask),
                            estimated ? context.getString(R.string.floor_note) : "");
                });
            }
        }
    }

    public void startTracking() {
        if (!ui.getActive()) begin();
    }

    public void endTracking() {
        if (ui.getActive()) toggleTracking();
    }

    public JSONObject skeletonState() throws org.json.JSONException {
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
        state.putString("cameraModel", resumeModel);
        super.onSaveInstanceState(state);
    }

    @Override protected void onResume() {
        super.onResume();
        tools.refreshDiscovery();
        if (granted(Manifest.permission.CAMERA)) {
            ui.setSettingsNeeded(false);
            ui.setIntro(getString(R.string.intro));
            resumePreview();
        }
    }

    @Override protected void onStop() {
        tools.detach(this);
        String wasOpen = resumeModel;
        closeCamera();
        resumeModel = wasOpen;
        super.onStop();
    }
}
