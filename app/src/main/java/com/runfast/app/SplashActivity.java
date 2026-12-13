package com.runfast.app;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.util.Log;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

public class SplashActivity extends AppCompatActivity {
    private static final String LOG_TAG = "langqi_log";
    private boolean isPermissionGranted = false;

    private final ActivityResultLauncher<String[]> requestPermissionLauncher = registerForActivityResult(
            new ActivityResultContracts.RequestMultiplePermissions(),
            result -> {
                if (result.containsValue(false)) {
                    Log.d(LOG_TAG, "权限被拒绝，无法启动服务");
                    isPermissionGranted = false;
                } else {
                    Log.d(LOG_TAG, "权限已授予");
                    isPermissionGranted = true;
                }
                startFakeGPSActivity();
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // 关键：如果本 Activity 不是任务栈的根，说明用户是从桌面图标 /
        // 最近任务回到已经存在的 App，此时不应该新建首页，直接结束自己
        // 让系统恢复原来的页面（可能是参数页、更多页、NFC 工具页）。
        if (!isTaskRoot()) {
            Log.d(LOG_TAG, "已有任务栈，跳过启动流程，恢复原页面");
            finish();
            return;
        }

        FaultLog.install(this);

        // 如果上次崩过，把日志弹出来方便截图
        String last = FaultLog.last(this);
        if (last != null && last.length() > 0) {
            try {
                new android.app.AlertDialog.Builder(this)
                        .setTitle("Last crash log")
                        .setMessage(last)
                        .setPositiveButton("Copy & clear", (d, w) -> {
                            android.content.ClipboardManager cm =
                                    (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                            if (cm != null) cm.setPrimaryClip(
                                    android.content.ClipData.newPlainText("crash", last));
                            FaultLog.clear(SplashActivity.this);
                        })
                        .setNegativeButton("Close", null)
                        .show();
            } catch (Exception ignored) { }
        }

        checkAndRequestPermissions();
    }

    /** 记录上次选的语言，供设置页显示；不在启动时强制切换，避免 AppCompat 兼容问题 */
    private String savedLanguage() {
        try {
            String code = getSharedPreferences("lang", MODE_PRIVATE).getString("code", "zh");
            return (code == null || code.isEmpty()) ? "zh" : code;
        } catch (Throwable e) {
            return "zh";
        }
    }

    private void checkAndRequestPermissions() {
        Log.d(LOG_TAG, "SplashActivity::checkAndRequestPermissions");
        String[] requiredPermissions = { Manifest.permission.ACCESS_FINE_LOCATION };

        boolean allPermissionsGranted = true;
        for (String permission : requiredPermissions) {
            if (ContextCompat.checkSelfPermission(this, permission) != PackageManager.PERMISSION_GRANTED) {
                allPermissionsGranted = false;
                break;
            }
        }

        if (allPermissionsGranted) {
            isPermissionGranted = true;
            startFakeGPSActivity();
        } else {
            requestPermissionLauncher.launch(requiredPermissions);
        }
    }

    private void startFakeGPSActivity() {
        Intent intent = new Intent(this, MainActivity.class);
        startActivity(intent);
        finish();
    }
}
