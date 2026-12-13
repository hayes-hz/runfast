package com.runfast.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;

import androidx.core.content.FileProvider;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 联网更新：
 *   1) 请求一个 JSON（update.json），拿到最新 versionCode / 下载地址
 *   2) 比本机 versionCode 大就提示更新
 *   3) 下载 APK 到私有目录，用 FileProvider 拉起系统安装器
 *
 * update.json 格式：
 * {
 *   "versionCode": 3,
 *   "versionName": "2.1",
 *   "url": "http://192.168.1.10:8765/Runfast.apk",
 *   "changelog": "1. fix xx\n2. add yy"
 * }
 */
public class VersionGate {

    private static final String TAG = "VersionGate";

    public static class Info {
        public int versionCode;
        public String versionName = "";
        public String url = "";
        public String changelog = "";
        /** 全部下载源，按优先级排列；没有 urls 字段时只有 url 一个 */
        public java.util.List<String> downloadUrls = new java.util.ArrayList<String>();
    }

    public interface Callback {
        void onChecked(Info info, int localVersionCode, String error);
        void onProgress(int percent);
        void onDownloaded(File apk, String error);
    }

    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static volatile boolean canceled = false;

    public static void cancelDownload() { canceled = true; }

    public static int localVersionCode(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            if (Build.VERSION.SDK_INT >= 28) return (int) pi.getLongVersionCode();
            return pi.versionCode;
        } catch (Exception e) {
            return 0;
        }
    }

    /** 依次尝试多个源，第一个成功的就用 */
    public static void check(final Context ctx, final String[] urls, final Callback cb) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                final int localVer = localVersionCode(ctx);
                Info info = null;
                String lastErr = null;
                for (String u : urls) {
                    if (u == null || u.trim().isEmpty()) continue;
                    try {
                        Info i = fetch(u.trim());
                        if (i == null) continue;
                        // 版本号不小于本机 -> 有效，直接用；否则可能是 CDN 旧缓存，记下再找
                        if (i.versionCode >= localVer) { info = i; break; }
                        if (info == null) info = i;
                    } catch (Exception e) {
                        lastErr = e.getMessage();
                        Log.w(TAG, "source failed: " + u + " -> " + lastErr);
                    }
                }
                final Info fi = info;
                final String fe = (info != null) ? null
                        : (lastErr == null ? "All update sources unreachable" : lastErr);
                final int local = localVer;
                UI.post(new Runnable() {
                    @Override
                    public void run() {
                        if (cb != null) cb.onChecked(fi, local, fe);
                    }
                });
            }
        }).start();
    }

    /** 拉一次 JSON；自动加时间戳，避免 CDN / 本地缓存返回旧内容 */
    private static Info fetch(String jsonUrl) throws Exception {
        String sep = jsonUrl.contains("?") ? "&" : "?";
        String full = jsonUrl + sep + "t=" + System.currentTimeMillis();
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(full).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            conn.setUseCaches(false);
            conn.setRequestProperty("Cache-Control", "no-cache, no-store");
            conn.setRequestProperty("Pragma", "no-cache");
            int code = conn.getResponseCode();
            if (code != 200) throw new Exception("HTTP " + code);
            InputStream in = conn.getInputStream();
            StringBuilder sb = new StringBuilder();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) sb.append(new String(buf, 0, n, "UTF-8"));
            in.close();

            JSONObject o = new JSONObject(sb.toString());
            Info info = new Info();
            info.versionCode = o.optInt("versionCode", 0);
            info.versionName = o.optString("versionName", "");
            info.url = o.optString("url", "");
            info.changelog = o.optString("changelog", "");
            org.json.JSONArray arr = o.optJSONArray("urls");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    String u = arr.optString(i, "");
                    if (u != null && !u.trim().isEmpty()) info.downloadUrls.add(u.trim());
                }
            }
            if (info.downloadUrls.isEmpty() && info.url != null && !info.url.trim().isEmpty()) {
                info.downloadUrls.add(info.url.trim());
            }
            if (info.versionCode <= 0) throw new Exception("Invalid versionCode");
            return info;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** 单源下载；成功返回 File，失败抛异常 */
    private static File downloadOne(Context ctx, String apkUrl, int expectedCode, Callback cb) throws Exception {
        File dir = new File(ctx.getFilesDir(), "updates");
        if (!dir.exists() && !dir.mkdirs()) throw new Exception("Cannot create cache dir");
        File out = new File(dir, "Runfast-" + expectedCode + ".apk");
        if (out.exists() && !out.delete()) throw new Exception("Cannot clear old file");

        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(apkUrl).openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(25000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "Runfast");
            int code = conn.getResponseCode();
            if (code != 200) throw new Exception("HTTP " + code);

            int total = conn.getContentLength();
            InputStream in = conn.getInputStream();
            FileOutputStream fos = new FileOutputStream(out);
            byte[] buf = new byte[8192];
            int n, done = 0, lastPct = -1;
            try {
                while ((n = in.read(buf)) > 0) {
                    if (canceled) throw new Exception("Cancelled");
                    fos.write(buf, 0, n);
                    done += n;
                    if (total > 0) {
                        int pct = (int) (done * 100L / total);
                        if (pct != lastPct) {
                            lastPct = pct;
                            final int fp = pct;
                            UI.post(new Runnable() {
                                @Override public void run() { if (cb != null) cb.onProgress(fp); }
                            });
                        }
                    } else {
                        UI.post(new Runnable() {
                            @Override public void run() { if (cb != null) cb.onProgress(-1); }
                        });
                    }
                }
            } finally {
                try { in.close(); } catch (Exception ignored) { }
                try { fos.close(); } catch (Exception ignored) { }
            }

            if (done <= 0) throw new Exception("Downloaded content is empty");

            PackageInfo pi = ctx.getPackageManager().getPackageArchiveInfo(out.getAbsolutePath(), 0);
            if (pi == null) throw new Exception("Downloaded APK is not readable");
            int got = Build.VERSION.SDK_INT >= 28 ? (int) pi.getLongVersionCode() : pi.versionCode;
            if (got != expectedCode) {
                out.delete();
                throw new Exception("Version mismatch (v" + pi.versionName + " code " + got + "）");
            }
            return out;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** 多源下载：依次尝试，第一个成功就用 */
    public static void download(final Context ctx, final java.util.List<String> apkUrls,
                                final int expectedCode, final Callback cb) {
        canceled = false;
        final java.util.List<String> list = (apkUrls == null)
                ? new java.util.ArrayList<String>() : new java.util.ArrayList<String>(apkUrls);
        new Thread(new Runnable() {
            @Override public void run() {
                String lastErr = null;
                for (int i = 0; i < list.size(); i++) {
                    if (canceled) {
                        post(cb, null, "Cancelled");
                        return;
                    }
                    final int idx = i;
                    final int total = list.size();
                    // -2 起的负数表示"正在切换源"
                    UI.post(new Runnable() {
                        @Override public void run() {
                            if (cb != null) cb.onProgress(-2 - idx);
                            if (cb != null && total > 1) cb.onProgress(-100 - idx);
                        }
                    });
                    try {
                        File f = downloadOne(ctx, list.get(i), expectedCode, cb);
                        post(cb, f, null);
                        return;
                    } catch (Exception e) {
                        lastErr = e.getMessage();
                        Log.w(TAG, "source " + (i + 1) + "/" + total + " failed: " + lastErr);
                    }
                }
                post(cb, null, list.isEmpty() ? "No usable download URL" : ("All sources failed: " + lastErr));
            }
        }).start();
    }

    private static void post(final Callback cb, final File f, final String err) {
        UI.post(new Runnable() {
            @Override public void run() { if (cb != null) cb.onDownloaded(f, err); }
        });
    }

    /** 拉起系统安装器 */
    public static boolean install(Activity act, File apk) {
        try {
            if (Build.VERSION.SDK_INT >= 26 && !act.getPackageManager().canRequestPackageInstalls()) {
                try {
                    act.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + act.getPackageName())));
                } catch (Exception ignored) { }
                return false;
            }
            Uri uri = FileProvider.getUriForFile(act, act.getPackageName() + ".fileprovider", apk);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            act.startActivity(i);
            return true;
        } catch (Exception e) {
            Log.e(TAG, "install failed", e);
            return false;
        }
    }
}
