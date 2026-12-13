package com.runfast.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.util.Log;
import android.util.LruCache;
import android.view.View;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 悬浮窗里的"AMap + track"视图。
 * 直接拼高德公开瓦片（无需开发者 Key），GCJ-02 坐标系，
 * 轨迹在绘制前已由 WGS-84 转成 GCJ-02，所以落点不会偏。
 */
public class RouteMapView extends View {

    private static final int TILE = 256;
    private static final int MIN_ZOOM = 12;

    /**
     * 拉取失败后的冷却表：key -> 可以重试的时间点。
     * 没有这个，失败会变成「重绘 -> 重拉 -> 再失败 -> 再重绘」的自激循环，
     * 满屏瓦片轮流失败时地图就会持续闪烁。
     */
    private final java.util.Map<String, Long> failUntil =
            java.util.Collections.synchronizedMap(new java.util.HashMap<String, Long>());
    private static final long FAIL_COOLDOWN_MS = 8_000L;

    /**
     * 武鸣校区电子围栏范围的中心。
     * 四至大约：北 23.1828 / 南 23.1735 / 西 108.2708 / 东 108.2892
     * 默认全局视角对准这里。
     */
    private static final double CAMPUS_LAT = 23.1781;
    private static final double CAMPUS_LON = 108.2800;

    /** 全局视角：能看到整个校园和周边路名 */
    private static final int ZOOM_CAMPUS = 16;
    /** 聚焦视角：跑道清晰，周边地名仍可见 */
    private static final int ZOOM_FOCUS = 18;

    /** 标准图最高 18 级：高德再往上就是纯色瓦片，没有道路细节 */
    private static final int MAX_ZOOM_ROAD = 18;
    /** 卫星图最高 18 级：Esri 在这个级别仍有清晰影像 */
    private static final int MAX_ZOOM_SAT = 18;

    // 标准路网瓦片
    private static final String[] TILE_ROAD = new String[]{
            "https://webrd01.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8&x={x}&y={y}&z={z}",
            "https://webrd02.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8&x={x}&y={y}&z={z}"
    };

    // 卫星影像：Esri World Imagery 优先（0.3~1m 分辨率，直连可用）
    // 高德 style=6 作备用
    private static final String[] TILE_SAT = new String[]{
            "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}",
            "https://services.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}",
            "https://webst01.is.autonavi.com/appmaptile?style=6&x={x}&y={y}&z={z}",
            "https://webst02.is.autonavi.com/appmaptile?style=6&x={x}&y={y}&z={z}"
    };

    /** 是否使用卫星影像（默认开：校区全局视角用影像更直观） */
    private boolean satellite = true;
    private String[] tileUrls = TILE_SAT;

    private final Paint pTrack = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pDone = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pDot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pEmpty = new Paint();
    /** 父级瓦片放大绘制用的中间缓冲 */
    private final android.graphics.Rect srcRect = new android.graphics.Rect();
    private final android.graphics.RectF dstRect = new android.graphics.RectF();
    private final Paint pTileSmooth = new Paint(Paint.FILTER_BITMAP_FLAG);

    private final List<double[]> wgs = new ArrayList<double[]>();   // 原始 WGS-84
    private final List<double[]> gcj = new ArrayList<double[]>();   // GCJ-02（高德用）
    private final List<Double> cum = new ArrayList<Double>();
    private double total = 0;
    private double progress = 0;
    private double bearing = 0;

    private int zoom = 16;
    private double centerLat = 0, centerLon = 0;
    private boolean ready = false;
    private boolean focused = false;
    private Bitmap arrowBmp;

    /**
     * 每圈横向漂移，米。
     *
     * 真人跑圈不会每一圈都踩在同一条线上——落点总会差个几十厘米。
     * 一条完全重合的轨迹跑 34 圈，等于是同一根线叠了 34 遍，
     * 这在肉眼和任何轨迹分析里都是最明显的机器特征。
     *
     * 取值参考 lepao-run 的 lap_line_drift_m = 0.8。
     * 用正弦而不是随机：随机每次刷新都会不一样，看起来像在抖；
     * 正弦三圈一循环，稳定、可复现，也像人被跑道内侧线推来推去。
     */
    private double lapDriftM = 0.8;
    /** 漂移周期（圈数）。三圈回到原点，避免出现"完美闭合"的错觉 */
    private static final double DRIFT_CYCLE_LAPS = 3.0;

