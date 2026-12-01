# 现场采集页：UI / 按钮 / 调用 / 逻辑参考

> 适用版本：`0.9.91-M2`（2026-11）
> 本文只描述「采集」Tab，不替代 README / PROGRESS；本次也不修改那两份文件。
> 阅读顺序建议：§2 文件地图 → §4 状态机 → §5 按钮表 → §7 采集流程 → §12 扩展指南。

---

## 1. 页面定位

`FieldScreen` 是 **M2 现场采集工作台**：相机预览、找星/找日月、参数预设、预检、GNSS 真值、标定、打包 ZIP。
它不负责结果解算；解算在「结果」Tab（`ResultsScreen` / `SessionJointAnalyzer`）。

数据最终落到：

```text
<externalFilesDir>/sessions/<kind>-cam<id>-session-<yyyyMMdd-HHmmss>.zip
```

`kind` 为 `sun-/moon-/star-/ext-/cal-`；旧包仍是 `session-*`。

---

## 2. 文件地图与职责

| 文件 | 职责 |
|---|---|
| `app/src/main/kotlin/com/dsh/starpos/ui/FieldScreen.kt` | 全部 Compose UI、按钮、弹窗、底部 Sheet、预览覆盖层 |
| `.../android/FieldSessionController.kt` | 相机/IMU/GNSS 采集、打包、实时质量、标定、合成样例 |
| `.../android/DeviceParams.kt` | 本机星垂/外参/零偏文件的首次零值初始化（不覆盖已有） |
| `.../android/ImuBiasCalibrator.kt` | 六位置零偏采集 + `AccelBiasStore` 持久化 |
| `.../field/SessionFormat.kt` | `SessionManifest`、`BundleWriter/BundleReader`、帧/IMU/GNSS 格式 |
| `.../field/ExposurePresets.kt` | 曝光/ISO/模式/镜头预设的读写（JSON 可导入导出） |
| `.../field/SessionJointAnalyzer.kt` | 结果页读包；`kindOf()` 负责类型识别（含旧包推断） |
| `.../field/ExtrinsicConfig.kt`、`StarVertical.kt` | 外参/星垂参数模型与文件读取 |
| `.../ui/Storage.kt` | 会话大小、清理、回收站、1 GB 低空间阈值 |
| `.../ui/AimStars.kt` | 可见星数量粗估（FOV + Bortle + 俯仰） |
| `.../android/StarCamera.kt`、`CameraProbe.kt`、`GnssRecorder.kt`、`ImuRecorder.kt` | 底层相机/能力/定位/IMU |

UI 的主题色使用 `FieldAccent/FieldOk/FieldWarn/FieldBad/FieldCardBg`，它们来自全局 `Theme.kt`，会跟随夜视和色觉辅助。

---

## 3. 页面从上到下的结构

### 3.1 标题与说明

- `现场采集（M2 异步调试）`
- 说明：采完导出 zip，带回 `star-positioning/field-inbox/` 离线分析。

### 3.2 顶部三个标签（打开底部 Sheet）

| 标签 | 绿点条件 | 点击 |
|---|---|---|
| 预检 | `state.preflightDone && cameraLine` 非空 | `openSheet = "预检"` |
| GNSS 真值 | `state.gnssReady` | `openSheet = "GNSS 真值"` |
| 标定 | 外参已载入 **且** 零偏 `calibrated` | `openSheet = "标定"` |

### 3.3 权限卡（仅缺权限时显示）

- 「重新申请」：`permissionLauncher.launch(PERMISSIONS)`
- 「去系统设置」：`openAppSettings(context)`
- 首次进页面会自动申请一次（`field_ui.perm_asked` 记忆）；之后不再自动弹。

### 3.4 手动标定进度卡（`state.manualCalib`）

- 标题：内参（12 帧）/ 外参（8 帧），显示 `calibShot/calibTotal`
- 「拍一帧」：`controller.triggerCalibrationFrame()`（打包中禁用）
- 「取消标定」：`controller.cancelCapture()`
- 预览窗下方还有一个更大的「拍一帧（x/y）」按钮，作用相同。

### 3.5 对准辅助卡

