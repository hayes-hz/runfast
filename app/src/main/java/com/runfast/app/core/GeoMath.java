package com.runfast.app.core;

/**
 * 地理计算。
 *
 * 用 Haversine 而不是 Vincenty：
 *   Vincenty 在短距离（< 10 米）时迭代不收敛会返回 0，
 *   轨迹点密集时会把总长算成 0，这个坑之前踩过。
 *   Haversine 在米级精度上完全够用，且不会退化。
 */
public final class GeoMath {

    private static final double EARTH_R = 6371000.0;
    private static final double DEG = Math.PI / 180.0;

    private GeoMath() { }

    /** 两点间大圆距离（米） */
    public static double distance(Route.Point a, Route.Point b) {
        if (a == null || b == null) return 0;

        double lat1 = a.lat * DEG;
        double lat2 = b.lat * DEG;
        double dLat = (b.lat - a.lat) * DEG;
        double dLon = (b.lon - a.lon) * DEG;

        double h = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(lat1) * Math.cos(lat2)
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);

        double c = 2 * Math.atan2(Math.sqrt(h), Math.sqrt(1 - h));
        return EARTH_R * c;
    }

    /** 从 a 指向 b 的方位角（度，0=北，顺时针） */
    public static double bearing(Route.Point a, Route.Point b) {
        if (a == null || b == null) return 0;

        double lat1 = a.lat * DEG;
        double lat2 = b.lat * DEG;
        double dLon = (b.lon - a.lon) * DEG;

        double y = Math.sin(dLon) * Math.cos(lat2);
        double x = Math.cos(lat1) * Math.sin(lat2)
                - Math.sin(lat1) * Math.cos(lat2) * Math.cos(dLon);

        double deg = Math.atan2(y, x) / DEG;
        return (deg + 360) % 360;
    }

    /** 两个方位角之间的夹角平滑（处理 359 ↔ 1 的跨越） */
    public static double smoothBearing(double from, double to, double factor) {
        double diff = to - from;
        while (diff > 180) diff -= 360;
        while (diff < -180) diff += 360;
        double out = from + diff * factor;
        return (out + 360) % 360;
    }
}
