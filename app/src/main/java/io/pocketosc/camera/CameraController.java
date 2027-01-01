package io.pocketosc.camera;

import android.content.SharedPreferences;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.Range;
import android.util.Rational;
import android.util.Size;

import androidx.activity.ComponentActivity;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.OptIn;
import androidx.camera.camera2.interop.Camera2CameraInfo;
import androidx.camera.camera2.interop.Camera2Interop;
import androidx.camera.camera2.interop.ExperimentalCamera2Interop;
import androidx.camera.core.Camera;
import androidx.camera.core.CameraState;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.core.Preview;
import androidx.camera.core.UseCaseGroup;
import androidx.camera.core.ViewPort;
import androidx.camera.core.ZoomState;
import androidx.camera.core.resolutionselector.AspectRatioStrategy;
import androidx.camera.core.resolutionselector.ResolutionSelector;
import androidx.camera.core.resolutionselector.ResolutionStrategy;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.Observer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/** Owns only this preview and its analyzer. Call the control methods from the main thread. */
@OptIn(markerClass = ExperimentalCamera2Interop.class)
public final class CameraController implements AutoCloseable {
    public interface Listener {
        @MainThread void onLenses(List<String> labels, int selected);
        @MainThread void onStatus(String text);
        @MainThread void onLensChanged(long generation);

        /** Borrowed image. Unknown focal length is zero, unknown delivery time is -1. */
        void onFrame(ImageProxy image, double focalPixels, long generation, long deliveryNanos);
    }

