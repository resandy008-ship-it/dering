package app.dering;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Back on standby after the phone restarts, after the app is updated (an update stops the service), and every
 *  15 minutes from RingService's watchdog alarm, in case the system killed it. */
public class BootReceiver extends BroadcastReceiver {
    static final String WATCHDOG = "app.dering.WATCHDOG";

    @Override
    public void onReceive(Context c, Intent i) {
        String a = i.getAction();
        if (!Api.configured(c)) return;
        if (WATCHDOG.equals(a) && !RingService.alive) RelayLink.note(c, "alarm 15 menit: layanan mati, dinyalakan lagi");
        if (Intent.ACTION_BOOT_COMPLETED.equals(a) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)
                || (WATCHDOG.equals(a) && !RingService.alive)) {
            try {
                RingService.start(c);
            } catch (Exception ignored) {
                // Android may refuse a start from the background; the next alarm or opening the app tries again
            }
        }
    }
}
