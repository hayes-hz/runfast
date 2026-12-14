# Runfast UI 重构 · 系统设计与任务分解

> 架构师：高见远　|　对应 PRD：页面拆分与信息架构（4 tab 语义重排）
> 目标代码基线：`MainActivity.java` 2028 行 / `activity_fake_gps.xml` 1235 行
> 约束：不改 Activity 结构、不引入新框架、62 个 `R.id` 引用零缺失

---

## 0. 实测基线数据（本设计全部推导自该数据）

| 指标 | 实测值 | 校验命令 |
|---|---|---|
| `MainActivity` 中 `R.id.*` 唯一引用 | **62** | `grep -o 'R\.id\.[a-zA-Z_0-9]*' MainActivity.java \| sort -u \| wc -l` |
| `activity_fake_gps.xml` 定义唯一 id | **65** | `grep -o 'android:id="@+id/[a-zA-Z_0-9]*"' activity_fake_gps.xml \| sort -u \| wc -l` |
| 差集（定义但 Java 未引用） | **3**：`icon_draw`、`label_draw`、`tv_rules` | 见下 |
| 跨文件引用冲突 | **0**（`history_list` 同名存在于 `activity_nfc.xml`，两处独立 `setContentView`，互不干扰） | 已逐一核验 |
| 嵌套 `findViewById`（子容器查找） | **0** —— 全部是 `Activity.findViewById` 扁平查找 | `grep -n "(ViewGroup)"` 无命中 |
| `selectTab(0)` 调用点 | **4** 处：L374、L377、L1046、L1098 | 行为必须保持不变 |

> **关键结论**：因为不存在任何嵌套查找、也不存在跨 Activity 共享 id，**所有 View 的父容器都可以自由迁移，只要 id 名不变**。这是整个重构风险可控的根本原因。

### 现有 65 个 id 的区域归属（重构前）

| 区域 | 数量 | id |
|---|---|---|
| 页面容器 | 3 | `page_run` `page_params` `page_more` |
| page_run 内容 | 12 | `tv_version` `tv_distance` `tv_time` `tv_pace` `tv_speed` `progress_bar` `tv_live_spm` `btn_satellite` `track_map` `tv_history_total` `history_list` `status_text` |
| page_run 底部按钮行 | 4 | `btn_start` `btn_pause` `btn_resume` `btn_stop` |
| page_params 内容 | 24 | `tv_rules` `tv_track_count` `kml_file_path` `btn_browse` `btn_kml_repo` `btn_draw_route` `btn_pick_drawn` `kml_info` `lbl_speed_minus` `input_speed` `lbl_speed_plus` `btn_decrease_speed` `btn_increase_speed` `tv_pace_hint` `input_spm` `tv_stride_hint` `input_target_km` `input_variation` `btn_import_params` `input_repetitions` `input_interval` `input_altitude` `input_acceleration` `tv_help` |
| page_more 内容 | 9 | `btn_float` `btn_update` `btn_step_vib` `btn_selfcheck` `btn_nfc_tool` `btn_language` `btn_invite` `tv_version_full` `tv_repo_url` |
| 底部 tab bar | 13 | `tab_run` `icon_run` `label_run` `tab_params` `icon_params` `label_params` `tab_draw` `icon_draw` `label_draw` `tab_more` `icon_more` `badge_more` `label_more` |
| **合计** | **65** | |

---

## 1. 实现方案：单文件重排 vs `<include>` 拆分

### 结论：**单文件重排（in-place reorder），不使用 `<include>`**

### 备选方案对比

| 维度 | A. 单文件重排（选定） | B. `<include>` 拆成 4 个 page 布局 | C. 改造为 Fragment + Navigation |
|---|---|---|---|
| findViewById 时机 | 不变，`setContentView` 后立即可用 | **有坑**：`<include>` 的根节点若未显式给 id，子 id 会全部并入宿主层级；一旦给 id 又需要多一层查找，且 `ViewStub` 惰性加载会导致首帧 `findViewById` 返回 null | 需要迁移到 Fragment 生命周期，`onCreateView` 之前全部为 null |
| 62 个引用风险 | **0 变更** | 需逐个确认在哪个 include 里，`tv_track_count` 等跨文件引用易漏 | 全部需要改访问方式 |
| 改动量 | 1 个 XML 文件内部重排 | 新增 4 文件 + 改 1 文件 | 新增 8+ 文件，改 Activity 基类 |
| 回滚成本 | `git checkout` 一个文件 | 4 个文件 | 全部回滚 |
| 与"不改 Activity 结构"约束 | 完全符合 | 基本符合 | **违反** |
| 与"不引入新框架"约束 | 完全符合 | 符合 | **违反**（Navigation） |

**决定性理由**：本项目 `MainActivity` 是 2028 行的单体 Activity，`onActivityResult`(9001/9002)、`loadDrawnByName`、`loadDefaultKml`、`switchTrack` 等 20+ 个方法直接持有 View 字段。任何引入 `<include>` 或 Fragment 的方案都会把"View 何时可用"这件事从"编译期确定"变成"运行期推断"，而这正是 62 个 id 最容易出 NPE 的地方。**单文件重排把风险从"架构风险"降级为"文本编辑风险"，后者可以被 grep 静态校验 100% 覆盖。**

### 重排策略：区域搬移，不重写

不是"照着设计图重写 XML"，而是**对现有 1235 行做 4 次剪切+粘贴 + 2 处新增**。这样能保证 65 个 id 的属性（尺寸、颜色、`inputType`、`ellipsize`）一个字节都不变，只有父节点归属改变。

| 操作 | 源行区间 | 目标位置 |
|---|---|---|
| ① 剪切「轨迹文件」整卡 | L432–559（含 L432 注释） | 新建 `page_route` 的 ScrollView 内 |
| ② 剪切「说明」整卡（含 `tv_help`） | L850–876 | `page_more` 内，功能卡与关于卡之间 |
| ③ 剪切 4 按钮行 | L310–363 | 移出 `page_run`，成为 `FrameLayout` 的直接子节点 |
| ④ 新增 `page_route` 容器 | — | `page_params` 之后、`page_more` 之前 |
| ⑤ 新增规则折叠 / 高级设置折叠 | — | `page_params` 内原位扩写 |

---

## 2. 文件清单

| # | 相对路径 | 类型 | 改动说明 |
|---|---|---|---|
| 1 | `app/src/main/res/layout/activity_fake_gps.xml` | 布局 | **主战场**。新增 `page_route`、外提操作栏、`page_params` 瘦身、`page_more` 接收 `tv_help`、新增 5 个折叠/容器 id |
| 2 | `app/src/main/java/com/runfast/app/MainActivity.java` | 代码 | 4 槽位导航、`tab_draw` 改页面、tab 高亮补全、折叠交互、操作栏状态机、历史折叠 |
| 3 | `app/src/main/res/values/strings.xml` | 资源 | 新增 10 个字符串（`tab_route`、`rule_summary`、折叠按钮文案、高级设置 4 个标签、路线页标题） |
| 4 | `app/src/main/res/drawable/ic_tab_route.xml` | 资源（新建） | 路线 tab 图标。**现状 `icon_draw` 复用了 `ic_tab_params`，是复制粘贴遗留 bug**，本次一并修正 |
| 5 | `docs/system_design.md` | 文档 | 本文档 |
| 6 | `docs/sequence-diagram.mermaid` | 文档 | 时序图独立文件 |
| 7 | `docs/class-diagram.mermaid` | 文档 | 类图独立文件 |

> 明确**不改**的文件：`RouteDrawActivity.java`、`KmlRepoActivity.java`、`RouteMapView.java`、`WidgetService.java`、`Params.java`、`RunLog.java`、`activity_main.xml`、`activity_nfc.xml`、`activity_route_draw.xml`。9001/9002 的返回契约（`route_name` / `kml_path` extra）保持不变。

---

## 3. 布局结构设计（新 `activity_fake_gps.xml` 骨架）

### 3.1 层级树

