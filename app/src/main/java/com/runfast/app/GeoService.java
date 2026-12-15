package com.runfast.app;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.location.Criteria;
import android.location.Location;
import android.location.LocationManager;
import android.location.provider.ProviderProperties;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.Log;

public class GeoService extends Service {
    private LocationManager locationManager;
    /**
     * 跑动期间持有 PARTIAL_WAKE_LOCK。
     * 屏幕熄灭后 CPU 会进休眠，postDelayed 不再准点触发，
     * 位置就此停住 —— 这是「锁屏就不动了」的根本原因。
     * 只申请 PARTIAL（CPU 不睡、屏幕可以关），跑完立刻释放。
     */
    private android.os.PowerManager.WakeLock tickLock;

    private void acquireWakeLock() {
        try {
            if (tickLock == null) {
                android.os.PowerManager pm =
                        (android.os.PowerManager) getSystemService(Context.POWER_SERVICE);
                if (pm == null) return;
                tickLock = pm.newWakeLock(
                        android.os.PowerManager.PARTIAL_WAKE_LOCK, "runfast:tick");
                tickLock.setReferenceCounted(false);
            }
            if (!tickLock.isHeld()) {
                // 单次最长 6 小时（长跑可能超过 3 小时），过期后 healthCheck 5 秒内会重新拿
                tickLock.acquire(6 * 60 * 60 * 1000L);
                Log.d(LOG_TAG, "wake lock acquired");
            }
        } catch (Throwable e) {
            Log.w(LOG_TAG, "acquire wake lock failed: " + e.getMessage());
        }
    }

    private void releaseWakeLock() {
        try {
            if (tickLock != null && tickLock.isHeld()) {
                tickLock.release();
                Log.d(LOG_TAG, "wake lock released");
            }
        } catch (Throwable ignored) { }
    }

    private final com.runfast.app.service.MockEngine engine =
            new com.runfast.app.service.MockEngine();
    private static final String LOG_TAG = "langqi_log";
    private static final String ACTION_MOCK_LOCATION = "com.runfast.app.MOCK_LOCATION";

    /** 授权哨兵：跑动中 AppOps 被回收时，注入会被系统丢掉，必须当场告知 */
    private final android.os.Handler healthHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private boolean warnedOnce = false;
    private long lastInjectSeen = 0;
    /** 注入停滞的连续次数，连续两次才重建，避免误判 */
    private int stalledCount = 0;

    private final Runnable healthCheck = new Runnable() {
        @Override
        public void run() {
            try {
                boolean allowed = com.runfast.app.util.MockGuard.isAllowed(GeoService.this);
                long ok = com.runfast.app.service.MockEngine.injectOk;

                if (!allowed) {
                    if (!warnedOnce) {
                        warnedOnce = true;
                        Log.w(LOG_TAG, "AppOps mock_location revoked while running");
                        notifyProblem("定位授权被系统收回",
                                "位置写入已被丢弃，地图会回到真实位置。"
                                        + "去「更多 → 定位自检 → 修复授权」重新授权。");
                    }
                } else if (!com.runfast.app.TrackCore.get().isRunning()) {
                    // 暂停或空闲时本来就不注入，计数不涨是正常的。
                    // 不排除这种情况的话，一暂停就会每 10 秒被当成故障，
                    // 反复 release+prepare，白白折腾 provider。
                    warnedOnce = false;
                    stalledCount = 0;
                } else if (ok == lastInjectSeen) {
                    // 授权还在，但注入计数不涨 —— provider 被关了或已被别的
                    // mock app 抢占。这里直接重建，不要只提示让用户自己处理：
                    // 用户正在跑步，停下来重开代价太大。
                    Log.w(LOG_TAG, "inject counter stalled at " + ok + ", rebuilding providers");
                    stalledCount++;
                    if (stalledCount >= 2) {
                        stalledCount = 0;
                        try {
                            engine.release();
                        } catch (Throwable ignored) { }
                        boolean rebuilt = engine.prepare(GeoService.this);
                        Log.w(LOG_TAG, "provider rebuild -> " + rebuilt);
                        if (!rebuilt && !warnedOnce) {
                            warnedOnce = true;
                            notifyProblem("位置注入无法恢复",
                                    "重建 provider 失败，可能是定位授权被收回。"
                                            + "去「更多 → 定位自检 → 修复授权」。");
                        }
                    }
                } else {
                    warnedOnce = false;
                }

                // 顺带把 tick 循环拉一把：state 说在跑但循环早断了的话，这里救回来
                com.runfast.app.TrackCore.get().ensureTicking();

                lastInjectSeen = ok;
            } catch (Throwable e) {
                Log.w(LOG_TAG, "healthCheck failed: " + e.getMessage());
            }
            // 5 秒一查：20 秒太久，跑步时位置停十几秒是能感知到的
            // 顺带复查 WakeLock，被系统回收就重新拿
            if (tickLock == null || !tickLock.isHeld()) acquireWakeLock();
            healthHandler.postDelayed(this, 5000);
        }
    };

