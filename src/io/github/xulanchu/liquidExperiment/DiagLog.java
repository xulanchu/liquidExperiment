package io.github.xulanchu.liquidExperiment;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Diagnostic log channel from the module code inside a host app back to
 * the settings app (v0.0.7).
 *
 * <p>Android does not let a normal app read another process's logcat, so
 * render/install anomalies are reported explicitly: the module writes a
 * one-line summary through {@link ConfigProvider}, which appends it to a
 * ring buffer in the settings prefs. The settings UI shows the buffer
 * on its log page for copy/share into a GitHub Issue. Normal heartbeats
 * never land here — only anomalies — and identical messages are
 * throttled so a per-frame failure cannot flood the buffer.
 *
 * <p>v0.0.29: Meituan lines are additionally dual-written to
 * {@code Download/拟态探针/拟态实验室-美团诊断-com.sankuai.meituan.txt}
 * via MediaStore (the probe's proven route, no storage permission on
 * Android 10+). The Meituan process apparently cannot reach
 * ConfigProvider at all, so the provider channel alone produced zero
 * log lines and the failure was invisible; the file makes Meituan's
 * state readable in any file manager. Meituan only — every other
 * host keeps the provider channel alone. Lines carry the same
 * process/activity/switch/bar state as the settings log, nothing
 * more.
 */
final class DiagLog {

    private static volatile WeakReference<Context> sContext =
            new WeakReference<>(null);
    private static volatile HostApp sApp;
    private static volatile String sLastMessage = "";
    private static volatile long sLastAtMs;

    /** Meituan dual-write file (v0.0.29), beside the probe logs. */
    private static final String MEITUAN_FILE_NAME =
            "拟态实验室-美团诊断-com.sankuai.meituan.txt";
    /** Truncate-and-restart the dual-write file past this size. */
    private static final long MEITUAN_FILE_MAX_BYTES = 512L * 1024L;
    /** Serial background writer: MediaStore I/O never blocks a frame. */
    private static volatile ExecutorService sFileWriter;

    private DiagLog() {
    }

    static void attach(Context ctx, HostApp app) {
        sContext = new WeakReference<>(ctx);
        sApp = app;
    }

    /** Report one anomaly line; safe to call from any thread. */
    static void report(String level, String message) {
        try {
            long now = System.currentTimeMillis();
            String key = level + "|" + message;
            if (key.equals(sLastMessage) && now - sLastAtMs < 60_000L) {
                return;
            }
            sLastMessage = key;
            sLastAtMs = now;
            Context ctx = sContext.get();
            HostApp app = sApp;
            if (ctx == null || app == null) {
                return;
            }
            String time = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA)
                    .format(new Date(now));
            String line = time + " [" + level + "] " + app.pkg + " " + message;
            if (line.length() > 500) {
                line = line.substring(0, 500);
            }
            if (app == HostApp.MEITUAN) {
                // File first: if the provider is unreachable (the
                // very failure this exists for) the line is still
                // on disk where the user can find it.
                appendMeituanFile(ctx, line);
            }
            ContentValues values = new ContentValues();
            values.put("diagPkg", app.pkg);
            values.put("diagAt", now);
            values.put("diagLine", line);
            ctx.getContentResolver().update(
                    GlassConfig.CONFIG_URI, values, null, null);
        } catch (Throwable ignored) {
            // Diagnostics must never break the host app.
        }
    }

    /**
     * Appends one line to the Meituan diagnostic file under
     * {@code Download/拟态探针/} on a serial background thread.
     * The file is owned by the Meituan process (same route the
     * probe already proved writable from inside Meituan) and
     * visible in any file manager. Past the size cap the file
     * restarts from the current line instead of growing forever.
     */
    private static void appendMeituanFile(Context ctx, String line) {
        try {
            ExecutorService writer = sFileWriter;
            if (writer == null) {
                synchronized (DiagLog.class) {
                    writer = sFileWriter;
                    if (writer == null) {
                        writer = Executors.newSingleThreadExecutor(r -> {
                            Thread t = new Thread(r, "liquid-diag-file");
                            t.setDaemon(true);
                            return t;
                        });
                        sFileWriter = writer;
                    }
                }
            }
            final Context appCtx = ctx.getApplicationContext() != null
                    ? ctx.getApplicationContext() : ctx;
            writer.execute(() -> writeMeituanLine(appCtx, line));
        } catch (Throwable ignored) {
            // Diagnostics must never break the host app.
        }
    }

    private static void writeMeituanLine(Context ctx, String line) {
        if (Build.VERSION.SDK_INT < 29) {
            return;
        }
        try {
            ContentResolver cr = ctx.getContentResolver();
            String rel = Environment.DIRECTORY_DOWNLOADS + "/拟态探针";
            Uri uri = null;
            long size = 0L;
            try (Cursor c = cr.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    new String[]{MediaStore.Downloads._ID,
                            MediaStore.Downloads.SIZE},
                    MediaStore.Downloads.DISPLAY_NAME + "=? AND "
                            + MediaStore.Downloads.RELATIVE_PATH + "=?",
                    new String[]{MEITUAN_FILE_NAME, rel + "/"}, null)) {
                if (c != null && c.moveToFirst()) {
                    uri = Uri.withAppendedPath(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                            String.valueOf(c.getLong(0)));
                    size = c.isNull(1) ? 0L : c.getLong(1);
                }
            }
            if (uri == null) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Downloads.DISPLAY_NAME,
                        MEITUAN_FILE_NAME);
                values.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
                values.put(MediaStore.Downloads.RELATIVE_PATH, rel);
                uri = cr.insert(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            }
            if (uri == null) {
                return;
            }
            String mode = size > MEITUAN_FILE_MAX_BYTES ? "wt" : "wa";
            try (OutputStream out = cr.openOutputStream(uri, mode)) {
                if (out != null) {
                    out.write((line + "\n").getBytes("UTF-8"));
                }
            }
        } catch (Throwable ignored) {
            // Diagnostics must never break the host app.
        }
    }
}
