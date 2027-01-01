package io.pocketosc.pose;

import android.system.Os;

import java.io.File;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtHardwareDevice;
import ai.onnxruntime.OrtSession;

/** One process-wide plugin registration for both Fit1 and GLR. Only HTP may run the graph. */
final class QnnHtp {
    private static final String PROVIDER = "QNNExecutionProvider";
    private static boolean registered;

    private QnnHtp() {}

    static synchronized void configure(OrtEnvironment env, OrtSession.SessionOptions options,
                                       String directory) throws Exception {
        if (!registered) {
            Os.setenv("ADSP_LIBRARY_PATH", directory + ";/vendor/lib/rfsa/adsp;/vendor/dsp", true);
            env.registerExecutionProviderLibrary(PROVIDER, new File(directory, "libonnxruntime_providers_qnn.so").getPath());
            registered = true;
        }
        for (var ep : env.getEpDevices()) {
            if (!PROVIDER.equals(ep.getEpName()) || ep.getDevice().getType() != OrtHardwareDevice.OrtHardwareDeviceType.NPU) continue;
            options.addConfigEntry("session.disable_cpu_ep_fallback", "1");
            Map<String, String> settings = new HashMap<>();
            settings.put("backend_path", new File(directory, "libQnnHtp.so").getPath());
            settings.put("htp_performance_mode", "burst");
            options.addExecutionProvider(Collections.singletonList(ep), settings);
            return;
        }
        throw new IllegalStateException("QNN NPU unavailable");
    }
}
