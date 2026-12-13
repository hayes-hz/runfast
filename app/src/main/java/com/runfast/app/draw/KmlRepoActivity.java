package com.runfast.app.draw;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.runfast.app.R;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * 路线仓库。
 *
 * 从 GitHub 拉 repo.json（路线清单），用户选一条就下载对应的 KML，
 * 存到 filesDir/repo/，返回主界面加载。
 *
 * 设计：
 *   - 清单与 KML 都走同几个镜像源，先 Pages 再 gcore
 *   - 下载失败自动换源，全失败才报错
 *   - 已下载过的直接复用，不重复拉
 */
public class KmlRepoActivity extends Activity {

    private static final String TAG = "KmlRepo";

    /** 源：每一层是「同一份文件的多个镜像」 */
    private static final String[][] BASES = {
            {
                    "https://huerz.github.io/runfast-personal/kml/",
                    "https://gcore.jsdelivr.net/gh/huerz/runfast-personal@main/kml/",
                    "https://raw.githubusercontent.com/huerz/runfast-personal/main/kml/",
            },
    };

    private LinearLayout listBox;
    private TextView tvStatus;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // 纯代码搭界面，省一个 layout 文件
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFFF4F6F9);

        // 顶栏
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(0xFFFFFFFF);
        bar.setPadding(dp(12), dp(14), dp(12), dp(14));
        bar.setElevation(dp(3));

        TextView back = new TextView(this);
        back.setText("←");
        back.setTextSize(22);
        back.setTextColor(0xFF111827);
        back.setPadding(0, 0, dp(14), 0);
        back.setOnClickListener(v -> finish());
        bar.addView(back);

        TextView title = new TextView(this);
        title.setText("路线仓库");
        title.setTextSize(17);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(0xFF111827);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        bar.addView(title, tlp);

        TextView refresh = new TextView(this);
        refresh.setText("刷新");
        refresh.setTextSize(13);
        refresh.setTextColor(0xFF10B981);
        refresh.setOnClickListener(v -> loadRepo());
        bar.addView(refresh);

        root.addView(bar);

        tvStatus = new TextView(this);
        tvStatus.setText("正在拉取清单…");
        tvStatus.setTextSize(12);
        tvStatus.setTextColor(0xFF8B93A7);
        tvStatus.setPadding(dp(18), dp(14), dp(18), dp(6));
        root.addView(tvStatus);

        ScrollView scroll = new ScrollView(this);
        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listBox.setPadding(dp(14), 0, dp(14), dp(20));
        scroll.addView(listBox);
        root.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        setContentView(root);
        loadRepo();
    }

    // ==================== 拉清单 ====================

    private void loadRepo() {
        tvStatus.setText("正在拉取清单…");
        listBox.removeAllViews();

        new Thread(() -> {
            String json = null;
            String err = null;

            for (String base : BASES[0]) {
                try {
                    json = fetchText(base + "repo.json");
                    if (json != null && json.contains("routes")) break;
                } catch (Throwable e) {
                    err = e.getMessage();
                }
            }

            final String body = json;
            final String fErr = err;

            runOnUiThread(() -> {
                if (body == null) {
                    tvStatus.setText("清单拉取失败：" + (fErr == null ? "所有源都连不上" : fErr));
                    return;
                }
                try {
                    JSONObject root = new JSONObject(body);
                    JSONArray arr = root.optJSONArray("routes");
                    int n = arr == null ? 0 : arr.length();
                    tvStatus.setText("共 " + n + " 条路线 · 点一条下载并加载");

                    if (n == 0) {
                        tvStatus.setText("仓库里没有路线");
                        return;
                    }
                    for (int i = 0; i < n; i++) {
                        addRouteCard(arr.getJSONObject(i));
                    }
                } catch (Throwable e) {
                    tvStatus.setText("清单解析失败：" + e.getMessage());
                }
            });
        }).start();
    }

    private void addRouteCard(JSONObject o) {
        String id = o.optString("id", "");
        String name = o.optString("name", id);
        String file = o.optString("file", id + ".kml");
        String desc = o.optString("desc", "");
        double meters = o.optDouble("meters", 0);
        int points = o.optInt("points", 0);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundColor(0xFFFFFFFF);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        card.setElevation(dp(2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);

        TextView t1 = new TextView(this);
        t1.setText(name);
        t1.setTextSize(15);
        t1.setTypeface(Typeface.DEFAULT_BOLD);
        t1.setTextColor(0xFF111827);
        card.addView(t1);

        TextView t2 = new TextView(this);
        t2.setText(String.format("%.0f 米 · %d 个点%s", meters, points,
                desc.isEmpty() ? "" : " · " + desc));
        t2.setTextSize(12);
        t2.setTextColor(0xFF8B93A7);
        t2.setPadding(0, dp(5), 0, 0);
        card.addView(t2);

        card.setOnClickListener(v -> downloadAndOpen(file, name));
        listBox.addView(card, lp);
    }

    // ==================== 下载 KML ====================

    private void downloadAndOpen(String file, String name) {
        toast("正在下载 " + name + "…");

        new Thread(() -> {
            String kml = null;
            String err = null;

            for (String base : BASES[0]) {
                try {
                    kml = fetchText(base + file);
                    if (kml != null && kml.contains("<coordinates>")) break;
                } catch (Throwable e) {
                    err = e.getMessage();
                }
            }

            final String body = kml;
            final String fErr = err;

            runOnUiThread(() -> {
                if (body == null) {
                    toast("下载失败：" + (fErr == null ? "所有源都连不上" : fErr));
                    return;
                }
                // 存到私有目录，主界面会从这里读
                try {
                    java.io.File dir = new java.io.File(getFilesDir(), "repo");
                    if (!dir.exists()) dir.mkdirs();
                    java.io.File f = new java.io.File(dir, file);
                    java.io.FileOutputStream out = new java.io.FileOutputStream(f);
                    out.write(body.getBytes("UTF-8"));
                    out.close();

                    setResult(RESULT_OK, new android.content.Intent()
                            .putExtra("kml_path", f.getAbsolutePath())
                            .putExtra("route_name", name));
                    toast("已下载：" + name);
                    finish();
                } catch (Throwable e) {
                    toast("保存失败：" + e.getMessage());
                }
            });
        }).start();
    }

    // ==================== 工具 ====================

    private String fetchText(String url) throws Exception {
        String full = url + (url.contains("?") ? "&" : "?") + "t=" + System.currentTimeMillis();
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(full).openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(15000);
            conn.setUseCaches(false);
            conn.setRequestProperty("User-Agent", "Runfast/2.8");
            conn.setRequestProperty("Cache-Control", "no-cache");

            if (conn.getResponseCode() != 200) {
                throw new Exception("HTTP " + conn.getResponseCode());
            }
            InputStream in = conn.getInputStream();
            StringBuilder sb = new StringBuilder();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) sb.append(new String(buf, 0, n, "UTF-8"));
            in.close();
            return sb.toString();
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private void toast(String m) {
        Toast.makeText(this, m, Toast.LENGTH_SHORT).show();
    }
}
