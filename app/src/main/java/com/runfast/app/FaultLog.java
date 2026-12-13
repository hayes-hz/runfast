package com.runfast.app;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 崩溃日志落盘：闪退后能在 App 私有目录找到 crash.txt */
public final class FaultLog {

    private FaultLog() { }

    public static void install(final Context ctx) {
        final Context app = ctx.getApplicationContext();
        final Thread.UncaughtExceptionHandler def = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread t, Throwable e) {
                try {
                    String head = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                            .format(new Date()) + "  thread=" + t.getName() + "\n";
                    String body = Log.getStackTraceString(e);
                    File[] dirs = new File[]{
                            app.getExternalFilesDir(null),
                            new File(app.getFilesDir(), "")
                    };
                    for (File d : dirs) {
                        if (d == null) continue;
                        try {
                            File f = new File(d, "crash.txt");
                            FileWriter w = new FileWriter(f, true);
                            w.write(head);
                            w.write(body);
                            w.write("\n\n");
                            w.close();
                        } catch (Exception ignored) { }
                    }
                } catch (Throwable ignored) { }
                if (def != null) def.uncaughtException(t, e);
            }
        });
    }

    /** 把上一次的崩溃日志读出来（读完不删，方便反复看） */
    public static String last(Context ctx) {
        try {
            File[] dirs = new File[]{
                    ctx.getExternalFilesDir(null),
                    new File(ctx.getFilesDir(), "")
            };
            for (File d : dirs) {
                if (d == null) continue;
                File f = new File(d, "crash.txt");
                if (f.exists() && f.length() > 0) {
                    byte[] b = new byte[(int) Math.min(f.length(), 4000)];
                    java.io.FileInputStream in = new java.io.FileInputStream(f);
                    int n = in.read(b);
                    in.close();
                    return new String(b, 0, Math.max(0, n), "UTF-8");
                }
            }
        } catch (Exception ignored) { }
        return null;
    }

    public static void clear(Context ctx) {
        try {
            File[] dirs = new File[]{
                    ctx.getExternalFilesDir(null),
                    new File(ctx.getFilesDir(), "")
            };
            for (File d : dirs) {
                if (d == null) continue;
                File f = new File(d, "crash.txt");
                if (f.exists()) f.delete();
            }
        } catch (Exception ignored) { }
    }
}