- 磁罗盘：`state.headingDeg`、`state.cameraPitchDeg`、`state.compassAccuracy`
- 候选天体：`state.aimPairs`（★ 同框对）、`state.aimBodies`
- 可见星估计：
  - 从 `cameraLine` 解析 `active=WxH`，用内参 fx/fy 算 FOV；
  - `AimStars.visibleStars(hFov, vFov, pitch, bortle)`；
  - `bortle` 来自 `starpos` SharedPreferences，默认 5；
  - 俯仰在地平线下时显示"看不到星"。
- 水镜辅助：
  - Switch → `mirrorAssist = it; controller.setMirrorAssist(it, mirrorHeight)`
  - 镜头高 Slider 0.2–1.0 m → `controller.setMirrorAssist(true, H)`
  - `state.mirrorInfo` / `state.mirrorMarks` 由控制器根据罗盘+GNSS+月高计算。

### 3.6 预览卡

- `TextureView` 高 220 dp；进入页面自动打开预览。
- `key(state.previewEpoch)`：采集结束后控制器会关闭相机并递增 epoch，UI 重建 TextureView 修复"卡帧"。
- 叠加层 `Canvas`：
  - `state.previewBitmap`（增强预览），按 `previewRotationDeg` 旋转；
  - 标记：`state.previewMarks + state.mirrorMarks`，支持 `previewZoom` 1–4×；
  - 点标记绿圈；月/日圆面黄圈；文字标签。
- 左上角信息：相机状态、曝光/ISO、稳定度（`shakeText`，颜色按 `shakeLevel`）。
- 预览下方模式说明（找星/跟随/月亮/太阳/自动），以及设备曝光/ISO 上限提示。

### 3.7 采集操作行

| 按钮 | 启用条件 | 动作 |
|---|---|---|
| 开始采集 | phase 不是 CAPTURING/OPENING | `showCaptureConfirm = true` |
| 取消 | phase 是 CAPTURING/OPENING | `controller.cancelCapture()` |
| 合成样例 | 非采集/打开中 | `controller.buildSyntheticBundle()` |

「合成样例」不拍照，生成 `synthetic-<stamp>.zip`，用于验证"导出 → 离线分析"链路。

### 3.8 状态、逐帧质量

- `state.message` / `state.error`
- `state.qualities` 逐帧：检测数、云量、PSF 长宽比、匹配数、提示
- `state.imuHz`

### 3.9 采集参数卡

- **预设 chips**（`ExposurePresets.load(context)`）：
  - 选中条件：模式、曝光、ISO 都匹配，且预设镜头为 null 或等于当前镜头；
  - 太阳预设先弹安全确认，确认后才改参数/镜头（避免"取消仍高亮"）；
  - 非太阳预设：设置曝光/ISO → `updatePreviewParams` → `setPreviewMode`，有镜头则 `setCameraId`。
- **镜头提示**：
  - `currentCam` 从 `cameraLine` 的 `camera=([0-9])` 提取；
  - `defaultCam` 来自 `default_camera`；
  - 不一致时黄字提示。
- 帧数：1/3/5；标定中 `calibLock` 锁定。
- 曝光 chips：100 µs–8 s（共 14 档）。
- ISO chips：400–12800（超过 `maxIso` 禁用）。
- 预览模式：自动 0 / 找星 1 / 跟随拍摄 2 / 月亮 3 / 太阳 4 / 白天月亮 5。
  - 选月亮时 UI 预设 2 ms/800；白天月亮 1 ms/400；太阳先确认。
- 放大：1×/2×/3×/4× → `controller.setPreviewZoom(z)`。
- HDR Switch：再拍一轮 1 s/ISO 3200 长曝光（太阳/白天月亮禁用）。
- 快捷按钮：
  - 月亮参数（2 ms/ISO800）→ 设置模式 3
  - 白天月亮（1 ms/ISO400）→ 设置模式 5
  - 预览调参… → `PreviewTuningDialog`
- 预览调参对话框（`PreviewTuningDialog`）：
  - 增强预览开关、预览曝光 100–1500 ms、堆栈 2–6、背景模糊 4–96、高通半径 1–16、星点增强 0–4、目标亮度 0.1–0.8、γ 0.3–1.2；
  - 「恢复默认」；参数通过 `controller.setTunables(...)` 保存到 `field_ui`。

### 3.10 诊断与采集包

- 「诊断日志…」：最近 200 行，可分享日志文件。
- 采集成功后显示 `state.bundleZip`：
  - 文件名、KB、目录；
  - 「导出 ZIP」→ `CreateDocument("application/zip")` 保存到用户选择位置。
