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
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.ScrollView;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Home: pairing (scan the laptop's QR), the connection state, "call your agent", and the settings that make it ring. */
public class MainActivity extends Activity {
    private EditText url, token;
    private TextView status, overlayBtn, dndBtn, alwaysBtn, wakeBtn;
    private View dot;
    private LinearLayout manual;
    private String note = "";
    private final Handler h = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        int pad = Ui.dp(this, 24);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackground(Ui.screen());
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, Ui.dp(this, 48), pad, pad);
        scroll.addView(root);

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.mipmap.ic_launcher);
        root.addView(logo, new LinearLayout.LayoutParams(Ui.dp(this, 72), Ui.dp(this, 72)));
        TextView title = Ui.text(this, "Dering", 32, Ui.TEXT, true);
        title.setPadding(0, Ui.dp(this, 12), 0, 0);
        root.addView(title);
        root.addView(Ui.text(this, "Agent AI-mu menelepon saat butuh keputusanmu.", 16, Ui.MUTED, false));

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

        TextView dial = Ui.button(this, "Telepon agent", R.drawable.ic_call, Ui.GREEN);
        dial.setOnClickListener(v -> startActivity(new Intent(this, CallActivity.class).putExtra("dial", true)));
        root.addView(dial, spaced(20));
        TextView scan = Ui.button(this, "Scan QR dari laptop", R.drawable.ic_qr, Ui.CARD);
        scan.setOnClickListener(v -> startActivityForResult(new Intent(this, ScanActivity.class), SCAN));
        root.addView(scan, spaced(12));

        // settings that decide whether it really rings like a phone
        TextView head = Ui.text(this, "PENGATURAN", 12, Ui.MUTED, true);
        head.setLetterSpacing(0.1f);
        root.addView(head, spaced(36));
        alwaysBtn = link(root, "", v -> startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:" + getPackageName()))));
        wakeBtn = link(root, "", v -> {
            if (Wake.available(this)) Wake.register(this);
            else try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + Wake.NTFY)));
            } catch (android.content.ActivityNotFoundException e) {  // no Play Store: the web page
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=" + Wake.NTFY)));
            }
        });
        Wake.register(this);  // once ntfy is installed, this links them without a tap
        dndBtn = link(root, "", v -> dndMenu());
        overlayBtn = link(root, "", v -> startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:" + getPackageName()))));
        link(root, "Sembunyikan notifikasi \"Dering aktif\"\nDering tetap siaga walau notifikasinya dimatikan.", v -> {
            RingService.channels(this);
            startActivity(new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName())
                    .putExtra(Settings.EXTRA_CHANNEL_ID, RingService.CH_SERVICE));
        });
        link(root, "Bunyi dering", v -> {
            RingService.channels(this);
            startActivity(new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName())
                    .putExtra(Settings.EXTRA_CHANNEL_ID, RingService.CH_CALLS));
        });
        link(root, "Sambungkan manual (alamat server)", v -> manual.setVisibility(
                manual.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));

        manual = new LinearLayout(this);
        manual.setOrientation(LinearLayout.VERTICAL);
        manual.setVisibility(View.GONE);
        url = field(manual, "Link setup dari laptop, atau alamat server", InputType.TYPE_TEXT_VARIATION_URI);
        token = field(manual, "Token", InputType.TYPE_TEXT_VARIATION_PASSWORD);
        url.setText(Api.prefs(this).getString(Api.relay(this) ? "relay" : "url", ""));
        token.setText(Api.prefs(this).getString("token", ""));
        TextView save = Ui.button(this, "Simpan", 0, Ui.ACCENT);
        save.setOnClickListener(v -> save(url.getText().toString().trim(), token.getText().toString().trim()));
        manual.addView(save, spaced(8));
        root.addView(manual);

        TextView tip = Ui.text(this, "HP Xiaomi, Oppo, Vivo, Realme: izinkan juga Autostart untuk Dering (Pengaturan > Aplikasi > Dering), "
                + "dan kunci Dering di daftar aplikasi terbaru. Kalau tidak, sistem bisa mematikannya dan telepon tidak berdering.", 13, Ui.MUTED, false);
        root.addView(tip, spaced(28));
        setContentView(scroll);

        handleSetupLink(getIntent());
        if (Api.configured(this)) RingService.start(this);
        tick();
    }

    /** Jangan ganggu, like a phone's: for an hour, until the morning, or until turned off. */
    private void dndMenu() {
        String[] items = {"1 jam", "Sampai besok pagi (07.00)", "Sampai aku matikan", "Matikan jangan ganggu"};
        new android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Jangan ganggu")
                .setItems(items, (d, which) -> {
                    long now = System.currentTimeMillis();
                    Dnd.set(this, which == 0 ? now + 60 * 60 * 1000L : which == 1 ? Dnd.morning() : which == 2 ? Dnd.FOREVER : 0);
                    if (Api.configured(this)) RingService.start(this);  // the standby notification shows it
                    h.removeCallbacksAndMessages(null);  // h only runs the status refresh
                    tick();
                })
                .show();
    }

    private LinearLayout.LayoutParams spaced(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, topDp);
        return lp;
    }

    private TextView link(LinearLayout root, String text, View.OnClickListener l) {
        TextView t = Ui.text(this, text, 15, Ui.TEXT, false);
        t.setBackground(Ui.round(0x00000000, Ui.dp(this, 12)));
        t.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 12));
        t.setOnClickListener(l);
        root.addView(t, spaced(0));
        return t;
    }

    private static final int SCAN = 3;

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code != SCAN || data == null) return;
        String text = data.getStringExtra("text");
        if (text != null && text.contains("/setup#")) {
            url.setText(text);
            token.setText("");
            save(text, "");
        } else {
            note = data.hasExtra("error") ? data.getStringExtra("error") + "\n" : "Itu bukan QR Dering. Buka \"Sambungkan HP\" di laptop.\n";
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
    }

    private void pairFrom(Uri u) {
        String relay = u.getQueryParameter("relay"), room = u.getQueryParameter("room"), key = u.getQueryParameter("key");
        String s = u.getQueryParameter("url"), t = u.getQueryParameter("t");
        if (relay != null && room != null && key != null && relay.startsWith("http")) {
            Api.prefs(this).edit().putString("relay", relay).putString("room", room).putString("key", key).apply();
            url.setText(relay);
            token.setText("");
            note = "";
            RelayLink.get(this).reset();  // a socket to an old room must not linger
            standby();
        } else if (s != null && t != null) {
            url.setText(s);
            token.setText(t);
            save(s, t);
        } else {
            note = "Link setup tidak lengkap. Salin ulang link dari laptop.\n";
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
        boolean ok = state.startsWith("Tersambung"), quiet = Dnd.on(this);
        status.setText(note + (ok ? (quiet ? "Tersambung · jangan ganggu" : "Aktif · tersambung ke laptop")
                : Api.configured(this) ? state : "Belum tersambung. Scan QR dari laptop."));
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        g.setColor(ok ? (quiet ? 0xFFA78BFA : Ui.GREEN) : Api.configured(this) ? 0xFFF59E0B : Ui.MUTED);
        dot.setBackground(g);
        dndBtn.setText((quiet ? "🌙 " : "") + "Jangan ganggu\n" + Dnd.label(this)
                + (quiet ? ". Telepon dari agent tidak berdering." : ". Ketuk untuk menyalakan."));
        boolean free = getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName());
        alwaysBtn.setText((free ? "✓ " : "") + "Selalu siaga, seperti WhatsApp\n"
                + (free ? "Penghemat baterai sudah tidak mematikan Dering." : "Ketuk lalu pilih Izinkan, supaya sistem tidak mematikan Dering."));
        boolean woken = !Wake.endpoint(this).isEmpty();
        wakeBtn.setText((woken ? "✓ " : "") + "Bangunkan HP yang tertidur (opsional)\n" + (woken
                ? "Tersambung ke ntfy. HP yang dimatikan penghemat baterai tetap berdering."
                : Wake.available(this) ? "Ketuk untuk menyambungkan ke ntfy."
                : "Untuk HP yang suka mematikan aplikasi (Infinix, Xiaomi, Oppo). Ketuk untuk memasang ntfy dari Play Store."));
        boolean over = Settings.canDrawOverlays(this);
        overlayBtn.setText((over ? "✓ " : "") + "Layar telepon muncul saat HP dipakai\n"
                + (over ? "Sudah diizinkan." : "Ketuk lalu izinkan \"Tampil di atas aplikasi lain\"."));
        h.postDelayed(this::tick, 2000);
    }

    @Override
    protected void onDestroy() {
        h.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private EditText field(LinearLayout root, String hint, int variation) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT | variation);
        e.setTextColor(Ui.TEXT);
        e.setHintTextColor(Ui.MUTED);
        root.addView(e, spaced(8));
        return e;
    }
}
