package sk.nocne.stmavenie;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.TextView;
import android.view.WindowManager;

/**
 * Služba na pozadí: drží čiernu polopriehľadnú vrstvu cez celý displej
 * a jej nepriehľadnosť riadi podľa svetelného senzora, času alebo ručne.
 */
public class DimService extends Service implements SensorEventListener,
        SharedPreferences.OnSharedPreferenceChangeListener {

    static final String ACTION_STOP = "sk.nocne.stmavenie.STOP";
    static final String ACTION_PANEL = "sk.nocne.stmavenie.PANEL";
    private static final String CHANNEL = "dim";
    private static final int NOTIF_ID = 1;

    // Stav pre obrazovku nastavení (rovnaký proces).
    static volatile boolean running;
    static volatile float lastLux = -1f;
    static volatile float shownDim;     // 0..1 aktuálne zobrazené
    static volatile String source = "";

    private final Handler h = new Handler(Looper.getMainLooper());
    private SharedPreferences sp;
    private WindowManager wm;
    private SensorManager sm;
    private Sensor light;
    private boolean sensorOn;

    private View overlay;
    private WindowManager.LayoutParams lp;
    private boolean attached;

    private float target = -1f;          // 0..1 cieľové stmavenie
    private float shown = 0f;
    private double rawLog = Double.NaN;  // log10(lux) z posledného merania
    private double emaLog = Double.NaN;  // vyhladená hodnota
    private long lastEma;

    private float notifDim = -1f;
    private String notifSrc = "";
    private long lastNotif;

    @Override
    public void onCreate() {
        super.onCreate();
        sp = Cfg.sp(this);
        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        sm = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        light = sm != null ? sm.getDefaultSensor(Sensor.TYPE_LIGHT) : null;
        createChannel();
        startForeground(NOTIF_ID, buildNotification("Spúšťam…"));
        running = true;
        sp.registerOnSharedPreferenceChangeListener(this);
        applyConfig();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            sp.edit().putBoolean(Cfg.KEY_ENABLED, false).apply();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!sp.getBoolean(Cfg.KEY_ENABLED, false)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        applyConfig();
        ensureHandle();
        if (intent != null && ACTION_PANEL.equals(intent.getAction())) showPanel();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        sp.unregisterOnSharedPreferenceChangeListener(this);
        h.removeCallbacksAndMessages(null);
        if (sensorOn) sm.unregisterListener(this);
        sensorOn = false;
        hidePanel();
        removeHandle();
        removeOverlay();
        shownDim = 0f;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences s, String key) {
        if (Cfg.KEY_ENABLED.equals(key)) {
            if (!s.getBoolean(key, false)) stopSelf();
            return;
        }
        applyConfig();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (attached) {
            sizeOverlay();
            try { wm.updateViewLayout(overlay, lp); } catch (Exception ignored) { }
        }
    }

    // ---------------------------------------------------------------- logika

    private int mode() {
        int m = sp.getInt(Cfg.KEY_MODE, Cfg.MODE_AUTO);
        if (m == Cfg.MODE_AUTO && light == null) return Cfg.MODE_TIME; // záloha bez senzora
        return m;
    }

    private void applyConfig() {
        boolean wantSensor = mode() == Cfg.MODE_AUTO;
        if (wantSensor && !sensorOn) {
            sm.registerListener(this, light, SensorManager.SENSOR_DELAY_NORMAL);
            sensorOn = true;
        } else if (!wantSensor && sensorOn) {
            sm.unregisterListener(this);
            sensorOn = false;
        }
        h.removeCallbacks(tick);
        h.post(tick);
    }

    /** Pravidelný prepočet cieľového stmavenia. */
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            int m = mode();
            updateTarget(compute(m));
            long delay = m == Cfg.MODE_AUTO ? 250 : (m == Cfg.MODE_TIME ? 30000 : 0);
            if (delay > 0) h.postDelayed(this, delay);
        }
    };

    private float compute(int m) {
        int cap = Cfg.cap();
        int min = Math.min(sp.getInt(Cfg.KEY_MIN, 0), cap);
        int max = Math.min(sp.getInt(Cfg.KEY_MAX, 70), cap);
        if (max < min) max = min;

        if (m == Cfg.MODE_MANUAL) {
            source = "ručne";
            return Math.min(sp.getInt(Cfg.KEY_MANUAL, 50), cap) / 100f;
        }

        double t; // 0 = svetlo, 1 = úplná tma
        if (m == Cfg.MODE_AUTO) {
            if (Double.isNaN(rawLog)) {
                source = "čakám na senzor";
                return target < 0 ? 0f : target;
            }
            long now = SystemClock.elapsedRealtime();
            if (Double.isNaN(emaLog)) {
                emaLog = rawLog;
            } else {
                double dt = (now - lastEma) / 1000.0;
                // Na svetlo reaguje rýchlo (výjazd z tunela), do tmy pomaly (pouličné lampy).
                double tau = rawLog > emaLog ? 1.5 : 6.0;
                emaLog += (1 - Math.exp(-dt / tau)) * (rawLog - emaLog);
            }
            lastEma = now;

            int sens = sp.getInt(Cfg.KEY_SENS, 5);
            // Pri citlivosti 5 začína stmavovať pod ~80 lx a plného stmavenia dosiahne pri ~1 lx.
            double brightLog = Math.log10(5.0 * Math.pow(2, sens - 1));
            double darkLog = brightLog - Math.log10(80.0);
            t = (brightLog - emaLog) / (brightLog - darkLog);
            source = "senzor";
        } else {
            double alt = Cfg.sunAltitude(Cfg.lat(sp), Cfg.lon(sp), System.currentTimeMillis());
            // Slnko 3° nad obzorom = deň, 6° pod obzorom (koniec súmraku) = noc.
            t = (3.0 - alt) / 9.0;
            source = light == null && sp.getInt(Cfg.KEY_MODE, 0) == Cfg.MODE_AUTO
                    ? "čas (senzor nenájdený)" : "čas";
        }
        t = Cfg.clamp01(t);
        return (float) ((min + t * (max - min)) / 100.0);
    }

    private void updateTarget(float t) {
        // Hysteréza: drobné zmeny ignoruje, aby displej neblikal.
        if (target >= 0 && Math.abs(t - target) < 0.02f && t > 0.001f) return;
        target = t;
        h.removeCallbacks(animate);
        h.post(animate);
    }

    /** Plynulý prechod na cieľovú hodnotu. */
    private final Runnable animate = new Runnable() {
        @Override
        public void run() {
            float diff = target - shown;
            if (Math.abs(diff) <= 0.004f) {
                shown = target;
            } else {
                float step = diff * 0.12f;
                if (Math.abs(step) < 0.004f) step = Math.signum(diff) * 0.004f;
                shown += step;
                h.postDelayed(this, 40);
            }
            applyAlpha(shown);
        }
    };

    private void applyAlpha(float a) {
        shownDim = a;
        if (a <= 0.005f) {
            removeOverlay();
        } else if (ensureOverlay()) {
            lp.alpha = Math.min(a, Cfg.cap() / 100f);
            try { wm.updateViewLayout(overlay, lp); } catch (Exception ignored) { }
        }
        maybeUpdateNotification();
    }

    // -------------------------------------------------------------- prekrytie

    private boolean ensureOverlay() {
        if (attached) return true;
        if (!Cfg.canOverlay(this)) {
            source = "chýba povolenie";
            return false;
        }
        if (overlay == null) {
            overlay = new View(this);
            overlay.setBackgroundColor(Color.BLACK);
            int type = Build.VERSION.SDK_INT >= 26
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_SYSTEM_OVERLAY;
            lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    type,
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.LEFT;
            lp.setTitle("Nocne stmavenie");
            if (Build.VERSION.SDK_INT >= 28) {
                lp.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
            if (Build.VERSION.SDK_INT >= 30) {
                lp.setFitInsetsTypes(0);
            }
            sizeOverlay();
        }
        lp.alpha = 0f;
        try {
            wm.addView(overlay, lp);
            attached = true;
        } catch (Exception e) {
            source = "chyba prekrytia";
            attached = false;
        }
        return attached;
    }

    /** Vrstva o niečo väčšia ako displej, aby zakryla aj okraje a lištu. */
    private void sizeOverlay() {
        DisplayMetrics dm = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);
        int pad = 200;
        lp.width = dm.widthPixels + 2 * pad;
        lp.height = dm.heightPixels + 2 * pad;
        lp.x = -pad;
        lp.y = -pad;
    }

    private void removeOverlay() {
        if (attached) {
            try { wm.removeView(overlay); } catch (Exception ignored) { }
            attached = false;
        }
    }

    // ------------------------------------------------- šípka a menu na okraji

    private View handle;
    private View panel;
    private TextView panelStatus;
    private final Runnable panelTick = new Runnable() {
        public void run() {
            if (panel == null) return;
            String lux = lastLux >= 0 ? " · " + Math.round(lastLux) + " lx" : "";
            panelStatus.setText("Stmavenie " + Math.round(shownDim * 100) + " %" + lux + " (" + source + ")");
            h.postDelayed(this, 700);
        }
    };

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private WindowManager.LayoutParams touchParams(int w, int hgt, int gravity) {
        int type = Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_SYSTEM_ALERT;
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(w, hgt, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        p.gravity = gravity;
        return p;
    }

    private void ensureHandle() {
        if (handle != null || !Cfg.canOverlay(this)) return;
        TextView t = new TextView(this);
        t.setText("\u2039");
        t.setTextSize(30);
        t.setTextColor(0xFFCCCCCC);
        t.setGravity(Gravity.CENTER);
        t.setBackgroundColor(0x99202020);
        t.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { if (panel == null) showPanel(); else hidePanel(); }
        });
        try {
            wm.addView(t, touchParams(dp(36), dp(80), Gravity.RIGHT | Gravity.CENTER_VERTICAL));
            handle = t;
        } catch (Exception ignored) { }
    }

    private void removeHandle() {
        if (handle != null) {
            try { wm.removeView(handle); } catch (Exception ignored) { }
            handle = null;
        }
    }

    private void showPanel() {
        if (panel != null || !Cfg.canOverlay(this)) return;
        ensureHandle();
        android.widget.LinearLayout col = new android.widget.LinearLayout(this);
        col.setOrientation(android.widget.LinearLayout.VERTICAL);
        col.setPadding(dp(14), dp(10), dp(14), dp(10));

        android.widget.LinearLayout head = new android.widget.LinearLayout(this);
        TextView title = label("Nočné stmavenie", 18);
        head.addView(title, new android.widget.LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView close = label("  \u2715  ", 20);
        close.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { hidePanel(); }
        });
        head.addView(close);
        col.addView(head);

        panelStatus = label("", 13);
        col.addView(panelStatus);

        final Button modeBtn = new Button(this);
        modeBtn.setAllCaps(false);
        modeBtn.setText(modeName());
        modeBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                int m = (sp.getInt(Cfg.KEY_MODE, Cfg.MODE_AUTO) + 1) % 3;
                sp.edit().putInt(Cfg.KEY_MODE, m).apply();
                ((Button) v).setText(modeName());
            }
        });
        col.addView(modeBtn);

        int cap = Cfg.cap();
        addSlider(col, "Noc (max)", Cfg.KEY_MAX, 70, 0, cap, " %");
        addSlider(col, "Deň (min)", Cfg.KEY_MIN, 0, 0, cap, " %");
        addSlider(col, "Citlivosť", Cfg.KEY_SENS, 5, 1, 10, "");
        addSlider(col, "Ručne", Cfg.KEY_MANUAL, 50, 0, cap, " %");

        final TextView upd = label("", 12);
        android.widget.LinearLayout row = new android.widget.LinearLayout(this);
        Button ub = new Button(this);
        ub.setAllCaps(false);
        ub.setText("Aktualizovať");
        ub.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                upd.setText("Kontrolujem…");
                Updater.check(DimService.this, sp.getString("repo", Updater.DEFAULT_REPO),
                        new Updater.Callback() { public void onStatus(String m) { upd.setText(m); } });
            }
        });
        Button off = new Button(this);
        off.setAllCaps(false);
        off.setText("Vypnúť");
        off.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                sp.edit().putBoolean(Cfg.KEY_ENABLED, false).apply();
            }
        });
        row.addView(ub, new android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(off, new android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        col.addView(row);
        col.addView(upd);

        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.setBackgroundColor(0xF0181818);
        sv.addView(col);

        DisplayMetrics dm = getResources().getDisplayMetrics();
        int w = Math.min(dp(380), (int) (dm.widthPixels * 0.7f));
        int hh = (int) (dm.heightPixels * 0.9f);
        try {
            wm.addView(sv, touchParams(w, hh, Gravity.RIGHT | Gravity.CENTER_VERTICAL));
            panel = sv;
        } catch (Exception e) {
            return;
        }
        // Stmavenie znovu navrch, aby menu v noci nesvietilo naplno.
        removeOverlay();
        applyAlpha(shown);
        h.post(panelTick);
    }

    private void hidePanel() {
        if (panel != null) {
            try { wm.removeView(panel); } catch (Exception ignored) { }
            panel = null;
        }
        h.removeCallbacks(panelTick);
    }

    private String modeName() {
        int m = sp.getInt(Cfg.KEY_MODE, Cfg.MODE_AUTO);
        return m == Cfg.MODE_AUTO ? "Režim: senzor (alebo slnko)"
                : m == Cfg.MODE_TIME ? "Režim: podľa slnka" : "Režim: ručne";
    }

    private TextView label(String s, int size) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(0xFFDDDDDD);
        return t;
    }

    private void addSlider(android.widget.LinearLayout col, final String name, final String key,
                           int def, final int min, int max, final String unit) {
        final TextView t = label("", 14);
        t.setPadding(0, dp(6), 0, 0);
        col.addView(t);
        int val = Math.max(min, Math.min(max, sp.getInt(key, def)));
        t.setText(name + ": " + val + unit);
        android.widget.SeekBar sb = new android.widget.SeekBar(this);
        sb.setMax(max - min);
        sb.setProgress(val - min);
        sb.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(android.widget.SeekBar s, int p, boolean user) {
                t.setText(name + ": " + (p + min) + unit);
                if (user) sp.edit().putInt(key, p + min).apply();
            }
            public void onStartTrackingTouch(android.widget.SeekBar s) { }
            public void onStopTrackingTouch(android.widget.SeekBar s) { }
        });
        col.addView(sb);
    }

    // ---------------------------------------------------------------- senzor

    @Override
    public void onSensorChanged(SensorEvent event) {
        float lux = Math.max(0f, event.values[0]);
        lastLux = lux;
        rawLog = Math.log10(Math.max(lux, 0.1f));
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
    }

    // ------------------------------------------------------------ notifikácia

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Stmavenie displeja",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).createNotificationChannel(ch);
        }
    }

    private void maybeUpdateNotification() {
        long now = SystemClock.elapsedRealtime();
        boolean changed = Math.abs(shownDim - notifDim) >= 0.05f || !source.equals(notifSrc);
        if (!changed || now - lastNotif < 3000) return;
        notifDim = shownDim;
        notifSrc = source;
        lastNotif = now;
        String txt = "Stmavenie " + Math.round(shownDim * 100) + " % · " + source;
        ((NotificationManager) getSystemService(NOTIFICATION_SERVICE))
                .notify(NOTIF_ID, buildNotification(txt));
    }

    @SuppressWarnings("deprecation")
    private Notification buildNotification(String text) {
        int piFlags = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), piFlags | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, DimService.class).setAction(ACTION_STOP),
                piFlags | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("Nočné stmavenie")
                .setContentText(text)
                .setOngoing(true)
                .setShowWhen(false)
                .setContentIntent(open)
                .addAction(0, "Vypnúť", stop);
        if (Build.VERSION.SDK_INT < 26) b.setPriority(Notification.PRIORITY_LOW);
        return b.build();
    }
}