```
LinearLayout  root                       vertical  match/match  bg=@color/bg_page
│
├── FrameLayout  content                  match / 0dp  layout_weight=1        ← 内容区，底边正好压在 tab bar 上沿
│   │
│   ├── ScrollView  @id/page_run          match/match  fillViewport  VISIBLE
│   │   └── LinearLayout                  vertical  wrap_content  padding 16/14/16/96dp   ← 96dp = 操作栏避让
│   │       ├── LinearLayout (标题行)      horizontal
│   │       │   ├── TextView  "Runfast"   22sp bold
│   │       │   └── TextView  @id/tv_version   chip 样式  "v2.8"
│   │       ├── LinearLayout (状态大卡)    vertical  card_bg  elevation=6dp  padding 20/16/20/16
│   │       │   ├── TextView  "本次距离"   12sp secondary
│   │       │   ├── LinearLayout          horizontal  baselineAligned
│   │       │   │   ├── TextView @id/tv_distance   44sp bold
│   │       │   │   └── TextView "km"
│   │       │   ├── LinearLayout          3 等分 horizontal
│   │       │   │   ├── LinearLayout weight=1 → @id/tv_time  + "用时"
│   │       │   │   ├── LinearLayout weight=1 → @id/tv_pace  + "配速"
│   │       │   │   └── LinearLayout weight=1 → @id/tv_speed + "m/s"
│   │       │   ├── ProgressBar @id/progress_bar   6dp  max=100
│   │       │   └── TextView   @id/tv_live_spm     input_line 居中
│   │       ├── LinearLayout (地图卡)      vertical  card_bg  padding 12dp
│   │       │   ├── LinearLayout          horizontal
│   │       │   │   ├── TextView weight=1 "实时轨迹"
│   │       │   │   └── TextView @id/btn_satellite  "卫星图"
│   │       │   └── RouteMapView @id/track_map     200dp
│   │       ├── LinearLayout (历史卡)      vertical  card_bg  padding 16dp
│   │       │   ├── LinearLayout          horizontal
│   │       │   │   ├── TextView weight=1 "最近记录"
│   │       │   │   └── TextView @id/tv_history_total
│   │       │   └── LinearLayout @id/history_list   vertical  ← 运行时 addView，只塞 2 条
│   │       └── TextView @id/status_text  12sp secondary
│   │
│   ├── ScrollView  @id/page_params       match/match  fillViewport  GONE
│   │   └── LinearLayout                  vertical  wrap  padding 16/18/16/24
│   │       ├── TextView  "参数"          22sp bold
│   │       ├── LinearLayout (规则卡)      vertical  card_bg  padding 16/12/16/12
│   │       │   ├── TextView @string/rule_title   13sp bold brand_dark
│   │       │   ├── LinearLayout          horizontal  gravity=center_vertical
│   │       │   │   ├── TextView @id/tv_rule_summary   weight=1  singleLine  ellipsize=end  11sp
│   │       │   │   └── TextView @id/btn_rule_expand   "展开"  brand  11sp  padding 8/4/8/4
│   │       │   └── TextView @id/tv_rules  GONE  lineSpacingExtra=3dp  12sp  ← 长文本，默认收起
│   │       ├── LinearLayout (核心参数卡)  vertical  card_bg  padding 16/14/16/6
│   │       │   ├── TextView "核心参数"   13sp bold
│   │       │   ├── LinearLayout (速度行)  horizontal  56dp
│   │       │   │   ├── TextView weight=1 "速度"
│   │       │   │   ├── TextView @id/lbl_speed_minus   "−"
│   │       │   │   ├── EditText @id/input_speed       86dp  numberDecimal
│   │       │   │   ├── TextView @id/lbl_speed_plus    "+"
│   │       │   │   ├── TextView "m/s"
│   │       │   │   ├── AppCompatButton @id/btn_decrease_speed  1dp alpha=0   ← 透明触发器，勿动
│   │       │   │   └── AppCompatButton @id/btn_increase_speed  1dp alpha=0   ← 同上
│   │       │   ├── TextView @id/tv_pace_hint
│   │       │   ├── LinearLayout (步频行)  horizontal
│   │       │   │   ├── TextView weight=1 "步频"
│   │       │   │   ├── EditText @id/input_spm         86dp  number
│   │       │   │   └── TextView "步/分"
│   │       │   ├── TextView @id/tv_stride_hint
│   │       │   ├── View divider 1dp
│   │       │   ├── LinearLayout (目标距离行) horizontal 54dp → @id/input_target_km
│   │       │   ├── View divider 1dp
│   │       │   ├── LinearLayout (变速行)   horizontal 54dp → @id/input_variation
│   │       │   ├── AppCompatButton @id/btn_import_params  44dp
│   │       │   └── LinearLayout (高级设置区)  vertical
│   │       │       ├── LinearLayout      horizontal  padding 0/6/0/6
│   │       │       │   ├── TextView @id/btn_adv_toggle   weight=1  "高级设置 ▸"  12sp
│   │       │       │   └── TextView @id/btn_adv_reset    "恢复默认"  11sp hint
│   │       │       └── LinearLayout @id/layout_adv_body  vertical  GONE
│   │       │           ├── LinearLayout (循环次数行) horizontal 44dp → @id/input_repetitions
│   │       │           ├── LinearLayout (间隔行)     horizontal 44dp → @id/input_interval
│   │       │           ├── LinearLayout (海拔行)     horizontal 44dp → @id/input_altitude
│   │       │           └── LinearLayout (精度行)     horizontal 44dp → @id/input_acceleration
│   │       │
│   │       └── ※ 原「轨迹文件卡」「说明卡」已迁出，此处不再有
│   │
│   ├── ScrollView  @id/page_route        match/match  fillViewport  GONE     ← 【新增】
│   │   └── LinearLayout                  vertical  wrap  padding 16/18/16/24
│   │       ├── TextView  "路线"          22sp bold
│   │       ├── LinearLayout (轨迹文件卡)  vertical  card_bg  elevation=6dp  padding 16dp   ← 整卡从 L432-559 迁入
│   │       │   ├── LinearLayout          horizontal
│   │       │   │   ├── TextView weight=1 "轨迹文件"
│   │       │   │   └── TextView @id/tv_track_count
│   │       │   ├── LinearLayout          vertical
│   │       │   │   ├── EditText @id/kml_file_path   42dp  inputType=none
│   │       │   │   │         + focusable=false cursorVisible=false clickable=false longClickable=false
│   │       │   │   ├── AppCompatButton @id/btn_browse   44dp  btn_primary
│   │       │   │   └── LinearLayout      horizontal
│   │       │   │       ├── AppCompatButton @id/btn_kml_repo   weight=1  "路线库"
│   │       │   │       ├── AppCompatButton @id/btn_draw_route weight=1  "绘制"
│   │       │   │       └── AppCompatButton @id/btn_pick_drawn weight=1  "自绘"
│   │       │   └── TextView @id/kml_info   info_bg  padding 10dp
│   │       └── TextView (提示)            11sp hint  ← 可选：说明「绘制」长按 = 选已画路线
│   │
│   ├── ScrollView  @id/page_more         match/match  fillViewport  GONE
│   │   └── LinearLayout                  vertical  wrap  padding 16/18/16/20
│   │       ├── TextView  "更多"          22sp bold
│   │       ├── LinearLayout (功能卡)      vertical  card_bg  padding 16dp
│   │       │   ├── AppCompatButton @id/btn_float      50dp  btn_primary
│   │       │   ├── AppCompatButton @id/btn_update     50dp
│   │       │   ├── AppCompatButton @id/btn_step_vib   50dp
│   │       │   ├── AppCompatButton @id/btn_selfcheck  50dp
│   │       │   ├── AppCompatButton @id/btn_nfc_tool   50dp
│   │       │   ├── AppCompatButton @id/btn_language   50dp
│   │       │   └── AppCompatButton @id/btn_invite     50dp
│   │       ├── LinearLayout (使用说明卡)  vertical  card_bg  padding 16dp   ← 整卡从 L850-876 迁入
│   │       │   ├── TextView "使用说明"
│   │       │   └── TextView @id/tv_help  lineSpacingExtra=5dp
│   │       └── LinearLayout (关于卡)      vertical  card_bg  padding 16dp
│   │           ├── TextView "关于"
│   │           ├── TextView @id/tv_version_full
│   │           ├── TextView @string/about_hint
│   │           ├── View divider
│   │           ├── 版权声明 / 项目地址 @id/tv_repo_url / 开发者 / 致谢
│   │
│   └── LinearLayout @id/layout_action_bar   match/wrap  layout_gravity=bottom   VISIBLE   ← 【新增，见 §4】
│       │   background=@color/bg_page  elevation=8dp  padding 16/8/16/8
│       └── LinearLayout  horizontal
│           ├── AppCompatButton @id/btn_start   weight=1  54dp  btn_primary
│           ├── AppCompatButton @id/btn_pause   weight=1  54dp  btn_ghost
│           ├── AppCompatButton @id/btn_resume  weight=1  54dp  btn_ghost
│           └── AppCompatButton @id/btn_stop    weight=1  54dp  btn_ghost (text=danger)
│
└── LinearLayout (底部导航)   match/64dp  horizontal  card_bg  elevation=12dp   ← 高度 64dp 绝不动
    ├── LinearLayout @id/tab_run     weight=1  vertical  gravity=center
    │   ├── ImageView @id/icon_run   22dp  src=ic_tab_run    tint=brand
    │   └── TextView  @id/label_run  "跑步"  10sp  brand
    ├── LinearLayout @id/tab_params  weight=1
    │   ├── ImageView @id/icon_params  src=ic_tab_params  tint=text_hint
    │   └── TextView  @id/label_params "参数"  text_hint
    ├── LinearLayout @id/tab_draw    weight=1
    │   ├── ImageView @id/icon_draw   src=ic_tab_route   tint=text_hint   ← 换图标，修复制粘贴 bug
    │   └── TextView  @id/label_draw  @string/tab_route = "路线"  text_hint   ← 文案「绘制」→「路线」
    └── LinearLayout @id/tab_more    weight=1
        ├── FrameLayout
        │   ├── ImageView @id/icon_more  src=ic_tab_more  tint=text_hint
        │   └── View      @id/badge_more 8dp  top|end  GONE
        └── TextView @id/label_more "更多"  text_hint
```

