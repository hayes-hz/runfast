package com.runfast.app.util;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;

/**
 * 实时步态自检。
 *
 * 算法移植自 campus-run-miniapp 的 core/step-detector.js，参数逐项照搬：
 *
 *   gravityAlpha        0.95   重力低通滤波系数
 *   peakThresholdG      0.1    峰值阈值（0.98 m/s²）
 *   releaseThresholdG   0.02   回落阈值，低于它才重新待命
 *   minStepIntervalMs   220    最快 272 步/分
 *   maxStepIntervalMs   1500   最慢 40 步/分
 *   cadenceWindow       6      滑窗里留 6 个候选步
 *   requiredIntervals   3      连续 3 个间隔合规才计入
 *   maxIntervalVariation 0.4   间隔变异系数上限
 *
 * 为什么要它：这套阈值解释了本机全部实测现象——转子马达只抖出 0.035 m/s²
 * （远低于 0.1g）、抖腿是正弦波（dynamic 平缓）、手摇 0.985 秒能过（尖峰 24 m/s²）。
 * 把算法搬进来，用户跑步时就能当场看到自己摇得够不够，不用再靠 adb 抓 dumpsys。
 *
 * 注意这是「自检工具」，不是「伪造工具」：它只读传感器、只做统计，
 * 不写任何数据。真正被支付宝采信的还是手机自己产生的加速度。
 */
public final class StepMonitor {

    private static final String TAG = "StepMonitor";

    // ---- 与 step-detector.js 完全一致的默认参数 ----
    private static final double GRAVITY_ALPHA = 0.95;
    private static final double PEAK_THRESHOLD_G = 0.1;      // 单位：g
    private static final double RELEASE_THRESHOLD_G = 0.02;
    private static final long MIN_STEP_INTERVAL_MS = 220L;
    private static final long MAX_STEP_INTERVAL_MS = 1500L;
    private static final int CADENCE_WINDOW = 6;
    private static final int REQUIRED_INTERVALS = 3;
    private static final double MAX_INTERVAL_VARIATION = 0.4;

    /** 1g 对应的加速度，安卓加速度计单位就是 m/s² */
    private static final double G = 9.80665;

    private static StepMonitor instance;

    public static synchronized StepMonitor get(Context ctx) {
        if (instance == null) instance = new StepMonitor();
        return instance;
    }

    private StepMonitor() { }

    /** 一个候选步。counted 标记对齐 step-detector.js：同一个候选只允许被计一次 */
    private static final class Candidate {
        final long timestamp;
        boolean counted = false;

        Candidate(long timestamp) { this.timestamp = timestamp; }
    }

    // ---- 状态 ----
    private SensorManager sensorMgr;
    private Sensor accel;
    private boolean running = false;

    private Double gravity = null;          // null 表示还没初始化的基线
    private boolean armed = true;
    private final List<Candidate> candidates = new ArrayList<Candidate>();
    private long stepCount = 0;
    private int cadence = 0;
    private float motionConfidence = 0f;
    private long lastStepAt = 0;
    private long lastSampleAt = 0;

    /** 订阅者：拿实时回调做界面刷新 */
    public interface Listener {
        void onStepStats(long count, int cadence, float confidence);
    }

    private Listener listener;

    public void setListener(Listener l) { this.listener = l; }

    // ---- 对外只读状态 ----
    public synchronized long getStepCount() { return stepCount; }
    public synchronized int getCadence() { return cadence; }
    public synchronized float getConfidence() { return motionConfidence; }
    public synchronized boolean isRunning() { return running; }

    /** 最近一次采样距今多久（毫秒）。用来判断传感器是不是被系统停了 */
    public synchronized long idleMs() {
        return lastSampleAt == 0 ? Long.MAX_VALUE
                : android.os.SystemClock.elapsedRealtime() - lastSampleAt;
    }

    /**
     * 开始监听。SENSOR_DELAY_GAME 约 50Hz，正好对上算法假设的采样密度；
     * 用 UI 档（15Hz）会漏掉尖峰，导致 dynamic 峰值被平滑掉。
     */
    public synchronized boolean start(Context ctx) {
        if (running) return true;
        try {
            if (sensorMgr == null) {
                sensorMgr = (SensorManager) ctx.getApplicationContext()
                        .getSystemService(Context.SENSOR_SERVICE);
            }
            if (sensorMgr == null) return false;
            if (accel == null) {
                accel = sensorMgr.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            }
            if (accel == null) {
                Log.w(TAG, "no accelerometer");
                return false;
            }
            reset();
            // 用最细的档位：GAME(50Hz) 在部分机型会被降频，这里直接要 FASTEST
            boolean ok = sensorMgr.registerListener(inner, accel, SensorManager.SENSOR_DELAY_GAME);
            running = ok;
            return ok;
        } catch (Throwable e) {
            Log.w(TAG, "start failed: " + e.getMessage());
            running = false;
            return false;
        }
    }

