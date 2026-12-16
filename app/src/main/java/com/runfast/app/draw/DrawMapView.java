package com.runfast.app.draw;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.util.Log;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import com.runfast.app.CoordShift;
import com.runfast.app.ui.TileLoader;

import java.util.ArrayList;
import java.util.List;

/**
 * 绘制用地图。
 *
 * 和展示型的 RouteMapView 分开写，因为职责完全不同：
 *   - 这里要处理点击加点、双指缩放、拖动平移
 *   - 展示型只需要按数据画出来
 *
 * 坐标：内部统一用 WGS-84 存点（raw），同时缓一份 GCJ-02（gcj）。
 * 卫星图（Esri，WGS-84 瓦片）用 raw 画；标准图（高德，GCJ-02 瓦片）用 gcj 画。
 * 点击加点时也要按当前图层判断屏幕坐标属于哪个坐标系——卫星图上屏幕坐标就是
 * WGS-84，不能再做 gcj2wgs，否则存下来的点会整体偏 500 米。
 *
 * 缩放采用浮点层级：zoom 可以是 17.36 这种小数，瓦片按 floor(zoom) 取
 * （瓦片源最高 18 级），超出部分放大绘制。上限 20 级约 0.14 m/px，
 * 放大到 1 米可见 7 像素，画操场这种几十米的闭合线足够精确。
 */
public class DrawMapView extends View {

    private static final String TAG = "DrawMapView";

    /** 一个点（WGS-84） */
    public static class Pt {
        public final double lat;
        public final double lon;

        public Pt(double lat, double lon) {
            this.lat = lat;
            this.lon = lon;
        }
    }

    /** 加点回调 */
    public interface OnPointListener {
        void onPointsChanged(int count, double meters);
    }

    /** 缩放/比例尺变化回调，供外部显示当前精度 */
    public interface OnViewListener {
        void onViewChanged(float zoom, double metersPerPixel);
    }

    private static final int TILE = 256;

    /** 最小层级：再小整条路线就挤成一团 */
    private static final float MIN_ZOOM = 13f;
    /** 最大层级：20 级约 0.14 m/px，1 米约 7 像素 */
    private static final float MAX_ZOOM = 20f;
    /** 瓦片源最高级别，超过就放大绘制 */
    private static final int MAX_TILE_Z = 18;

    private final TileLoader tiles =
            new TileLoader(getContext().getCacheDir());

    private final Paint pLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pDot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pDotEdge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pEmpty = new Paint();
    private final Paint pScaleBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pScaleLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pScaleText = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final List<Pt> raw = new ArrayList<>();      // WGS-84 原始点
    private final List<double[]> gcj = new ArrayList<>(); // 转 GCJ-02 后

    private double centerLat = 23.1781;
    private double centerLon = 108.2800;
    private float zoom = 17f;

    private boolean satellite = true;
    private boolean drawMode = true;

    /** 双指缩放进行中 */
    private boolean scaling = false;
    /** 缩放期间锁定的瓦片层级：避免 renderZ() 跨级跳变造成画面闪跳 */
    private int scalingLockZ = -1;

    private final Rect srcRect = new Rect();
    private final RectF dstRect = new RectF();
    private final Paint pTile = new Paint(Paint.FILTER_BITMAP_FLAG);

    private GestureDetector gesture;
    private ScaleGestureDetector scaleGesture;

    private OnPointListener listener;
    private OnViewListener viewListener;

    /** 轨迹 Path 缓存：瓦片逐张到位会频繁 invalidate，避免每帧重建 */
    private Path cachedPath;
    private float cacheZoom;
    private double cacheLat, cacheLon;
    private int cacheCount = -1;

    public DrawMapView(Context c) { super(c); init(); }
    public DrawMapView(Context c, AttributeSet a) { super(c, a); init(); }
    public DrawMapView(Context c, AttributeSet a, int s) { super(c, a, s); init(); }