    private final BroadcastReceiver locationReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            // Log.d(LOG_TAG, "收到广播: " + intent.getAction());

            if (ACTION_MOCK_LOCATION.equals(intent.getAction())) {
                double lat = 0.0;
                double lng = 0.0;
                double alt = 0.0;
                float bea = 0.0f;
                float speed = 0.0f;
                float acc = 0.0f;
                try {
                    String latStr = intent.getStringExtra("lat");
                    String lngStr = intent.getStringExtra("lng");
                    String altStr = intent.getStringExtra("alt");
                    String beaStr = intent.getStringExtra("bea");
                    String speedStr = intent.getStringExtra("speed");
                    String accStr = intent.getStringExtra("acc");
                    if (latStr != null) {
                        lat = Double.parseDouble(latStr);
                    }
                    if (lngStr != null) {
                        lng = Double.parseDouble(lngStr);
                    }
                    if (altStr != null) {
                        alt = Double.parseDouble(altStr);
                    }
                    if (beaStr != null) {
                        bea = Float.parseFloat(beaStr);
                    }
                    if (speedStr != null) {
                        speed = Float.parseFloat(speedStr);
                    }
                    if (accStr != null) {
                        acc = Float.parseFloat(accStr);
                    }
                    Log.d(LOG_TAG, "解析到位置: lat=" + lat + ", lng=" + lng + ", alt=" + alt + ", bea=" + bea + ", speed="
                            + speed + ", acc=" + acc);
                    mockLocation(lat, lng, alt, bea, speed, acc);
                } catch (NumberFormatException e) {
                    e.printStackTrace();
                    Log.e(LOG_TAG, "解析参数时遇到错误");
                }
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        Log.d(LOG_TAG, "GeoService onCreate");
        locationManager = (LocationManager) this.getSystemService(Context.LOCATION_SERVICE);

        try {
            // 位置注入交给 MockEngine（内部处理 GPS + NETWORK 双 provider、统一时间戳）
            boolean ok = engine.prepare(this);
            Log.d(LOG_TAG, "MockEngine prepare = " + ok);

            initNotificationChannel();
            registerReceiver(locationReceiver, new IntentFilter(ACTION_MOCK_LOCATION), Context.RECEIVER_EXPORTED);
            acquireWakeLock();
            Log.d(LOG_TAG, "Service setup completed");
        } catch (Exception e) {
            Log.e(LOG_TAG, "Service setup failed: " + e.getMessage(), e);
        }
    }

