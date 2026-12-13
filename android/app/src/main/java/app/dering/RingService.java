package app.dering;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Person;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Waits for calls and rings: pushed through the relay's WebSocket, or a long-poll (GET /calls?wait=25) without a relay.
 * No Google push service: the price is a wake lock, so the phone never sleeps while this runs. Its notification sits
 * on a minimum-importance channel: no status-bar icon, and it can be switched off in the app's notification settings
 * without stopping the service, so the app stays ready like a messenger does.
 */
public class RingService extends Service {
    static final String CH_SERVICE = "service", CH_CALLS = "calls", CH_MISSED = "missed";
    static final int ID_SERVICE = 1, ID_CALL = 2;
    static volatile String lastStatus = Ui.t("Belum tersambung", "Not connected yet");
    static volatile boolean alive;  // false again in a new process: the watchdog then restarts the service

    private volatile boolean running;
    private PowerManager.WakeLock wake;

    /** Gets ready for calls. With Firebase nothing runs until a call wakes us (no standby notification);
     *  without it (a fork) a foreground service keeps the relay open. */
    static void start(Context c) {
        if (Fcm.available(c)) {
            Fcm.register(c);
            PendingIntent old = PendingIntent.getBroadcast(c, 9, new Intent(c, BootReceiver.class).setAction(BootReceiver.WATCHDOG),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_NO_CREATE);
            if (old != null) c.getSystemService(android.app.AlarmManager.class).cancel(old);  // the standby's watchdog
            return;
        }
        c.startForegroundService(new Intent(c, RingService.class));
    }

    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable done = this::stopSelf;

