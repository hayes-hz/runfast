package com.runfast.app;

import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * 跑步引擎：统一管理 轨迹插值 / 计时 / 变速 / 广播。
 * Activity 与悬浮窗都通过这个单例控制，所以 App 切后台后依然Continue跑。
 */
public class TrackCore {

    public interface Listener {
        void onTick(double distanceM, double elapsedSec, double speedMps, double progress01, double currentSpeedMps);
        void onFinished();
    }

    public static class Point {
        public final double lat;
        public final double lon;
        public Point(double lat, double lon) { this.lat = lat; this.lon = lon; }
    }

    public static final String ACTION_MOCK = "com.runfast.app.MOCK_LOCATION";

    public static final int IDLE = 0;
    public static final int RUNNING = 1;
    public static final int PAUSED = 2;

    private static final TrackCore INSTANCE = new TrackCore();

    public static TrackCore get() { return INSTANCE; }

    /**
     * tick 跑在独立线程上，不跟主线程抢调度。
     * 挂在主线程时，前台应用（支付宝 webview、地图渲染）一忙，
     * postDelayed 就会被压后，表现为位置推进变慢或干脆停住。
     */
    private final android.os.HandlerThread tickThread = new android.os.HandlerThread("rf-tick");
    private final Handler handler;
    /** 回调专用：Listener 里全是 UI 操作，必须回到主线程 */
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    {
        tickThread.start();
        handler = new Handler(tickThread.getLooper());
    }
    private final Random rnd = new Random();

    private Context ctx;
    private final List<Point> pts = new ArrayList<Point>();
    private final List<Double> cum = new ArrayList<Double>();

    private volatile double pathLen = 0;
    private volatile double targetLen = 0;
    private volatile double baseSpeed = 3.0;
    private double variation = 0.15;
    /**
     * 注入间隔（秒）。默认 1.0。
     *
     * 以前默认 0.3 —— 每秒 3.3 个位置点。支付宝小程序每收到一个点就在主线程
     * 重绘整条轨迹（高德 Polyline remove + add），两小时攒下两万多个点后，
     * 单次重绘超过 5 秒，手指一点就是 ANR，进程被系统杀掉、跑步作废。
     * 默认拉到 1 秒，点数直接降到 1/3。
     */
    private double intervalSec = 1.0;
    private double altitude = 0;
    private double accuracy = 5;

    /**
     * 长跑降频：跑了越久，注入越稀。
     *
     * 已确认的机制：支付宝小程序收到位置点后，在主线程调用
     * AMap 的 Polyline.remove / setPolyline 重画整条轨迹线。
     * 点数随时间线性累积，单次重绘的耗时也跟着线性涨，两小时左右
     * 能涨过 5 秒的 ANR 阈值。把间隔逐级拉长，让总点数增长得慢一些，
     * 把 ANR 往后推。
     *
     * 档位（与 intervalSec 取较大者，用户设得更大就按用户的来）：
     *   0~30 分钟   按用户值（默认 1.0s）
     *   30~60 分钟  至少 1.5s
     *   60~90 分钟  至少 2.0s
     *   90 分钟以后 至少 3.0s
     *
     * 位移用真实 dt 积分（dt 上限 2×间隔），配速和距离不受影响，
     * 只是采样点更稀。
     */
    private double effectiveIntervalSec() {
        double base = intervalSec;
        double t = elapsedSec();
        if (t >= 90 * 60) return Math.max(base, 3.0);
        if (t >= 60 * 60) return Math.max(base, 2.0);
        if (t >= 30 * 60) return Math.max(base, 1.5);
        return base;
    }

    private volatile int state = IDLE;
    private volatile long tickCount = 0;
    /** 最后一次 tick 的 elapsedRealtime，用于探测循环是否卡死 */
    private volatile long lastTickAt = 0;
    private volatile double moved = 0;
    private volatile double curSpeed = 0;
    private volatile double curBearing = 0;
    private long startedAtMs = 0;
    private long pausedMs = 0;
    private long pauseAtMs = 0;
    private volatile long lastTickMs = 0;

