# 测试矩阵

记录方式：每个场景在模拟器上跑，结果来自 `files/logs/decisions.csv` 与 logcat。
`decisions.csv` 由服务每次点击后写入，字段：`ts, rule_id, source, outcome, cx, cy`。

环境：Android 模拟器 API 33（1080×1920），Android Studio Gradle Plugin 8.7.3，
模型 `deepseek-flash`（经自建 FastAPI 网关）。

---

## 规则路径

| # | 场景 | 期望 | 实测 | 证据 |
|---|---|---|---|---|
| 1 | 开屏倒计时 | 文本规则命中 → 播报 → 双击 → 关闭 → `CLOSED` | ✅ 通过 | `lt:kw:...:跳过, rule, CLOSED`；`AdHost: action=splash-skip` |
| 2 | 普通居中弹窗 | 弹窗规则命中 → 关闭 → `CLOSED`（Activity 不变） | ✅ 通过 | `lt:popup:...:限时活动->关闭, rule, CLOSED`；`AdHost: action=popup-center-close` |
| 5 | 广告外关闭 | 触发文字在横幅内、目标在横幅外，仍能命中 | ✅ 通过（探测脚本 + 规则） | 视觉探测：`chosen: 关闭广告`，bounds `[0,0.94,1,1]` |

## 视觉兜底路径

| # | 场景 | 期望 | 实测 | 证据 |
|---|---|---|---|---|
| 3 | 异形 ×（图片 ×，无文字） | 过时规则点错 → `STILL_THERE` → 视觉重定位 → `CLOSED` | ✅ 通过 | `...会员日->立即开通, rule, STILL_THERE` → `..., vision, CLOSED, cx=0.17` |
| 4 | 双 × 迷惑 | 规则点到假 ×（只弹 Toast）→ 未关闭 → 视觉避开诱饵 → `CLOSED` | ✅ 通过 | `...恭喜获得抽奖机会->×, rule, STILL_THERE, cx=0.80` → `..., vision, CLOSED, cx=0.17`；`AdHost: decoy-x-tapped` 后 `double-x-real-close` |
| 6 | Canvas 自绘（零节点） | 候选列表为空 → 九宫格方位 → 落点命中 | ✅ 通过（探测脚本） | `{"ok":true,"kind":"close","anchor":"2,0","confidence":0.92}`，bounds `[0.667,0,1,0.333]` |

## 关键指标

| 指标 | 数值 | 来源 |
|---|---|---|
| 规则命中到面板出现 | 约 1.5–4 秒 | logcat 时间戳 |
| 模型调用耗时（含上传） | 1.4–2.9 秒 | `/analyze` 的 `elapsed_ms` |
| 单测用例 | 26 个，全通过 | `testDebugUnitTest` |
| 模型误选诱饵 → 加提示词后 | 由 1/1 次误选变为 0/1 | 场景 4 前后对比 |

## 复现方法

```bash
# 规则路径
adb shell am start -n com.a11yskip.demo/.AdHostActivity --ei scene 10
# 视觉兜底
adb shell am start -n com.a11yskip.demo/.AdHostActivity --ei scene 40
# 看结果
adb shell run-as com.a11yskip.app cat files/logs/decisions.csv
```

场景号：10 开屏、20 居中弹窗、30 异形×、40 双×、50 广告外关闭、60 Canvas。

---

## 真机实测：一加 13（PJZ110 / Android 17 / 1440×3168 / density 640）

模拟器上全过的场景，换到真机后暴露了四类问题。这一节记录的是**问题、证据与修法**，
不是"全部通过"的漂亮表格——它们才是这轮真正的产出。

### 已复现的问题

| # | 现象 | 证据 | 修法 |
|---|---|---|---|
| 1 | 点击落在状态栏，应用收不到 | 同一屏 `input tap 1296 158` 无反应，`1310 200` 触发 `canvas-close` | 落点上边界 `0.02` → `0.075`（状态栏约占屏高 5%） |
| 2 | 开屏广告"没触发" | `nodes=199` 是主页；广告只存在 3–5 秒 | 新页面首个事件绕过节流；监控窗口 6s → 15s |
| 3 | 模型在主页硬给方位，点到底部标签 | `vision,vision,STILL_THERE,0.1,0.95` + 上传图为网盘主页 | 页面文字 > 40 条且无「跳过/关闭」字样时**不采信** |
| 4 | 节点点击打在广告容器上 | 落点正确但判定 `STILL_THERE` | 节点点击后若未关闭，**补一次注入触摸** |
| 5 | 模型返回空内容 | `analyze rejected: empty_content` | 服务端重试一次 |

### 已跑通的链路

| 时间 | 应用 | 落点 | 结果 |
|---|---|---|---|
| 16:56:10 | 百度网盘 | `0.88, 0.08` | `vision, CLOSED` |
| 17:00:36 | 百度网盘 | `0.90, 0.05` | `vision, CLOSED`（触摸兜底生效） |
| 17:15:40 | 测试宿主 场景 6 | `0.90, 0.05` | `canvas-close` + `CLOSED` |

### 平台限制（写进材料，不回避）

- **按键过滤被独占**：关掉 TalkBack 时 `onKeyEvent` 收到 4 条事件；开着时一条都收不到。
  同一时刻只有一个无障碍服务能持有 `flagRequestFilterKeyEvents`。
- **注入触摸被读屏吞掉**：自绘页面（节点数 < 30、整屏无文字图层）只能靠 `dispatchGesture`，
  TalkBack 开启时该手势不生效 → 这类页面在读屏下无法代点。
- **模拟器的 TalkBack 双击不可靠**，读屏交互必须在真机验证。
- **社区规则以弹窗为主**：导入的 328 个应用规则里，开屏「跳过」基本没有覆盖，
  因为那类按钮多画在图里、没有节点，社区规则也无从编写。

### 规则包导入

社区规则包（`AllRules.json`，328 个应用）以包名的 Java `hashCode` 为键。
应用在启动时枚举已安装包名、计算 hash、只取属于自己的那一条，
因此**装了哪个应用就自动用哪个应用的规则**，无需人工挑文件。
删除单包文件后规则数不变（9 条），证明走的是整包解析路径。

