# 全局架构与解算流程复盘

> 基线：`0.9.98-M2` 工作区 + 2026-12-14 审计修复（本文对应 0.9.99）。
> 状态：代码在工作区，未推送；手机暂未连接，APK 构建后待下次安装。
> 说明：本文是全局总览；外参和星垂的逐步细节另见
> `docs/extrinsic-calculation-and-call-flow.md` 与 `docs/extrinsic-imu-starvertical-call-flow.md`。

---

## 0. 产品目标与设计原则

`star-positioning` 是一个离线可用的 Android 星光/日月定位工具，核心目标：

1. **现场采集**：Camera2 RAW/YUV + IMU + GNSS 真值 + 时钟，打包为 zip；
2. **离线解算**：星光姿态定位、太阳/月亮高度、两体、HDR 行星、多包联合解算；
3. **可验证**：GNSS 只作真值校验，不参与位置融合；无真值也解，但不伪造 T 级；
4. **可标定**：逐台外参、星垂、IMU 零偏、内参都有独立入口；
5. **可诊断**：日志、采集包、结果、校准参数都能导出/复核；
6. **不把调试机参数打进 APK**：设备参数存本机私有目录，升级不覆盖。

---

## 1. 全局结构

### 1.1 分层

```text
┌─────────────────────────────────────────────────────────────┐
│ ui/                     Compose UI / 导航 / 状态展示          │
│  App / Home / Field / Sessions / Results / Settings / …      │
├─────────────────────────────────────────────────────────────┤
│ android/                设备与现场控制                        │
│  FieldSessionController / StarCamera / ImuRecorder /         │
│  GnssRecorder / Clock / DeviceParams / StarVerticalTool / …  │
├─────────────────────────────────────────────────────────────┤
│ field/                  采集包 I/O、离线分析、联合解算、标定  │
│  Analyzer / SessionJointAnalyzer / JointSolver /             │
│  ExtrinsicConfig / ExtrinsicEstimator / StarVertical / …     │
├─────────────────────────────────────────────────────────────┤
│ astro/                  纯数学与天文模型                      │
│  Sky / Moon / Planets / Solve / TwoBody / Position /         │
│  HandEye / Camera / Detect / Stacker / …                     │
├─────────────────────────────────────────────────────────────┤
│ core/                   时钟、结果模型、旧 M1 链路            │
│  Clock / NtpClient / Pipeline / Result / ErrorBudget / …     │
└─────────────────────────────────────────────────────────────┘
```

### 1.2 目录与主要文件

| 层 | 文件 | 职责 |
|---|---|---|
| 入口 | `MainActivity.kt` | 初始化 `DeviceParams`、设置 Compose 根 |
| UI | `ui/App.kt` | 5 个底部 Tab、Results 常驻组合、导航 |
| UI | `ui/FieldScreen.kt` | 采集、预览、标定/星垂/GNSS/预检弹层 |
| UI | `ui/SessionsScreen.kt` | 会话列表、分享、导出、清理 |
| UI | `ui/ResultsScreen.kt` | 选包、联合/单包/迁移、误差图、导出 |
| UI | `ui/HomeScreen.kt` | 说明、状态、自检入口、帮助 |
| UI | `ui/SettingsScreen.kt` | 坐标格式、星垂开关、误差底噪、LOO、星表等 |
| 控制器 | `android/FieldSessionController.kt` | 采集状态机、相机/IMU/GNSS、打包、自动外参 |
| 相机 | `android/StarCamera.kt` | Camera2 会话、RAW/YUV、预览、找星探测、HDR 帧 |
| 传感器 | `android/ImuRecorder.kt` / `GnssRecorder.kt` | IMU 流/GNSS 流、GNSS 完整性 |
| 设备参数 | `android/DeviceParams.kt` | 首次零值、私有/外部读取、星垂失效 |
| 星垂工具 | `android/StarVerticalTool.kt` | 导入/评估/拟合星垂、写私有文件 |
| 采集包 | `field/SessionFormat.kt` / `BundleIO.kt` | manifest、帧/IMU/GNSS 读写 |
| 离线分析 | `field/Analyzer.kt` | 星光/融合/太阳/月亮/两体/HDR 跨曝光 |
| 结果页 | `field/SessionJointAnalyzer.kt` | 把包提取成 `AltObs/FixObs` |
| 联合解算 | `field/JointSolver.kt` | 多包位置/钟差/垂直偏差、椭球、LOO 支持 |
| 外参 | `field/ExtrinsicConfig.kt` / `ExtrinsicEstimator.kt` | 外参表示、手眼标定 |
| 星垂 | `field/StarVertical.kt` | 设备系小倾角修正、指纹 |
| 天文 | `astro/Moon.kt` | 日月星历、高度/方位、折射、视差、轨道解 |
| 天文 | `astro/Planets.kt` | 行星地心位置 |
| 天文 | `astro/Solve.kt` | 星点检测、三角哈希、RANSAC、PlateSolver |
| 天文 | `astro/Position.kt` | 重力估计、位置公式、误差椭圆 |
| 天文 | `astro/TwoBody.kt` | 两体/多体 Wahba 姿态定位 |
| 天文 | `astro/HandEye.kt` | 陀螺积分、AX=XB |
| 旧链路 | `core/Pipeline.kt` 等 | M1 合成/自检，不属于现场主链路 |