### 3.2 最终 id 账本

| 分类 | 数量 | 明细 |
|---|---|---|
| 迁移前已有、**位置不变** | **53** | 页面容器 3 + page_run 内容 12 + page_params 保留 16 + page_more 原 9 + tab bar 13 → 明细见 §6.2 |
| 迁移前已有、**换父容器** | **12** | 4 按钮 + 7 路线控件 + `tv_help` → 明细见 §6.1 |
| 既有 id 合计 | **65** | 53 + 12 = 65 ✅ 与实测一致 |
| 全新 id | **7** | `page_route`、`layout_action_bar`、`tv_rule_summary`、`btn_rule_expand`、`btn_adv_toggle`、`btn_adv_reset`、`layout_adv_body` |
| **最终定义总数** | **72** | 65 + 7 |
| 其中必须被 Java 解析 | **72 全部** | 既有 62 个 + 新增引用 10 个（`icon_draw`、`label_draw`、`tv_rules` 由"定义但未引用"转为被引用，加 7 个全新 id）。改造后**没有任何孤立 id** |

> ⚠️ **对 PRD 的一处必要偏离**：PRD 列了 6 个新 id，本设计新增第 7 个 `layout_action_bar`。原因见 §4 —— 操作栏作为 `FrameLayout` 直接子节点后，必须能在切页时整体隐藏，否则会浮在参数/路线/更多三页之上。这个 id 无法用现有 id 替代（现有 4 个按钮的 `visibility` 已被 `updateButtons()` 的状态机占用，不能复用）。

---

## 4. 固定操作栏实现方案

### 4.1 三个候选

| 方案 | 做法 | 判定 |
|---|---|---|
| **A. 留在 `page_run` 内 + paddingBottom** | 4 按钮仍是 `page_run` 内层 LinearLayout 的最后一个子节点，只加大 padding | ❌ **不满足"固定"**。`page_run` 是 ScrollView，按钮会随内容滚出屏幕。跑步中用户滚上去看历史记录就够不到"暂停"，这是不可接受的 |
| **B. 外提到 `FrameLayout` + `layout_gravity="bottom"`（选定）** | 4 按钮成为 `content` FrameLayout 的第 5 个子节点，`layout_gravity=bottom`；`page_run` 内层 LinearLayout 加 `paddingBottom` 避让 | ✅ 真正固定；tab bar 完全不动；4 个页面结构对称 |
| **C. 把 `page_run` 改成 vertical LinearLayout（内嵌 ScrollView weight=1 + 操作栏）** | `page_run` id 从 ScrollView 挪到 LinearLayout，操作栏天然被 `page_run` 的 GONE 一起隐藏，无需新 id、无需避让 padding | ⚠️ 功能上更省事，但**改变了 `page_run` 的 View 类型**，且使 3 个页面的根节点结构不再一致。作为**兜底方案**保留 |

### 4.2 选定方案 B 的具体层级位置

```
LinearLayout root (vertical)
├── FrameLayout content (0dp, weight=1)      ← 底边 = tab bar 上沿，无重叠
│   ├── [0] ScrollView page_run
│   ├── [1] ScrollView page_params
│   ├── [2] ScrollView page_route
│   ├── [3] ScrollView page_more
│   └── [4] LinearLayout layout_action_bar   ← 必须是最后一个子节点（后绘制 = 在最上层）
│              android:layout_gravity="bottom"
└── LinearLayout 底部导航 (64dp)              ← 一个像素都不改
```

**四个要点**

1. **必须放在 `FrameLayout` 内、且必须是最后一个子节点**。`FrameLayout` 按声明顺序叠放，放最后才能盖在 ScrollView 之上。
2. **`layout_gravity="bottom"` 对齐的是 `content` 的底边，而 `content` 的底边正好是 tab bar 的顶边**。因此操作栏天然紧贴 tab bar 上方，`64dp` 的 tab bar 高度无需任何调整，也不会被遮挡。
3. **`page_run` 避让**：`page_run` 内层 LinearLayout 的 `paddingBottom` 从 `20dp` 改为 **`96dp`**。
   计算：按钮高 54dp + 操作栏上下 padding 8+8 + 额外视觉留白 26 = 96dp。这样滚到底时 `status_text` 仍能完整露出，不会被操作栏压住。
4. **切页必须隐藏**：`selectTab(idx)` 中 `layout_action_bar` 的 `visibility = (idx == 0 ? VISIBLE : GONE)`。这是方案 B 唯一的额外成本，也是新增 `layout_action_bar` id 的原因。

### 4.3 为什么不用 `CoordinatorLayout` / 不用 `app:layout_anchor`

引入 `CoordinatorLayout` 需要给 `content` 换根节点类型，且与现有 `LinearLayout weight=1` 的布局契约冲突；而"固定底栏"这种静态需求用 `FrameLayout + layout_gravity` 就是最简解。**不引入新依赖是硬约束。**

---

## 5. `MainActivity.java` 改动点清单（精确到方法 + 行号）

> 行号基于**当前 2028 行版本**。工程师请按行号从大到小（自下而上）修改，避免前面的编辑导致后面行号漂移。

### 5.1 字段声明区（L82–L101）

| 行号 | 现状 | 改为 |
|---|---|---|
| L82 | `private View pageRun, pageParams, pageMore;` | `private View pageRun, pageParams, pageRoute, pageMore;` |
| L83 | `private View tabRun, tabParams, tabMore;` | `private View tabRun, tabParams, tabDraw, tabMore;` |
| L84 | `private ImageView iconRun, iconParams, iconMore;` | `private ImageView iconRun, iconParams, iconDraw, iconMore;` |
| L85 | `private TextView labelRun, labelParams, labelMore;` | `private TextView labelRun, labelParams, labelDraw, labelMore;` |
| L95 之后（新增） | — | `private View actionBar;`<br>`private TextView tvRuleSummary, btnRuleExpand, btnAdvToggle, btnAdvReset;`<br>`private View layoutAdvBody;`<br>`private TextView tvRules;`<br>`private boolean advExpanded = false;`<br>`private boolean rulesExpanded = false;` |

### 5.2 `initAll()` 绑定区