    /** 关掉圈间漂移（轨迹完全重合），主要用于对比调试 */
    public void setLapDriftMeters(double m) {
        this.lapDriftM = Math.max(0, m);
        invalidate();
    }

    /**
     * 指定累计距离处的横向漂移，单位米。
     *
     * 第 0 圈 0 米 → 第 0.75 圈 +0.8 米 → 第 1.5 圈 0 米
     * → 第 2.25 圈 -0.8 米 → 第 3 圈回到 0，如此往复。
     */
    private double driftAt(double dist) {
        if (lapDriftM <= 0 || total <= 1) return 0;
        double laps = dist / total;
        return lapDriftM * Math.sin(laps * 2.0 * Math.PI / DRIFT_CYCLE_LAPS);
    }

    /** 当前缩放下每像素代表多少米，用于把米换算成绘制偏移 */
    private double metersPerPixel() {
        return 156543.03392 * Math.cos(Math.toRadians(centerLat)) / Math.pow(2, zoom);
    }

    // ---------------- 方向传感器与地图旋转补偿 ----------------

    /**
     * 设备朝向（度，0=正北，顺时针）。由旋转矢量传感器算出。
     *
     * 单独存一份是因为它和 bearing 语义不同：
     *   bearing        是「行进方向」，来自轨迹切线，与手机怎么拿无关
     *   deviceHeading  是「手机朝向」，来自传感器，跟人转身有关
     * 地图旋转用后者，箭头指向用前者。
     */
    private float deviceHeading = 0f;
    /** 方向是否可信：传感器缺失或长时间无事件时为 false，此时退回固定北向上 */
    private boolean headingValid = false;
    /** 是否让地图跟着手机转（导航模式）。默认关，保持北向上更省电也更不容易晕 */
    private boolean rotateWithDevice = false;

    private SensorManager sensorMgr;
    private Sensor rotSensor;
    private final float[] rotMatrix = new float[9];
    private final float[] orientation = new float[3];
    private long lastHeadingAt = 0;
    /** 超过这个时长没有新数据，就认为方向不可用，避免地图僵在一个错误角度 */
    private static final long HEADING_STALE_MS = 3_000L;

    private final SensorEventListener headingListener = new SensorEventListener() {
        @Override public void onSensorChanged(SensorEvent e) {
            if (e.sensor.getType() != Sensor.TYPE_ROTATION_VECTOR) return;
            SensorManager.getRotationMatrixFromVector(rotMatrix, e.values);
            SensorManager.getOrientation(rotMatrix, orientation);
            float deg = (float) Math.toDegrees(orientation[0]);
            deg = (deg + 360f) % 360f;
            lastHeadingAt = android.os.SystemClock.elapsedRealtime();
            if (!headingValid) headingValid = true;
            // 值变化太小就不重绘，传感器 50Hz 全触发会把 CPU 烧穿
            if (Math.abs(deg - deviceHeading) < 1.0f) return;
            deviceHeading = deg;
            if (rotateWithDevice) postInvalidateOnAnimation();
        }
        @Override public void onAccuracyChanged(Sensor s, int acc) { }
    };

    private final LruCache<String, Bitmap> cache =
            new LruCache<String, Bitmap>(8 * 1024 * 1024) {
                @Override protected int sizeOf(String k, Bitmap b) {
                    return b.getByteCount();
                }
            };
    private final Set<String> loading = Collections.synchronizedSet(new HashSet<String>());
    private final ExecutorService pool = Executors.newFixedThreadPool(4);

    /** 切换卫星影像 / 标准路网 */
    public void setSatellite(boolean on) {
        if (this.satellite == on) return;
        this.satellite = on;
        this.tileUrls = on ? TILE_SAT : TILE_ROAD;

        // 换底图会换坐标系：跑步中按轨迹重算，全局视角保持校区中心
        if (focused) recenter();
        else showCampus();

        invalidate();
    }

