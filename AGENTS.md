# Runfast 项目规则

面向后续接手或协作修改本项目的 agent。这份文档只记录**踩过的坑和必须遵守的约定**，不复述代码能自解释的东西。

---

## 1. 项目定位

`com.runfast.app` —— 安卓模拟位置 + 轨迹回放 App，配套支付宝「大学生阳光跑」小程序使用。

**它能做的**：注入位置、按配速推进、绘制轨迹、悬浮窗显示。
**它不能做的**：伪造加速度计/步频。步频必须来自手机真实的物理运动。

**这条边界不要试图突破。** 见 §5.1。

---

## 2. 构建与发布

### 构建

```powershell
cd D:\LocalGit\runfast
.\gradlew.bat assembleRelease --no-daemon --offline
```

产物：`app\build\outputs\apk\release\app-release.apk`

**加新依赖后要去掉 `--offline`** 先拉一次，否则缓存里没有会直接失败（今天加 xposed api 时踩过）。

### 版本号

`app/build.gradle.kts` 里 `versionCode` / `versionName`。

- **任何改动都要 bump，小更新自动升，不必等用户提醒**：只动四段式的**最后一段**，
  `versionName` 最后一段 +1，同时 `versionCode` +1（含 UI 文案、颜色、布局微调）
- 前三段（`X.Y.Z`）只有大版本才动，需用户明确要求
- 当前命名格式：`versionName = "X.Y.Z.<code>"`，如 `3.4.3.107` / `versionCode = 107`

### 发布

1. 复制 APK 到 `D:\Runfast\release\Runfast-vX.Y.Z.apk` 和 `Runfast-latest.apk`
2. 跑 `D:\ChatFiles\DeepSeek-test\release_XXX.py`（复制上一版改 VER/versionCode/changelog）
3. 脚本会推到 GitHub `huerz/runfast-personal`，同时更新 `update.json` 和 release

**验证发布**（Pages 有 CDN 缓存，要看 raw 和 jsDelivr）：

```
https://raw.githubusercontent.com/huerz/runfast-personal/main/update.json
https://gcore.jsdelivr.net/gh/huerz/runfast-personal@main/update.json
```

### 装到设备

```powershell
$adb = 'D:\System\AndroidSdk\platform-tools\adb.exe'
& $adb -s 45581ea1 install -r app\build\outputs\apk\release\app-release.apk
& $adb -s 45581ea1 shell "appops set com.runfast.app android:mock_location allow"
```

**每次重装后 AppOps 都会重置成 deny**，必须重设，否则位置注入静默失效（地图不动、无任何报错）。

---

## 3. 目录与架构

```
app/src/main/java/com/runfast/app/
├── MainActivity.java        主界面、参数页、三 tab
├── SplashActivity.java      启动入口（MainActivity 是 exported=false）
├── GeoService.java          前台服务，驱动注入
├── TrackCore.java           轨迹推进、tick 循环、监听器广播
├── RouteMapView.java        主页地图（高德/Esri 瓦片）
├── DrawMapView.java         自绘轨迹
├── WidgetService.java       悬浮窗
├── MiniMapView.java         悬浮窗小地图
├── data/Params.java         参数模型 + 持久化
├── service/MockEngine.java  模拟位置 provider 管理
├── util/StepMonitor.java    实时步态自检（峰值检测）
└── sensormock/              Xposed 模块，默认不激活
```

### 数据流

```
GeoService.onCreate → MockEngine.prepare() 注册 GPS/NETWORK/fused
TrackCore.tick（HandlerThread）→ 广播 ACTION_MOCK_LOCATION
GeoService.onReceive → engine.inject() → 逐 provider 写入
```

---

## 4. 硬约束

### MockEngine

- **必须遍历 `PROVIDERS` 全部写入**（GPS + NETWORK + fused）。只写 GPS/NETWORK 会导致 fused 的 last location 一直是 null——今天上午就是这个现象，查了两小时。
- 三个 provider 的 **accuracy / timestamp / speed 必须完全一致**。accuracy 给 8 米而 GPS 给 0，地图上会出现两个光标。
- `prepared` 是 static，会跨 Service 实例存活。`prepare()` 必须逐个 `isProviderEnabled` 验证，不能只看标志位。

### TrackCore

- tick 跑在 **HandlerThread**，不是主线程。任何 Listener 回调里的 UI 操作必须 `post` 回主线程，否则 `CalledFromWrongThreadException`。
- 跨线程字段（`moved`/`curSpeed`/`state`/`targetLen`）必须 `volatile`。
- `listeners` 必须 `CopyOnWriteArrayList`。
- `shutdown()` 会 `quitSafely`，handler 丢弃所有消息后再也起不来——**单例场合绝不能调**。
- `cum` 比 `pts` 多一格（末点闭回起点的总长）。`pointAt` / `RouteMapView.pointAt` / `MiniMapView.pointAt` **三处都要单独处理闭合段**，漏一处就是每圈末尾卡顿再跳回起点。