| 行号 | 改动 |
|---|---|
| L265–267 | 在 `pageMore = findViewById(R.id.page_more);` **之后**插入 `pageRoute = findViewById(R.id.page_route);`（顺序不影响，但放在一起便于阅读） |
| L268–270 | 在 `tabMore = findViewById(R.id.tab_more);` 后插入 `tabDraw = findViewById(R.id.tab_draw);` |
| **L272–277** | **删除整块**（`// 「绘制」tab 不是页面…` 注释 + `tabDraw` 查找 + `startActivity` 监听）。改为：<br>`// 「路线」tab 现在是页面，不再是跳转`<br>`tabDraw = findViewById(R.id.tab_draw);`<br>`if (tabDraw != null) tabDraw.setOnClickListener(v -> selectTab(2));` |
| L278–280 | `iconMore = findViewById(R.id.icon_more);` 后插入 `iconDraw = findViewById(R.id.icon_draw);` |
| L281–283 | `labelMore = findViewById(R.id.label_more);` 后插入 `labelDraw = findViewById(R.id.label_draw);` |
| L284 之后 | 插入 `actionBar = findViewById(R.id.layout_action_bar);` |
| L304–307 附近 | 插入 `tvRules = findViewById(R.id.tv_rules);`<br>`tvRuleSummary = findViewById(R.id.tv_rule_summary);`<br>`btnRuleExpand = findViewById(R.id.btn_rule_expand);`<br>`btnAdvToggle = findViewById(R.id.btn_adv_toggle);`<br>`btnAdvReset = findViewById(R.id.btn_adv_reset);`<br>`layoutAdvBody = findViewById(R.id.layout_adv_body);` |
| **L318** | `setupTabs();` 之后插入 `initCollapsibles();`（新方法，见 §5.6） |

> 注：L189–L197 的 `btn_draw_route` 点击/长按监听（9001）**保持原样**，只是控件换了父容器，`findViewById` 依然命中。

### 5.3 `setupTabs()`（L373–378）—— 扩展为 4 tab

```java
private void setupTabs() {
    tabRun.setOnClickListener(v -> selectTab(0));
    tabParams.setOnClickListener(v -> selectTab(1));
    if (tabDraw != null) tabDraw.setOnClickListener(v -> selectTab(2));   // 【新】路线页
    tabMore.setOnClickListener(v -> selectTab(3));                        // 【改】2 → 3
    selectTab(0);
}
```

- **L376 `selectTab(2)` → `selectTab(3)` 是全项目最危险的一行**：漏改会让「更多」tab 显示「路线」页，而「路线」页因 idx=2 无人指向而永远不可达。
- `tabDraw` 的监听在这里统一注册；L272–277 的旧注册块必须删除，否则重复注册（后注册者生效，但语义混乱）。

### 5.4 `selectTab(int)`（L380–396）—— 映射扩展到 4 槽位

```java
private void selectTab(int idx) {
    if (pageRun == null) return;
    pageRun.setVisibility(idx == 0 ? View.VISIBLE : View.GONE);
    pageParams.setVisibility(idx == 1 ? View.VISIBLE : View.GONE);
    if (pageRoute != null) pageRoute.setVisibility(idx == 2 ? View.VISIBLE : View.GONE);
    pageMore.setVisibility(idx == 3 ? View.VISIBLE : View.GONE);          // 【改】2 → 3
    if (actionBar != null) actionBar.setVisibility(idx == 0 ? View.VISIBLE : View.GONE);  // 【新】

    int on  = ContextCompat.getColor(this, R.color.brand);
    int off = ContextCompat.getColor(this, R.color.text_hint);

    iconRun.setColorFilter(idx == 0 ? on : off);
    iconParams.setColorFilter(idx == 1 ? on : off);
    if (iconDraw != null) iconDraw.setColorFilter(idx == 2 ? on : off);   // 【新】补高亮
    iconMore.setColorFilter(idx == 3 ? on : off);                          // 【改】2 → 3

    labelRun.setTextColor(idx == 0 ? on : off);
    labelParams.setTextColor(idx == 1 ? on : off);
    if (labelDraw != null) labelDraw.setTextColor(idx == 2 ? on : off);   // 【新】补高亮
    labelMore.setTextColor(idx == 3 ? on : off);                           // 【改】2 → 3
}
```

**签名 `selectTab(int)` 不变**，4 个既有调用点（L374/L377/L1046/L1098，全部传 0）行为完全不变：都落到 `idx == 0` 分支 → `page_run` 可见、操作栏可见、`icon_run`/`label_run` 高亮。✅

### 5.5 `updateButtons()`（L1658–1666）—— 接入状态驱动显隐

现状只做 `setEnabled`，4 个按钮常驻占位。改为显隐 + 使能双驱动：

```java
private void updateButtons() {
    TrackCore e = TrackCore.get();
    boolean hasPath = points.size() >= 2;
    boolean running = e.isRunning();
    boolean paused  = e.isPaused();
    boolean idle    = !running && !paused;

    // 状态驱动显隐：空闲只露「开始」，跑中露「暂停/终止」，暂停露「恢复/终止」
    btnStart.setVisibility(idle    ? View.VISIBLE : View.GONE);
    btnPause.setVisibility(running ? View.VISIBLE : View.GONE);
    btnResume.setVisibility(paused ? View.VISIBLE : View.GONE);
    btnStop.setVisibility(idle     ? View.GONE : View.VISIBLE);

    // 使能态保持不变，仅 idle 时 start 还要看有没有路线
    btnStart.setEnabled(hasPath && idle);
    btnPause.setEnabled(running);
    btnResume.setEnabled(paused);
    btnStop.setEnabled(running || paused);

    btnFloat.setText(WidgetService.alive ? "关闭悬浮窗" : "开启悬浮窗");
}
```

- 4 个按钮都是 `layout_width=0dp + layout_weight=1`，`GONE` 的按钮不参与权重分配，剩下的按钮自动均分整行宽度 —— 无需改布局。
- `updateButtons()` 的调用时机已覆盖（L327 initAll 尾部、L334 onResume、`TrackCore.Listener` 回调），无需新增调用点。
- **不要**在这里操作 `actionBar` 的 visibility —— 那是 `selectTab` 的职责，两处都改会互相覆盖。

### 5.6 折叠交互 —— 新增 3 个方法，插在 L396 之后（`selectTab` 结束、`SP_PARAMS` 之前）

```java
// ── 折叠区初始化：只注册监听，不改状态 ──────────────────────────
private void initCollapsibles() {
    if (btnRuleExpand != null) btnRuleExpand.setOnClickListener(v -> toggleRules());
    if (btnAdvToggle  != null) btnAdvToggle.setOnClickListener(v -> toggleAdvanced());
    if (btnAdvReset   != null) btnAdvReset.setOnClickListener(v -> resetAdvanced());
    applyRulesState();
    applyAdvState();
}

private void toggleRules() {
    rulesExpanded = !rulesExpanded;
    applyRulesState();
}

private void applyRulesState() {
    if (tvRules != null) tvRules.setVisibility(rulesExpanded ? View.VISIBLE : View.GONE);
    if (tvRuleSummary != null) tvRuleSummary.setVisibility(rulesExpanded ? View.GONE : View.VISIBLE);
    if (btnRuleExpand != null) btnRuleExpand.setText(rulesExpanded ? R.string.btn_collapse : R.string.btn_expand);
}

private void toggleAdvanced() {
    advExpanded = !advExpanded;
    applyAdvState();
}

private void applyAdvState() {
    if (layoutAdvBody != null) layoutAdvBody.setVisibility(advExpanded ? View.VISIBLE : View.GONE);
    if (btnAdvToggle != null) btnAdvToggle.setText(advExpanded ? R.string.label_advanced_open : R.string.label_advanced);
}

// 高级设置恢复出厂：只重置 4 个隐藏参数，不动速度/步频/目标距离
private void resetAdvanced() {
    if (inputRepetitions  != null) inputRepetitions.setText("1");
    if (inputInterval     != null) inputInterval.setText("0.3");
    if (inputAltitude     != null) inputAltitude.setText("20");
    if (inputAcceleration != null) inputAcceleration.setText("8");
    saveParams();
    toast("高级设置已恢复默认");
}
```