    /**
     * 开关「地图跟随手机朝向」。
     *
     * 开启后整张底图绕视图中心反向旋转，让「手机指向」永远朝屏幕上方，
     * 这是步行导航的常见做法。箭头不用额外补偿——它画在同一块旋转过的
     * 画布上，会自然跟着一起转。
     */
    public void setRotateWithDevice(boolean on) {
        if (this.rotateWithDevice == on) return;
        this.rotateWithDevice = on;
        invalidate();
    }

    public boolean isRotateWithDevice() { return rotateWithDevice; }

    /** 当前设备朝向（度）。不可信时返回 0 */
    public float getDeviceHeading() { return headingValid ? deviceHeading : 0f; }

    private void startHeadingSensor() {
        if (sensorMgr != null) return;
        try {
            sensorMgr = (SensorManager) getContext().getSystemService(Context.SENSOR_SERVICE);
            if (sensorMgr == null) return;
            rotSensor = sensorMgr.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
            if (rotSensor == null) return;
            // SENSOR_DELAY_UI 约 15Hz，足够跟上转身，又比 GAME 省电
            sensorMgr.registerListener(headingListener, rotSensor, SensorManager.SENSOR_DELAY_UI);
        } catch (Throwable e) {
            Log.w("RouteMapView", "heading sensor unavailable: " + e.getMessage());
            sensorMgr = null;
        }
    }

    private void stopHeadingSensor() {
        try {
            if (sensorMgr != null) sensorMgr.unregisterListener(headingListener);
        } catch (Throwable ignored) { }
        sensorMgr = null;
        headingValid = false;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        startHeadingSensor();
    }

    @Override
    protected void onDetachedFromWindow() {
        stopHeadingSensor();
        super.onDetachedFromWindow();
    }

    /**
     * 长按地图切换「跟随朝向 / 固定北向上」。
     *
     * 没做成按钮是因为悬浮窗和主页各有一个本视图，
     * 布局里加控件要改两处 xml；长按是零成本且不会误触的入口。
     * 单击仍然交给外面的拖动/点击逻辑，这里只消费长按。
     */
    @Override
    public boolean onTouchEvent(android.view.MotionEvent ev) {
        if (ev.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
            downAt = android.os.SystemClock.elapsedRealtime();
        } else if (ev.getActionMasked() == android.view.MotionEvent.ACTION_UP) {
            long held = android.os.SystemClock.elapsedRealtime() - downAt;
            if (held > 600L) {
                setRotateWithDevice(!rotateWithDevice);
                try {
                    android.widget.Toast.makeText(getContext(),
                            rotateWithDevice ? "地图跟随朝向" : "地图固定北向上",
                            android.widget.Toast.LENGTH_SHORT).show();
                } catch (Throwable ignored) { }
                return true;
            }
        }
        return super.onTouchEvent(ev);
    }

    private long downAt = 0;

    /** 按当前坐标系的轨迹点重算中心与缩放级别 */
    private void recenter() {
        List<double[]> pts = activePoints();
        if (pts.size() < 2) return;

        double minLat = pts.get(0)[0], maxLat = minLat;
        double minLon = pts.get(0)[1], maxLon = minLon;
        for (double[] g : pts) {
            if (g[0] < minLat) minLat = g[0];
            if (g[0] > maxLat) maxLat = g[0];
            if (g[1] < minLon) minLon = g[1];
            if (g[1] > maxLon) maxLon = g[1];
        }
        centerLat = (minLat + maxLat) / 2.0;
        centerLon = (minLon + maxLon) / 2.0;
        zoom = pickZoom(minLat, maxLat, minLon, maxLon);

        // 层级上限已按图层区分，这里不再额外加级
    }

    /**
     * 全局视角：整个校区。
     * 未开始跑步时用这个，像高德未定位时的样子。
     */
    public void showCampus() {
        // 固定在电子围栏中心：跑道偏东南，用轨迹中心会让整个校区偏出画面
        centerLat = CAMPUS_LAT;
        centerLon = CAMPUS_LON;
        zoom = ZOOM_CAMPUS;
        focused = false;
        invalidate();
    }

