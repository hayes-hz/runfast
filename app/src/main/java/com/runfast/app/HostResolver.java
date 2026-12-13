package com.runfast.app;

import android.content.Context;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.Intent;
import android.net.Uri;
import android.util.Log;

import java.util.List;

/**
 * 目标应用入口解析。
 *
 * 作用：不去硬编码第三方应用的内部类名，而是向系统询问——
 * 「这个包在处理 NFC 发现型 Intent 时，注册了哪些入口」。
 * 拿到之后挑一个合适的用。
 *
 * 这样即使对方改了类名，只要还注册着，逻辑就还能工作。
 */
public final class HostResolver {

    private static final String TAG = "HostResolver";

    /** 缓存，避免每次点击都查一遍系统 */
    private static String cachedPkg;
    private static String cachedEntry;

    private HostResolver() { }

    /**
     * 询问系统：这个包里，哪个 Activity 承接"发现型"Intent。
     * 查不到返回 null，由调用方决定要不要退回不指定组件的写法。
     */
    public static String entryActivityOf(Context ctx, String pkg) {
        if (pkg == null || pkg.isEmpty() || ctx == null) return null;
        if (pkg.equals(cachedPkg) && cachedEntry != null) return cachedEntry;

        String found = queryEntry(ctx, pkg);
        if (found != null) {
            cachedPkg = pkg;
            cachedEntry = found;
        }
        return found;
    }

    private static String queryEntry(Context ctx, String pkg) {
        try {
            // 用一个占位链接去问系统：谁处理 https 的发现型 Intent
            Intent probe = new Intent(android.nfc.NfcAdapter.ACTION_NDEF_DISCOVERED);
            probe.setData(Uri.parse("https://example.com/"));
            probe.setPackage(pkg);

            PackageManager pm = ctx.getPackageManager();
            if (pm == null) return null;

            List<ResolveInfo> list = pm.queryIntentActivities(probe, 0);
            for (ResolveInfo ri : list) {
                if (ri.activityInfo == null) continue;
                if (!pkg.equals(ri.activityInfo.packageName)) continue;
                String name = ri.activityInfo.name;
                if (name != null && !name.isEmpty()) {
                    Log.i(TAG, "entry found via system: " + name);
                    return name;
                }
            }
        } catch (Throwable e) {
            Log.w(TAG, "queryEntry failed: " + e.getMessage());
        }
        return null;
    }

}
