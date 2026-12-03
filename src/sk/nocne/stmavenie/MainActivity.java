package sk.nocne.stmavenie;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.hardware.Sensor;
import android.hardware.SensorManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

/** Jednoduché nastavenia, celé v slovenčine. UI je vytvorené v kóde. */
public class MainActivity extends Activity {
    private SharedPreferences sp;
    private final Handler h = new Handler(Looper.getMainLooper());
    private TextView status;
    private Button permBtn;
    private Switch enable;
    private boolean building;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        sp = Cfg.sp(this);
        int pad = dp(16);

        ScrollView sv = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        sv.addView(root);

        TextView title = text("Nočné stmavenie", 24);
        root.addView(title);

        status = text("", 16);
        status.setPadding(0, dp(8), 0, dp(8));
        root.addView(status);

        permBtn = new Button(this);
        permBtn.setText("Povoliť zobrazenie cez iné aplikácie");
        permBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { openOverlaySettings(); }
        });
        root.addView(permBtn);

        building = true;
        enable = new Switch(this);
        enable.setText("Stmavovanie zapnuté");
        enable.setTextSize(18);
        enable.setChecked(sp.getBoolean(Cfg.KEY_ENABLED, false));
        enable.setPadding(0, dp(12), 0, dp(12));
        enable.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton v, boolean on) {
                if (building) return;
                if (on && !Cfg.canOverlay(MainActivity.this)) {
                    v.setChecked(false);
                    openOverlaySettings();
                    return;
                }
                sp.edit().putBoolean(Cfg.KEY_ENABLED, on).apply();
                if (on) Cfg.startService(MainActivity.this);
                else Cfg.stopService(MainActivity.this);
            }
        });
        root.addView(enable);

        // Režim
        root.addView(text("Režim", 18));
        RadioGroup rg = new RadioGroup(this);
        final int[] modes = {Cfg.MODE_AUTO, Cfg.MODE_TIME, Cfg.MODE_MANUAL};
        String[] names = {"Automaticky podľa svetelného senzora",
                "Podľa západu a východu slnka (bez senzora)",
                "Ručne (pevná hodnota)"};
        int cur = sp.getInt(Cfg.KEY_MODE, Cfg.MODE_AUTO);
        for (int i = 0; i < 3; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setText(names[i]);
            rb.setId(100 + i);
            rg.addView(rb);
            if (modes[i] == cur) rb.setChecked(true);
        }
        rg.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            public void onCheckedChanged(RadioGroup g, int id) {
                if (building) return;
                sp.edit().putInt(Cfg.KEY_MODE, modes[id - 100]).apply();
            }
        });
        root.addView(rg);

        int cap = Cfg.cap();
        addSlider(root, "Stmavenie cez deň (minimum)", Cfg.KEY_MIN, 0, 0, cap, "%");
        addSlider(root, "Stmavenie v noci (maximum)", Cfg.KEY_MAX, 70, 0, cap, "%");
        addSlider(root, "Citlivosť na tmu (vyššie = stmavuje už pri väčšom svetle)", Cfg.KEY_SENS, 5, 1, 10, "");
        addSlider(root, "Ručné stmavenie", Cfg.KEY_MANUAL, 50, 0, cap, "%");

        TextView note = text("Prekrytie nikdy nezablokuje dotyky. Najvyššie možné stmavenie: "
                + cap + " % (Android " + Build.VERSION.RELEASE + ").", 13);
        note.setPadding(0, dp(12), 0, 0);
        root.addView(note);

        SensorManager sm = (SensorManager) getSystemService(SENSOR_SERVICE);
        boolean hasLight = sm != null && sm.getDefaultSensor(Sensor.TYPE_LIGHT) != null;
        TextView s = text(hasLight ? "Svetelný senzor: nájdený"
                : "Svetelný senzor: nenájdený, použije sa režim podľa slnka", 13);
        root.addView(s);

        // Aktualizácie
        TextView ut = text("Aktualizácia appky", 18);
        ut.setPadding(0, dp(20), 0, 0);
        root.addView(ut);
        final EditText repo = new EditText(this);
        repo.setHint("GitHub repozitár (vlastník/názov)");
        repo.setSingleLine(true);
        repo.setText(sp.getString("repo", Updater.DEFAULT_REPO));
        root.addView(repo);
        final TextView upStatus = text("Verzia " + versionName(), 13);
        Button ub = new Button(this);
        ub.setText("Skontrolovať aktualizáciu");
        ub.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String r = repo.getText().toString().trim();
                sp.edit().putString("repo", r).apply();
                upStatus.setText("Kontrolujem…");
                Updater.check(MainActivity.this, r, new Updater.Callback() {
                    public void onStatus(String m) { upStatus.setText(m); }
                });
            }
        });
        root.addView(ub);
        root.addView(upStatus);

        building = false;
        setContentView(sv);
    }

    private void addSlider(LinearLayout root, String label, final String key, int def,
                           final int min, int max, final String unit) {
        final TextView t = text("", 15);
        t.setPadding(0, dp(14), 0, 0);
        root.addView(t);
        final String lab = label;
        int val = Math.max(min, Math.min(max, sp.getInt(key, def)));
        SeekBar sb = new SeekBar(this);
        sb.setMax(max - min);
        sb.setProgress(val - min);
        t.setText(lab + ": " + val + unit);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean user) {
                t.setText(lab + ": " + (p + min) + unit);
                if (user) sp.edit().putInt(key, p + min).apply();
            }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { }
        });
        root.addView(sb, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void openOverlaySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION));
            } catch (Exception e2) {
                startActivity(new Intent(Settings.ACTION_SETTINGS));
            }
        }
    }

    private String versionName() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (Exception e) { return "?"; }
    }

    private TextView text(String s, int sp) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        return t;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private final Runnable refresh = new Runnable() {
        public void run() {
            boolean can = Cfg.canOverlay(MainActivity.this);
            permBtn.setVisibility(can ? View.GONE : View.VISIBLE);
            if (!can) {
                status.setText("Chýba povolenie na zobrazenie cez iné aplikácie.");
            } else if (DimService.running) {
                String lux = DimService.lastLux >= 0 ? " · svetlo " + Math.round(DimService.lastLux) + " lx" : "";
                status.setText("Beží: stmavenie " + Math.round(DimService.shownDim * 100) + " %"
                        + lux + " (" + DimService.source + ")");
            } else {
                status.setText("Vypnuté.");
            }
            h.postDelayed(this, 700);
        }
    };

    @Override
    protected void onResume() {
        super.onResume();
        building = true;
        enable.setChecked(sp.getBoolean(Cfg.KEY_ENABLED, false));
        building = false;
        // Ak je zapnuté, ale služba nebeží (napr. práve udelené povolenie), spusti ju.
        if (sp.getBoolean(Cfg.KEY_ENABLED, false) && Cfg.canOverlay(this) && !DimService.running) {
            Cfg.startService(this);
        }
        h.post(refresh);
    }

    @Override
    protected void onPause() {
        super.onPause();
        h.removeCallbacks(refresh);
    }
}
