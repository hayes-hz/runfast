package com.runfast.app.net;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 清单拉取器。
 *
 * 多个源依次尝试，谁先返回有效清单就用谁。
 * 网络请求全部在后台线程，结果回主线程。
 *
 * 缓存策略：URL 后面挂时间戳 + no-cache 头，
 * 避免 CDN 返回上次的旧清单（这个坑在更新检查里很常见）。
 */
public final class UpdateFetcher {

    private static final String TAG = "UpdateFetcher";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static final int CONNECT_TIMEOUT = 8000;
    private static final int READ_TIMEOUT = 8000;

    private UpdateFetcher() { }

    /** 回调：成功给 manifest，失败给 error */
    public interface Callback {
        void onResult(UpdateManifest manifest, String error);
    }

    /**
     * 从多个源里找一个有效清单。
     * @param sources 清单地址数组，按优先级排列
     * @param localCode 当前版本号，用于筛选"比本地新"的清单
     */
    public static void fetch(final String[] sources, final int localCode, final Callback cb) {
        new Thread(() -> {
            UpdateManifest best = null;
            String lastError = null;

            if (sources == null || sources.length == 0) {
                deliver(cb, null, "没有配置更新源");
                return;
            }

            for (String src : sources) {
                if (src == null || src.trim().isEmpty()) continue;

                try {
                    UpdateManifest m = fetchOne(src.trim());
                    if (m == null) continue;

                    // 比本地新，直接采用
                    if (m.newerThan(localCode)) {
                        best = m;
                        break;
                    }
                    // 不比本地新，先记下（可能是 CDN 旧缓存，继续找）
                    if (best == null) best = m;

                } catch (Throwable e) {
                    lastError = e.getMessage();
                    Log.w(TAG, "source failed: " + src + " -> " + lastError);
                }
            }

            deliver(cb, best, best == null ? (lastError == null ? "所有更新源都连不上" : lastError) : null);
        }).start();
    }

    /** 拉一个地址并解析 */
    private static UpdateManifest fetchOne(String url) throws Exception {
        String full = url + (url.contains("?") ? "&" : "?") + "t=" + System.currentTimeMillis();

        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(full).openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT);
            conn.setReadTimeout(READ_TIMEOUT);
            conn.setUseCaches(false);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("Cache-Control", "no-cache, no-store");
            conn.setRequestProperty("Pragma", "no-cache");
            conn.setRequestProperty("User-Agent", "Runfast-Updater");

            int code = conn.getResponseCode();
            if (code != 200) throw new Exception("HTTP " + code);

            String body = readAll(conn.getInputStream());
            return UpdateManifest.parse(body);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String readAll(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder();
        byte[] buf = new byte[4096];
        int n;
        try {
            while ((n = in.read(buf)) > 0) {
                sb.append(new String(buf, 0, n, "UTF-8"));
            }
        } finally {
            try { in.close(); } catch (Throwable ignored) { }
        }
        return sb.toString();
    }

    private static void deliver(final Callback cb, final UpdateManifest m, final String err) {
        MAIN.post(() -> {
            if (cb != null) cb.onResult(m, err);
        });
    }
}
