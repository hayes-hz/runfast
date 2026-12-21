# Runfast

[![License: MITNC-1.0](https://img.shields.io/badge/License-MITNC--1.0-red.svg)](https://github.com/the-shop/mitnc/blob/main/LICENSE)

Android 轨迹模拟与回放工具。注入位置、按配速推进、在地图上绘制和复用路线。

> [!CAUTION]
> 本工具用于位置接口与轨迹算法的学习研究。伪造体育考核记录在多数院校属于违纪，使用前请确认所在学校的规定，后果自负。

## 功能

| 模块 | 说明 |
|---|---|
| 位置注入 | 同时写入 GPS、NETWORK、fused 三个 provider，字段保持一致 |
| 轨迹推进 | 独立 HandlerThread 驱动，按目标配速匀速前进，支持幅度可控的变速 |
| 地图展示 | 高德路网与 Esri 卫星瓦片，最高 20 级缩放（约 0.14 m/px） |
| 路线绘制 | 地图上点击加点、双指缩放、拖动平移，支持平滑矫正与保存复用 |
| 悬浮窗 | 后台查看进度，内置小地图 |
| 历史记录 | 本地保存每次运行的里程、用时、配速 |
| 更新检查 | 读取远端清单，多源自动切换 |

## 构建

```bash
./gradlew assembleRelease --no-daemon --offline
```

产物：`app/build/outputs/apk/release/app-release.apk`

新增依赖后去掉 `--offline` 先拉一次缓存。

## 安装到设备

```bash
adb install -r app/build/outputs/apk/release/app-release.apk
adb shell "appops set com.runfast.app android:mock_location allow"
```

每次重装后 AppOps 都会重置为 deny，必须重设，否则注入静默失效，地图不动且没有任何报错。

## 目录结构

```
app/src/main/java/com/runfast/app/
├── MainActivity.java        主界面与三个 tab
├── SplashActivity.java      启动入口
├── GeoService.java          前台服务，驱动位置注入
├── TrackCore.java           轨迹推进与监听器广播
├── RouteMapView.java        主页地图
├── MiniMapView.java         悬浮窗小地图
├── WidgetService.java       悬浮窗服务
├── NfcActivity.java         NFC 读卡
├── data/Params.java         参数模型与持久化
├── draw/DrawMapView.java    路线绘制地图
├── draw/RouteDrawActivity.java  绘制页
├── core/                    几何、KML 解析、轨迹平滑
├── net/                     更新检查
├── service/MockEngine.java  位置 provider 管理
└── util/                    步态监测、模拟位置守卫
```

## 绘制路线

进入「绘制」tab，地图上点击加点，双指缩放调整精度，画完点「矫正」自动去抖、平滑、等距重采样，再保存命名。保存的路线会出现在主界面路线列表里。

缩放范围 13 到 20 级。瓦片源最高 18 级，19 到 20 级为放大绘制，画面略糊但坐标准确。左下角有比例尺，右上角显示当前精度。

## 参数基线

| 参数 | 建议值 | 说明 |
|---|---|---|
| 速度 | 1.65 m/s | 配速 10'06"，稳定 |
| 变速幅度 | 3% | 不超过 5%，否则配速曲线锯齿化 |
| accuracy | 0 | 给 8 米会让每 tick 的位移被当成误差忽略 |
| 步频 | 手摇 86 步/分 | 软件无法伪造，需手机真实运动 |

## 已知边界

- 只能注入位置，无法伪造加速度计与步频。
- Release 包不可 `run-as`，参数只能通过界面修改。
- 横屏与平板未适配。

## 许可

见 [LICENSE](LICENSE)。
