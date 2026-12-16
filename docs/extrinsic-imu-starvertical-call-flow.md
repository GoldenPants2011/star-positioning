# 外参 / IMU / 星垂调用时序与数据流

> 用途：给另一个会话做交叉比对，重点解释“为什么同一套 1.37° 外参在 12 月 7 日纯星空包上更准，但在 11 月历史数据上变差”。
>
> 代码基线：`47b623f` / `0.9.94-M2`（2026-12-07）。本文只记录现有实现，不提出代码修改。

## 0. 一句话摘要

当前实现里，**外参、加速度零偏、星垂不是同一条链路统一处理的**：

- 外参：`ExtrinsicConfig.applyTo()` 对“相机系天顶”做修正；
- 星垂：`StarVertical.correctUp()` 在**已经过外参修正的相机系 up** 上，再做一次设备系小旋转；
- 星垂只用于**星光逐帧定位**；不用于太阳/月亮高度、两体、水镜；
- 多帧星光融合又**没有**应用星垂；
- 手眼外参标定完全不用重力/星垂/GNSS，只用星图姿态 + 陀螺。

因此“换外参”会改变星垂的实际作用点，不能把外参和星垂当成两个独立可替换参数。

## 1. 坐标与参数定义

| 符号 | 含义 |
|---|---|
| `dev` | Android 设备坐标系 |
| `cam` | 相机坐标系（图像 x 右、y 下、z 前） |
| `ICRS` | J2000 天球坐标 |
| `TOD` | 真赤道真春分点 |
| `M_dev` | `DeviceFrame.cameraFromDevice(sensorOrientation)`：设备→相机 |
| `M_ext` | 外参修正矩阵，作用在相机系方向：`up_ext = normalize(M_ext · up_est)` |
| `dt` | `StarVertical` 的设备系小倾角旋转向量 |
| `bias` | 加速度计零偏，设备系 m/s² |
| `map` | 加速度计刻度/轴间串扰矩阵，可选 |
| `R` | 星图解算 rotation；`FieldAnalyzer` 约定为 camera→ICRS(J2000) |
| `R_tod` | `Precession.icrsToTod(jdTt) · R`，camera→TOD |

### 1.1 `ExtrinsicConfig.applyTo`

代码：`field/ExtrinsicConfig.kt`

存在完整矩阵 `m` 时：

```text
up_corrected = normalize(M · up)
```

否则用小角度近似：

```text
M = I + [r]×
up_corrected = normalize(M · up)
```

**注意**：它不区分这是“重力天顶”还是“任意方向”，只对传入的相机系单位向量做修正。

### 1.2 `StarVertical.correctUp`

代码：`field/StarVertical.kt`

```text
E = M_ext · M_dev
up_dev = normalize(E⁻¹ · up_cam)
up_dev' = normalize(up_dev + dt × up_dev)   # 小角度，非严格 Rodrigues
up_cam' = normalize(E · up_dev')
```

关键点：

- `StarVertical` **内部重新使用当前 `M_ext`**；
- 所以 `M_ext` 一变，`dt` 的作用方向和幅度也会变；
- 当前 5.68° 的 `dt` 是配合旧 3.99° 外参拟合的，不能直接套到 1.37° 外参上。

## 2. 时序基准

### 2.1 帧时间字段

| 字段 | 用途 |
|---|---|
| `meta.wallClockUtcMs` | 星历、GAST、太阳/月亮高度、真值比较 |
| `meta.sensorTimestampNs` | IMU 窗口锚点、手眼帧间陀螺积分 |
| `meta.elapsedRealtimeNs` | 没有 sensor timestamp 时的兜底锚点 |
| `meta.exposureNs` | 曝光长度；手眼静止判据、陀螺积分 |
| IMU `tNs` | 与 sensor timestamp 同一时间基（REALTIME） |
| GNSS `utc_ms` | 真值位置，不参与 IMU 对齐 |

### 2.2 重力估计的时间锚点

代码：`FieldAnalyzer.gravityAt()`

```text
anchor = anchorNs > 0 ? anchorNs
       : meta.sensorTimestampNs > 0 ? meta.sensorTimestampNs
       : meta.elapsedRealtimeNs

window = ±750 ms
near = imu.filter(|tNs - anchor| <= 750 ms)
```

