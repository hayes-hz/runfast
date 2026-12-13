package com.runfast.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** 跑步历史：每次跑完记一条，最多保留 100 条 */
public class RunLog {

    private static final String SP = "run_history";
    private static final String KEY = "list";
    private static final int MAX = 100;

    public static class Record {
        public long time;      // 完成时间戳
        public double km;      // 距离
        public long seconds;   // 用时
        public String track;   // 轨迹名
    }

    public static void add(Context ctx, double km, long seconds, String track) {
        try {
            List<Record> list = list(ctx);
            Record r = new Record();
            r.time = System.currentTimeMillis();
            r.km = km;
            r.seconds = seconds;
            r.track = track == null ? "" : track;
            list.add(0, r);
            while (list.size() > MAX) list.remove(list.size() - 1);

            JSONArray arr = new JSONArray();
            for (Record x : list) {
                JSONObject o = new JSONObject();
                o.put("t", x.time);
                o.put("km", x.km);
                o.put("s", x.seconds);
                o.put("n", x.track);
                arr.put(o);
            }
            prefs(ctx).edit().putString(KEY, arr.toString()).apply();
        } catch (Exception ignored) { }
    }

    public static List<Record> list(Context ctx) {
        List<Record> out = new ArrayList<Record>();
        try {
            String s = prefs(ctx).getString(KEY, "");
            if (s == null || s.isEmpty()) return out;
            JSONArray arr = new JSONArray(s);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Record r = new Record();
                r.time = o.optLong("t");
                r.km = o.optDouble("km", 0);
                r.seconds = o.optLong("s");
                r.track = o.optString("n", "");
                out.add(r);
            }
        } catch (Exception ignored) { }
        return out;
    }

    public static double totalKm(Context ctx) {
        double t = 0;
        for (Record r : list(ctx)) t += r.km;
        return t;
    }

    public static int count(Context ctx) {
        return list(ctx).size();
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(SP, Context.MODE_PRIVATE);
    }
}