    static void channels(Context c) {
        Api.prefs(c);  // the channel names follow the app's language
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CH_SERVICE, Ui.t("Siaga (boleh disembunyikan)", "Standby (you can hide it)"), NotificationManager.IMPORTANCE_MIN));
        NotificationChannel calls = new NotificationChannel(CH_CALLS, Ui.t("Panggilan masuk", "Incoming call"), NotificationManager.IMPORTANCE_HIGH);
        calls.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build());
        calls.enableVibration(true);
        calls.setVibrationPattern(new long[]{0, 800, 400, 800});
        nm.createNotificationChannel(calls);
        nm.createNotificationChannel(new NotificationChannel(CH_MISSED, Ui.t("Panggilan terlewat", "Missed calls"), NotificationManager.IMPORTANCE_LOW));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && "decline".equals(intent.getAction())) {  // the Tolak button on the ringing notification
            stopRinging(this);
            String id = intent.getStringExtra("id");
            new Thread(() -> {
                try { Api.call(this, "/hangup", new JSONObject().put("id", id).toString()); } catch (Exception ignored) {}
            }).start();
        }
        channels(this);
        Notification n = new Notification.Builder(this, CH_SERVICE)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle(Ui.t("Dering aktif", "Dering is on"))
                .setContentText(Dnd.on(this) ? Ui.t("Jangan ganggu: ", "Do not disturb: ") + Dnd.label(this).toLowerCase() : Ui.t("Siap menerima telepon dari agent", "Ready for calls from your agents"))
                .setShowWhen(false)
                .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE))
                .build();
        if (Build.VERSION.SDK_INT >= 34) startForeground(ID_SERVICE, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(ID_SERVICE, n);
        if (intent != null && "ring".equals(intent.getAction()) && intent.getStringExtra("id") != null) {
            try {  // woken by Firebase: ring at once; the relay brings the report, and the same call is not rung twice
                ringOnce(new JSONObject().put("id", intent.getStringExtra("id")).put("state", "ringing")
                        .put("text", Ui.t("Agent menelepon. Angkat untuk mendengar laporannya.", "An agent is calling. Answer to hear its report.")));
            } catch (Exception ignored) {
            }
        }
        if (!alive) RelayLink.note(this, "layanan siaga mulai" + (intent == null ? " (dinyalakan ulang sistem)" : ""));
        alive = true;
        if (Fcm.available(this)) {  // woken for one call: stay while it rings (60 s) and a bit, then go
            handler.removeCallbacks(done);
            handler.postDelayed(done, 120_000);
        } else {
            watchdog(this);
        }
        if (!running) {
            running = true;
            wake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "dering:poll");
            wake.acquire();
            new Thread(this::loop, "ring-poll").start();
        }
        if (Api.relay(this)) {  // rings are pushed through the relay; safe to repeat after re-pairing
            RelayLink link = RelayLink.get(this);
            link.onRing = this::ringOnce;
            link.onConnected = () -> {
                try {
                    JSONArray calls = new JSONArray(Api.call(this, "/calls", null));
                    for (int i = 0; i < calls.length(); i++) ringOnce(calls.getJSONObject(i));
                    Wake.send(this);
                    Fcm.register(this);
                    String log = RelayLink.takeHistory(this);
                    if (!log.isEmpty()) Api.call(this, "/phone-log", new JSONObject().put("log", log).toString());
                } catch (Exception e) {
                    lastStatus = Ui.t("Laptop tidak menjawab: ", "Laptop not answering: ") + e.getMessage();
                }
            };
            link.keepOpen();
        }
        return Fcm.available(this) ? START_NOT_STICKY : START_STICKY;
    }

    private final Set<String> seen = Collections.synchronizedSet(new HashSet<>());

    private void ringOnce(JSONObject c) {
        try {
            if ("ringing".equals(c.getString("state")) && seen.add(c.getString("id"))) ring(c);
        } catch (Exception e) {
            lastStatus = Ui.t("Gagal berdering: ", "Couldn't ring: ") + e.getMessage();
        }
    }

    /** Straight to the laptop (no relay): long-poll GET /calls?wait=25. */
    private void loop() {
        while (running) {
            try {
                if (!Api.configured(this)) { lastStatus = Ui.t("Alamat server belum diisi", "No server address yet"); Thread.sleep(5000); continue; }
                if (Api.relay(this)) { Thread.sleep(5000); continue; }  // the relay pushes rings instead
                JSONArray calls = new JSONArray(Api.call(this, "/calls?wait=25", null));
                lastStatus = Ui.t("Tersambung", "Connected");
                for (int i = 0; i < calls.length(); i++) ringOnce(calls.getJSONObject(i));
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                lastStatus = Ui.t("Server tidak terjangkau: ", "Server unreachable: ") + e.getMessage();
                try { Thread.sleep(5000); } catch (InterruptedException ie) { return; }
            }
        }
    }

    private void ring(JSONObject c) throws Exception {
        if (Dnd.on(this)) {  // Jangan ganggu: no ring; a silent note, and the server marks the call missed
            String id = c.getString("id");
            new Thread(() -> {
                try { Api.call(this, "/hangup", new JSONObject().put("id", id).toString()); } catch (Exception ignored) {}
            }).start();
            getSystemService(NotificationManager.class).notify(id.hashCode(), new Notification.Builder(this, CH_MISSED)
                    .setSmallIcon(R.drawable.ic_call)
                    .setContentTitle(Ui.t("Panggilan terlewat (jangan ganggu)", "Missed call (do not disturb)"))
                    .setContentText(c.getString("text"))
                    .setStyle(new Notification.BigTextStyle().bigText(c.getString("text")))
                    .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE))
                    .setAutoCancel(true)
                    .build());
            return;
        }
        Intent i = new Intent(this, CallActivity.class)
                .putExtra("id", c.getString("id"))
                .putExtra("text", c.getString("text"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(this, 1, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(this, CH_CALLS)
                .setSmallIcon(R.drawable.ic_call)
                .setColor(Ui.GREEN)
                .setContentTitle(Ui.t("Claude menelepon", "Claude is calling"))
                .setContentText(c.getString("text"))
                .setCategory(Notification.CATEGORY_CALL)
                .setFullScreenIntent(pi, true)
                .setContentIntent(pi)
                .setOngoing(true)
                .setTimeoutAfter(60_000);  // the server marks it missed after 60 s
        if (Build.VERSION.SDK_INT >= 31) {  // a real incoming-call notification: Angkat / Tolak buttons, call screen when locked
            PendingIntent yes = PendingIntent.getActivity(this, 2, new Intent(i).putExtra("answer", true),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            PendingIntent no = PendingIntent.getService(this, 3, new Intent(this, RingService.class).setAction("decline")
                    .putExtra("id", c.getString("id")), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            b.setStyle(Notification.CallStyle.forIncomingCall(new Person.Builder().setName("Claude").setImportant(true).build(), no, yes));
        }
        Notification n = b.build();
        n.flags |= Notification.FLAG_INSISTENT;  // keep ringing until answered or dismissed
        getSystemService(NotificationManager.class).notify(ID_CALL, n);
        // With "display over other apps" the call screen opens even while the phone is in use, as a real call does;
        // without it Android shows the call as a banner then, and full screen only on the lock screen.
        if (android.provider.Settings.canDrawOverlays(this)) {
            try { startActivity(i); } catch (Exception ignored) {}
        }
    }

    /** Every 15 minutes (inexact, wakes the phone): restart the standby if the system killed it. Alarms are cleared by
     *  an update, so this is set again on every start. */
    static void watchdog(Context c) {
        android.app.AlarmManager am = c.getSystemService(android.app.AlarmManager.class);
        PendingIntent pi = PendingIntent.getBroadcast(c, 9, new Intent(c, BootReceiver.class).setAction(BootReceiver.WATCHDOG),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        am.setInexactRepeating(android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP,
                android.os.SystemClock.elapsedRealtime() + android.app.AlarmManager.INTERVAL_FIFTEEN_MINUTES,
                android.app.AlarmManager.INTERVAL_FIFTEEN_MINUTES, pi);
    }

    static void stopRinging(Context c) {
        c.getSystemService(NotificationManager.class).cancel(ID_CALL);
    }

    @Override
    public void onDestroy() {
        running = false;
        alive = false;
        handler.removeCallbacks(done);
        if (wake != null && wake.isHeld()) wake.release();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
