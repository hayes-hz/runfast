package com.runfast.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.nfc.NdefMessage;
import android.nfc.NdefRecord;
import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.nfc.tech.Ndef;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.Log;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * NFC 工具页。
 *
 * 三个能力：
 *   1. 碰实体卡，读出 UID / 链接 / 包名，自动填入
 *   2. 按填好的参数发起一次"卡片跳转"（具体实现见 CardLauncher）
 *   3. 记录最近若干次尝试，便于对照
 */
public class NfcActivity extends Activity implements NfcAdapter.ReaderCallback {

    private static final String LOG_TAG = "NfcTool";
    private static final String SP = "nfc_tool";
    private static final String DEFAULT_PKG = "com.eg.android.AlipayGphone";

    private NfcAdapter nfc;
    private EditText etUrl;
    private EditText etPkg;
    private TextView tvStatus;
    private LinearLayout historyBox;

    /** 最近一次从卡上读到的 UID（16 进制），没读过就用默认值 */
    private String lastUidHex = "1DC6C8C2BB000000";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_nfc);

        etUrl = findViewById(R.id.input_url);
        etPkg = findViewById(R.id.input_pkg);
        tvStatus = findViewById(R.id.tv_status);
        historyBox = findViewById(R.id.history_list);

        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        findViewById(R.id.btn_copy_url).setOnClickListener(v -> copyToClipboard(etUrl.getText().toString(), "链接"));
        findViewById(R.id.btn_copy_pkg).setOnClickListener(v -> copyToClipboard(etPkg.getText().toString(), "包名"));
        findViewById(R.id.btn_save).setOnClickListener(v -> {
            saveFields();
            toastShort("已保存");
        });
        findViewById(R.id.btn_emulate).setOnClickListener(v -> {
            String u = etUrl.getText().toString().trim();
            if (TextUtils.isEmpty(u)) {
                toastShort("请先填写跳转链接");
                return;
            }
            new android.app.AlertDialog.Builder(this)
                    .setTitle("确认跳转？")
                    .setMessage("将打开目标应用处理这条链接。\n\n链接："
                            + (u.length() > 50 ? u.substring(0, 50) + "…" : u))
                    .setPositiveButton("跳转", (d, w) -> doLaunch())
                    .setNegativeButton("取消", null)
                    .show();
        });
        findViewById(R.id.btn_clear_history).setOnClickListener(v -> {
            new android.app.AlertDialog.Builder(this)
                    .setTitle("清空历史记录？")
                    .setMessage("清空后无法恢复。")
                    .setPositiveButton("清空", (d, w) -> clearHistory())
                    .setNegativeButton("取消", null)
                    .show();
        });

        restoreFields();
        bindAutoSave();
        renderHistory();
        initNfc();

        if (getIntent() != null) consumeNfcIntent(getIntent());
    }

    // ==================== NFC 读取 ====================

    private void initNfc() {
        nfc = NfcAdapter.getDefaultAdapter(this);
        if (nfc == null) {
            tvStatus.setText("本机没有 NFC 硬件");
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (nfc == null) return;
        if (!nfc.isEnabled()) {
            tvStatus.setText("NFC 未开启，请到系统设置里打开");
            return;
        }
        try {
            Bundle opt = new Bundle();
            opt.putInt(NfcAdapter.EXTRA_READER_PRESENCE_CHECK_DELAY, 250);
            nfc.enableReaderMode(this, this,
                    NfcAdapter.FLAG_READER_NFC_A
                            | NfcAdapter.FLAG_READER_NFC_B
                            | NfcAdapter.FLAG_READER_NFC_F
                            | NfcAdapter.FLAG_READER_NFC_V
                            | NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK,
                    opt);
            tvStatus.setText("NFC 已就绪，碰卡自动填入");
        } catch (Throwable e) {
            tvStatus.setText("NFC 初始化失败：" + e.getMessage());
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        try {
            if (nfc != null) nfc.disableReaderMode(this);
        } catch (Throwable ignored) { }
    }

    @Override
    public void onTagDiscovered(Tag tag) {
        handleTag(tag);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        consumeNfcIntent(intent);
    }

    private void consumeNfcIntent(Intent intent) {
        if (intent == null) return;
        String act = intent.getAction();
        if (!NfcAdapter.ACTION_TAG_DISCOVERED.equals(act)
                && !NfcAdapter.ACTION_NDEF_DISCOVERED.equals(act)
                && !NfcAdapter.ACTION_TECH_DISCOVERED.equals(act)) return;
        try {
            Tag tag = intent.getParcelableExtra(NfcAdapter.EXTRA_TAG);
            if (tag != null) handleTag(tag);
        } catch (Throwable ignored) { }
    }

    private void handleTag(final Tag tag) {
        final String uidHex = bytesToHex(tag.getId());
        String url = null;
        String pkg = null;

        try {
            Ndef ndef = Ndef.get(tag);
            if (ndef != null) {
                ndef.connect();
                NdefMessage msg = ndef.getNdefMessage();
                ndef.close();
                if (msg != null) {
                    for (NdefRecord rec : msg.getRecords()) {
                        short tnf = rec.getTnf();
                        byte[] type = rec.getType();
                        byte[] data = rec.getPayload();
                        String typeName = type == null ? "" : new String(type,
                                java.nio.charset.StandardCharsets.UTF_8);

                        if (tnf == NdefRecord.TNF_WELL_KNOWN && "U".equals(typeName)) {
                            Uri u = rec.toUri();
                            if (u != null) url = u.toString();
                        } else if (tnf == NdefRecord.TNF_ABSOLUTE_URI) {
                            url = typeName;
                        } else if (tnf == NdefRecord.TNF_EXTERNAL_TYPE
                                && "android.com:pkg".equals(typeName)) {
                            pkg = new String(data, java.nio.charset.StandardCharsets.UTF_8);
                        }
                    }
                }
            }
        } catch (Throwable e) {
            Log.w(LOG_TAG, "read ndef failed", e);
        }

        final String fUrl = url;
        final String fPkg = pkg;
        runOnUiThread(() -> {
            lastUidHex = uidHex;
            if (fUrl != null && !fUrl.isEmpty()) etUrl.setText(fUrl);
            if (fPkg != null && !fPkg.isEmpty()) etPkg.setText(fPkg);
            saveFields();

            StringBuilder sb = new StringBuilder();
            sb.append("读卡成功\nUID：").append(uidHex);
            if (fUrl != null) sb.append("\n链接：").append(fUrl);
            if (fPkg != null) sb.append("\n包名：").append(fPkg);
            tvStatus.setText(sb.toString());
            toastShort("已读卡并填入");
        });
    }

    // ==================== 跳转 ====================

    private void doLaunch() {
        String url = etUrl.getText().toString().trim();
        String pkg = etPkg.getText().toString().trim();
        if (TextUtils.isEmpty(pkg)) pkg = DEFAULT_PKG;
        if (TextUtils.isEmpty(url)) {
            toastShort("请先填写跳转链接");
            return;
        }

        showDiagnosis(url, pkg);

        CardLauncher.Request req = new CardLauncher.Request(url, pkg);
        req.uid = SyntheticTag.hexToBytes(lastUidHex);
        try {
            req.message = new NdefMessage(new NdefRecord[]{NdefRecord.createUri(Uri.parse(url))});
        } catch (Throwable ignored) { }

        CardLauncher.Result r = CardLauncher.launch(this, req);
        if (r.started) {
            addHistory(r.channel + " · " + pkg);
            toastShort("已通过 " + r.channel + " 通道跳转");
        } else {
            addHistory("失败 · " + brief(r.detail));
            toastShort("跳转失败：" + brief(r.detail));
        }
    }

    /** 显示链接可处理性诊断 */
    private void showDiagnosis(String url, String pkg) {
        try {
            StringBuilder sb = new StringBuilder();

            Intent probe = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            List<android.content.pm.ResolveInfo> list =
                    getPackageManager().queryIntentActivities(probe, 0);
            sb.append("链接可处理：").append(list.size()).append(" 个");
            for (android.content.pm.ResolveInfo ri : list) {
                sb.append("\n  ").append(ri.activityInfo.packageName);
            }

            try {
                getPackageManager().getPackageInfo(pkg, 0);
                sb.append("\n目标应用：已安装");
            } catch (Throwable e) {
                sb.append("\n目标应用：未检测到");
            }

            tvStatus.setText(sb.toString());
            Log.i(LOG_TAG, sb.toString());
        } catch (Throwable e) {
            tvStatus.setText("诊断失败：" + e.getMessage());
        }
    }

    // ==================== 配置 / 历史 ====================

    private void bindAutoSave() {
        android.text.TextWatcher w = new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(android.text.Editable e) { saveFields(); }
        };
        etUrl.addTextChangedListener(w);
        etPkg.addTextChangedListener(w);
    }

    private void restoreFields() {
        SharedPreferences sp = getSharedPreferences(SP, MODE_PRIVATE);
        etUrl.setText(sp.getString("url", ""));
        etPkg.setText(sp.getString("pkg", DEFAULT_PKG));
        lastUidHex = sp.getString("uid", lastUidHex);
    }

    private void saveFields() {
        try {
            getSharedPreferences(SP, MODE_PRIVATE).edit()
                    .putString("url", etUrl.getText().toString())
                    .putString("pkg", etPkg.getText().toString())
                    .putString("uid", lastUidHex)
                    .apply();
        } catch (Throwable ignored) { }
    }

    private void addHistory(String line) {
        SharedPreferences sp = getSharedPreferences(SP, MODE_PRIVATE);
        String old = sp.getString("hist", "");
        String stamp = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date());

        List<String> items = new ArrayList<>();
        items.add(stamp + "  " + line);
        if (!old.isEmpty()) {
            for (String x : old.split("\n")) {
                if (!x.trim().isEmpty() && items.size() < 25) items.add(x);
            }
        }
        sp.edit().putString("hist", TextUtils.join("\n", items)).apply();
        renderHistory();
    }

    private void clearHistory() {
        getSharedPreferences(SP, MODE_PRIVATE).edit().putString("hist", "").apply();
        renderHistory();
    }

    private void renderHistory() {
        historyBox.removeAllViews();
        String hist = getSharedPreferences(SP, MODE_PRIVATE).getString("hist", "");
        if (hist.isEmpty()) {
            TextView tv = new TextView(this);
            tv.setText("暂无记录");
            tv.setTextColor(0xFFB6BECC);
            tv.setTextSize(12);
            historyBox.addView(tv);
            return;
        }
        for (String line : hist.split("\n")) {
            if (line.trim().isEmpty()) continue;
            TextView tv = new TextView(this);
            tv.setText(line);
            tv.setTextColor(0xFF111827);
            tv.setTextSize(11);
            tv.setPadding(0, 6, 0, 6);
            historyBox.addView(tv);
        }
    }

    // ==================== 工具 ====================

    private void copyToClipboard(String text, String label) {
        if (TextUtils.isEmpty(text)) {
            toastShort("没有可复制的" + label);
            return;
        }
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
            toastShort(label + "已复制");
        }
    }

    private void toastShort(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private static String brief(String s) {
        if (s == null) return "未知";
        return s.length() > 60 ? s.substring(0, 60) + "…" : s;
    }

    private static String bytesToHex(byte[] b) {
        if (b == null) return "";
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02X", x));
        return sb.toString();
    }
}
