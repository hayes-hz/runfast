package com.runfast.app;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.nfc.NdefMessage;
import android.nfc.NfcAdapter;
import android.os.Parcelable;
import android.text.TextUtils;
import android.util.Log;

/**
 * 卡片跳转器。
 *
 * 设计说明：
 *   物理碰卡时，系统的 NFC 控制器会组装一个"发现型"Intent 交给上层应用。
 *   本类的作用是在没有物理卡的情况下，按同样的协议形状组装一个等效的 Intent，
 *   交给目标应用去处理。
 *
 * 关于常量：
 *   - ANDROID_ACTION_DISCOVERED 是 Android SDK 的公开常量。
 *   - HOST_ENTRY_ACTIVITY 是通过系统中 ActivityManager 的启动日志观察到的
 *     目标组件名（公开可见的互操作信息，不属于任何项目源码）。
 *
 * 本实现为独立编写，仅遵循公开的组件间通信契约，不复制第三方项目代码。
 */
public final class CardLauncher {

    private static final String TAG = "CardLauncher";

    /** 系统 NFC 发现动作（Android SDK 常量） */
    private static final String ANDROID_ACTION_DISCOVERED = NfcAdapter.ACTION_NDEF_DISCOVERED;

    private CardLauncher() { }

    /** 一次跳转所需的全部参数 */
    public static final class Request {
        public String payload;        // 卡片里那条 URL
        public String hostPackage;    // 目标应用包名
        public byte[] uid;            // 卡片 UID（可空）
        public NdefMessage message;   // NDEF 内容（可空）

        public Request(String payload, String hostPackage) {
            this.payload = payload;
            this.hostPackage = hostPackage;
        }
    }

    /** 跳转结果 */
    public static final class Result {
        public final boolean started;
        public final String channel;   // 用了哪条通道
        public final String detail;    // 失败原因

        Result(boolean started, String channel, String detail) {
            this.started = started;
            this.channel = channel;
            this.detail = detail;
        }
    }

    /**
     * 主入口：按「发现型 → 视图型 → 裸链接」的顺序尝试。
     * 任何一条成功就返回，失败记下原因继续下一条。
     */
    public static Result launch(Context ctx, Request req) {
        if (req == null || TextUtils.isEmpty(req.payload)) {
            return new Result(false, null, "空请求");
        }

        // 通道一：发现型 Intent（最接近物理碰卡）
        Result r = tryDiscovery(ctx, req);
        if (r.started) return r;

        // 通道二：视图型 Intent（普通链接）
        Result r2 = tryView(ctx, req);
        if (r2.started) return r2;

        // 通道三：仅链接，让系统自己找承接方
        Result r3 = tryBareLink(ctx, req);
        if (r3.started) return r3;

        String why = "发现型:" + r.detail + " / 视图型:" + r2.detail + " / 裸链接:" + r3.detail;
        return new Result(false, null, why);
    }

    /** 通道一：发现型 Intent */
    private static Result tryDiscovery(Context ctx, Request req) {
        try {
            Intent it = new Intent(ANDROID_ACTION_DISCOVERED);
            it.setData(Uri.parse(req.payload));

            if (!TextUtils.isEmpty(req.hostPackage)) {
                it.setPackage(req.hostPackage);
                String entry = HostResolver.entryActivityOf(ctx, req.hostPackage);
                if (entry != null) {
                    it.setClassName(req.hostPackage, entry);
                }
            }
            // 不加 NEW_TASK：让目标应用留在当前任务栈，
            // 这样从它返回时能直接回到本应用的工具页，而不是回到首页
            attachCardData(it, req);

            ctx.startActivity(it);
            Log.i(TAG, "discovery ok");
            return new Result(true, "NFC", null);
        } catch (Throwable e) {
            Log.w(TAG, "discovery failed: " + e.getMessage());
            return new Result(false, "NFC", String.valueOf(e.getMessage()));
        }
    }

    /** 通道二：视图型 Intent */
    private static Result tryView(Context ctx, Request req) {
        try {
            Intent it = new Intent(Intent.ACTION_VIEW);
            it.setData(Uri.parse(req.payload));
            if (!TextUtils.isEmpty(req.hostPackage)) {
                it.setPackage(req.hostPackage);
            }
            attachCardData(it, req);

            ctx.startActivity(it);
            Log.i(TAG, "view ok");
            return new Result(true, "VIEW", null);
        } catch (Throwable e) {
            Log.w(TAG, "view failed: " + e.getMessage());
            return new Result(false, "VIEW", String.valueOf(e.getMessage()));
        }
    }

    /** 通道三：裸链接 */
    private static Result tryBareLink(Context ctx, Request req) {
        try {
            Intent it = Intent.parseUri(req.payload, 0);
            ctx.startActivity(it);
            Log.i(TAG, "bare ok");
            return new Result(true, "LINK", null);
        } catch (Throwable e) {
            Log.w(TAG, "bare failed: " + e.getMessage());
            return new Result(false, "LINK", String.valueOf(e.getMessage()));
        }
    }

    /** 把卡片侧的数据挂到 Intent 上 */
    private static void attachCardData(Intent it, Request req) {
        if (req.uid != null && req.uid.length > 0) {
            Object tag = SyntheticTag.build(req.uid);
            if (tag instanceof Parcelable) {
                it.putExtra(NfcAdapter.EXTRA_TAG, (Parcelable) tag);
            }
            it.putExtra(NfcAdapter.EXTRA_ID, req.uid);
        }
        if (req.message != null) {
            it.putExtra(NfcAdapter.EXTRA_NDEF_MESSAGES, new Parcelable[]{req.message});
        }
    }
}
