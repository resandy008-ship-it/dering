package app.dering;

import android.content.Context;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

/** Jangan ganggu: while it is on, calls do not ring. The server sees them as missed, so the agents' own fallback decides. */
final class Dnd {
    static final long FOREVER = Long.MAX_VALUE;

    static long until(Context c) {
        return Api.prefs(c).getLong("dnd_until", 0);
    }

    static boolean on(Context c) {
        return System.currentTimeMillis() < until(c);
    }

    static void set(Context c, long until) {
        Api.prefs(c).edit().putLong("dnd_until", until).apply();
    }

    /** 07.00 the next morning (today's, if it is not 07.00 yet). */
    static long morning() {
        Calendar k = Calendar.getInstance();
        if (k.get(Calendar.HOUR_OF_DAY) >= 7) k.add(Calendar.DAY_OF_YEAR, 1);
        k.set(Calendar.HOUR_OF_DAY, 7);
        k.set(Calendar.MINUTE, 0);
        k.set(Calendar.SECOND, 0);
        k.set(Calendar.MILLISECOND, 0);
        return k.getTimeInMillis();
    }

    static String label(Context c) {
        if (!on(c)) return Ui.t("Mati", "Off");
        long u = until(c);
        return u == FOREVER ? Ui.t("Aktif sampai dimatikan", "On until turned off") : Ui.t("Aktif sampai ", "On until ") + new SimpleDateFormat("HH.mm", Locale.ROOT).format(new Date(u));
    }
}