### 1.3 五个 Tab

```text
HOME       说明/状态/自检/帮助
CAPTURE    现场采集、预检、GNSS、标定
SESSIONS   会话包列表、导入/分享/导出/删除/清理
RESULTS    选包、联合解算、单包、迁移、误差图、导出
SETTINGS   坐标、星垂开关、误差底噪、LOO、星表、光污染等
```

- `ResultsScreen` 在 `App` 中**始终组合**：非 RESULTS Tab 时用 `Modifier.size(0.dp)` 隐藏，避免切 Tab 丢失解算结果/勾选；
- `active = tab == RESULTS` 控制采集包列表自动刷新。

### 1.4 存储位置

| 位置 | 内容 |
|---|---|
| `getExternalFilesDir(null)/sessions/` | 采集 zip、同目录未压缩目录；`Storage.root` |
| `getExternalFilesDir(null)/sessions/.trash` | 清理回收站 |
| `filesDir/star-vertical.json` | 星垂（私有优先） |
| `filesDir/extrinsic.json` | 外参（私有优先） |
| `filesDir/accel-bias.json` / `accel-map.json` | 加速度零偏/刻度 |
| `filesDir` 其它 | 内参、设置等（见 `DeviceParams`/`AccelBiasStore`） |
| `config/` | 离线测试/参考配置；不打进 APK |
| `assets/stars.bin` / `stars-j2016.bin` | 星表 |

### 1.5 采集包格式（schema 1）

```text
session.json           manifest
diag.log               诊断日志（最后 1500 行）
notes.txt
frames/frame_000.bin   SPF1 二进制亮度帧
frames/frame_000.json  帧元数据
imu/imu.csv
gnss/gnss.csv
gnss/last_known.json   只作参考，不参与真值
```

manifest 关键块：

```text
schema, session_id, created_at_utc_ms, app_version, device, camera,
intrinsics, capture{...}, clock{...}, note, frames[], gnss_truth,
accel_bias_mg[], accel_map[]
```

帧元数据新增（0.9.96+）：

```text
sensor_timestamp_ns
elapsed_realtime_ns
wall_clock_utc_ms         原始系统墙钟
exposure_ns, iso, ...
utc_exposure_start_ms     修正后曝光开始 UTC
utc_exposure_mid_ms       修正后曝光中点 UTC（解算默认使用）
utc_offset_ms             NTP offset
utc_uncertainty_ms
time_source               ntp / system
```

解算统一入口：

```kotlin
FrameMeta.utcMs = if (utcExposureMidMs > 0) utcExposureMidMs else wallClockUtcMs
```

旧包没有新字段时回退墙钟，保持兼容。