    private static final String TAG = "CameraController";
    private static final AtomicLong NEXT_SOURCE = new AtomicLong();
    private static final String PREFERENCE = "lens";
    private static final long FIRST_FRAME_TIMEOUT_MS = 4500;
    private static final ResolutionSelector RESOLUTION = new ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
            .setResolutionStrategy(new ResolutionStrategy(new Size(1280, 720),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
            .build();

    private final ComponentActivity owner;
    private final PreviewView preview;
    private final Listener listener;
    private final SharedPreferences preferences;
    private final boolean preferFront;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService analysisThread = Executors.newSingleThreadExecutor(
            task -> new Thread(task, "PocketOSC-analysis"));
    private final Set<Integer> failed = new HashSet<>();
    private final DefaultLifecycleObserver lifecycle = new DefaultLifecycleObserver() {
        @Override public void onStart(@NonNull LifecycleOwner owner) {
            if (catalog != null) restore();
        }

        @Override public void onStop(@NonNull LifecycleOwner owner) {
            release();
        }
    };

    private ProcessCameraProvider provider;
    private CameraCatalog catalog;
    private List<String> labels;
    private boolean loading;
    private boolean closed;
    private volatile Session current;
    private volatile long generation;

    private void invalidateSource() {
        generation = NEXT_SOURCE.incrementAndGet();
        listener.onLensChanged(generation);
    }

    public CameraController(ComponentActivity owner, PreviewView preview, Listener listener,
                            SharedPreferences preferences) {
        this(owner, preview, listener, preferences, false);
    }

    public CameraController(ComponentActivity owner, PreviewView preview, Listener listener,
                            SharedPreferences preferences, boolean preferFront) {
        this.preferFront = preferFront;
        this.owner = owner;
        this.preview = preview;
        this.listener = listener;
        this.preferences = preferences;
        preview.setScaleType(PreviewView.ScaleType.FIT_CENTER);
        owner.getLifecycle().addObserver(lifecycle);
    }

    @MainThread public void start() {
        if (closed || loading || current != null) return;
        loading = true;
        var future = ProcessCameraProvider.getInstance(owner);
        future.addListener(() -> {
            loading = false;
            if (closed) return;
            try {
                provider = future.get();
                catalog = new CameraCatalog(provider.getAvailableCameraInfos());
                List<String> names = new ArrayList<>();
                for (Lens lens : catalog.lenses) names.add(lens.label());
                labels = Collections.unmodifiableList(names);
                restore();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                listener.onStatus("相机初始化中断");
            } catch (ExecutionException | RuntimeException e) {
                Log.e(TAG, "Camera provider unavailable", e);
                listener.onStatus("无法初始化相机，请检查相机权限或重试");
            }
        }, owner.getMainExecutor());
    }

    private boolean active() {
        return !closed && catalog != null
                && owner.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.STARTED);
    }

    private void restore() {
        if (!active() || current != null) return;
        failed.clear();
        String saved = preferences.getString(PREFERENCE, null);
        int index = Lens.choose(catalog.lenses, saved, failed, preferFront);
        boolean missing = saved != null && index >= 0 && !catalog.lenses.get(index).key().equals(saved);
        open(index, false, missing ? "上次镜头不可用，改用" : "");
    }

    @MainThread public void select(int index) {
        if (!active() || index < 0 || index >= catalog.lenses.size()) return;
        if (current != null && current.index == index) return;
        failed.clear();
        open(index, true, "");
    }

    @MainThread public void resetSelection() {
        preferences.edit().remove(PREFERENCE).apply();
        if (!active()) return;
        failed.clear();
        open(Lens.choose(catalog.lenses, null, failed, preferFront), false, "");
    }

    public boolean isFrontFacing() {
        Session session = current;
        return session != null && session.lens.kind() == Lens.Kind.FRONT;
    }

    @MainThread public boolean updateRotation() {
        if (!active() || current == null || preview.getDisplay() == null
                || current.rotation == preview.getDisplay().getRotation()) return false;
        // Recreate the shared viewport, including for half turns without a configuration change.
        open(current.index, current.remember, "");
        return true;
    }

    /** Schedule model work/cleanup on the same serial worker as onFrame, before close(). */
    public void afterFrame(Runnable task) {
        analysisThread.execute(task);
    }

    private void open(int index, boolean remember, String reason) {
        if (current == null) invalidateSource();
        else release();
        if (index < 0) {
            listener.onStatus("没有可用的相机，请检查权限与占用情况");
            return;
        }
        Session session = new Session(index, remember);
        current = session;
        listener.onLenses(labels, index);
        listener.onStatus(reason + session.lens.label());
        try {
            session.bind();
        } catch (RuntimeException e) {
            Log.w(TAG, "Cannot bind " + session.lens.key(), e);
            session.reject("该镜头不支持预览与分析");
        }
    }

    private void release() {
        Session old = current;
        if (old == null) return;
        current = null;
        invalidateSource();
        main.removeCallbacks(old.timeout);
        if (old.camera != null) {
            old.camera.getCameraInfo().getCameraState().removeObserver(old.stateObserver);
        }
        if (old.analysis != null) {
            old.analysis.clearAnalyzer();
            provider.unbind(old.display, old.analysis);
        }
    }

    @MainThread @Override public void close() {
        if (closed) return;
        closed = true;
        owner.getLifecycle().removeObserver(lifecycle);
        release();
        analysisThread.shutdown();
    }

    /** One identity per bind. All asynchronous events check that their session is still live. */
    private final class Session {
        final int index;
        final Lens lens;
        final boolean remember;
        final int rotation;
        final Runnable timeout = () -> reject("相机没有返回画面");
        final Observer<CameraState> stateObserver = this::onState;
        Camera camera;
        Preview display;
        ImageAnalysis analysis;
        volatile boolean ready;
        volatile long acceptFrom = Long.MIN_VALUE;
        String lastPhysical;
        boolean started;
        boolean realtime;

        Session(int index, boolean remember) {
            this.index = index;
            this.remember = remember;
            rotation = preview.getDisplay() == null ? android.view.Surface.ROTATION_0 : preview.getDisplay().getRotation();
            lens = catalog.lenses.get(index);
        }

        void bind() {
            Preview.Builder p = new Preview.Builder().setResolutionSelector(RESOLUTION)
                    .setTargetRotation(rotation)
                    .setTargetFrameRate(new Range<>(30, 30));
            ImageAnalysis.Builder a = new ImageAnalysis.Builder().setResolutionSelector(RESOLUTION)
                    .setTargetRotation(rotation)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    // Rotate during native RGBA conversion, before copying into the model bitmap.
                    .setOutputImageRotationEnabled(true)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST);
            if (lens.physicalId() != null) {
                // Pin *both* streams to the same physical sensor in the logical session.
                new Camera2Interop.Extender<>(p).setPhysicalCameraId(lens.physicalId());
                new Camera2Interop.Extender<>(a).setPhysicalCameraId(lens.physicalId());
            } else {
                new Camera2Interop.Extender<>(p).setSessionCaptureCallback(
                        new CameraCaptureSession.CaptureCallback() {
                            @Override public void onCaptureCompleted(@NonNull CameraCaptureSession s,
                                    @NonNull CaptureRequest request, @NonNull TotalCaptureResult result) {
                                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || !ready) return;
                                String id = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID);
                                if (id == null || id.equals(lastPhysical)) return;
                                boolean changed = lastPhysical != null;
                                lastPhysical = id;
                                if (changed) physicalChanged(result.get(CaptureResult.SENSOR_TIMESTAMP));
                            }
                        });
            }
            display = p.build();
            display.setSurfaceProvider(preview.getSurfaceProvider());
            analysis = a.build();
            analysis.setAnalyzer(analysisThread, this::analyze);
            ViewPort viewPort = preview.getViewPort(rotation);
            if (viewPort == null) {
                viewPort = new ViewPort.Builder(new Rational(16, 9), analysis.getTargetRotation())
                        .setScaleType(ViewPort.FIT).build();
            }
            UseCaseGroup group = new UseCaseGroup.Builder().setViewPort(viewPort)
                    .addUseCase(display).addUseCase(analysis).build();
            camera = provider.bindToLifecycle(owner, catalog.selector(lens), group);
            var clock = Camera2CameraInfo.from(camera.getCameraInfo()).getCameraCharacteristic(
                    CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE);
            realtime = lens.physicalId() == null && clock != null
                    && clock == CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME;
            main.postDelayed(timeout, FIRST_FRAME_TIMEOUT_MS);
            camera.getCameraInfo().getCameraState().observe(owner, stateObserver);
            ZoomState zoomState = camera.getCameraInfo().getZoomState().getValue();
            // A rebind can reuse the same logical CameraControl. Undo any previous wide zoom.
            if (lens.zoom() == 1 && (zoomState == null || zoomState.getZoomRatio() == 1)) {
                ready = true;
                return;
            }
            var zoom = camera.getCameraControl().setZoomRatio(lens.zoom());
            zoom.addListener(() -> {
                if (current != this) return;
                try {
                    zoom.get();
                    ready = true;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    reject("变焦中断");
                } catch (ExecutionException | RuntimeException e) {
                    reject("系统变焦不可用");
                }
            }, owner.getMainExecutor());
        }

        void onState(CameraState state) {
            if (current != this || state.getError() == null) return;
            int code = state.getError().getCode();
            if (code == CameraState.ERROR_CAMERA_IN_USE || code == CameraState.ERROR_MAX_CAMERAS_IN_USE) {
                listener.onStatus("相机被占用，正在等待释放");
            } else if (state.getError().getType() == CameraState.ErrorType.CRITICAL) {
                reject("相机错误 " + code);
            }
        }

        void reject(String message) {
            // Avoid binding recursively from inside CameraX state or lifecycle dispatch.
            main.post(() -> {
                if (current != this || !active()) return;
                failed.add(index);
                open(Lens.choose(catalog.lenses, null, failed, preferFront), false, message + "，改用");
            });
        }

        void physicalChanged(Long timestamp) {
            ready = false;
            if (timestamp != null) acceptFrom = timestamp;
            main.post(() -> {
                if (current != this) return;
                invalidateSource();
                listener.onStatus("系统已切换镜头，请重新校准");
                ready = true;
            });
        }

        void analyze(ImageProxy image) {
            try {
                long source = generation;
                if (current != this || !ready || image.getImageInfo().getTimestamp() < acceptFrom) return;
                if (!started) {
                    started = true;
                    main.post(() -> {
                        if (current != this) return;
                        main.removeCallbacks(timeout);
                        if (remember) preferences.edit().putString(PREFERENCE, lens.key()).apply();
                    });
                }
                double focal = lens.optics().pixels(image.getWidth(), image.getHeight(), lens.zoom());
                if (current == this && ready && image.getImageInfo().getTimestamp() >= acceptFrom) {
                    long delivery = realtime ? SystemClock.elapsedRealtimeNanos() - image.getImageInfo().getTimestamp() : -1;
                    listener.onFrame(image, focal, source, Math.max(-1, delivery));
                }
            } finally {
                image.close();
            }
        }
    }
}
