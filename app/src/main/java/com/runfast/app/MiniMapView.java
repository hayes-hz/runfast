package com.runfast.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * 实时轨迹图：纯 Canvas 绘制，不依赖任何地图 SDK / Key，离线可用。
 * 灰色 = 整 routes，青色 = 已跑部分，红点 = 起点，白点 = 当前位置。
 */
public class MiniMapView extends View {

    private final List<TrackCore.Point> pts = new ArrayList<TrackCore.Point>();
    private final List<Double> cum = new ArrayList<Double>();
    private double progress = 0;
    private double total = 0;

    private final Paint pBg = new Paint();
    private final Paint pTrack = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pDone = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pDot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pStart = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pGrid = new Paint(Paint.ANTI_ALIAS_FLAG);

    private double minLat, maxLat, minLon, maxLon;
    private boolean valid = false;

    public MiniMapView(Context c) {
        super(c);
        init();
    }

    public MiniMapView(Context c, AttributeSet a) {
        super(c, a);
        init();
    }

    public MiniMapView(Context c, AttributeSet a, int defStyle) {
        super(c, a, defStyle);
        init();
    }

    private void init() {
        pBg.setColor(0xFF0B0F14);
        pGrid.setColor(0x1AFFFFFF);
        pGrid.setStrokeWidth(dp(1));

        pTrack.setStyle(Paint.Style.STROKE);
        pTrack.setStrokeWidth(dp(2));
        pTrack.setColor(0x66A9B4C2);
        pTrack.setStrokeCap(Paint.Cap.ROUND);

        pDone.setStyle(Paint.Style.STROKE);
        pDone.setStrokeWidth(dp(3.5f));
        pDone.setColor(0xFF22D3A6);
        pDone.setStrokeCap(Paint.Cap.ROUND);

        pDot.setStyle(Paint.Style.FILL);
        pDot.setColor(0xFFFFFFFF);
        pDot.setShadowLayer(dp(4), 0, 0, 0xCC22D3A6);

        pStart.setStyle(Paint.Style.FILL);
        pStart.setColor(0xFFE5484D);

        pText.setColor(0xFF9AA4B2);
        pText.setTextSize(dp(10));
        if (android.os.Build.VERSION.SDK_INT >= 21) {
            setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        }
    }

    public void setTrack(List<TrackCore.Point> points, List<Double> cumulative) {
        pts.clear();
        cum.clear();
        if (points != null) {
            pts.addAll(points);
            if (cumulative != null) cum.addAll(cumulative);
        }
        valid = false;
        if (pts.size() > 1) {
            minLat = maxLat = pts.get(0).lat;
            minLon = maxLon = pts.get(0).lon;
            for (TrackCore.Point p : pts) {
                if (p.lat < minLat) minLat = p.lat;
                if (p.lat > maxLat) maxLat = p.lat;
                if (p.lon < minLon) minLon = p.lon;
                if (p.lon > maxLon) maxLon = p.lon;
            }
            total = cum.isEmpty() ? 0 : cum.get(cum.size() - 1);
            valid = true;
        }
        progress = 0;
        invalidate();
    }

