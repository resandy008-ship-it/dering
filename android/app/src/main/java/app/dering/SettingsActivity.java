package app.dering;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Pengaturan, behind the gear on the home screen: each setting a tappable card with its state. */
public class SettingsActivity extends Activity {
    private final Handler h = new Handler(Looper.getMainLooper());
    private Row always, wake, overlay, dnd;

    /** One setting: a card with a title, a line saying its state, and a mark (✓ done, ! to do). */
    private final class Row {
        final TextView title, sub, mark;

        Row(LinearLayout parent, String t, View.OnClickListener l) {
            LinearLayout card = new LinearLayout(SettingsActivity.this);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setBackground(Ui.round(Ui.CARD, Ui.dp(SettingsActivity.this, 16)));
            int p = Ui.dp(SettingsActivity.this, 16);
            card.setPadding(p, p, p, p);
            card.setClickable(true);
            card.setFocusable(true);
            card.setOnClickListener(l);
            LinearLayout texts = new LinearLayout(SettingsActivity.this);
            texts.setOrientation(LinearLayout.VERTICAL);
            title = Ui.text(SettingsActivity.this, t, 16, Ui.TEXT, true);
            sub = Ui.text(SettingsActivity.this, "", 13, Ui.MUTED, false);
            sub.setPadding(0, Ui.dp(SettingsActivity.this, 2), 0, 0);
            texts.addView(title);
            texts.addView(sub);
            card.addView(texts, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
            mark = Ui.text(SettingsActivity.this, "›", 22, Ui.MUTED, true);
            mark.setPadding(Ui.dp(SettingsActivity.this, 12), 0, 0, 0);
            card.addView(mark);
            parent.addView(card, spaced(10));
        }

        void set(String state, Boolean done) {
            sub.setText(state);
            mark.setText(done == null ? "›" : done ? "✓" : "!");
            mark.setTextColor(done == null ? Ui.MUTED : done ? Ui.GREEN : 0xFFF59E0B);
        }
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        int pad = Ui.dp(this, 20);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackground(Ui.screen());
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, Ui.dp(this, 36), pad, pad);
        scroll.addView(root);

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = Ui.text(this, "‹", 34, Ui.TEXT, false);
        back.setPadding(0, 0, Ui.dp(this, 16), Ui.dp(this, 4));
        back.setContentDescription("Kembali");
        back.setOnClickListener(v -> finish());
        bar.addView(back);
        bar.addView(Ui.text(this, "Pengaturan", 26, Ui.TEXT, true));
        root.addView(bar);