    @SuppressLint("ForegroundServiceType")
    private void initNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    "mock_gps_channel",
                    getString(R.string.notif_channel_location),
                    NotificationManager.IMPORTANCE_LOW);
            NotificationManager manager = getSystemService(NotificationManager.class);
            manager.createNotificationChannel(channel);

            Notification notification = new Notification.Builder(this, "mock_gps_channel")
                    .setContentTitle(getString(R.string.notif_location_running))
                    .setSmallIcon(R.drawable.ic_launcher_foreground)
                    .setOngoing(true)
                    .build();

            // manifest 声明了 foregroundServiceType="location"，
            // 但运行时必须把 type 一起传给 startForeground，
            // 否则 Android 14+ 判定「does not have any types」直接清掉服务，
            // 表现就是跑着跑着光标不动、小程序没有实时配速。
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(1, notification,
                        android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            } else {
                startForeground(1, notification);
            }
        }
    }

    /** 用一条高优先级通知把问题顶到通知栏，跑动中用户也能看到 */
    private void notifyProblem(String title, String text) {
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm == null) return;
            Notification.Builder b = new Notification.Builder(this, "mock_gps_channel")
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setSmallIcon(R.drawable.ic_launcher_foreground)
                    .setAutoCancel(true);
            nm.notify(9001, b.build());
        } catch (Throwable e) {
            Log.w(LOG_TAG, "notifyProblem failed: " + e.getMessage());
        }
    }

    private void mockLocation(double lat, double lng, double alt, float bea, float speed, float acc) {
        Log.d(LOG_TAG,
                "Mocking location: lat=" + lat + ", lng=" + lng + ", alt=" + alt + ", speed=" + speed + ", acc=" + acc);
        try {
            engine.inject(lat, lng, alt, bea, speed, acc);

            Log.d(LOG_TAG, "Location mocked successfully");
        } catch (Exception e) {
            Log.e(LOG_TAG, "Failed to mock location: " + e.getMessage(), e);
        }
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        // 用 engine.release() 统一清理三个 provider（GPS / NETWORK / fused），
        // 并把 prepared 标志置回 false。原来只调 removeTestProviderGPS()，
        // 既漏掉另外两个 provider，又不会复位标志 —— 下次 prepare 被短路，
        // 于是「终止后再开始」就注入不了，地图回到真实位置。
        try {
            engine.release();
        } catch (Throwable e) {
            Log.w(LOG_TAG, "release failed: " + e.getMessage());
        }
        try {
            releaseWakeLock();
            unregisterReceiver(locationReceiver);
        } catch (Throwable ignored) { }
        super.onDestroy();
    }

    private void removeTestProviderNetwork() {
        try {
            Log.d(LOG_TAG, "开始移除网络测试提供者");
            if (locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                Log.d(LOG_TAG, "网络提供者已启用，准备禁用并移除");
                try {
                    locationManager.setTestProviderEnabled(LocationManager.NETWORK_PROVIDER, false);
                    Log.d(LOG_TAG, "成功禁用网络测试提供者");
                } catch (Exception e) {
                    Log.e(LOG_TAG, "无法禁用网络测试提供者: " + e.getMessage(), e);
                }
                try {
                    locationManager.removeTestProvider(LocationManager.NETWORK_PROVIDER);
                    Log.d(LOG_TAG, "成功移除网络测试提供者");
                } catch (Exception e) {
                    Log.e(LOG_TAG, "无法移除网络测试提供者: " + e.getMessage(), e);
                }
            } else {
                Log.d(LOG_TAG, "网络提供者未启用，无需移除");
            }
        } catch (Exception e) {
            Log.e(LOG_TAG, "ERROR from removeTestProviderNetwork", e);
        }
    }

    @SuppressLint("wrongconstant")
    private void addTestProviderNetwork() {
        try {
            // 注意，由于 android api 问题，下面的参数会提示错误(以下参数是通过相关API获取的真实NETWORK参数，不是随便写的)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                locationManager.addTestProvider(LocationManager.NETWORK_PROVIDER, true, false,
                        true, true, true, true,
                        true, ProviderProperties.POWER_USAGE_LOW, ProviderProperties.ACCURACY_COARSE);
            } else {
                locationManager.addTestProvider(LocationManager.NETWORK_PROVIDER, true, false,
                        true, true, true, true,
                        true, Criteria.POWER_LOW, Criteria.ACCURACY_COARSE);
            }
            if (!locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                locationManager.setTestProviderEnabled(LocationManager.NETWORK_PROVIDER, true);
            }
        } catch (SecurityException e) {
            Log.e(LOG_TAG, "ERROR from addTestProviderNetwork");
        }
    }

    private void removeTestProviderGPS() {
        try {
            if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                try {
                    locationManager.setTestProviderEnabled(LocationManager.GPS_PROVIDER, false);
                } catch (Exception e) {
                    Log.w(LOG_TAG, "无法禁用 GPS 测试提供者: " + e.getMessage());
                }
                try {
                    locationManager.removeTestProvider(LocationManager.GPS_PROVIDER);
                    Log.d(LOG_TAG, "成功移除 GPS 测试提供者");
                } catch (Exception e) {
                    Log.w(LOG_TAG, "无法移除 GPS 测试提供者: " + e.getMessage());
                }
            } else {
                Log.d(LOG_TAG, "GPS 提供者未启用，无需移除");
            }
        } catch (Exception e) {
            Log.e(LOG_TAG, "SERVICEGO: ERROR - removeTestProviderGPS", e);
        }
    }

    @SuppressLint("wrongconstant")
    private void addTestProviderGPS() {
        try {
            Log.d(LOG_TAG, "Adding GPS test provider");
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                locationManager.addTestProvider(LocationManager.GPS_PROVIDER, false, true, false,
                        false, true, true, true, ProviderProperties.POWER_USAGE_HIGH, ProviderProperties.ACCURACY_FINE);
                Log.d(LOG_TAG, "GPS provider added for Android S+");
            } else {
                locationManager.addTestProvider(LocationManager.GPS_PROVIDER, false, true, false,
                        false, true, true, true, Criteria.POWER_HIGH, Criteria.ACCURACY_FINE);
                Log.d(LOG_TAG, "GPS provider added for older Android versions");
            }

            if (!locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                locationManager.setTestProviderEnabled(LocationManager.GPS_PROVIDER, true);
                Log.d(LOG_TAG, "GPS provider enabled");
            }
        } catch (Exception e) {
            Log.e(LOG_TAG, "Failed to add GPS provider: " + e.getMessage(), e);
        }
    }

    /** 同时写 GPS 和 NETWORK，时间戳完全一致，避免融合定位出现两个光标 */
    private void setLocationDual(double lat, double lng, double alt, float bea, float speed, float acc) {
        long now = System.currentTimeMillis();
        long elapsed = SystemClock.elapsedRealtimeNanos();

        Bundle extras = new Bundle();
        extras.putInt("satellites", 7);

        // GPS
        try {
            Location g = new Location(LocationManager.GPS_PROVIDER);
            g.setLatitude(lat);
            g.setLongitude(lng);
            g.setAltitude(alt);
            g.setBearing(bea);
            g.setSpeed(speed);
            g.setAccuracy(acc);
            g.setTime(now);
            g.setElapsedRealtimeNanos(elapsed);
            g.setExtras(extras);
            locationManager.setTestProviderLocation(LocationManager.GPS_PROVIDER, g);
        } catch (Exception e) {
            Log.w(LOG_TAG, "GPS inject failed: " + e.getMessage());
        }

        // NETWORK（平板 / 无 GPS 设备靠它）
        try {
            Location n = new Location(LocationManager.NETWORK_PROVIDER);
            n.setLatitude(lat);
            n.setLongitude(lng);
            n.setAltitude(alt);
            n.setBearing(bea);
            n.setSpeed(speed);
            n.setAccuracy(Math.max(acc, 20f));
            n.setTime(now);
            n.setElapsedRealtimeNanos(elapsed);
            n.setExtras(extras);
            locationManager.setTestProviderLocation(LocationManager.NETWORK_PROVIDER, n);
        } catch (Exception e) {
            Log.w(LOG_TAG, "NETWORK inject failed: " + e.getMessage());
        }
    }

    private void setLocationGPS(double lat, double lng, double alt, float bea, float speed, float acc) {
        try {
            // 尽可能模拟真实的 GPS 数据
            Location loc = new Location(LocationManager.GPS_PROVIDER);
            loc.setAccuracy(Criteria.ACCURACY_FINE); // 设定此位置的估计水平精度，以米为单位。
            loc.setAltitude(alt); // 设置高度，在 WGS 84 参考坐标系中的米
            loc.setBearing(bea); // 方向（度）
            loc.setLatitude(lat); // 纬度（度）
            loc.setLongitude(lng); // 经度（度））
            loc.setAccuracy(acc);

            loc.setTime(System.currentTimeMillis()); // 本地时间
            loc.setSpeed(speed);
            loc.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
            Bundle bundle = new Bundle();
            bundle.putInt("satellites", 7);
            loc.setExtras(bundle);

            locationManager.setTestProviderLocation(LocationManager.GPS_PROVIDER, loc);
        } catch (Exception e) {
            Log.e(LOG_TAG, "EROOR from setLocationGPS");
        }
    }

    private void setLocationNetwork(double lat, double lng, double alt, float bea, float speed, float acc) {
        try {
            // 尽可能模拟真实的 NETWORK 数据
            Location loc = new Location(LocationManager.NETWORK_PROVIDER);
            loc.setAccuracy(Criteria.ACCURACY_COARSE); // 设定此位置的估计水平精度，以米为单位。
            loc.setAltitude(alt); // 设置高度，在 WGS 84 参考坐标系中的米
            loc.setBearing(bea); // 方向（度）
            loc.setLatitude(lat); // 纬度（度）
            loc.setLongitude(lng); // 经度（度）
            loc.setTime(System.currentTimeMillis()); // 本地时间
            loc.setSpeed(speed);
            loc.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());

            locationManager.setTestProviderLocation(LocationManager.NETWORK_PROVIDER, loc);
        } catch (Exception e) {
            Log.e(LOG_TAG, "ERROR from setLocationNetwork");
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // 每次启动都重新确认一遍 provider 是否还在。
        // prepare() 现在是幂等的：活着就直接返回，不在就重建。
        // 没有这一步，Service 被杀后重启（START_STICKY）会带着一个
        // 已经失效的 prepared 标志继续跑，注入全失败且没有任何提示。
        try {
            boolean ok = engine.prepare(this);
            Log.d(LOG_TAG, "onStartCommand prepare = " + ok);
        } catch (Throwable e) {
            Log.w(LOG_TAG, "onStartCommand prepare failed: " + e.getMessage());
        }
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
