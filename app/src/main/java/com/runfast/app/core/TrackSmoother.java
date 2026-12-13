package com.runfast.app.core;

import java.util.ArrayList;
import java.util.List;

/**
 * 轨迹后处理：把手指画的粗糙折线，修成一条能用来跑步的干净闭环。
 *
 * 拆成四步，每步只做一件事，单独都能用：
 *   1. 去抖    —— 相邻点太近的丢掉，手指按住不动的毛刺会堆出几十个重复点
 *   2. 平滑    —— Chaikin 切角，把折线磨圆，但不会像高斯滤波那样把直线段也拉弯
 *   3. 闭合    —— 首尾距离够近就接上；不够近但不远，就把缺口补直
 *   4. 等距重采样 —— 每 step 米取一个点，保证仿真时速度均匀
 *
 * 为什么不用三次样条：样条过点会过冲，在窄跑道弯道处会把点甩到跑道外。
 * Chaikin 只会切角、不会越界，画出来一定在原折线围成的区域内。
 *
 * 距离计算用的是等距圆柱近似（经度乘 cos 纬度），跑道尺度（几百米）误差可忽略，
 * 比反复调用 Location.distanceBetween 快一个量级。
 */
public final class TrackSmoother {

    /** 地球平均半径，米 */
    private static final double R = 6371000.0;

    private TrackSmoother() { }

    /**
     * 一步到位：去抖 → 平滑 → 闭合 → 等距重采样。
     *
     * @param src      原始点集（WGS-84）
     * @param stepM    重采样步长（米），跑道建议 2~5 米
     * @param passes   平滑轮数，1~3 比较合适；4 以上会把小弯磨平
     */
    public static List<Route.Point> clean(List<Route.Point> src, double stepM, int passes) {
        List<Route.Point> pts = dedupe(src, 0.5);
        if (pts.size() < 3) return pts;

        for (int i = 0; i < Math.max(0, passes); i++) {
            pts = chaikin(pts, true);
            if (pts.size() > 20000) break;   // 防病态输入撑爆内存
        }

        pts = closeLoop(pts, 30.0);
        return resample(pts, Math.max(0.5, stepM));
    }

    /** 丢掉彼此距离小于 minGapM 的连续点，保留首尾 */
    public static List<Route.Point> dedupe(List<Route.Point> src, double minGapM) {
        List<Route.Point> out = new ArrayList<>();
        if (src == null || src.isEmpty()) return out;
        Route.Point last = src.get(0);
        out.add(last);
        for (int i = 1; i < src.size(); i++) {
            Route.Point p = src.get(i);
            if (dist(last, p) >= minGapM) {
                out.add(p);
                last = p;
            }
        }
        // 首尾几乎重合时去掉尾点，交给 closeLoop 处理
        if (out.size() >= 2 && dist(out.get(0), out.get(out.size() - 1)) < minGapM) {
            out.remove(out.size() - 1);
        }
        return out;
    }

    /**
     * Chaikin 切角。closed=true 时首尾相连处理，闭合曲线的拐角才圆得顺。
     * 每轮把点数翻倍，所以调用方要控制轮数。
     */
    public static List<Route.Point> chaikin(List<Route.Point> src, boolean closed) {
        if (src == null || src.size() < 3) return src == null ? new ArrayList<>() : src;
        List<Route.Point> out = new ArrayList<>(src.size() * 2);
        int n = src.size();
        int limit = closed ? n : n - 1;
        for (int i = 0; i < limit; i++) {
            Route.Point a = src.get(i);
            Route.Point b = src.get((i + 1) % n);
            // 1/4 与 3/4 处各切一刀
            out.add(new Route.Point(a.lat * 0.75 + b.lat * 0.25,
                    a.lon * 0.75 + b.lon * 0.25));
            out.add(new Route.Point(a.lat * 0.25 + b.lat * 0.75,
                    a.lon * 0.25 + b.lon * 0.75));
        }
        if (!closed) {
            out.add(0, src.get(0));
            out.add(src.get(n - 1));
        }
        return out;
    }

    /**
     * 首尾接上。
     * 缺口 < 30m：视为同一条闭环，直接把尾点挪到首点（补直缺口）。
     * 缺口 >= 30m：不动，由调用方决定要不要提示用户「没画闭合」。
     */
    public static List<Route.Point> closeLoop(List<Route.Point> src, double toleranceM) {
        if (src == null || src.size() < 3) return src == null ? new ArrayList<>() : src;
        List<Route.Point> out = new ArrayList<>(src);
        Route.Point first = out.get(0);
        Route.Point last = out.get(out.size() - 1);
        if (dist(first, last) < toleranceM) {
            out.set(out.size() - 1, new Route.Point(first.lat, first.lon));
        }
        return out;
    }

    /** 按里程等距重采样，输出点距约为 stepM */
    public static List<Route.Point> resample(List<Route.Point> src, double stepM) {
        List<Route.Point> out = new ArrayList<>();
        if (src == null || src.size() < 2) return src == null ? new ArrayList<>() : src;

        out.add(src.get(0));
        double carry = 0.0;   // 上一段走完还剩多少没用掉
        for (int i = 1; i < src.size(); i++) {
            Route.Point a = src.get(i - 1);
            Route.Point b = src.get(i);
            double seg = dist(a, b);
            if (seg <= 1e-6) continue;

            double t = stepM - carry;   // 沿这一段走多远才够一个 step
            while (t <= seg) {
                double k = t / seg;
                out.add(new Route.Point(
                        a.lat + k * (b.lat - a.lat),
                        a.lon + k * (b.lon - a.lon)));
                t += stepM;
            }
            carry = (seg - (t - stepM));
        }

        // 首尾至少留 3 个点，否则仿真没法取方向
        if (out.size() < 3) return src;
        return out;
    }

    /** 近似地面距离（米）。跑道尺度下误差 < 0.1% */
    public static double dist(Route.Point a, Route.Point b) {
        double latRad = Math.toRadians((a.lat + b.lat) / 2.0);
        double dy = Math.toRadians(b.lat - a.lat) * R;
        double dx = Math.toRadians(b.lon - a.lon) * R * Math.cos(latRad);
        return Math.sqrt(dx * dx + dy * dy);
    }

    /** 折线总长（米） */
    public static double length(List<Route.Point> pts) {
        if (pts == null || pts.size() < 2) return 0;
        double sum = 0;
        for (int i = 1; i < pts.size(); i++) sum += dist(pts.get(i - 1), pts.get(i));
        return sum;
    }

    /** 是否首尾闭合（缺口在 tolM 内） */
    public static boolean isClosed(List<Route.Point> pts, double tolM) {
        if (pts == null || pts.size() < 3) return false;
        return dist(pts.get(0), pts.get(pts.size() - 1)) < tolM;
    }

    /**
     * 自检：找出最长的相邻点间距。间距过大说明采样太稀，跑起来会「跳点」。
     */
    public static double maxGap(List<Route.Point> pts) {
        if (pts == null || pts.size() < 2) return 0;
        double m = 0;
        for (int i = 1; i < pts.size(); i++) m = Math.max(m, dist(pts.get(i - 1), pts.get(i)));
        return m;
    }
}