---

## 2. 端到端数据流

```text
现场采集
  Camera2 frames + IMU + GNSS + 时钟 + 零偏
        ↓
  BundleWriter → sessions/<type>-camX-session-<stamp>.zip
        ↓
会话页/结果页
  listSessions → SessionJointAnalyzer.extract
        ├─ star  → FieldAnalyzer（星图）
        ├─ sun/moon → 日月高度观测
        └─ cal/ext → 拒绝自动解算
        ↓
  JointSolver.solve
        ├─ 单包/联合/迁移
        ├─ 误差椭圆、残差、GDOP、贡献
        ├─ 逐包剔除复核 LOO
        └─ T 级（仅在有真值时）
        ↓
结果页 / 导出 JSON / 文本
```

同时独立存在：

```text
ExtrinsicEstimator ← 星空手眼包 → extrinsic.json
StarVerticalTool   ← 星光包 + 当前外参 → star-vertical.json
ImuBiasCalibrator  ← 六位置 → accel-bias.json
```

---

## 3. 现场采集流程（`FieldSessionController`）

### 3.1 入口与状态

`FieldScreen` 进入时：

1. `refreshPreflight(clock)`；
2. `openPreview` 打开相机；
3. `startGnssMonitor` 开始 GNSS 监听；
4. `startAimMonitor` 开始对准辅助。

`State.phase` 主要阶段：

```text
IDLE / OPENING / WAITING_GNSS / CAPTURING / PACKING / DONE / ERROR
```

### 3.2 开始采集

`startCapture(textureView, spec, clock)`：

1. 若 `spec.estimateExtrinsic` 启动稳定度监视；
2. 打开相机，读取内参/能力；
3. 清空本次 GNSS（`clearLive()`）；
4. 等待 GNSS 至少一个实时定位（最多 15 s；无定位也继续）；
5. 稳定 2 秒（IMU 静止样本）；
6. 逐帧采集：
   - 普通帧：`spec.frames`；
   - HDR：先 `frames` 张短曝光，再 `frames` 张长曝光（`hdrLongNs/hdrLongIso`），太阳模式禁用 HDR；
   - 每帧记录 `sensorTimestampNs`、曝光、ISO、分辨率等；
   - 采集锚点 `anchorElapsedNs`/`anchorWallMs`，计算 `utcExposureStart/Mid`（见 §7）；
   - `writer.writeFrame`；
   - 即时质量提示；
7. 写 notes/diag/IMU/GNSS/manifest；
8. `writer.zipTo`；
9. 若 `spec.estimateExtrinsic`：
   - `ExtrinsicEstimator.estimate`；
   - 通过矩阵映射门闸（>3° 拒绝）；
   - 写 `filesDir/extrinsic.json`；
   - 旧星垂备份并移除；
10. 更新状态/提示。

### 3.3 即时质量提示

- **星光/自动模式**：检测星点、匹配、云量、PSF、匹配数；提示“检测/云量/PSF/匹配”。
- **月亮/白天月亮模式**：
  - 不做星图匹配；
  - 短帧 `Moon.fitDisk` 给出半径、圆心、亮部、过曝、边缘；
  - HDR 长帧标 `HDR长曝光`，只作背景/土星/HDR 参考，不参与月面拟合。
- **太阳模式**：不适用月亮质量提示；预览黄圈为日面。
- 黄圈锁定：`StarCamera` 圆面拟合 + `FieldSessionController` 首帧命中。

### 3.4 预览与找星

- `StarCamera` 提供 TextureView 预览、增强预览、找星探测；
- `previewMarks`：星点绿圈（连续检测）、月/日黄圈（圆面）；
- 预览调参只影响预览，不影响 RAW 采集；
- 预览模式：
  ```text
  0 自动 / 1 找星 / 2 跟随拍摄 / 3 月亮 / 4 太阳 / 5 白天月亮
  ```

### 3.5 采集时的 GNSS

