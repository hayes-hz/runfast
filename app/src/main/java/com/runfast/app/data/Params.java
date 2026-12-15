package com.runfast.app.data;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 跑步参数。
 *
 * 对外只暴露语义字段（配速用秒、距离用公里），
 * 单位换算收在本类里，界面和引擎都不用关心。
 *
 * 持久化到 SharedPreferences，读写都是整体覆盖，不做局部合并——
 * 参数之间没有依赖关系，全量覆盖最不容易出错。
 */
public final class Params {

    private static final String FILE = "run_params";

    /**
     * 配速，秒/公里。默认 10'06" = 606 秒（1.65 m/s）。
     *
     * 取这个值不是随手定的：学校要求最慢 11'00"（660 秒），
     * 而配速又必须和真实能摇出的步频凑出合理步幅，
     * 所以只能落在 11'00" 和「步幅不过大」之间那块窄缝里。
     * 606 秒对应 1.65 m/s，配 86 步/分正好 1.15 米步幅。
     */
    public double paceSec = 606;

    /** 目标距离，公里。0 表示跑满一圈 */
    public double targetKm = 0;

    /**
     * 变速幅度，百分比。
     *
     * 默认 3。
     *
     * 0 是彻底匀速，速度标准差为 0——这是最容易被看出是软件的特征，
     * 真人跑步的逐秒速度一定在抖。lepao-run 那套参数给的是 ±6%，
     * 并说明要过一阶低通（0.6/0.4）模拟加减速惯性。
     *
     * 这里给 3 是折中：既脱离「一平到底」，又不至于让配速曲线
     * 摆动到触发分段异常（历史上 15% 时被判过异常，5 以内是安全区）。
     */
    public int variationPct = 3;

    /**
     * 广播间隔，秒。默认 1.0。
     *
     * 以前默认 0.3（3.3 个点/秒）。支付宝小程序每收到一个点都在主线程
     * 重绘整条轨迹，两小时后点数上万，单次重绘超过 5 秒 → ANR → 进程被杀。
     * 默认改 1.0，点数降到 1/3；跑得越久 TrackCore 还会继续降频。
     */
    public double intervalSec = 1.0;

    /** 注入间隔的最小值，防止被填成 0 或负数 */
    public static final double INTERVAL_MIN_SEC = 0.2;
    /** 注入间隔的最大值 */
    public static final double INTERVAL_MAX_SEC = 10.0;

    /** 海拔，米 */
    public double altitude = 20;

    /**
     * 精度，米。默认 0，与最初版一致。
     *
     * 这个值决定了客户端信不信两次定位之间的位移：
     * 每 tick 位移约 0.75 米，精度标 8 米时，位移完全淹没在误差里，
     * 客户端会当作「没动」，速度算不出来，步频也就成了 0。
     * 标 0 米则是精确观测。
     */
    public double accuracy = 0;

    /** 上次用的路线名，启动时按它恢复选择。空串表示没记录 */
    public String trackName = "";

    /** 上次用的圈数 */
    public int reps = 1;

    /** 上次加载的路线来源（内置路线 / 文件名） */
    public String sourceLabel = "";

    /** 配速上限 / 下限（秒），用于输入校验 */
    public static final int PACE_MIN_SEC = 180;   // 3'00"
    public static final int PACE_MAX_SEC = 900;   // 15'00"

    /**
     * 手摇/传感器实际能产生的步频，步/分。0 表示不管。
     *
     * 这个字段存在的唯一目的，是让「配速」和「步频」互相自洽。
     * 系统判定作弊不是单独看步频，而是看两者推出的步幅：
     *
     *     步幅 = 速度 / (步频 / 60)
     *
     * 步频 61、配速 6'13" 时步幅是 2.65 米，等于每步跨三米，
     * 系统直接判「步频数据异常」。真人步幅只有 0.8~1.2 米。
     *
     * 所以配速不能随便填，必须和真实摇出来的步频配套。
     */
    /**
     * 默认 86。
     *
     * 配 606 秒配速（1.65 m/s）时步幅 1.15 米，正好是真人典型值。
     * 这个数字同时也是手摇最容易维持的区间——比 100 省力，又高于
     * 「配速 11'00" 时步幅不越界」所需的 70 步下限。
     */
    public int stepSpm = 86;