- 「现场注意」卡：固定/避光/多方位/别碰手机。

### 3.11 底部 Sheet

#### 预检
- 相机行、RAW/曝光/ISO 范围；
- 内参 fx/fy/cx/cy + 来源；
- 外参（`state.extrinsicText`）；
- **星垂修正**：开关 + 当前幅度（`DeviceParams.starVertical`，0.00° 显示未标定/首次置零）；
- IMU 零偏 + 等效倾斜 + 是否已标定；
- 时钟：脱网小时、±ms、是否 `stale`；
- 「重新预检」`refreshPreflight(clockMonitor.status())`；
- 「相机能力一览…」→ 相机能力 Dialog；
- 镜头 chips：主摄 0 / 超广角 3 / 长焦 4 → `setCameraId`。

#### GNSS 真值
- 只记录**本次会话实时定位**；无定位时不会写假真值。
- 权限/Provider/卫星数/最后定位文本；
- 未授权：按钮请求定位权限；
- 未定位：提示采集会等最多 15 s，仍无定位也可采集但包里无真值。

#### 标定
- 三个入口（按顺序）：
  1. **IMU 零偏六位置**：打开 `showBiasCal`；
  2. **外参星空手眼（8 帧）**：`Spec(frames=8, exposure=1s, iso=maxIso/3200, note="EXTRINSIC_CALIBRATION", estimateExtrinsic=true, manualCalibration=true)`；
  3. **内参点阵（12 帧）**：`Spec(frames=12, exposure=1s, iso=3200, note="CALIBRATION", autoMode=true, manualIntrinsic=true)`。
- 点阵导出 PDF/PNG 到 `下载/StarPosition`。

### 3.12 对话框

- 太阳安全确认：必须装滤镜；确认后 2 ms/ISO400、模式 4，并应用预设镜头。
- 采集确认：显示模式/帧数/曝光/ISO/HDR；确认后才调用 `startCaptureNow()`。
- 低存储（<1 GB）：去清理 / 仍要拍摄。
- 相机能力一览。
- 诊断日志。
- 外参标定结果（成功/失败/查看说明）。
- IMU 零偏标定对话框：六姿态、每姿态 15 s、保存/清除。

---

## 4. 状态机与生命周期

控制器 `State.phase`：

| phase | 含义 |
|---|---|
| `IDLE` | 空闲 |
| `OPENING` | 打开相机/准备 |
| `WAITING_GNSS` | 等首个实时 GNSS，最多 15 s |
| `CAPTURING` | 拍摄/写帧 |
| `PACKAGED` | 已打包（成功） |
| `ERROR` | 异常中断 |

UI 的 `LaunchedEffect(state.phase)` 在 OPENING/WAITING_GNSS/CAPTURING 时加 `FLAG_KEEP_SCREEN_ON`。

进入页面：

1. `controller.refreshPreflight(clockMonitor.status())`
2. 自动申请权限（只一次）
3. 有权限则 `LaunchedEffect(textureView, permsGranted)` → `controller.openPreview(tv)`
4. 默认相机不是 0 则 `setCameraId`
5. 可用空间 < `Storage.DANGER_FREE_BYTES`（1 GB）→ 低存储弹窗

离开页面：`DisposableEffect` 的 `onDispose` 调 `controller.close()`：关相机、停 IMU/GNSS、取消瞄准/探测/稳定度任务；同时清 `KEEP_SCREEN_ON`。

ON_RESUME：重新检查权限并 `controller.onScreenResumed(textureView)`（其他 App 抢过相机后重连）。

---

## 5. 按钮/调用速查

