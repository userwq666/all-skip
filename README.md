# 无障碍跳过助手 · 视障用户的广告页解说与跳过，v0.1.0

> 汇丰科技助残人才发展项目 · IT 技能黑客松 · 选题 4「日常无障碍小工具」。
> 本仓库交付：Android 原生应用 + 广告测试宿主 + Python 识别服务 + 测试材料 + GitHub Actions 构建配置。

一句话：**广告页上的「跳过」读屏念不出来；助手先告诉你关闭键在屏幕哪个位置，你按一下音量上键，它替你点掉，关完还停在原页面。**

---

## 1. 现在是什么状态

这是**可运行的初版产品（v0.1.0）**，不是只有界面稿：两个 APK 能装、能开无障碍、能在 7 个广告场景里走完「发现 → 确认 → 点击 → 校验」的闭环。

- ✅ **已真实跑通**
  - 本机 JDK 21 + Android SDK 35 执行 `gradlew :app:assembleDebug :demo:assembleDebug`，BUILD SUCCESSFUL（66 tasks，约 40 秒）。构建出的主程序 APK 与提交包 `无障碍跳过助手.apk` 的 SHA256 完全相同：`3E69B2A839655A8ED1BC806FAB35EFFD733DC5EFC390D29C5E5041B70033CBE2`（10,503,665 字节）。
  - Android 模拟器 API 33（1080×1920）安装两个 APK，开启无障碍并勾选测试宿主后，跑通场景 1/2 的规则路径；场景 5 用探测脚本 + 规则验证「触发文字在横幅内、关闭键在横幅外」；场景 3/4 走完「规则点错 → `STILL_THERE` → 视觉兜底 → `CLOSED`」；场景 6 走完零节点页面的九宫格兜底。
  - 真机一加 13（PJZ110 / Android 17 / 1440×3168）在百度网盘开屏广告上两次实测 `vision, CLOSED`（16:56:10、17:00:36）。
  - 识别服务 `server/main.py` 本机启动，`GET /health` 实际返回 `{"ok":true,"model":"","configured":false,"min_confidence":0.75}`（未配模型 key 的状态）。
  - 已组织 1 名体验者**佩戴眼罩**模拟全盲，完成「听播报 → 不看屏确认 → 关闭后停留原页面」的核心闭环。
- ✅ **已实测通过**
  - JVM 单元测试 **26 个用例，0 失败、0 错误、0 跳过（2 个测试类）**；`gradlew :app:testDebugUnitTest` BUILD SUCCESSFUL。
  - `gradlew :app:assembleDebug :demo:assembleDebug` BUILD SUCCESSFUL。
- ⏳ **尚未完成**（以下这些，不会写成已完成）
  - **真实视障用户测试**：目前只有 1 名非视障体验者戴眼罩，无法还原长期读屏使用习惯；`docs/目标使用者测试.md` 的「观察到的结果」「由此产生的修改」两节仍待补原始记录。
  - **场景 7 未进入测试矩阵**：代码已实现「旧坐标点到 CTA」，但没有像场景 1–6 那样的完整实测记录；场景 5/6 的验证来自探测脚本，不是整机自动回归。
  - **平台限制未解**：读屏开启时音量键收不到；自绘 / 视频类广告在读屏下无法代点（见第 8 章）。
  - **识别服务没有公网部署**：只能本机自部署；服务端也没有 pytest。
  - **未签名**：交付的是 debug APK；没有做应用商店上架材料。

---

## 2. 功能对照表