- `GnssRecorder` 同时监听 GPS + NETWORK + GnssStatus；
- `capture.gnss` 记录：权限、GPS 开关、fix_count、wait、卫星数、accuracy、provider、has_truth、integrity；
- **只有 GPS/GNSS 定位才能被写入 `gnss_truth` / `gnss.csv` 作为真值**（审计修复）；
- 网络定位会触发 `NETWORK_ONLY` 完整性提示，但不充当 GNSS 真值；
- 若只有网络定位，采集可以继续，但包内没有真值，结果页不会给 T 级校验。

---

## 4. 离线分析（`FieldAnalyzer`）

入口：

```kotlin
FieldAnalyzer.analyze(reader, catalog, extrinsic, starVertical, accelBiasOverride, accelMapOverride, applyPrecession)
```

输出：`SessionAnalysis { sessionId, createdAt, intrinsics, cameraLine, frames[], findings, truth, imuRows, gnssRows, notes }`。

### 4.1 公共前处理

1. 读取 manifest/intrinsics/IMU/GNSS；
2. 选取真值：`pickTruth(manifestTruth, rows)`：
   - 只接受 GPS/GNSS 或 `synthetic`；
   - 拒绝 `network` 和 `:last-known`；
3. 计算 IMU 零偏/map 优先级：manifest > override > 全局；
4. 创建星表索引和 `PlateSolver`；
5. 逐帧解算，可选叠加帧（≥3 帧时生成 `index=-1` 的叠加帧）。

### 4.2 星光分支

对每帧：

1. `gravityAt`（含外参、零偏、map）→ `upCam`；
2. 星点检测（默认 7σ，阶梯 5.5/4/9σ）；
3. `PlateSolver.solve(..., upCam)`；
4. `rotTod = Precession.icrsToTod · plate.rotation`；
5. `upForPos = starVertical?.correctUp(gravity.upCam, extrinsic, orientation) ?: gravity.upCam`；
6. `PositionSolver.solve(rotTod, upForPos, SkyContext(meta.utcMs), ...)`；
7. 与真值比较误差（如有）。

输出 `FrameAnalysis`：检测数、匹配数、RMS、姿态 σ、重力 σ、fix、95% 椭圆、真值误差、原因、警告。

### 4.3 多帧姿态融合（审计修复）

对 `reason == null && matched >= 5` 的帧：

1. 重新检测/解算每帧姿态（**逐帧重力 upCam 用于折射**）；
2. `QuaternionAverage.average` 融合姿态（按匹配星数加权）；
3. 取 `firstMeta` 的 `gravityAt`（**含 manifest bias/map**）；
4. `upForPos = starVertical?.correctUp(...)`（**补上星垂**）；
5. `PositionSolver.solve(fused, upForPos, SkyContext(firstMeta.utcMs), ...)`。

审计前该分支缺 bias/map、starVertical 和逐帧折射 upCam；在 12 月纯星空包上融合误差约 267 km，修复后约 36.4 km（逐帧中位仍约 51 km，不是同一路径）。

### 4.4 太阳分支

- 需要 GNSS 真值（否则跳过太阳识别，避免把月亮误认成太阳）；
- 检测日面中心（匹配滤波/盒均值），计算高度；
- `Moon.solveOrbit`（太阳）求多历元位置；
- 无真值时只记录高度；
- **不使用星垂**。

### 4.5 月亮分支

- 跳过太阳帧；
- `Moon.fitDisk` 找月心；
- 计算高度；
- `Moon.solveOrbit` 求多历元位置；
- HDR 长曝光帧按门限跳过（或用于其他用途）；
- **不使用星垂**。

### 4.6 两体分支

- 月亮 + 土星/木星/金星（无真值跳过行星预测）；
- 用重力 up + 星历预测两条镜像候选，找 SNR >12σ 亮斑；
- 组 `TwoBody.Obs`；
- `TwoBody.solve`；
- 单次两体退化：需要固定相机 ≥5 分钟多次，或 ≥3 天体；
- **不使用星垂**；外参通过候选生成影响。