    /**
     * 聚焦视角：按当前路线的包围盒定中心与缩放。
     * 点开始跑步时调用。
     */
    public void focusRoute() {
        List<double[]> pts = activePoints();
        if (pts.size() < 2) {
            showCampus();
            return;
        }

        double minLat = pts.get(0)[0], maxLat = minLat;
        double minLon = pts.get(0)[1], maxLon = minLon;
        for (double[] g : pts) {
            if (g[0] < minLat) minLat = g[0];
            if (g[0] > maxLat) maxLat = g[0];
            if (g[1] < minLon) minLon = g[1];
            if (g[1] > maxLon) maxLon = g[1];
        }
        centerLat = (minLat + maxLat) / 2.0;
        centerLon = (minLon + maxLon) / 2.0;
        zoom = ZOOM_FOCUS;
        focused = true;
        invalidate();
    }

    /** 当前是否处于聚焦（跑步中）视角 */
    public boolean isFocused() {
        return focused;
    }

    public boolean isSatellite() {
        return satellite;
    }

    public RouteMapView(Context c) { super(c); init(); }
    public RouteMapView(Context c, AttributeSet a) { super(c, a); init(); }
    public RouteMapView(Context c, AttributeSet a, int s) { super(c, a, s); init(); }

    private void init() {
        pTrack.setStyle(Paint.Style.STROKE);
        pTrack.setStrokeWidth(dp(2));
        pTrack.setColor(0xAA3B82F6);

        pDone.setStyle(Paint.Style.STROKE);
        pDone.setStrokeWidth(dp(3));
        pDone.setColor(0xFF22D3A6);

        pDot.setStyle(Paint.Style.FILL);
        pDot.setColor(0xFFFFFFFF);

        pText.setColor(0xFF333333);
        pText.setTextSize(dp(10));

        pEmpty.setColor(0xFFE8EAED);
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    /** points 是 WGS-84；内部转 GCJ-02 后绘制 */
    public void setTrack(List<TrackCore.Point> points, List<Double> cumulative) {
        wgs.clear();
        gcj.clear();
        cum.clear();
        if (points != null) {
            for (TrackCore.Point p : points) {
                wgs.add(new double[]{p.lat, p.lon});
                gcj.add(CoordShift.wgs2gcj(p.lat, p.lon));
            }
            if (cumulative != null) cum.addAll(cumulative);
        }
        ready = false;
        total = cum.isEmpty() ? 0 : cum.get(cum.size() - 1);
        List<double[]> pts = activePoints();
        if (pts.size() > 1) {
            double minLat = pts.get(0)[0], maxLat = minLat, minLon = pts.get(0)[1], maxLon = minLon;
            for (double[] g : pts) {
                if (g[0] < minLat) minLat = g[0];
                if (g[0] > maxLat) maxLat = g[0];
                if (g[1] < minLon) minLon = g[1];
                if (g[1] > maxLon) maxLon = g[1];
            }
            centerLat = (minLat + maxLat) / 2.0;
            centerLon = (minLon + maxLon) / 2.0;
            zoom = pickZoom(minLat, maxLat, minLon, maxLon);
            
            ready = true;
        }
        progress = 0;

        // 刚加载轨迹时停在全局视角；点「开始」才聚焦到路线
        if (!focused) {
            showCampus();
        }
        invalidate();
    }

    /**
     * 当前图层该用的坐标：
     *   卫星图是 Esri 的 WGS-84 影像 → 用原始坐标
     *   标准图是高德 GCJ-02 偏转瓦片 → 用转换后坐标
     */
    private List<double[]> activePoints() {
        return satellite ? wgs : gcj;
    }

    /**
     * 视口层级：固定按 320dp 参考框计算，不依赖实际 View 尺寸。
     * 这样主界面地图和悬浮窗地图会选到同一个 zoom，画面范围一致。
     */
    private int maxZoom() {
        return satellite ? MAX_ZOOM_SAT : MAX_ZOOM_ROAD;
    }

    private int pickZoom(double minLat, double maxLat, double minLon, double maxLon) {
        // 用 View 的真实短边作参考；还没测量过就退回 320dp 估算
        double side = Math.min(getWidth(), getHeight());
        double ref = side > 60 ? side : 320.0 * getResources().getDisplayMetrics().density;
        // 0.82：四周留一点边距，同时让轨迹尽量撑满
        double pad = 0.82;
        for (int z = maxZoom(); z >= MIN_ZOOM; z--) {
            double scale = TILE * Math.pow(2, z);
            double dx = Math.abs(maxLon - minLon) / 360.0 * scale;
            double dy = Math.abs(latToY(maxLat, z) - latToY(minLat, z));
            if (dx <= ref * pad && dy <= ref * pad) return z;
        }
        return MIN_ZOOM;
    }

    public void setProgress(double meters) {
        progress = meters;
        invalidate();
    }

    public void setProgress(double meters, double bearingDeg) {
        progress = meters;
        bearing = bearingDeg;
        invalidate();
    }

    public void setFollow(double lat, double lon, boolean follow) {
        if (!follow) return;
        double[] g = CoordShift.wgs2gcj(lat, lon);
        centerLat = g[0];
        centerLon = g[1];
        invalidate();
    }

    // ---------------- 瓦片数学 ----------------

    private static double lonToX(double lon, int z) {
        return (lon + 180.0) / 360.0 * TILE * Math.pow(2, z);
    }

    private static double latToY(double lat, int z) {
        double r = Math.toRadians(lat);
        double y = Math.log(Math.tan(r) + 1.0 / Math.cos(r));
        return (1 - y / Math.PI) / 2.0 * TILE * Math.pow(2, z);
    }

    private static double xToLon(double x, int z) {
        return x / (TILE * Math.pow(2, z)) * 360.0 - 180.0;
    }

    private static double yToLat(double y, int z) {
        double n = Math.PI - 2.0 * Math.PI * y / (TILE * Math.pow(2, z));
        return Math.toDegrees(Math.atan(0.5 * (Math.exp(n) - Math.exp(-n))));
    }

    // ---------------- 绘制 ----------------

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && h > 0) {
            // 只有跑步中才按轨迹重算；全局视角保持校区视野
            if (focused) recenter();
            else showCampus();
            invalidate();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        canvas.drawColor(0xFFE8EAED);

        if (!ready) {
            canvas.drawText("No track", dp(8), dp(16), pText);
            return;
        }

        /*
         * 地图跟随手机朝向：整块画布绕中心反向旋转 -deviceHeading，
         * 效果就是「手机指向」固定朝屏幕上方。
         *
         * 三个细节：
         * 1) 旋转中心取视图中心，和下面的 centerLat/centerLon 对齐；
         * 2) 旋转后可视区域变成外接圆，瓦片范围必须按对角线扩，
         *    否则四个角会露底色；
         * 3) 箭头和轨迹都在同一块画布上，会一起转，不需要单独补偿。
         *    这是相对「固定北向上」模式唯一的行为差异。
         */
        boolean rotating = rotateWithDevice && headingValid
                && (android.os.SystemClock.elapsedRealtime() - lastHeadingAt) < HEADING_STALE_MS;
        if (rotating) {
            canvas.save();
            canvas.rotate(-deviceHeading, w / 2f, h / 2f);
        }

        double cx = lonToX(centerLon, zoom);
        double cy = latToY(centerLat, zoom);
        double halfW = w / 2.0;
        double halfH = h / 2.0;
        if (rotating) {
            double diag = Math.hypot(w, h) / 2.0;
            halfW = diag;
            halfH = diag;
        }
        double left = cx - halfW;
        double top = cy - halfH;

        int tx0 = (int) Math.floor(left / TILE);
        int ty0 = (int) Math.floor(top / TILE);
        int tx1 = (int) Math.floor((left + halfW * 2) / TILE);
        int ty1 = (int) Math.floor((top + halfH * 2) / TILE);
        int max = (int) Math.pow(2, zoom);

        // 1) 底图瓦片
        for (int tx = tx0; tx <= tx1; tx++) {
            for (int ty = ty0; ty <= ty1; ty++) {
                if (ty < 0 || ty >= max) continue;
                int wx = ((tx % max) + max) % max;
                float dx = (float) (tx * TILE - left);
                float dy = (float) (ty * TILE - top);
                String key = (satellite ? "S" : "R") + zoom + "/" + wx + "/" + ty;
                Bitmap bmp = cache.get(key);
                if (bmp != null) {
                    canvas.drawBitmap(bmp, dx, dy, null);
                } else {
                    // 父级回退：用上一级瓦片的对应四分之一放大顶上，
                    // 缩放时不会出现大片空白，也不用每帧都塞请求
                    int pz = zoom - 1;
                    Bitmap parent = pz >= MIN_ZOOM
                            ? cache.get((satellite ? "S" : "R") + pz + "/" + (wx / 2) + "/" + (ty / 2))
                            : null;

                    if (parent != null) {
                        int qx = (wx % 2) * 128;
                        int qy = (ty % 2) * 128;
                        srcRect.set(qx, qy, qx + 128, qy + 128);
                        dstRect.set(dx, dy, dx + TILE, dy + TILE);
                        canvas.drawBitmap(parent, srcRect, dstRect, pTileSmooth);
                    } else {
                        canvas.drawRect(dx, dy, dx + TILE, dy + TILE, pEmpty);
                    }
                    requestTile(key, wx, ty, zoom);
                }
            }
        }

        // 2) 轨迹
        Path all = new Path();
        Path done = new Path();
        boolean first = true;
        List<double[]> pts = activePoints();
        /*
         * 圈间漂移按「垂直于行进方向」施加，不是简单的东向平移。
         * 跑道上行进方向每秒都在变，如果统一往东挪，第一圈会被拉开、
         * 第二圈会被压扁，看着比不漂移还假。取法线方向才是真的"跑歪了一点"。
         */
        double pxPerMeter = 1.0 / metersPerPixel();
        for (int i = 0; i < pts.size(); i++) {
            double[] g = pts.get(i);
            float x = (float) (lonToX(g[1], zoom) - left);
            float y = (float) (latToY(g[0], zoom) - top);
            double d = i < cum.size() ? cum.get(i) : 0;
            double drift = driftAt(d);
            if (drift != 0 && pts.size() > 2) {
                // 用前后点估切线，再把漂移量投到法线上
                int ip = (i > 0) ? i - 1 : pts.size() - 1;
                int in = (i + 1 < pts.size()) ? i + 1 : 0;
                double ax = lonToX(pts.get(ip)[1], zoom) - left;
                double ay = latToY(pts.get(ip)[0], zoom) - top;
                double bx = lonToX(pts.get(in)[1], zoom) - left;
                double by = latToY(pts.get(in)[0], zoom) - top;
                double tx = bx - ax, ty = by - ay;
                double len = Math.hypot(tx, ty);
                if (len > 1e-6) {
                    // 法线 = 切线逆时针转 90°
                    float nx = (float) (-ty / len);
                    float ny = (float) (tx / len);
                    float off = (float) (drift * pxPerMeter);
                    x += nx * off;
                    y += ny * off;
                }
            }
            if (first) { all.moveTo(x, y); done.moveTo(x, y); first = false; }
            else all.lineTo(x, y);
            if (d <= progress) done.lineTo(x, y);
        }
        canvas.drawPath(all, pTrack);
        if (progress > 0) canvas.drawPath(done, pDone);

        // 3) 当前位置：只画 3D 方向箭头（不再叠加圆点，避免互相遮挡）
        double[] cur = pointAt(progress);
        if (cur != null) {
            float x = (float) (lonToX(cur[1], zoom) - left);
            float y = (float) (latToY(cur[0], zoom) - top);
            // 箭头位置也得跟着漂移，否则线在一处、箭头在另一处，一眼穿帮
            double driftNow = driftAt(progress);
            if (driftNow != 0) {
                double rad = Math.toRadians(bearing + 90.0);   // 行进方向的法线
                float off = (float) (driftNow * pxPerMeter);
                x += (float) (Math.cos(rad) * off);
                y -= (float) (Math.sin(rad) * off);
            }

            if (arrowBmp == null) {
                Bitmap src = BitmapFactory.decodeResource(getResources(), R.drawable.nav_arrow);
                int sz = (int) dp(17);
                arrowBmp = Bitmap.createScaledBitmap(src, sz, sz, true);
            }
            Matrix mx = new Matrix();
            mx.postRotate((float) bearing, arrowBmp.getWidth() / 2f, arrowBmp.getHeight() / 2f);
            mx.postTranslate(x - arrowBmp.getWidth() / 2f, y - arrowBmp.getHeight() / 2f);
            canvas.drawBitmap(arrowBmp, mx, null);
        }

        if (rotating) canvas.restore();
    }

