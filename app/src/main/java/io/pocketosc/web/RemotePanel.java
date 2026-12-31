package io.pocketosc.web;

import io.pocketosc.R;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.util.HashMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** Lives only while the user has enabled remote control on the phone. */
public final class RemotePanel implements AutoCloseable {
    public interface Controller {
        CompletableFuture<JSONObject> dispatch(String peer, JSONObject request, boolean secure, byte[] photo) throws JSONException;
    }

    public interface Microphone {
        JSONObject dispatch(String stream, int sequence, long window, byte[] audio, JSONObject command) throws JSONException;
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Context context;
    private final Consumer<String> info;
    private final ConnectivityManager network;
    private final Controller controller;
    private final Microphone microphone;
    private String fingerprint = "";
    private ConnectivityManager.NetworkCallback callback;
    private ControlServer server;
    private volatile int generation;
    private boolean enabled;

    public RemotePanel(Context context, Consumer<String> info, Controller controller, Microphone microphone) {
        this.context = context.getApplicationContext();
        this.info = info;
        this.controller = controller;
        this.microphone = microphone;
        network = context.getSystemService(ConnectivityManager.class);
    }

    public boolean enabled() { return enabled; }
    public String fingerprint() { return fingerprint; }
    public String secureAddress() {
        if (server == null || server.securePort() <= 0) return "";
        return "https://" + server.host.substring(0, server.host.indexOf(':')) + ":" + server.securePort();
    }

    @SuppressWarnings("deprecation") // Include local Wi-Fi even when mobile data is the default route.
    public void openWifi() {
        if (enabled) return;
        try {
            for (Network wifi : network.getAllNetworks()) {
                var capabilities = network.getNetworkCapabilities(wifi);
                if (capabilities == null || !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                        || !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) continue;
                var properties = network.getLinkProperties(wifi);
                if (properties == null) continue;
                for (var link : properties.getLinkAddresses()) {
                    InetAddress ip = link.getAddress();
                    if (ip.isLoopbackAddress() || !ControlServer.localAddress(ip)) continue;
                    open(ip, 8765);
                    watch(wifi, ip);
                    return;
                }
            }
            fail(R.string.remote_wifi);
        } catch (RuntimeException error) {
            fail(R.string.remote_failed);
        }
    }

    private void watch(Network wifi, InetAddress ip) {
        int ticket = generation;
        callback = new ConnectivityManager.NetworkCallback() {
            @Override public void onLost(@NonNull Network lost) {
                if (ticket == generation && wifi.equals(lost)) fail(R.string.remote_lost);
            }
            @Override public void onLinkPropertiesChanged(@NonNull Network changed, @NonNull LinkProperties props) {
                if (ticket != generation || !wifi.equals(changed)) return;
                for (var link : props.getLinkAddresses()) if (ip.equals(link.getAddress())) return;
                fail(R.string.remote_lost);
            }
        };
        network.registerNetworkCallback(new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), callback, main);
        var props = network.getLinkProperties(wifi);
        if (props == null) fail(R.string.remote_lost);
        else callback.onLinkPropertiesChanged(wifi, props);
    }

    public void open(InetAddress ip, int port) {
        if (enabled) return;
        enabled = true;
        int ticket = ++generation;
        info.accept(context.getString(R.string.remote_starting));
        new Thread(() -> {
            try {
                var assets = new HashMap<String, byte[]>();
                for (String name : new String[]{"controller.html", "controller.js", "controller-i18n.js",
                        "controller-library.js", "controller-services.js", "controller-mic.js", "controller-pcm.js", "controller.css"}) {
                    try (var stream = context.getAssets().open("web/" + name)) {
                        var bytes = new ByteArrayOutputStream();
                        byte[] buffer = new byte[4096];
                        for (int n; (n = stream.read(buffer)) > 0;) bytes.write(buffer, 0, n);
                        assets.put(name, bytes.toByteArray());
                    }
                }
                var tls = WebTls.create();
                var created = new ControlServer(ip, port, assets,
                        (peer, data, secure, photo) -> request(ticket, peer, data, null, -1, -1, photo, secure),
                        tls == null ? null : tls.getFactory(),
                        (peer, stream, sequence, window, audio, command) ->
                                request(ticket, peer, command, stream, sequence, window, audio, true));
                main.post(() -> {
                    if (generation != ticket) { created.close(); return; }
                    server = created;
                    if (tls != null && server.securePort() > 0) fingerprint = tls.getFingerprint();
                    info.accept(context.getString(R.string.remote_info, server.host) + (server.localHost == null ? ""
                            : "\n" + context.getString(R.string.remote_local, server.localHost)));
                });
            } catch (IOException | RuntimeException error) {
                main.post(() -> { if (ticket == generation) fail(R.string.remote_failed); });
            }
        }, "PocketOSC-bind").start();
    }

    private String request(int ticket, InetAddress peer, String data, String stream, int sequence, long window, byte[] binary, boolean secure) {
        // The main thread owns session state. The socket worker waits for estimates
        // that also need to inspect partial downloads on the IO dispatcher.
        FutureTask<CompletableFuture<JSONObject>> task = new FutureTask<>(() -> {
            if (ticket != generation || server == null) return null;
            try {
                if (stream != null) {
                    return CompletableFuture.completedFuture(microphone.dispatch(
                            stream, sequence, window, binary, data == null ? null : new JSONObject(data)));
                }
                JSONObject command = binary == null ? new JSONObject(data) : new JSONObject().put("ticket", data);
                return controller.dispatch(peer.getHostAddress(), command, secure, binary);
            } catch (IllegalArgumentException | JSONException error) {
                return CompletableFuture.completedFuture(new JSONObject().put("error", "操作或参数无效，请检查设置。"));
            }
        });
        main.post(task);
        CompletableFuture<JSONObject> response = null;
        try {
            response = task.get(1500, TimeUnit.MILLISECONDS);
            if (response == null) return null;
            JSONObject result = response.get(1500, TimeUnit.MILLISECONDS);
            if (ticket != generation && !result.optBoolean("closed")) return null;
            return result.toString();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException | CancellationException error) {
            // Do not perform a timed out command later when the screen becomes responsive.
        } finally {
            task.cancel(false);
            if (response != null && !response.isDone()) response.cancel(false);
        }
        return null;
    }

    private void fail(int message) {
        close();
        info.accept(context.getString(message));
    }

    @Override public void close() {
        generation++;
        enabled = false;
        if (server != null) server.close();
        server = null;
        fingerprint = "";
        if (callback != null) {
            try { network.unregisterNetworkCallback(callback); }
            catch (IllegalArgumentException ignored) { }
            callback = null;
        }
        info.accept("");
    }
}