### 4.7 跨曝光两体（HDR）

- 短曝光帧月亮 + 长曝光帧行星；
- 按同一三脚架配对；
- 输出“跨曝光 月亮+行星”；
- 几何不足时只报告配对，不输出假解。

### 4.8 水镜

- `FieldAnalyzer` 本身没有水镜分支；
- `SessionJointAnalyzer` 日月分支中：
  - `MirrorPair.findPair` / 最亮盒均值兜底；
  - 生成 `MirrorReport`：镜像高度、IMU 高度、天顶差、残差、星历差；
  - 主位置仍用直射像高度；
  - 不使用星垂。

### 4.9 类型识别

`SessionJointAnalyzer.kindOf`：

- 前缀优先：`sun-/moon-/star-/ext-/cal-`；
- 旧包打开 manifest：
  - note 含 `EXTRINSIC/CALIBRATION/标定` → cal；
  - note 含 `SUN/太阳` → sun；
  - note 含 `MOON/月亮` → moon；
  - 否则曝光 ≥500 ms 且 ISO ≥1600 → star；
  - 否则 legacy。
- 推断结果按 `path + lastModified` 缓存。

---

## 5. 结果页联合解算

### 5.1 选择与约束

`ResultsScreen`：

- 采集包列表按 `lastModified()` 降序；
- 首屏按文件名快速类型，旧包后台补全；
- 结果 Tab 激活时自动刷新，旧包类型缓存；
- 必须确认“同一地点”；迁移时确认“同一设备/标定”；
- 镜头不一致时默认拒绝（可勾选“镜头不一致仍继续”）；
- 可单包/联合/迁移重解。

### 5.2 `SessionJointAnalyzer` 提取

星光包：

```text
bias/map ← AccelBiasStore（旧包兜底）
analysis = FieldAnalyzer.analyze(reader, catalog, ext, starVertical, bias, map)
```

- 每帧 fix + 95% 椭圆 → 中位 → `JointSolver.FixObs`；
- 结果页使用**逐帧中位**，不用融合 fix；
- 使用当前 `starVertical`（设置里可关）。

太阳/月亮包：

```text
extrinsic = ExtrinsicConfig.load(context)
global bias ← AccelBiasStore
```

- 每帧：`gravityAt` → `up`；日/月中心 → `dir`；高度 → `AltObs`；
- HDR 日月只使用最短曝光帧；
- 不使用星垂。

标定包：

- `ext-/cal-` 直接拒绝自动解算；
- note 含标定标记的包也拒绝。

HDR 行星三体（实验性）：

- 长帧检测月亮+火星/木星，构造三体 `TwoBody.Obs`；
- 当前旧包候选关联用 GNSS 真值粗姿态；
- 无真值不启用；
- 产出 `FixObs`（实验性，尚未 T1）。

### 5.3 `JointSolver`

观测：

```text
AltObs(body, bodyName, apparentAltRad, sigmaRad, utcMs, session)
FixObs(latRad, lonRad, sigmaMajorM, sigmaMinorM, azimuthDeg, session)
```

未知量：

```text
lat, lon
可选：clockOffsetSec, verticalBiasRad
```

模型：

```text
高度模型 = Moon.altitudeRad(site, ephem, t + δt, GAST)
视高度含视差/折射
2D FixObs 作为高斯约束
```

解算：

- 几何种子：由首条高度观测生成多个 (lat, lon) 种子；
- 40 轮 Gauss-Newton/数值雅可比；
- 观测不足（<2 条高度且无 FixObs）返回 null；
- 协方差 `(JᵀJ)⁻¹`，按残差方差缩放；
- 95% 椭圆 = 2.4477 × 1σ；
- 输出残差 RMS、DOF、GDOP、贡献、警告；
- T 级：
  ```text
  ≤1 km T0
  ≤50 km T1
  否则 T2
  ```
- 无真值：不给 T 级。

### 5.4 系统偏差迁移

