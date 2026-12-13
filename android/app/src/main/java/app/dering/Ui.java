package app.dering;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** The palette and the few widgets both screens draw: no XML layouts, no AndroidX. */
final class Ui {
    private Ui() {}

    /** The app's language: "" follows the phone, "id" or "en" is the owner's pick in Pengaturan (loaded by Api.prefs). */
    static volatile String lang = "";

    static boolean en() {
        return lang.isEmpty() ? !java.util.Locale.getDefault().getLanguage().matches("in|id") : lang.equals("en");
    }

    /** Every text on screen, in Indonesian and English. */
    static String t(String id, String en) {
        return en() ? en : id;
    }

    static final int BG = 0xFF0B1220, BG2 = 0xFF141D33, CARD = 0xFF18223A, TEXT = 0xFFF2F5FA, MUTED = 0xFF8C97AD,
            ACCENT = 0xFF5B9DFF, GREEN = 0xFF22C55E, RED = 0xFFEF4444;

    static int dp(Context c, float v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    static GradientDrawable screen() {
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{BG2, BG, BG});
    }

    static TextView text(Context c, String s, float size, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    static Drawable round(int color, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radius);
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), g, null);
    }

    /** A full-width rounded button with an icon. */
    static TextView button(Context c, String label, int icon, int color) {
        TextView b = text(c, label, 17, TEXT, true);
        b.setGravity(Gravity.CENTER);
        b.setBackground(round(color, dp(c, 28)));
        int p = dp(c, 16);
        b.setPadding(p, p, p, p);
        if (icon != 0) {
            Drawable d = c.getDrawable(icon).mutate();
            d.setTint(TEXT);
            d.setBounds(0, 0, dp(c, 22), dp(c, 22));
            b.setCompoundDrawablesRelative(d, null, null, null);
            b.setCompoundDrawablePadding(dp(c, 10));
        }
        b.setClickable(true);
        b.setFocusable(true);
        return b;
    }

    /** A round icon button with a caption underneath, as on a phone's in-call screen. */
    static final class Round extends LinearLayout {
        final ImageView icon;
        final TextView label;
        private final int size, offColor;
        boolean on;

        Round(Context c, int iconRes, String caption, int sizeDp, int color) {
            super(c);
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER_HORIZONTAL);
            size = dp(c, sizeDp);
            offColor = color;
            icon = new ImageView(c);
            icon.setImageResource(iconRes);
            icon.setImageTintList(ColorStateList.valueOf(TEXT));
            int p = size / 4;
            icon.setPadding(p, p, p, p);
            icon.setBackground(round(color, size / 2f));
            icon.setContentDescription(caption);
            icon.setClickable(true);
            icon.setFocusable(true);
            addView(icon, new LayoutParams(size, size));
            label = text(c, caption, 13, MUTED, false);
            label.setPadding(0, dp(c, 8), 0, 0);
            if (!caption.isEmpty()) addView(label);
        }

        /** A toggle (mute, speaker): light background when on. */
        void set(boolean value) {
            on = value;
            icon.setBackground(round(value ? TEXT : offColor, size / 2f));
            icon.setImageTintList(ColorStateList.valueOf(value ? BG : TEXT));
            icon.setSelected(value);
        }

        @Override
        public void setOnClickListener(View.OnClickListener l) {
            icon.setOnClickListener(l);
        }
    }
}
