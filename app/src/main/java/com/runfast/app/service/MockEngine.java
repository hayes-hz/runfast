package com.runfast.app.service;

import android.content.Context;
import android.location.Criteria;
import android.location.Location;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;

/**
 * 位置注入引擎。
 *
 * 关键点（踩过的坑）：
 *   1. GPS 和 NETWORK 两个 provider 都要注册
 *      —— 平板 / 无 GPS 芯片的设备只认 NETWORK
 *   2. 写入时两条 provider 必须用**同一个时间戳**
 *      —— 否则融合定位把它们当成两个位置，地图上出现双光标
 *   3. 每次写之前检查 provider 是否还在
 *      —— 系统回收后会静默失效
 *
 * 本类只管"注册 / 写入 / 释放"，不关心服务的生命周期。
 */
public final class MockEngine {

    private static final String TAG = "MockEngine";

    /**
     * 同时模拟 GPS 和 NETWORK。
     *
     * 最初版就是这么做的，两个 provider 都 setSpeed —— 小程序读哪个都有速度。
     * 只写 GPS 时，读 NETWORK 的那一侧拿到 speed=0，表现出来就是「步频数据异常」。
     *
     * 两个 provider 用完全相同的坐标、精度、时间戳，即使分开画也完全重合。
     */
/** LocationManager.FUSED_PROVIDER 需要 API 31，直接写字符串兼容低版本 */
    private static final String FUSED_PROVIDER = "fused";

    private static final String[] PROVIDERS = {
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
            // 融合 provider：支付宝小程序在 webview 里取位置走的是它，
            // 只 mock 上面两个时 fused 的 last location 一直是 null，
            // 小程序拿不到位置就回落真实坐标（宿舍）。
            FUSED_PROVIDER,
    };


    // ===== 自检状态（静态，界面直接读）=====
    public static volatile boolean prepared = false;
    public static volatile int okProviders = 0;
    public static volatile String lastError = "";
    public static volatile int injectOk = 0;
    public static volatile int injectFail = 0;
    public static volatile long lastInjectAt = 0;
    public static volatile double lastLat = 0, lastLon = 0;

    private LocationManager lm;
    /** 供 inject 自愈时重建 provider 使用 */
    private Context appCtx;

    /** 是否已就绪 */
    public boolean isPrepared() {
        return prepared;
    }

    /**
     * 注册测试 provider。
     * 需要在主线程或持有 Looper 的线程调用。
     */
    public boolean prepare(Context ctx) {
        if (ctx == null) return false;
        appCtx = ctx.getApplicationContext();
        // 不能在 prepared==true 时直接返回：这个标志是 static 的，
        // 跨 GeoService 实例存活，而 provider 可能已被 onDestroy 或系统回收。
        // 标志为真但 provider 已消失时短路，会让之后每一次 setTestProviderLocation
        // 都抛异常并被吞掉，表现出来就是「地图回到真实位置」。
        if (prepared && providersAlive()) return true;
        if (prepared) {
            Log.w(TAG, "prepared=true 但 provider 已失效，强制重建");
            prepared = false;
        }

        try {
            lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
            if (lm == null) {
                Log.e(TAG, "LocationManager unavailable");
                return false;
            }

            int ok = 0;
            for (String p : PROVIDERS) {
                if (registerOne(p)) ok++;
            }

            okProviders = ok;
            prepared = ok > 0;
            lastError = ok > 0 ? "" : "addTestProvider 全部失败";
            Log.w(TAG, "prepare: providers ok = " + ok + " prepared=" + prepared
                    + " sdk=" + Build.VERSION.SDK_INT);
            return prepared;
        } catch (Throwable e) {
            Log.e(TAG, "prepare failed: " + e.getMessage(), e);
            return false;
        }
    }