- 用参考包（有 GNSS 真值）估计垂直偏差 `δv`（鲁棒中位）；
- 只迁移同一天体（可选）；
- 对目标包 `AltObs` 扣 `δv`，再联合解算；
- 估计 `scatterRad` 并加到系统底噪；
- 结果页支持手动选参考包。

### 5.5 LOO

- 选包数满足 2..looMax 且可算时，对每个包留出重解；
- 得到一组位置点，画在误差图；
- 不参与最终解，只作一致性检查。

### 5.6 输出

- WGS84 经纬度（主）；
- 局部 ENU、UTM；
- 1σ/95% 椭圆；
- 残差、贡献、GDOP、警告；
- 文本/JSON 导出。

`JointSolver` 支持 `estimateClock/estimateVertical` 选项，但当前 Result UI 只传 `systemFloorRad`，未启用这两个未知量；UI 的“迁移”使用的是参考包垂直偏差迁移。

---

## 6. 标定链路

### 6.1 外参（相机↔IMU）

两条路径：

1. **App 手眼**（`ExtrinsicEstimator`）：
   - 三脚架，每帧转动 5–15°，停稳拍；
   - 相邻帧：A = R_iᵀR_i+1，B = 陀螺积分；
   - AX=XB → X；
   - corr = X·M_devᵀ；
   - 生成 rx/ry/rz；
   - 自动写门闸：矩阵映射最大差 >3° 拒绝。
2. **离线两体天顶重拟**（测试）：
   - 月亮+行星/土星两体 → upTrue；
   - 与 IMU up 比较 → Δ；
   - M_new = Δ·M_cur；
   - 留出集验证后手工采纳。

当前配置：

```text
source = two-body-refit-20261121
m 矩阵，旧界面 3.99°；新矩阵映射角约 5.67°
```

### 6.2 星垂

- 设备系小倾角 dt；
- 只在星光分支、外参之后作用；
- 当前 5.68°；
- 0.9.98 后 `StarVertical` 绑定 `extrinsic_fingerprint`；
- `DeviceParams.starVertical` 发现指纹不匹配 → 拒绝；
- 自动写新外参时旧星垂备份并移除；
- 首次安装只写零值，不自动标定；
- `StarVerticalTool`：导入/评估/拟合；
  - 拟合门槛：≥8 帧、≥2 个会话、RMS≤1°、优于当前、总修正≤15°；
  - 当前只有 1 个 star 包，暂不能产生新星垂。

### 6.3 IMU 零偏

- 六位置法（15 s ×6 姿态）；
- 存 `accel-bias.json`；
- 分析时 manifest bias > override > 全局；
- 当前手机零偏约 25.3/-19.6/1.2 mg；
- 还有可选 `accel-map.json` 刻度/轴间阵。

### 6.4 内参

- 手动 12 帧点阵标定；
- 写入内参配置；
- 影响星点检测/投影；不在本次重点。

### 6.5 星表/岁差

- 星表 J2000/J2016 可选；
- 星解 rotation camera→ICRS；
- 位置公式用 TOD：`Precession.icrsToTod · R`；
- 星表版本会改变匹配星和姿态，进而影响结果。

---

## 7. 时间、IMU、GNSS 与误差

### 7.1 帧时间

采集时：

```text
utcStart = anchorWallMs + utcOffsetMs
         - (anchorElapsedNs - sensorTimestampNs)/1e6
utcMid = utcStart + exposureNs/2e6
```

- `utcOffsetMs` 来自 `ClockStatus`（NTP offset 外推）；
- 旧包没有字段 → `wallClockUtcMs`；
- 手眼标定使用 sensor timestamp，不使用 UTC；
- 星图/日月/两体/结果页统一用 `FrameMeta.utcMs`。

### 7.2 重力

- 锚点 sensor timestamp（曝光开始）；
- ±750 ms 窗口；
- 至少 5 样本；
- 静止判据：模值波动 <1.5%、陀螺均值 <0.015 rad/s；
- 零偏/ map；
- 设备→相机；
- 外参一次。

### 7.3 GNSS 完整性

