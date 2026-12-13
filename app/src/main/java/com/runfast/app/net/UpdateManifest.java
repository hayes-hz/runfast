package com.runfast.app.net;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 更新清单。
 *
 * 服务器上是一个小 JSON：
 * {
 *   "versionCode": 50,
 *   "versionName": "2.5.0",
 *   "url":  "主下载地址",
 *   "urls": ["备用1", "备用2"],     // 可选
 *   "changelog": "更新说明"
 * }
 *
 * 解析失败不抛异常，返回 null，由调用方决定提示什么。
 */
public final class UpdateManifest {

    private static final String TAG = "UpdateManifest";

    public final int versionCode;
    public final String versionName;
    public final String changelog;
    /** 所有下载地址，按优先级排列；至少一个 */
    public final List<String> downloadUrls;

    private UpdateManifest(int code, String name, String log, List<String> urls) {
        this.versionCode = code;
        this.versionName = name;
        this.changelog = log;
        this.downloadUrls = Collections.unmodifiableList(urls);
    }

    /** 是否有比当前更新的版本 */
    public boolean newerThan(int localCode) {
        return versionCode > localCode;
    }

    /** 主下载地址（第一个） */
    public String primaryUrl() {
        return downloadUrls.isEmpty() ? "" : downloadUrls.get(0);
    }

    /**
     * 解析 JSON 文本。
     * versionCode 缺失或非法时返回 null。
     */
    public static UpdateManifest parse(String json) {
        if (json == null || json.trim().isEmpty()) return null;

        try {
            JSONObject root = new JSONObject(json);

            int code = root.optInt("versionCode", 0);
            if (code <= 0) {
                Log.w(TAG, "versionCode missing");
                return null;
            }

            String name = root.optString("versionName", "");
            String log = root.optString("changelog", "");

            List<String> urls = new ArrayList<>();

            // 先收集 urls 数组
            JSONArray arr = root.optJSONArray("urls");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    String u = arr.optString(i, "");
                    if (u != null && !u.trim().isEmpty()) {
                        urls.add(u.trim());
                    }
                }
            }
            // 再补上单数 url（如果数组里没有）
            String single = root.optString("url", "");
            if (single != null && !single.trim().isEmpty()) {
                String s = single.trim();
                if (!urls.contains(s)) urls.add(0, s);
            }

            if (urls.isEmpty()) {
                Log.w(TAG, "no download url");
            }

            return new UpdateManifest(code, name, log, urls);
        } catch (Throwable e) {
            Log.w(TAG, "parse failed: " + e.getMessage());
            return null;
        }
    }
}
