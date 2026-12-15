package com.runfast.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 悬浮窗：距离/配速状态 + 开始模拟 + 暂停/继续 + 重置。不渲染地图。
 * 自身是前台服务，用来把进程优先级顶高，降低被系统回收的概率。
 */
public class WidgetService extends Service implements TrackCore.Listener {

    public static boolean alive = false;

    private static final String CHANNEL_ID = "float_channel";
    private static final int NOTIF_ID = 2;

    private WindowManager wm;
    private View root;
    private WindowManager.LayoutParams lp;
    private TextView tvTitle, tvInfo, btnStart, btnPause, btnStop;
    /** 浮窗里的步频行：实时 + 本次平均（与首页同一口径） */
    private TextView tvSpm;
    /**
     * 平均步频的步数基线。
     *
     * StepMonitor 的 stepCount 是进程内单调累加的，不随单次跑步清零；
     * 每次开跑（或「重置」让计时归零）都要重锚一次，否则会把上一趟的步数算进来。
     */
    private long stepBaseAtStart = 0;
    private double lastAvgElapsedSec = 0;
    /** 上一帧是否在跑。用来识别「从空闲进入运行」这个开跑瞬间 */
    private boolean wasActive = false;
    private LinearLayout rowActions;
    private final Handler ui = new Handler(Looper.getMainLooper());

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        alive = true;
        startAsForeground();
        TrackCore.get().addListener(this);
        boolean resumed = TrackCore.get().resumeIfPossible();
        ui.post(showFloating);
        ui.postDelayed(refreshTask, 500);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    private void startAsForeground() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, getString(R.string.notif_channel_widget), NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        Notification n;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            n = new Notification.Builder(this, CHANNEL_ID)
                    .setContentTitle(getString(R.string.notif_widget_opened))
                    .setContentText(getString(R.string.notif_widget_ready))
                    .setSmallIcon(R.drawable.ic_launcher_foreground)
                    .setOngoing(true)
                    .setCategory(Notification.CATEGORY_SERVICE)
                    .build();
        } else {
            n = new Notification.Builder(this)
                    .setContentTitle(getString(R.string.notif_widget_opened))
                    .setContentText(getString(R.string.notif_widget_ready))
                    .setSmallIcon(R.drawable.ic_launcher_foreground)
                    .setOngoing(true)
                    .setCategory(Notification.CATEGORY_SERVICE)
                    .build();
        }
        try {
            // manifest 声明的是 dataSync，运行时必须一起传，
        // 否则 Android 14+ 报 "does not have any types" 把服务清掉
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Android 15+ 对 dataSync 类型有累计 6 小时上限，超时会被系统停掉服务。
            // 悬浮窗本来也不叫「同步数据」，34+ 改用 specialUse（无时长上限）。
            int fgsType = Build.VERSION.SDK_INT >= 34
                    ? android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                    : android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC;
            startForeground(NOTIF_ID, n, fgsType);
        } else {
            startForeground(NOTIF_ID, n);
        }
        } catch (Throwable t) {
            try { nm.notify(NOTIF_ID, n); } catch (Throwable ignored) { }
        }
    }

    private final Runnable showFloating = new Runnable() {
        @Override
        public void run() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                    && !Settings.canDrawOverlays(WidgetService.this)) {
                return;
            }
            if (root != null) return;
            wm = (WindowManager) getSystemService(WINDOW_SERVICE);

            final int boxW = dp(246);

            LinearLayout box = new LinearLayout(WidgetService.this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(dp(8), dp(6), dp(8), dp(9));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xF2FFFFFF);
            bg.setCornerRadius(dp(14));
            bg.setStroke(dp(1), 0x22000000);
            box.setBackground(bg);

            tvTitle = new TextView(WidgetService.this);
            tvTitle.setText("路线 · 可拖动");
            tvTitle.setTextColor(0xFF7A8290);
            tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            box.addView(tvTitle);

            // 开始模拟（替代原来的地图区）
            btnStart = new TextView(WidgetService.this);
            btnStart.setText("开始模拟");
            btnStart.setTextColor(0xFFFFFFFF);
            btnStart.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            btnStart.setGravity(Gravity.CENTER);
            btnStart.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            LinearLayout.LayoutParams startLp = new LinearLayout.LayoutParams(boxW, dp(46));
            startLp.topMargin = dp(5);
            btnStart.setLayoutParams(startLp);
            GradientDrawable startBg = new GradientDrawable();
            startBg.setColor(0xFF1F6FEB);
            startBg.setCornerRadius(dp(12));
            btnStart.setBackground(startBg);
            box.addView(btnStart);

            // 信息行
            tvInfo = new TextView(WidgetService.this);
            tvInfo.setText("0.00 公里 · --'--\" · 0.0 米/秒");
            tvInfo.setTextColor(0xFF1B1F24);
            tvInfo.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(boxW,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            infoLp.topMargin = dp(5);
            tvInfo.setLayoutParams(infoLp);
            box.addView(tvInfo);

            // 步频行：实时步频 + 本次平均步频
            tvSpm = new TextView(WidgetService.this);
            tvSpm.setText("实时步频 -- · 平均步频 --");
            tvSpm.setTextColor(0xFF8A8F98);
            tvSpm.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            LinearLayout.LayoutParams spmLp = new LinearLayout.LayoutParams(boxW,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            spmLp.topMargin = dp(3);
            tvSpm.setLayoutParams(spmLp);
            box.addView(tvSpm);

            // 按钮行
            rowActions = new LinearLayout(WidgetService.this);
            rowActions.setOrientation(LinearLayout.HORIZONTAL);
            btnPause = pill("暂停", 0xFF1F6FEB);
            btnStop = pill("重置", 0xFFC0392B);
            rowActions.addView(btnPause);
            rowActions.addView(btnStop);
            box.addView(rowActions);

            btnStart.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    // 开始模拟 = 从起点重新跑一遍
                    boolean ok = TrackCore.get().restart();
                    if (!ok) {
                        Toast.makeText(WidgetService.this,
                                "没有可用轨迹", Toast.LENGTH_SHORT).show();
                    }
                    refresh();
                }
            });
            btnPause.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    TrackCore e = TrackCore.get();
                    if (e.isRunning()) e.pause();
                    else if (e.isPaused()) e.resume();
                    refresh();
                }
            });
            btnStop.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    // 重置 = 停止并立刻从起点重新跑
                    boolean ok = TrackCore.get().restart();
                    if (!ok) {
                        Toast.makeText(WidgetService.this,
                                "没有可用轨迹", Toast.LENGTH_SHORT).show();
                    }
                    refresh();
                }
            });

            lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                            ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                            : WindowManager.LayoutParams.TYPE_PHONE,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.x = dp(8);
            lp.y = dp(90);

            tvTitle.setOnTouchListener(new View.OnTouchListener() {
                float dx, dy;
                int sx, sy;
                @Override public boolean onTouch(View v, MotionEvent ev) {
                    switch (ev.getAction()) {
                        case MotionEvent.ACTION_DOWN:
                            dx = ev.getRawX(); dy = ev.getRawY();
                            sx = lp.x; sy = lp.y;
                            return true;
                        case MotionEvent.ACTION_MOVE:
                            lp.x = sx + (int) (ev.getRawX() - dx);
                            lp.y = sy + (int) (ev.getRawY() - dy);
                            if (root != null && wm != null) wm.updateViewLayout(root, lp);
                            return true;
                    }
                    return false;
                }
            });

            try {
                wm.addView(box, lp);
                root = box;
                refresh();
            } catch (Exception e) {
                root = null;
            }
        }
    };

    private TextView pill(String text, int color) {
        TextView t = new TextView(this);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.rightMargin = dp(8);
        p.topMargin = dp(7);
        t.setLayoutParams(p);
        t.setText(text);
        t.setTextColor(0xFFFFFFFF);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        t.setPadding(dp(16), dp(5), dp(16), dp(5));
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(10));
        t.setBackground(g);
        return t;
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private final Runnable refreshTask = new Runnable() {
        @Override public void run() {
            refresh();
            ui.postDelayed(this, 500);
        }
    };

    private void refresh() {
        try {
            TrackCore e = TrackCore.get();
            double dist = e.getDistance();
            // 未开始时只留「开始模拟」，运行中只留「暂停/继续 + 重置」
            boolean active = e.isRunning() || e.isPaused();
            if (btnStart != null) {
                btnStart.setVisibility(active ? View.GONE : View.VISIBLE);
            }
            if (rowActions != null) {
                rowActions.setVisibility(active ? View.VISIBLE : View.GONE);
            }
            if (btnPause != null) btnPause.setText(e.isPaused() ? "继续" : "暂停");
            if (tvInfo != null) {
                double el = e.elapsedSec();
                int m = (int) (el / 60), s = (int) (el % 60);
                double sp = e.getCurSpeed();
                String pace = sp > 0.2
                        ? String.format("%d'%02d\"", (int) (1000 / sp / 60), (int) (1000 / sp % 60))
                        : "--'--\"";
                tvInfo.setText(String.format("%.2f 公里 · %s · %.1f 米/秒 · %02d:%02d",
                        dist / 1000.0, pace, sp, m, s));
            }

            // 步频行：实时看「现在摇得够不够」，平均看「这一趟算下来过不过」
            if (tvSpm != null) {
                com.runfast.app.util.StepMonitor mon =
                        com.runfast.app.util.StepMonitor.get(WidgetService.this);
                int live = mon.isRunning() ? mon.getCadence() : 0;
                int avg = -1;
                double el = e.elapsedSec();
                if (active) {
                    // 从空闲进入运行、或计时回退（「重置」/重新开始）时重锚基线
                    if (!wasActive || el + 1.0 < lastAvgElapsedSec) {
                        stepBaseAtStart = mon.getStepCount();
                    }
                    lastAvgElapsedSec = el;
                    if (el >= 1.0) {
                        long steps = mon.getStepCount() - stepBaseAtStart;
                        if (steps > 0) avg = (int) Math.round(steps / (el / 60.0));
                    }
                } else {
                    // 空闲时把基线跟到当前步数，免得 idle 期间走出来的步算进下一趟
                    stepBaseAtStart = mon.getStepCount();
                    lastAvgElapsedSec = el;
                }
                wasActive = active;

                int lo = com.runfast.app.data.Params.RULE_SPM_MIN;
                int hi = com.runfast.app.data.Params.RULE_SPM_MAX;
                String liveTxt = live > 0 ? live + " 步/分" : "--";
                String avgTxt = avg > 0 ? avg + " 步/分" : "--";
                tvSpm.setText("实时步频 " + liveTxt + " · 平均步频 " + avgTxt);

                int color;
                if (!active || live <= 0) {
                    color = 0xFF8A8F98;
                } else if (live < lo || live > hi
                        || (avg > 0 && (avg < lo || avg > hi))) {
                    color = 0xFFD9534F;
                } else {
                    color = 0xFF2E7D6B;
                }
                tvSpm.setTextColor(color);
            }
          } catch (Exception ignored) { }
      }

    @Override
    public void onTick(double distanceM, double elapsedSec, double speedMps,
                       double progress01, double currentSpeedMps) {
        // 由 refreshTask 统一刷新
    }

    @Override
    public void onFinished() {
        ui.post(new Runnable() {
            @Override public void run() { refresh(); }
        });
    }

    /** 用户从最近任务划掉时，不要停服务 */
    @Override
    public void onTaskRemoved(Intent rootIntent) {
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        alive = false;
        ui.removeCallbacks(refreshTask);
        if (root != null && wm != null) {
            try { wm.removeView(root); } catch (Exception ignored) { }
            root = null;
        }
        TrackCore.get().removeListener(this);
        super.onDestroy();
    }
}
