package app.dering;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;

import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

/**
 * The phone's one WebSocket to the relay (worker/), shared by the standby service and the call screen.
 * Requests go out sealed for box "laptop" and their answers come back sealed for box <rid>; rings are pushed
 * sealed for box "ring", and the sentences of Claude's replies for box "say". Same protocol as pair.py.
 */
final class RelayLink extends WebSocketListener {
    private static RelayLink one;

    static synchronized RelayLink get(Context c) {
        if (one == null) one = new RelayLink(c.getApplicationContext());
        return one;
    }

    private final Context app;
    private final OkHttpClient http = new OkHttpClient.Builder().readTimeout(0, TimeUnit.MILLISECONDS).build();
    private final Map<String, BlockingQueue<JSONObject>> waiting = new ConcurrentHashMap<>();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
    private WebSocket sock;
    private volatile boolean keepOpen;
    private volatile long lastPong;  // the relay answers every ping; silence means the socket died without telling us
    private boolean watchingNetwork;
    volatile Consumer<JSONObject> onRing;     // a pushed call
    volatile Consumer<JSONObject> onSay;      // a sentence of Claude's reply, pushed as soon as it is written
    volatile Runnable onConnected;            // ask for calls that rang while we were away
    static volatile String state = "Belum tersambung";
    /** What happened to the connection, with times, kept in a file so it survives the system killing the app.
     *  Sent to the laptop on every reconnect, to see why rings got lost. */
    static synchronized void note(Context c, String what) {
        java.io.File f = new java.io.File(c.getFilesDir(), "koneksi.log");
        String line = new java.text.SimpleDateFormat("dd/MM HH:mm:ss", java.util.Locale.US).format(new java.util.Date()) + " " + what + "\n";
        try {
            if (f.length() > 8000) f.delete();  // shortcut: drops old lines when it grows, fine for a debug log
            java.io.FileOutputStream o = new java.io.FileOutputStream(f, true);
            o.write(line.getBytes(StandardCharsets.UTF_8));
            o.close();
        } catch (IOException ignored) {
        }
    }

    /** The log so far, emptied. */
    static synchronized String takeHistory(Context c) {
        java.io.File f = new java.io.File(c.getFilesDir(), "koneksi.log");
        try {
            String s = new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            f.delete();
            return s.trim();
        } catch (IOException e) {
            return "";
        }
    }

    private RelayLink(Context app) {
        this.app = app;
        timer.scheduleWithFixedDelay(() -> {  // answered by the relay without waking it
            WebSocket s = sock;
            if (s == null) return;
            if (System.currentTimeMillis() - lastPong > 70_000) {  // half-open (e.g. after WiFi -> data): rings would be lost
                s.cancel();
                dropped(s, "relay tidak menjawab, menyambung ulang");
                return;
            }
            s.send("ping");
        }, 25, 25, TimeUnit.SECONDS);
    }

    /** The standby service keeps the link open (reconnecting after drops) so rings can arrive. */
    void keepOpen() {
        keepOpen = true;
        socket();
        watchNetwork();
    }