    public synchronized void stop(Context ctx) {
        try {
            if (sensorMgr != null) sensorMgr.unregisterListener(inner);
        } catch (Throwable ignored) { }
        running = false;
    }

    public synchronized void reset() {
        gravity = null;
        armed = true;
        candidates.clear();
        stepCount = 0;
        cadence = 0;
        motionConfidence = 0f;
        lastStepAt = 0;
    }

    private final SensorEventListener inner = new SensorEventListener() {
        @Override public void onSensorChanged(SensorEvent e) {
            if (e.sensor.getType() != Sensor.TYPE_ACCELEROMETER) return;
            if (e.values.length < 3) return;
            addSample(e.values[0], e.values[1], e.values[2],
                    android.os.SystemClock.elapsedRealtime());
        }
        @Override public void onAccuracyChanged(Sensor s, int a) { }
    };

    // ---------------- 核心算法 ----------------

    private synchronized void addSample(double x, double y, double z, long timestamp) {
        lastSampleAt = timestamp;

        double mag = Math.sqrt(x * x + y * y + z * z);
        if (gravity == null) {
            gravity = mag;
            return;
        }

        // 动态分量以 g 为单位和阈值比较，阈值表里写的都是 g
        double dynamicG = (mag - gravity) / G;
        double peakG = PEAK_THRESHOLD_G;
        double releaseG = RELEASE_THRESHOLD_G;

        if (dynamicG > peakG && armed) {
            armed = false;
            registerCandidate(timestamp);
        } else if (dynamicG < releaseG) {
            armed = true;
        }

        gravity = gravity * GRAVITY_ALPHA + mag * (1 - GRAVITY_ALPHA);
    }

    private void registerCandidate(long timestamp) {
        if (!candidates.isEmpty()) {
            long prev = candidates.get(candidates.size() - 1).timestamp;
            long interval = timestamp - prev;
            if (interval < MIN_STEP_INTERVAL_MS || interval > MAX_STEP_INTERVAL_MS) {
                // 间隔不合法的这一步作废，并且清空窗口——节奏断了就从头数
                candidates.clear();
                motionConfidence = 0f;
            }
        }

        candidates.add(new Candidate(timestamp));
        while (candidates.size() > CADENCE_WINDOW) {
            candidates.remove(0);
        }

        if (candidates.size() < REQUIRED_INTERVALS + 1) return;

        double sum = 0;
        int n = candidates.size() - 1;
        for (int i = 1; i < candidates.size(); i++) {
            sum += (candidates.get(i).timestamp - candidates.get(i - 1).timestamp);
        }
        double mean = sum / n;
        if (mean <= 0) return;

        double variance = 0;
        for (int i = 1; i < candidates.size(); i++) {
            double d = (candidates.get(i).timestamp - candidates.get(i - 1).timestamp) - mean;
            variance += d * d;
        }
        variance /= n;
        double variation = Math.sqrt(variance) / mean;

        motionConfidence = (float) Math.max(0, Math.min(1, 1 - variation));

        // 节奏太乱就不认这一批，避免"乱晃也算步"
        if (variation > MAX_INTERVAL_VARIATION) return;

        /*
         * 每个候选步只累加一次。
         *
         * 旧写法是 stepCount += candidates.size()：窗口满之后每来一个候选点
         * 就把整个窗口（4-6 个）重新加一遍，步数会成倍虚高。
         * 这里对齐 step-detector.js 的 counted 标记语义——只有还没被计过的
         * 候选才 +1，窗口里的老候选不会被重复计入。
         */
        for (int i = 0; i < candidates.size(); i++) {
            Candidate c = candidates.get(i);
            if (!c.counted) {
                c.counted = true;
                stepCount += 1;
            }
        }
        cadence = (int) Math.round(60000.0 / mean);
        lastStepAt = timestamp;

        Listener l = listener;
        if (l != null) {
            try {
                l.onStepStats(stepCount, cadence, motionConfidence);
            } catch (Throwable ignored) { }
        }
    }

    /**
     * 一句话结论，给界面直接用。
     *
     * 判定顺序刻意模仿真人教练：先说"有没有在动"，再说"节奏稳不稳"，
     * 最后才给数字。用户最想知道的是"我这样摇算不算数"。
     */
    public synchronized String verdict(int targetSpm) {
        if (!running) return "未开启";
        if (idleMs() > 3000) return "传感器无数据";
        if (cadence == 0) return "还没检测到步态，加大摆动幅度";
        if (motionConfidence < 0.5f) return "节奏不稳，" + cadence + " 步/分（可能不被计入）";
        if (targetSpm > 0) {
            int diff = cadence - targetSpm;
            if (Math.abs(diff) <= Math.max(5, targetSpm / 10)) {
                return cadence + " 步/分 · 达标";
            }
            return cadence + " 步/分 · " + (diff > 0 ? "偏快" : "偏慢")
                    + "，目标 " + targetSpm;
        }
        return cadence + " 步/分";
    }
}
