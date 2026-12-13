package app.dering;

import android.Manifest;
import android.app.Activity;
import android.app.NotificationManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.ScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Home: the connection state, pairing until it is paired, "call your agent", and the gear to Pengaturan. */
public class MainActivity extends Activity {
    private TextView status, dial, scan, guide;
    private View dot;
    private String note = "";
    private final Handler h = new Handler(Looper.getMainLooper());

    private boolean en;

    @Override
    protected void onRestart() {
        super.onRestart();
        if (Ui.en() != en) recreate();  // the language was changed in Pengaturan
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Api.prefs(this);  // loads the language picked in Pengaturan
        en = Ui.en();
        int pad = Ui.dp(this, 24);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackground(Ui.screen());
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, Ui.dp(this, 36), pad, pad);
        scroll.addView(root);

        // the gear opens Pengaturan, as in any phone app
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.mipmap.ic_launcher);
        bar.addView(logo, new LinearLayout.LayoutParams(Ui.dp(this, 64), Ui.dp(this, 64)));
        bar.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        ImageView gear = new ImageView(this);
        gear.setImageResource(R.drawable.ic_settings);
        gear.setImageTintList(android.content.res.ColorStateList.valueOf(Ui.TEXT));
        int gp = Ui.dp(this, 12);
        gear.setPadding(gp, gp, gp, gp);
        gear.setBackground(Ui.round(Ui.CARD, Ui.dp(this, 24)));
        gear.setContentDescription(Ui.t("Pengaturan", "Settings"));
        gear.setOnClickListener(v -> startActivity(new Intent(this, SettingsActivity.class)));
        bar.addView(gear, new LinearLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 48)));
        root.addView(bar);

        TextView title = Ui.text(this, "Dering", 32, Ui.TEXT, true);
        title.setPadding(0, Ui.dp(this, 12), 0, 0);
        root.addView(title);
        root.addView(Ui.text(this, Ui.t("Agent AI-mu menelepon saat butuh keputusanmu.", "Your AI agents call you when they need your decision."), 16, Ui.MUTED, false));

        // connection state
        LinearLayout card = new LinearLayout(this);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(Ui.round(Ui.CARD, Ui.dp(this, 16)));
        card.setPadding(Ui.dp(this, 16), Ui.dp(this, 14), Ui.dp(this, 16), Ui.dp(this, 14));
        dot = new View(this);
        card.addView(dot, new LinearLayout.LayoutParams(Ui.dp(this, 10), Ui.dp(this, 10)));
        status = Ui.text(this, "", 15, Ui.TEXT, false);
        status.setPadding(Ui.dp(this, 12), 0, 0, 0);
        card.addView(status);
        root.addView(card, spaced(28));

        // not paired yet: what to do, in two steps, and one big button
        guide = Ui.text(this, Ui.t("Sambungkan ke laptop:\n1. Di laptop, buka \"Sambungkan HP\" (kode QR muncul).\n", "Connect to your laptop:\n1. On the laptop, open \"Sambungkan HP\" (the pairing page with a QR code).\n")
                + Ui.t("2. Ketuk tombol di bawah, lalu arahkan kamera ke kodenya.", "2. Tap the button below and point the camera at the code."), 15, Ui.TEXT, false);
        guide.setLineSpacing(0, 1.3f);
        root.addView(guide, spaced(24));
        scan = Ui.button(this, Ui.t("Scan QR dari laptop", "Scan QR from laptop"), R.drawable.ic_qr, Ui.ACCENT);
        scan.setOnClickListener(v -> scan());
        root.addView(scan, spaced(16));
        dial = Ui.button(this, Ui.t("Telepon agent", "Call your agent"), R.drawable.ic_call, Ui.GREEN);
        dial.setOnClickListener(v -> startActivity(new Intent(this, CallActivity.class).putExtra("dial", true)));
        root.addView(dial, spaced(20));
        setContentView(scroll);

        RelayLink.note(this, "aplikasi dibuka");
        Wake.register(this);  // once ntfy is installed, this links them without a tap
        handleSetupLink(getIntent());
        if (Api.configured(this)) RingService.start(this);
        tick();
    }

    private void scan() {
        startActivityForResult(new Intent(this, ScanActivity.class), SCAN);
    }

    private LinearLayout.LayoutParams spaced(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, topDp);
        return lp;
    }

    private static final int SCAN = 3;

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code != SCAN || data == null) return;
        String text = data.getStringExtra("text");
        if (text != null && text.contains("/setup#")) {
            save(text, "");
        } else {
            note = data.hasExtra("error") ? data.getStringExtra("error") + "\n" : Ui.t("Itu bukan QR Dering. Buka \"Sambungkan HP\" di laptop.\n", "That is not a Dering QR. Open \"Sambungkan HP\" on the laptop.\n");
        }
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        handleSetupLink(i);
    }

    /**
     * From the setup link: dering://setup?relay=...&room=...&key=... (through a relay, from anywhere)
     * or dering://setup?url=...&t=... (straight to the laptop on the same network).
     */
    private void handleSetupLink(Intent i) {
        Uri u = i.getData();
        if (u != null && "setup".equals(u.getHost())) pairFrom(u);
        if (u != null && "answer".equals(u.getHost()) && u.getQueryParameter("id") != null && Api.configured(this)) {
            i.setData(null);  // the backup ring's notification in ntfy: answer that call (once, not again on rotation)
            RingService.start(this);
            startActivity(new Intent(this, CallActivity.class).putExtra("id", u.getQueryParameter("id"))
                    .putExtra("text", "").putExtra("answer", true));
        }
        if (i.getBooleanExtra("scan", false)) {  // "Scan ulang QR" in Pengaturan
            i.removeExtra("scan");
            scan();
        }
    }

    private void pairFrom(Uri u) {
        String relay = u.getQueryParameter("relay"), room = u.getQueryParameter("room"), key = u.getQueryParameter("key");
        String s = u.getQueryParameter("url"), t = u.getQueryParameter("t");
        if (relay != null && room != null && key != null && relay.startsWith("http")) {
            Api.prefs(this).edit().putString("relay", relay).putString("room", room).putString("key", key).apply();
            note = "";
            RelayLink.get(this).reset();  // a socket to an old room must not linger
            standby();
        } else if (s != null && t != null) {
            save(s, t);
        } else {
            note = Ui.t("Link setup tidak lengkap. Salin ulang link dari laptop.\n", "The setup link is incomplete. Copy it again from the laptop.\n");
        }
    }

    /** Typed or pasted. A pasted relay setup link (https://.../setup#relay=...) pairs like tapping it. */
    private void save(String s, String t) {
        int hash = s.indexOf("/setup#");
        if (hash >= 0) { pairFrom(Uri.parse("dering://setup?" + s.substring(hash + 7))); return; }
        if (t.isEmpty() && Api.relay(this)) { standby(); return; }  // paired through a relay: nothing to change
        if (!s.startsWith("http")) { note = "Alamat harus diawali http:// atau https://\n"; return; }
        note = "";
        Api.prefs(this).edit().putString("url", s).putString("token", t).remove("relay").apply();
        standby();
    }

    private void standby() {
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS}, 1);
        else requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1);
        RingService.start(this);
        // Without these two the phone may never ring: the call screen is blocked, or the system kills the standby.
        if (Build.VERSION.SDK_INT >= 34 && !getSystemService(NotificationManager.class).canUseFullScreenIntent())
            startActivity(new Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:" + getPackageName())));
        if (!getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName()))
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName())));
    }

    private void tick() {
        String state = Api.relay(this) ? RelayLink.state : RingService.lastStatus;
        boolean ok = state.startsWith(Ui.t("Tersambung", "Connected")), quiet = Dnd.on(this), paired = Api.configured(this);
        status.setText(note + (ok ? (quiet ? Ui.t("Tersambung · jangan ganggu", "Connected · do not disturb") : Ui.t("Aktif · tersambung ke laptop", "On · connected to the laptop"))
                : paired ? state : Ui.t("Belum tersambung ke laptop.", "Not connected to the laptop yet.")));
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        g.setColor(ok ? (quiet ? 0xFFA78BFA : Ui.GREEN) : paired ? 0xFFF59E0B : Ui.MUTED);
        dot.setBackground(g);
        guide.setVisibility(paired ? View.GONE : View.VISIBLE);  // once paired, scanning again is in Pengaturan
        scan.setVisibility(paired ? View.GONE : View.VISIBLE);
        dial.setVisibility(paired ? View.VISIBLE : View.GONE);
        h.postDelayed(this::tick, 2000);
    }

    @Override
    protected void onDestroy() {
        h.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