    /**
     * provider 是否仍然挂在我们名下并且启用。
     * 光看 prepared 标志不够 —— 它能被系统回收、被别的 mock app 抢占、
     * 也能被 onDestroy 里的旧清理代码删掉，但标志位不会跟着变。
     */
    private boolean providersAlive() {
        if (lm == null) return false;
        try {
            for (String p : PROVIDERS) {
                if (!lm.isProviderEnabled(p)) return false;
            }
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    private boolean registerOne(String provider) {
        try {
            unregisterOne(provider);

            boolean gps = LocationManager.GPS_PROVIDER.equals(provider);
            boolean fused = FUSED_PROVIDER.equals(provider);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // Android 12+ 必须用 ProviderProperties 重载，
                // 旧的 Criteria 版本在这个版本上会抛异常导致注册失败
                android.location.provider.ProviderProperties props =
                        new android.location.provider.ProviderProperties.Builder()
                                .setHasNetworkRequirement(false)
                                .setHasSatelliteRequirement(gps)
                                .setHasCellRequirement(!gps && !fused)
                                .setHasMonetaryCost(false)
                                // fused 也声明支持高度/速度/方位：
                                // 不声明的话客户端读 getSpeed() 恒为 0，
                                // 小程序会判定「站在原地」，距离一帧都不加。
                                .setHasAltitudeSupport(true)
                                .setHasSpeedSupport(true)
                                .setHasBearingSupport(true)
                                .setPowerUsage(gps
                                        ? android.location.provider.ProviderProperties.POWER_USAGE_HIGH
                                        : android.location.provider.ProviderProperties.POWER_USAGE_LOW)
                                .setAccuracy(gps
                                        ? android.location.provider.ProviderProperties.ACCURACY_FINE
                                        : android.location.provider.ProviderProperties.ACCURACY_COARSE)
                                .build();
                lm.addTestProvider(provider, props);
            } else {
                if (gps) {
                    lm.addTestProvider(provider, false, true, false, false, true, true, true,
                            Criteria.POWER_HIGH, Criteria.ACCURACY_FINE);
                } else {
                    lm.addTestProvider(provider, true, false, false, false, true, true, true,
                            Criteria.POWER_LOW, Criteria.ACCURACY_COARSE);
                }
            }

            if (!lm.isProviderEnabled(provider)) {
                lm.setTestProviderEnabled(provider, true);
            }
            Log.i(TAG, "register " + provider + " ok (sdk=" + Build.VERSION.SDK_INT + ")");
            return true;
        } catch (Throwable e) {
            lastError = provider + ": " + e.getMessage();
            Log.w(TAG, "register " + provider + " failed: " + e.getMessage(), e);
            return false;
        }
    }

    private void unregisterOne(String provider) {
        try {
            lm.removeTestProvider(provider);
        } catch (Throwable ignored) { }
    }

    /**
     * 写入一次位置。
     * 两个 provider 共用同一时间戳，融合层不会分裂成两个点。
     */
    /** 连续失败达到这个次数就重建 provider */
    private static final int FAIL_REBUILD_THRESHOLD = 20;
    private int consecutiveFail = 0;

    public void inject(double lat, double lon, double alt, float bearing,
                       float speed, float accuracy) {
        if (!prepared || lm == null) return;

        // 自愈：注入连续失败说明 provider 已经不在了（系统回收、被别的
        // mock app 抢占、或被误删）。这里主动重建一次，避免整段跑动都注入失败
        // 而界面毫无提示。
        if (consecutiveFail >= FAIL_REBUILD_THRESHOLD) {
            Log.w(TAG, "连续注入失败 " + consecutiveFail + " 次，重建 provider");
            consecutiveFail = 0;
            prepared = false;
            Context c = appCtx;
            if (c != null) prepare(c);
            if (!prepared) return;
        }

        long wallNow = System.currentTimeMillis();
        long elapsedNow = SystemClock.elapsedRealtimeNanos();

        Bundle extras = new Bundle();
        extras.putInt("satellites", 7);   // 与初版一致

        // 遍历 PROVIDERS 逐个写，不再硬编码两个。
        // 之前只写了 GPS 和 NETWORK，而 fused 在 PROVIDERS 里注册过却没有注入，
        // 于是 dumpsys 里 fused 一直显示 last location=null —— 走融合定位的
        // 客户端（小程序 webview 就属于这种）拿到的永远是空，只能回落真实位置。
        // 三个 provider 共用同一份时间戳和精度，融合层不会分裂成多个点。
        for (String p : PROVIDERS) {
            write(p, lat, lon, alt, bearing, speed, accuracy, wallNow, elapsedNow, extras);
        }
    }

    private void write(String provider, double lat, double lon, double alt,
                       float bearing, float speed, float accuracy,
                       long wallNow, long elapsedNow, Bundle extras) {
        try {
            Location loc = new Location(provider);
            loc.setLatitude(lat);
            loc.setLongitude(lon);
            loc.setAltitude(alt);
            loc.setBearing(bearing);
            loc.setSpeed(speed);
            // accuracy 允许 0（最初版就是 0），但避免客户端做 1/accuracy 时炸，
            // 0 的情况给一个极小正数，量级上仍等于「精确」。
            float accuracyFloor = accuracy > 0f ? accuracy : 0.01f;
            loc.setAccuracy(accuracyFloor);
            loc.setTime(wallNow);
            loc.setElapsedRealtimeNanos(elapsedNow);
            loc.setExtras(extras);

            ensureEnabled(provider);
            lm.setTestProviderLocation(provider, loc);
            injectOk++;
            consecutiveFail = 0;
            lastInjectAt = System.currentTimeMillis();
            lastLat = lat;
            lastLon = lon;
        } catch (Throwable e) {
            injectFail++;
            consecutiveFail++;
            lastError = provider + " inject: " + e.getMessage();
            Log.w(TAG, "inject " + provider + " failed: " + e.getMessage());
        }
    }

    /**
     * 系统可能在运行中把 provider 关掉（用户切飞行模式、系统回收），
     * 注入前复查一次，发现被关就重新打开 —— 不然 setTestProviderLocation
     * 会静默失败，日志上看不出任何异常。
     */
    private void ensureEnabled(String provider) {
        try {
            if (!lm.isProviderEnabled(provider)) {
                lm.setTestProviderEnabled(provider, true);
                Log.w(TAG, "provider was disabled, re-enabled: " + provider);
            }
        } catch (Throwable ignored) { }
    }

    /** 释放：移除注册的 provider */
    public void release() {
        // 原来这里 if (!prepared) return 会在标志与实际脱节时跳过清理，
        // 留下一堆没人管的 test provider，并让下次 prepare 误以为还活着。
        for (String p : PROVIDERS) {
            unregisterOne(p);
        }
        prepared = false;
        Log.i(TAG, "released");
    }
}
