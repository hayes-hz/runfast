package com.runfast.app;

/**
 * WGS-84 → GCJ-02（高德/腾讯坐标系）转换。
 * 高德瓦片按 GCJ-02 切图，直接把 GPS 坐标画上去会整体偏 300~600 米，
 * 所以绘制前必须先把 KML 的 WGS-84 坐标转成 GCJ-02。
 */
public final class CoordShift {

    private static final double A = 6378245.0;
    private static final double EE = 0.00669342162296594323;
    private static final double PI = Math.PI;

    private CoordShift() { }

    private static boolean outOfChina(double lat, double lon) {
        return lon < 72.004 || lon > 137.8347 || lat < 0.8293 || lat > 55.8271;
    }

    private static double transformLat(double x, double y) {
        double r = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * Math.sqrt(Math.abs(x));
        r += (20.0 * Math.sin(6.0 * x * PI) + 20.0 * Math.sin(2.0 * x * PI)) * 2.0 / 3.0;
        r += (20.0 * Math.sin(y * PI) + 40.0 * Math.sin(y / 3.0 * PI)) * 2.0 / 3.0;
        r += (160.0 * Math.sin(y / 12.0 * PI) + 320.0 * Math.sin(y * PI / 30.0)) * 2.0 / 3.0;
        return r;
    }

    private static double transformLon(double x, double y) {
        double r = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * Math.sqrt(Math.abs(x));
        r += (20.0 * Math.sin(6.0 * x * PI) + 20.0 * Math.sin(2.0 * x * PI)) * 2.0 / 3.0;
        r += (20.0 * Math.sin(x * PI) + 40.0 * Math.sin(x / 3.0 * PI)) * 2.0 / 3.0;
        r += (150.0 * Math.sin(x / 12.0 * PI) + 300.0 * Math.sin(x / 30.0 * PI)) * 2.0 / 3.0;
        return r;
    }

    /** 输入 WGS-84 的经纬度，返回 GCJ-02 的 [lat, lon] */
    /**
     * GCJ-02 → WGS-84（近似反向）。
     * 用迭代逼近：先按 wgs2gcj 的偏移量反推一次，误差通常 < 1 米，
     * 对"点一下地图存个坐标"足够。
     */
    public static double[] gcj2wgs(double gcjLat, double gcjLon) {
        double lat = gcjLat, lon = gcjLon;
        for (int i = 0; i < 3; i++) {
            double[] fwd = wgs2gcj(lat, lon);
            lat -= (fwd[0] - gcjLat);
            lon -= (fwd[1] - gcjLon);
        }
        return new double[]{lat, lon};
    }

    public static double[] wgs2gcj(double lat, double lon) {
        if (outOfChina(lat, lon)) return new double[]{lat, lon};
        double dLat = transformLat(lon - 105.0, lat - 35.0);
        double dLon = transformLon(lon - 105.0, lat - 35.0);
        double radLat = lat / 180.0 * PI;
        double magic = Math.sin(radLat);
        magic = 1 - EE * magic * magic;
        double sqrtMagic = Math.sqrt(magic);
        dLat = (dLat * 180.0) / ((A * (1 - EE)) / (magic * sqrtMagic) * PI);
        dLon = (dLon * 180.0) / (A / sqrtMagic * Math.cos(radLat) * PI);
        return new double[]{lat + dLat, lon + dLon};
    }
}