    public void setProgress(double meters) {
        progress = meters;
        invalidate();
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth(), h = getHeight();
        canvas.drawColor(pBg.getColor());

        // 网格
        int step = (int) dp(40);
        for (int x = 0; x < w; x += step) canvas.drawLine(x, 0, x, h, pGrid);
        for (int y = 0; y < h; y += step) canvas.drawLine(0, y, w, y, pGrid);

        if (!valid) {
            canvas.drawText("No track", dp(10), dp(24), pText);
            return;
        }

        float pad = dp(18);
        double cosLat = Math.cos(Math.toRadians((minLat + maxLat) / 2.0));
        double spanX = Math.max(1e-9, (maxLon - minLon) * cosLat);
        double spanY = Math.max(1e-9, (maxLat - minLat));
        // 保持形状不变形
        double sx = (w - 2 * pad) / spanX;
        double sy = (h - 2 * pad) / spanY;
        double s = Math.min(sx, sy);
        double usedW = spanX * s, usedH = spanY * s;
        double offX = (w - usedW) / 2.0 - 0;
        double offY = (h - usedH) / 2.0;

        Path all = new Path();
        Path done = new Path();
        boolean started = false;
        for (int i = 0; i < pts.size(); i++) {
            float x = (float) (offX + (pts.get(i).lon - minLon) * cosLat * s);
            float y = (float) (offY + (maxLat - pts.get(i).lat) * s);
            if (!started) {
                all.moveTo(x, y);
                done.moveTo(x, y);
                started = true;
            } else {
                all.lineTo(x, y);
            }
            double d = (i < cum.size()) ? cum.get(i) : 0;
            if (d <= progress) {
                done.lineTo(x, y);
            }
        }
        canvas.drawPath(all, pTrack);
        if (progress > 0) canvas.drawPath(done, pDone);

        // 起点
        float x0 = (float) (offX + (pts.get(0).lon - minLon) * cosLat * s);
        float y0 = (float) (offY + (maxLat - pts.get(0).lat) * s);
        canvas.drawCircle(x0, y0, dp(4), pStart);

        // 当前位置
        TrackCore.Point cur = pointAt(progress);
        if (cur != null) {
            float cx = (float) (offX + (cur.lon - minLon) * cosLat * s);
            float cy = (float) (offY + (maxLat - cur.lat) * s);
            canvas.drawCircle(cx, cy, dp(6), pDot);
        }

        // 信息
        String info = String.format("%.2f / %.2f km   %.0f%%", progress / 1000.0, total / 1000.0,
                total > 0 ? progress / total * 100 : 0);
        canvas.drawText(info, dp(10), dp(16), pText);
        // 比例尺：画 100 m
        double mPerPx = 1.0 / s / 1.0; // 每像素多少度? 用米换算
        double metersPerPixel = 111320.0 / s;
        double barPx = 100.0 / metersPerPixel;
        if (barPx > 20 && barPx < w * 0.6) {
            float yb = h - dp(12);
            canvas.drawLine(dp(10), yb, (float) (dp(10) + barPx), yb, pTrack);
            canvas.drawText("100 m", dp(10), yb - dp(4), pText);
        }
    }

    private TrackCore.Point pointAt(double dist) {
        if (pts.size() < 2 || total <= 0) return null;
        double d = dist % total;
        if (d < 0) d = 0;
        // 两个边界：i 不能超过 pts.size()（cum 比 pts 多一格，多出来那格
        // 是「末点闭回起点」的总长，没有对应的点，pts.get(i) 会越界），
        // 闭合段则要在末点和首点之间自己插值。
        int n = Math.min(cum.size(), pts.size());
        for (int i = 1; i < n; i++) {
            if (cum.get(i) >= d) {
                double seg = cum.get(i) - cum.get(i - 1);
                double k = seg > 0 ? (d - cum.get(i - 1)) / seg : 0;
                TrackCore.Point a = pts.get(i - 1);
                TrackCore.Point b = pts.get(i);
                return new TrackCore.Point(a.lat + k * (b.lat - a.lat), a.lon + k * (b.lon - a.lon));
            }
        }
        if (pts.size() < cum.size()) {
            double segStart = cum.get(pts.size() - 1);
            double segEnd = cum.get(pts.size());
            double seg = segEnd - segStart;
            if (seg > 1e-6 && d >= segStart) {
                double k = (d - segStart) / seg;
                if (k < 0) k = 0;
                if (k > 1) k = 1;
                TrackCore.Point a = pts.get(pts.size() - 1);
                TrackCore.Point b = pts.get(0);
                return new TrackCore.Point(a.lat + k * (b.lat - a.lat), a.lon + k * (b.lon - a.lon));
            }
        }
        return pts.get(pts.size() - 1);
    }
}