**放置理由**：紧跟 `selectTab` 之后，与"页面可见性"逻辑聚在一起；`SP_PARAMS` 常量与 `getSpeedMps()` 等业务方法从 L398 开始，折叠交互属于纯 UI 状态，不应插进业务区。

**默认状态**：两者都**折叠**（`rulesExpanded = false` / `advExpanded = false`）。`tv_rules` 在 XML 里直接写 `visibility="gone"`，`layout_adv_body` 同样，保证首帧不闪。

**可选增强（P2）**：把 `rulesExpanded` / `advExpanded` 存进 `SharedPreferences("ui_state")`，`initCollapsibles()` 里读取。不影响验收，可延后。

### 5.7 `refreshHistory()`（L1985–2028）—— 历史折叠为 2 条

| 行号 | 改动 |
|---|---|
| **L1988** | `com.runfast.app.data.RunLog.recent(this, 5)` → `com.runfast.app.data.RunLog.recent(this, 2)` |
| L1992 | `tv_history_total` 的文案（累计里程/次数）**保持不变**，它统计全量，不受折叠影响 |

> 只改取数条数，不改 `RunLog` 类，不改 `history_list` 的 `addView` 逻辑。如果 PM 后续要求「查看全部」，再加一个入口，本次不做。

### 5.8 无需改动但必须回归验证的方法

| 方法 | 行号 | 为什么容易被误伤 |
|---|---|---|
| `onActivityResult` | L1029–1055 | 内部 `kmlFilePath.setText()`（L1045）+ `selectTab(0)`（L1046），控件换父容器后仍须命中 |
| `loadDrawnByName` | L1058–1107 | 内部 `selectTab(0)`（L1098）+ `switchTrack()` |
| `switchTrack` | L1109–1126 | 内部 `tvTrackCount.setText()`（L1125），`tv_track_count` 已迁到 `page_route` |
| `loadDefaultKml` | L1145–1172 | 内部两处 `kmlFilePath.setText()` |
| `showInfo` / `processKmlFile` | L809 起 | 内部 `kmlInfo.setText()` |
| `fillHelp` | L643–672 | 内部 `tvHelp.setText()`，`tv_help` 已迁到 `page_more` |
| `initAll` 尾部 | L318–327 | `setupTabs / loadParams / fillHelp / updateButtons` 的调用顺序不能乱 |

---

## 6. id 迁移映射表

> 「迁移路径」= 旧父容器 → 新父容器。**id 名一律不变**，`findViewById` 全为 Activity 级扁平查找，因此路径变更对 Java 侧完全透明。

### 6.1 换父容器的 12 个 id

| # | id | 旧父容器 | 新父容器 | Java 引用位置 | 风险 |
|---|---|---|---|---|---|
| 1 | `btn_start` | `page_run` 内层 LinearLayout（L310–363 按钮行） | `layout_action_bar` 内层 horizontal | L179、L227、L1661 | 低 |
| 2 | `btn_pause` | 同上 | 同上 | L180、L228、L1662 | 低 |
| 3 | `btn_resume` | 同上 | 同上 | L181、L229、L1663 | 低 |
| 4 | `btn_stop` | 同上 | 同上 | L182、L230、L1664 | 低 |
| 5 | `tv_track_count` | `page_params` → 轨迹文件卡 标题行（L456） | `page_route` → 轨迹文件卡 标题行 | L304、L1125 | 低 |
| 6 | `kml_file_path` | `page_params` → 轨迹文件卡（L470） | `page_route` → 轨迹文件卡 | L144、L114、L1045、L1152、L1167 | **中**（只读性，见 §9） |
| 7 | `btn_browse` | `page_params` → 轨迹文件卡（L484） | `page_route` → 轨迹文件卡 | L224 | 低 |
| 8 | `btn_kml_repo` | `page_params` → 轨迹文件卡（L502） | `page_route` → 轨迹文件卡 | L217 | 低 |
| 9 | `btn_draw_route` | `page_params` → 轨迹文件卡（L516） | `page_route` → 轨迹文件卡 | L191 | **中**（9001 链路，见 §9） |
| 10 | `btn_pick_drawn` | `page_params` → 轨迹文件卡（L531） | `page_route` → 轨迹文件卡 | L211 | 低 |
| 11 | `kml_info` | `page_params` → 轨迹文件卡（L548） | `page_route` → 轨迹文件卡 | L145、`showInfo()` | 低 |
| 12 | `tv_help` | `page_params` → 说明卡（L868） | `page_more` → 使用说明卡 | L305、L644 | 低 |

### 6.2 位置不变（容器内重排）的 53 个 id

| 归属 | 数量 | id |
|---|---|---|
| `page_run` 内容 | 12 | `tv_version` `tv_distance` `tv_time` `tv_pace` `tv_speed` `progress_bar` `tv_live_spm` `btn_satellite` `track_map` `tv_history_total` `history_list` `status_text` |
| `page_params` 内容 | 16 | `tv_rules` `lbl_speed_minus` `input_speed` `lbl_speed_plus` `btn_decrease_speed` `btn_increase_speed` `tv_pace_hint` `input_spm` `tv_stride_hint` `input_target_km` `input_variation` `btn_import_params` `input_repetitions` `input_interval` `input_altitude` `input_acceleration` |
| `page_more` 内容 | 9 | `btn_float` `btn_update` `btn_step_vib` `btn_selfcheck` `btn_nfc_tool` `btn_language` `btn_invite` `tv_version_full` `tv_repo_url` |
| tab bar | 13 | `tab_run` `icon_run` `label_run` `tab_params` `icon_params` `label_params` `tab_draw` `icon_draw` `label_draw` `tab_more` `icon_more` `badge_more` `label_more` |
| 页面容器 | 3 | `page_run` `page_params` `page_more` |
| **小计** | **53** | |

### 6.3 新增 7 个 id

| id | 类型 | 父容器 | 默认 visibility | Java 引用 |
|---|---|---|---|---|
| `page_route` | ScrollView | `content` FrameLayout | `gone` | `pageRoute` 字段，`selectTab` |
| `layout_action_bar` | LinearLayout | `content` FrameLayout（末位） | `visible` | `actionBar` 字段，`selectTab` |
| `tv_rule_summary` | TextView | `page_params` 规则卡 | `visible` | `applyRulesState` |
| `btn_rule_expand` | TextView | `page_params` 规则卡 | `visible` | `initCollapsibles` |
| `btn_adv_toggle` | TextView | `page_params` 高级设置区 | `visible` | `initCollapsibles` |
| `btn_adv_reset` | TextView | `page_params` 高级设置区 | `visible` | `initCollapsibles` |
| `layout_adv_body` | LinearLayout | `page_params` 高级设置区 | `gone` | `applyAdvState` |

**账目核对**：12（换父）+ 53（不动）+ 7（新增）= **72**；其中既有 65 个 id 全部保留 = **62 个 Java 引用零缺失**。✅

---

## 7. 数据结构与调用流程

### 7.1 类图（View 字段 + 关键方法 + 引擎协作）

