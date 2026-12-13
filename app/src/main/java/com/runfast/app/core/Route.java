package com.runfast.app.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 一条闭合路线。
 *
 * 设计要点：
 *   - 点集只读，构造后不再变
 *   - 累计距离在构造时一次算完，运行期零计算
 *   - 提供「按里程取点」的能力，模拟器不用自己遍历
 *
 * 与旧实现的区别：把「点集 + 累计距离 + 总长 + 名称」捆成一个值对象，
 * 而不是散落在几个 List 里靠下标对齐。
 */
public final class Route {

    /** 一个地理点（WGS-84） */
    public static final class Point {
        public final double lat;
        public final double lon;

        public Point(double lat, double lon) {
            this.lat = lat;
            this.lon = lon;
        }
    }

    private final String name;
    private final List<Point> points;
    private final double[] cum;      // 每个点距起点的累计米数
    private final double length;     // 一圈总长

    private Route(String name, List<Point> pts, double[] cumulative, double total) {
        this.name = name;
        this.points = Collections.unmodifiableList(pts);
        this.cum = cumulative;
        this.length = total;
    }

    public String name() { return name; }

    public List<Point> points() { return points; }

    public double length() { return length; }

    public int size() { return points.size(); }

    /** 环线一圈的累计数组（长度 = points.size() + 1，最后一项等于总长） */
    public double[] cumulative() { return cum; }

    /**
     * 按里程取点：mile 超过一圈会自动取模。
     * 返回 null 表示路线数据不足。
     */
    public Point at(double mile) {
        if (points.size() < 2 || length <= 0) return null;

        double d = mile % length;
        if (d < 0) d += length;

        // 二分找所在区间
        int lo = 0, hi = cum.length - 1;
        while (lo < hi - 1) {
            int mid = (lo + hi) >>> 1;
            if (cum[mid] <= d) lo = mid;
            else hi = mid;
        }

        double segStart = cum[lo];
        double segLen = cum[hi] - segStart;
        double t = segLen > 0 ? (d - segStart) / segLen : 0;

        Point a = points.get(lo % points.size());
        Point b = points.get(hi % points.size());

        return new Point(
                a.lat + (b.lat - a.lat) * t,
                a.lon + (b.lon - a.lon) * t);
    }

    /** 按里程取方向角（度，0=北，顺时针） */
    public double bearingAt(double mile) {
        if (points.size() < 2 || length <= 0) return 0;

        double d = mile % length;
        if (d < 0) d += length;

        int lo = 0, hi = cum.length - 1;
        while (lo < hi - 1) {
            int mid = (lo + hi) >>> 1;
            if (cum[mid] <= d) lo = mid;
            else hi = mid;
        }

        Point a = points.get(lo % points.size());
        Point b = points.get(hi % points.size());
        return GeoMath.bearing(a, b);
    }

    /** 构造器：点集会被复制并算出累计距离 */
    public static final class Builder {
        private String name = "route";
        private final List<Point> pts = new ArrayList<>();

        public Builder name(String n) {
            this.name = n == null ? "route" : n;
            return this;
        }

        public Builder add(Point p) {
            if (p != null) pts.add(p);
            return this;
        }

        public Builder addAll(List<Point> list) {
            if (list != null) pts.addAll(list);
            return this;
        }

        public Route build() {
            List<Point> clean = dedupe(pts);
            if (clean.size() < 2) return null;

            int n = clean.size();
            double[] c = new double[n + 1];
            c[0] = 0;

            double acc = 0;
            for (int i = 1; i < n; i++) {
                acc += GeoMath.distance(clean.get(i - 1), clean.get(i));
                c[i] = acc;
            }
            // 闭合回起点
            acc += GeoMath.distance(clean.get(n - 1), clean.get(0));
            c[n] = acc;

            return new Route(name, clean, c, acc);
        }

        /** 去掉尾部与首点重合的点（KML 常这样闭合） */
        private static List<Point> dedupe(List<Point> src) {
            List<Point> out = new ArrayList<>(src);
            if (out.size() > 2) {
                Point first = out.get(0);
                Point last = out.get(out.size() - 1);
                if (Math.abs(first.lat - last.lat) < 1e-9
                        && Math.abs(first.lon - last.lon) < 1e-9) {
                    out.remove(out.size() - 1);
                }
            }
            return out;
        }
    }
}