- 至少 5 个样本，否则无效；
- 加速度先扣 `bias`，再乘 `map`；
- `GravityEstimator.estimate(accel, gyroMag, M_dev)`：
  - `up_dev = normalize(mean(accel))`
  - 静止判据：`magStd / meanMag < 0.015` 且 `gyroMean < 0.015 rad/s`
  - `up_est = normalize(M_dev · up_dev)`
- 最后 `extrinsic.applyTo(est.upCam)`；
- `sigmaDeg` 是样本相对均值的夹角 RMS，不是绝对精度。

## 3. 流程 A：星光逐帧定位（`FieldAnalyzer.analyze` 星光分支）

代码：`field/Analyzer.kt`

### 3.1 调用顺序

```text
for each frame:
  1. gravity = gravityAt(imu, meta, orientation,
                         extrinsic = M_ext,
                         accelBias = manifest bias 或 override,
                         accelMap = manifest map 或 override)
  2. detection = FrameAnalyzer.analyze(frame)
  3. plate = PlateSolver.solve(
         starCandidates,
         maxImageStars, matchToleranceDeg,
         upCam = gravity.upCam)          # 仅用于反解大气折射
  4. rotTod = Precession.icrsToTod(context.jdTt) · plate.rotation
  5. upForPos = starVertical.correctUp(
         gravity.upCam, M_ext, orientation)   # 星垂只在这里生效
  6. PositionSolver.solve(
         rotation = rotTod,
         upCam = upForPos,
         context = SkyContext.at(meta.wallClockUtcMs),
         gravitySigmaDeg = gravity.sigmaDeg,
         attitudeSigmaDeg = plate.attitudeSigmaDeg,
         timeUncertaintySec = 0.5)
```

### 3.2 `PositionSolver` 的用法

代码：`astro/Position.kt`

```text
z_tod = normalize(rotTod · upForPos)
δ = asin(z_tod.z)
α = atan2(z_tod.y, z_tod.x)
lon = α - GAST
lat = geodeticFromGeocentric(δ)
```

- 时间/GAST 来自 `meta.wallClockUtcMs`；
- 岁差/章动通过 `rotTod` 进入；
- 星垂只改变 `upForPos`，不改变星图 rotation。

### 3.3 关键点

- **外参先作用于重力 up，星垂后作用**；
- `starVertical` 为空时，直接用 `gravity.upCam`；
- `starVertical` 不参与 `plate.solve` 的折射修正；
- `gravity.sigmaDeg` 和 `plate.attitudeSigmaDeg` 只用于误差椭圆，不改变点估计。

## 4. 流程 B：星光多帧融合（`FieldAnalyzer` 融合段）

代码：`field/Analyzer.kt` 的多帧姿态融合段。

```text
1. 重新逐帧解 plate，收集 rotation；
2. QuaternionAverage.average(rotations, weights) → fused R；
3. gravityAt(firstMeta, ..., extrinsic = M_ext)；
4. PositionSolver.solve(
       rotation = fused,
       upCam = g.upCam,              # 注意：没有 StarVertical
       context = SkyContext.at(firstMeta.wallClockUtcMs),
       gravitySigmaDeg = g.sigmaDeg,
       attitudeSigmaDeg = 0.05°,
       timeUncertaintySec = 0.005)
```

### 4.1 与逐帧分支的不一致

- 逐帧：`upForPos = StarVertical.correctUp(...)`；
- 融合：`upCam = g.upCam`，**没有星垂**；
- 融合还会把多个不同时间的姿态平均，但只使用 `firstMeta` 的时间/重力。

这会导致：

- 同一包逐帧误差和融合误差可能方向不同；
- 若星垂修正较大，融合结果会系统性偏离逐帧结果；
- 12 月纯星空包出现的“逐帧约 4.8 km、融合 267 km”现象，可能与此有关，但尚未单独验证。

## 5. 流程 C：太阳/月亮高度（`FieldAnalyzer` 日月分支）

代码：`field/Analyzer.kt` 日月分支。

### 5.1 调用顺序

