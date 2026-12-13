package com.runfast.app.util;

import android.content.Context;
import android.os.Build;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.util.Log;

/**
 * 用振动马达伪造步频。
 *
 * 思路：加速度计分不清「人在跑」和「马达在抖」——两者都是周期性加速度。
 * 手机平放桌上，马达每 300ms 敲一下，加速度计上就是一条 3Hz 的方波，
 * 计步算法看到的就是"一步"。
 *
 * 局限（必须说清楚）：
 *   - 振动方向垂直于机身，很多算法会按重力方向做投影后过滤竖直冲击，
 *     能不能被识别取决于具体实现，得实测
 *   - 手机放硬桌面比放软垫效果好；套厚壳会削弱
 *   - 频率要贴近真人（160~190 步/分），太高太低都不像
 *
 * 这是「让手机自己动」，不是伪造传感器读数 —— 后者需要 MANAGE_SENSORS，
 * 是 signature|privileged 权限，普通应用和无 root 的 shell 都拿不到。
 */
public final class StepVibrator {

    private static final String TAG = "StepVibrator";

    /** 每步震动持续时长，毫秒。太短马达起不来，太长会连成一片 */
    private static final int PULSE_MS = 45;

    private static Vibrator vib;
    private static boolean running = false;
    private static int currentSpm = 180;

    private StepVibrator() { }

    private static Vibrator get(Context ctx) {
        if (vib != null) return vib;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                VibratorManager vm = (VibratorManager)
                        ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
                if (vm != null) vib = vm.getDefaultVibrator();
            } else {
                vib = (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE);
            }
        } catch (Throwable e) {
            Log.w(TAG, "get vibrator failed: " + e.getMessage());
        }
        return vib;
    }

    public static boolean isSupported(Context ctx) {
        Vibrator v = get(ctx);
        return v != null && v.hasVibrator();
    }

    public static boolean isRunning() { return running; }

    public static int getSpm() { return currentSpm; }

    /**
     * 开始模拟。stepsPerMin 建议 160~190，超出范围会被夹到 [120, 220]。
     */
    public static boolean start(Context ctx, int stepsPerMin) {
        Vibrator v = get(ctx);
        if (v == null || !v.hasVibrator()) {
            Log.w(TAG, "no vibrator");
            return false;
        }
        if (stepsPerMin < 120) stepsPerMin = 120;
        if (stepsPerMin > 220) stepsPerMin = 220;
        currentSpm = stepsPerMin;

        int period = (int) Math.round(60000.0 / stepsPerMin);
        int gap = Math.max(20, period - PULSE_MS);

        // [0]=延迟, [1]=震, [2]=停, 然后循环
        long[] pattern = { 0, PULSE_MS, gap };

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                v.vibrate(VibrationEffect.createWaveform(pattern, 0));
            } else {
                v.vibrate(pattern, 0);
            }
            running = true;
            Log.i(TAG, "start spm=" + stepsPerMin + " period=" + period
                    + "ms pulse=" + PULSE_MS + "ms gap=" + gap + "ms");
            return true;
        } catch (Throwable e) {
            Log.w(TAG, "start failed: " + e.getMessage());
            running = false;
            return false;
        }
    }

    public static void stop(Context ctx) {
        Vibrator v = get(ctx);
        try {
            if (v != null) v.cancel();
        } catch (Throwable ignored) { }
        running = false;
        Log.i(TAG, "stop");
    }

    /** 改频率：先停再按新频率起 */
    public static void retune(Context ctx, int stepsPerMin) {
        if (!running) return;
        stop(ctx);
        start(ctx, stepsPerMin);
    }
}