    /** 步幅合理区间（米），超出说明配速与步频脱钩 */
    public static final double STRIDE_MIN_M = 0.70;
    public static final double STRIDE_MAX_M = 1.30;

    /**
     * 真人典型步幅，米。
     *
     * 来自 lepao-run 的 stride_m = 1.15，那套参数是按真人行为模型标定的。
     * 注意这个值不等于「合法区间中点」1.0——1.15 才是真实跑步的样子，
     * 1.0 只是容错区间的几何中心。反推配速时应该用 1.15。
     */
    public static final double STRIDE_TYPICAL_M = 1.15;

    // ---------------- 学校规则（南宁师范大学 · 阳光跑） ----------------
    //
    // 这些数字不是猜的，来自小程序「计划详情」页原文：
    //
    //     单次最低里程   1.5 公里
    //     单日最高次数   1 次
    //     单次最高配速   3'00" /公里   （不能比这更快）
    //     单次最慢配速   11'00" /公里  （不能比这更慢）
    //     单次最高步频   250 步/分
    //     单次最低步频   60 步/分
    //     跑中认证       0.5-0.8 公里之间需要再次完成认证
    //     中途暂停       允许

    /** 单次最低里程，公里 */
    public static final double RULE_MIN_KM = 1.5;
    /** 单次最高配速（秒/公里），比你跑得快就无效 */
    public static final int RULE_PACE_FASTEST_SEC = 180;    // 3'00"
    /** 单次最慢配速（秒/公里），比你跑得慢就无效 */
    public static final int RULE_PACE_SLOWEST_SEC = 660;    // 11'00"
    /** 学校允许的步频区间 */
    public static final int RULE_SPM_MIN = 60;
    public static final int RULE_SPM_MAX = 250;
    /** 跑中人脸认证的里程区间，公里 */
    public static final double RULE_FACE_FROM_KM = 0.5;
    public static final double RULE_FACE_TO_KM = 0.8;

    /**
     * 步频输入的可填范围 = 学校规则范围。
     *
     * 之前写 40~300 是抄通用值，但学校实际只认 60~250：
     * 填 40 会被判步频过低，填 300 会被判过高，两种都白跑。
     * 输入框直接按学校区间卡住，用户填不进无效值。
     */
    public static final int SPM_MIN = RULE_SPM_MIN;
    public static final int SPM_MAX = RULE_SPM_MAX;

    /** 当前步幅（米）。步频未填时返回 0 */
    public double strideM() {
        if (stepSpm < SPM_MIN) return 0;
        return speedMps() / (stepSpm / 60.0);
    }

    /** 步幅是否落在真人区间 */
    public boolean strideValid() {
        double s = strideM();
        return s >= STRIDE_MIN_M && s <= STRIDE_MAX_M;
    }

    /**
     * 给定步频，反推出让步幅落在区间中值的配速（秒/公里）。
     *
     * 取中值 1.0 米不是偷懒——它是真人跑步的典型步幅，
     * 同时也是 0.7~1.3 这个区间的几何中心，两侧余量最大。
     */
    public static double paceForSpm(int spm) {
        if (spm < SPM_MIN) return 0;
        double speed = spm / 60.0 * STRIDE_TYPICAL_M;
        return 1000.0 / speed;
    }

    /** 速度（米/秒），由配速换算 */
    public double speedMps() {
        if (paceSec < 1) return 3.0;
        return 1000.0 / paceSec;
    }

    /** 变速幅度的小数形式 */
    public double variationRatio() {
        return Math.max(0, Math.min(100, variationPct)) / 100.0;
    }

    /** 配速是否在合理区间 */
    public boolean paceValid() {
        return paceSec >= PACE_MIN_SEC && paceSec <= PACE_MAX_SEC;
    }