```text
gravity = gravityAt(imu, meta, orientation, extrinsic = M_ext, bias, map)
up = normalize(gravity.upCam)

center = 太阳盒均值 / 月亮 fitDisk
dir = normalize(cam.unproject(center.x, center.y))
altMeasured = asin(dot(dir, up))

site = GNSS truth
ephem = Moon.sunEphemerisAt / Moon.ephemerisAt
altEphemeris = Moon.altitudeRad(site, ephem, meta.wallClockUtcMs, gast)
```

### 5.2 关键点

- **不使用 `StarVertical`**；
- **不使用星图姿态**；
- 外参只通过 `gravityAt` 影响 `up`；
- 高度观测的误差主要来自重力天顶/外参/零偏，不是星垂；
- 若使用镜像，另有 `MirrorPair` 分支，但同样不使用星垂。

## 6. 流程 D：两体姿态（`FieldAnalyzer` 两体分支）

代码：`field/Analyzer.kt` 两体段；`astro/TwoBody.kt`

### 6.1 候选生成

```text
gravity = gravityAt(..., extrinsic = M_ext, bias, map)
up = normalize(gravity.upCam)

moonFit = Moon.fitDisk(...)
moonDir = cam.unproject(moon center)

for each planet:
    ephem = Planets.geocentric(...)
    sep = angle(moonEphem, planetEphem)
    planetAlt = Moon.altitudeRad(site, planetEphem, time, gast)

    # 用重力/天顶把行星像限制在两条镜像解上
    moonAlt = asin(dot(moonDir, up))
    moonExpAlt = Moon.altitudeRad(site, moonEphem, time, gast)
    satAltMeas = planetAlt + (moonAlt - moonExpAlt)

    # 在“角距=sep、预测高度=satAltMeas”的圆上找亮斑
    # SNR > 12σ 才接受
```

### 6.2 最终解算

```text
TwoBody.Obs(moon, camDir=moonDir, sigma 0.15°)
TwoBody.Obs(planet, camDir=bestDir, sigma 0.3°)
TwoBody.solve(obs)
```

- `TwoBody.solve` 内部用 Wahba 拟合 ENU→相机姿态；
- **不显式使用 `M_ext`**；外参只通过候选生成里的 `up` 影响“行星候选位置”；
- **不使用 `StarVertical`**；
- 如果调用方传入 `upCamHint`，`TwoBody.solve` 会额外约束天顶；当前 `Analyzer` 的调用没有传；
- `SessionJointAnalyzer.tryHdrPlanetFix` 的实验路径会传 `up`，但那是另一条代码。

### 6.3 重要限制

- 候选行星依赖 GNSS 真值（需要近似位置）；
- 两体单次观测退化，需要固定相机多历元或 ≥3 天体；
- 外参误差会改变候选预测，可能直接导致“选错亮斑”。

## 7. 流程 E：结果页联合解算（`SessionJointAnalyzer.extract`）

代码：`field/SessionJointAnalyzer.kt`

### 7.1 星光包

```text
kind = star
bias = AccelBiasStore.load(context)?.bias
map  = AccelBiasStore.loadMap(context)
analysis = FieldAnalyzer.analyze(
    reader,
    CatalogHolder.catalog(context),
    ExtrinsicConfig.load(context),
    starVertical,                        # 从设置/设备参数传入
    accelBiasOverride = bias,
    accelMapOverride = map)
```

然后：

```text
fixes = 所有有 fix + ellipse 的帧
fixObs = 中位 lat/lon + 中位椭圆 → JointSolver.FixObs
```

- 使用逐帧 fix，不使用融合 fix；
- `starVertical` 由调用方传入；结果页从设置读取；
- `ExtrinsicConfig.load` 优先内部文件，再外部文件。

### 7.2 太阳/月亮包

```text
extrinsic = ExtrinsicConfig.load(context)
AccelBiasStore.load(context)?.let { FieldAnalyzer.accelBias = it.bias }

for each frame:
    gravity = gravityAt(imu, meta, orientation, extrinsic = extrinsic)
    up = gravity.upCam
    dir = cam.unproject(center)
    alt = asin(dot(dir, up))
    obs += JointSolver.AltObs(...)
```

- **没有传 starVertical**；
- 加速度零偏通过全局 `FieldAnalyzer.accelBias` 生效；
- 日月提取只使用短曝光帧（HDR 长帧跳过）。

### 7.3 HDR 行星三体（实验性）

`tryHdrPlanetFix`：