| 赛题要求（选题 4） | 本产品中的实现 | 状态 |
|---|---|---|
| 做一个日常生活里的无障碍小工具 | 无障碍服务只监听用户勾选的应用；广告出现时 TTS 播报，并弹出**可被读屏聚焦**的确认面板，写明关闭键方位 | ✅ |
| 真实可用，不是界面稿 | 规则引擎（兼容李跳跳格式）→ 点击 → 三态校验；规则失败才调用视觉模型；真机百度网盘实测关闭成功 | ✅ |
| 至少 1 名目标使用者体验核心功能 | 1 名体验者戴眼罩完成核心闭环；**不是真实视障用户**，结论适用范围要打折 | ◐ |
| 可复现演示 | `:demo` 广告测试宿主内置 7 个场景；每次点击写入 `decisions.csv`；`docs/test-matrix.md` 记录证据 | ✅ |
| 失败可解释、可降级 | 服务不可用时退化为纯规则模式；未关闭时明确播报「没能关闭，建议返回上一页」，不假装成功 | ✅ |
| 合规与隐私 | 截图只在用户开启开关且规则失败时上传到**用户自建**服务；上传内容不含账号、输入框内容与剪贴板 | ✅ |
| 已部署 / 可在线体验 | 仅本地自部署，无公网演示地址 | ⏳ |
| 正式分发 | debug APK 未签名；`QUERY_ALL_PACKAGES` 上架需向商店申报用途 | ⏳ |

状态符号：✅ 已实现且实测通过；◐ 部分实现（缺什么已注明）；⏳ 未实现。

---

## 3. 如何运行

### 3.1 识别服务（可选；视觉兜底需要）

**一键（Windows）**

```powershell
scripts\run-server.ps1
```

**一键（macOS / Linux）**

```bash
./scripts/run-server.sh
```

首次运行会自动创建 `server/.venv` 并安装依赖；如果还没有 `server/.env`，脚本会从 `.env.example` 复制一份后退出，填好模型配置再运行一次即可。

**手动**

```bash
cd server
python -m venv .venv
# Windows
.venv\Scripts\pip install -r requirements.txt
# macOS / Linux
source .venv/bin/activate && pip install -r requirements.txt

cp .env.example .env        # Windows: copy .env.example .env
# 填 MODEL_BASE_URL / MODEL_NAME / MODEL_KEY
python main.py
# 等价于：uvicorn main:app --host 0.0.0.0 --port 8000
```

- Python 3.10+（开发与实测用 3.14.4，CI 用 3.12）。
- 健康检查：`http://127.0.0.1:8000/health`
- 接口文档：`http://127.0.0.1:8000/docs`
- **演示账号：无**。项目没有账号体系，不需要注册、登录或验证码。
- **不填模型 key 也能启动**：`/health` 会返回 `configured:false`，规则路径照常工作，只是视觉兜底不可用。

### 3.2 Android 客户端

**前置**：JDK 21、Android SDK 35、adb；手机或模拟器需 Android 11（API 30）及以上。

**一键构建（Windows）**

```powershell
scripts\build-apk.ps1
```

脚本会按 `ANDROID_HOME` → `ANDROID_SDK_ROOT` → `%LOCALAPPDATA%\Android\Sdk` 的顺序找 SDK。

**手动构建**

```bash
# Windows
gradlew.bat :app:assembleDebug :demo:assembleDebug
# macOS / Linux
./gradlew :app:assembleDebug :demo:assembleDebug
```

**安装**

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r demo/build/outputs/apk/debug/demo-debug.apk
```

也可以直接从 [Releases](https://github.com/userwq666/all-skip/releases) 下载这两个 APK 和演示视频。

**按这个顺序操作**（顺序错了会以为「助手没反应」）：

1. 先启动识别服务（要用视觉兜底时），再打开主应用；否则主界面的「服务状态」会显示不可用，但规则路径仍然可用。
2. 主应用 →「打开系统无障碍设置」→ 开启「无障碍跳过助手」。
3. 主应用 → 授予「显示在其他应用上层」（读屏才能聚焦确认面板）。
4. 主应用 →「选择应用」→ 勾选「广告测试宿主」。
5. 回到桌面打开「广告测试宿主」，选任意场景。

**地址怎么填**：

| 场景 | 识别服务地址 |
|---|---|
| Android 模拟器 | `http://10.0.2.2:8000`（`10.0.2.2` 是模拟器里的宿主机） |
| 真机 + 同一 Wi-Fi | `http://电脑局域网IP:8000` |
| 真机 + USB | 先 `adb reverse tcp:8000 tcp:8000`，再填 `http://127.0.0.1:8000` |

