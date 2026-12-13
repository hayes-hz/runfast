package com.runfast.app.draw;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.Log;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.runfast.app.R;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;

/**
 * 画路线。
 *
 * 功能：
 *   点地图加点 → 连成折线 → 保存成 JSON
 *   搜索地名 → 定位到该处
 *   撤销上一点 / 清除重画
 *
 * 搜索用 Nominatim（OpenStreetMap 公共接口），免 key。
 * 结果按中文优先过滤，取前 6 条给用户选。
 */
public class RouteDrawActivity extends Activity {

    private static final String TAG = "RouteDraw";
    private static final String PREF = "drawn_routes";

    private DrawMapView map;
    private TextView tvStats, tvHint;
    private boolean satellite = true;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_route_draw);

        map = findViewById(R.id.draw_map);
        tvStats = findViewById(R.id.tv_stats);
        tvHint = findViewById(R.id.tv_hint);

        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        findViewById(R.id.btn_clear).setOnClickListener(v -> confirmClear());
        findViewById(R.id.btn_smooth).setOnClickListener(v -> smoothRoute());
        findViewById(R.id.btn_save).setOnClickListener(v -> saveRoute());
        findViewById(R.id.btn_undo).setOnClickListener(v -> {
            map.undoLast();
            refreshStats();
        });
        findViewById(R.id.btn_search).setOnClickListener(v -> showSearch());
        findViewById(R.id.btn_locate).setOnClickListener(v -> locateMe());
        findViewById(R.id.btn_layer).setOnClickListener(v -> {
            satellite = !satellite;
            map.setSatellite(satellite);
            toast(satellite ? "卫星图" : "标准图");
        });

        map.setOnPointListener((count, meters) -> refreshStats());

        // 从上次的地图中心开始，避免每次都在默认位置
        refreshStats();
    }

    private void refreshStats() {
        int n = map.getPoints().size();
        double m = map.totalMeters();
        String len = m >= 1000
                ? String.format("%.2f 公里", m / 1000.0)
                : String.format("%.0f 米", m);
        tvStats.setText("已选 " + n + " 个点 · " + len);

        if (n == 0) tvHint.setText("点击地图添加路径点");
        else if (n == 1) tvHint.setText("再加一个点就能连线");
        else tvHint.setText("继续点可延长，点 ↶ 撤销");
    }

    /**
     * 自动矫正：去抖 → Chaikin 平滑 → 闭合 → 等距重采样。
     * 手指画的线在真机上采样很密，毛刺多、间距不均，
     * 直接拿去跑会出现「忽快忽慢」和「原地抖动」，所以要先修一遍。
     */
    private void smoothRoute() {
        List<DrawMapView.Pt> src = map.getPoints();
        if (src.size() < 3) {
            toast("至少需要 3 个点才能矫正");
            return;
        }

        // 转成 core 的点，走一遍平滑
        List<com.runfast.app.core.Route.Point> in = new ArrayList<>();
        for (DrawMapView.Pt p : src) {
            in.add(new com.runfast.app.core.Route.Point(p.lat, p.lon));
        }
        double before = com.runfast.app.core.TrackSmoother.length(in);
        boolean closedBefore = com.runfast.app.core.TrackSmoother.isClosed(in, 30.0);

        // 步长 3 米：跑道几百米，3 米 ≈ 百分之一圈，够密也不臃肿
        List<com.runfast.app.core.Route.Point> out =
                com.runfast.app.core.TrackSmoother.clean(in, 3.0, 2);

        List<DrawMapView.Pt> back = new ArrayList<>();
        for (com.runfast.app.core.Route.Point p : out) {
            back.add(new DrawMapView.Pt(p.lat, p.lon));
        }
        map.setPoints(back);

        double after = com.runfast.app.core.TrackSmoother.length(out);
        refreshStats();

        StringBuilder msg = new StringBuilder();
        msg.append(String.format("点数 %d → %d\n", src.size(), back.size()));
        msg.append(String.format("周长 %.0f → %.0f 米\n", before, after));
        if (closedBefore) {
            msg.append("首尾已闭合 ✅");
        } else {
            msg.append("首尾缺口较大，没强行接（可撤销后补画）");
        }
        toast(msg.toString());
    }

    private void confirmClear() {
        if (map.getPoints().isEmpty()) {
            toast("还没有点");
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("清除重画？")
                .setMessage("已画的 " + map.getPoints().size() + " 个点会全部清掉。")
                .setPositiveButton("清除", (d, w) -> {
                    map.clearPoints();
                    refreshStats();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void saveRoute() {
        List<DrawMapView.Pt> pts = map.getPoints();
        if (pts.size() < 2) {
            toast("至少需要 2 个点");
            return;
        }

        // 起名字
        final EditText input = new EditText(this);
        input.setHint("例如：操场内圈");
        input.setText("自绘路线" + (countSaved() + 1));
        input.setPadding(40, 30, 40, 30);

        new AlertDialog.Builder(this)
                .setTitle("保存路线")
                .setMessage(String.format("共 %d 个点，总长 %.0f 米", pts.size(), map.totalMeters()))
                .setView(input)
                .setPositiveButton("保存", (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (TextUtils.isEmpty(name)) name = "自绘路线";
                    if (doSave(name, pts)) {
                        // 把名字回传给主界面，让它直接加载这条路线
                        setResult(RESULT_OK, new android.content.Intent()
                                .putExtra("route_name", name)
                                .putExtra("route_meters", map.totalMeters()));
                        toast("已保存，返回即可开始跑");
                        finish();
                    } else {
                        toast("保存失败");
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private boolean doSave(String name, List<DrawMapView.Pt> pts) {
        try {
            JSONArray arr = new JSONArray();
            for (DrawMapView.Pt p : pts) {
                JSONArray one = new JSONArray();
                one.put(p.lon);
                one.put(p.lat);
                arr.put(one);
            }

            JSONObject obj = new JSONObject();
            obj.put("name", name);
            obj.put("created", System.currentTimeMillis());
            obj.put("points", arr);

            String old = getSharedPreferences(PREF, MODE_PRIVATE).getString("list", "[]");
            JSONArray list = new JSONArray(old);
            list.put(obj);

            getSharedPreferences(PREF, MODE_PRIVATE).edit()
                    .putString("list", list.toString()).apply();
            return true;
        } catch (Throwable e) {
            Log.e(TAG, "save failed", e);
            return false;
        }
    }

    private int countSaved() {
        try {
            String raw = getSharedPreferences(PREF, MODE_PRIVATE).getString("list", "[]");
            return new JSONArray(raw).length();
        } catch (Throwable e) {
            return 0;
        }
    }

    // ==================== 搜索 ====================

    /**
     * 定位到当前位置。
     * 优先用最近已知位置（秒回），没有再发起单次定位请求。
     */
    private void locateMe() {
        try {
            android.location.LocationManager lm =
                    (android.location.LocationManager) getSystemService(LOCATION_SERVICE);
            if (lm == null) {
                toast("本机没有定位服务");
                return;
            }

            android.location.Location best = null;
            for (String p : new String[]{
                    android.location.LocationManager.GPS_PROVIDER,
                    android.location.LocationManager.NETWORK_PROVIDER,
                    android.location.LocationManager.PASSIVE_PROVIDER}) {
                try {
                    android.location.Location l = lm.getLastKnownLocation(p);
                    if (l == null) continue;
                    if (best == null || l.getTime() > best.getTime()) best = l;
                } catch (Throwable ignored) { }
            }

            if (best != null) {
                map.focusOn(best.getLatitude(), best.getLongitude(), 18);
                toast(String.format("已定位：%.5f, %.5f", best.getLatitude(), best.getLongitude()));
                return;
            }

            // 没有缓存位置：请求一次
            toast("正在定位…");
            if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{
                        android.Manifest.permission.ACCESS_FINE_LOCATION}, 1001);
                return;
            }

            final android.location.LocationManager flm = lm;
            android.location.LocationListener li = new android.location.LocationListener() {
                @Override public void onLocationChanged(android.location.Location l) {
                    map.focusOn(l.getLatitude(), l.getLongitude(), 18);
                    toast(String.format("已定位：%.5f, %.5f", l.getLatitude(), l.getLongitude()));
                    try { flm.removeUpdates(this); } catch (Throwable ignored) { }
                }
                @Override public void onStatusChanged(String s, int i, Bundle b) { }
                @Override public void onProviderEnabled(String s) { }
                @Override public void onProviderDisabled(String s) { }
            };
            flm.requestLocationUpdates(android.location.LocationManager.NETWORK_PROVIDER,
                    0, 0, li, android.os.Looper.getMainLooper());
            flm.requestLocationUpdates(android.location.LocationManager.GPS_PROVIDER,
                    0, 0, li, android.os.Looper.getMainLooper());

        } catch (Throwable e) {
            toast("定位失败：" + e.getMessage());
        }
    }

    private void showSearch() {
        final EditText input = new EditText(this);
        input.setHint("输入地名，如：南宁师范大学武鸣校区");
        input.setSingleLine(true);
        input.setPadding(40, 30, 40, 30);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(24, 10, 24, 0);
        box.addView(input);

        new AlertDialog.Builder(this)
                .setTitle("搜索地点")
                .setView(box)
                .setPositiveButton("搜索", (d, w) -> {
                    String q = input.getText().toString().trim();
                    if (!q.isEmpty()) searchAndPick(q);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 异步搜 Nominatim，回来后弹列表让用户选 */
    private void searchAndPick(final String query) {
        toast("搜索中…");
        new Thread(() -> {
            final List<String> names = new ArrayList<>();
            final List<double[]> coords = new ArrayList<>();
            String err = null;

            try {
                String url = "https://nominatim.openstreetmap.org/search?format=json&limit=6&accept-language=zh-CN&q="
                        + URLEncoder.encode(query, "UTF-8");

                HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(10000);
                conn.setRequestProperty("User-Agent", "Runfast/2.6 (personal use)");
                conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");

                if (conn.getResponseCode() == 200) {
                    InputStream in = conn.getInputStream();
                    StringBuilder sb = new StringBuilder();
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = in.read(buf)) > 0) sb.append(new String(buf, 0, n, "UTF-8"));
                    in.close();

                    JSONArray arr = new JSONArray(sb.toString());
                    for (int i = 0; i < arr.length() && i < 6; i++) {
                        JSONObject o = arr.getJSONObject(i);
                        String label = o.optString("display_name", "");
                        double lat = Double.parseDouble(o.optString("lat", "0"));
                        double lon = Double.parseDouble(o.optString("lon", "0"));
                        if (label.isEmpty() || lat == 0 || lon == 0) continue;
                        names.add(label);
                        coords.add(new double[]{lat, lon});
                    }
                } else {
                    err = "HTTP " + conn.getResponseCode();
                }
                conn.disconnect();
            } catch (Throwable e) {
                err = e.getMessage();
            }

            final String fErr = err;
            runOnUiThread(() -> {
                if (names.isEmpty()) {
                    toast("没找到：" + (fErr == null ? "换个关键词试试" : fErr));
                    return;
                }
                String[] items = new String[names.size()];
                for (int i = 0; i < names.size(); i++) {
                    String s = names.get(i);
                    items[i] = s.length() > 46 ? s.substring(0, 46) + "…" : s;
                }
                new AlertDialog.Builder(RouteDrawActivity.this)
                        .setTitle("选择地点")
                        .setItems(items, (d, which) -> {
                            double[] c = coords.get(which);
                            map.focusOn(c[0], c[1], 17);
                            toast("已定位到：" + items[which]);
                        })
                        .setNegativeButton("取消", null)
                        .show();
            });
        }).start();
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }
}