```text
truth = GNSS
LST = GAST + 经度
observer = R_earth · fromRaDec(LST, lat)
moonTopo = normalize(moonGeo - observer)
upIcr = fromRaDec(LST, lat)

rotation = 用 (moonTopo, upCam, upIcr) 构造粗姿态
planetPixel = project(rotation⁻¹ · planetICRS)
candidate = nearest detection

TwoBody.solve(obs, upCam)   # 带 up 约束
```

- 使用现有 IMU/外参的 `up`；
- 使用 GNSS 真值定位候选（真值不作为最终解算约束）；
- 不使用 `StarVertical`。

## 8. 流程 F：手眼外参标定（`ExtrinsicEstimator`）

代码：`field/ExtrinsicEstimator.kt`

### 8.1 调用顺序

```text
for each frame:
    expEnd = sensorTimestampNs + exposureNs
    expRows = IMU rows in [sensorTimestampNs, expEnd]
    expGyro = mean(|gyro|)
    if expGyro > 0.02 rad/s: 剔除（曝光期间在动）

    plate = PlateSolver.solve(...)       # 不传 upCam
    solved += (meta, plate.rotation)

for adjacent solved frames:
    A = R_iᵀ · R_{i+1}
    B = HandEye.integrateGyroDebiased(
            imu,
            m0.sensorTimestampNs,
            m1.sensorTimestampNs,
            m0.exposureNs)
    pairs += (A, B)

X = HandEye.solve(pairs)                 # AX = XB
corr = X · DeviceFrame.cameraFromDevice(orientation)ᵀ
config = (rx, ry, rz) = rotationVector(corr)
```

### 8.2 关键点

- **完全不用重力、外参、星垂、GNSS**；
- 只用星图 rotation + 陀螺积分；
- 陀螺 bias 用每帧曝光前 60% 窗口估计，再对两帧 bias 取平均；
- 帧间转动中位数要求 ≥3°；
- 转轴最大夹角要求 ≥15°；
- 帧对残差 >4° 会迭代剔除；
- 解出的修正 >15° 直接拒绝；
- 不会自动考虑当前已有外参；`corr` 是相对“离散安装朝向”的**绝对修正**。

### 8.3 App 内自动写入

`FieldSessionController` 打包完成后，若开启“估计外参”：

```text
est = ExtrinsicEstimator.estimate(reader)
if est.config != null:
    cur = ExtrinsicConfig.load(context)
    diffDeg = |rotationVector(exp(cfg.r - cur.r))|
    if diffDeg > 3°: 不写入，只提示
    else: 写入 filesDir/extrinsic.json
```

这意味着：

- 手眼链路可以直接从星空标定包得到外参；
- 不能用旧的 `angleDeg` 直接比较：旧显示 3.99°，矩阵 trace 纯旋转约 4.89°，`rx/ry/rz` 模长约 5.64°；新口径为矩阵映射最大差，当前约 **5.67°**。
- 自动安全闸已改为矩阵映射最大差：两者约 **6.73°**，**>3° 会被拦住，不会自动写入**。
- 矩阵映射差中位约 **5.8°**、最大约 **6.7°**，不是 2–3° 的小差异。
- 是否写入还取决于采集时是否勾选“估计外参”。

## 9. 流程 G：现场采集与设备参数记录

代码：`FieldSessionController.startCapture()` 与 manifest 写入。

每帧/每包记录：

- `accel_bias_mg`：采集时读取的 `AccelBiasStore`；
- `accel_map`：可选；
- `gnss_truth`：仅本次实时定位，不用 last-known 冒充；
- `device_to_camera`：离散朝向说明；
- `clock`：时间同步状态；
- `frames[].sensor_timestamp_ns / wall_clock_utc_ms / exposure_ns`。

**APK 不内置逐台外参/星垂/零偏**；升级安装保留设备文件。

## 10. 1.37° 外参为何在这个包更准：需要交叉比对的点

### 10.1 已观测事实

12 月 7 日数据：

```text
并行 ext 包 → ExtrinsicEstimator → 1.37°（7 帧对，中位转动 31.4°）
12 月纯星空包：
    当前 3.99° + 当前星垂：中位 51.0 km
    新 1.37° + 当前星垂：中位 4.8 km
```

11 月历史星光：

