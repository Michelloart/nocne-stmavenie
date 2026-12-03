package sk.nocne.stmavenie;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.provider.Settings;

/** Spoločné nastavenia a pomocné funkcie. */
final class Cfg {
    static final String KEY_ENABLED = "enabled";
    static final String KEY_MODE = "mode";          // 0 = senzor (záloha čas), 1 = čas, 2 = ručne
    static final String KEY_MIN = "minDim";         // % stmavenia cez deň
    static final String KEY_MAX = "maxDim";         // % stmavenia v noci
    static final String KEY_SENS = "sens";          // citlivosť 1..10
    static final String KEY_MANUAL = "manualDim";   // % pri ručnom režime
    static final String KEY_LAT = "lat";
    static final String KEY_LON = "lon";

    static final int MODE_AUTO = 0, MODE_TIME = 1, MODE_MANUAL = 2;

    private Cfg() {}

    static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("cfg", Context.MODE_PRIVATE);
    }

    /**
     * Od Androidu 12 systém blokuje dotyky cez prekrytie, ktoré je viac ako 80 % nepriehľadné.
     * Preto je tam strop 80 %, na starších verziách 95 %.
     */
    static int cap() {
        return Build.VERSION.SDK_INT >= 31 ? 80 : 95;
    }

    static boolean canOverlay(Context c) {
        return Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(c);
    }

    static void startService(Context c) {
        Intent i = new Intent(c, DimService.class);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
        else c.startService(i);
    }

    static void stopService(Context c) {
        c.stopService(new Intent(c, DimService.class));
    }

    static float lat(SharedPreferences sp) { return sp.getFloat(KEY_LAT, 48.72f); }   // stred Slovenska
    static float lon(SharedPreferences sp) { return sp.getFloat(KEY_LON, 19.70f); }

    /** Výška slnka nad obzorom v stupňoch (zjednodušený astronomický výpočet, presnosť ~0.5°). */
    static double sunAltitude(double latDeg, double lonDeg, long millis) {
        double d = millis / 86400000.0 + 2440587.5 - 2451545.0; // dni od J2000
        double g = Math.toRadians(norm(357.529 + 0.98560028 * d));
        double q = norm(280.459 + 0.98564736 * d);
        double L = Math.toRadians(norm(q + 1.915 * Math.sin(g) + 0.020 * Math.sin(2 * g)));
        double e = Math.toRadians(23.439 - 0.00000036 * d);
        double ra = Math.toDegrees(Math.atan2(Math.cos(e) * Math.sin(L), Math.cos(L)));
        double dec = Math.asin(Math.sin(e) * Math.sin(L));
        double gmst = norm((18.697374558 + 24.06570982441908 * d) * 15.0);
        double ha = Math.toRadians(norm(gmst + lonDeg - ra));
        double lat = Math.toRadians(latDeg);
        double sinAlt = Math.sin(lat) * Math.sin(dec) + Math.cos(lat) * Math.cos(dec) * Math.cos(ha);
        return Math.toDegrees(Math.asin(sinAlt));
    }

    private static double norm(double deg) {
        deg = deg % 360.0;
        return deg < 0 ? deg + 360.0 : deg;
    }

    static float clamp01(double v) {
        return (float) Math.max(0, Math.min(1, v));
    }
}
