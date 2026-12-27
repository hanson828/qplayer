package dev.t1m3.qplayer.android.kmp.update;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import androidx.core.content.FileProvider;

import dev.t1m3.qplayer.bridge.PlayerController;
import dev.t1m3.qplayer.util.Logger;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * The controller's in-app update installer: downloads the release APK into app storage
 * with progress, trying each candidate url (fastest mirror first, then the direct
 * GitHub url) until one succeeds, then hands it to the system package installer
 * through the app's {@link FileProvider}.
 */
public final class UpdateInstaller implements PlayerController.Installer {

    private final Context app;
    private final PlayerController controller;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final java.util.concurrent.atomic.AtomicBoolean downloading =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /** A downloaded APK awaiting the "install unknown apps" grant; {@link #resumePendingInstall}
     *  retries it (without re-downloading) once the user returns from the settings screen.
     *  Main-thread only. */
    private File pendingInstallApk;

    public UpdateInstaller(Context context, PlayerController controller) {
        this.app = context.getApplicationContext();
        this.controller = controller;
    }

    /** Where the APK lands; {@code res/xml/file_paths.xml} exposes this directory. */
    public static File updatesDir(Context context) {
        return new File(context.getExternalFilesDir(null), "updates");
    }

    @Override
    public void downloadAndInstall(String[] urls) {
        if (urls == null || urls.length == 0) {
            controller.setUpdateProgress(-2);
            return;
        }
        if (!downloading.compareAndSet(false, true)) return;
        new Thread(() -> {
            try {
                File out = new File(updatesDir(app), "qplayer-update.apk");
                File dir = out.getParentFile();
                if (dir != null) dir.mkdirs();
                for (String url : urls) {
                    if (downloadOne(url, out)) {
                        controller.setUpdateProgress(100);
                        main.post(() -> installApk(out));
                        return;
                    }
                    Logger.warn("update source failed, trying next: {}", url);
                }
                controller.setUpdateProgress(-2);
            } finally {
                downloading.set(false);
            }
        }, "qplayer-update-dl").start();
    }

    /** Download a single url into {@code out} via a temporary {@code .part} file,
     *  reporting progress; false on any failure (so the caller can try the next mirror). */
    private boolean downloadOne(String url, File out) {
        HttpURLConnection conn = null;
        File tmp = new File(out.getParentFile(), out.getName() + ".part");
        boolean committed = false;
        try {
            URL current = new URL(url);
            for (int hop = 0; ; hop++) {
                conn = (HttpURLConnection) current.openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(15_000);
                conn.setReadTimeout(30_000);
                conn.setRequestProperty("User-Agent", "qplayer-updater");
                int code = conn.getResponseCode();
                if (code == HttpURLConnection.HTTP_MOVED_PERM
                        || code == HttpURLConnection.HTTP_MOVED_TEMP
                        || code == HttpURLConnection.HTTP_SEE_OTHER
                        || code == 307
                        || code == 308) {
                    if (hop >= 5) return false;
                    String location = conn.getHeaderField("Location");
                    conn.disconnect();
                    conn = null;
                    if (location == null || location.trim().isEmpty()) return false;
                    URL next = new URL(current, location);
                    String nextProto = next.getProtocol();
                    boolean httpsOk = "https".equalsIgnoreCase(nextProto);
                    boolean httpOk = "http".equalsIgnoreCase(nextProto)
                            && "http".equalsIgnoreCase(current.getProtocol());
                    if (!httpsOk && !httpOk) return false;
                    current = next;
                    continue;
                }
                if (code < 200 || code >= 300) return false;
                break;
            }
            long total = conn.getContentLengthLong();
            long read = 0L;
            try (InputStream in = conn.getInputStream();
                 FileOutputStream fos = new FileOutputStream(tmp)) {
                byte[] buf = new byte[16384];
                int n;
                int lastPct = -1;
                while ((n = in.read(buf)) != -1) {
                    if (n == 0) continue;
                    fos.write(buf, 0, n);
                    read += n;
                    if (total > 0L) {
                        int pct = (int) Math.min(99L, (read * 100L) / total);
                        if (pct != lastPct) {
                            lastPct = pct;
                            controller.setUpdateProgress(pct);
                        }
                    }
                }
            }
            if (read <= 0L || (total > 0L && read != total)) return false;
            if (out.exists() && !out.delete()) return false;
            committed = tmp.renameTo(out);
            return committed && out.length() == read;
        } catch (Throwable e) {
            Logger.warn("update download failed {}: {}", url, e.toString());
            return false;
        } finally {
            if (conn != null) conn.disconnect();
            if (!committed && tmp.exists()) tmp.delete();
        }
    }

    /** Back from the unknown-sources grant: resume the parked install now that the
     *  permission is in place. Main thread (Activity.onResume). */
    public void resumePendingInstall() {
        if (pendingInstallApk == null || !canInstall()) return;
        File apk = pendingInstallApk;
        pendingInstallApk = null;
        if (apk.isFile()) doInstallApk(apk);
    }

    private boolean canInstall() {
        return Build.VERSION.SDK_INT < 26 || app.getPackageManager().canRequestPackageInstalls();
    }

    /** Launch the system package installer for the downloaded APK, requesting the
     *  unknown-sources grant first when needed. */
    private void installApk(File apk) {
        if (!canInstall()) {
            // Park the APK and send the user to grant the permission; resumePendingInstall
            // continues when they come back, so they needn't re-download.
            pendingInstallApk = apk;
            controller.setUpdateProgress(-1);
            try {
                app.startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + app.getPackageName()))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Throwable e) {
                Logger.error("open install-sources settings failed: {}", e.toString());
                controller.setUpdateProgress(-2);
            }
            return;
        }
        doInstallApk(apk);
    }

    private void doInstallApk(File apk) {
        try {
            Uri uri = FileProvider.getUriForFile(app, app.getPackageName() + ".fileprovider", apk);
            app.startActivity(new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK));
            controller.setUpdateProgress(-1);
        } catch (Throwable e) {
            Logger.error("install apk failed: {}", e.toString());
            controller.setUpdateProgress(-2);
        }
    }
}