    /**
     * 用 CopyOnWriteArrayList：tick 在子线程遍历，Activity 在主线程
     * 注册/注销。普通 ArrayList 在这种情况下会抛 ConcurrentModificationException。
     */
    private final List<Listener> listeners =
            new java.util.concurrent.CopyOnWriteArrayList<Listener>();

    private static final String SP_RUN = "run_state";
    private static final String K_STARTED = "started";
    private static final String K_MOVED = "moved";
    private static final String K_SAVED = "savedAt";
    private static final String K_TARGET = "target";
    private int saveTick = 0;

    private TrackCore() { }

    public void configure(Context c,
                          List<Point> points,
                          List<Double> cumulative,
                          double pathLength,
                          double targetLength,
                          double speed,
                          double variationPercent,
                          double interval,
                          double alt,
                          double acc) {
        this.ctx = c.getApplicationContext();
        pts.clear();
        cum.clear();
        // 两个列表必须等长，否则 pointAt 里无论怎么防都会有错配。
        // 以较短的一方为准截断，宁可少一个点，也不要运行期崩。
        int n = Math.min(points.size(), cumulative.size());
        for (int i = 0; i < n; i++) {
            pts.add(points.get(i));
            cum.add(cumulative.get(i));
        }
        this.pathLen = Math.max(1.0, pathLength);

        android.util.Log.i("TrackCore", "configure: pts=" + pts.size()
                + " cum=" + cum.size()
                + " incomingPts=" + points.size()
                + " incomingCum=" + cumulative.size()
                + " pathLen=" + pathLen
                + " targetLen=" + (targetLength > 0 ? targetLength : this.pathLen));
        this.targetLen = targetLength > 0 ? targetLength : this.pathLen;
        this.baseSpeed = Math.max(0.5, speed);
        this.variation = Math.min(0.6, Math.max(0.0, variationPercent));
        this.intervalSec = Math.max(com.runfast.app.data.Params.INTERVAL_MIN_SEC,
                Math.min(com.runfast.app.data.Params.INTERVAL_MAX_SEC, interval));
        this.altitude = alt;
        this.accuracy = acc;
    }

    public void addListener(Listener l) {
        if (l != null && !listeners.contains(l)) listeners.add(l);
    }

