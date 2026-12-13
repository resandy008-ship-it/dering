package app.dering;

import android.app.Activity;
import android.content.Context;

import org.json.JSONObject;
import org.unifiedpush.android.connector.ConstantsKt;
import org.unifiedpush.android.connector.FailedReason;
import org.unifiedpush.android.connector.PushService;
import org.unifiedpush.android.connector.UnifiedPush;
import org.unifiedpush.android.connector.data.PushEndpoint;
import org.unifiedpush.android.connector.data.PushMessage;

import kotlin.Unit;

/**
 * Optional wake-up through UnifiedPush, with a distributor app such as ntfy: the laptop sends an empty push on every
 * ring, which starts Dering again when the phone's battery saver killed it. Nothing of the call is in the push: the
 * call itself still comes through the relay, sealed. No server of ours is involved.
 */
public class Wake extends PushService {
    static final String NTFY = "io.heckel.ntfy";

    static boolean available(Context c) {
        return !UnifiedPush.getDistributors(c).isEmpty();
    }

    static String endpoint(Context c) {
        return Api.prefs(c).getString("push", "");
    }

    /** Registers with the user's distributor; the address arrives in onNewEndpoint. Safe to repeat. */
    static void register(Activity a) {
        if (!available(a)) return;
        UnifiedPush.tryUseCurrentOrDefaultDistributor(a, ok -> {
            if (ok) UnifiedPush.register(a, ConstantsKt.INSTANCE_DEFAULT, null, null);
            return Unit.INSTANCE;
        });
    }

    /** Tells the laptop where to send wake-ups. Blocking: call off the main thread. Repeated on every reconnect. */
    static void send(Context c) {
        String url = endpoint(c);
        if (url.isEmpty() || !Api.configured(c)) return;
        try {
            Api.call(c, "/push", new JSONObject().put("url", url).toString());
        } catch (Exception ignored) {
            // the laptop is away: the next reconnect sends it again
        }
    }

    @Override
    public void onNewEndpoint(PushEndpoint e, String instance) {
        Api.prefs(this).edit().putString("push", e.getUrl()).apply();
        new Thread(() -> send(this)).start();
    }

    @Override
    public void onMessage(PushMessage m, String instance) {
        if (!Api.configured(this)) return;
        RelayLink.note(this, "sinyal bangun dari ntfy, layanan " + (RingService.alive ? "hidup" : "mati"));
        try {
            if (!RingService.alive) RingService.start(this);
            else if (Api.relay(this)) RelayLink.get(this).check();
        } catch (Exception ignored) {
            // Android refused a start from the background: the watchdog alarm tries again
        }
    }

    @Override
    public void onRegistrationFailed(FailedReason reason, String instance) {
    }

    @Override
    public void onUnregistered(String instance) {
        Api.prefs(this).edit().remove("push").apply();
    }
}