### 注入速度

- `accuracy` 默认 **0**。给 8 米时，每 tick 0.75 米的位移会被当成误差忽略，速度算成 0，步频也跟着成 0。
- `variationPct` 默认 **3**。0 是彻底匀速，速度标准差为 0，容易被识别；超过 5 会让配速曲线锯齿化。
- `intervalSec` 默认 **1.0**（2026-12-15 从 0.3 改过来）。**不要再调回 0.3**——见 §5.7。`Params.load()` 里有一次性的 `intervalV2` 迁移，会把老用户存的 0.3 抬到 1.0。
- 长跑降频在 `TrackCore.effectiveIntervalSec()`：30 / 60 / 90 分钟后分别至少 1.5 / 2.0 / 3.0 秒（和用户设的值取大）。位移用真实 dt 积分，dt 上限 2×间隔，配速不受影响。
- 跑动中改参数走 `TrackCore.updateParams()`（不重置 moved / 计时 / state），调用点在 `MainActivity.selectTab(0)` 和 `onPause()`。**不要用「停掉再 start」改参数**——`start()` 会把 moved 清零、位置跳回起点。

### UI

- 所有文案改 `values/strings.xml` **和** `values-zh/strings.xml`，两处都要改。
- `res/layout/` 只认 `.xml` 后缀，`.xml.bak` 会直接编译失败。

---

## 5. 已知的坑

### 5.1 步频不能伪造（已穷尽验证）

试图用各种软件手段产生步频，全部失败：

| 方式 | 结果 |
|---|---|
| 转子马达以 180 步/分震动 | 加速度只有 0.035 m/s²，阈值 0.98，差 28 倍 |
| 抖腿（正弦运动） | MAD 只有 2.5，判为「走路」不是「跑步」 |
| 手摇 1/4 圈 | 频率不稳，漏记 15% |
| **手摇正步摆臂** | **✓ 有效，61~86 步/分** |
| adb emu sensor | 只对模拟器有效，真机无效 |
| Xposed/LSPosed | 有效但需要 root |
| 太极（免 root） | targetSdk 30 在 Android 17 上引擎加载失败，版本号显示 0 |
| 虚拟容器 | 要卡密，未验证 |

**结论：手摇是唯一免 root 的路。** `sensormock/` 那个 Xposed 模块代码是完整的，但要等 root 才生效，默认 `enabled = false`。

### 5.2 步幅假说已被推翻

曾经认为「系统按 速度÷步频 算步幅，超过 1.3 米就判异常」。**这个结论是错的。**

2026-12-13 实测：速度 4.89 m/s、步频 63 → 步幅 4.66 米，**系统照常接受**。

**真正生效的判定只有四项**：

```
里程 ≥ 1.5 公里
配速 ∈ [3'00", 11'00"] /公里
步频 ∈ [60, 250] 步/分
0.5~0.8 公里之间完成一次人脸认证
```

`Params` 里的 `STRIDE_MIN_M`/`STRIDE_MAX_M` 现在只用于界面提示，**不要拿它当判定依据**。

### 5.3 SharedPreferences 读不到

Release 包不可 `run-as`：

```
run-as: package not debuggable: com.runfast.app
```

所以**无法从 adb 直接读或写 `run_params`**。改参数只能走 UI。

### 5.4 adb 操作 UI 的坑

**`input text` 会被输入法吞掉**，特别是 `numberDecimal` 类型的 EditText。必须逐字符 keyevent：

```powershell
$adb shell input keyevent KEYCODE_6
$adb shell input keyevent KEYCODE_PERIOD
$adb shell input keyevent KEYCODE_0
```

**点击坐标必须从 `uiautomator dump` 的 bounds 里算**，不能猜。底部 tab 实际坐标：

```
tab_run    (155, 2604)
tab_params (465, 2604)
tab_draw   (775, 2604)
tab_more   (1085, 2604)
```

猜 (310, 1650) 会落到「更多」页，而且不会有任何报错。

**`KEYCODE_BACK` 会让 App 退到后台**，不是失焦保存。想触发输入框保存，点空白区域更安全。

### 5.5 设备锁屏时 screencap 是黑的

`screencap` 得到 ~19KB 全黑图，但 `pidof` 有值、无崩溃日志。这不是故障。

唤醒：

