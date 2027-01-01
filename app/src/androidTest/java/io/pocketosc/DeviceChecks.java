package io.pocketosc;

import io.pocketosc.chat.Delivery;
import io.pocketosc.network.OscSettings;
import io.pocketosc.network.OscTarget;
import io.pocketosc.quest.QuestMonitor;
import io.pocketosc.quest.Reading;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;

import java.util.Locale;
import java.util.Arrays;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import io.pocketosc.pose.PoseModels;
import io.pocketosc.components.ComponentState;
import io.pocketosc.components.Phase;

/** On-device checks. Camera use requires the explicit -e camera yes instrumentation argument. */
public final class DeviceChecks extends Instrumentation {
    private String glrReplay;
    private boolean faceReplay, faceMotion, trackingUi, trackerReplay;
    private boolean camera, replay, stability, partial, foreground, controller, screenOff, layout, notifications, components;
    private int screenSeconds;
    private String review, quest, downloads, acceleration, engineSetup, benchmark, gameMic, routeRestart;
    private String hostedSettings;
    private String adbFixture;
    private String modelSharing, extensionPackage, onlineCaptions;
    private int stance = -1;
    private int stride = 1;
    private boolean heart, browserVoice, webServices, gpuSampling;
    private boolean headless, translationOnly, manualMt, manualSpeech, speechCpu, voiceCapture, captionRoute, questWindow, qnnAsr;
    private boolean extensionLayout, extensionInstall, picoWindow, picoCapture, picoLong, releaseArchive;
    private boolean releaseCheck, modelDevices, screenProtection, gallery, motion, glass, landscape, shallow, cpuAsr, senseVoice, online, webRoutes, dictation, fixtureWindow;
    private final Bundle results = new Bundle();
    private MainActivity screen;
    private FixtureDisplay display;
    boolean usesFixtureWindow() { return display != null; }
    @Override public Activity startActivitySync(Intent intent) {
        return display == null ? super.startActivitySync(intent) : display.launch(this, intent);
    }

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        extensionInstall = arguments != null && "install".equals(arguments.getString("extensionLayout"));
        extensionLayout = extensionInstall || arguments != null && "yes".equals(arguments.getString("extensionLayout"));
        extensionPackage = arguments == null ? null : arguments.getString("extensionPackage");
        releaseCheck = arguments != null && "yes".equals(arguments.getString("releaseCheck"));
        releaseArchive = arguments != null && "archive".equals(arguments.getString("releaseCheck"));
        engineSetup = arguments == null ? null : arguments.getString("engineSetup");
        benchmark = arguments == null ? null : arguments.getString("benchmark");
        trackingUi = arguments != null && "yes".equals(arguments.getString("trackingUi"));
        trackerReplay = arguments != null && "yes".equals(arguments.getString("trackerReplay"));
        faceMotion = arguments != null && "motion".equals(arguments.getString("faceReplay"));
        glrReplay = arguments == null ? null : arguments.getString("glrReplay");
        faceReplay = glrReplay != null || faceMotion || arguments != null && "yes".equals(arguments.getString("faceReplay"));
        camera = arguments != null && "yes".equals(arguments.getString("camera"));
        motion = arguments != null && "yes".equals(arguments.getString("motion"));
        shallow = arguments != null && "yes".equals(arguments.getString("shallow"));
        landscape = shallow || arguments != null && "yes".equals(arguments.getString("landscape"));
        glass = landscape || arguments != null && "yes".equals(arguments.getString("glass"));
        fixtureWindow = arguments != null && "yes".equals(arguments.getString("fixtureWindow"));
        modelDevices = arguments != null && "yes".equals(arguments.getString("modelDevices"));
        gallery = arguments != null && "yes".equals(arguments.getString("gallery"));
        layout = arguments != null && "yes".equals(arguments.getString("layout"));
        translationOnly = arguments != null && "yes".equals(arguments.getString("translation"));
        manualMt = arguments != null && "yes".equals(arguments.getString("manualMt"));
        manualSpeech = arguments != null && "yes".equals(arguments.getString("manualSpeech"));
        speechCpu = arguments != null && "yes".equals(arguments.getString("speechCpu"));
        picoLong = arguments != null && "picoLong".equals(arguments.getString("voiceCapture"));
        picoCapture = picoLong || arguments != null && "pico".equals(arguments.getString("voiceCapture"));
        voiceCapture = picoCapture || arguments != null && "yes".equals(arguments.getString("voiceCapture"));
        captionRoute = arguments != null && "yes".equals(arguments.getString("captionRoute"));
        gameMic = arguments == null ? null : arguments.getString("gameMic");
        dictation = arguments != null && "yes".equals(arguments.getString("dictation"));
        webServices = arguments != null && "yes".equals(arguments.getString("webServices"));
        browserVoice = arguments != null && "yes".equals(arguments.getString("browserVoice"));
        gpuSampling = arguments != null && "yes".equals(arguments.getString("gpuSampling"));
        heart = arguments != null && "yes".equals(arguments.getString("heart"));
        webRoutes = arguments != null && "yes".equals(arguments.getString("webRoutes"));
        online = arguments != null && "yes".equals(arguments.getString("online"));
        onlineCaptions = arguments == null ? null : arguments.getString("onlineCaptions");
        routeRestart = arguments == null ? null : arguments.getString("routeRestart");
        adbFixture = arguments == null ? null : arguments.getString("adbFixture");
        modelSharing = arguments == null ? null : arguments.getString("modelSharing");
        cpuAsr = arguments != null && "yes".equals(arguments.getString("cpuAsr"));
        senseVoice = arguments != null && "yes".equals(arguments.getString("senseVoice"));
        acceleration = arguments == null ? null : arguments.getString("acceleration");
        qnnAsr = arguments != null && "yes".equals(arguments.getString("qnnAsr"));
        picoWindow = arguments != null && "yes".equals(arguments.getString("picoWindow"));
        questWindow = picoWindow || arguments != null && "yes".equals(arguments.getString("questWindow"));
        screenProtection = arguments != null && "yes".equals(arguments.getString("screenProtection"));
        controller = arguments != null && "yes".equals(arguments.getString("controller"));
        components = arguments != null && "yes".equals(arguments.getString("components"));
        screenOff = arguments != null && "yes".equals(arguments.getString("screenOff"));
        notifications = arguments != null && "yes".equals(arguments.getString("notifications"));
        if (screenOff) screenSeconds = Math.max(13, Math.min(180, Integer.parseInt(arguments.getString("screenSeconds", "30"))));
        foreground = arguments != null && "yes".equals(arguments.getString("foreground"));
        replay = arguments != null && "yes".equals(arguments.getString("replay"));
        partial = arguments != null && "yes".equals(arguments.getString("partial"));
        stability = arguments != null && "yes".equals(arguments.getString("stability"));
        downloads = arguments == null ? null : arguments.getString("download");
        quest = arguments == null ? null : arguments.getString("quest");
        review = arguments == null ? null : arguments.getString("review");
        if (review != null) {
            stance = Integer.parseInt(arguments.getString("stance", "-1"));
            stride = Integer.parseInt(arguments.getString("stride", "1"));
        }
        headless = arguments != null && "yes".equals(arguments.getString("headless"));
        start();
    }

    @Override public void onStart() {
        int code = Activity.RESULT_OK;
        Activity preview = null;
        try {
            if (releaseArchive) {
                ReleaseArchiveChecks.run(getTargetContext(), results);
                results.putString("result", "PASS");
                return;
            }
            require(!extensionLayout || fixtureWindow, "Extension layout requires fixtureWindow");
            require(!shallow || fixtureWindow, "Shallow layout requires fixtureWindow");
            if (fixtureWindow) {
                require(!camera && !screenOff && !notifications, "Only in-app fixture windows");
                display = new FixtureDisplay(this, landscape, shallow, "localized".equals(benchmark) || modelSharing != null || extensionLayout && !landscape);
            }
            require(!trackingUi || fixtureWindow, "Tracking layout requires the private display");
            if (trackerReplay) {
                require(fixtureWindow, "Tracker replay requires the private display");
                preview = startActivitySync(new Intent(getTargetContext(), MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                var library = ((MainActivity) preview).models;
                waitUntil(() -> !readUi(library::getChecking), "Model scan");
                ReplayChecks.selections(getTargetContext(), results);
                results.putString("result", "PASS");
                return;
            }
            if (faceReplay) {
                require(fixtureWindow, "Face replay requires the private display");
                preview = startActivitySync(new Intent(getTargetContext(), MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                FaceChecks.run(this, (MainActivity) preview, results, faceMotion, glrReplay);
                results.putString("result", "PASS");
                return;
            }
            if ("hosted".equals(engineSetup) || "htp".equals(engineSetup)) {
                require(fixtureWindow, "Hosted runtime checks require the isolated fixture window");
                hostedSettings = TEST_SETTINGS + ".hosted-" + SystemClock.elapsedRealtimeNanos();
                HostedEngineChecks.run(this, hostedSettings, results, "htp".equals(engineSetup));
                results.putString("result", "PASS");
                return;
            }
            if (modelSharing != null) {
                require(fixtureWindow, "Use a private fixture display for model sharing");
                ModelSharingChecks.run(this, TEST_SETTINGS, modelSharing, results);
                results.putString("result", "PASS");
                return;
            }
            if (dictation) {
                DictationChecks.run(this, TEST_SETTINGS, results);
                results.putString("result", "PASS");
                return;
            }
            if (extensionPackage != null) {
                require(fixtureWindow, "Use a private fixture display for extension packages");
                preview = startActivitySync(new Intent(getTargetContext(), MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                ExtensionPackageChecks.run(this, (MainActivity) preview, extensionPackage, results);
                results.putString("result", "PASS");
                return;
            }
            if (heart || gpuSampling) {
                require(fixtureWindow, "Monitor checks require the isolated fixture window");
                preview = startActivitySync(new Intent(getTargetContext(), MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                if (gpuSampling) GpuSamplingChecks.run(this);
                if (heart) HeartChecks.run(this);
                results.putString("result", "PASS");
                return;
            }
            if (webServices) {
                require(fixtureWindow, "Use the isolated display for service checks");
                hostedSettings = TEST_SETTINGS + ".services-" + SystemClock.elapsedRealtimeNanos();
                WebServiceChecks.run(this, hostedSettings);
                results.putString("result", "PASS");
                return;
            }
            if (webRoutes) {
                if (fixtureWindow) {
                    preview = startActivitySync(new Intent(getTargetContext(), MainActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                }
                NewRouteChecks.run(this);
                results.putString("result", "PASS");
                return;
            }
            if (adbFixture != null) {
                AdbChecks.run(this, adbFixture);
                results.putString("result", "PASS");
                return;
            }
            if (routeRestart != null) {
                OnlineChecks.routeRestart(this, routeRestart);
                results.putString("result", "PASS");
                return;
            }
            if (onlineCaptions != null) {
                require(fixtureWindow, "Use a private display for online captions");
                hostedSettings = TEST_SETTINGS + ".captions-" + SystemClock.elapsedRealtimeNanos();
                OnlineCaptionChecks.run(this, hostedSettings, onlineCaptions, results);
                results.putString("result", "PASS");
                return;
            }
            if (online) {
                OnlineChecks.run(this);
                results.putString("result", "PASS");
                return;
            }
            if (manualSpeech) {
                ManualChecks.voice(this, MANUAL_SPEECH_SETTINGS, results, foreground);
                results.putString("result", "PASS");
                return;
            }
            if (screenProtection) {
                ScreenProtectionChecks.run(this, TEST_SETTINGS);
                results.putString("result", "PASS");
                return;
            }
            if (qnnAsr || cpuAsr || senseVoice || acceleration != null) {
                if (foreground) {
                    require("io.pocketosc.check".equals(getTargetContext().getPackageName()), "Use the isolated check APK");
                    MainActivity owner = (MainActivity) startActivitySync(new Intent(getTargetContext(), MainActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    preview = owner;
                    runOnMainSync(() -> owner.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON));
                    // Keep the cold integrity scan out of the measured recognition window.
                    long deadline = SystemClock.elapsedRealtime() + 90_000;
                    while (owner.tools.getComponents().getChecking()) {
                        require(SystemClock.elapsedRealtime() < deadline, "Component scan timed out");
                        SystemClock.sleep(50);
                    }
                }
                if (acceleration != null) AccelerationChecks.run(this, results, acceleration);
                else if (cpuAsr) CpuAsrCheck.run(this, results);
                else if (senseVoice) SenseVoiceCheck.run(this, results);
                else QnnAsrCheck.run(this, results);
                results.putString("result", "PASS");
                return;
            }
            if (gameMic != null) {
                // Keep the read-only poll alive on phones that suspend windowless instrumentation.
                if (fixtureWindow) preview = startActivitySync(new Intent(getTargetContext(), MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                VoiceDeviceCheck.gameMic(this, gameMic, results);
                results.putString("result", "PASS");
                return;
            }
            if (captionRoute) {
                VoiceDeviceCheck.route(this, results);
                results.putString("result", "PASS");
                return;
            }
            if (voiceCapture) {
                require(!picoCapture || fixtureWindow, "Use a private display for PICO simulation");
                VoiceDeviceCheck.run(this, TEST_SETTINGS, results, picoCapture, picoLong);
                results.putString("result", "PASS");
                return;
            }
            if (speechCpu || manualMt) {
                require("io.pocketosc.check".equals(getTargetContext().getPackageName()), "Use the isolated check APK");
                getTargetContext().getSharedPreferences(TEST_SETTINGS, Context.MODE_PRIVATE).edit()
                        .clear().putString("address", "").commit();
                preview = startActivitySync(new Intent(getTargetContext(), MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            }
            if (speechCpu) {
                ManualChecks.speech(this, results);
                results.putString("result", "PASS");
                return;
            }
            if (manualMt) {
                ManualChecks.run(this, TEST_SETTINGS, results);
                results.putString("result", "PASS");
                return;
            }
            if (trackingUi || extensionLayout || benchmark != null || releaseCheck || engineSetup != null || modelDevices || gallery || layout || translationOnly || motion || glass) {
                require(engineSetup == null || fixtureWindow && ("empty".equals(engineSetup) ||
                        "install".equals(engineSetup) || "online".equals(engineSetup) || "qnn".equals(engineSetup)),
                        "Engine setup uses the isolated fixture window only");
                require(benchmark == null || fixtureWindow, "Benchmark UI uses the isolated fixture window only");
                LayoutChecks.run(this, TEST_SETTINGS, translationOnly, gallery, motion, glass, landscape,
                        modelDevices, engineSetup, releaseCheck, benchmark, extensionLayout, extensionInstall, trackingUi);
                results.putString("result", "PASS");
                return;
            }
            if (questWindow) {
                QuestWindowChecks.run(this, TEST_SETTINGS, picoWindow);
                results.putString("result", "PASS");
                return;
            }
            if (components) {
                ComponentChecks.run(this, TEST_SETTINGS, results, notifications);
                results.putString("result", "PASS");
                return;
            }
            if (controller) {
                checkController();
                results.putString("result", "PASS");
                return;
            }
            if (quest != null) {
                checkQuest(quest);
                results.putString("result", "PASS");
                return;
            }
            if (downloads != null) {
                checkDownloads();
                results.putString("result", "PASS");
                return;
            }
            if (foreground && !camera) {
                preview = startActivitySync(new Intent(getTargetContext(), MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            }
            if (review != null) {
                VideoReview.run(getTargetContext(), results, PoseModels.valueOf(review), stance, stride);
                results.putString("result", "PASS");
                return;
            }
            if (headless) VideoReview.headless(getTargetContext(), results);
            checkRotation();
            checkModels();
            if (replay) ReplayChecks.run(getTargetContext(), results);
            if (partial) ReplayChecks.partial(getTargetContext(), results);
            if (stability) StabilityChecks.run(getTargetContext(), results);
            if (camera) checkCamera();
            results.putString("result", "PASS");
        } catch (Throwable failure) {
            results.putString("failure", Log.getStackTraceString(failure));
            code = Activity.RESULT_CANCELED;
        } finally {
            if (preview != null) runOnMainSync(preview::finish);
            if (display != null) display.close();
            finish(code, results);
        }
    }

    static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    void checkRotation() {
        for (int degrees : new int[]{0, 90, 180, 270}) {
            Bitmap image = Bitmap.createBitmap(3, 2, Bitmap.Config.ARGB_8888);
            image.setPixel(0, 0, Color.GREEN);
            Bitmap result = FrameAnalyzer.rotate(image, degrees);
            int x = degrees == 0 || degrees == 270 ? 0 : result.getWidth()-1;
            int y = degrees == 0 || degrees == 90 ? 0 : result.getHeight()-1;
            require(result.getWidth() == (degrees % 180 == 0 ? 3 : 2) && result.getPixel(x, y) == Color.GREEN,
                    "Unmirrored rotation failed at " + degrees);
            var crop = new android.graphics.RectF(0, 0, 1, 1);
            FrameAnalyzer.rotateCrop(crop, 3, 2, degrees);
            require(crop.left == x && crop.top == y && crop.width() == 1 && crop.height() == 1,
                    "Rotation mismatch in preview crop at " + degrees);
            result.recycle();
        }
        results.putString("rotation", "PASS");
    }

    void checkModels() {
        for (var model : new PoseModels[]{PoseModels.FULL, PoseModels.LITE}) {
            try (var estimator = model.open(getTargetContext())) {
                for (int i = 0; i < 3; i++) {
                    Bitmap image = Bitmap.createBitmap(720, 1280, Bitmap.Config.ARGB_8888);
                    image.eraseColor(Color.BLACK);
                    var pose = estimator.estimate(image, 1_000_000L + i, 900);
                    require(pose.joints().isEmpty() && pose.width() == 720 && pose.height() == 1280
                            && pose.timestampNanos() == 1_000_000L + i, model + " blank frame");
                    if (!image.isRecycled()) image.recycle();
                }
            }
            results.putString(model.name(), "PASS");
        }
    }

    private static final String TEST_SETTINGS = "pocketosc.instrumentation";
    private static final String MANUAL_SPEECH_SETTINGS = TEST_SETTINGS + ".manual-speech";

    @Override public void callActivityOnCreate(Activity activity, Bundle savedInstanceState) {
        if (activity instanceof MainActivity main) {
            main.settingsName = hostedSettings != null ? hostedSettings : manualSpeech ? MANUAL_SPEECH_SETTINGS : TEST_SETTINGS;
            var preferences = main.getSharedPreferences(main.settingsName, Context.MODE_PRIVATE);
            if (questWindow) preferences.edit().remove("backgroundSettingsPromptSeen").commit();
            else preferences.edit().putBoolean("backgroundSettingsPromptSeen", true).commit();
        }
        super.callActivityOnCreate(activity, savedInstanceState);
    }

    // Optional browser integration test. Never bind Wi-Fi or touch the normal preferences.
    private void checkController() throws Exception {
        var config = getTargetContext().getSharedPreferences(TEST_SETTINGS, Context.MODE_PRIVATE);
        config.edit().clear().putString("address", "").commit();
        screen = (MainActivity) startActivitySync(new Intent(getTargetContext(), MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try {
            var loopback = java.net.InetAddress.getByName("127.0.0.1");
            runOnMainSync(() -> screen.remote.open(loopback, 0));
            waitUntil(() -> readUi(screen.tools::getWebInfo).startsWith("http://"), "Controller bind");
            if (browserVoice) {
                require(fixtureWindow, "Use the isolated display for browser voice");
                BrowserVoiceChecks.prepare(this, screen);
            }
            String url = readUi(screen.tools::getWebInfo).split("\\s+")[0];
            var urlStatus = new Bundle();
            urlStatus.putString("controller", url);
            urlStatus.putString("secureController", readUi(screen.remote::secureAddress));
            urlStatus.putString("certificate", readUi(screen.remote::fingerprint));
            sendStatus(1, urlStatus);
            long end = SystemClock.elapsedRealtime() + 120_000;
            while (readUi(screen.tools::getPeer).isEmpty() && SystemClock.elapsedRealtime() < end) SystemClock.sleep(100);
            require("127.0.0.1".equals(readUi(screen.tools::getPeer)), "Missing loopback browser");
            // Screenshot runs exercise all four languages and local inference after the browser connects.
            end = SystemClock.elapsedRealtime() + 240_000;
            while (readUi(screen.remote::enabled) && SystemClock.elapsedRealtime() < end) SystemClock.sleep(150);
            require(!readUi(screen.remote::enabled) && readUi(screen.tools::getPeer).isEmpty(), "Browser did not close the panel");
            require(!readUi(screen.ui::getCameraOpen), "Camera opened during controller test");
            if (browserVoice) BrowserVoiceChecks.checkClosed(this, screen);
        } finally {
            runOnMainSync(screen.tools::stopAll);
            runOnMainSync(screen::finish);
            waitForIdleSync();
            config.edit().clear().commit();
        }
    }

    // Explicitly opt in to a read-only ADB connection. OSC is always sent to loopback.
    private void checkQuest(String host) throws Exception {
        var config = getTargetContext().getSharedPreferences(TEST_SETTINGS, Context.MODE_PRIVATE);
        config.edit().clear().putBoolean("useTelemetry", true).putString("quest", host)
                .putString("chatHost", "127.0.0.1").putString("chatPort", "9034").commit();
        screen = (MainActivity) startActivitySync(new Intent(getTargetContext(), MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        QuestMonitor monitor = screen.monitor;
        try (var receiver = new java.net.DatagramSocket(0, java.net.InetAddress.getByName("127.0.0.1"))) {
            require(new OscTarget("127.0.0.1", 9034).equals(readUi(screen.osc::getTarget))
                    && !config.contains("chatHost") && !config.contains("chatPort"), "Legacy OSC migration");
            receiver.setSoTimeout(3000);
            runOnMainSync(() -> {
                require(screen.setOscTarget(new OscTarget("127.0.0.1", receiver.getLocalPort())), "OSC selection");
                require(screen.osc.getTarget().equals(new OscSettings(config).getTarget()), "Destination not saved");
                require(host.equals(monitor.getHost()), "Changing OSC changed Quest ADB");
                monitor.start();
            });
            long deadline = SystemClock.elapsedRealtime() + 39000;
            while (!readUi(monitor::getReady) && readUi(monitor::getRunning)
                    && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100);
            require(readUi(monitor::getReady), "Quest ADB: " + readUi(monitor::getError));
            Reading sample = readUi(monitor::getReading);
            results.putString("sample", sample.getMessage());
            require(sample.getCpu() != null && sample.getRam() != null, "Missing system counters");
            for (boolean publish : new boolean[]{false, true}) {
                runOnMainSync(() -> screen.chat.send(publish ? Delivery.REPEAT : Delivery.DRAFT));
                var packet = new java.net.DatagramPacket(new byte[512], 512);
                receiver.receive(packet);
                String data = new String(packet.getData(), 0, packet.getLength(), java.nio.charset.StandardCharsets.UTF_8);
                require(data.startsWith("/chatbox/input\0\0" + (publish ? ",sTF" : ",sFF")) && data.contains("CPU "), "Chatbox packet");
                waitUntil(() -> !readUi(screen.chat::getSending), "OSC send");
            }
            long started = SystemClock.elapsedRealtime();
            var oldScreen = screen;
            runOnMainSync(oldScreen::recreate);
            waitUntil(() -> readUi(() -> oldScreen.tools.getScreen() != null && oldScreen.tools.getScreen() != oldScreen), "Recreate");
            screen = readUi(oldScreen.tools::getScreen);
            require(screen.monitor == monitor && readUi(screen.chat::getPublishing), "Lost session on recreation");
            runOnMainSync(() -> {
                screen.ui.setPage(Page.TRACKING);
                screen.moveTaskToBack(true);
            });
            waitUntil(() -> readUi(screen.tools::getScreen) == null, "Application backgrounded");
            receiver.setSoTimeout(8500);
            var next = new java.net.DatagramPacket(new byte[512], 512);
            receiver.receive(next);
            long interval = SystemClock.elapsedRealtime() - started;
            require(interval > 4500 && interval < 5750, "Unexpected broadcast cadence");
            results.putLong("intervalMs", interval);
            require(readUi(screen.chat::getPublishing), "Tab change ended monitoring");
            require(!readUi(() -> screen.setOscTarget(new OscTarget())), "Changed target while publishing");
            require(readUi(monitor::getFresh), "No background samples");
            results.putString("background", "fresh telemetry and OSC after activity recreation and background");
            if (screenOff) checkScreenOff(receiver, monitor);
            readUi(monitor::getSocket).shutdownInput();
            waitUntil(() -> readUi(monitor::getRetry) > 0, "Lost ADB");
            require(!readUi(screen.chat::getPublishing) && readUi(monitor::getReading) == null
                    && readUi(monitor::getRunning), "Stale data after socket EOF");
            waitUntil(() -> readUi(monitor::getReady), "Reconnect ADB");
            require(!readUi(screen.chat::getPublishing), "Unexpected automatic broadcast on reconnect");
            require(readUi(screen.chat::getOutput).contains("监控广播已停止"), "Lost reason for stopped broadcast");
            require(readUi(monitor::getRetry) == 0, "Reconnect state not cleared");
            if (screenOff) require(!getTargetContext().getSystemService(android.os.PowerManager.class).isInteractive(),
                    "Display woke during ADB reconnection");
            results.putString("disconnect", "cleared, automatically reconnected, no broadcast");
            if (notifications) {
                require(readUi(() -> screen.chat.send(Delivery.REPEAT)), "Background repeat");
                receiver.setSoTimeout(3000);
                receiver.receive(next);
                runOnMainSync(() -> screen.chat.edit(screen.chat.getInput().edit("late edit")));
                require(!readUi(screen.chat::getPreview).contains("late edit"), "Late editor changed broadcast");
                useAction("停止广播");
                waitUntil(() -> !readUi(screen.chat::getPublishing), "Notification mute");
                require(readUi(monitor::getRunning), "Mute stopped monitoring");
                waitUntil(() -> notificationAction("停止广播") == null, "Remove stale mute action");
            }
            runOnMainSync(screen::finish);
            waitUntil(() -> readUi(screen.tools::getScreen) == null, "Background");
            SystemClock.sleep(2000);
            require(readUi(monitor::getFresh), "Monitor stopped in background");
            readUi(monitor::getSocket).shutdownInput();
            waitUntil(() -> readUi(monitor::getRetry) > 0, "Reconnect cancellation");
            if (notifications) useAction("全部停止");
            else runOnMainSync(screen.tools::stopAll);
            waitUntil(() -> !readUi(monitor::getRunning), "Explicit stop");
            SystemClock.sleep(1700);
            require(readUi(monitor::getSocket) == null, "Reconnected after stop");
            require(!readUi(screen.chat::getPublishing) && readUi(monitor::getReading) == null, "Stale monitor state");
            if (notifications) {
                waitUntil(() -> notificationAction("全部停止") == null, "Dismiss foreground notification");
                results.putString("notifications", "mute, continue monitoring, stop all, dismissed");
            }
            results.putString("chatbox", "loopback PASS");
        } finally {
            runOnMainSync(screen.tools::stopAll);
            runOnMainSync(screen::finish);
            waitForIdleSync();
            config.edit().clear().commit();
        }
    }

    private PendingIntent notificationAction(String title) {
        var manager = getTargetContext().getSystemService(NotificationManager.class);
        for (var item : manager.getActiveNotifications()) {
            var actions = item.getNotification().actions;
            if (actions == null) continue;
            for (var action : actions) if (title.contentEquals(action.title)) return action.actionIntent;
        }
        return null;
    }

    private void useAction(String title) throws PendingIntent.CanceledException {
        waitUntil(() -> notificationAction(title) != null, "Notification action " + title);
        notificationAction(title).send();
    }

    // An external driver or the user turns the screen off. This test never dismisses a lock screen.
    private void checkScreenOff(java.net.DatagramSocket receiver, QuestMonitor monitor) throws Exception {
        Context context = getTargetContext();
        var power = context.getSystemService(android.os.PowerManager.class);
        var lock = context.getSystemService(android.app.KeyguardManager.class);
        var signal = new Bundle();
        signal.putString("screen", "ready");
        sendStatus(1, signal);
        waitUntil(() -> !power.isInteractive(), "Waiting for screen off");
        long start = SystemClock.elapsedRealtime();
        long previous = 0;
        int count = 0;
        boolean locked = false;
        long uptime = SystemClock.uptimeMillis();
        int baseline = readUi(monitor::getSampleCount);
        receiver.setSoTimeout(1000);
        while (SystemClock.elapsedRealtime() - start < screenSeconds * 1000L) {
            var packet = new java.net.DatagramPacket(new byte[1024], 1024);
            try {
                receiver.receive(packet);
            } catch (java.net.SocketTimeoutException pending) {
                long elapsed = SystemClock.elapsedRealtime() - start;
                var info = new Bundle();
                info.putString("probe", elapsed + "ms, uptime=" + (SystemClock.uptimeMillis()-uptime)
                        + " packets=" + count + " samples=" + readUi(monitor::getSampleCount)
                        + " fresh=" + readUi(monitor::getFresh) + " running=" + readUi(monitor::getRunning)
                        + " publishing=" + readUi(screen.chat::getPublishing) + " " + readUi(monitor::getError)
                        + " " + readUi(screen.chat::getOutput) + " " + readUi(screen.tools::getServiceError));
                sendStatus(1, info);
                require(!power.isInteractive(), "Screen turned on");
                require(readUi(monitor::getRunning) && readUi(screen.chat::getPublishing), "Background session stopped");
                require(SystemClock.elapsedRealtime() - Math.max(start, previous) < 7500, "Missing scheduled packet");
                continue;
            }
            long now = SystemClock.elapsedRealtime();
            require(!power.isInteractive(), "Screen turned on");
            locked |= lock.isKeyguardLocked();
            require(readUi(monitor::getFresh), "Samples expired with screen off");
            require(readUi(screen.tools::getScreen) == null, "Screen resumed");
            String data = new String(packet.getData(), 0, packet.getLength(), java.nio.charset.StandardCharsets.UTF_8);
            require(data.startsWith("/chatbox/input\0\0,sTF") && data.contains("CPU "), "Incorrect screen-off packet");
            if (previous != 0) require(now - previous > 4400 && now - previous < 5900, "Screen-off cadence");
            previous = now;
            count++;
        }
        int samples = readUi(monitor::getSampleCount) - baseline;
        require(count >= (screenSeconds - 2) / 5 && samples >= screenSeconds * 3 / 4,
                "Too few screen-off packets or samples");
        results.putString("screenOff", count + " packets, " + samples + " samples, "
                + (SystemClock.elapsedRealtime()-start) + " ms, keyguard=" + locked);
    }

    // Use the real in-app downloader only when explicitly requested. No camera or OSC.
    private void checkDownloads() {
        var config = getTargetContext().getSharedPreferences(TEST_SETTINGS, Context.MODE_PRIVATE);
        config.edit().clear().commit();
        screen = (MainActivity) startActivitySync(new Intent(getTargetContext(), MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try {
            var library = screen.models;
            runOnMainSync(() -> screen.ui.setPage(Page.TRACKING));
            waitUntil(() -> !readUi(library::getChecking), "Model scan");
            for (String name : downloads.split(",")) {
                var model = PoseModels.valueOf(name);
                if (readUi(() -> library.ready(model))) {
                    results.putString(name, "already verified");
                    continue;
                }
                var initial = readUi(screen.ui::getModel);
                runOnMainSync(() -> screen.selectModel(model));
                require(readUi(screen.ui::getModel) == initial, "Selected a missing model");
                runOnMainSync(() -> library.download(model));
                long deadline = SystemClock.elapsedRealtime() + 300_000;
                boolean paused = false;
                ComponentState state;
                while ((state = readUi(() -> library.get(model))).getBusy() && SystemClock.elapsedRealtime() < deadline) {
                    if (model == PoseModels.FIT1 && !paused && state.getBytes() > 8_000_000
                            && state.getPhase() == Phase.DOWNLOADING) {
                        runOnMainSync(() -> library.pause(model));
                        waitUntil(() -> !readUi(() -> library.get(model).getBusy()), "Pause");
                        var saved = readUi(() -> library.get(model));
                        if (saved.getReady()) continue;
                        require(saved.getPhase() == Phase.MISSING && saved.getBytes() > 0, "No partial data");
                        results.putLong("resumedAt", saved.getBytes());
                        paused = true;
                        runOnMainSync(() -> {
                            screen.ui.setPage(Page.QUEST);
                            library.download(model);
                        });
                    }
                    SystemClock.sleep(50);
                }
                require(state.getReady(), name + " download: " + state);
                results.putLong(name, state.getBytes());
                runOnMainSync(() -> {
                    screen.ui.setPage(Page.TRACKING);
                    screen.selectModel(model);
                });
                require(readUi(screen.ui::getModel) == model, "Selection failed");
                require(!readUi(screen.ui::getCameraOpen), "Download opened camera");
            }
        } finally {
            runOnMainSync(screen::finish);
            waitForIdleSync();
            config.edit().clear().commit();
        }
    }

    void checkCamera() throws Exception {
        Context context = getTargetContext();
        var config = context.getSharedPreferences(TEST_SETTINGS, Context.MODE_PRIVATE);
        var lenses = context.getSharedPreferences(TEST_SETTINGS + ".camera", Context.MODE_PRIVATE);
        try {
            config.edit().clear().putString("height", "175").putString("address", "").commit();
            lenses.edit().clear().commit();
            Intent intent = new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            screen = (MainActivity) startActivitySync(intent);
            runOnMainSync(() -> screen.ui.setPage(Page.TRACKING));
            waitForIdleSync();
            waitUntil(() -> readUi(() -> screen.models.ready(PoseModels.FULL)), "Full downloaded");
            require(!readUi(screen.ui::getReady), "Tracking enabled before any image");
            runOnMainSync(screen::requestPreview);
            waitUntil(() -> readUi(screen.ui::getReady), "First image");
            String first = readUi(() -> screen.ui.getLenses().get(screen.ui.getLensIndex()));
            results.putString("first", first);
            measure(PoseModels.FULL);
            checkAlignment("first");
            results.putString("fullStats", readUi(screen.ui::getStats));
            require(readUi(() -> screen.osc.getTarget().getHost()).isEmpty(), "Camera check requires local-only mode");
            checkRemote();
            runOnMainSync(screen::toggleTracking);
            require(readUi(screen.ui::getActive), "Missing session");
            require(!readUi(() -> screen.setOscTarget(new OscTarget("127.0.0.1", 9001))), "Changed target during tracking");
            runOnMainSync(() -> screen.selectModel(PoseModels.LITE));
            require(!readUi(screen.ui::getActive), "Model switch did not stop session");
            waitUntil(() -> readUi(screen.ui::getReady), "Lite preview");
            measure(PoseModels.LITE);
            results.putString("liteStats", readUi(screen.ui::getStats));
            runOnMainSync(() -> screen.selectModel(PoseModels.FIT1));
            waitUntil(() -> readUi(screen.ui::getReady), "Fit1 preview");
            measure(PoseModels.FIT1);
            results.putString("fitStats", readUi(screen.ui::getStats));
            runOnMainSync(() -> screen.selectModel(PoseModels.FULL));
            waitUntil(() -> readUi(screen.ui::getReady), "Return to Full");
            int[] main = {-1};
            runOnMainSync(() -> {
                main[0] = screen.lensLabels().indexOf("后置 1×");
                if (main[0] >= 0) screen.selectLens(main[0]);
            });
            waitUntil(() -> readUi(screen.ui::getReady), "Main preview");
            String manual = readUi(() -> screen.ui.getLenses().get(screen.ui.getLensIndex()));
            if (main[0] >= 0) require(manual.equals("后置 1×"), "Main lens unavailable");
            results.putString("manual", manual);
            SystemClock.sleep(300);
            checkAlignment("manual");
            runOnMainSync(screen::closeCamera);
            require(!readUi(screen.ui::getReady), "Camera close did not stop tracking");
            runOnMainSync(screen::requestPreview);
            waitUntil(() -> readUi(screen.ui::getReady), "Reopening camera");
            require(manual.equals(readUi(() -> screen.ui.getLenses().get(screen.ui.getLensIndex()))), "Lens preference lost");
            runOnMainSync(screen::closeCamera);
            results.putString("restore", "PASS");
        } finally {
            if (screen != null) {
                runOnMainSync(() -> screen.finish());
                waitForIdleSync();
                SystemClock.sleep(450);
            }
            config.edit().clear().commit();
            lenses.edit().clear().commit();
        }
    }

    private void checkAlignment(String lens) {
        float[] corners = new float[6];
        int[] sizes = new int[4];
        runOnMainSync(() -> {
            PoseOverlay overlay = screen.overlay;
            var matrix = overlay.previewTransform();
            if (matrix == null) return;
            sizes[0] = overlay.skeleton.width();
            sizes[1] = overlay.skeleton.height();
            sizes[2] = overlay.getWidth();
            sizes[3] = overlay.getHeight();
            corners[2] = corners[4] = sizes[0];
            corners[5] = sizes[1];
            matrix.mapPoints(corners);
        });
        int w = sizes[0], h = sizes[1];
        double width = Math.abs(corners[2]-corners[0]), height = corners[5]-corners[3];
        results.putString("alignment_" + lens, Arrays.toString(corners));
        require(width > 0 && height > 0 && Math.abs(corners[3]-corners[1]) < 2
                && Math.abs(corners[2]-corners[4]) < 2 && Math.abs(width*h/(height*w)-1) < 0.02,
                "Overlay rotated or stretched " + Arrays.toString(corners));
        require(Math.abs(corners[0]+corners[4]-sizes[2]) < 0.04*width
                && Math.abs(corners[1]+corners[5]-sizes[3]) < 0.04*height,
                "Overlay off centre " + Arrays.toString(corners));
    }

    private void measure(PoseModels model) {
        // Skip startup and collect the same time window for each live preview.
        SystemClock.sleep(500);
        var samples = new Samples(model);
        screen.measureFrames(samples);
        SystemClock.sleep(2400);
        screen.measureFrames(null);
        results.putString("camera_" + model, samples.report());
    }

    private static final class Samples implements FrameAnalyzer.TimingListener {
        final PoseModels model;
        final long[] total = new long[256], stage = new long[5];
        long first, last, delivery, prepare;
        int count, observed, delivered, decoded;

        Samples(PoseModels model) { this.model = model; }

        @Override public synchronized void sample(PoseModels source, long end, long age, long ready,
                                                   long elapsed, boolean found, long[] timings) {
            if (source != model || count == total.length) return;
            if (count == 0) first = end;
            last = end;
            total[count++] = elapsed;
            prepare += ready;
            if (age >= 0) { delivered++; delivery += age; }
            if (found) observed++;
            if (timings != null) {
                if (timings[3] > 0) decoded++;
                for (int i = 0; i < stage.length; i++) stage[i] += timings[i];
            }
        }

        synchronized String report() {
            require(count >= 2 && last > first, model + " preview stopped");
            Arrays.sort(total, 0, count);
            double n = 1e6 * count;
            String summary = String.format(Locale.ROOT,
                    "%.1f FPS observed=%d/%d analysis P50=%.1f P95=%.1fms avg prepare=%.1f delivery=%.1f",
                    (count-1)*1e9/(last-first), observed, count, total[(count-1)/2]/1e6,
                    total[(95*count-1)/100]/1e6, prepare/n, delivered == 0 ? -1 : delivery/(1e6*delivered));
            return model != PoseModels.FIT1 ? summary : summary + String.format(Locale.ROOT,
                    " decoded=%d avg/frame detector=%.1f crop=%.1f fit=%.1f body=%.1f", decoded,
                    stage[0]/n, stage[1]/n, stage[2]/n, stage[3]/n);
        }
    }

    private void checkRemote() throws Exception {
        var loopback = java.net.InetAddress.getByName("127.0.0.1");
        runOnMainSync(() -> screen.remote.open(loopback, 0));
        waitUntil(() -> readUi(screen.tools::getWebInfo).startsWith("http://"), "Controller bind");
        String info = readUi(screen.tools::getWebInfo);
        String host = info.split("\\s+")[0].substring(7);
        require(!info.contains("配对码"), "Unexpected code prompt");
        var full = command(host, "{\"action\":\"state\",\"full\":true}");
        require(full.getBoolean("ready") && full.has("models") && full.has("bones") && full.has("names"),
                "Full controller state missing: " + full);
        var delta = command(host, "{\"action\":\"state\"}");
        require(delta.getBoolean("ready") && !delta.has("models") && !delta.has("bones") && !delta.has("names"),
                "Compact controller state missing: " + delta);
        require(command(host, "{\"action\":\"points\",\"points\":6}").getInt("points") == 6,
                "Remote tracker selection");
        require(command(host, "{\"action\":\"start\",\"height\":175,\"port\":9001,\"address\":\"192.168.1.2\"}")
                .has("error"), "Stale browser redirected OSC");
        require(command(host, "{\"action\":\"start\",\"height\":175,\"address\":\"\",\"port\":9000}")
                .getBoolean("active"), "Remote start");
        require(command(host, "{\"action\":\"smoothing\",\"index\":1}").getInt("smoothing") == 1,
                "Remote smoothing");
        require(command(host, "{\"action\":\"restart\",\"address\":\"\",\"port\":9000}").getBoolean("active"), "Remote restart");
        var reload = command(host, "{\"action\":\"state\",\"full\":true}");
        require(reload.getBoolean("active") && reload.getInt("points") == 6 && reload.has("models")
                && reload.has("bones") && reload.has("names"), "Controller reload lost state");
        require(!command(host, "{\"action\":\"stop\"}").getBoolean("active"), "Remote stop");
        runOnMainSync(() -> screen.remote.close());
        results.putString("controller", "PASS");
    }

    private static org.json.JSONObject command(String host, String body) throws Exception {
        try (var client = new java.net.Socket("127.0.0.1", Integer.parseInt(host.split(":")[1]))) {
            client.setSoTimeout(3000);
            var request = "POST /api HTTP/1.1\r\nHost: " + host + "\r\nOrigin: http://" + host
                    + "\r\nContent-Type: application/json"
                    + "\r\nContent-Length: " + body.getBytes(java.nio.charset.StandardCharsets.UTF_8).length + "\r\n\r\n" + body;
            client.getOutputStream().write(request.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            var reader = new java.io.BufferedReader(new java.io.InputStreamReader(client.getInputStream(),
                    java.nio.charset.StandardCharsets.UTF_8));
            require(reader.readLine().startsWith("HTTP/1.1 200"), "Controller status");
            while (!reader.readLine().isEmpty()) { }
            return new org.json.JSONObject(reader.readLine());
        }
    }

    private <T> T readUi(Supplier<T> read) {
        var result = new java.util.concurrent.atomic.AtomicReference<T>();
        runOnMainSync(() -> result.set(read.get()));
        return result.get();
    }

    void waitUntil(BooleanSupplier test, String step) {
        long deadline = SystemClock.uptimeMillis() + 12500;
        while (!test.getAsBoolean()) {
            if (SystemClock.uptimeMillis() > deadline) throw new AssertionError(step + " timed out. " + readUi(screen.ui::getStatus));
            SystemClock.sleep(60);
        }
    }
}