> 两个最常见的坑：服务必须用 `--host 0.0.0.0` 启动，否则模拟器连不进来；应用范围不勾选任何应用时，助手不会在任何界面出现——这是有意的默认值。

### 3.3 现场演示（交互仿真，不是真机录屏）

如果现场不方便装 APK 或开模拟器，仓库里有一份**单文件、离线可双击**的网页演示，按真机的 7 个场景复刻「发现 → 确认 → 点击 → 校验」，规则失败才走视觉兜底：

- 仓库内：`docs/demo/index.html`
- 在线：<https://userwq666.github.io/all-skip/demo/>
- 提交包：`交互演示.html`（与仓库同源）

操作：`↑` / `Enter` = 音量上键，`Esc` = 忽略，`1`–`7` 切场景，`R` 重置；也可以点「自动演示」，约 50 秒走完 7 场。右侧会同步显示链路状态与 `decisions.csv`。建议用 Chrome / Edge 打开，按 `F11` 全屏；语音走浏览器自带 TTS，没有中文音色时字幕仍完整显示。

> 这是**交互仿真**，用于讲清流程，不是真机录屏；真机录屏、APK 与源码在 [Releases](https://github.com/userwq666/all-skip/releases)。

---

## 4. 已验证的完整链路

验证环境：Android 模拟器 API 33（1080×1920）+ 一加 13（PJZ110 / Android 17 / 1440×3168）；识别服务 Python 3.14.4 + FastAPI 0.162.0；模型 `deepseek-flash`（经自建 FastAPI 网关）。

1. **场景 1·开屏倒计时**：打开测试宿主 → 助手播报「发现广告，按音量加键尝试跳过」→ 底部出现确认面板 → 按音量上键 → 广告消失、仍停留在测试宿主 → `decisions.csv` 写入 `lt:kw:...:跳过, rule, CLOSED`，宿主 logcat 出现 `action=splash-skip`。规则命中到面板出现约 1.5–4 秒。
2. **场景 2·居中弹窗**：规则命中「限时活动 → 关闭」→ 点击后弹窗消失、Activity 不变 → `lt:popup:...:限时活动->关闭, rule, CLOSED`，`action=popup-center-close`。
3. **场景 3·异形 ×**：内置的是**故意过时**的规则，点到「立即开通」→ 页面没变 → 判定 `...会员日->立即开通, rule, STILL_THERE` → 上传截图与候选控件 → 模型返回候选编号 → 本地换算落点 `cx=0.17` → `..., vision, CLOSED`。
4. **场景 4·双 × 迷惑**：规则点到假 ×，只弹 Toast → `...恭喜获得抽奖机会->×, rule, STILL_THERE, cx=0.80` → 视觉兜底避开诱饵，选中真 × `cx=0.17` → `vision, CLOSED`；宿主先记 `action=decoy-x-tapped`，再记 `action=double-x-real-close`。
5. **场景 5·广告外关闭**：触发文字在横幅内、关闭键「关闭广告」在横幅外 → 探测脚本确认选中该节点、bounds `[0,0.94,1,1]` → 规则按此坐标点击 → `CLOSED`（记录标注为「探测脚本 + 规则」验证，不是整机回归）。
6. **场景 6·Canvas 自绘**：整屏零可读节点 → 候选列表为空 → 模型返回九宫格方位 `{"ok":true,"kind":"close","anchor":"2,0","confidence":0.92}` → 本地换算 bounds `[0.667,0,1,0.333]` → 注入触摸 → `action=canvas-close`。
7. **真机·百度网盘开屏广告**：16:56:10 落点 `0.88,0.08` → `vision, CLOSED`；17:00:36 落点 `0.90,0.05` → `vision, CLOSED`（节点点击未关闭后补了一次注入触摸）。
8. **时延**：模型调用含截图上传约 1.4–2.9 秒；规则路径从命中到面板约 1.5–4 秒。
9. **服务健康检查**：`GET /health` 返回 `{"ok":true,"model":"","configured":false,"min_confidence":0.75}`（未配 key）。

截图与证据（相对路径）：

- 开屏广告与确认面板：`docs/shots/splash.png`、`docs/shots/confirm_dialog.png`
- 成功后提示：`docs/shots/success_flash.png`、`docs/shots/after_close.png`
- 居中弹窗：`docs/shots/popup_center.png`
- 异形 × / 双 ×：`docs/shots/weird_x.png`、`docs/shots/double_x.png`
- 广告外关闭：`docs/shots/outside_close.png`
- Canvas 自绘：`docs/shots/canvas.png`
- 应用选择：`docs/shots/pick_apps.png`、`docs/shots/pick_apps_all.png`、`docs/shots/demo_picker.png`
- 读屏焦点落在面板：`docs/shots/panel_focus.png`
- 手动启动与回归：`docs/shots/manual_start.png`、`docs/shots/regression_splash.png`

完整证据表见 `docs/test-matrix.md`。

---

## 5. 架构

```text
┌──────────────────────────────────────────────┐
│ :app  Android 11+ / Kotlin / View            │
│ AccessibilityService                         │
│  ├─ 规则引擎（李跳跳格式，本地、离线）        │
│  ├─ 快照 + 候选控件生成                       │
│  ├─ 浮层确认面板 + TTS + 音量键               │
│  ├─ 点击 + 三态校验（CLOSED/NAVIGATED/STILL_THERE）│
│  └─ decisions.csv                            │
└───────────────────┬──────────────────────────┘
                    │ 仅规则失败、用户允许时：截图 + 候选清单
                    ▼
┌──────────────────────────────────────────────┐      ┌─────────────────────────┐
│ server/  FastAPI  /health  /analyze          │─────▶│ OpenAI 兼容的视觉模型    │
│ 只返回候选编号或九宫格方位，不返回绝对坐标     │      │ 由用户自选               │
└──────────────────────────────────────────────┘      └─────────────────────────┘
┌──────────────────────────────────────────────┐
│ :demo  广告测试宿主（7 个场景，自建素材）      │
└──────────────────────────────────────────────┘
```

三条设计硬约束：

- **规则是主路径**：本地、离线、毫秒级；模型只在规则失败时出现。
- **服务是弱依赖**：连不上就退化为纯规则模式，主流程不受影响。
- **模型不给坐标**：只从候选控件里选编号，或指出九宫格的哪一格；坐标换算、点击、校验全部在本地完成。视觉模型猜绝对坐标的误差可达屏宽 15%，对视障用户来说就是点到「立即下载」。

入口文件：

- 无障碍服务：`app/src/main/java/com/a11yskip/app/SkipService.kt`
- 主界面：`app/src/main/java/com/a11yskip/app/MainActivity.kt`
- 规则引擎：`app/src/main/java/com/a11yskip/app/core/RuleEngine.kt`
- 确认浮层：`app/src/main/java/com/a11yskip/app/service/OverlayController.kt`
- 识别服务：`server/main.py`
- 测试宿主：`demo/src/main/java/com/a11yskip/demo/AdHostActivity.kt`

---

## 6. 测试与工程

```bash
# Android：纯 JVM 单测，不需要模拟器
./gradlew :app:testDebugUnitTest

# Android：构建两个 debug APK
./gradlew :app:assembleDebug :demo:assembleDebug

# 服务端：语法检查（CI 同款）
python -c "import ast, pathlib; [ast.parse(p.read_text(encoding='utf-8')) for p in pathlib.Path('server').glob('*.py')]"
```

当前结果（本机，2026-11-30）：

- Android 单测：**26 个用例全部通过，0 失败、0 错误、0 跳过，2 个测试类**。
- Android 构建：**BUILD SUCCESSFUL，66 tasks，约 40 秒**。
- 主程序 APK：10,503,665 字节，SHA256 `3E69B2A8…3CBE2`。
- 服务端：`/health` 实测返回 `ok:true`；**没有 pytest**，`/analyze` 的验证来自真实调用与 `docs/test-matrix.md` 记录。
- CI：`.github/workflows/android.yml` 已实际跑过：build job（JDK 21）通过 `testDebugUnitTest` 与 `assembleDebug` 并上传 APK，server job 的依赖安装与 AST 解析也通过（run [`46423765949`](https://github.com/userwq666/all-skip/actions/runs/46423765949)）。

---

## 7. 目录结构

```text
a11y-skip/
├── app/                                  # 主应用（Android，Kotlin/View）
│   ├── src/main/java/com/a11yskip/app/
│   │   ├── core/                         # 纯 Kotlin：规则模型、匹配、李跳跳解析、整包索引
│   │   ├── service/                      # 快照、浮层、TTS、点击、校验、视觉客户端、设置
│   │   ├── SkipService.kt                # 无障碍服务入口
│   │   └── MainActivity.kt               # 控制面板
│   ├── src/main/assets/rules/            # 随包发布的演示规则（按包名一个 JSON）
│   └── src/test/                         # 26 个 JVM 单测
├── demo/                                 # 广告测试宿主：7 个可复现场景，自建素材
├── server/                               # FastAPI 识别服务：/health、/analyze
│   ├── main.py                           # 服务入口 + 模型调用 + 结果清洗
│   ├── prompt.py                         # 系统提示词与用户消息构造
│   ├── requirements.txt
│   └── .env.example                      # 模型地址/名称/密钥示例（不含真实密钥）
├── scripts/                              # 构建与服务启动脚本、视觉链路探针
│   ├── build-apk.ps1
│   ├── run-server.ps1
│   ├── run-server.sh
│   └── probe_analyze.py
├── docs/                                 # 测试矩阵、使用说明、目标使用者记录、路演材料、截图
│   ├── test-matrix.md
│   ├── 使用说明.md
│   ├── 目标使用者测试.md
│   ├── 反馈与修改.md
│   ├── 路演_5页.pptx
│   ├── shots/                            # 实测截图与 scene XML
│   └── demo/index.html                   # 单文件离线交互演示（GitHub Pages 入口）
├── .github/workflows/android.yml         # CI：单测 + 构建 + 上传 APK
├── gradle/wrapper/                       # Gradle 8.13 wrapper
├── LICENSE                               # MIT
└── README.md
```

运行期产物不进仓库：`app/build/`、`demo/build/`、`.gradle/`、`.kotlin/`、`server/.venv/`、`server/.env`、`probe_*/`，以及手机上的 `files/logs/decisions.csv`。

---

## 8. 已知限制

1. **没有真实视障用户走查**：目前是 1 名非视障体验者戴眼罩模拟全盲完成闭环；影响是结论无法覆盖长期读屏用户的熟练度与语音节奏偏好，正式提交前应再联系 2–3 名视障用户按同一闭环重测，重点测 TalkBack 开启时的确认路径。
2. **音量键会被读屏独占**：同一时刻只有一个无障碍服务能持有按键过滤；TalkBack 开启时本助手收不到音量键。影响是「最快确认通道」在读屏用户那里不可用；补法是改用面板按钮 + 无障碍自定义操作，或引导用户在系统里调整按键过滤。
3. **自绘 / 视频类广告代点不了**：整屏无节点时只能注入触摸，而读屏会吞掉注入的手势；视频贴片截图还可能黑屏。影响是这类页面只能播报位置、由用户自己点；补法需要 MediaProjection、端侧视觉或与厂商合作，短期不承诺。
4. **识别服务需要自己部署**：没有公网地址，现场演示必须本机起服务；模型 key 也不随仓库分发。影响是「换台机器就要重新配」；补法是容器化 + 托管 + 鉴权/限流，并提供只读演示实例。
5. **Debug APK 未签名**：当前产物只能侧载，不能直接上架；正式分发前需生成 release keystore、配置签名并以 release 变体构建。
6. **`QUERY_ALL_PACKAGES` 有商店审核风险**：用途是「选择应用」里列出全部已安装应用；上架 Google Play 需按此用途申报，否则应改为从桌面快捷方式/分享入口导入目标应用。
7. **规则覆盖以弹窗为主**：社区规则包里 328 个应用大多只覆盖弹窗；开屏「跳过」常被画进图片、没有节点，规则无从编写。影响是开屏场景更依赖视觉兜底；补法是持续收集场景并贡献规则，同时保留兜底。
8. **模拟器的 TalkBack 不可靠**：模拟器上双击激活经常失效；影响是读屏相关结论不能只看模拟器；补法是维护真机测试矩阵。
9. **测试覆盖不完整**：场景 5/6 只到探测脚本，场景 7 未进矩阵，服务端没有 pytest；影响是回归依赖人工；补法是补整机脚本并接入 CI。
10. **模型效果取决于所选模型**：本项目用 `deepseek-flash` 实测，换模型要重新调置信度阈值；低于 `MIN_CONFIDENCE`（默认 0.75）一律拒绝，宁可说「没找到」。
11. **没有崩溃上报与灰度**：个人项目 3 天工期，未接崩溃收集；影响是线上问题只能靠用户描述；补法是接入崩溃上报与决策日志导出。
12. **未做云端部署**：识别服务只在本地跑，未使用 AWS 等云资源；代码已把地址、密钥做成环境变量，换部署环境不需要改代码。

---

## 9. 下一步

1. 联系 2–3 名真实视障用户重测，优先验证 TalkBack 开启时「面板按钮 + 自定义操作」能否替代音量键。
2. 把确认通道从「音量键优先」改为「面板按钮 / 无障碍自定义操作优先」，音量键作为关闭读屏时的快捷方式。
3. 服务端补 pytest、容器镜像、鉴权与限流，提供一个可访问的演示实例（只读、限流、可随时关闭）。
4. 把场景 5/6/7 补成整机回归脚本，接入 CI（模拟器或真机农场）。
5. 完成 release 签名、隐私政策与 `QUERY_ALL_PACKAGES` 申报，再考虑上架。
6. 评估端侧小模型 / 本地 OCR，减少截图外传，让「不联网也能兜底」覆盖更多广告形态。

---

## 10. 结尾声明

> 本作品为参赛原型，由作者个人完成。代码、文案与测试由作者编写；使用公开规范与开源框架（AndroidX、Kotlin、FastAPI、uvicorn、httpx 等），未复制其他队伍代码。
> 第三方规则数据导入自社区公开规则包 `Snoopy1866/LiTiaotiao-Custom-Rules`，仅作演示数据，许可状态以原仓库为准；本项目未内置、未分发任何应用的自动化代码，助手只替用户执行「点击关闭键」这一动作。
> 本项目不构成法律意见或无障碍合规认证；正式上架前需完成签名、权限申报与真实用户测试。

---

## 附录 A · 规则格式（兼容李跳跳）

按包名一个 JSON 文件，放在 `app/src/main/assets/rules/<包名>.json`：

```json
{
  "keywords": ["跳过"],
  "popup_rules": [
    { "id": "限时活动", "action": "关闭" }
  ]
}
```

- `keywords`：没有触发条件，直接在页面里找目标（开屏广告常用）。
- `popup_rules`：`id` 是**检测文字**，`action` 是**要点的东西**（文字 / 控件 id / `bounds` / `GLOBAL_ACTION_BACK`）。
- 文本修饰符：`+` 前缀匹配、`-` 后缀匹配、`=` 完全相等、无前缀模糊匹配；`&` 表示「且」。
- `action` 写成 `900,160,1170,250` 这样的四个数字时按像素坐标处理，导入时按 1080×2340 归一化。
- `times: 0` 是联合规则的观察态，不导入。
- 社区规则包不是合法 JSON（一条一行、行尾逗号），导入器按平衡括号切块解析。

## 附录 B · 校验语义：怎么判断「跳过了」

点击之后必须验证，否则「点到了」和「点对了」分不清：

| 结果 | 含义 | 后续动作 |
|---|---|---|
| `CLOSED` | 广告消失，仍在原页面 | 播报「已跳过」+ 绿色提示条 |
| `NAVIGATED` | 跳到别的页面（点错了） | 播报「可能点到了广告」+ 自动返回 |
| `STILL_THERE` | 什么都没变 | 进入视觉兜底 |

开屏和弹窗的成功判据不同：开屏关闭后回到的是**别的包名**（宿主 App），而弹窗关闭后 Activity 不变，只能靠「触发文字消失」判断。

## 附录 C · 确认面板为什么是浮层而不是 Activity

**硬性约束**：广告关闭后必须停在原页面。用户看不见屏幕，被丢到别处等于任务失败。

**平台限制**：`TYPE_ACCESSIBILITY_OVERLAY` 窗口在系统里永远是 `focused=false, active=false`（`dumpsys accessibility` 可直接看到），读屏不会把焦点移进去。

| 方案 | 读屏焦点 | 关闭后是否留在原页 |
|---|---|---|
| 无障碍浮层窗口 | 进不去 | **留在原页**（实测） |
| 透明 Activity | 可以聚焦 | **会被换走**：Activity 在独立任务里，关闭后落到任务栈下面那个应用 |

Activity 方案试过用 `getLaunchIntentForPackage` 补救，结果把应用的**启动页**推上来，比原来更糟；按 task id 恢复需要的 `AccessibilityWindowInfo.getTaskId()` 是隐藏 API，不可用。

结论：优先保证「留在原页」，确认面板用浮层；提示同时用语音给出（读屏开启时交由读屏朗读，避免两路语音互相覆盖），用户按住「试试这里」双击即可，不需要先找到它。

## 附录 D · 启动期策略：什么时候不问你

开屏广告的窗口只有 3–5 秒，全流程确认会让它自己消失，所以这里单独定了一条策略：

```text
应用切到前台后的 0 – 1.2 秒     不动手（那是 Logo 动画）
                  1.2 – 15 秒   定位明确就直接点，只播报结果
                  超过 15 秒     恢复正常策略：一律先问
```

「定位明确」要同时满足：页面像广告（有「跳过/关闭」字样，或整屏无文字图层）、节点数少于 60、模型置信度不低于 0.4。四条缺一不可——否则一个菜单页、一个列表页也会被当成广告，那比慢更糟。

关键常量在 `SkipService.kt`：`FRESH_LAUNCH_MS = 15_000`、`ANIMATION_GRACE_MS = 1_200`、`AUTO_TAP_CONFIDENCE = 0.4`、`SAFE_MIN_Y = 0.075`。

## 附录 E · 权限

| 权限 | 用途 | 说明 |
|---|---|---|
| `BIND_ACCESSIBILITY_SERVICE` | 读取页面结构、执行点击 | 用户必须在系统设置里手动开启 |
| `SYSTEM_ALERT_WINDOW` | 弹出可被读屏聚焦的确认面板 | 未授权时仍可用，但读屏无法聚焦面板按钮 |
| `INTERNET` | 调用用户自建的识别服务 | 关闭云识别后不产生任何请求 |
| `QUERY_ALL_PACKAGES` | 在「选择应用」里列出全部已安装应用 | 仅有启动图标的应用不够；Google Play 需按用途申报 |

应用范围默认只勾选随包发布的测试宿主，其余全部关闭；不选任何应用时，助手不会在任何界面出现。

## 附录 F · 许可与第三方

- 本项目代码以 **MIT License** 发布，见 `LICENSE`。
- 规则格式兼容李跳跳，解析器为本项目自行实现，未使用第三方代码。
- 规则数据来自社区公开规则包 `Snoopy1866/LiTiaotiao-Custom-Rules`，仅作演示，许可状态以原仓库为准。
- 依赖：AndroidX、Kotlin、Gradle、FastAPI、uvicorn、httpx，各自遵循其开源许可。