| UI | 调用 | 说明 |
|---|---|---|
| 预检/GNSS/标定标签 | `openSheet = ...` | 只改 UI 状态 |
| 开始采集 | `showCaptureConfirm=true` → `startCaptureNow()` | 确认后才真正采 |
| 确认采集 | `controller.startCapture(textureView, Spec(...), clock)` | 主要入口 |
| 取消 | `controller.cancelCapture()` | 置 `capturing=false` |
| 拍一帧 | `controller.triggerCalibrationFrame()` | 手动标定 |
| 合成样例 | `controller.buildSyntheticBundle()` | 不拍照 |
| 相机 chip | `controller.setCameraId(id)` | 主摄 0 用 null |
| 预设 chip | `setPreviewMode` + `updatePreviewParams` + 可选 `setCameraId` | 太阳先确认 |
| 曝光/ISO chip | `controller.updatePreviewParams(exp, iso)` | 立即生效 |
| 预览模式 chip | `controller.setPreviewMode(mode, exp, iso)` | 太阳先确认 |
| 放大 | `controller.setPreviewZoom(z)` | 1–4 |
| 水镜开关 | `controller.setMirrorAssist(enabled, H)` | 影响标记/采集 manifest |
| 预览调参 | `controller.setTunables(...)` | 持久化到 `field_ui` |
| HDR | 只改本地 `hdrEnabled`，采集时进 Spec | 不立即生效 |
| 导出 ZIP | `exportLauncher.launch(zip.name)` | CreateDocument |
| 分享日志 | `FileProvider` + ACTION_SEND | text/plain |
| 重开预检 | `controller.refreshPreflight(clock)` | 更新 camera/clock |
| 相机能力 | `CameraProbe.describe(...)` 读取 | 只读 |
| 去清理 | `onOpenCleanup` | 由 App Shell 打开 CleanupScreen |

---

## 6. 参数与 Spec 速查

`FieldSessionController.Spec` 是采集的唯一输入：

| 字段 | 默认 | 说明 |
|---|---|---|
| frames | 3 | 1..12，标定可 8/12 |
| exposureNs | 8 s | 采集前会被夹到设备范围 |
| iso | 800 | 同上；太阳模式上限更严 |
| note | "" | 会决定类型前缀/是否 SUN |
| autoMode | false | 内参标定：AE/AF 放开、不等 GNSS |
| hdrLongNs / hdrLongIso | 0 | HDR 第二段 |
| estimateExtrinsic | false | 采完立刻离线估计外参 |
| manualCalibration | false | 外参逐帧等"拍一帧" |
| manualIntrinsic | false | 内参逐帧等"拍一帧" |
| mirrorEnabled / mirrorHeightM | false / 0.4 | 水镜标记写入 manifest |

`State` 中与 UI 强相关的字段：`phase/message/error/cameraStatus/cameraLine/caps/intrinsics/exposureRange/isoRange/maxExposureMs/maxIso/rawSupported/preflightDone/clock/gnss*/imuHz/qualities/bundleZip/bundleDir/previewMode/previewZoom/previewBitmap/previewMarks/previewEpoch/headingDeg/cameraPitchDeg/aimBodies/aimPairs/mirror*/shakeText/manualCalib/calib*`。

设备参数（不随 APK 分发）：

```text
filesDir/star-vertical.json   dt_deg
filesDir/extrinsic.json       rx/ry/rz(+m)
filesDir/accel-bias.json      bx/by/bz/g/rms/note
filesDir/accel-map.json       (可选 3x3)
```

首次安装由 `DeviceParams.ensureInitialized()` 写零值；升级只补缺失文件，不覆盖已有。

---

## 7. 一次正常采集的内部流程

1. **确认**：UI 弹 `showCaptureConfirm`，用户确认 → `startCaptureNow()`。
2. **权限**：无权限则 `pendingStart=true` 并申请；授权回调里会启动（注意：回调路径的 Spec 比 `startCaptureNow` 少 mirror 字段、太阳上限为 8 ms，见 §14）。
3. **参数夹取**：设备 `exposureRangeNs/isoRange` 夹取；曝光被压时 ISO 拉满；太阳模式 UI 侧再压到 1 ms/ISO 200（确认框显示的是 2 ms/400，实际采集取 `startCaptureNow` 的值）。
4. **打开相机**：复用 `camera`；`CameraProbe.resolveIntrinsics`；开 IMU/GNSS。
5. **会话命名**：按 note/previewMode 决定 `kind`，目录 `<kind>-cam<id>-session-<stamp>`。
6. **等 GNSS**：非 autoMode 最多 15 s；随后稳定 2 s。
7. **帧计划**：先 `frames` 张短曝光；HDR 再 `frames` 张长曝光（总数 ×2）。
8. **逐帧**：
   - 外参标定/手动标定：等待稳定或等待 `triggerCalibrationFrame()`；
   - 拍帧 → `FrameMeta` → `BundleWriter.writeFrame`；
   - 即时分析：检测星、星图解算、云量/PSF/拖尾/亮度提示；内参帧不做星解。
