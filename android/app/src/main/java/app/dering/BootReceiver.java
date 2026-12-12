package app.dering;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Back on standby after the phone restarts, and after the app is updated (an update stops the service). */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        if ((Intent.ACTION_BOOT_COMPLETED.equals(i.getAction()) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(i.getAction()))
                && Api.configured(c)) RingService.start(c);
    }
}
