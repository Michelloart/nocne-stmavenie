package sk.nocne.stmavenie;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;

/** Nezobrazí žiadnu obrazovku: zapne službu a otvorí malé menu na okraji displeja. */
public class LaunchActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (!Cfg.canOverlay(this)) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                startActivity(new Intent(this, MainActivity.class));
            }
        } else {
            Cfg.sp(this).edit().putBoolean(Cfg.KEY_ENABLED, true).apply();
            Intent i = new Intent(this, DimService.class).setAction(DimService.ACTION_PANEL);
            if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(i);
            else startService(i);
        }
        finish();
    }
}