    private double[] pointAt(double dist) {
        List<double[]> pts = activePoints();
        if (pts.size() < 2 || total <= 0) return null;
        double d = dist % total;
        if (d < 0) d = 0;
        for (int i = 1; i < cum.size() && i < pts.size(); i++) {
            if (cum.get(i) >= d) {
                double seg = cum.get(i) - cum.get(i - 1);
                double k = seg > 0 ? (d - cum.get(i - 1)) / seg : 0;
                double[] a = pts.get(i - 1), b = pts.get(i);
                return new double[]{a[0] + k * (b[0] - a[0]), a[1] + k * (b[1] - a[1])};
            }
        }
        // 闭合段没被上面的循环覆盖：cum 的长度比 pts 多一格，
        // cum[最后] 记的是「末点闭回起点」之后的总长，但 pts 里没有对应的点。
        // 不单独处理的话，每圈末尾箭头会卡在最后一点，越过 total 后再跳回起点。
        if (pts.size() < cum.size()) {
            double segStart = cum.get(pts.size() - 1);
            double segEnd = cum.get(pts.size());
            double seg = segEnd - segStart;
            if (seg > 1e-6 && d >= segStart) {
                double k = (d - segStart) / seg;
                if (k < 0) k = 0;
                if (k > 1) k = 1;
                double[] a = pts.get(pts.size() - 1);
                double[] b = pts.get(0);
                return new double[]{a[0] + k * (b[0] - a[0]), a[1] + k * (b[1] - a[1])};
            }
        }
        return pts.get(pts.size() - 1);
    }

