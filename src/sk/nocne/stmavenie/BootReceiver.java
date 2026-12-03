package sk.nocne.stmavenie;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Po zapnutí rádia automaticky spustí stmavovanie (ak bolo zapnuté). */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (Cfg.sp(context).getBoolean(Cfg.KEY_ENABLED, false) && Cfg.canOverlay(context)) {
            try {
                Cfg.startService(context);
            } catch (Exception ignored) {
            }
        }
    }
}