```mermaid
classDiagram
    direction TB

    class MainActivity {
        <<AppCompatActivity>>
        -View pageRun
        -View pageParams
        -View pageRoute
        -View pageMore
        -View actionBar
        -View tabDraw
        -ImageView iconDraw
        -TextView labelDraw
        -TextView tvRules
        -TextView tvRuleSummary
        -TextView btnRuleExpand
        -TextView btnAdvToggle
        -TextView btnAdvReset
        -View layoutAdvBody
        -boolean rulesExpanded
        -boolean advExpanded
        -Button btnStart
        -Button btnPause
        -Button btnResume
        -Button btnStop
        -EditText kmlFilePath
        -TextView kmlInfo
        -TextView tvTrackCount
        -TextView tvHelp
        -LinearLayout historyList
        -List~Track~ tracks
        -Track currentTrack
        -List~Point~ points
        +void initAll(Bundle)
        +void onResume()
        +void onPause()
        +void onActivityResult(int,int,Intent)
        -void setupTabs()
        -void selectTab(int idx)
        -void initCollapsibles()
        -void toggleRules()
        -void applyRulesState()
        -void toggleAdvanced()
        -void applyAdvState()
        -void resetAdvanced()
        -void updateButtons()
        -void loadDrawnByName(String)
        -void switchTrack(Track)
        -void loadDefaultKml()
        -void processKmlFile(Uri)
        -void refreshHistory()
        -void fillHelp()
    }

    class Track {
        +String name
        +List~Point~ pts
        +List~Double~ cum
        +double total
    }

    class TrackCore {
        <<singleton>>
        +TrackCore get()
        +boolean isRunning()
        +boolean isPaused()
        +void pause()
        +void resume()
        +void addListener(Listener)
    }

    class Params {
        +int paceSec
        +int stepSpm
        +double targetKm
        +int variationPct
        +double intervalSec
        +double altitude
        +double accuracy
        +int reps
        +String trackName
        +void save(Context)
        +Params load(Context)
    }

    class RunLog {
        +List~Entry~ recent(Context, int n)
        +double totalKm(Context)
    }

    class RouteDrawActivity {
        <<Activity>>
        +Intent putExtra("route_name")
    }

    class KmlRepoActivity {
        <<Activity>>
        +Intent putExtra("kml_path")
    }

    MainActivity "1" --> "0..*" Track : tracks
    MainActivity --> TrackCore : 状态源
    MainActivity ..> Params : 读写参数
    MainActivity ..> RunLog : 历史统计
    MainActivity ..> RouteDrawActivity : startActivityForResult 9001
    MainActivity ..> KmlRepoActivity : startActivityForResult 9002
    TrackCore ..> MainActivity : Listener 回调
```

### 7.2 时序图：路线 tab 全链路

```mermaid
sequenceDiagram
    autonumber
    actor U as 用户
    participant MA as MainActivity
    participant ST as selectTab(int)
    participant V as activity_fake_gps<br/>Views
    participant RD as RouteDrawActivity
    participant SP as SharedPreferences<br/>drawn_routes

    Note over U,V: 阶段一 —— 切到路线页
    U->>MA: 点击 tab_draw
    MA->>ST: selectTab(2)
    ST->>V: page_run.setVisibility(GONE)
    ST->>V: page_params.setVisibility(GONE)
    ST->>V: page_route.setVisibility(VISIBLE)
    ST->>V: page_more.setVisibility(GONE)
    ST->>V: layout_action_bar.setVisibility(GONE)
    ST->>V: icon_draw / label_draw 置 brand 色
    ST->>V: 其余 icon/label 置 text_hint 色

    Note over U,V: 阶段二 —— 选/画路线
    U->>MA: 点击 btn_draw_route
    MA->>RD: startActivityForResult(9001)
    U->>RD: 绘制并保存
    RD-->>MA: onActivityResult(9001, RESULT_OK, {route_name})

    Note over U,MA: 阶段三 —— 回填并跳回跑步页
    MA->>MA: onActivityResult 判 resultCode==RESULT_OK
    MA->>MA: loadDrawnByName(route_name)
    MA->>SP: getString("list")
    SP-->>MA: JSONArray 路线列表
    MA->>MA: 倒序匹配 name，构建 Track（去闭合尾点、算 cum/total）
    MA->>MA: switchTrack(track)
    MA->>V: track_map.setTrack(points, cum)
    MA->>V: tv_track_count.setText("N 条路线")
    MA->>MA: selectTab(0)
    MA->>V: page_run.VISIBLE / page_route.GONE
    MA->>V: layout_action_bar.VISIBLE
    MA->>V: icon_run / label_run 置 brand 色
    MA-->>U: toast("已加载「xxx」· N 米")

    Note over U,MA: 阶段四 —— 路线库分支（9002）
    U->>MA: 点击 btn_kml_repo
    MA->>MA: startActivityForResult(KmlRepoActivity, 9002)
    MA-->>MA: onActivityResult(9002, OK, {kml_path, route_name})
    MA->>MA: loadFromStream(FileInputStream(path), name)
    MA->>V: kml_file_path.setText(name)
    MA->>MA: selectTab(0)
```

### 7.3 操作栏状态机

```mermaid
stateDiagram-v2
    [*] --> Idle

    Idle --> Running : startRun()<br/>btn_start 点击
    Running --> Paused : TrackCore.pause()<br/>btn_pause 点击
    Paused --> Running : TrackCore.resume()<br/>btn_resume 点击
    Running --> Idle : confirmStop()<br/>btn_stop 确认
    Paused --> Idle : confirmStop()<br/>btn_stop 确认

    state Idle {
        [*] --> ShowStart
        ShowStart : btn_start VISIBLE<br/>btn_stop GONE<br/>btn_start.enabled = hasPath
    }
    state Running {
        [*] --> ShowPause
        ShowPause : btn_pause VISIBLE<br/>btn_stop VISIBLE<br/>btn_start GONE
    }
    state Paused {
        [*] --> ShowResume
        ShowResume : btn_resume VISIBLE<br/>btn_stop VISIBLE<br/>btn_start GONE
    }

    note right of Idle
        updateButtons() 每次状态变化
        由 TrackCore.Listener 触发
    end note
```

### 7.4 布局可见性真值表（`selectTab` 唯一权威）

| idx | page_run | page_params | page_route | page_more | action_bar | 高亮项 |
|---|---|---|---|---|---|---|
| 0 跑步 | **VISIBLE** | gone | gone | gone | **VISIBLE** | `icon_run` / `label_run` |
| 1 参数 | gone | **VISIBLE** | gone | gone | gone | `icon_params` / `label_params` |
| 2 路线 | gone | gone | **VISIBLE** | gone | gone | `icon_draw` / `label_draw` |
| 3 更多 | gone | gone | gone | **VISIBLE** | gone | `icon_more` / `label_more` |

---

## 8. 任务列表

> **关于粒度**：本项目的改动面天然很窄（1 个 1235 行 XML + 1 个 2028 行 Java），硬性拆成 5 个"各含 3 文件"的任务只会制造虚假边界。以下按**风险边界**分组，任务数 5（未超上限），文件数在 T01/T05 上低于 3 —— 这是对现实的诚实反映，而非偷懒。

### T01 · 资源与图标准备　P0

| 项 | 内容 |
|---|---|
| 涉及文件 | `app/src/main/res/values/strings.xml`<br>`app/src/main/res/drawable/ic_tab_route.xml`（新建） |
| 依赖 | 无 |
| 具体工作 | ① `strings.xml` 新增 10 键：`tab_route`(路线)、`title_route`(路线)、`rule_summary`(一行摘要)、`btn_expand`(展开)、`btn_collapse`(收起)、`label_advanced`(高级设置)、`label_advanced_open`(高级设置 ▾)、`btn_reset_default`(恢复默认)、`label_repetitions`(循环次数)、`label_interval`(间隔/秒)、`label_altitude`(海拔/米)、`label_accuracy`(定位精度/米)<br>② 新建 `ic_tab_route.xml`，24dp vector，`viewportWidth/Height=24`，路径形如一条折线 + 起终点圆点，`fillColor="#000000"`（与 `ic_tab_params.xml` 同规格，靠 `android:tint` 上色） |
| 验收点 | `strings.xml` 无重复键（`aapt` 会报 duplicate）；`ic_tab_route.xml` 是合法 vector，`./gradlew :app:assembleDebug` 通过；`ic_tab_params.xml` 未被修改 |

### T02 · 布局骨架重排（核心）　P0