9. **收尾**：停 IMU，写 IMU/GNSS/last-known/notes/manifest；日志入包；ZIP。
10. **可选外参自标定**：`ExtrinsicEstimator.estimate`；与现外参差 >3° 不写入。
11. **状态**：`PACKAGED`；`bundleZip` 可导出。
12. **finally**：无论成功/失败，关相机、清预览位图、`previewEpoch++`，下一帧重建预览；相机保持关闭直到 `openPreview` 再开。

Manifest 关键字段：`capture`（模式/曝光/ISO/IMU/GNSS/mirror）、`frames`、`gnss_truth`、`accel_bias_mg`、`accel_map`、`clock`、`note`、`device/camera/intrinsics`。

---

## 8. 打包与下游识别

- 目录：`externalFilesDir/sessions/<name>/`；ZIP 同名。
- 导出：`CreateDocument`，用户选位置；采集页导出**不写**会话页的"已导出"标记。
- 结果页 `SessionJointAnalyzer.kindOf`：
  - 新包按前缀；
  - 旧包打开 manifest：备注含 SUN/太阳→sun，MOON/月亮→moon，EXTRINSIC/CALIBRATION/标定→cal；
  - 否则曝光 ≥500 ms 且 ISO ≥1600 → star；低曝光无备注仍走日月分支。
- 星光包解算需要 `star-vertical.json`、`extrinsic.json`、`accel-bias.json`；老包 manifest 无零偏时结果页会补设备零偏（0.9.90 起）。

---

## 9. 标定流程

### 9.1 IMU 零偏（六位置）

`ImuBiasCalibrator` 每个姿态采集 15 s 加速度均值；6 个姿态：
屏幕朝上、朝下、左侧朝下、右侧朝下、顶边朝下、底边朝下。
`AccelBiasCalibration` 解零偏；保存到 `accel-bias.json`，同时 `FieldAnalyzer.accelBias` 生效。

### 9.2 内参（点阵 12 帧）

`Spec(autoMode=true, manualIntrinsic=true, note="CALIBRATION")`：
AE/AF 放开，用户逐帧按"拍一帧"；拍满 12 帧打包并写内参文件。
需要 `calibration-pattern/dot-grid-9x13-20mm-A4.pdf/.png`，A4 100% 打印。

### 9.3 外参（星空手眼 8 帧）

`Spec(frames=8, estimateExtrinsic=true, manualCalibration=true, note="EXTRINSIC_CALIBRATION")`：
三脚架固定，每帧转 5–15°，覆盖左右/俯仰/滚转；拍满 8 帧打包后立即离线估计。
安全闸：与现有外参差 >3° 不写入；结果用 Dialog 展示。

---

## 10. 预检/GNSS/时钟

- 预检数据来自 `refreshPreflight(clock)`：相机能力、内参、外参、设备参数、时钟、镜头列表。
- GNSS 真值只取**本次会话实时点**；`writeLastKnown` 单独存，不混入 `gnss_truth`。
- 时钟 `ClockMonitor`：7 天未对时 / 不确定度 >1 s / 星历 >30 天 → `stale`，结果页应拒绝 T1。
- 采集时若 `clock.stale`，包仍会生成，但 manifest 记录 `clock.stale=true`，结果页按门控处理。

---

## 11. 预览/对准/水镜要注意的点

- 找星模式：预览 600 ms/4 帧堆叠，约每 0.5 s 检测；只标最亮 6 颗，绿圈=连续两次检测到。
- 月亮/太阳模式：短曝光；黄圈=检测到的圆面。
- 白天月亮模式 = 5；当前顶部帮助文案没有 case 5，会落到"自动曝光"说明（已知小问题）。
- 水镜标记是**预测**（罗盘+GNSS+月高），不是从图像检测；真正反射检测在结果页/离线。
- 预览调参只影响增强预览，不影响 RAW 采集参数。

---

## 12. 扩展指南（给其他会话）

### 12.1 新增一个按钮/功能

推荐顺序：

