package com.runfast.app.util;

import android.app.AppOpsManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Process;
import android.provider.Settings;
import android.util.Log;

/**
 * 模拟位置授权守卫。
 *
 * Android 6+ 真正的门是 AppOps OP_MOCK_LOCATION，不是 Settings.Secure.mock_location。
 * 两者会不同步：Settings 里有包名、AppOps 却是 MODE_IGNORED，
 * 这时 setTestProviderLocation 静默丢弃、不抛异常 —— 表现就是"注入成功但蓝点不动"。
 *
 * 普通应用改不了 AppOps（需要 MANAGE_APP_OPS_MODES，signature|privileged），
 * 所以这里做的是：检测 → 给出一键可复制的 ADB 命令 / 跳转开发者选项。
 */
public final class MockGuard {

    private static final String TAG = "MockGuard";

    /** 一次性 ADB，执行后永久有效（重装/换机需重来） */
    public static final String ADB_CMD =
            "adb shell appops set com.runfast.app android:mock_location allow";

    private MockGuard() { }

    /** AppOps 是否明确允许写入模拟位置 */
    public static boolean isAllowed(Context ctx) {
        return checkMode(ctx) == AppOpsManager.MODE_ALLOWED;
    }

    /**
     * 读当前 AppOps 模式。
     * MODE_ALLOWED=0 / MODE_IGNORED=1 / MODE_ERRORED=2 / MODE_DEFAULT=3，异常返回 -99。
     */
    public static int checkMode(Context ctx) {
        try {
            AppOpsManager aom = (AppOpsManager)
                    ctx.getSystemService(Context.APP_OPS_SERVICE);
            if (aom == null) return -99;
            // unsafeCheckOpNoThrow 是 API 29+，minSdk 26 要留旧接口
            if (Build.VERSION.SDK_INT >= 29) {
                return aom.unsafeCheckOpNoThrow(
                        AppOpsManager.OPSTR_MOCK_LOCATION,
                        Process.myUid(), ctx.getPackageName());
            }
            return aom.checkOpNoThrow(
                    AppOpsManager.OPSTR_MOCK_LOCATION,
                    Process.myUid(), ctx.getPackageName());
        } catch (Throwable e) {
            Log.w(TAG, "checkMode failed: " + e.getMessage());
            return -99;
        }
    }

    /** 模式转可读文案 */
    public static String modeText(int mode) {
        switch (mode) {
            case AppOpsManager.MODE_ALLOWED:  return "允许";
            case AppOpsManager.MODE_IGNORED:  return "被忽略（写入会被丢弃）";
            case AppOpsManager.MODE_ERRORED:  return "拒绝";
            case AppOpsManager.MODE_DEFAULT:  return "默认（未明确授权）";
            default:                          return "未知(" + mode + ")";
        }
    }

    /** 复制 ADB 命令到剪贴板 */
    public static void copyAdbCommand(Context ctx) {
        try {
            ClipboardManager cm = (ClipboardManager)
                    ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("adb", ADB_CMD));
            }
        } catch (Throwable e) {
            Log.w(TAG, "copy failed: " + e.getMessage());
        }
    }

    /**
     * 跳开发者选项。ColorOS 对 android.settings.APPLICATION_DEVELOPMENT_SETTINGS
     * 支持较好；模拟位置那一页没有稳定的公开 action，所以落到开发者选项让用户自己点。
     */
    public static boolean openDevSettings(Context ctx) {
        String[] actions = {
                Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS,
                "com.android.settings.DevelopmentSettings",
                Settings.ACTION_SETTINGS,
        };
        for (String a : actions) {
            try {
                Intent i = new Intent(a);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                if (!(ctx instanceof android.app.Activity)) {
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                }
                ctx.startActivity(i);
                return true;
            } catch (Throwable ignored) { }
        }
        return false;
    }

    /** 本机是否装了 Shizuku（装了就能彻底免电脑） */
    public static boolean hasShizuku(Context ctx) {
        try {
            ctx.getPackageManager().getPackageInfo("moe.shizuku.privileged.api", 0);
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    /**
     * 若通过 Shizuku 授权的 shell 执行，可用的提权命令。
     * 界面里给愿意装 Shizuku 的用户一条更省事的路。
     */
    public static String shizukuHint() {
        return "装了 Shizuku 的话，在 Shizuku 里授权本应用后执行同一条 appops 命令即可，不用连电脑。";
    }
}