    /** 把配速夹到合法区间 */
    public Params clampPace() {
        if (paceSec < PACE_MIN_SEC) paceSec = PACE_MIN_SEC;
        if (paceSec > PACE_MAX_SEC) paceSec = PACE_MAX_SEC;
        return this;
    }

    /** 配速格式化：340 -> 5'40 */
    public static String formatPace(double sec) {
        int s = (int) Math.round(sec);
        if (s <= 0) return "--'--\"";
        return String.format("%d'%02d\"", s / 60, s % 60);
    }

    /** 解析配速文本：支持 5'40 / 5:40 / 340 */
    public static double parsePace(String text) {
        if (text == null) return 0;
        String t = text.trim()
                .replace('"', ' ')
                .replace("'", " ")
                .replace(":", " ")
                .replace("’", " ")
                .replace("′", " ")
                .replace("″", " ");
        String[] parts = t.split("\\s+");

        try {
            if (parts.length >= 2) {
                int min = Integer.parseInt(parts[0]);
                int sec = Integer.parseInt(parts[1]);
                return min * 60 + sec;
            }
            double v = Double.parseDouble(parts[0]);
            // 小于 30 的当"分钟"看，否则当"秒"
            return v < 30 ? v * 60 : v;
        } catch (Throwable e) {
            return 0;
        }
    }

    // ==================== 持久化 ====================

    public Params copy() {
        Params p = new Params();
        p.paceSec = paceSec;
        p.stepSpm = stepSpm;
        p.targetKm = targetKm;
        p.variationPct = variationPct;
        p.intervalSec = intervalSec;
        p.altitude = altitude;
        p.accuracy = accuracy;
        p.trackName = trackName;
        p.reps = reps;
        p.sourceLabel = sourceLabel;
        return p;
    }

    public void save(Context ctx) {
        if (ctx == null) return;
        try {
            prefs(ctx).edit()
                    .putLong("pace", Math.round(paceSec))
                    .putInt("stepSpm", stepSpm)
                    .putLong("target", Double.doubleToLongBits(targetKm))
                    .putInt("variation", variationPct)
                    .putLong("interval", Double.doubleToLongBits(intervalSec))
                    .putLong("altitude", Double.doubleToLongBits(altitude))
                    .putLong("accuracy", Double.doubleToLongBits(accuracy))
                    .putString("trackName", trackName == null ? "" : trackName)
                    .putInt("reps", reps)
                    .putString("sourceLabel", sourceLabel == null ? "" : sourceLabel)
                    .apply();
        } catch (Throwable ignored) { }
    }

    public static Params load(Context ctx) {
        Params p = new Params();
        if (ctx == null) return p;
        try {
            SharedPreferences sp = prefs(ctx);
            p.paceSec = sp.getLong("pace", 340);
            p.stepSpm = sp.getInt("stepSpm", 0);
            p.targetKm = Double.longBitsToDouble(sp.getLong("target", Double.doubleToLongBits(0)));
            p.variationPct = sp.getInt("variation", 0);
              p.intervalSec = Double.longBitsToDouble(sp.getLong("interval", Double.doubleToLongBits(1.0)));
              // 一次性迁移：老版本默认存的是 0.3，2 小时把小程序拖到 ANR。
              // 只改一次，之后用户自己愿意改回去就随他。
              if (!sp.getBoolean("intervalV2", false)) {
                  if (p.intervalSec < 1.0) p.intervalSec = 1.0;
                  sp.edit()
                          .putBoolean("intervalV2", true)
                          .putLong("interval", Double.doubleToLongBits(p.intervalSec))
                          .apply();
              }
            p.altitude = Double.longBitsToDouble(sp.getLong("altitude", Double.doubleToLongBits(20)));
            p.accuracy = Double.longBitsToDouble(sp.getLong("accuracy", Double.doubleToLongBits(0)));
            p.trackName = sp.getString("trackName", "");
            p.reps = sp.getInt("reps", 1);
            p.sourceLabel = sp.getString("sourceLabel", "");
        } catch (Throwable ignored) { }
        return p.clampPace();
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }
}