| 项 | 内容 |
|---|---|
| 涉及文件 | `app/src/main/res/layout/activity_fake_gps.xml` |
| 依赖 | T01（XML 要引用新字符串与新图标，否则编译失败） |
| 具体工作 | ① 新增 `page_route` ScrollView（`gone`），放在 `page_params` 与 `page_more` 之间<br>② 剪切 L432–559「轨迹文件」整卡 → 迁入 `page_route`<br>③ 剪切 L850–876「说明」整卡 → 迁入 `page_more`，置于功能卡与关于卡之间<br>④ 剪切 L310–363 按钮行 → 移出 `page_run`，作为 `content` FrameLayout 末位子节点，加 `layout_gravity="bottom"`、`layout_action_bar` id、背景与 elevation<br>⑤ `page_run` 内层 LinearLayout `paddingBottom` 20dp → **96dp**<br>⑥ `page_params` 规则卡改为「摘要 + 展开」结构（`tv_rules` 加 `visibility="gone"`，新增 `tv_rule_summary` / `btn_rule_expand`）<br>⑦ `page_params` 核心参数卡尾部新增高级设置折叠区（`btn_adv_toggle` / `btn_adv_reset` / `layout_adv_body`(gone)），4 个原隐藏 EditText 移入 `layout_adv_body` 并**去掉 `visibility="gone"` 与 `1dp` 尺寸**，改为正常行内控件<br>⑧ `tab_draw` 的 `icon_draw` src 改 `@drawable/ic_tab_route`；`label_draw` text 改 `@string/tab_route`<br>⑨ `kml_file_path` 补 `focusable=false cursorVisible=false clickable=false longClickable=false` |
| 验收点 | 布局 id 定义数 = **72**；`page_route` 默认 `gone`；`layout_action_bar` 是 `content` 的**最后一个**子节点；tab bar 仍是 `64dp`；`page_run` 的 12 个 id 全在、4 个按钮已移出；`tv_help` 在 `page_more`；Lint 无 "id not found"；`assembleDebug` 通过 |

> ⚠️ **⑦ 的注意点**：`input_repetitions` / `input_interval` / `input_altitude` / `input_acceleration` 当前是 `1dp × 1dp + alpha=0 + gone` 的"假控件"。移入 `layout_adv_body` 后必须改成正常尺寸（如 `84dp × 38dp`），否则用户展开后看到 4 个不可见空行。`saveParams()`/`loadParams()` 对它们的读写逻辑完全不变。

### T03 · 4 槽位导航 + tab 高亮补全　P0

| 项 | 内容 |
|---|---|
| 涉及文件 | `app/src/main/java/com/runfast/app/MainActivity.java` |
| 依赖 | T02（id 必须先存在，否则 `findViewById` 返回 null） |
| 具体工作 | ① 字段声明扩展（L82–L85、L95 后）<br>② `initAll()` 绑定新增（L265–L307 区）<br>③ **删除 L272–277 的 `tab_draw → startActivity` 块**<br>④ `setupTabs()`（L373–378）改为 4 tab，`tabMore` 的 idx 由 2 改 3<br>⑤ `selectTab()`（L380–396）扩展 4 槽位 + `actionBar` 可见性 + `iconDraw`/`labelDraw` 高亮 |
| 验收点 | 点 4 个 tab 分别显示 `page_run` / `page_params` / `page_route` / `page_more`，**无错位**；4 个 tab 均有高亮（`icon_draw`/`label_draw` 不再恒定灰色）；点「路线」tab **不再跳出 Activity**；操作栏仅跑步页可见；4 处 `selectTab(0)`（L374/L377/L1046/L1098）行为与改造前完全一致 |

### T04 · 折叠交互 + 操作栏状态机 + 历史折叠　P1

| 项 | 内容 |
|---|---|
| 涉及文件 | `app/src/main/java/com/runfast/app/MainActivity.java` |
| 依赖 | T03 |
| 具体工作 | ① L396 后新增 `initCollapsibles()` / `toggleRules()` / `applyRulesState()` / `toggleAdvanced()` / `applyAdvState()` / `resetAdvanced()`<br>② `initAll()` 的 L318 `setupTabs();` 后插入 `initCollapsibles();`<br>③ `updateButtons()`（L1658–1666）改为显隐 + 使能双驱动<br>④ `refreshHistory()` 的 L1988 `recent(this, 5)` → `recent(this, 2)` |
| 验收点 | 规则卡默认只显示一行摘要，点「展开」露出完整 8 条规则、文案变「收起」；高级设置默认收起，展开后 4 个参数可见可编辑、输入值能存进 `Params`；「恢复默认」把 4 项还原为 1 / 0.3 / 20 / 8 并 toast；空闲只见「开始」，跑中只见「暂停+终止」，暂停只见「恢复+终止」，且剩余按钮自动均分整行宽度；历史卡最多 2 条记录 |

### T05 · 编译 + id 完整性 + 回归验证　P0

| 项 | 内容 |
|---|---|
| 涉及文件 | 只读校验，不新增业务文件（可选落一个 `tools/check_ids.sh`） |
| 依赖 | T03、T04 |
| 具体工作 | ① `./gradlew :app:assembleDebug`<br>② 静态 id 对账：`grep -o 'R\.id\.[a-zA-Z_0-9]*' MainActivity.java \| sort -u` 逐项在 `activity_fake_gps.xml` 中 `grep` 命中<br>③ 逐条走查 4 条链路：tab 切换 / 9001 绘制返回 / 9002 路线库返回 / browse 选文件<br>④ 旋转屏幕、切后台回前台、`recreate()`（语言切换）各验一次 |
| 验收点 | 编译 0 error；**62 个原有引用 100% 命中**；`loadDrawnByName` 与 `onActivityResult` 的 `selectTab(0)` 均能正确跳回跑步页并显示操作栏；无 `NullPointerException`；`logcat` 无 `FakeGPS: onCreate crashed` |

---

## 9. 风险清单

### R1 · `selectTab` 槽位映射错位（**最高危**）

- **现象**：`page_more` 的 idx 未从 2 改为 3，导致「更多」tab 显示「路线」页；「路线」页因 idx=2 被 `tab_more` 抢占而**永远不可达**，同时 `icon_more` 高亮逻辑错乱。
- **根因**：`selectTab` 内部是硬编码的 `idx == N` 字面量，插入新页面时不会编译报错。
- **缓解**：T03 验收点明确要求"4 个 tab 无错位"；建议改造后把 `selectTab` 的 4 个分支写成 `switch(idx)` 并在 `default` 里 `selectTab(0)` 兜底，让越界自动回落而非白屏。
- **兜底**：`git diff` 中 L376 必须出现 `2 → 3` 的变更，code review 时逐字确认。

### R2 · `onActivityResult` 9001 / `loadDrawnByName` 链路断裂

- **现象**：绘制页保存返回后，跑步页没切换、操作栏不出现、或 toast 报"没找到刚保存的路线"。
- **根因**：`loadDrawnByName` 末尾（L1098）依赖 `selectTab(0)` 才能把用户带回跑步页；若 `selectTab` 改造后 `idx == 0` 分支漏了 `actionBar.VISIBLE`，用户会看到"没有开始按钮"的空页面，误以为加载失败。
- **缓解**：`loadDrawnByName` **本身不改一行代码**，风险只来自 `selectTab`。T05 必须实测 9001 全链路。
- **关联**：`btn_draw_route` 换父容器到 `page_route` 后，L191 的 `findViewById` 依然命中；但**如果 T02 误删了该按钮**，`findViewById` 返回 null，L192 的 `btnDraw.setOnClickListener` 会立刻 NPE。这是 T02 最需要防的单点。

### R3 · `kml_file_path` 只读性

- **现状**：`android:inputType="none"`（L476）。`inputType="none"` 只影响软键盘类型，**并不阻止获得焦点**——用户长按仍可能调出"粘贴"，把路径改成任意字符串，而 `kmlFilePath` 的文本会被 `loadDefaultKml()` / `onActivityResult` 覆写，导致界面显示与实际加载的轨迹不一致，属于"看起来能用但数据错"的隐蔽 bug。
- **缓解**：T02 补 `focusable="false"`、`cursorVisible="false"`、`clickable="false"`、`longClickable="false"`。`setText()` 在不可聚焦状态下**依然生效**，不影响 L114/L1045/L1152/L1167 的四处写入。
- **验证**：进路线页后长按路径框，应无任何反应、无光标、无粘贴菜单。

### R4 · tab 高亮态缺失（改造前已存在的 bug）

- **现状**：`icon_draw` / `label_draw` 在 Java 中**零引用**（已实测），所以「绘制」tab 永远是 `text_hint` 灰色，即便用户点了它。这是本次重构顺带修复的既有缺陷。
- **风险**：工程师若只改 `selectTab` 的 visibility 分支而忘了补 `iconDraw.setColorFilter(...)` / `labelDraw.setTextColor(...)`，会保留这个 bug，且因为 `icon_draw` 现在有了 id 引用而**看起来已经修好**，极易漏测。
- **缓解**：T03 验收点单独列出"4 个 tab 均有高亮"；建议逐一点击 4 个 tab 并截图比对。

