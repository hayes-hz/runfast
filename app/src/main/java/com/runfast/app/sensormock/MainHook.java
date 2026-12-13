package com.runfast.app.sensormock;

import android.hardware.Sensor;
import android.os.SystemClock;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 步频模拟 —— LSPosed / Xposed 模块入口。
 *
 * 原理：
 *   所有传感器事件在到达 App 之前，都要经过
 *   android.hardware.SystemSensorManager$SensorEventQueue.dispatchSensorEvent(int handle, float[] values, ...)
 *   在 beforeHookedMethod 里直接改 float[]，App 拿到的就是改过的值。
 *
 *   这一步在目标 App 自己的进程里完成，比改系统设置、改定位都更底层——
 *   传感器数据在交给应用之前就被截住了。
 *
 * 为什么不照抄现成模块：
 *   MockSport-MD 那类实现给三轴各塞 0~1000 的随机数，模长在 0~1732 乱跳，
 *   而真实加速度计静止时模长恒为 9.8。任何计步算法第一步就是算模长，
 *   那种写法连第一关都过不去。
 *
 *   这里保留真实重力基线，只沿重力方向叠加合成的运动分量，
 *   所以三轴模长始终在 9.8±3 之间，物理上自洽。
 *
 * 波形参数来自对真人步态的逆向：
 *   主频   = 步频 / 60          （86 步/分 → 1.433 Hz）
 *   一次谐波幅度 2.6 m/s²       （脚落地的冲击）
 *   二次谐波幅度 0.9 m/s²，相位偏移 0.7
 *                              （蹬地后的反作用，让波形不是纯正弦）
 *   噪声   ±3%                  （传感器本身的抖动）
 *
 *   step-detector.js 那套算法要求：峰值 > 0.1g(0.98)、间隔 220~1500ms、
 *   6 个候选步的间隔变异 < 0.4。1.433Hz 的间隔是 698ms，落在窗口正中；
 *   幅度 3.5 m/s² 是阈值的 3.5 倍；频率恒定则变异接近 0。三个条件全满足。
 */
public class MainHook implements IXposedHookLoadPackage {

    private static final String TAG = "SensorMock";

    /** 目标步频，步/分。86 配 1.65 m/s 得步幅 1.15 米，正是真人典型值 */
    private static volatile float targetSpm = 86f;

    /** 是否启用。默认关，避免装上去就干扰其他 App */
    private static volatile boolean enabled = false;

    /** 只对这些包生效。空集合表示不限制（不建议） */
    private static final java.util.Set<String> TARGET_PKGS = new java.util.HashSet<>();

    static {
        // 支付宝
        TARGET_PKGS.add("com.eg.android.AlipayGphone");
        // 支付宝的容器运行时（部分机型上小程序跑在这个包里）
        TARGET_PKGS.add("com.alipay.mobile.android");
    }

    /** handle → 传感器类型。在 registerListener 里捕获，用来认出哪个 handle 是加速度计 */
    private static final Map<Integer, Integer> handleTypes = new ConcurrentHashMap<>();

    @Override
    public void handleLoadPackage(final XC_LoadPackage.LoadPackageParam lpparam) {
        if (!TARGET_PKGS.isEmpty() && !TARGET_PKGS.contains(lpparam.packageName)) {
            return;
        }
        XposedBridge.log(TAG + ": hooking " + lpparam.packageName);

        // ---- 1) 拦截注册，记下加速度计的 handle ----
        try {
            Class<?> ssm = XposedHelpers.findClassIfExists(
                    "android.hardware.SystemSensorManager", lpparam.classLoader);
            if (ssm != null) {
                XposedBridge.hookAllMethods(ssm, "registerListener", new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        // registerListener 的签名有多种重载，挨个参数找 Sensor 和监听器
                        Sensor sensor = null;
                        Object listener = null;
                        for (Object a : param.args) {
                            if (a instanceof Sensor) sensor = (Sensor) a;
                            else if (a != null && a.getClass().getName().contains("Listener")) listener = a;
                        }
                        if (sensor == null) return;
                        int type = sensor.getType();
                        if (type == Sensor.TYPE_ACCELEROMETER
                                || type == Sensor.TYPE_LINEAR_ACCELERATION
                                || type == Sensor.TYPE_GYROSCOPE) {
                            XposedBridge.log(TAG + ": registered type=" + type
                                    + " name=" + sensor.getName());
                        }
                    }
                });
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": registerListener hook failed: " + t);
        }

        // ---- 2) 拦截事件派发，改数值 ----
        try {
            Class<?> queue = XposedHelpers.findClassIfExists(
                    "android.hardware.SystemSensorManager$SensorEventQueue", lpparam.classLoader);
            if (queue == null) {
                XposedBridge.log(TAG + ": SensorEventQueue not found");
                return;
            }
            XposedBridge.hookAllMethods(queue, "dispatchSensorEvent", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    if (!enabled) return;
                    if (param.args.length < 3) return;
                    if (!(param.args[0] instanceof Integer)) return;
                    if (!(param.args[1] instanceof float[])) return;

                    int handle = (Integer) param.args[0];
                    float[] values = (float[]) param.args[1];
                    long ts = (param.args[2] instanceof Long) ? (Long) param.args[2]
                            : SystemClock.elapsedRealtimeNanos();

                    GaitSynth.apply(values, handle, ts, targetSpm);
                }
            });
            XposedBridge.log(TAG + ": dispatchSensorEvent hooked");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": dispatch hook failed: " + t);
        }
    }

    public static void setTargetSpm(float spm) {
        if (spm < 40f) spm = 40f;
        if (spm > 260f) spm = 260f;
        targetSpm = spm;
    }

    public static void setEnabled(boolean on) {
        enabled = on;
    }
}

