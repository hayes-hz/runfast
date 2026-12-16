package com.runfast.app;

import android.Manifest;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import org.w3c.dom.Document;
import org.w3c.dom.NodeList;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.ArrayList;
import java.util.List;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

public class MainActivity extends AppCompatActivity implements TrackCore.Listener {

    private static final String LOG_TAG = "langqi_log";

    private EditText inputTargetKm;
    private EditText inputSpeedQuick, inputLoops;
    private boolean syncingQuick = false;
    private EditText kmlFilePath, inputSpeed, inputRepetitions, inputInterval,
            inputAltitude, inputAcceleration, inputVariation;
    /** 步频输入框：有了它才能算步幅，进而发现配速与步频脱钩 */
    private EditText inputSpm;
    private TextView kmlInfo, statusText;
    private TextView tvVersion, tvDistance, tvTime, tvPace, tvSpeed;
    private ProgressBar progressBar;
    private RouteMapView trackMap;
    private Button btnStart, btnPause, btnResume, btnStop, btnFloat, btnUpdate;

    private static class Track {
        String name = "";
        List<TrackCore.Point> pts = new ArrayList<TrackCore.Point>();
        List<Double> cum = new ArrayList<Double>();
        double total = 0;
    }

    private final List<Track> tracks = new ArrayList<Track>();
    private Track currentTrack = null;
    /** 当前选中的路线名，存进 Params 以便下次启动恢复 */
    private String lastPickedTrack = "";

    private final List<TrackCore.Point> points = new ArrayList<TrackCore.Point>();
    private final List<Double> cumulative = new ArrayList<Double>();
    private double totalDistance = 0;
    private String loadedLabel = "";

    private String appVer = "";

    private View pageRun, pageParams, pageRoute, pageMore;
    private View tabRun, tabParams, tabDraw, tabMore;
    private ImageView iconRun, iconParams, iconDraw, iconMore;
    private TextView labelRun, labelParams, labelDraw, labelMore;
    private TextView tvVersionFull;
    private LinearLayout historyList;
    private TextView tvHistoryTotal;
    private TextView tvTrackCount;
    private TextView tvHelp;
    private TextView tvAccelSites;
    private TextView tvPaceHint;
    private TextView tvStrideHint;
    /** 首页的实时步频。跑步时唯一能判断"摇得够不够"的现场反馈 */
    private TextView tvLiveSpm;
    /** 首页的平均步频。小程序最终判定的就是它，和瞬时步频一起看 */
    private TextView tvAvgSpm;
    /**
     * 本次跑步开始时的步数基线。
     * StepMonitor 的步数是进程内累加的，不随单次跑步清零，所以平均步频必须
     * 用「当前步数 - 基线」算，否则第二次跑步会把上一次的步数也算进来。
     */
    private long stepBaseAtStart = 0;
    /** 上一 tick 看到的本次跑步秒数。用于发现计时回退（悬浮窗「重置」）后重锚基线 */
    private double lastAvgElapsedSec = 0;
    private View badgeMore;
    /** 固定操作栏容器：只在跑步页可见，切页时整体隐藏 */
    private View actionBar;
    /** 规则折叠区：摘要行 + 展开按钮 + 完整正文 */
    private TextView tvRules;
    private TextView tvRuleSummary;
    private TextView btnRuleExpand;
    /** 高级设置折叠区：折叠头 + 恢复默认 + 参数体 */
    private TextView btnAdvToggle;
    private TextView btnAdvReset;
    private View layoutAdvBody;
    /** 折叠状态，纯 UI 态，默认全收起 */
    private boolean rulesExpanded = false;
    private boolean advExpanded = false;
    private boolean updateChecked = false;
    private AlertDialog downloadDialog;
    private ProgressBar downloadBar;
    private TextView downloadText;
    private long downloadShowAt = 0;

    /** 内置更新源，按顺序尝试：国内镜像 → jsDelivr → raw（实时无缓存）→ Pages */
    private static final String[] DEFAULT_UPDATE_SOURCES = new String[]{
            "https://gh-proxy.com/https://raw.githubusercontent.com/hayes-hz/runfast/main/update.json",
            "https://fastly.jsdelivr.net/gh/hayes-hz/runfast@main/update.json",
            "https://ghproxy.net/https://raw.githubusercontent.com/hayes-hz/runfast/main/update.json",
            "https://raw.githubusercontent.com/hayes-hz/runfast/main/update.json",
            "https://hayes-hz.github.io/runfast/update.json"
    };
    /** 检查更新时展示的公益加速服务：Releases 下载慢时手动复制地址到浏览器打开 */
    private static final String ACCEL_TIP =
            "可以使用下面的公益加速服务（打开后粘贴 GitHub 下载链接）：\n\n"
            + "https://github.akams.cn/\n"
            + "https://ghfile.geekertao.top/\n"
            + "https://github.dpik.top/\n"
            + "https://gh.dpik.top/";

    private final Handler ui = new Handler(Looper.getMainLooper());

    private final ActivityResultLauncher<String> getContent = registerForActivityResult(
            new ActivityResultContracts.GetContent(),
            uri -> {
                if (uri != null) {
                    kmlFilePath.setText(uri.toString());
                    processKmlFile(uri);
                }
            });