```text
当前 3.99° + 当前星垂：中位 32.9 km
新 1.37° + 当前星垂：中位 136.1 km
新 1.37° + 星垂置零：105.6 km
```

### 10.2 最可疑的调用差异

按优先级：

1. **星垂与外参强耦合**
   - `StarVertical.correctUp` 内部使用当前 `M_ext`；
   - 换外参后，同一个 `dt` 不再是原来的修正；
   - 当前 5.68° 星垂不是为 1.37° 外参拟合的。

2. **手眼外参和“重力外参”不是同一个物理量**
   - `ExtrinsicEstimator` 用星图姿态 + 陀螺，不用重力；
   - 它得到的是相机↔IMU 的旋转，但 IMU 的**绝对倾斜**还受加速度零偏/温漂影响；
   - 温度变化可能改变零偏，从而改变“重力外参”的有效值，而不会改变手眼旋转。

3. **不同纪元/不同相机状态**
   - 11 月数据与 12 月数据可能不是同一安装/温度状态；
   - 并行 App 的 ext 包与主 App 的 star 包之间也存在跨 App 坐标系约定风险；
   - 需要检查 `sensorOrientation`、RAW 翻转、帧时间基是否一致。

4. **两条分支的星垂使用不一致**
   - 逐帧星光用星垂；
   - 多帧融合不用星垂；
   - 结果页用逐帧中位，所以结果页和融合报告可能给出不同结论。

5. **IMU 锚点/曝光窗口差异**
   - 重力用曝光开始 ±750 ms；
   - 手眼静止判据用整段曝光；
   - 两者对“同一帧是否静止”的判定可能不同。

### 10.3 建议交叉比对时逐项确认

- [ ] 两个包是否同一 `camera.used_camera_id`、同一内参、同一 `sensorOrientation`；
- [ ] `ExtrinsicConfig.load` 实际读的是内部还是外部文件；
- [ ] 分析时 `starVertical` 是否非空，值来自哪里；
- [ ] `accel_bias_mg` 是包内记录、override 还是全局静态；
- [ ] 帧的 `sensorTimestampNs` / `wallClockUtcMs` 是否一致、时钟是否 stale；
- [ ] 手眼包与验证包是否同一纪元/温度/安装；
- [ ] 逐帧 fix 与融合 fix 是否被混用；
- [ ] `TwoBody` 候选生成使用的是 `up` 还是星图姿态；
- [ ] 结果页星包是否使用 `starVertical`，日月包是否没有使用；
- [ ] 是否把 11 月和 12 月数据混在同一拟合集。

## 11. 速查表：谁用了什么

| 流程 | 外参 | IMU 重力 | 星垂 | 星图姿态 | GNSS | 备注 |
|---|---|---|---|---|---|---|
| `FieldAnalyzer` 星光逐帧 | ✅ | ✅ ±750 ms | ✅ | ✅ | 仅真值 | 星垂最后作用于 up |
| `FieldAnalyzer` 星光融合 | ✅ | ✅ first frame | ❌ | ✅ | 仅真值 | 融合不用星垂 |
| `FieldAnalyzer` 太阳/月亮 | ✅ | ✅ | ❌ | ❌ | 仅真值 | 只算高度 |
| `FieldAnalyzer` 两体 | ✅ 仅候选 | ✅ 仅候选 | ❌ | ❌（Wahba） | ✅ 需要近似位置 | 候选依赖 up |
| `SessionJointAnalyzer` 星光 | ✅ | ✅ | ✅ | ✅ | 真值 | 逐帧中位 → FixObs |
| `SessionJointAnalyzer` 日月 | ✅ | ✅ | ❌ | ❌ | 真值 | 短曝光帧 |
| `SessionJointAnalyzer` HDR 三体 | ✅ | ✅ | ❌ | 粗姿态 | 真值用于候选 | 实验性 |
| `ExtrinsicEstimator` | ❌ | ❌ | ❌ | ✅ | ❌ | 星图+陀螺手眼 |
| 现场采集自动写外参 | 当前值比较 | ❌ | ❌ | ✅ | ❌ | >3° 不写 |

## 12. 结论