    /**
     * 跑动中热更新参数：只改速度/变速/间隔/海拔/精度，
     * 不动 moved、startedAtMs、state。
     *
     * 之前改参数没有入口：只能停掉再 start()，而 start() 会把 moved 清零、
     * 位置跳回起点 —— 小程序那边看到的就是一次瞬移。
     */
    public void updateParams(double speed, double variationPercent,
                             double interval, double alt, double acc) {
        this.baseSpeed = Math.max(0.5, speed);
        this.variation = Math.min(0.6, Math.max(0.0, variationPercent));
        this.intervalSec = Math.max(com.runfast.app.data.Params.INTERVAL_MIN_SEC,
                Math.min(com.runfast.app.data.Params.INTERVAL_MAX_SEC, interval));
        this.altitude = alt;
        this.accuracy = acc;
        android.util.Log.i("TrackCore", "updateParams: speed=" + speed
                + " variation=" + variationPercent + " interval=" + interval
                + " (moved=" + (long) moved + ", state=" + state + ")");
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    public int getState() { return state; }
    public boolean isRunning() { return state == RUNNING; }
    public boolean isPaused() { return state == PAUSED; }
    public double getDistance() { return moved; }

    /**
     * 自愈：state 是 RUNNING，但循环已经很久没跑 —— 说明 tickTask 那次
     * 因为 state 不为 RUNNING 提前 return 了，之后再没人 post。
     * 这里重新挂上去，避免「看着在跑、其实早就停了」。
     */
    public void ensureTicking() {
        if (state != RUNNING) return;
        long now = SystemClock.elapsedRealtime();
        long limit = (long) (Math.max(0.1, effectiveIntervalSec()) * 1000 * 4);
        if (lastTickAt == 0 || now - lastTickAt > limit) {
            android.util.Log.w("TrackCore", "tick stalled for "
                    + (lastTickAt == 0 ? -1 : (now - lastTickAt)) + "ms, re-posting");
            handler.removeCallbacks(tickTask);
            lastTickMs = 0;      // 让下一次走首帧分支，避免 dt 巨大
            lastTickAt = now;
            handler.post(tickTask);
        }
    }
    public double getCurSpeed() { return curSpeed; }
    public double getTarget() { return targetLen; }
    public double getPathLen() { return pathLen; }
    public double getBaseSpeed() { return baseSpeed; }
    public double getBearing() { return curBearing; }
    public java.util.List<Point> getPoints() { return new ArrayList<Point>(pts); }
    public java.util.List<Double> getCumulative() { return new ArrayList<Double>(cum); }

    /** 两点之间的方位角（度，正北 0，顺时针） */
    private static double bearingOf(Point a, Point b) {
        double p1 = Math.toRadians(a.lat), p2 = Math.toRadians(b.lat);
        double dl = Math.toRadians(b.lon - a.lon);
        double y = Math.sin(dl) * Math.cos(p2);
        double x = Math.cos(p1) * Math.sin(p2) - Math.sin(p1) * Math.cos(p2) * Math.cos(dl);
        double deg = Math.toDegrees(Math.atan2(y, x));
        return (deg + 360.0) % 360.0;
    }

    public double elapsedSec() {
        if (startedAtMs == 0) return 0;
        long now = SystemClock.elapsedRealtime();
        long p = pausedMs + (state == PAUSED ? now - pauseAtMs : 0);
        return (now - startedAtMs - p) / 1000.0;
    }

    public boolean start() {
        android.util.Log.i("TrackCore", "start: pts=" + pts.size()
                + " cum=" + cum.size()
                + " pathLen=" + pathLen
                + " targetLen=" + targetLen
                + " 需跑圈数=" + (pathLen > 0 ? targetLen / pathLen : 0));
        if (pts.size() < 2) return false;
        clearPersist();
        state = RUNNING;
        android.util.Log.i("TrackCore", "state -> RUNNING");
        moved = 0;
        curSpeed = baseSpeed;
        startedAtMs = SystemClock.elapsedRealtime();
        pausedMs = 0;
        pauseAtMs = 0;
        lastTickMs = 0;
        handler.removeCallbacks(tickTask);
        handler.post(tickTask);
        return true;
    }

    /**
     * 重置并重新开始：距离清零、计时归零、回到起点，立刻跑起来。
     * 悬浮窗上的「重置」按钮用它。
     */
    public boolean restart() {
        handler.removeCallbacks(tickTask);
        clearPersist();
        state = IDLE;
        moved = 0;
        curSpeed = 0;
        emit();
        return start();
    }

    public void pause() {
        if (state != RUNNING) return;
        state = PAUSED;
        android.util.Log.i("TrackCore", "state -> PAUSED");
        pauseAtMs = SystemClock.elapsedRealtime();
        handler.removeCallbacks(tickTask);
        emit();
    }

    public void resume() {
        if (state != PAUSED) return;
        pausedMs += SystemClock.elapsedRealtime() - pauseAtMs;
        state = RUNNING;
        lastTickMs = 0;
        handler.removeCallbacks(tickTask);
        handler.post(tickTask);
    }

    public void stop() {
        handler.removeCallbacks(tickTask);
        clearPersist();
        state = IDLE;
        android.util.Log.i("TrackCore", "state -> IDLE (stop)");
        curSpeed = 0;
        emit();
    }

    /** 平滑变速：两条低频正弦叠加 + 极小随机抖动，模拟真人忽快忽慢 */
    private double speedAt(double tSec) {
        // 匀速模式：与 v2.1 的 timeDiff*speed 完全等价，一个随机项都不留。
        // 随机抖动是瞬时跳变，对「速度→步频」的推导最致命。
        if (variation <= 0.0) return baseSpeed;

        // 只保留缓变：周期 90s / 37s，互质让曲线不重复。
        // 真人的配速起伏是几十秒尺度的，不是每 0.3 秒跳一次。
        // 随机项（jitter）已去掉 —— 那是高频噪声，最容易被判定成异常。
        double w1 = Math.sin(2 * Math.PI * tSec / 90.0);
        double w2 = Math.sin(2 * Math.PI * tSec / 37.0 + 1.3);
        double factor = 1.0 + variation * (0.6 * w1 + 0.4 * w2);
        double s = baseSpeed * factor;
        if (s < 0.8) s = 0.8;
        if (s > 6.5) s = 6.5;
        return s;
    }

    private final Runnable tickTask = new Runnable() {
        @Override
        public void run() {
            if (state != RUNNING) {
                // 这里 return 之后循环就断了。打出来才能知道是被谁停的。
                android.util.Log.w("TrackCore", "tick halt: state=" + state
                        + " moved=" + (long) moved + " targetLen=" + targetLen);
                return;
            }
            // 长跑降频：这个周期决定本次调度间隔和 dt 限幅，
            // 一次取定，避免同一帧里前后用不同值。
            double effInterval = effectiveIntervalSec();
            long now = SystemClock.elapsedRealtime();
            if (lastTickMs == 0) {
                lastTickMs = now;
                handler.postDelayed(this, (long) (effInterval * 1000));
                return;
            }
            double dt = (now - lastTickMs) / 1000.0;
            lastTickMs = now;
            lastTickAt = now;

            // dt 限幅：系统把 handler 压后（ColorOS 省电、切后台）时，
            // dt 会突然变成好几秒，moved 一次跳过十几米，
            // 位置瞬移 —— 小程序按坐标算瞬时速度会直接爆表。
            // 超过 2 个周期就按正常周期算，宁可慢一点，也不要瞬移。
            double dtClip = effInterval * 2.0;
            if (dt > dtClip) dt = dtClip;
            if (dt < 0) dt = 0;

            curSpeed = speedAt(elapsedSec());
            moved += curSpeed * dt;

            // 每 20 次打一行，日志量可控但足以看出是否在推进
            if (++tickCount % 20 == 0) {
                android.util.Log.d("TrackCore", "tick #" + tickCount
                        + " moved=" + (long) moved + "/" + (long) targetLen
                        + " speed=" + String.format(java.util.Locale.US, "%.2f", curSpeed)
                        + " state=" + state);
            }

            if (moved >= targetLen) {
                moved = targetLen;
                emit();
                handler.removeCallbacks(this);
                state = IDLE;
                curSpeed = 0;
                for (Listener l : new ArrayList<Listener>(listeners)) l.onFinished();
                return;
            }
            emit();
            handler.postDelayed(this, (long) (effInterval * 1000));
        }
    };

    private void emit() {
        Point p = pointAt(moved);
        if (p != null && ctx != null) {
            // 用前方 8 米处的点算航向，让地图上的方向箭头跟着弯道转
            Point ahead = pointAt(moved + 8.0);
            if (ahead != null) {
                double nb = bearingOf(p, ahead);
                double diff = ((nb - curBearing + 540.0) % 360.0) - 180.0;
                curBearing = (curBearing + diff * 0.35 + 360.0) % 360.0;
            }

            Intent i = new Intent(ACTION_MOCK);
            i.setPackage(ctx.getPackageName());
            i.putExtra("lat", String.valueOf(p.lat));
            i.putExtra("lng", String.valueOf(p.lon));
            i.putExtra("alt", String.valueOf(altitude));
            i.putExtra("speed", String.valueOf(curSpeed));
            i.putExtra("acc", String.valueOf(accuracy));
            i.putExtra("bea", String.valueOf(curBearing));
            ctx.sendBroadcast(i);
        }
        if (++saveTick % 20 == 0) persist();
        if (!listeners.isEmpty()) {
            double prog = targetLen > 0 ? moved / targetLen : 0;
            if (prog > 1) prog = 1;
            // 快照当前值再投递：tick 线程会继续改 moved/curSpeed，
            // 直接读字段会让 UI 拿到一半新一半旧的数据。
            final double snapMoved = moved;
            final double snapElapsed = elapsedSec();
            final double snapProg = prog;
            final double snapSpeed = curSpeed;
            mainHandler.post(new Runnable() {
                @Override public void run() {
                    // Listener 实现在 Activity / WidgetService 里，全是 UI 操作，
                    // 必须回到主线程执行，否则 CalledFromWrongThreadException。
                    for (Listener l : new ArrayList<Listener>(listeners)) {
                        try {
                            l.onTick(snapMoved, snapElapsed, 0, snapProg, snapSpeed);
                        } catch (Throwable e) {
                            android.util.Log.w("TrackCore",
                                    "listener onTick failed: " + e.getMessage());
                        }
                    }
                }
            });
        }
    }

    /** 把进度存盘，进程被杀后能接着跑 */
    private void persist() {
        if (ctx == null || state != RUNNING) return;
        try {
            ctx.getSharedPreferences(SP_RUN, 0).edit()
                    .putLong(K_STARTED, startedAtMs)
                    .putFloat(K_MOVED, (float) moved)
                    .putLong(K_SAVED, System.currentTimeMillis())
                    .putFloat(K_TARGET, (float) targetLen)
                    .apply();
        } catch (Exception ignored) { }
    }

    private void clearPersist() {
        if (ctx == null) return;
        try {
            ctx.getSharedPreferences(SP_RUN, 0).edit().clear().apply();
        } catch (Exception ignored) { }
    }

    /** 服务被系统重启后调用：若 3 分钟内有未完成的进度，接着跑 */
    public boolean resumeIfPossible() {
        if (ctx == null || pts.size() < 2) return false;
        if (state != IDLE) return false;
        try {
            android.content.SharedPreferences sp = ctx.getSharedPreferences(SP_RUN, 0);
            long saved = sp.getLong(K_SAVED, 0);
            if (saved <= 0 || System.currentTimeMillis() - saved > 3 * 60 * 1000L) return false;
            float m = sp.getFloat(K_MOVED, 0);
            long st = sp.getLong(K_STARTED, 0);
            if (st <= 0 || m <= 0) return false;
            moved = m;
            startedAtMs = st;
            pausedMs = 0;
            pauseAtMs = 0;
            lastTickMs = 0;
            state = RUNNING;
            handler.removeCallbacks(tickTask);
            handler.post(tickTask);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public Point pointAt(double dist) {
        if (pts.size() < 2) return null;
        double d = dist % pathLen;
        if (d < 0) d = 0;

        // 边界必须取两者较小的那个：
        // 原来用 cum.size() 作循环条件，却用 i 索引 pts，
        // cum 比 pts 多一个元素时（KML 累计距离数组常带闭合点），
        // 走到路径末端就 pts.get(i) 越界 —— 跑完一圈必崩。
        int n = Math.min(cum.size(), pts.size());
        if (n < 2) return pts.get(0);

        for (int i = 1; i < n; i++) {
            if (cum.get(i) >= d) {
                double seg = cum.get(i) - cum.get(i - 1);
                double k = seg > 0 ? (d - cum.get(i - 1)) / seg : 0;
                if (k < 0) k = 0;
                if (k > 1) k = 1;
                Point a = pts.get(i - 1);
                Point b = pts.get(i);
                return new Point(a.lat + k * (b.lat - a.lat), a.lon + k * (b.lon - a.lon));
            }
        }
        // 循环没命中：d 可能落在闭合段（最后一个点 → 起点）里。
        // 这段的长度被记在 cum[n]（n = pts.size()），但 pts 里没有对应的第 n 个点，
        // 所以上面的 for 永远覆盖不到它。不单独处理的话，
        // 每圈末尾这段位置会卡在最后一个点上不动，越过 pathLen 后直接跳回起点。
        if (n < cum.size()) {
            double segStart = cum.get(n - 1);
            double segEnd = cum.get(n);
            double seg = segEnd - segStart;
            if (seg > 1e-6 && d >= segStart) {
                double k = (d - segStart) / seg;
                if (k < 0) k = 0;
                if (k > 1) k = 1;
                Point a = pts.get(n - 1);
                Point b = pts.get(0);
                return new Point(a.lat + k * (b.lat - a.lat),
                                 a.lon + k * (b.lon - a.lon));
            }
        }

        // 兜底：正常情况不会到这里
        return pts.get(n - 1);
    }

    /**
     * 释放 tick 线程。
     * 注意：TrackCore 是单例，随进程存活，正常情况下【不要】调用它 ——
     * quitSafely 之后 handler 会丢弃所有消息，再开跑就永远起不来。
     * 保留这个方法只是给测试或彻底退出时用。
     */
    public void shutdown() {
        try {
            handler.removeCallbacksAndMessages(null);
            tickThread.quitSafely();
        } catch (Throwable ignored) { }
    }
}