`GnssRecorder.Integrity`：

```text
OK / WEAK / JAMMING_SUSPECT / SPOOFING_SUSPECT / DENIED / NO_FIX / NETWORK_ONLY
```

- 使用卫星数、C/N0、定位年龄、精度、位置跳变；
- 只提示，不阻止采集；
- 只有 GPS/synthetic 能当真值（审计修复）；
- 网络定位不再写入真值。

### 7.4 误差与 T 级

- 位置误差源：重力/外参/星垂/星图姿态/时间/折射/星历/几何；
- 单天体短弧几何病态，可能数千 km；
- T 级只对可信 GNSS 真值有意义；
- 时间误差 1 s ≈ 0.004° ≈ 0.5 km（中纬度）；
- 星垂/外参温度、安装状态、纪元变化会破坏跨包一致性。

---

## 8. 本次审计的修复与剩余风险

### 8.1 已修复（工作区）

1. **多帧融合一致性**：
   - 补 manifest bias/map；
   - 逐帧折射 upCam；
   - 融合补星垂；
   - 12 月纯星空包融合 267 km → 36.4 km。
2. **GNSS 真值污染**：
   - capture truth 只取 GPS；
   - `FieldAnalyzer.pickTruth` 排除 network/last-known；
   - `SessionJointAnalyzer` / `StarVerticalTool` 过滤 GPS；
   - synthetic 测试保留。
3. **外参表示/门闸**：
   - `ExtrinsicConfig.angleDeg` 改矩阵映射口径；
   - `maxMappingDiffDeg` 用于自动门闸；
   - 当前 vs 手眼映射差 ≈6.73° → 拒绝。
4. **星垂联动**：
   - 指纹 + 自动失效；
   - 旧星垂无指纹兼容。
5. **时间**：NTP offset → 帧 UTC；旧包回退。
6. **GNSS 完整性**：新增提示与包内记录。

### 8.2 仍存在的风险/待办

1. **没有实际完成“外参+星垂”联合重拟**：
   - 需要 12 月同机、同支架、多朝向星包；
   - 当前只有 1 个 star 包（5 帧同指向），不满足拟合门槛；
   - 工具会拒绝，不应强写。
2. **11 月与 12 月纪元差异未定论**：
   - 12 月手眼 1.37° 对新包好、旧包差；
   - 温度/安装/支架原因未完全确认。
3. **HDR 行星三体**：
   - 候选关联仍用 GNSS 真值粗姿态；
   - 尚未 T1；
   - `TwoBody` 支持 up 约束，但 Analyzer 的两体路径没有传。
4. **两体/水镜**：
   - 水镜仅诊断，主位置仍用直射像；
   - 两体单次退化，HDR 跨曝光仅配对提示。
5. **日月路径不使用星垂**：
   - 这是设计；若误用会造成 5°+ 偏差。
6. **GNSS 完整性是启发式**：
   - 无原始 AGC/频谱；
   - 室内/遮挡可能误报；
   - 只提示，不参与解算。
7. **结果页 UI 未启用 `estimateClock/estimateVertical`**：
   - 只有 `systemFloorRad` 与参考包迁移；
   - JointSolver 能力存在但未被 UI 使用。
8. **外参矩阵/ rx 双表示**：
   - `ExtrinsicConfig` 以 m 为准，rx/ry/rz 仅兜底/门闸历史；
   - 设计上仍需避免混用。
9. **首次安装星垂**：
   - 只零值；无自动评估；需要用户导入/拟合。
10. **数据来源/旧包**：
    - 老包无新时间字段、无指纹、无完整性字段；
    - 跨包比较必须区分旧新格式/纪元。

---

## 9. 测试、构建与发布

- 单元测试：`.\gradlew.bat :app:testDebugUnitTest`；
- 全量分析测试：`-PfullAnalysis=true --tests "*..."`；
- 当前快测已通过；
- 版本：0.9.98 工作区 + 审计修复，本文对应构建目标 0.9.99；
- 未连接手机：只构建 APK，下次安装；
- 未推送；公开仓库状态以实际 git 为准。