    private void init() {
        pLine.setColor(0xFF3B82F6);
        pLine.setStyle(Paint.Style.STROKE);
        pLine.setStrokeWidth(6f);
        pLine.setStrokeCap(Paint.Cap.ROUND);
        pLine.setStrokeJoin(Paint.Join.ROUND);

        pDot.setColor(0xFF3B82F6);
        pDot.setStyle(Paint.Style.FILL);

        pDotEdge.setColor(0xFFFFFFFF);
        pDotEdge.setStyle(Paint.Style.STROKE);
        pDotEdge.setStrokeWidth(3f);

        pEmpty.setColor(0xFFE8EAED);

        pScaleBg.setStyle(Paint.Style.FILL);
        pScaleBg.setColor(0xB3FFFFFF);

        pScaleLine.setStyle(Paint.Style.STROKE);
        pScaleLine.setStrokeWidth(dp(2));
        pScaleLine.setColor(0xFF1F2937);
        pScaleLine.setStrokeCap(Paint.Cap.ROUND);

        pScaleText.setColor(0xFF1F2937);
        pScaleText.setTextSize(dp(10));
        pScaleText.setAntiAlias(true);

        tiles.addListener(this::postInvalidate);

        gesture = new GestureDetector(getContext(), new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onSingleTapUp(MotionEvent e) {
                if (!drawMode) return false;
                addPointAt(e.getX(), e.getY());
                return true;
            }

            @Override
            public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
                // 双指缩放时不平移
                if (e2.getPointerCount() > 1) return false;
                float s = scale();
                int rz = renderZ();
                double cx = lonToX(centerLon, rz) + dx / s;
                double cy = latToY(centerLat, rz) + dy / s;
                centerLon = xToLon(cx, rz);
                centerLat = yToLat(cy, rz);
                postInvalidate();
                return true;
            }
        });

        scaleGesture = new ScaleGestureDetector(getContext(),
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScaleBegin(ScaleGestureDetector d) {
                        scaling = true;
                        // 锁定起始层级：缩放全程用同一级瓦片平滑缩放，
                        // 不在跨级瞬间换成一整屏未加载的新瓦片（那是闪烁来源）
                        scalingLockZ = renderZ();
                        return true;
                    }

                    @Override
                    public void onScaleEnd(ScaleGestureDetector d) {
                        scaling = false;
                        scalingLockZ = -1;
                        // 缩放结束，补一次重绘让新级别的瓦片开始加载
                        postInvalidate();
                    }

                    @Override
                    public boolean onScale(ScaleGestureDetector d) {
                        // 连续缩放：每帧的增量直接叠加到浮点 zoom 上，
                        // 不再攒 1.35 倍才跳一档，手指跟手不顿挫
                        float target = zoom + (float) Math.log(d.getScaleFactor()) / (float) Math.log(2);
                        applyZoom(target, d.getFocusX(), d.getFocusY());
                        return true;
                    }
                });
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    // ---------------- 对外 API ----------------

    public void setOnPointListener(OnPointListener l) {
        this.listener = l;
    }

    public void setOnViewListener(OnViewListener l) {
        this.viewListener = l;
        notifyViewChanged();
    }

    public void setDrawMode(boolean on) {
        drawMode = on;
    }

    public void setSatellite(boolean on) {
        if (satellite == on) return;
        // 切图层时中心点所在坐标系也变了：先统一换成 WGS-84，再按新图层放回去。
        double[] wgsC = satellite
                ? new double[]{centerLat, centerLon}
                : CoordShift.gcj2wgs(centerLat, centerLon);
        satellite = on;
        double[] c = satellite
                ? wgsC
                : CoordShift.wgs2gcj(wgsC[0], wgsC[1]);
        centerLat = c[0];
        centerLon = c[1];
        tiles.clear();
        invalidatePath();
        postInvalidate();
    }

    public boolean isSatellite() {
        return satellite;
    }

    public List<Pt> getPoints() {
        return new ArrayList<>(raw);
    }

    public float getZoom() {
        return zoom;
    }

    /**
     * 整条替换点集。自动矫正后回填用。
     * 同时重建 GCJ-02 缓存，否则显示会和真实坐标差几百米。
     */
    public void setPoints(List<Pt> pts) {
        raw.clear();
        gcj.clear();
        if (pts != null) {
            for (Pt p : pts) {
                raw.add(new Pt(p.lat, p.lon));
                gcj.add(CoordShift.wgs2gcj(p.lat, p.lon));
            }
        }
        invalidatePath();
        notifyChanged();
        postInvalidate();
    }

    public void clearPoints() {
        raw.clear();
        gcj.clear();
        invalidatePath();
        notifyChanged();
        postInvalidate();
    }

    public void undoLast() {
        if (!raw.isEmpty()) {
            raw.remove(raw.size() - 1);
            if (!gcj.isEmpty()) gcj.remove(gcj.size() - 1);
            invalidatePath();
            notifyChanged();
            postInvalidate();
        }
    }

    /** 从屏幕坐标反算经纬度并加点 */
    private void addPointAt(float sx, float sy) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;

        int rz = renderZ();
        float s = scale();
        double cx = lonToX(centerLon, rz);
        double cy = latToY(centerLat, rz);
        double left = cx - (w / 2.0) / s;
        double top = cy - (h / 2.0) / s;

        double gx = left + sx / s;
        double gy = top + sy / s;

        double lon = xToLon(gx, rz);
        double lat = yToLat(gy, rz);

        if (satellite) {
            // 卫星图是 Esri 的 WGS-84 影像，屏幕坐标就是 WGS-84，直接存
            raw.add(new Pt(lat, lon));
            gcj.add(CoordShift.wgs2gcj(lat, lon));
        } else {
            // 标准图是高德的 GCJ-02 瓦片，屏幕坐标是 GCJ-02，存回 WGS-84
            double[] wgs = CoordShift.gcj2wgs(lat, lon);
            raw.add(new Pt(wgs[0], wgs[1]));
            gcj.add(new double[]{lat, lon});
        }
        invalidatePath();
        notifyChanged();
        postInvalidate();
    }

    private void notifyChanged() {
        if (listener != null) {
            listener.onPointsChanged(raw.size(), totalMeters());
        }
    }

    private void notifyViewChanged() {
        if (viewListener != null) {
            viewListener.onViewChanged(zoom, metersPerPixel());
        }
    }

    /** 折线总长（米） */
    public double totalMeters() {
        double sum = 0;
        for (int i = 1; i < raw.size(); i++) {
            sum += dist(raw.get(i - 1), raw.get(i));
        }
        return sum;
    }

    private static double dist(Pt a, Pt b) {
        double R = 6371000.0;
        double dLat = Math.toRadians(b.lat - a.lat);
        double dLon = Math.toRadians(b.lon - a.lon);
        double h = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(a.lat)) * Math.cos(Math.toRadians(b.lat))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return R * 2 * Math.atan2(Math.sqrt(h), Math.sqrt(1 - h));
    }

    /** 把视野移到某个点（搜索定位用） */
    public void focusOn(double wgsLat, double wgsLon, int zoomLevel) {
        if (satellite) {
            centerLat = wgsLat;
            centerLon = wgsLon;
        } else {
            double[] g = CoordShift.wgs2gcj(wgsLat, wgsLon);
            centerLat = g[0];
            centerLon = g[1];
        }
        zoom = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, zoomLevel));
        notifyViewChanged();
        postInvalidate();
    }

    // ---------------- 缩放核心 ----------------

    /** 渲染用的瓦片层级，不超过瓦片源上限 */
    private int renderZ() {
        return Math.min((int) Math.floor(zoom), MAX_TILE_Z);
    }

    /** 实际绘制层级：缩放期间用锁定的层级，避免跨级瞬间整屏换瓦片 */
    private int drawZ() {
        return scalingLockZ >= 0 ? scalingLockZ : renderZ();
    }

    /** zoom 相对绘制层级的放大倍数 */
    private float scale() {
        return (float) Math.pow(2, zoom - drawZ());
    }

    /** 当前每像素代表多少米 */
    public double metersPerPixel() {
        return 156543.03392 * Math.cos(Math.toRadians(centerLat)) / Math.pow(2, zoom);
    }

    /** 以屏幕点 (fx, fy) 为不动点改缩放 */
    private void applyZoom(float target, float fx, float fy) {
        target = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, target));
        if (Math.abs(target - zoom) < 0.0005f) return;

        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) {
            zoom = target;
            notifyViewChanged();
            postInvalidate();
            return;
        }

        int rz0 = drawZ();
        float s0 = scale();
        double cx0 = lonToX(centerLon, rz0);
        double cy0 = latToY(centerLat, rz0);
        double wx = cx0 + (fx - w / 2.0) / s0;
        double wy = cy0 + (fy - h / 2.0) / s0;
        double lonF = xToLon(wx, rz0);
        double latF = yToLat(wy, rz0);

        zoom = target;

        int rz1 = drawZ();
        float s1 = scale();
        double cx1 = lonToX(lonF, rz1) - (fx - w / 2.0) / s1;
        double cy1 = latToY(latF, rz1) - (fy - h / 2.0) / s1;
        centerLon = xToLon(cx1, rz1);
        centerLat = yToLat(cy1, rz1);

        notifyViewChanged();
        postInvalidate();
    }

    private void invalidatePath() {
        cachedPath = null;
        cacheCount = -1;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        boolean handled = scaleGesture.onTouchEvent(e);

        // 缩放进行中就不把事件给 GestureDetector 了，
        // 否则它的 onScroll 会和缩放抢，导致"双指缩放没反应"
        if (!scaleGesture.isInProgress() && e.getPointerCount() == 1) {
            handled |= gesture.onTouchEvent(e);
        }
        return handled || true;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;

        canvas.drawColor(0xFFE8EAED);

        int rz = drawZ();
        float s = scale();
        double cx = lonToX(centerLon, rz);
        double cy = latToY(centerLat, rz);
        double left = cx - (w / 2.0) / s;
        double top = cy - (h / 2.0) / s;
        float tilePx = TILE * s;

        int tx0 = (int) Math.floor(left / TILE);
        int ty0 = (int) Math.floor(top / TILE);
        int tx1 = (int) Math.floor((left + w / s) / TILE);
        int ty1 = (int) Math.floor((top + h / s) / TILE);
        int max = (int) Math.pow(2, rz);

        for (int tx = tx0; tx <= tx1; tx++) {
            for (int ty = ty0; ty <= ty1; ty++) {
                if (ty < 0 || ty >= max) continue;
                int wx = ((tx % max) + max) % max;
                float dx = (float) ((tx * TILE - left) * s);
                float dy = (float) ((ty * TILE - top) * s);

                // 缩放期间用锁定层级取瓦片：跨级不会换整屏瓦片，
                // 请求量仍受控，可以正常补瓦片，避免灰块闪现
                android.graphics.Bitmap bmp = tiles.peek(satellite, rz, wx, ty);
                if (bmp == null) {
                    bmp = tiles.get(satellite, rz, wx, ty);
                }

                if (bmp != null) {
                    dstRect.set(dx, dy, dx + tilePx, dy + tilePx);
                    canvas.drawBitmap(bmp, null, dstRect, pTile);
                } else {
                    // 父级回退：逐级往上找已缓存的瓦片，取其对应 1/2^n 放大顶上。
                    // 回退到有瓦片为止，避免每次跨级先闪一屏灰块
                    android.graphics.Bitmap parent = null;
                    int div = 2, sub = 128;
                    for (int back = 1; back <= 3 && rz - back >= 0; back++) {
                        parent = tiles.peek(satellite, rz - back, wx / div, ty / div);
                        if (parent != null) break;
                        div *= 2;
                        sub /= 2;
                    }
                    if (parent != null) {
                        int qx = (wx % div) * sub;
                        int qy = (ty % div) * sub;
                        srcRect.set(qx, qy, qx + sub, qy + sub);
                        dstRect.set(dx, dy, dx + tilePx, dy + tilePx);
                        canvas.drawBitmap(parent, srcRect, dstRect, pTile);
                    } else {
                        canvas.drawRect(dx, dy, dx + tilePx, dy + tilePx, pEmpty);
                        tiles.get(satellite, rz, wx, ty);
                    }
                }
            }
        }

        // 线宽随屏幕密度缩放，并随放大逐渐加粗（原来放大反而收细，画路线时太细看不清）
        float k = (float) Math.pow(1.15, zoom - 17f);
        float strokeW = dp(Math.max(3.2f, Math.min(9f, 4.6f * k)));
        pLine.setStrokeWidth(strokeW);
        float dotR = dp(Math.max(3f, Math.min(11f, 5f * k)));

        // 画已选点连线（带缓存）
        if (displayCount() >= 2) {
            Path path = buildPath(left, top, s);
            canvas.drawPath(path, pLine);
        }

        // 画点：首尾加大，中间按缩放收小；点数过多时抽稀避免糊成一片
        int n = displayCount();
        int step = n > 60 ? Math.max(1, n / 40) : 1;
        for (int i = 0; i < n; i++) {
            boolean isEnd = (i == 0 || i == n - 1);
            if (!isEnd && step > 1 && i % step != 0) continue;
            double[] g = displayPoint(i);
            float x = (float) ((lonToX(g[1], rz) - left) * s);
            float y = (float) ((latToY(g[0], rz) - top) * s);
            float r = isEnd ? Math.max(dotR * 1.6f, dp(7f)) : dotR;
            pDotEdge.setStrokeWidth(Math.max(1.5f, strokeW * 0.5f));
            canvas.drawCircle(x, y, r, pDot);
            canvas.drawCircle(x, y, r, pDotEdge);
        }

        drawScaleBar(canvas, w, h);
    }

    /**
     * 当前图层实际要画的坐标。
     * 卫星图（Esri）是 WGS-84 → raw；标准图（高德）是 GCJ-02 → gcj。
     * 以前不管哪层都画 gcj，切到卫星图时整条线会偏约 500 米。
     */
    private int displayCount() {
        return satellite ? raw.size() : gcj.size();
    }

    private double[] displayPoint(int i) {
        if (satellite) {
            Pt p = raw.get(i);
            return new double[]{p.lat, p.lon};
        }
        return gcj.get(i);
    }

    /** 轨迹 Path 缓存：只在点集或视野变化时重建 */
    private Path buildPath(double left, double top, float s) {
        if (cachedPath != null && cacheZoom == zoom
                && cacheLat == centerLat && cacheLon == centerLon
                && cacheCount == displayCount()) {
            return cachedPath;
        }
        int rz = drawZ();
        Path path = new Path();
        int n = displayCount();
        for (int i = 0; i < n; i++) {
            double[] g = displayPoint(i);
            float x = (float) ((lonToX(g[1], rz) - left) * s);
            float y = (float) ((latToY(g[0], rz) - top) * s);
            if (i == 0) path.moveTo(x, y);
            else path.lineTo(x, y);
        }
        cachedPath = path;
        cacheZoom = zoom;
        cacheLat = centerLat;
        cacheLon = centerLon;
        cacheCount = n;
        return path;
    }

    /** 左下角比例尺，取 1/2/5×10ⁿ 刻度 */
    private void drawScaleBar(Canvas c, int w, int h) {
        double mpp = metersPerPixel();
        if (mpp <= 0) return;

        double nice = niceNumber(mpp * dp(96));
        float barPx = (float) (nice / mpp);
        if (barPx < dp(28)) return;

        float left = dp(12);
        float bottom = h - dp(12);
        float top = bottom - dp(18);

        RectF bg = new RectF(left - dp(5), top - dp(3), left + barPx + dp(7), bottom + dp(5));
        c.drawRoundRect(bg, dp(4), dp(4), pScaleBg);

        c.drawLine(left, bottom, left + barPx, bottom, pScaleLine);
        c.drawLine(left, bottom, left, bottom - dp(4), pScaleLine);
        c.drawLine(left + barPx, bottom, left + barPx, bottom - dp(4), pScaleLine);

        String label = nice >= 1000
                ? String.format("%.0f km", nice / 1000.0)
                : String.format("%.0f m", nice);
        c.drawText(label, left, top + dp(8), pScaleText);

        // 右上角显示当前精度，放大到 19 级以上标出来是超采样
        String z = String.format("z%.1f · %.2f m/px", zoom, mpp);
        float tw = pScaleText.measureText(z);
        RectF zb = new RectF(w - tw - dp(18), dp(8), w - dp(8), dp(8) + dp(18));
        c.drawRoundRect(zb, dp(4), dp(4), pScaleBg);
        c.drawText(z, w - tw - dp(13), dp(8) + dp(13), pScaleText);
    }

    private static double niceNumber(double v) {
        if (v <= 0) return 1;
        double exp = Math.floor(Math.log10(v));
        double base = Math.pow(10, exp);
        double n = v / base;
        double nice;
        if (n < 1.5) nice = 1;
        else if (n < 3.5) nice = 2;
        else if (n < 7.5) nice = 5;
        else nice = 10;
        return nice * base;
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        tiles.shutdown();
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
}
