package app.dering;

import android.content.Context;
import android.content.Intent;

import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

import org.json.JSONObject;

/**
 * The ring that gets through on every phone, the way messaging apps' do: a high-priority Firebase message. Phone
 * makers let those wake an app their battery saver froze, which nothing else of ours could (an Infinix freezes
 * Dering while the screen is off). The message holds only the call's id; the call itself comes through the relay.
 */
public class Fcm extends FirebaseMessagingService {
    /** True when built with the Firebase config: then Firebase wakes Dering for each call and no standby is needed. */
    static boolean available(Context c) {
        return !com.google.firebase.FirebaseApp.getApps(c).isEmpty();
    }

    /** Sends this phone's token to the laptop: on every reconnect, so a new pairing or a new token is picked up. */
    static void register(Context c) {
        try {
            FirebaseMessaging.getInstance().getToken().addOnSuccessListener(t -> send(c, t));
        } catch (IllegalStateException e) {  // built without google-services.json (a fork): rings through the relay only
        }
    }

    static void send(Context c, String token) {
        if (!Api.configured(c)) return;
        new Thread(() -> {
            try { Api.call(c, "/fcm-token", new JSONObject().put("token", token).put("bell", BuildConfig.BELL).toString()); } catch (Exception ignored) {}
        }).start();
    }

    @Override
    public void onNewToken(String token) {
        send(this, token);
    }

    @Override
    public void onMessageReceived(RemoteMessage m) {
        if (!Api.configured(this)) return;
        RelayLink.note(this, "dering dari Firebase, layanan " + (RingService.alive ? "hidup" : "mati"));
        startForegroundService(new Intent(this, RingService.class).setAction("ring").putExtra("id", m.getData().get("id")));
    }
}