---

## 10. 下一次现场建议

1. 12 月同手机、同支架、同温度区间，拍 **3–5 组不同朝向纯星空包**；
2. 至少 1 组手眼外参包（转动 5–15°，停稳）；
3. 至少 1 组 HDR 月亮+行星同框；
4. 同一地点拍多历元，保持相机不动，间隔 ≥5–10 分钟；
5. 记录温度、安装状态、是否换支架；
6. 回来先：
   - 手眼外参 → 矩阵映射门闸；
   - 星垂工具评估/拟合；
   - 结果页联合解算；
   - 对比旧包，不跨纪元混拟。

---

## 11. 速查：调用矩阵

| 流程 | 外参 | 星垂 | IMU 重力 | 星图姿态 | GNSS 真值 |
|---|---|---|---|---|---|
| 采集质量/预览 | ❌ | ❌ | 仅预览探测 | 找星探测 | 仅等待/提示 |
| FieldAnalyzer 星光逐帧 | ✅ | ✅ | ✅ | ✅ | 仅校验 |
| FieldAnalyzer 星光融合 | ✅ | ✅（审计后） | ✅（审计后含 bias/map） | ✅ | 仅校验 |
| FieldAnalyzer 日月 | ✅ | ❌ | ✅ | ❌ | 需要 |
| FieldAnalyzer 两体 | ✅ 候选 | ❌ | ✅ 候选 | Wahba | 需要近似位置 |
| SessionJointAnalyzer 星光 | ✅ | ✅ | ✅ | ✅ | 真值 |
| SessionJointAnalyzer 日月 | ✅ | ❌ | ✅ | ❌ | 真值 |
| SessionJointAnalyzer HDR 三体 | ✅ | ❌ | ✅ | 粗姿态 | 真值用于候选 |
| ExtrinsicEstimator | 求解对象 | ❌ | ❌ | ✅ | ❌ |
| StarVerticalTool | ✅ | 求解对象 | ✅ | ✅ | 需要 |
| GNSS 完整性 | ❌ | ❌ | ❌ | ❌ | 监测对象 |

---

## 12. 关键公式

```text
时间修正：
  utcStart = anchorWall + offset - (anchorElapsed - sensorTimestamp)/1e6
  utcMid   = utcStart + exposure/2

重力：
  a' = map · (a - bias)
  upDev = normalize(mean(a'))
  upEst = normalize(M_dev · upDev)
  upCam = normalize(M_ext · upEst)

星垂：
  E = M_ext · M_dev
  upDev = normalize(E⁻¹ · upCam)
  upDev' = normalize(upDev + dt × upDev)
  upCam' = normalize(E · upDev')

星图位置：
  R_tod = P · R_camera_to_icrs
  z = normalize(R_tod · upCam')
  lon = atan2(z.y, z.x) - GAST
  lat = geodeticFromGeocentric(asin(z.z))

手眼：
  A = R_iᵀ · R_{i+1}
  B = ∫(gyro - bias)dt
  X = Wahba(axis(B) → axis(A))
  corr = X · M_devᵀ
```

---

## 13. 结论

当前应用的解算体系可以概括为：

```text
一条采集/存档主链
  + 四种现场观测量（星光、日月高度、两体、HDR 行星）
  + 一条结果页联合解算链
  + 三条设备标定链（外参/零偏/星垂）
  + 一条时间/GNSS 质量保障链
```

最需要继续收敛的不是再加算法，而是：

1. **纪元一致性**：同一套外参/星垂只适用于同一安装/温度状态；
2. **数据真值纯净**：GNSS 网络定位、旧包、镜像/拖尾数据不能混入；
3. **逐帧/融合/结果页统一**：同一套 bias/map/starVertical/时间/折射规则；
4. **联合标定流程**：新外参必须触发星垂重拟；
5. **可验证性**：每次改动都用独立留出集比较矩阵映射和位置，而不是只看单个角度。
