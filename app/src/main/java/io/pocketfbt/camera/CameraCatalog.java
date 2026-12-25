package io.pocketfbt.camera;

import android.graphics.Rect;
import android.hardware.camera2.CameraCharacteristics;
import android.util.Log;
import android.util.Size;
import android.util.SizeF;

import androidx.annotation.OptIn;
import androidx.camera.camera2.interop.Camera2CameraInfo;
import androidx.camera.camera2.interop.ExperimentalCamera2Interop;
import androidx.camera.core.CameraInfo;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ZoomState;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.pocketfbt.camera.Lens.Kind;
import io.pocketfbt.camera.Lens.Optics;

@OptIn(markerClass = ExperimentalCamera2Interop.class)
final class CameraCatalog {
    private static final String TAG = "CameraCatalog";
    private final Map<String, CameraSelector> selectors = new HashMap<>();
    final List<Lens> lenses = new ArrayList<>();

    CameraCatalog(List<CameraInfo> cameras) {
        for (CameraInfo camera : cameras) {
            selectors.put(id(camera), camera.getCameraSelector());
        }
        Optics main = null;
        for (CameraInfo camera : cameras) {
            String id = id(camera);
            Optics optics = optics(camera);
            if (camera.getLensFacing() != CameraSelector.LENS_FACING_BACK) {
                Kind kind = camera.getLensFacing() == CameraSelector.LENS_FACING_FRONT
                        ? Kind.FRONT : Kind.OTHER;
                lenses.add(new Lens(id, null, kind, 1, optics));
                continue;
            }

            // CameraX's default back selector takes the first matching public camera.
            if (main == null) {
                main = optics;
                lenses.add(new Lens(id, null, Kind.MAIN, 1, main));
                ZoomState state = camera.getZoomState().getValue();
                if (state != null && state.getMinZoomRatio() > 0 && state.getMinZoomRatio() < 1) {
                    lenses.add(new Lens(id, null, Kind.WIDE_ZOOM, state.getMinZoomRatio(), main));
                }
            } else {
                addRear(id, null, optics, main);
            }
            try {
                for (CameraInfo physical : camera.getPhysicalCameraInfos()) {
                    String child = id(physical);
                    if (!selectors.containsKey(child)) addRear(id, child, optics(physical), main);
                }
            } catch (RuntimeException e) {
                // A missing physical metadata block should not hide the logical camera.
                Log.w(TAG, "Cannot enumerate physical outputs of " + id, e);
            }
        }
        lenses.sort(Comparator.comparing(Lens::kind).thenComparing(Lens::key));
    }

    CameraSelector selector(Lens lens) {
        return selectors.get(lens.cameraId());
    }

    private void addRear(String id, String physical, Optics optics, Optics main) {
        Kind kind = optics.widerThan(main) ? Kind.ULTRA_WIDE : Kind.OTHER_REAR;
        lenses.add(new Lens(id, physical, kind, 1, optics));
    }

    private static String id(CameraInfo info) {
        return Camera2CameraInfo.from(info).getCameraId();
    }

    // CameraX 1.5.3 physical CameraInfo objects throw for getIntrinsicZoomRatio().
    private static Optics optics(CameraInfo info) {
        try {
            Camera2CameraInfo c = Camera2CameraInfo.from(info);
            Rect active = c.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
            Rect raw = c.getCameraCharacteristic(
                    CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE);
            float[] k = c.getCameraCharacteristic(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION);
            if (raw == null) raw = active;
            if (k != null && k.length >= 2 && k[0] > 0 && k[1] > 0 && raw != null && !raw.isEmpty()) {
                return new Optics(k[0] / raw.width(), k[1] / raw.height());
            }
            float[] focals = c.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
            SizeF mm = c.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
            Size array = c.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE);
            if (focals == null || focals.length == 0 || mm == null) return Optics.UNKNOWN;
            double width = mm.getWidth(), height = mm.getHeight();
            if (array != null && active != null && !active.isEmpty()) {
                width *= (double) active.width() / array.getWidth();
                height *= (double) active.height() / array.getHeight();
            }
            return new Optics(focals[0] / width, focals[0] / height);
        } catch (RuntimeException e) {
            Log.w(TAG, "Lens metadata unavailable", e);
            return Optics.UNKNOWN;
        }
    }
}