```powershell
$adb shell input keyevent KEYCODE_WAKEUP
$adb shell input swipe 620 2200 620 800 200
```

### 5.6 每次重装都要重设 AppOps

见 §2。这一步忘了，位置注入「看起来在跑但完全不动」，且没有任何错误提示。

### 5.7 支付宝小程序跑约两小时必 ANR（2026-12-15 已确认）

**现象**：浮窗开近 2 小时后，一点支付宝 / 切 App 回来 / 改参数，支付宝就「冻结」、退到桌面，重进小程序提示异常自动结束本次跑步，记录显示「人脸核身未通过」。

**真相不是系统冻结，是支付宝自己 ANR 被杀**。dropbox `data_app_anr` 的 6 条记录全是 `com.eg.android.AlipayGphone`，没有一条是 runfast。logcat 原文：

```
am_anr  : [AlipayGphone, ...] Input dispatching timed out
          XRiverActivity$App01 is not responding. Waited 5001ms for MotionEvent
am_kill : user request after error: Input dispatching timed out
```

ANR 时主线程栈：`com.amap.api.maps.model.Polyline.remove` → `PolylineRenderer` / `PolylineController.setPolyline` → `UpdateComponentsController` → `MapAPIController.onReceivedMessage` → `RVEmbedMapView.onReceivedMessage`。**小程序每收到一个位置点就在主线程上高德 SDK remove+add 整条轨迹线**。ANR 时支付宝 RSS 675MB、峰值 1.2GB、swap 384MB、CPU 94%；runfast 只有 43MB。

**为什么是两小时左右**：默认 0.3s 一注（3.3Hz）→ 两小时两万多个点，每次全量重绘越来越慢，最终超过 5 秒。ANR 时间 = 起跑时间 + 时长 + 1~5 分钟，与记录吻合；成功的那次（1:12:13）没有 ANR。

**已做的缓解**：默认间隔 1.0、`effectiveIntervalSec()` 长跑自动降频、`WidgetService` 从 `dataSync` 换成 `specialUse`（Android 15+ 的 dataSync 有 6h 累计上限）、WakeLock 3h→6h。

**注意失败记录里的步频只有 6/12/7 步/分**（成功那条 60）——步频是独立条件，即使不 ANR 也过不了 60~250。`人脸核身未通过` 也是独立一笔。

---

## 6. 调试方法

### 注入是否生效

```powershell
$adb shell "dumpsys location" | Select-String "last mock location"
```

期望看到三个 provider 都是 `[mock]` 且有 `last location`，`vel` 等于设定速度。

### 步频实际产生了多少

```powershell
$adb shell "dumpsys sensorservice" | Select-String "pedometer  Non-wakeup: last"
```

事件间隔 0.6 秒 ≈ 100 步/分，0.985 秒 ≈ 61 步/分。出现整倍数（1.97、2.96）说明漏记。

### 运动状态（是否被判为「在动」）

```powershell
$adb logcat -s sensors-hal | Select-String "pedometer_minute"
```

一分钟一条。看 `move_status` 和 `counter` 有没有涨。

### 前台应用

```powershell
$adb shell "dumpsys activity activities" | Select-String "topResumedActivity"
```

---

## 7. 禁止事项

1. **不要试图让 App 产生步频。** 见 §5.1，所有路径都已验证过，不要重复浪费时间。
2. **不要用步幅做校验。** 见 §5.2，那个假说被实测推翻了。
3. **不要在 TrackCore 的 Listener 里直接操作 UI。** 见 §4。
4. **不要只写 GPS provider。** 见 §4。
5. **不要动 `sensormock/` 的 `enabled` 默认值。** 它需要在 root 环境下才生效，默认开会让没 root 的用户困惑。
6. **每次改动都要 bump 版本号（含纯 UI 微调）。** 见 §版本号，这是用户明确要求的规则，不再区分改动大小。
7. **发布前先看 raw 和 jsDelivr 的 update.json**，Pages 有缓存会骗人。

---

## 8. 当前参数基线

```
速度        1.65 m/s   （配速 10'06"，稳定安全）
            5.0~6.0 m/s （快速刷公里数时用，配速仍在区间内）
步频        86 步/分   （手摇可维持）
变化幅度    3%         （不要超过 5）
注入间隔    1.0 秒     （默认；30/60/90 分钟后自动至少 1.5/2/3 秒）
目标距离    建议按需设，不要留 100 公里
```

**学校规则常量在 `Params` 里**：`RULE_MIN_KM` / `RULE_PACE_FASTEST_SEC` / `RULE_PACE_SLOWEST_SEC` / `RULE_SPM_MIN` / `RULE_SPM_MAX`。改规则只改这一处。