- 1.37° 在 12 月 7 日包上更准，**不能简单归因于“外参更准”**；
- 它同时改变了星垂的作用效果，且当前星垂不是为新外参拟合的；
- 11 月/12 月数据不能混拟；
- 下一步应该用 12 月同支架、同温度区间、不同朝向的纯星空包，**固定一个新纪元**，分别重拟：
  1. 手眼外参（不依赖重力）；
  2. 星垂（固定新外参后）；
  3. 零偏（同温度下六位置）；
- 验证时必须区分：逐帧 fix、融合 fix、结果页 FixObs、两体 FixObs 是四条不同路径。

## 13. 时间基准复核（2026-12-07）

### 13.1 关键结论

- 12 月纯星空包 `star-032316`：`clock.uncertainty_ms ≈ 0.50 s`，`stale=false`；
  帧时间与 GNSS 记录区间一致，时间误差对位置的影响约 0.002° 量级，不能解释 51→4.8 km。
- 11 月星光包（如 `20261120-034851`）：`clock.uncertainty_ms ≈ 10 ms`，`stale=false`；
  帧时间同样落在 GNSS 记录区间内，时间误差可忽略。
- 12 月并行 ext 包 `ext-032514`：`clock.uncertainty_ms=30000`、`stale=true`、`last_sync_utc_ms=0`；
  但它只用于**手眼标定**，手眼不使用帧 UTC/星历，因此不影响 1.37° 的求解。
- 因此：**没有证据表明 51→4.8 km 或 32.9→136.1 km 的差异来自帧时间/UTC 偏差**；
  时间基准仍需在正式写配置前复核，但不是当前主要解释。

### 13.2 关于 NTP

本工程 `NtpClient` 只把 offset 记录到 `ClockMonitor`，**没有修改系统时钟，也没有把 offset 应用到 `frames[].wall_clock_utc_ms`**。
`FieldAnalyzer` / `SessionJointAnalyzer` 使用的是原始 `meta.wallClockUtcMs`。

因此：

- 若设备系统时间本身准确（auto_time/网络），问题不大；
- 若系统时间偏差数十秒，所有星历/位置都会偏，且不同包可能偏得不一样；
- 正式标定前应比较 `frames[].wall_clock_utc_ms` 与 `gnss_truth.utc_ms` / GNSS CSV 覆盖区间，必要时用 GNSS UTC 或 NTP offset 修正后再分析。

## 14. 星垂首次安装/离线状态的评估与写入

### 14.1 首次安装

`MainActivity` 启动时调用：

```text
DeviceParams.ensureInitialized(context)
```

它只检查文件是否存在；若私有目录和外部目录都没有 `star-vertical.json`，写入：

```json
{"dt_deg":[0.0,0.0,0.0],"note":"首次安装置零（未标定）","source":"default-zero"}
```

**它不评估星垂**：

- 不读取采集包；
- 不需要 GNSS/网络；
- 不拟合；
- 只是创建“零修正、未标定”的占位文件。

UI 会显示：

```text
星垂修正：开 · 0.00°（未标定/首次置零）
```

结果页仍会“启用星垂”设置，但实际读取到的是零值文件，等价于不做星垂修正。

### 14.2 离线状态下能否自动评估并写入？

当前 **没有** App 内的星垂自动标定/写入流程。

- 星光路径使用 `DeviceParams.starVertical(context)` 读取现有文件；
- 结果页/离线分析只**使用**它，不拟合、不写回；
- 现有 5.68° 的星垂来自离线测试拟合（`VerticalCeilingTest` / `VerticalRevalidateTest` 等），再通过外部/私有文件写入；
- 手眼标定只写 `extrinsic.json`，不会写 `star-vertical.json`；
- 因此首次离线安装后，星垂会一直保持 0.00°，不会自动变准。

### 14.3 文件查找顺序的坑

```text
starVertical(context):
  1. filesDir/star-vertical.json      ← 私有
  2. getExternalFilesDir()/star-vertical.json  ← 外部
```

`ensureInitialized` 会在私有目录写零值文件。  
所以如果之后只 `adb push` 一个外部 `star-vertical.json`，**私有零值仍优先，外部文件会被忽略**。

要让外部拟合值生效，必须：

- 删除私有 `star-vertical.json`；或
- 通过可写私有目录的调试流程写入私有文件；或
- 在 App 内增加“导入/标定星垂”功能（当前没有）。

同理，`extrinsic.json` 也是私有优先；外部推送不一定生效。
