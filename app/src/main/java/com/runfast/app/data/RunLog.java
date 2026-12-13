package com.runfast.app.data;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 跑步记录。
 *
 * 存储形态：SharedPreferences 里放一个 JSON 数组，按时间倒序。
 * 容量上限 120 条，超出丢最旧的。
 *
 * 为什么不用数据库：
 *   记录量小（一学期几十条），JSON 足够；
 *   避免引入 Room / SQLite 的依赖和迁移成本。
 */
public final class RunLog {

    private static final String FILE = "run_log";
    private static final String KEY = "entries";
    private static final int MAX = 120;

    private RunLog() { }

    /** 一次完成的跑步 */
    public static final class Entry {
        public long time;        // 完成时刻（毫秒）
        public double km;        // 距离
        public long seconds;     // 用时
        public String route;     // 用的哪条路线

        public Entry() { }

        public Entry(long time, double km, long seconds, String route) {
            this.time = time;
            this.km = km;
            this.seconds = seconds;
            this.route = route;
        }

        /** 平均配速（秒/公里），距离过短返回 0 */
        public long paceSecPerKm() {
            if (km < 0.01) return 0;
            return Math.round(seconds / km);
        }
    }

    /** 追加一条 */
    public static void append(Context ctx, double km, long seconds, String route) {
        if (ctx == null) return;
        try {
            List<Entry> list = load(ctx);
            list.add(0, new Entry(System.currentTimeMillis(), km, seconds, route));
            while (list.size() > MAX) list.remove(list.size() - 1);
            persist(ctx, list);
        } catch (Throwable ignored) { }
    }

    /** 最近的若干条 */
    public static List<Entry> recent(Context ctx, int limit) {
        List<Entry> all = load(ctx);
        if (limit <= 0 || limit >= all.size()) return all;
        return new ArrayList<>(all.subList(0, limit));
    }

    /** 全部记录 */
    public static List<Entry> load(Context ctx) {
        List<Entry> out = new ArrayList<>();
        if (ctx == null) return out;
        try {
            String raw = prefs(ctx).getString(KEY, "");
            if (raw == null || raw.isEmpty()) return out;

            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Entry e = new Entry();
                e.time = o.optLong("t");
                e.km = o.optDouble("km", 0);
                e.seconds = o.optLong("s");
                e.route = o.optString("r", "");
                out.add(e);
            }
        } catch (Throwable ignored) { }
        return out;
    }

    /** 累计公里数 */
    public static double totalKm(Context ctx) {
        double sum = 0;
        for (Entry e : load(ctx)) sum += e.km;
        return sum;
    }

    /** 清空 */
    public static void clear(Context ctx) {
        if (ctx == null) return;
        try {
            prefs(ctx).edit().remove(KEY).apply();
        } catch (Throwable ignored) { }
    }

    private static void persist(Context ctx, List<Entry> list) {
        JSONArray arr = new JSONArray();
        for (Entry e : list) {
            JSONObject o = new JSONObject();
            try {
                o.put("t", e.time);
                o.put("km", e.km);
                o.put("s", e.seconds);
                o.put("r", e.route == null ? "" : e.route);
                arr.put(o);
            } catch (Throwable ignored) { }
        }
        prefs(ctx).edit().putString(KEY, arr.toString()).apply();
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }
}