        section(root, "SUPAYA SELALU BERDERING");
        always = new Row(root, "Selalu siaga, seperti WhatsApp", v -> open(new Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName()))));
        wake = new Row(root, "Cadangan dering lewat ntfy", v -> {
            if (!installed(Wake.NTFY)) {
                if (!open(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + Wake.NTFY))))
                    open(new Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=" + Wake.NTFY)));
                return;
            }
            new Thread(() -> {  // the laptop gives the secret topic; ntfy opens its subscribe dialog for it
                try {
                    org.json.JSONObject t = new org.json.JSONObject(Api.call(this, "/ntfy", null));
                    Uri link = Uri.parse(t.getString("server").replaceFirst("^https?://", "ntfy://") + "/" + t.getString("topic") + "?display=Dering");
                    Api.prefs(this).edit().putString("ntfy", t.getString("topic")).apply();
                    runOnUiThread(() -> open(new Intent(Intent.ACTION_VIEW, link)));
                } catch (Exception e) {
                    runOnUiThread(() -> android.widget.Toast.makeText(this, "Laptop tidak terjangkau: " + e.getMessage(),
                            android.widget.Toast.LENGTH_LONG).show());
                }
            }).start();
        });
        overlay = new Row(root, "Layar telepon muncul saat HP dipakai", v -> open(new Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()))));
        new Row(root, "Autostart (Infinix, Xiaomi, Oppo, Vivo)", v -> open(new Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))))
                .set("Izinkan Autostart dan kunci Dering di daftar aplikasi terbaru, supaya sistem tidak mematikannya.", null);

        section(root, "TELEPON");
        dnd = new Row(root, "Jangan ganggu", v -> dndMenu());
        new Row(root, "Bunyi dering", v -> channel(RingService.CH_CALLS)).set("Nada dan getar panggilan masuk.", null);
        new Row(root, "Sembunyikan notifikasi \"Dering aktif\"", v -> channel(RingService.CH_SERVICE))
                .set("Dering tetap siaga walau notifikasinya dimatikan.", null);

        section(root, "SAMBUNGAN");
        new Row(root, "Scan ulang QR dari laptop", v -> {
            startActivity(new Intent(this, MainActivity.class).putExtra("scan", true));
            finish();
        }).set("Di laptop buka \"Sambungkan HP\", lalu arahkan kamera ke kodenya.", null);
        new Row(root, "Sambungkan manual", v -> manual())
                .set("Tempel link setup dari laptop, atau alamat server dan token.", null);

        String ver = "";
        try {
            ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {
        }
        TextView version = Ui.text(this, "Dering " + ver, 12, Ui.MUTED, false);
        version.setGravity(Gravity.CENTER);
        root.addView(version, spaced(28));
        setContentView(scroll);
        tick();
    }

    private void section(LinearLayout root, String name) {
        TextView t = Ui.text(this, name, 12, Ui.MUTED, true);
        t.setLetterSpacing(0.1f);
        root.addView(t, spaced(28));
    }

    private LinearLayout.LayoutParams spaced(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, topDp);
        return lp;
    }

    private boolean open(Intent i) {
        try {
            startActivity(i);
            return true;
        } catch (ActivityNotFoundException e) {
            return false;
        }
    }

    private boolean installed(String pkg) {
        try {
            getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void channel(String id) {
        RingService.channels(this);
        open(new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()).putExtra(Settings.EXTRA_CHANNEL_ID, id));
    }

    /** Jangan ganggu, like a phone's: for an hour, until the morning, or until turned off. */
    private void dndMenu() {
        String[] items = {"1 jam", "Sampai besok pagi (07.00)", "Sampai aku matikan", "Matikan jangan ganggu"};
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Jangan ganggu")
                .setItems(items, (d, which) -> {
                    long now = System.currentTimeMillis();
                    Dnd.set(this, which == 0 ? now + 60 * 60 * 1000L : which == 1 ? Dnd.morning() : which == 2 ? Dnd.FOREVER : 0);
                    if (Api.configured(this)) RingService.start(this);  // the standby notification shows it
                })
                .show();
    }

    /** A setup link (https://.../setup#..., as on the laptop's pairing page) or an address and a token. */
    private void manual() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 20);
        box.setPadding(p, Ui.dp(this, 8), p, 0);
        EditText url = field(box, "Link setup, atau alamat server", InputType.TYPE_TEXT_VARIATION_URI);
        EditText token = field(box, "Token (kosongkan untuk link setup)", InputType.TYPE_TEXT_VARIATION_PASSWORD);
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Sambungkan manual")
                .setView(box)
                .setPositiveButton("Sambungkan", (d, w) -> {
                    String s = url.getText().toString().trim(), t = token.getText().toString().trim();
                    int hash = s.indexOf("/setup#");
                    Uri link = hash >= 0 ? Uri.parse("dering://setup?" + s.substring(hash + 7))
                            : new Uri.Builder().scheme("dering").authority("setup")
                            .appendQueryParameter("url", s).appendQueryParameter("t", t).build();
                    startActivity(new Intent(Intent.ACTION_VIEW, link, this, MainActivity.class));
                    finish();
                })
                .setNegativeButton("Batal", null)
                .show();
    }

    private EditText field(LinearLayout root, String hint, int variation) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT | variation);
        root.addView(e);
        return e;
    }

    private void tick() {
        boolean free = getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName());
        always.set(free ? "Penghemat baterai tidak akan mematikan Dering." : "Ketuk lalu pilih Izinkan.", free);
        boolean sub = !Api.prefs(this).getString("ntfy", "").isEmpty();
        wake.set(!installed(Wake.NTFY) ? "Supaya tetap berdering walau Dering ditutup. Ketuk untuk memasang ntfy."
                : sub ? "Berlangganan di ntfy. Di ntfy, atur bunyi prioritas \"Max\" ke nada dering dan izinkan menembus Jangan Ganggu."
                : "Ketuk, lalu tekan Subscribe di ntfy.", installed(Wake.NTFY) && sub);
        boolean over = Settings.canDrawOverlays(this);
        overlay.set(over ? "Sudah diizinkan." : "Ketuk lalu izinkan \"Tampil di atas aplikasi lain\".", over);
        boolean quiet = Dnd.on(this);
        dnd.set(Dnd.label(this) + (quiet ? ". Telepon dari agent tidak berdering." : "."), null);
        dnd.mark.setText(quiet ? "🌙" : "›");
        h.postDelayed(this::tick, 1500);
    }

    @Override
    protected void onDestroy() {
        h.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