    /** A new network (WiFi <-> mobile data) leaves the old socket dead: reconnect at once instead of in a minute. */
    private synchronized void watchNetwork() {
        if (watchingNetwork) return;
        watchingNetwork = true;
        try {
            app.getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback() {
                private boolean first = true;  // called at once for the current network

                @Override
                public void onAvailable(Network n) {
                    if (first) { first = false; return; }
                    note(app, "jaringan berganti, menyambung ulang");
                    reset();
                }
            });
        } catch (Exception ignored) {
            // without the callback the ping check still reconnects
        }
    }

    /** After re-pairing: drop the socket to the old room and connect with the new settings. */
    /** A wake-up push came: reconnect unless the relay answered a ping lately (a ring may be waiting). */
    void check() {
        if (System.currentTimeMillis() - lastPong > 35_000) reset();
    }

    void reset() {
        WebSocket old;
        synchronized (this) {
            old = sock;
            sock = null;
        }
        if (old != null) old.cancel();  // its failure callback sees sock != old and is ignored
        if (keepOpen) socket();
    }

    private synchronized WebSocket socket() {
        if (sock == null) {
            SharedPreferences p = Api.prefs(app);
            String base = p.getString("relay", "").replaceAll("/+$", "").replaceFirst("^http", "ws");
            sock = http.newWebSocket(new Request.Builder().url(base + "/r/" + p.getString("room", "") + "?as=phone").build(), this);
        }
        return sock;
    }

    String[] request(String path, String body) throws IOException {
        SharedPreferences p = Api.prefs(app);
        String key = p.getString("key", "");
        byte[] r = new byte[12];
        new SecureRandom().nextBytes(r);
        String rid = Seal.b64e(r);
        BlockingQueue<JSONObject> q = new ArrayBlockingQueue<>(1);
        waiting.put(rid, q);
        try {
            JSONObject req = new JSONObject().put("rid", rid).put("ts", System.currentTimeMillis() / 1000.0)
                    .put("method", body == null ? "GET" : "POST").put("path", path).put("body", body == null ? JSONObject.NULL : body);
            String frame = new JSONObject().put("reply", rid)
                    .put("m", Seal.seal(key, "laptop", req.toString().getBytes(StandardCharsets.UTF_8), null)).toString();
            if (!socket().send(frame)) throw new IOException("relay tidak tersambung");
            JSONObject f = q.poll(200, TimeUnit.SECONDS);  // /say waits for Claude
            if (f == null) throw new IOException("laptop tidak menjawab");
            if (f.optBoolean("offline")) throw new IOException("laptop sedang offline");
            if (f.has("error")) throw new IOException(f.getString("error"));
            JSONObject a = new JSONObject(new String(Seal.unseal(key, rid, f.getString("m")), StandardCharsets.UTF_8));
            return new String[]{String.valueOf(a.getInt("status")), a.getString("body")};
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(e.getMessage());
        } finally {
            waiting.remove(rid);
        }
    }

    @Override
    public void onOpen(WebSocket ws, Response response) {
        lastPong = System.currentTimeMillis();
        state = "Tersambung lewat relay";
        note(app, "tersambung ke relay");
        Runnable r = onConnected;
        if (r != null) new Thread(r).start();
    }

    @Override
    public void onMessage(WebSocket ws, String text) {
        if ("pong".equals(text)) {
            lastPong = System.currentTimeMillis();
            return;
        }
        try {
            JSONObject f = new JSONObject(text);
            String box = f.optString("box");
            if ("ring".equals(box)) {
                Consumer<JSONObject> r = onRing;
                String key = Api.prefs(app).getString("key", "");
                if (r != null) r.accept(new JSONObject(new String(Seal.unseal(key, "ring", f.getString("m")), StandardCharsets.UTF_8)));
            } else if ("say".equals(box)) {
                Consumer<JSONObject> s = onSay;
                String key = Api.prefs(app).getString("key", "");
                if (s != null) s.accept(new JSONObject(new String(Seal.unseal(key, "say", f.getString("m")), StandardCharsets.UTF_8)));
            } else {
                BlockingQueue<JSONObject> q = waiting.get(box);
                if (q != null) q.offer(f);
            }
        } catch (Exception ignored) {
            // not sealed with our key: ignore
        }
    }

    /** Why the phone may have no internet for us: no network, this app's network blocked, Data Saver, Doze. */
    @SuppressWarnings("deprecation")
    private String netState() {
        try {
            ConnectivityManager cm = app.getSystemService(ConnectivityManager.class);
            android.net.NetworkInfo ni = cm.getActiveNetworkInfo();
            String net = ni == null ? "tanpa jaringan" : ni.getTypeName() + " " + ni.getDetailedState();
            String saver = cm.getRestrictBackgroundStatus() == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED ? ", penghemat data" : "";
            android.os.PowerManager pm = app.getSystemService(android.os.PowerManager.class);
            return net + saver + (pm.isDeviceIdleMode() ? ", doze" : "") + (pm.isPowerSaveMode() ? ", hemat daya" : "")
                    + (pm.isIgnoringBatteryOptimizations(app.getPackageName()) ? "" : ", dioptimasi baterai");
        } catch (Exception e) {
            return "?";
        }
    }

    @Override
    public void onClosed(WebSocket ws, int code, String reason) {
        dropped(ws, "relay menutup koneksi");
    }

    @Override
    public void onFailure(WebSocket ws, Throwable t, Response response) {
        dropped(ws, "relay tidak terjangkau: " + t.getMessage());
    }

    private void dropped(WebSocket ws, String why) {
        synchronized (this) {
            if (sock != ws) return;
            sock = null;
        }
        if (!why.equals(state)) note(app, "putus: " + why + " [" + netState() + "]");  // not every 5 s retry
        state = why;
        for (BlockingQueue<JSONObject> q : waiting.values()) {
            try { q.offer(new JSONObject().put("error", why)); } catch (Exception ignored) {}
        }
        if (keepOpen) timer.schedule(this::socket, 5, TimeUnit.SECONDS);
    }
}