### R5 · 操作栏遮挡内容 / 误显示在其他页

- **遮挡**：`page_run` 内层 `paddingBottom` 若仍为 20dp，滚到底时 `status_text` 会被操作栏压住。已规定改 96dp。
- **误显示**：`selectTab` 若漏掉 `actionBar` 的 visibility，操作栏会浮在参数/路线/更多页底部，盖住「导入参数」「恢复默认」等按钮。
- **缓解**：T02 验收点检查 padding 值；T03 验收点检查"操作栏仅跑步页可见"。

### R6 · 4 个"假控件"移入高级设置后仍是 1dp/不可见

- **现象**：用户展开高级设置，看到 4 个空白行，无法输入。
- **根因**：原 L813–847 的 4 个 EditText 是 `1dp × 1dp + alpha=0 + gone`，只为保留 id 供 `loadParams()`/`saveParams()` 读写。直接整块剪切会把这个"假"属性带过去。
- **缓解**：T02 工作项 ⑦ 已明确要求改回正常尺寸并移除 `alpha=0` / `visibility=gone`。
- **验证**：展开高级设置后 4 行都能点、能输入、能保存，重进 App 后值被 `loadParams()` 正确回填。

### R7 · `tv_rules` 折叠后 `fillHelp` / 规则文案的连带影响

- **说明**：`tv_rules` 改造前在 Java 中零引用（纯 XML 静态文案），改造后被 `applyRulesState()` 引用。`fillHelp()` 只操作 `tv_help`，与 `tv_rules` 无关，**无冲突**。
- **风险**：若工程师把 `tv_rules` 的 `@string/rule_body` 改成摘要文案，会导致展开后内容重复/缺失。**`tv_rules` 必须保留完整 `rule_body`，摘要单独放 `tv_rule_summary`。**

### R8 · 语言切换 `recreate()` 后折叠状态丢失

- **现象**：用户在参数页展开了高级设置，切英文后页面重建，折叠区回到收起态。
- **评估**：**可接受**。`recreate()` 本就重建全部 View，且 `Params` 的值从 `SharedPreferences` 恢复，不丢数据，只丢"展开与否"这个纯 UI 状态。
- **缓解**：若 PM 要求保持，按 §5.6 的 P2 增强把状态存 `SharedPreferences("ui_state")`。本次不做。

### R9 · 单文件重排的文本编辑风险

- **现象**：剪切 128 行（L432–559）时缩进错位、漏掉闭合标签、或误删相邻的 `</LinearLayout>`。
- **根因**：1235 行 XML 手工搬移，且原文件缩进不统一（L385 起是 18 空格，L433 起是 20 空格）。
- **缓解**：
  1. 搬移前先 `cp activity_fake_gps.xml /tmp/activity_fake_gps.xml.bak`；
  2. **先删后加**改为**先加后删**：先在目标位置粘贴完整卡片，确认 `assembleDebug` 通过，再删除源位置；
  3. 用 Android Studio 的 `Code → Reformat Code` 统一缩进，再对比 `git diff --stat` 确认只动了预期行数；
  4. T05 的 id 对账脚本是最后一道闸门 —— 任何漏搬/重搬都会体现为 id 数 ≠ 72。

---

## 10. 共享知识（交给工程师）

```
1. id 是不可变契约
   - 65 个既有 id 名一个都不能改、不能删
   - 全部 findViewById 都是 Activity 级扁平查找，不存在嵌套查找
   - 因此父容器可以自由迁移，id 名不变即安全

2. 唯一权威的页面可见性入口是 selectTab(int)
   - 不要在别处 setVisibility 任何一个 page_* 或 layout_action_bar
   - updateButtons() 只管 4 个按钮的 enabled/visibility，不碰容器

3. selectTab 槽位约定（写死在代码里，无枚举）
   0 → page_run      1 → page_params
   2 → page_route    3 → page_more
   4 处既有 selectTab(0) 调用点：L374 / L377 / L1046 / L1098

4. 按钮状态机由 TrackCore 驱动
   idle    → btn_start 可见（hasPath 才 enabled）
   running → btn_pause + btn_stop 可见
   paused  → btn_resume + btn_stop 可见
   调用时机：initAll 尾部、onResume、TrackCore.Listener 回调

5. 9001 / 9002 返回契约不变
   9001 → Intent extra "route_name"  → loadDrawnByName()
   9002 → Intent extra "kml_path" + "route_name" → loadFromStream()

6. 折叠区默认全收起
   tv_rules 保留完整 rule_body，摘要放 tv_rule_summary
   layout_adv_body 默认 gone；4 个参数控件改回正常尺寸

7. 底部 tab bar 高度 64dp，任何情况下不动
   操作栏贴的是 content FrameLayout 的底边，与 tab bar 无重叠

8. 资源命名
   新增字符串统一放 strings.xml 对应注释块下
   tab 图标规格：24dp vector，viewport 24×24，fillColor="#000000"，靠 tint 上色
```

---

## 11. 任务依赖图

```mermaid
graph TD
    T01["T01 资源与图标准备<br/>strings.xml + ic_tab_route.xml<br/>P0"]
    T02["T02 布局骨架重排<br/>activity_fake_gps.xml<br/>P0"]
    T03["T03 4 槽位导航 + tab 高亮<br/>MainActivity.java<br/>P0"]
    T04["T04 折叠交互 + 操作栏状态机<br/>MainActivity.java<br/>P1"]
    T05["T05 编译 + id 完整性 + 回归<br/>只读校验<br/>P0"]

    T01 --> T02
    T02 --> T03
    T03 --> T04
    T03 --> T05
    T04 --> T05

    style T01 fill:#E8F5E9,stroke:#2E7D32
    style T02 fill:#FFF3E0,stroke:#E65100
    style T03 fill:#E3F2FD,stroke:#1565C0
    style T04 fill:#F3E5F5,stroke:#6A1B9A
    style T05 fill:#FFEBEE,stroke:#C62828
```

**关键路径**：T01 → T02 → T03 → T04 → T05（串行 5 步，无并行空间）。
T02 与 T03 严格串行：XML 里没有的 id，Java 里 `findViewById` 返回 null 会直接 NPE，无法先写代码后补布局。

---

## 12. 不确定项与假设

| # | 项 | 假设 / 处理 |
|---|---|---|
| 1 | 规则摘要的具体文案 | PRD 未给。假设取 `配速不快于 11'00" · 单次≥1.5km · 步幅 0.7~1.3m`，从 `rule_body` 提炼三条最关键约束。若 PM 有定稿文案，直接替换 `rule_summary` 字符串即可，不影响结构 |
| 2 | 高级设置 4 个参数的中文标签 | 原布局无标签（隐藏控件）。按语义假设：`循环次数`(repetitions) / `间隔(秒)`(interval) / `海拔(米)`(altitude) / `定位精度(米)`(acceleration)。**需工程师对照 `Params.java` 的字段注释最终确认**，若语义有出入只改字符串 |
| 3 | 路线页是否需要「当前已加载路线」的显式提示 | PRD 未提。`kml_info` 已承担该职责（路径点数 + 总距离），故不新增控件 |
| 4 | 操作栏背景色 | 假设用 `@color/bg_page`（与页面同色）保证视觉连续，靠 `elevation=8dp` 区分层次。若需卡片感可改 `@color/card_bg`，不影响结构 |
| 5 | 新增 `layout_action_bar` id | **偏离 PRD 的 6 个新 id，实为 7 个**。理由见 §4.2 与 §3.2 的警示框。若主理人坚持不加，则退回方案 C（`page_run` 改 LinearLayout 包裹），但需接受 `page_run` View 类型变更 |
| 6 | `ic_tab_route` 图标具体形状 | 无设计稿。假设画一条 S 形折线 + 两个端点圆点，24×24 viewport。工程师可自行微调 `pathData` |
| 7 | 历史「折叠 2 条」是否需要"查看全部"入口 | PRD 未提，本次不做。若需要，后续在历史卡标题行加 `btn_history_all` 跳转新页面 |
| 8 | 是否保留 `help_text` 字符串 | `fillHelp()` 用的是硬编码文本，`help_text` 已过时且未被引用。本次**不动**（避免扩大改动面），仅记录为技术债 |
