package sk.nocne.stmavenie;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Aktualizácia z GitHub Releases (verejný repozitár "vlastník/názov").
 * Tag vydania musí byť "v<číslo>", napr. v2; číslo = versionCode. K vydaniu patrí jeden .apk súbor.
 * Inštaláciu musí používateľ raz potvrdiť v systémovom okne.
 */
final class Updater {
    interface Callback { void onStatus(String msg); }

    private Updater() {}

    static void check(final Context ctx, final String repo, final Callback cb) {
        final Context app = ctx.getApplicationContext();
        final Handler ui = new Handler(Looper.getMainLooper());
        new Thread(new Runnable() {
            public void run() {
                String msg;
                try {
                    msg = doCheck(app, repo);
                } catch (Exception e) {
                    msg = "Aktualizácia zlyhala: " + e.getMessage();
                }
                final String m = msg;
                ui.post(new Runnable() { public void run() { cb.onStatus(m); } });
            }
        }).start();
    }

    private static String doCheck(Context ctx, String repo) throws Exception {
        if (repo == null || !repo.matches("[\\w.-]+/[\\w.-]+"))
            return "Zadaj repozitár v tvare vlastník/názov.";
        JSONObject rel = new JSONObject(readString("https://api.github.com/repos/" + repo + "/releases/latest"));
        String tag = rel.getString("tag_name");
        int remote = Integer.parseInt(tag.replaceAll("[^0-9]", ""));
        int local = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionCode;
        if (remote <= local) return "Máš najnovšiu verziu (" + local + ").";
        String url = null;
        JSONArray assets = rel.getJSONArray("assets");
        for (int i = 0; i < assets.length(); i++) {
            JSONObject a = assets.getJSONObject(i);
            if (a.getString("name").endsWith(".apk")) { url = a.getString("browser_download_url"); break; }
        }
        if (url == null) return "Vydanie " + tag + " neobsahuje APK.";

        if (Build.VERSION.SDK_INT < 21) return "Aktualizácia vyžaduje Android 5+.";
        PackageInstaller pi = ctx.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams sp =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        int id = pi.createSession(sp);
        PackageInstaller.Session s = pi.openSession(id);
        try {
            HttpURLConnection c = open(url);
            long len = c.getContentLength();
            InputStream in = c.getInputStream();
            OutputStream out = s.openWrite("update.apk", 0, len > 0 ? len : -1);
            byte[] buf = new byte[32768];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            s.fsync(out);
            out.close();
            in.close();
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? 0x02000000 : 0);
            PendingIntent p = PendingIntent.getBroadcast(ctx, id,
                    new Intent(ctx, UpdateReceiver.class), flags);
            s.commit(p.getIntentSender());
        } catch (Exception e) {
            s.abandon();
            throw e;
        } finally {
            s.close();
        }
        return "Stiahnuté verzia " + remote + ". Potvrď inštaláciu v okne systému.";
    }

    private static HttpURLConnection open(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "nocne-stmavenie");
        c.setRequestProperty("Accept", "application/vnd.github+json");
        int code = c.getResponseCode();
        if (code == 404) throw new Exception("repozitár alebo vydanie sa nenašlo (musí byť verejný)");
        if (code != 200) throw new Exception("HTTP " + code);
        return c;
    }

    private static String readString(String url) throws Exception {
        InputStream in = open(url).getInputStream();
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        return bo.toString("UTF-8");
    }

    /** Prijíma výsledok inštalácie od systému a zobrazí potvrdzovacie okno. */
    static void handle(Context ctx, Intent i) {
        int st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -1);
        if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = (Intent) i.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(confirm);
            }
        }
    }
}
