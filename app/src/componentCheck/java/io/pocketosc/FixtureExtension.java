package io.pocketosc;

import android.app.Service;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import static io.pocketosc.extensions.ExtensionServiceProtocol.*;

/** Only packaged in the isolated componentCheck APK. Never uses the network or microphone. */
public final class FixtureExtension extends Service {
    private long stalled = -1;
    private boolean cancelled;

    private final Messenger client = new Messenger(new Handler(Looper.getMainLooper(), message -> {
        if (message.sendingUid != android.os.Process.myUid()) return true;
        Bundle data = message.getData();
        if (message.what == TRANSLATE && "hello".equals(data.getString("text"))) {
            reply(message, EVENT_TRANSLATION_RESULT, "你好");
        } else if (message.what == TRANSLATE && "stall".equals(data.getString("text"))) {
            stalled = data.getLong(EXTRA_REQUEST_ID);
            cancelled = false;
        } else if (message.what == CANCEL_REQUEST && data.getLong(EXTRA_REQUEST_ID) == stalled) {
            cancelled = true;
        } else if (message.what == TRANSLATE && "check-cancel".equals(data.getString("text"))) {
            reply(message, EVENT_TRANSLATION_RESULT, cancelled ? "cancelled" : "pending");
        } else if (message.what == FINISH_RECOGNITION) {
            for (int i = 0; i < 120; i++) reply(message, EVENT_PARTIAL, "temp-" + i);
            reply(message, EVENT_FINAL, "done");
        }
        return true;
    }));

    private static void reply(Message request, int event, String text) {
        Message response = Message.obtain(null, event);
        Bundle data = request.getData();
        Bundle payload = new Bundle();
        payload.putLong(EXTRA_REQUEST_ID, data.getLong(EXTRA_REQUEST_ID));
        payload.putString(EXTRA_EXTENSION_ID, data.getString(EXTRA_EXTENSION_ID));
        payload.putInt(EXTRA_API_VERSION, API_VERSION);
        payload.putString("targetLanguage", data.getString("targetLanguage"));
        payload.putString("text", text);
        response.setData(payload);
        try { request.replyTo.send(response); } catch (RemoteException ignored) { }
    }

    @Override public IBinder onBind(Intent intent) { return client.getBinder(); }
}