    private void requestTile(final String key, final int x, final int y, final int z) {
        if (loading.contains(key)) return;
        Long until = failUntil.get(key);
        if (until != null) {
            if (System.currentTimeMillis() < until) return;   // 冷却中，先显示灰块
            failUntil.remove(key);
        }
        loading.add(key);
        pool.execute(new Runnable() {
            @Override public void run() {
                Bitmap bmp = null;
                for (String tpl : tileUrls) {
                    try {
                        // 统一用占位符替换，各源可以自己决定 z/x/y 的顺序
                        String url = tpl
                                .replace("{z}", String.valueOf(z))
                                .replace("{x}", String.valueOf(x))
                                .replace("{y}", String.valueOf(y));

                        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
                        conn.setConnectTimeout(6000);
                        conn.setReadTimeout(8000);
                        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) Runfast/2.6");
                        conn.setRequestProperty("Accept", "image/*,*/*");
                        if (conn.getResponseCode() == 200) {
                            InputStream in = conn.getInputStream();
                            Bitmap raw = BitmapFactory.decodeStream(in);
                            in.close();
                            // 太小的多半是占位图/错误页，丢掉换下一个源
                            if (raw != null && raw.getWidth() >= 200) bmp = raw;
                        }
                        conn.disconnect();
                        if (bmp != null) break;
                    } catch (Throwable ignored) {
                        // 换下一个源
                    }
                }
                if (bmp != null) {
                    cache.put(key, bmp);
                    failUntil.remove(key);
                    loading.remove(key);
                    // 只有真的拿到图才重绘：失败重绘会立刻再次发起请求，
                    // 一格失败就足以把整屏拖进无限重绘。
                    postInvalidate();
                } else {
                    loading.remove(key);
                    long now = System.currentTimeMillis();
                    failUntil.put(key, now + FAIL_COOLDOWN_MS);
                    // 冷却表只增不删会一直涨下去（每换一次缩放层级就多一批 key）。
                    // 超过阈值时清掉已过期的，正常情况下能回收绝大部分。
                    if (failUntil.size() > 400) {
                        java.util.Iterator<java.util.Map.Entry<String, Long>> it =
                                failUntil.entrySet().iterator();
                        while (it.hasNext()) {
                            if (it.next().getValue() < now) it.remove();
                        }
                    }
                }
            }
        });
    }
}
