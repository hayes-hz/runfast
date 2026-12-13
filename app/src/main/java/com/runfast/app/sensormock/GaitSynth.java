package com.runfast.app.sensormock;

/**
 * 步态波形合成。
 *
 * 只有一个职责：给定当前时间戳和参考步频，算出该时刻三轴加速度应该是什么，
 * 写进 values 数组。
 *
 * 三条铁律（也是这个模块区别于那些玩具实现的地方）：
 *
 *   1. 保留重力基线
 *      真实加速度计三轴模长永远≈9.8（静止时）。改完必须还是 9.8±3，
 *      否则第一步算模长就露馅。做法是先算出原值的加权单位向量，
 *      再沿这个方向叠加运动分量——等价于"人站着不动，身体上下起伏"。
 *
 *   2. 叠加而不是覆盖
 *      手机怎么拿是随机的，重力在三个轴上的分量也是随机的。
 *      覆盖成固定值会在手机换姿势时出现跳变。
 *
 *   3. 频率必须对
 *      步频 86 → 1.433 Hz。频率错了，计步算法算出的就是别的步频，
 *      或者直接被 220~1500ms 的间隔窗口筛掉。
 *
 * 波形公式：
 *
 *   s(t) = A1·sin(2πft) + A2·sin(4πft + φ) + A3·sin(6πft + φ2)
 *
 *   A1 = 2.6  主谐波：脚落地的主冲击
 *   A2 = 0.9  二次谐波：蹬地反作用，让峰变尖（纯正弦会被当成振动）
 *   A3 = 0.35 三次谐波：让上升沿比下降沿陡，更像"冲击-衰减"
 *   φ  = 0.7, φ2 = -1.2
 *
 * 用三次谐波而不是随机噪声，是因为真人的步态是严格周期的，
 * 随机成分只占很小一部分。噪声另外按 ±3% 单独加。
 */
final class GaitSynth {

    private GaitSynth() { }

    private static final double TWO_PI = Math.PI * 2.0;

    /** 主谐波幅度，m/s² */
    private static final double A1 = 2.6;
    /** 二次谐波幅度 */
    private static final double A2 = 0.9;
    /** 三次谐波幅度 */
    private static final double A3 = 0.35;
    /** 二次谐波相位 */
    private static final double PHI2 = 0.7;
    /** 三次谐波相位 */
    private static final double PHI3 = -1.2;
    /** 噪声幅度，相对值 */
    private static final double NOISE = 0.03;

    /** 重力参考值 */
    private static final double G = 9.80665;

    /** 平滑后的当前步频，避免用户改参数时波形跳变 */
    private static double smoothSpm = 86.0;
    private static long lastTs = 0;

    /**
     * 原地修改 values。
     *
     * @param values 传感器原始值（float[]，长度通常 3）
     * @param handle 传感器句柄，仅用于日志
     * @param ts     事件时间戳（纳秒）
     * @param spm    目标步频（步/分）
     */
    static void apply(float[] values, int handle, long ts, float spm) {
        if (values == null || values.length < 3) return;

        // 步频平滑：每帧最多变化 2%，避免改参数瞬间波形台阶
        if (smoothSpm <= 0) smoothSpm = spm;
        smoothSpm += (spm - smoothSpm) * 0.02;

        double t = ts / 1e9;
        if (lastTs != 0 && ts < lastTs) {
            // 时间戳回退（重启或换传感器），重置相位基准
            lastTs = ts;
        }
        lastTs = ts;

        double freq = smoothSpm / 60.0;   // Hz

        // 三谐波合成
        double phase = TWO_PI * freq * t;
        double step = A1 * Math.sin(phase)
                    + A2 * Math.sin(2 * phase + PHI2)
                    + A3 * Math.sin(3 * phase + PHI3);

        // 3% 相对噪声。用相位做种子而不是 Random 实例，
        // 保证同一时刻重复调用结果一致（有些 App 会重复读）
        double noise = 1.0 + NOISE * pseudoNoise(ts + handle);
        step *= noise;

        double x = values[0];
        double y = values[1];
        double z = values[2];

        double mag = Math.sqrt(x * x + y * y + z * z);

        if (mag < 1e-3) {
            /*
             * 模长几乎是 0，说明这可能是"线性加速度"这类已经去掉重力的传感器，
             * 或者是刚上电还没读数。这种情况直接沿 Z 轴叠加（手机竖直握持的常见姿态），
             * 但不能加满幅，否则模长会从 0 直接跳到 3.8。
             */
            values[2] = (float) (z + step * 0.5);
            return;
        }

        /*
         * 沿重力方向叠加。
         *
         * 这是整个模块最关键的一行：
         * 单位向量 (x,y,z)/mag 表示重力方向，乘上 step 就是"沿重力方向的额外加速度"。
         * 人的身体在做上下起伏时，加速度正是沿着重力方向的。
         *
         * 如果反过来三轴各自加减，模长会乱跳，计步算法直接失效。
         */
        double ux = x / mag, uy = y / mag, uz = z / mag;
        values[0] = (float) (x + step * ux);
        values[1] = (float) (y + step * uy);
        values[2] = (float) (z + step * uz);
    }

    /**
     * 伪随机，范围 [-1, 1]。
     *
     * 不用 java.util.Random 是因为它是对象、有状态、非线程安全，
     * 而 dispatchSensorEvent 可能在不同线程上被调用。
     * 用时间戳做种子的整数散列，无状态、可复现。
     */
    private static double pseudoNoise(long seed) {
        long h = seed * 0x9E3779B97F4A7C15L;
        h ^= (h >>> 33);
        h *= 0xFF51AFD7ED558CCDL;
        h ^= (h >>> 33);
        // 取低 20 位映射到 [-1, 1]
        return ((h & 0xFFFFF) / (double) 0x7FFFF) - 1.0;
    }
}