1. 在 `FieldSessionController` 增加 `fun xxx()`，只通过 `_state.value = ...` 发布状态；
2. 在 `FieldScreen` 用 `Button/TextButton` 调用它；
3. 如需采集参数，扩展 `Spec`，并在 `startCaptureNow()` 与权限回调**两处**都传入；
4. 如需新类型包，命名 `<kind>-camX-session-*`，并同步 `kindOf()` 与结果页读取；
5. 如需新 manifest 字段，在 `capture`/顶层 map 中加，并让 `BundleReader`/离线分析兼容旧包（缺失=null）。

### 12.2 线程/状态规则

- UI 不直接改 `controller` 内部字段，只调用方法；
- 相机/采集在 controller 的协程里，UI 只读 `state`；
- 不要在 UI 持有 `camera`/`imu`；
- 采集结束 controller 会关相机，靠 `previewEpoch` 让 UI 重建 TextureView；
- 任何长时间操作（打包/标定）用 `phase` 或 `packing` 禁用重复点击。

### 12.3 安全/边界

- 太阳模式必须保留滤镜确认与曝光硬上限；
- 采集前曝光/ISO 必须夹到设备范围；
- 权限回调路径与 `startCaptureNow` 要保持一致的 Spec（见 §14）；
- 低存储检查只在进入页面做一次，长时间驻留需自行刷新；
- 结果页读包不能假定新包前缀，旧包类型靠 manifest 推断。

### 12.4 测试清单

- `.\gradlew.bat :app:testDebugUnitTest`（快测）
- 真机：进采集页 → 预检 → 找星/月亮 → 采集 → 导出 ZIP → 会话页能看到
- 标定：零偏（6 姿态）、外参（8 帧手动）、内参（12 帧）
- 卸载重装不覆盖已有 `filesDir` 设备参数（升级安装）；首次安装零值
- 结果页：旧包 034851 应识别为 star，单包误差约十几 km（不是 200 km/7000 km）

---

### 12.5 常用调用样例

```kotlin
// FieldScreen 内已有：
// val controller = remember { FieldSessionController(context) }
// val state by controller.state.collectAsState()
// val textureView = ... // TextureView 回调里赋值

// 1) 直接启动一次普通采集（权限已授予时）
controller.startCapture(
    textureView,
    FieldSessionController.Spec(
        frames = 3,
        exposureNs = 1_000_000_000L,
        iso = 3200,
        note = "TEST",
    ),
    clock, // ClockStatus?，来自 ClockMonitor.status()
)

// 2) 新增一个自定义按钮：推荐先弹确认，再调用
Button(onClick = { showCaptureConfirm = true }) { Text("我的采集") }

// 3) 新增一个只读状态行
Text("自定状态：" + state.message, color = FieldAccent, fontSize = 11.sp)

// 4) 新增底部 Sheet 入口（复用现有 openSheet 分发）
TextButton(onClick = { openSheet = "我的面板" }) { Text("打开我的面板") }
```

注意：`startCapture` 只是 controller API；正式 UI 入口应复用 `showCaptureConfirm` / 太阳确认 / 低存储提示，
不要把 `startCapture` 直接绑在普通按钮上。

## 13. 关键默认值

| 项 | 默认 |
|---|---|
| 帧数 | 3 |
| 曝光 | 8 s |
| ISO | 800 |
| 预览模式 | 0（自动） |
| 放大 | 1× |
| HDR | 关 |
| 水镜 | 关，H=0.4 m |
| 低存储阈值 | 1 GB |
| 预览调参 | 增强开、堆栈 4、模糊 28、高通 4、增强 1.2、目标 0.42、γ 0.72、预览 600 ms |

---

## 14. 已知不一致/待修（重要）

1. **权限首次申请路径的 Spec 不完整**：
   权限回调里的 `Spec` 没有 `mirrorEnabled/mirrorHeightM`，太阳模式也只把曝光压到 8 ms；
   `startCaptureNow()` 路径才压到 1 ms 并带 mirror。新会话若改采集入口，应把两处统一成一个构造 Spec 的函数。
2. **太阳确认框显示 2 ms/ISO400，实际采集 `startCaptureNow` 会把 ISO 压到 ≤200**；文档/UI 有轻微不一致。
3. **白天月亮帮助文案**缺少 mode 5 case。
4. **采集页导出 ZIP 不写"已导出"标记**；会话页导出会写。
5. 预览模式状态 KDoc 仍写 0/1/2，实际支持 0–5。

> 修改以上任何一条时，优先抽公共 `buildSpec()`，并补一条真机/单测。