    private final ActivityResultLauncher<String> getJson = registerForActivityResult(
            new ActivityResultContracts.GetContent(),
            uri -> { if (uri != null) importParams(uri); });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            initAll(savedInstanceState);
        } catch (Throwable e) {
            android.util.Log.e("FakeGPS", "onCreate crashed", e);
            try {
                new AlertDialog.Builder(this)
                        .setTitle("启动失败")
                        .setMessage(e.getClass().getSimpleName() + ": " + e.getMessage()
                                + "\n\n" + android.util.Log.getStackTraceString(e))
                        .setPositiveButton("知道了", (d, w) -> finish())
                        .show();
            } catch (Throwable ignored) { }
        }
    }

    private void initAll(Bundle savedInstanceState) {
        setContentView(R.layout.activity_fake_gps);

        kmlFilePath = findViewById(R.id.kml_file_path);
        kmlInfo = findViewById(R.id.kml_info);
        inputSpeed = findViewById(R.id.input_speed);
        inputRepetitions = findViewById(R.id.input_repetitions);
        inputInterval = findViewById(R.id.input_interval);
        inputAltitude = findViewById(R.id.input_altitude);
        inputAcceleration = findViewById(R.id.input_acceleration);
        inputVariation = findViewById(R.id.input_variation);
        inputTargetKm = findViewById(R.id.input_target_km);
        progressBar = findViewById(R.id.progress_bar);
        trackMap = findViewById(R.id.track_map);
        mapViewField = trackMap;

        btnSatelliteField = findViewById(R.id.btn_satellite);
        if (btnSatelliteField != null) {
            final boolean savedSat = getSharedPreferences(SP_PARAMS, MODE_PRIVATE)
                    .getBoolean(PREF_SATELLITE, true);
            trackMap.setSatellite(savedSat);
            btnSatelliteField.setAlpha(savedSat ? 1f : 0.45f);

            btnSatelliteField.setOnClickListener(v -> {
                boolean next = !trackMap.isSatellite();
                trackMap.setSatellite(next);
                btnSatelliteField.setAlpha(next ? 1f : 0.45f);
                getSharedPreferences(SP_PARAMS, MODE_PRIVATE).edit()
                        .putBoolean(PREF_SATELLITE, next).apply();
                toast(next ? "已切换到卫星图" : "已切换到标准图");
            });
        }
        statusText = findViewById(R.id.status_text);
        tvVersion = findViewById(R.id.tv_version);
        tvDistance = findViewById(R.id.tv_distance);
        tvTime = findViewById(R.id.tv_time);
        tvPace = findViewById(R.id.tv_pace);
        tvSpeed = findViewById(R.id.tv_speed);
        btnStart = findViewById(R.id.btn_start);
        btnPause = findViewById(R.id.btn_pause);
        btnResume = findViewById(R.id.btn_resume);
        btnStop = findViewById(R.id.btn_stop);
        btnFloat = findViewById(R.id.btn_float);
        btnUpdate = findViewById(R.id.btn_update);

        // 回退版布局里没有快捷输入框，跳过绑定（字段保持 null，
        // bindQuickInputs 与 loadParams 内部都有判空保护）

        findViewById(R.id.btn_increase_speed).setOnClickListener(v -> bumpSpeed(0.05));
        findViewById(R.id.btn_decrease_speed).setOnClickListener(v -> bumpSpeed(-0.05));
        android.view.View btnDraw = findViewById(R.id.btn_draw_route);
        btnDraw.setOnClickListener(v -> startActivityForResult(
                new Intent(MainActivity.this, com.runfast.app.draw.RouteDrawActivity.class), 9001));
        btnDraw.setOnLongClickListener(v -> {
            pickDrawnRoute();
            return true;
        });

        // 「自绘」按钮：直接列出已画好的路线
        android.view.View btnStepVib = findViewById(R.id.btn_step_vib);
        if (btnStepVib != null) {
            updateStepVibLabel(btnStepVib);
            btnStepVib.setOnClickListener(v -> toggleStepVib(v));
        }

        android.view.View btnSelfCheck = findViewById(R.id.btn_selfcheck);
        if (btnSelfCheck != null) {
            btnSelfCheck.setOnClickListener(v -> showSelfCheck());
        }

        android.view.View btnPickDrawn = findViewById(R.id.btn_pick_drawn);
        if (btnPickDrawn != null) {
            btnPickDrawn.setOnClickListener(v -> pickDrawnRoute());
        }

        // 「路线库」：从 GitHub 拉新 KML
        android.view.View btnRepo = findViewById(R.id.btn_kml_repo);
        if (btnRepo != null) {
            btnRepo.setOnClickListener(v -> startActivityForResult(
                    new Intent(MainActivity.this,
                            com.runfast.app.draw.KmlRepoActivity.class), 9002));
        }

        findViewById(R.id.btn_browse).setOnClickListener(v ->
                getContent.launch("application/vnd.google-earth.kml+xml"));

        btnStart.setOnClickListener(v -> startRun());
        btnPause.setOnClickListener(v -> TrackCore.get().pause());
        btnResume.setOnClickListener(v -> TrackCore.get().resume());
        btnStop.setOnClickListener(v -> confirmStop());
        android.view.View btnImp = findViewById(R.id.btn_import_params);
        if (btnImp != null) btnImp.setOnClickListener(v -> getJson.launch("application/json"));
        findViewById(R.id.lbl_speed_minus).setOnClickListener(v -> bumpSpeed(-0.05));
        findViewById(R.id.lbl_speed_plus).setOnClickListener(v -> bumpSpeed(0.05));
        android.view.View btnNfc = findViewById(R.id.btn_nfc_tool);
        if (btnNfc != null) btnNfc.setOnClickListener(v -> {
            try { startActivity(new android.content.Intent(this, NfcActivity.class)); }
            catch (Throwable e) { toast("无法打开 NFC 工具：" + e.getMessage()); }
        });
        android.view.View btnLang = findViewById(R.id.btn_language);
        if (btnLang != null) btnLang.setOnClickListener(v -> pickLanguage());

        // 关于里的项目地址：点一下开浏览器
        android.view.View repoUrl = findViewById(R.id.tv_repo_url);
        if (repoUrl != null) {
            repoUrl.setOnClickListener(v -> {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW,
                            Uri.parse("https://github.com/hayes-hz/runfast")));
                } catch (Throwable ignored) { }
            });
        }

        android.view.View btnInvite = findViewById(R.id.btn_invite);
        if (btnInvite != null) btnInvite.setOnClickListener(v -> showInvite());
        btnFloat.setOnClickListener(v -> toggleFloating());
        btnUpdate.setOnClickListener(v -> checkUpdate());
        btnUpdate.setOnLongClickListener(v -> { askUpdateUrl("修改更新地址"); return true; });

        try {
            appVer = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            if (tvVersion != null) tvVersion.setText("v" + appVer);
        } catch (Exception ignored) { }

        pageRun = findViewById(R.id.page_run);
        pageParams = findViewById(R.id.page_params);
        pageRoute = findViewById(R.id.page_route);
        pageMore = findViewById(R.id.page_more);
        tabRun = findViewById(R.id.tab_run);
        tabParams = findViewById(R.id.tab_params);
        tabDraw = findViewById(R.id.tab_draw);
        tabMore = findViewById(R.id.tab_more);

        // 「路线」tab 现在是页面，不再是跳转（监听统一在 setupTabs() 里注册）
        iconRun = findViewById(R.id.icon_run);
        iconParams = findViewById(R.id.icon_params);
        iconDraw = findViewById(R.id.icon_draw);
        iconMore = findViewById(R.id.icon_more);
        labelRun = findViewById(R.id.label_run);
        labelParams = findViewById(R.id.label_params);
        labelDraw = findViewById(R.id.label_draw);
        labelMore = findViewById(R.id.label_more);
        badgeMore = findViewById(R.id.badge_more);
        actionBar = findViewById(R.id.layout_action_bar);
        tvPaceHint = findViewById(R.id.tv_pace_hint);
        if (tvPaceHint != null) tvPaceHint.setOnClickListener(v -> askPace());
        if (inputSpeed != null) {
            inputSpeed.addTextChangedListener(new android.text.TextWatcher() {
                @Override public void beforeTextChanged(CharSequence c, int s1, int e1, int c1) { }
                @Override public void onTextChanged(CharSequence c, int s1, int b, int c1) { }
                @Override public void afterTextChanged(android.text.Editable e) { updatePaceHint(); }
            });
        }
        inputSpm = findViewById(R.id.input_spm);
        tvStrideHint = findViewById(R.id.tv_stride_hint);
        tvLiveSpm = findViewById(R.id.tv_live_spm);
        tvAvgSpm = findViewById(R.id.tv_avg_spm);
        if (inputSpm != null) {
            inputSpm.addTextChangedListener(new android.text.TextWatcher() {
                @Override public void beforeTextChanged(CharSequence c, int s1, int e1, int c1) { }
                @Override public void onTextChanged(CharSequence c, int s1, int b, int c1) { }
                @Override public void afterTextChanged(android.text.Editable e) { updateStrideHint(); }
            });
        }
        tvTrackCount = findViewById(R.id.tv_track_count);
        tvHelp = findViewById(R.id.tv_help);
        tvAccelSites = findViewById(R.id.tv_accel_sites);
        if (tvAccelSites != null) {
            tvAccelSites.setText(ACCEL_TIP);
            try {
                android.text.util.Linkify.addLinks(tvAccelSites, android.text.util.Linkify.WEB_URLS);
            } catch (Throwable ignored) { }
        }
        // 折叠区控件：规则摘要/展开、高级设置折叠头/恢复默认/参数体
        tvRules = findViewById(R.id.tv_rules);
        tvRuleSummary = findViewById(R.id.tv_rule_summary);
        btnRuleExpand = findViewById(R.id.btn_rule_expand);
        btnAdvToggle = findViewById(R.id.btn_adv_toggle);
        btnAdvReset = findViewById(R.id.btn_adv_reset);
        layoutAdvBody = findViewById(R.id.layout_adv_body);
        historyList = findViewById(R.id.history_list);
        tvHistoryTotal = findViewById(R.id.tv_history_total);
        tvVersionFull = findViewById(R.id.tv_version_full);
        if (tvVersionFull != null) {
            int vc = 0;
            try {
                android.content.pm.PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
                vc = android.os.Build.VERSION.SDK_INT >= 28 ? (int) pi.getLongVersionCode() : pi.versionCode;
            } catch (Exception ignored) { }
            tvVersionFull.setText("Runfast v" + appVer + "\nbuild " + vc + "\n" + getPackageName());
        }

        setupTabs();
        initCollapsibles();
        loadParams();
        requestNotificationsIfNeeded();
        fillHelp();
        updatePaceHint();
        updateStrideHint();
        ui.postDelayed(() -> checkUpdateSilently(), 1500);
        loadDefaultKml();
        refreshHistory();
        updateButtons();
    }

    @Override
    protected void onResume() {
        super.onResume();
        TrackCore.get().addListener(this);
        updateButtons();
        refreshFloatingLabel();
        // 回到前台才开传感器：后台跑着没必要烧电
        com.runfast.app.util.StepMonitor mon = com.runfast.app.util.StepMonitor.get(this);
        // 只有传感器真被重启（start() 内部走了 reset()）时步数才会归零、基线才失效。
        // running 已经是 true 时 start() 直接 return，stepCount 是进程级单调累加的，
        // 这里若无条件把基线抹成 0，跑动中切后台回来就会把跑前的步数全算进平均值。
        long stepsBeforeStart = mon.getStepCount();
        mon.start(this);
        if (mon.getStepCount() < stepsBeforeStart) {
            stepBaseAtStart = 0;
            lastAvgElapsedSec = 0;
        }
        startStepTicker();
    }

    @Override
    protected void onPause() {
        saveParams();
        applyRunningParams();
        stopStepTicker();
        super.onPause();
    }

    /** 每秒刷一次实时步频。传感器 50Hz，但界面没必要那么快，1s 足够看清趋势 */
    private void startStepTicker() {
        stopStepTicker();
        ui.postDelayed(stepTicker, 1000L);
    }

    private void stopStepTicker() {
        ui.removeCallbacks(stepTicker);
    }

    private final Runnable stepTicker = new Runnable() {
        @Override public void run() {
            updateStrideHint();
            updateLiveSpm();
            updateAvgSpm();
            ui.postDelayed(this, 1000L);
        }
    };

    @Override
    protected void onDestroy() {
        TrackCore.get().removeListener(this);
        super.onDestroy();
    }

    private void setupTabs() {
        tabRun.setOnClickListener(v -> selectTab(0));
        tabParams.setOnClickListener(v -> selectTab(1));
        if (tabDraw != null) tabDraw.setOnClickListener(v -> selectTab(2));   // 「路线」页
        tabMore.setOnClickListener(v -> selectTab(3));
        selectTab(0);
    }

    /**
     * 页面可见性唯一权威入口。
     *
     * 槽位约定（写死，无枚举）：0 → page_run，1 → page_params，
     * 2 → page_route，3 → page_more。4 个既有调用点全部传 0，行为与改造前一致。
     */
    private void selectTab(int idx) {
        if (pageRun == null) return;
        // 切回跑步页时把参数页上改过的值热更新进引擎。
        // 跑动中改参数不再需要「停掉重开」（那样会把 moved 清零、位置跳回起点）。
        if (idx == 0) applyRunningParams();
        pageRun.setVisibility(idx == 0 ? View.VISIBLE : View.GONE);
        pageParams.setVisibility(idx == 1 ? View.VISIBLE : View.GONE);
        if (pageRoute != null) pageRoute.setVisibility(idx == 2 ? View.VISIBLE : View.GONE);
        pageMore.setVisibility(idx == 3 ? View.VISIBLE : View.GONE);
        // 固定操作栏只在跑步页出现，否则会浮在参数/路线/更多页底部盖住内容
        if (actionBar != null) actionBar.setVisibility(idx == 0 ? View.VISIBLE : View.GONE);

        int on = ContextCompat.getColor(this, R.color.brand);
        int off = ContextCompat.getColor(this, R.color.text_hint);

        if (iconRun != null) iconRun.setColorFilter(idx == 0 ? on : off);
        if (iconParams != null) iconParams.setColorFilter(idx == 1 ? on : off);
        if (iconDraw != null) iconDraw.setColorFilter(idx == 2 ? on : off);
        if (iconMore != null) iconMore.setColorFilter(idx == 3 ? on : off);

        if (labelRun != null) labelRun.setTextColor(idx == 0 ? on : off);
        if (labelParams != null) labelParams.setTextColor(idx == 1 ? on : off);
        if (labelDraw != null) labelDraw.setTextColor(idx == 2 ? on : off);
        if (labelMore != null) labelMore.setTextColor(idx == 3 ? on : off);
    }

    // ── 折叠区：规则摘要 / 高级设置 ──────────────────────────────

    /** 折叠区初始化：只注册监听并套用默认状态，不改任何参数值 */
    private void initCollapsibles() {
        if (btnRuleExpand != null) btnRuleExpand.setOnClickListener(v -> toggleRules());
        if (btnAdvToggle != null) btnAdvToggle.setOnClickListener(v -> toggleAdvanced());
        if (btnAdvReset != null) btnAdvReset.setOnClickListener(v -> resetAdvanced());
        applyRulesState();
        applyAdvState();
    }

    private void toggleRules() {
        rulesExpanded = !rulesExpanded;
        applyRulesState();
    }

    private void applyRulesState() {
        if (tvRules != null) tvRules.setVisibility(rulesExpanded ? View.VISIBLE : View.GONE);
        if (tvRuleSummary != null) {
            tvRuleSummary.setVisibility(rulesExpanded ? View.GONE : View.VISIBLE);
        }
        if (btnRuleExpand != null) {
            btnRuleExpand.setText(rulesExpanded ? R.string.btn_collapse : R.string.btn_expand);
        }
    }

    private void toggleAdvanced() {
        advExpanded = !advExpanded;
        applyAdvState();
    }

    private void applyAdvState() {
        if (layoutAdvBody != null) {
            layoutAdvBody.setVisibility(advExpanded ? View.VISIBLE : View.GONE);
        }
        if (btnAdvToggle != null) {
            btnAdvToggle.setText(advExpanded
                    ? R.string.label_advanced_open : R.string.label_advanced);
        }
    }

    /** 高级设置恢复出厂：只重置 4 个隐藏参数，不动速度/步频/目标距离 */
    private void resetAdvanced() {
        if (inputRepetitions != null) inputRepetitions.setText("1");
        if (inputInterval != null) inputInterval.setText("1.0");
        if (inputAltitude != null) inputAltitude.setText("20");
        if (inputAcceleration != null) inputAcceleration.setText("8");
        saveParams();
        toast("高级设置已恢复默认");
    }

    private static final String SP_PARAMS = "run_params";
    private static final String PREF_SATELLITE = "satellite_on";
    private RouteMapView mapViewField;
    private TextView btnSatelliteField;

    /**
     * 学校要求的最低时间效率，秒/公里。
     *
     * 慢于这个配速直接判成绩无效——支付宝会弹红字
     * 「学校要求最低平均配速 11'00"，当前配速未达标」。
     * 所以界面上要拿它做即时校验，而不是等跑完才发现。
     */
    /**
     * 学校要求的最低时间效率。
     *
     * 慢于这个配速直接判成绩无效——支付宝会弹红字
     * 「学校要求最低平均配速 11'00"，当前配速未达标」。
     */
    private static final int MIN_PACE_SEC = com.runfast.app.data.Params.RULE_PACE_SLOWEST_SEC;

    /** 从输入框读速度（m/s），非法返回 -1 */
    private double getSpeedMps() {
        if (inputSpeed == null) return -1;
        try {
            String t = inputSpeed.getText().toString().trim().replace(',', '.');
            if (t.isEmpty()) return -1;
            double v = Double.parseDouble(t);
            // 合法区间由配速 3'00"~15'00" 反推
            if (v < 1000.0 / 900 || v > 1000.0 / 180) return -1;
            return v;
        } catch (Exception e) {
            return -1;
        }
    }

    /** 配速（秒）由速度反推。界面上只让用户填速度，配速纯属派生量 */
    private int getPaceSec() {
        double v = getSpeedMps();
        if (v <= 0) return -1;
        int sec = (int) Math.round(1000.0 / v);
        if (sec < 180 || sec > 900) return -1;
        return sec;
    }

    /** 写速度到输入框 */
    private void setSpeedMps(double v) {
        if (v <= 0) return;
        if (v < 1000.0 / 900) v = 1000.0 / 900;
        if (v > 1000.0 / 180) v = 1000.0 / 180;
        inputSpeed.setText(String.format(java.util.Locale.US, "%.2f", v));
        inputSpeed.setSelection(inputSpeed.getText().length());
        saveParams();
        updatePaceHint();
    }
    /** 输入框里的速度，非法时退回 1.6 m/s（10'25"） */
    private double speedFromPace() {
        double v = getSpeedMps();
        return v > 0 ? v : 1.60;
    }

    private void updatePaceHint() {
        if (tvPaceHint == null || inputSpeed == null) return;
        int sec = getPaceSec();
        if (sec <= 0) {
            tvPaceHint.setText(R.string.pace_hint_empty);
            tvPaceHint.setTextColor(strideColorOk());
            updateStrideHint();
            return;
        }
        String pace = com.runfast.app.data.Params.formatPace(sec);
        boolean ok = sec <= MIN_PACE_SEC;
        tvPaceHint.setText(getString(R.string.pace_hint_fmt, pace,
                ok ? getString(R.string.pace_fast_ok) : getString(R.string.pace_too_slow)));
        tvPaceHint.setTextColor(ok ? strideColorOk() : 0xFFD9534F);
        updateStrideHint();
    }

    /** 从步频输入框读 spm，非法返回 0 */
    private int getSpm() {
        if (inputSpm == null) return 0;
        try {
            int v = Integer.parseInt(inputSpm.getText().toString().trim());
            if (v < com.runfast.app.data.Params.SPM_MIN
                    || v > com.runfast.app.data.Params.SPM_MAX) return 0;
            return v;
        } catch (Exception e) {
            return 0;
        }
    }

    /**
     * 显示步幅并给出判定。
     *
     * 系统的作弊判定不是单看步频，而是看「步幅 = 速度 / 步频」。
     * 步频 61 配 6'13" 会算出 2.65 米的步幅，等于每步跨近三米，
     * 系统直接判步频异常——这就是上次被拦的真实原因。
     * 所以这里把步幅实时算给用户看，填配速时就能当场发现脱钩。
     */
    private void updateStrideHint() {
        if (tvStrideHint == null) return;
        int sec = getPaceSec();
        int spm = getSpm();

        /*
         * 实时自检：把 StepMonitor 算出的"手机现在真实被计入多少步"并到这一行。
         * 用户填的是期望步频，这里给的是实测值，两者并排才能看出差多少。
         */
        com.runfast.app.util.StepMonitor mon = com.runfast.app.util.StepMonitor.get(this);
        String live = null;
        if (mon.isRunning()) {
            live = mon.verdict(spm);
        }

        if (sec <= 0 || spm <= 0) {
            tvStrideHint.setText(live != null
                    ? getString(R.string.stride_hint_empty) + " · 实测 " + live
                    : getString(R.string.stride_hint_empty));
            tvStrideHint.setTextColor(strideColorOk());
            return;
        }
        double stride = (1000.0 / sec) / (spm / 60.0);
        String verdict;
        int color;
        if (stride < com.runfast.app.data.Params.STRIDE_MIN_M) {
            verdict = getString(R.string.stride_too_short);
            color = 0xFFD9534F;
        } else if (stride > com.runfast.app.data.Params.STRIDE_MAX_M) {
            verdict = getString(R.string.stride_too_long);
            color = 0xFFD9534F;
        } else {
            verdict = getString(R.string.stride_ok);
            color = strideColorOk();
        }
        String line = getString(R.string.stride_hint_fmt, stride, verdict);
        if (live != null) line = line + " · 实测 " + live;
        tvStrideHint.setText(line);
        tvStrideHint.setTextColor(color);
    }

    private int strideColorOk() {
        return 0xFF2E7D6B;
    }

    /**
     * 首页那行实时步频。
     *
     * 单独一个方法而不是复用 updateStrideHint，是因为两者关注点不同：
     *   参数页那行回答"我填的参数自洽吗"（看目标步频）
     *   首页这行回答"我现在摇得够不够"（看实测步频，且速度可能是 App 注入的）
     *
     * 判定只看实测步频是否落在学校区间 60-250 步/分：这是学校唯一卡的门槛。
     * 用户填的 76 不算数，传感器真计入多少才算数。
     * 步幅自洽性（配速与步频是否脱钩）留给参数页那行，不在这儿报警。
     */
    private void updateLiveSpm() {
        if (tvLiveSpm == null) return;
        com.runfast.app.util.StepMonitor mon = com.runfast.app.util.StepMonitor.get(this);
        if (!mon.isRunning()) {
            tvLiveSpm.setText(R.string.live_spm_idle);
            tvLiveSpm.setTextColor(0xFF8A8F98);
            return;
        }
        int live = mon.getCadence();
        if (live <= 0) {
            tvLiveSpm.setText(R.string.live_spm_idle);
            tvLiveSpm.setTextColor(0xFF8A8F98);
            return;
        }

        // 只看学校步频区间：60-250。落区间内就是通过，与配速、步幅无关
        int lo = com.runfast.app.data.Params.RULE_SPM_MIN;
        int hi = com.runfast.app.data.Params.RULE_SPM_MAX;
        String verdict;
        int color = strideColorOk();
        if (live < lo) {
            verdict = getString(R.string.live_spm_low, lo, hi);
            color = 0xFFD9534F;
        } else if (live > hi) {
            verdict = getString(R.string.live_spm_high, lo, hi);
            color = 0xFFD9534F;
        } else {
            verdict = getString(R.string.live_spm_ok, lo, hi);
        }
        tvLiveSpm.setText(getString(R.string.live_spm_fmt, live, verdict));
        tvLiveSpm.setTextColor(color);
    }

    /**
     * 首页那行平均步频。
     *
     * 算法对齐小程序 pages/stats/stats.js 的最终判定：
     *   Math.round(totalSteps / (totalSeconds / 60))
     * 也就是「总步数 ÷ 本次跑步分钟数」。分母必须是本次跑步的 elapsedSec，
     * 不能用 App 的全局时长——那会把上次跑步的秒数带进来，平均步频被摊薄。
     *
     * 瞬时步频（tvLiveSpm）回答"我现在摇得够不够"，平均步频回答"这一趟算下来过不过"，
     * 两者一起看才完整：瞬时正常但平均偏低，说明前段有很长一段没被计入。
     */
    private void updateAvgSpm() {
        if (tvAvgSpm == null) return;

        TrackCore e = TrackCore.get();
        com.runfast.app.util.StepMonitor mon = com.runfast.app.util.StepMonitor.get(this);
        double sec = e.elapsedSec();

        /*
         * 门禁：没在跑就没有「本次跑步」，一律显示空闲。
         *
         * 这一道不能省：TrackCore.stop() 只把 state 置 IDLE，并不清 startedAtMs，
         * 所以停跑之后 elapsedSec() 仍随墙上时钟继续增长；而 stepTicker 不停、
         * StepMonitor 也还在数步。少了这道门，停跑后再走动就会算出
         * 「20 步 / 0.5 分 = 40 步/分」这种被稀释的错值，还标红。
         *
         * 空闲分支仍然要把 lastAvgElapsedSec 更新成当前秒数（不能置 0）：
         * 置 0 会让下面的计时回退检测失效——停跑期间走出来的步数记在 stepCount 里，
         * 接着用悬浮窗「重置」重开时 elapsedSec 归零却检测不到回退，基线不会重锚，
         * 那一趟的平均步频就被停跑期间的步数灌高了。
         */
        if (!(e.isRunning() || e.isPaused())) {
            tvAvgSpm.setText(R.string.avg_spm_idle);
            tvAvgSpm.setTextColor(0xFF8A8F98);
            lastAvgElapsedSec = sec;
            return;
        }

        // 悬浮窗上的「重置」会直接 TrackCore.restart()：计时归零、步数不回退。
        // 发现计时回退就重锚基线，否则平均步频会越算越高。
        if (sec + 1.0 < lastAvgElapsedSec) {
            stepBaseAtStart = mon.getStepCount();
        }
        lastAvgElapsedSec = sec;

        // 刚开跑还不足 1 秒，分母太小，算出来的数字没有意义
        if (sec < 1.0) {
            tvAvgSpm.setText(R.string.avg_spm_idle);
            tvAvgSpm.setTextColor(0xFF8A8F98);
            return;
        }

        long steps = mon.getStepCount() - stepBaseAtStart;
        if (steps <= 0) {
            tvAvgSpm.setText(R.string.avg_spm_idle);
            tvAvgSpm.setTextColor(0xFF8A8F98);
            return;
        }

        int avg = (int) Math.round(steps / (sec / 60.0));

        // 颜色沿用实时步频的判定口径：只看学校步频区间 60-250
        int lo = com.runfast.app.data.Params.RULE_SPM_MIN;
        int hi = com.runfast.app.data.Params.RULE_SPM_MAX;
        tvAvgSpm.setText(getString(R.string.avg_spm_fmt, avg));
        tvAvgSpm.setTextColor(avg >= lo && avg <= hi ? strideColorOk() : 0xFFD9534F);
    }

    /** 把 5'40 / 5:40 / 340 解析成秒 */
    private int parsePaceSec(String raw) {
        if (raw == null) return -1;
        String s = raw.trim().replace('"', ' ').replace("'", " ").replace(":", " ");
        s = s.replace("\u2019", " ").replace("\u2032", " ").replace("\u2033", " ");
        String[] p = s.split("\\s+");
        try {
            if (p.length >= 2) {
                int m = Integer.parseInt(p[0]);
                int sec = Integer.parseInt(p[1]);
                return m * 60 + sec;
            }
            double d = Double.parseDouble(p[0]);
            if (d < 30) return (int) Math.round(d * 60);   // 5.7 分钟
            return (int) Math.round(d);                     // 340 秒
        } catch (Exception e) {
            return -1;
        }
    }

    private void askPace() {
        double v = getSpeedMps();
        setSpeedMps(v > 0 ? v : 1.60);   // 默认 1.6 m/s ≈ 10'25"
    }

    /** 启动后静默查一次版本，有新版就在「更多」上点红点 */
    private void checkUpdateSilently() {
        if (updateChecked) return;
        updateChecked = true;
        try {
            VersionGate.check(this, getUpdateSources(), new VersionGate.Callback() {
                @Override
                public void onChecked(final VersionGate.Info info, int localCode, String error) {
                    if (error != null || info == null) return;
                    if (info.versionCode <= localCode) {
                        ui.post(() -> { if (badgeMore != null) badgeMore.setVisibility(android.view.View.GONE); });
                        return;
                    }
                    ui.post(() -> {
                        if (badgeMore != null) badgeMore.setVisibility(android.view.View.VISIBLE);
                        if (btnUpdate != null) btnUpdate.setText("检查更新（新版本 v" + info.versionName + ")");
                        if (tvVersion != null) tvVersion.setText("v" + appVer + "  new");
                    });
                }
                @Override public void onProgress(int percent) { }
                @Override public void onDownloaded(java.io.File apk, String err) { }
            });
        } catch (Exception ignored) { }
    }

    private void fillHelp() {
        if (tvHelp == null) return;
        tvHelp.setText("① 参数页点「浏览」选 tracks.kml（内含三条路线）\n"
                + "② 填目标距离，App 会按距离自动挑路线：\n"
                + "    1.5～2 公里 → 内圈 400 米\n"
                + "    2.5～4 公里 → 外沿 466 米\n"
                + "    5 公里以上 → 运动场 657 米\n"
                + "③ 回跑步页点「开始」，先开小程序再开本 App\n\n"
                + "── 速度与配速 ──\n"
                + "界面上填的是速度（m/s），配速由它反推，不用自己算：\n"
                + "    1.52 m/s = 11'00\"    1.60 m/s = 10'25\"\n"
                + "    1.67 m/s = 10'00\"    2.00 m/s =  8'20\"\n"
                + "    2.70 m/s =  6'13\"\n"
                + "学校要求平均配速不快于 11'00\"（即速度不低于 1.515），\n"
                + "填进去之后下面那行会立刻显示配速和是否达标。\n\n"
                + "注意：步频由手机传感器产生，本 App 只模拟位置。\n\n"
                + "── 步幅校验（重要）──\n"
                + "系统判作弊看的是步幅，不是步频本身：\n"
                + "    步幅 = 速度 ÷ 步频\n"
                + "真人步幅只有 0.7~1.3 米。比如步频 61 配 6'13\"，\n"
                + "算出来 2.65 米，等于每步跨三米，直接判「步频异常」。\n"
                + "所以填了配速之后，一定要把实际能摇出的步频也填上，\n"
                + "下面那行会实时算步幅，红的就说明两者脱钩了。\n"
                + "参考：步频 100 配 10'00\"、步频 80 配 12'30\" 都是 1.0 米。\n\n"
                + "── 关于变速幅度 ──\n"
                + "0   完全不波动，与 v2.1 一致，最稳\n"
                + "3~5 配速缓慢起伏（90秒尺度），更像真人\n"
                + ">8  波动超过真人生理范围，容易判异常\n\n"
                + "三种都跑得通；拿不准就填 0。");
    }

    private void saveParams() {
        try {
            com.runfast.app.data.Params p = new com.runfast.app.data.Params();
            p.paceSec = Math.max(180, getPaceSec());
            p.stepSpm = getSpm();
            p.targetKm = numOr(inputTargetKm, 0);
            p.variationPct = (int) numOr(inputVariation, 0);
            p.intervalSec = numOr(inputInterval, 1.0);
            p.altitude = numOr(inputAltitude, 20);
            p.accuracy = numOr(inputAcceleration, 0);
            p.trackName = lastPickedTrack == null ? "" : lastPickedTrack;
            p.reps = Math.max(1, (int) numOr(inputRepetitions, 1));
            p.sourceLabel = loadedLabel == null ? "" : loadedLabel;
            p.save(this);
        } catch (Throwable ignored) { }
    }

    /**
     * 跑动中热更新参数：把参数页上的速度/变速/间隔/海拔/精度直接写进 TrackCore，
     * 不碰 moved / 计时 / state —— 地图不会跳回起点。
     *
     * 调用时机：从参数页切回跑步页（selectTab(0)）、切到别的 App（onPause）。
     *
     * 之前跑动中改参数没有热更新入口，只能停掉再开始；而 start() 会把 moved 清零、
     * 位置瞬间跳回起点 —— 小程序会立刻判定异常。
     */
    private void applyRunningParams() {
        com.runfast.app.TrackCore e = com.runfast.app.TrackCore.get();
        if (!e.isRunning() && !e.isPaused()) return;
        try {
            double speed = speedFromPace();
            double variation = Double.parseDouble(inputVariation.getText().toString()) / 100.0;
            double interval = Double.parseDouble(inputInterval.getText().toString());
            if (interval < com.runfast.app.data.Params.INTERVAL_MIN_SEC) {
                interval = com.runfast.app.data.Params.INTERVAL_MIN_SEC;
            }
            if (interval > com.runfast.app.data.Params.INTERVAL_MAX_SEC) {
                interval = com.runfast.app.data.Params.INTERVAL_MAX_SEC;
            }
            double alt = Double.parseDouble(inputAltitude.getText().toString());
            double acc = Double.parseDouble(inputAcceleration.getText().toString());
            e.updateParams(speed, variation, interval, alt, acc);
        } catch (Throwable ignored) { }
    }

    private void loadParams() {
        try {
            com.runfast.app.data.Params p = com.runfast.app.data.Params.load(this);
            if (inputSpeed != null) {
                inputSpeed.setText(String.format(java.util.Locale.US, "%.2f", p.speedMps()));
            }
            if (inputSpm != null) {
                inputSpm.setText(p.stepSpm >= com.runfast.app.data.Params.SPM_MIN
                        ? String.valueOf(p.stepSpm) : "");
            }
            if (inputTargetKm != null) inputTargetKm.setText(fmt(p.targetKm));
            if (inputRepetitions != null) inputRepetitions.setText(String.valueOf(Math.max(1, p.reps)));
            if (inputInterval != null) inputInterval.setText(fmt(p.intervalSec));
            if (inputAltitude != null) inputAltitude.setText(fmt(p.altitude));
            if (inputAcceleration != null) inputAcceleration.setText(fmt(p.accuracy));
            if (inputVariation != null) inputVariation.setText(String.valueOf(p.variationPct));
            if (inputSpeedQuick != null) {
                inputSpeedQuick.setText(String.format(java.util.Locale.US, "%.1f", p.speedMps()));
            }
            if (inputLoops != null) {
                inputLoops.setText(String.valueOf(Math.max(1, p.reps)));
            }
        } catch (Throwable ignored) { }
    }

    /**
     * 主页快捷输入：速度以 m/s 显示，与参数页的「配速 x'yy"」互为倒数的同一件事。
     * 两边任一处改动都同步到另一处，参数保存仍然走参数页那套逻辑。
     */
    private void bindQuickInputs() {
        if (inputSpeedQuick != null) {
            inputSpeedQuick.addTextChangedListener(new android.text.TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
                @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
                @Override public void afterTextChanged(android.text.Editable e) {
                    if (syncingQuick) return;
                    double v = numOr(inputSpeedQuick, 0);
                    if (v < 0.5 || v > 20.0) return;
                    int sec = (int) Math.round(1000.0 / v);
                    sec = Math.max(com.runfast.app.data.Params.PACE_MIN_SEC,
                            Math.min(com.runfast.app.data.Params.PACE_MAX_SEC, sec));
                    syncingQuick = true;
                    try {
                        if (inputSpeed != null) {
                            inputSpeed.setText(String.format(java.util.Locale.US, "%.2f", v));
                        }
                    } finally {
                        syncingQuick = false;
                    }
                }
            });
        }
        if (inputLoops != null) {
            inputLoops.addTextChangedListener(new android.text.TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
                @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
                @Override public void afterTextChanged(android.text.Editable e) {
                    if (syncingQuick) return;
                    int n = (int) numOr(inputLoops, 1);
                    if (n < 1) return;
                    syncingQuick = true;
                    try {
                        if (inputRepetitions != null) inputRepetitions.setText(String.valueOf(n));
                    } finally {
                        syncingQuick = false;
                    }
                }
            });
        }
    }

    /**
     * 目标公里宽容解析：允许 "10" / "10km" / "10公里" / "10.5 KM" / "十公里" 之外的写法。
     * 之前直接 Double.parseDouble，用户填个 "10km" 就静默变成 0，
     * 然后悄悄退回 reps 分支，跑一圈就停了 —— 现场完全看不出来。
     */
    private double parseKm(String raw) {
        if (raw == null) return 0;
        String s = raw.trim().toLowerCase();
        if (s.isEmpty()) return 0;
        s = s.replace("公里", "").replace("千米", "").replace("km", "").trim();
        try {
            double v = Double.parseDouble(s);
            return v > 0 ? v : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    private static double numOr(android.widget.EditText et, double fallback) {
        try {
            String t = et.getText().toString().trim();
            return t.isEmpty() ? fallback : Double.parseDouble(t);
        } catch (Throwable e) {
            return fallback;
        }
    }

    private static String fmt(double v) {
        if (v == Math.rint(v)) return String.valueOf((long) v);
        return String.valueOf(v);
    }

    private void bumpSpeed(double delta) {
        // 输入框里是速度，加减就直接作用于速度。
        // 每步 0.05 m/s：1.60 -> 1.65 大约快 12 秒配速，手感合适。
        double v = getSpeedMps();
        if (v <= 0) v = 1.60;          // 默认 10'25"
        v += delta;                     // delta 已是 ±0.05
        double lo = 1000.0 / 900;       // 15'00"
        double hi = 1000.0 / 180;       // 3'00"
        if (v < lo) v = lo;
        if (v > hi) v = hi;
        setSpeedMps(v);
    }

    // ---------------- KML ----------------

    private void processKmlFile(Uri uri) {
        try {
            InputStream in = getContentResolver().openInputStream(uri);
            if (in == null) {
                toast("无法读取轨迹文件");
                return;
            }
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            DocumentBuilder b = f.newDocumentBuilder();
            Document doc = b.parse(in);
            NodeList list = doc.getElementsByTagName("coordinates");
            if (list.getLength() == 0) {
                toast("未找到坐标数据");
                return;
            }
            parseCoordinates(list.item(0).getTextContent().trim());
            recalc();
            loadedLabel = uri.toString();
            showInfo();
            trackMap.setTrack(points, cumulative);
            rememberKml(uri);
        } catch (Exception e) {
            Log.e(LOG_TAG, "处理 KML 出错", e);
            toast("处理轨迹文件时出错");
        }
    }

    private boolean loadFromStream(InputStream in, String label) {
        try {
            // 用新的 core.KmlReader 解析
            List<com.runfast.app.core.Route> parsed =
                    com.runfast.app.core.KmlReader.read(in);
            if (parsed.isEmpty()) {
                Log.e(LOG_TAG, "KML 里没有可用轨迹: " + label);
                return false;
            }

            List<Track> found = new ArrayList<Track>();
            for (com.runfast.app.core.Route r : parsed) {
                Track t = new Track();
                t.name = r.name();
                for (com.runfast.app.core.Route.Point p : r.points()) {
                    t.pts.add(new TrackCore.Point(p.lat, p.lon));
                }
                double[] cum = r.cumulative();
                for (double v : cum) t.cum.add(v);
                t.total = r.length();
                if (t.pts.size() >= 2) found.add(t);
            }

            if (found.isEmpty()) {
                Log.e(LOG_TAG, "转换后没有可用轨迹: " + label);
                return false;
            }

            tracks.clear();
            tracks.addAll(found);
            loadedLabel = label;
            // 优先恢复上次用的那条，找不到才退回第一条
            Track restore = restoreTrackByName(found);
            switchTrack(restore != null ? restore : found.get(0));
            return true;
        } catch (Throwable e) {
            Log.e(LOG_TAG, "解析 KML 失败: " + label, e);
            return false;
        }
    }

    /** 按上次记住的路线名找回来；找不到返回 null */
    private Track restoreTrackByName(List<Track> found) {
        try {
            com.runfast.app.data.Params p = com.runfast.app.data.Params.load(this);
            if (p.trackName == null || p.trackName.isEmpty()) return null;
            for (Track t : found) {
                if (p.trackName.equals(t.name)) {
                    Log.d(LOG_TAG, "恢复上次路线: " + p.trackName);
                    return t;
                }
            }
            Log.d(LOG_TAG, "上次的路线不在这次的文件里: " + p.trackName);
        } catch (Throwable ignored) { }
        return null;
    }

    /** 读出 KML 里所有 Placemark，每条一条轨迹 */
    private List<Track> parsePlacemarks(Document doc) {
        List<Track> out = new ArrayList<Track>();
        NodeList pms = doc.getElementsByTagName("Placemark");
        for (int i = 0; i < pms.getLength(); i++) {
            org.w3c.dom.Element pm = (org.w3c.dom.Element) pms.item(i);
            NodeList cn = pm.getElementsByTagName("coordinates");
            if (cn.getLength() == 0) continue;

            Track t = new Track();
            String nm = "";
            NodeList nn = pm.getElementsByTagName("name");
            if (nn.getLength() > 0) nm = nn.item(0).getTextContent().trim();
            t.name = nm.isEmpty() ? ("Route" + (out.size() + 1)) : nm;

            String text = cn.item(0).getTextContent().trim();
            for (String tok : text.split("\\s+")) {
                String[] a = tok.split(",");
                if (a.length < 2) continue;
                try {
                    t.pts.add(new TrackCore.Point(
                            Double.parseDouble(a[1]), Double.parseDouble(a[0])));
                } catch (Exception ignored) { }
            }
            if (t.pts.size() < 2) continue;

            TrackCore.Point f0 = t.pts.get(0);
            TrackCore.Point l0 = t.pts.get(t.pts.size() - 1);
            if (Math.abs(f0.lat - l0.lat) < 1e-9 && Math.abs(f0.lon - l0.lon) < 1e-9) {
                t.pts.remove(t.pts.size() - 1);
            }

            double acc = 0;
            t.cum.add(0.0);
            for (int k = 1; k < t.pts.size(); k++) {
                acc += distMeters(t.pts.get(k - 1), t.pts.get(k));
                t.cum.add(acc);
            }
            acc += distMeters(t.pts.get(t.pts.size() - 1), t.pts.get(0));
            t.total = acc;
            out.add(t);
        }
        return out;
    }

    /** 切换到指定轨迹 */
    /** 列出已保存的自绘路线，选一条加载 */
    private void pickDrawnRoute() {
        try {
            String raw = getSharedPreferences("drawn_routes", MODE_PRIVATE)
                    .getString("list", "[]");
            org.json.JSONArray list = new org.json.JSONArray(raw);

            if (list.length() == 0) {
                toast("还没有画过路线，点「绘制」去画一条");
                return;
            }

            final java.util.List<Track> drawn = new ArrayList<>();
            final java.util.List<String> names = new ArrayList<>();

            for (int i = 0; i < list.length(); i++) {
                org.json.JSONObject o = list.getJSONObject(i);
                String name = o.optString("name", "自绘" + (i + 1));
                org.json.JSONArray pts = o.optJSONArray("points");
                if (pts == null || pts.length() < 2) continue;

                Track t = new Track();
                t.name = name;
                for (int k = 0; k < pts.length(); k++) {
                    org.json.JSONArray one = pts.getJSONArray(k);
                    double lon = one.getDouble(0);
                    double lat = one.getDouble(1);
                    // 画的时候存的是 WGS-84，加载后按路线处理
                    t.pts.add(new TrackCore.Point(lat, lon));
                }
                // 首尾相接的点去掉
                TrackCore.Point f = t.pts.get(0);
                TrackCore.Point l = t.pts.get(t.pts.size() - 1);
                if (Math.abs(f.lat - l.lat) < 1e-9 && Math.abs(f.lon - l.lon) < 1e-9) {
                    t.pts.remove(t.pts.size() - 1);
                }
                if (t.pts.size() < 2) continue;

                // 累计距离
                double acc = 0;
                t.cum.add(0.0);
                for (int k = 1; k < t.pts.size(); k++) {
                    acc += distMeters(t.pts.get(k - 1), t.pts.get(k));
                    t.cum.add(acc);
                }
                acc += distMeters(t.pts.get(t.pts.size() - 1), t.pts.get(0));
                t.total = acc;

                drawn.add(t);
                names.add(String.format("%s · %d 点 · %.0f 米", name, t.pts.size(), t.total));
            }

            if (drawn.isEmpty()) {
                toast("已画的路线都不完整（少于 2 点）");
                return;
            }

            String[] items = names.toArray(new String[0]);
            new AlertDialog.Builder(this)
                    .setTitle("选择自绘路线")
                    .setItems(items, (d, which) -> {
                        Track t = drawn.get(which);
                        tracks.clear();
                        tracks.add(t);
                        loadedLabel = t.name;
                        switchTrack(t);
                        toast("已加载：" + t.name + " · " + String.format("%.0f 米", t.total));
                    })
                    .setNeutralButton("管理（删除全部）", (d, w) -> confirmClearDrawn())
                    .setNegativeButton("取消", null)
                    .show();
        } catch (Throwable e) {
            Log.e(LOG_TAG, "pickDrawnRoute failed", e);
            toast("读取失败：" + e.getMessage());
        }
    }

    private void confirmClearDrawn() {
        new AlertDialog.Builder(this)
                .setTitle("删除全部自绘路线？")
                .setMessage("这个操作无法恢复。")
                .setPositiveButton("删除", (d, w) -> {
                    getSharedPreferences("drawn_routes", MODE_PRIVATE)
                            .edit().putString("list", "[]").apply();
                    toast("已清空");
                })
                .setNegativeButton("取消", null)
                .show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) return;

        if (requestCode == 9001 && data.hasExtra("route_name")) {
            loadDrawnByName(data.getStringExtra("route_name"));
        } else if (requestCode == 9002 && data.hasExtra("kml_path")) {
            // 从仓库下载回来的 KML，直接读进来用
            String path = data.getStringExtra("kml_path");
            String name = data.getStringExtra("route_name");
            try {
                java.io.InputStream in = new java.io.FileInputStream(path);
                boolean ok = loadFromStream(in, name == null ? "路线库" : name);
                in.close();
                if (ok) {
                    kmlFilePath.setText(name == null ? "路线库" : name);
                    selectTab(0);
                    toast("已加载：" + name);
                } else {
                    toast("这条路线解析失败");
                }
            } catch (Throwable e) {
                toast("读取失败：" + e.getMessage());
            }
        }
    }

    /** 按名字加载某条自绘路线（绘制页保存后回调用） */
    private void loadDrawnByName(String targetName) {
        try {
            String raw = getSharedPreferences("drawn_routes", MODE_PRIVATE)
                    .getString("list", "[]");
            org.json.JSONArray list = new org.json.JSONArray(raw);

            for (int i = list.length() - 1; i >= 0; i--) {
                org.json.JSONObject o = list.getJSONObject(i);
                if (!targetName.equals(o.optString("name", ""))) continue;

                org.json.JSONArray pts = o.optJSONArray("points");
                if (pts == null || pts.length() < 2) break;

                Track t = new Track();
                t.name = o.optString("name", "自绘");

                for (int k = 0; k < pts.length(); k++) {
                    org.json.JSONArray one = pts.getJSONArray(k);
                    t.pts.add(new TrackCore.Point(one.getDouble(1), one.getDouble(0)));
                }
                // 去掉闭合的重复尾点
                TrackCore.Point f = t.pts.get(0);
                TrackCore.Point l = t.pts.get(t.pts.size() - 1);
                if (Math.abs(f.lat - l.lat) < 1e-9 && Math.abs(f.lon - l.lon) < 1e-9) {
                    t.pts.remove(t.pts.size() - 1);
                }

                double acc = 0;
                t.cum.add(0.0);
                for (int k = 1; k < t.pts.size(); k++) {
                    acc += distMeters(t.pts.get(k - 1), t.pts.get(k));
                    t.cum.add(acc);
                }
                acc += distMeters(t.pts.get(t.pts.size() - 1), t.pts.get(0));
                t.total = acc;

                tracks.clear();
                tracks.add(t);
                loadedLabel = t.name;
                switchTrack(t);
                selectTab(0);   // 切到跑步页，直接能点开始
                toast(String.format("已加载「%s」· %.0f 米", t.name, t.total));
                return;
            }
            toast("没找到刚保存的路线");
        } catch (Throwable e) {
            Log.e(LOG_TAG, "loadDrawnByName failed", e);
            toast("加载失败：" + e.getMessage());
        }
    }

    private void switchTrack(Track t) {
        if (t == null) return;
        // 引擎已经拿着旧轨迹在跑，这时候换轨只会让地图和实际位置对不上
        if (com.runfast.app.TrackCore.get().isRunning()) {
            toast("请先结束当前跑步再换路线");
            return;
        }
        currentTrack = t;
        points.clear();
        points.addAll(t.pts);
        cumulative.clear();
        cumulative.addAll(t.cum);
        totalDistance = t.total;
        lastPickedTrack = t.name == null ? "" : t.name;
        showInfo();
        if (trackMap != null) trackMap.setTrack(points, cumulative);
        if (tvTrackCount != null) tvTrackCount.setText(tracks.size() + " 条路线");
    }

    /** 目标距离 -> 选哪条路线（短用短、长用长） */
    private Track pickTrack(double targetKm) {
        if (tracks.isEmpty()) return null;
        if (tracks.size() == 1) return tracks.get(0);
        List<Track> sorted = new ArrayList<Track>(tracks);
        java.util.Collections.sort(sorted, new java.util.Comparator<Track>() {
            @Override
            public int compare(Track a, Track b) {
                return Double.compare(a.total, b.total);
            }
        });
        double m = targetKm * 1000;
        if (m < 2200) return sorted.get(0);
        if (m < 4500) return sorted.get(sorted.size() / 2);
        return sorted.get(sorted.size() - 1);
    }

    private void loadDefaultKml() {
        // 1) 优先用包内的三路线（参数页一打开就有东西，不用手动导入）
        try {
            InputStream in = getResources().openRawResource(R.raw.tracks);
            boolean ok = loadFromStream(in, "内置路线");
            in.close();
            if (ok) {
                kmlFilePath.setText("内置路线（三条）");
                return;
            }
        } catch (Exception e) {
            Log.e(LOG_TAG, "built-in kml failed", e);
        }

        // 2) 内置失败才退回上次导入的
        File last = new File(getFilesDir(), "last.kml");
        if (last.exists()) {
            try {
                InputStream in = new FileInputStream(last);
                boolean ok = loadFromStream(in, "上次路径");
                in.close();
                if (ok) {
                    kmlFilePath.setText("上次路径（last.kml）");
                    return;
                }
            } catch (Exception ignored) { }
        }
    }

    /** 把导入的 KML 复制到私有目录，下次启动自动加载 */
    private void rememberKml(Uri uri) {
        try {
            InputStream in = getContentResolver().openInputStream(uri);
            if (in == null) return;
            FileOutputStream out = new FileOutputStream(new File(getFilesDir(), "last.kml"));
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            out.close();
        } catch (Exception e) {
            Log.e(LOG_TAG, "保存 KML 失败", e);
        }
    }

    private void parseCoordinates(String text) {
        points.clear();
        for (String tok : text.split("\\s+")) {
            if (tok.isEmpty()) continue;
            String[] a = tok.split(",");
            if (a.length >= 2) {
                try {
                    points.add(new TrackCore.Point(Double.parseDouble(a[1]), Double.parseDouble(a[0])));
                } catch (NumberFormatException ignored) { }
            }
        }
    }

    private void recalc() {
        cumulative.clear();
        cumulative.add(0.0);
        for (int i = 1; i < points.size(); i++) {
            cumulative.add(cumulative.get(i - 1) + distMeters(points.get(i - 1), points.get(i)));
        }
        totalDistance = cumulative.isEmpty() ? 0 : cumulative.get(cumulative.size() - 1);
    }

    /** 球面距离（Haversine）：对 3~5 米这种密集采样也稳定，精度到厘米级 */
    private double distMeters(TrackCore.Point p1, TrackCore.Point p2) {
        final double R = 6371000.0;
        double r1 = Math.toRadians(p1.lat), r2 = Math.toRadians(p2.lat);
        double dLat = Math.toRadians(p2.lat - p1.lat);
        double dLon = Math.toRadians(p2.lon - p1.lon);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(r1) * Math.cos(r2) * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        if (a <= 0) return 0;
        return 2 * R * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }
    private void showInfo() {
        kmlInfo.setText(String.format("路径点 %d · 总距离 %.2f 米", points.size(), totalDistance));
    }

    // ---------------- 运行 ----------------

    private void startRun() {
        // 点开始 → 地图聚焦到路线区域（像高德定位后放大）
        if (trackMap != null) trackMap.focusRoute();

        if (points.size() < 2) {
            toast("请先选择轨迹文件");
            return;
        }
        double speed, interval, alt, acc, variation;
        int reps;
        try {
            speed = speedFromPace();
            interval = Double.parseDouble(inputInterval.getText().toString());
            alt = Double.parseDouble(inputAltitude.getText().toString());
            acc = Double.parseDouble(inputAcceleration.getText().toString());
            variation = Double.parseDouble(inputVariation.getText().toString()) / 100.0;
            reps = Math.max(1, (int) numOr(inputRepetitions, 1));
        } catch (Exception e) {
            toast("参数格式不对");
            return;
        }
        if (reps < 1) reps = 1;

        double customKm = parseKm(inputTargetKm.getText().toString());

        // 不再按目标距离自动换路线。
        // 原来填 10km 会把你选的「外沿466」悄悄换成「运动场654」，
        // 结果跑完一圈就停，看起来像目标没生效 —— 其实是换了条轨道。
        // 用户选什么就跑什么。

        if (customKm == 0 && reps <= 1) {
            toast("没读到目标距离，按轨迹跑一圈（约 "
                    + Math.round(totalDistance) + " m）");
        }

        double target;
        if (customKm > 0) {
            target = customKm * 1000.0;
            if (target < 200) target = 200;
            if (target > 100000) target = 100000;
        } else {
            target = totalDistance * reps;
        }

        String trackName = currentTrack != null ? currentTrack.name : loadedLabel;
        toast(String.format("%s · 目标 %.2f 公里 · %.1f 圈",
                trackName, target / 1000.0, target / Math.max(1.0, totalDistance)));
        saveParams();
        TrackCore.get().configure(this, points, cumulative, totalDistance, target,
                speed, variation, interval, alt, acc);
        TrackCore.get().addListener(this);

        // 模拟位置授权守卫：AppOps 没放开的话，注入会被系统静默丢弃，
        // 跑起来也白跑 —— 这里先拦一道，直接把修法摆出来。
        // 定位总开关关着时，AppOps 给再高的权限也写不进去
        try {
            android.location.LocationManager lm0 = (android.location.LocationManager)
                    getSystemService(LOCATION_SERVICE);
            if (lm0 != null && !lm0.isLocationEnabled()) {
                new AlertDialog.Builder(this)
                        .setTitle("系统定位是关的")
                        .setMessage("下拉菜单里的「位置信息」没打开。\n\n"
                                + "这个关着的时候，模拟位置写进去会被系统直接丢掉，"
                                + "跑起来地图也不会动。\n\n先打开定位，再点开始。")
                        .setPositiveButton("知道了", null)
                        .show();
                return;
            }
        } catch (Throwable ignored) { }

        if (!com.runfast.app.util.MockGuard.isAllowed(this)) {
            showMockFixDialog();
            return;
        }

        if (!TrackCore.get().start()) {
            toast("轨迹点不足");
            return;
        }
        // 记录本次跑步的步数基线：平均步频只用「这趟」的步数
        stepBaseAtStart = com.runfast.app.util.StepMonitor.get(this).getStepCount();
        lastAvgElapsedSec = 0;
        // 把实际生效的目标摊开讲，避免「我明明设了 10km」这类误会
        final double fTarget = target;
        final double fPath = totalDistance;
        ui.post(() -> toast(String.format(java.util.Locale.US,
                "目标 %.2f km｜轨迹 %.0f m｜需跑 %.1f 圈",
                fTarget / 1000.0, fPath,
                fPath > 0 ? fTarget / fPath : 0)));

        try {
            androidx.core.content.ContextCompat.startForegroundService(
                    this, new Intent(this, GeoService.class));
        } catch (Throwable e) {
            Log.e(LOG_TAG, "启动 GeoService 失败", e);
            toast("定位服务启动失败：" + e.getMessage());
        }
        if (Settings.canDrawOverlays(this) || Settings.canDrawOverlays(getApplicationContext())) {
            startService(new Intent(this, WidgetService.class));
        }
        askBatteryWhitelistOnce();
        updateButtons();
    }

    /** 终止前确认：跑了一半的记录丢了找不回来 */
    /** 通知权限被拒时前台服务站不住，开跑前先要一次 */
    private void requestNotificationsIfNeeded() {
        if (android.os.Build.VERSION.SDK_INT < 33) return;
        try {
            if (androidx.core.content.ContextCompat.checkSelfPermission(this,
                    "android.permission.POST_NOTIFICATIONS")
                    == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                return;
            }
            androidx.core.app.ActivityCompat.requestPermissions(this,
                    new String[]{"android.permission.POST_NOTIFICATIONS"}, 1001);
        } catch (Throwable ignored) { }
    }

    private void updateStepVibLabel(android.view.View v) {
        if (!(v instanceof android.widget.Button)) {
            if (!(v instanceof androidx.appcompat.widget.AppCompatButton)) return;
        }
        android.widget.TextView tv = (android.widget.TextView) v;
        if (!com.runfast.app.util.StepVibrator.isSupported(this)) {
            tv.setText("震动模拟步伐（本机不支持）");
            v.setEnabled(false);
            return;
        }
        int spm = com.runfast.app.util.StepVibrator.getSpm();
        tv.setText(com.runfast.app.util.StepVibrator.isRunning()
                ? "震动模拟步伐：开（" + spm + " 步/分）"
                : "震动模拟步伐：关");
    }

    /**
     * 震动模拟步伐：手机放桌上，马达按步频节奏敲，加速度计收到周期性冲击。
     * 能不能被计步算法认成「一步」要看具体实现 —— 这是让手机真的产生加速度，
     * 不是伪造传感器读数（那需要 MANAGE_SENSORS，无 root 拿不到）。
     */
    private void toggleStepVib(android.view.View v) {
        if (com.runfast.app.util.StepVibrator.isRunning()) {
            com.runfast.app.util.StepVibrator.stop(this);
            toast("已停止震动");
            updateStepVibLabel(v);
            return;
        }

        // 频率跟着配速走：160~190 步/分对应 4'30"~6'30"
        final String[] spms = {"160 步/分", "170 步/分", "180 步/分", "190 步/分"};
        final int[] vals = {160, 170, 180, 190};

        new AlertDialog.Builder(this)
                .setTitle("震动模拟步伐")
                .setItems(spms, (d, which) -> {
                    boolean ok = com.runfast.app.util.StepVibrator.start(this, vals[which]);
                    if (ok) {
                        toast("已开：" + vals[which] + " 步/分\n手机放硬桌面，别套厚壳");
                    } else {
                        toast("本机振动马达不可用");
                    }
                    updateStepVibLabel(v);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 模拟位置授权修复引导。
     * 普通应用改不了 AppOps（MANAGE_APP_OPS_MODES 是系统权限），
     * 所以这里给两条路：一次性 ADB（永久） / 开发者选项重选（零门槛）。
     */
    private void showMockFixDialog() {
        int mode = com.runfast.app.util.MockGuard.checkMode(this);
        String modeStr = com.runfast.app.util.MockGuard.modeText(mode);

        String msg = "系统当前拒绝写入模拟位置（AppOps：" + modeStr + "）。\n\n"
                + "这种情况下位置写入会被静默丢弃，跑起来地图也不会动。\n\n"
                + "【方式一】ADB 一次性授权（推荐，永久有效）\n"
                + "连电脑执行这一行：\n"
                + "adb shell appops set " + getPackageName() + " android:mock_location allow\n\n"
                + "【方式二】开发者选项重选\n"
                + "选择模拟位置信息应用 → 先改「无」→ 再选「Runfast」";

        new AlertDialog.Builder(this)
                .setTitle("定位授权需要修复")
                .setMessage(msg)
                .setPositiveButton("复制 ADB 命令", (d, w) -> {
                    com.runfast.app.util.MockGuard.copyAdbCommand(this);
                    toast("命令已复制，连电脑粘贴执行");
                })
                .setNeutralButton("去开发者选项", (d, w) -> {
                    if (!com.runfast.app.util.MockGuard.openDevSettings(this)) {
                        toast("没能直接打开，手动进：设置 → 系统 → 开发者选项");
                    }
                })
                .setNegativeButton("先不跑", null)
                .show();
    }

    /**
     * 定位自检：把 MockEngine 的运行状态全摊开，
     * 一眼看出是"没选中模拟位置应用"还是"provider 注册失败"。
     */
    private void showSelfCheck() {
        StringBuilder sb = new StringBuilder();

        // 1) 当前 App 有没有被选为模拟位置应用
        String mockApp = null;
        try {
            mockApp = android.provider.Settings.Secure.getString(
                    getContentResolver(), "mock_location");
        } catch (Throwable ignored) { }

        String self = getPackageName();
        sb.append("模拟位置应用：");
        if (self.equals(mockApp)) {
            sb.append("✅ 已选中本应用");
        } else if (mockApp == null || mockApp.isEmpty()) {
            sb.append("❌ 未设置\n");
            sb.append("   去 设置 → 开发者选项 → 选择模拟位置信息应用\n");
            sb.append("   选「Runfast」");
        } else {
            sb.append("❌ 选的是 ").append(mockApp).append("\n");
            sb.append("   要改成「Runfast」");
        }
        sb.append("\n\n");

        // 2) provider 注册状态
        sb.append("provider 注册：");
        int okN = com.runfast.app.service.MockEngine.okProviders;
        sb.append(okN).append("/2");
        if (okN == 0) sb.append("  ❌ 全部失败");
        else if (okN == 1) sb.append("  ⚠️ 只有一个成功");
        else sb.append("  ✅");
        sb.append("\n\n");

        // 3) 注入统计
        int ok = com.runfast.app.service.MockEngine.injectOk;
        int fail = com.runfast.app.service.MockEngine.injectFail;
        sb.append("注入成功：").append(ok).append(" 次");
        if (ok > 0) sb.append("  ✅");
        sb.append("\n");
        sb.append("注入失败：").append(fail).append(" 次");
        if (fail > 0) sb.append("  ⚠️");
        sb.append("\n\n");

        long at = com.runfast.app.service.MockEngine.lastInjectAt;
        if (at > 0) {
            sb.append("最后注入：");
            sb.append(new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
                    .format(new java.util.Date(at)));
            sb.append("\n位置：");
            sb.append(String.format("%.6f, %.6f",
                    com.runfast.app.service.MockEngine.lastLat,
                    com.runfast.app.service.MockEngine.lastLon));
            sb.append("\n\n");
        } else {
            sb.append("最后注入：还没有\n\n");
        }

        // 4) AppOps —— 这才是 Android 6+ 真正的门
        sb.append("\n── 系统授权 ──\n");
        int opMode = com.runfast.app.util.MockGuard.checkMode(this);
        sb.append("AppOps 模拟位置：").append(com.runfast.app.util.MockGuard.modeText(opMode));
        if (opMode != android.app.AppOpsManager.MODE_ALLOWED) {
            sb.append("\n   这一步没过，位置写入会被静默丢弃 → 蓝点不动");
            sb.append("\n   点下面「修复授权」一次性搞定");
        }
        sb.append("\n\n");

        // 5) 系统定位总开关 —— Android 17 实测踩过：
        //    AppOps 明明 allow，但总开关是关的，写入照样被丢弃，日志里屁都没有。
        boolean locOn = false;
        try {
            android.location.LocationManager lm0 = (android.location.LocationManager)
                    getSystemService(LOCATION_SERVICE);
            locOn = lm0 != null && lm0.isLocationEnabled();
        } catch (Throwable ignored) { }

        sb.append("\n── 系统定位 ──\n");
        sb.append("定位总开关：").append(locOn ? "开启 ✅" : "关闭 ❌");
        if (!locOn) {
            sb.append("\n   这个关着的话，前面授权再对也白搭 ——");
            sb.append("\n   位置写进去会被系统直接丢掉");
            sb.append("\n   下拉菜单打开「位置信息」再试");
        }
        sb.append("\n\n");

        // 6) 定位源 —— 网络定位开着的话，WiFi/基站会盖掉模拟的 GPS
        sb.append("── 定位源 ──\n");

        boolean netLoc = false;
        try {
            String provs = android.provider.Settings.Secure.getString(
                    getContentResolver(), "location_providers_allowed");
            netLoc = provs != null && (provs.contains("network") || provs.contains("fused"));
        } catch (Throwable ignored) { }

        int wifiScan = 0;
        try {
            wifiScan = android.provider.Settings.Global.getInt(
                    getContentResolver(), "wifi_scan_always_enabled", 0);
        } catch (Throwable ignored) { }

        boolean wifiOn = false;
        try {
            android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager)
                    getApplicationContext().getSystemService(WIFI_SERVICE);
            wifiOn = wm != null && wm.isWifiEnabled();
        } catch (Throwable ignored) { }

        sb.append("网络定位：").append(netLoc ? "开启 ⚠️" : "关闭 ✅").append("\n");
        sb.append("WiFi 扫描：").append(wifiScan == 1 ? "开启 ⚠️ 会用 WiFi 定位" : "关闭 ✅").append("\n");
        sb.append("WiFi 连接：").append(wifiOn ? "已连 ⚠️" : "未连 ✅");

        if (netLoc || wifiScan == 1 || wifiOn) {
            sb.append("\n\n💡 地图还显示真实位置的话：\n");
            sb.append("微信/高德会拿 WiFi、基站算出位置，\n");
            sb.append("这个算出来的位置优先级比 GPS 高，\n");
            sb.append("我们模拟的 GPS 就被盖掉了。\n\n");
            sb.append("关掉这两项再跑：\n");
            sb.append("1. 设置 → 位置信息 → WiFi 和蓝牙扫描 → 关\n");
            sb.append("2. 下拉菜单 → 关 WiFi（留移动数据）");
        }

        sb.append("\n\n");

        // 5) 错误
        String err = com.runfast.app.service.MockEngine.lastError;
        if (err != null && !err.isEmpty()) {
            sb.append("最近错误：\n").append(err);
        } else {
            sb.append("最近错误：无");
        }

        new AlertDialog.Builder(this)
                .setTitle("定位自检")
                .setMessage(sb.toString())
                .setPositiveButton("关闭", null)
                .setNeutralButton("修复授权", (d, w) -> showMockFixDialog())
                .setNegativeButton("测试注入", (d, w) -> {
                    // 直接往操场写一次位置，看系统认不认
                    com.runfast.app.service.MockEngine eng =
                            new com.runfast.app.service.MockEngine();
                    if (!eng.prepare(this)) {
                        toast("provider 注册失败：" + com.runfast.app.service.MockEngine.lastError);
                        return;
                    }
                    eng.inject(23.1813254, 108.2758051, 20, 0f, 2.8f, 5f);
                    toast("已向操场写一次位置，去地图看看蓝点在不在那边");
                })
                .show();
    }

    private void confirmStop() {
        TrackCore e = TrackCore.get();
        boolean hasData = e.getDistance() > 50;   // 超过 50 米才值得提醒

        if (!hasData) {
            stopRun();
            return;
        }

        String km = String.format("%.2f", e.getDistance() / 1000.0);
        long sec = (long) e.elapsedSec();
        String time = String.format("%02d:%02d", sec / 60, sec % 60);

        new AlertDialog.Builder(this)
                .setTitle("确认终止本次跑步？")
                .setMessage("已跑 " + km + " 公里，用时 " + time
                        + "。\n\n终止后本次记录会保存，但不能再继续。")
                .setPositiveButton("终止", (d, w) -> stopRun())
                .setNegativeButton("继续跑", null)
                .show();
    }

    private void stopRun() {
        // 跑完回到全局视角
        if (trackMap != null) trackMap.showCampus();

        TrackCore.get().stop();
        stopService(new Intent(this, GeoService.class));
        if (WidgetService.alive) stopService(new Intent(this, WidgetService.class));
        progressBar.setProgress(0);
        trackMap.setProgress(0);
        if (tvDistance != null) tvDistance.setText("0.00");
        if (tvTime != null) tvTime.setText("00:00");
        // 本次跑步结束：把基线挪到当前步数，差值归零，平均步频立刻回到空闲态。
        // （TrackCore.stop() 不会清 startedAtMs，elapsedSec 仍然是上一趟的值，
        //   所以不能只把基线清零——那样会把整趟步数当成"当前累计"重新算一遍。）
        stepBaseAtStart = com.runfast.app.util.StepMonitor.get(this).getStepCount();
        lastAvgElapsedSec = 0;
        updateAvgSpm();
        updateButtons();
    }

    private void toggleFloating() {
        if (!Settings.canDrawOverlays(this)) {
            toast("请先授予悬浮窗权限");
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
            return;
        }
        if (WidgetService.alive) {
            stopService(new Intent(this, WidgetService.class));
            toast("悬浮窗已关闭");
        } else {
            startService(new Intent(this, WidgetService.class));
            toast("悬浮窗已开启，可切到其他 App");
        }
    }

    private void askBatteryWhitelistOnce() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm == null || pm.isIgnoringBatteryOptimizations(getPackageName())) return;
        if (getSharedPreferences("fr", MODE_PRIVATE).getBoolean("batt_asked", false)) return;
        getSharedPreferences("fr", MODE_PRIVATE).edit().putBoolean("batt_asked", true).apply();
        try {
            new AlertDialog.Builder(this)
                    .setTitle("避免被系统杀掉")
                    .setMessage("把本应用加入电池优化白名单，锁屏后跑动才不会中断。")
                    .setPositiveButton("Settings", (d, w) -> {
                        try {
                            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                    Uri.parse("package:" + getPackageName()));
                            startActivity(i);
                        } catch (Exception ignored) { }
                    })
                    .setNegativeButton("Later", null)
                    .show();
        } catch (Exception ignored) { }
    }

    private void refreshFloatingLabel() {
        statusText.setText("v" + appVer + "  |  " + loadedLabel);
    }

    private void updateButtons() {
        TrackCore e = TrackCore.get();
        boolean hasPath = points.size() >= 2;
        boolean running = e.isRunning();
        boolean paused = e.isPaused();
        boolean idle = !running && !paused;

        // 状态驱动显隐：空闲只露「开始」，跑中露「暂停/终止」，暂停露「恢复/终止」。
        // GONE 的按钮不参与 layout_weight 分配，剩余按钮自动均分整行宽度。
        btnStart.setVisibility(idle ? View.VISIBLE : View.GONE);
        btnPause.setVisibility(running ? View.VISIBLE : View.GONE);
        btnResume.setVisibility(paused ? View.VISIBLE : View.GONE);
        btnStop.setVisibility(idle ? View.GONE : View.VISIBLE);

        // 使能态保持不变，仅 idle 时 start 还要看有没有路线
        btnStart.setEnabled(hasPath && idle);
        btnPause.setEnabled(running);
        btnResume.setEnabled(paused);
        btnStop.setEnabled(running || paused);

        btnFloat.setText(WidgetService.alive ? "关闭悬浮窗" : "开启悬浮窗");
    }

    /** 邀请好友：显示网址 + 二维码，可复制 */
    /** 中英文切换：写入偏好并重建界面 */
    private void pickLanguage() {
        final String[] labels = {"中文", "English"};
        final String[] codes = {"zh", "en"};
        int cur = 0;
        try {
            cur = "en".equals(getSharedPreferences("lang", MODE_PRIVATE).getString("code", "en")) ? 1 : 0;
        } catch (Exception ignored) { }

        new AlertDialog.Builder(this)
                .setTitle("语言设置")
                .setSingleChoiceItems(labels, cur, (d, which) -> {
                    d.dismiss();
                    applyLanguage(codes[which]);
                })
                .setNegativeButton(getString(R.string.cancel), null)
                .show();
    }

    private void applyLanguage(String code) {
        try {
            getSharedPreferences("lang", MODE_PRIVATE).edit().putString("code", code).apply();
            androidx.appcompat.app.AppCompatDelegate.setApplicationLocales(
                    androidx.core.os.LocaleListCompat.forLanguageTags(code));
        } catch (Throwable e) {
            android.util.Log.e("MainActivity", "setApplicationLocales failed", e);
        }
        try {
            recreate();
        } catch (Throwable ignored) { }
    }

    private void showInvite() {
        final String home = "https://github.com/hayes-hz/runfast/releases/download/history-20261213/Runfast-v3.2.2.apk";
        try {
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            int pad = dp(18);
            box.setPadding(pad, pad, pad, 0);

            TextView url = new TextView(this);
            url.setText(home);
            url.setTextSize(11);
            url.setTextColor(0xFF10B981);
            url.setGravity(android.view.Gravity.CENTER);
            url.setTextColor(0xFF10B981);
            url.setPadding(0, 0, 0, dp(4));
            box.addView(url);

            TextView tip = new TextView(this);
            tip.setText("扫码直接下载安装包\n建议用系统浏览器或 Chrome\nUC、微信会拦截下载");
            tip.setTextSize(12);
            tip.setTextColor(0xFF6B7280);
            tip.setGravity(android.view.Gravity.CENTER);
            tip.setPadding(0, dp(6), 0, dp(10));
            box.addView(tip);

            ImageView qr = new ImageView(this);
            qr.setImageResource(R.drawable.qr_download);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(180), dp(180));
            lp.gravity = android.view.Gravity.CENTER_HORIZONTAL;
            qr.setLayoutParams(lp);
            box.addView(qr);

            new AlertDialog.Builder(this)
                    .setTitle("邀请好友下载")
                    .setView(box)
                    .setPositiveButton("Copy link", (d, w) -> {
                        android.content.ClipboardManager cm =
                                (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                        if (cm != null) {
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("url", home));
                            toast("网址已复制");
                        }
                    })
                    .setNegativeButton("关闭", null)
                    .show();
        } catch (Exception e) {
            toast("打开失败：" + e.getMessage());
        }
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    // ---------------- TrackCore.Listener ----------------

    @Override
    public void onTick(double distanceM, double elapsedSec, double speedMps, double progress01, double currentSpeedMps) {
        progressBar.setProgress((int) (progress01 * 100));
        trackMap.setProgress(distanceM, TrackCore.get().getBearing());
        int m = (int) (elapsedSec / 60), s = (int) (elapsedSec % 60);
        if (tvDistance != null) tvDistance.setText(String.format("%.2f", distanceM / 1000.0));
        if (tvTime != null) tvTime.setText(String.format("%02d:%02d", m, s));
        if (tvSpeed != null) tvSpeed.setText(String.format("%.1f", currentSpeedMps));
        if (tvPace != null) {
            String pace = currentSpeedMps > 0.2
                    ? String.format("%d'%02d\"", (int) (1000 / currentSpeedMps / 60), (int) (1000 / currentSpeedMps % 60))
                    : "--'--\"";
            tvPace.setText(pace);
        }
        statusText.setText(String.format("%s | 目标 %.2f 公里", loadedLabel, TrackCore.get().getTarget() / 1000));
        updateButtons();
    }


    // ---------------- 联网更新 ----------------

    /** 更新源：用户在「更多」里改过就用改过的，否则用内置 */
    private String[] getUpdateSources() {
        String custom = getSharedPreferences("fr", MODE_PRIVATE)
                .getString("update_url", "");
        if (custom == null || custom.trim().isEmpty()) {
            return DEFAULT_UPDATE_SOURCES;
        }
        return new String[]{custom.trim()};
    }

    private void checkUpdate() {
        doCheck(getUpdateSources());
    }

    private void askUpdateUrl(String tip) {
        final EditText et = new EditText(this);
        et.setHint("http://192.168.1.10:8765/update.json");
        et.setText(getSharedPreferences("fr", MODE_PRIVATE).getString("update_url", ""));
        new AlertDialog.Builder(this)
                .setTitle("更新地址")
                .setMessage(tip == null
                        ? "填一个能访问到 update.json 的地址"
                        : tip)
                .setView(et)
                .setPositiveButton("保存并检查", (d, w) -> {
                    String u = et.getText().toString().trim();
                    getSharedPreferences("fr", MODE_PRIVATE).edit().putString("update_url", u).apply();
                    if (!u.isEmpty()) doCheck(new String[]{u});
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 检查更新结果弹窗：只显示结果本身，公益加速站已在按钮下方常驻 */
    private TextView updateMessageView(String head) {
        TextView tv = new TextView(this);
        tv.setText(head);
        tv.setTextSize(14);
        tv.setTextColor(0xFF3A3A3A);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        tv.setPadding(pad, pad / 2, pad, pad / 2);
        return tv;
    }

    /** 统一的检查更新结果弹窗 */
    private void showUpdateResult(String title, String head,
                                  String positive, android.content.DialogInterface.OnClickListener onYes) {
        android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(this)
                .setTitle(title)
                .setView(updateMessageView(head));
        if (positive != null) b.setPositiveButton(positive, onYes);
        b.setNegativeButton("关闭", null).show();
    }

    private void doCheck(final String[] urls) {
        toast("正在检查更新…");
        final int localCode = VersionGate.localVersionCode(this);

        com.runfast.app.net.UpdateFetcher.fetch(urls, localCode,
                new com.runfast.app.net.UpdateFetcher.Callback() {
                    @Override
                    public void onResult(com.runfast.app.net.UpdateManifest m, String error) {
                        if (error != null) {
                            showUpdateResult("检查失败", "检查失败：" + error, null, null);
                            return;
                        }
                        if (m == null) {
                            showUpdateResult("检查更新", "服务器返回的内容无法解析", null, null);
                            return;
                        }
                        if (!m.newerThan(localCode)) {
                            showUpdateResult("检查更新", "已是最新版本（版本号 " + localCode + "）",
                                    null, null);
                            return;
                        }

                        String msg = (m.changelog == null || m.changelog.isEmpty())
                                ? "是否下载并安装？" : m.changelog;

                        showUpdateResult("发现新版本 " + m.versionName, msg, "下载安装",
                                (d, w) -> doDownload(m.downloadUrls, m.versionCode));
                    }
                });
    }

    private void showDownloadDialog() {
        try {
            int pad = (int) (16 * getResources().getDisplayMetrics().density);
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(pad, pad, pad, 0);

            downloadText = new TextView(this);
            downloadText.setText("准备下载…");
            downloadText.setTextSize(13);
            box.addView(downloadText);

            downloadBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            downloadBar.setMax(100);
            downloadBar.setProgress(0);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.topMargin = pad / 2;
            downloadBar.setLayoutParams(lp);
            box.addView(downloadBar);

            downloadShowAt = System.currentTimeMillis();
            downloadDialog = new AlertDialog.Builder(this)
                    .setTitle("正在下载更新")
                    .setView(box)
                    .setCancelable(false)
                    .setNegativeButton("取消", (d, w) -> {
                        VersionGate.cancelDownload();
                        dismissDownloadDialog();
                    })
                    .show();
        } catch (Exception ignored) { }
    }

    private void dismissDownloadDialog() {
        try {
            if (downloadDialog != null && downloadDialog.isShowing()) downloadDialog.dismiss();
        } catch (Exception ignored) { }
        downloadDialog = null;
        downloadBar = null;
        downloadText = null;
    }

    private void doDownload(java.util.List<String> apkUrls, int expectedCode) {
        if (apkUrls == null || apkUrls.isEmpty()) {
            toast("更新清单里没有下载地址");
            return;
        }
        toast("共 " + apkUrls.size() + "  sources; auto-fallback on failure");
        showDownloadDialog();
        toast("开始下载更新包…");
        VersionGate.download(this, apkUrls, expectedCode, new VersionGate.Callback() {
            @Override
            public void onChecked(VersionGate.Info info, int localVersionCode, String error) { }

            @Override
            public void onProgress(int percent) {
                if (percent <= -100) {
                    int idx = -100 - percent;
                    if (downloadText != null) downloadText.setText("源 " + (idx + 1) + "  failed, trying next...");
                    return;
                }
                if (downloadBar != null) {
                    if (percent >= 0) {
                        downloadBar.setIndeterminate(false);
                        downloadBar.setProgress(percent);
                        if (downloadText != null) downloadText.setText("已下载 " + percent + "%");
                    } else {
                        downloadBar.setIndeterminate(true);
                        if (downloadText != null) downloadText.setText("下载中…");
                    }
                }
                statusText.setText(percent >= 0 ? "下载中 " + percent + "%" : "下载中…");
            }

            @Override
            public void onDownloaded(final File apk, final String error) {
                // 网速快时下载不到 1 秒就结束，强制让弹窗至少停留一会儿，否则一闪而过
                long elapsed = System.currentTimeMillis() - downloadShowAt;
                long wait = Math.max(0, 900 - elapsed);
                ui.postDelayed(new Runnable() {
                    @Override public void run() {
                        dismissDownloadDialog();
                        if (error != null || apk == null) {
                            toast("下载失败：" + error);
                            return;
                        }
                        statusText.setText("v" + appVer + "  |  " + loadedLabel);
                        toast(String.format("下载完成（%.1f MB），正在安装…", apk.length() / 1048576.0));
                        if (!VersionGate.install(MainActivity.this, apk)) {
                            toast("请允许「安装未知应用」后再点一次");
                        }
                    }
                }, wait);
            }
        });
    }

    @Override
    public void onFinished() {
        ui.post(() -> {
            try {
                double km = TrackCore.get().getDistance() / 1000.0;
                long sec = (long) TrackCore.get().elapsedSec();
                com.runfast.app.data.RunLog.append(this, km, sec, loadedLabel);
                refreshHistory();
            } catch (Exception ignored) { }
            stopRun();
            toast("已完成本次距离");
        });
    }

    /** 从 JSON 导入参数：{"speed":3,"targetKm":3,"reps":1,"interval":0.3,"altitude":20,"accuracy":8,"variation":15} */
    private void importParams(android.net.Uri uri) {
        try {
            java.io.InputStream in = getContentResolver().openInputStream(uri);
            if (in == null) { toast("无法读取文件"); return; }
            StringBuilder sb = new StringBuilder();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) sb.append(new String(buf, 0, n, "UTF-8"));
            in.close();

            org.json.JSONObject o = new org.json.JSONObject(sb.toString());
            if (o.has("speed")) inputSpeed.setText(String.valueOf(o.optDouble("speed", 3.0)));
            if (o.has("targetKm")) inputTargetKm.setText(String.valueOf(o.optDouble("targetKm", 0)));
            if (o.has("reps")) inputRepetitions.setText(String.valueOf(o.optInt("reps", 1)));
            if (o.has("interval")) inputInterval.setText(String.valueOf(o.optDouble("interval", 1.0)));
            if (o.has("altitude")) inputAltitude.setText(String.valueOf(o.optInt("altitude", 20)));
            if (o.has("accuracy")) inputAcceleration.setText(String.valueOf(o.optInt("accuracy", 8)));
            if (o.has("variation")) inputVariation.setText(String.valueOf(o.optInt("variation", 15)));

            saveParams();
            toast("参数已导入并保存");
        } catch (Exception e) {
            toast("导入失败：" + e.getMessage());
        }
    }

    private void refreshHistory() {
        try {
            java.util.List<com.runfast.app.data.RunLog.Entry> list =
                    com.runfast.app.data.RunLog.recent(this, 2);

            double total = com.runfast.app.data.RunLog.totalKm(this);
            int count = com.runfast.app.data.RunLog.load(this).size();

            if (tvHistoryTotal != null) {
                tvHistoryTotal.setText(String.format("累计 %.2f 公里 · %d 次", total, count));
            }
            if (historyList == null) return;
            historyList.removeAllViews();

            if (list.isEmpty()) {
                TextView empty = new TextView(this);
                empty.setText("还没有记录，跑完一次就会出现在这里");
                empty.setTextColor(0xFFB6BECC);
                empty.setTextSize(12);
                empty.setPadding(0, dp(6), 0, 0);
                historyList.addView(empty);
                return;
            }

            SimpleDateFormat f = new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault());
            for (com.runfast.app.data.RunLog.Entry e : list) {
                TextView tv = new TextView(this);
                int m = (int) (e.seconds / 60);
                int s2 = (int) (e.seconds % 60);
                String pace = com.runfast.app.data.Params.formatPace(e.paceSecPerKm());
                tv.setText(String.format("%s     %.2f 公里    %02d:%02d    %s",
                        f.format(new Date(e.time)), e.km, m, s2, pace));
                tv.setTextColor(0xFF111827);
                tv.setTextSize(12);
                tv.setPadding(0, dp(9), 0, 0);
                historyList.addView(tv);
            }
        } catch (Throwable ignored) { }
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }
}
