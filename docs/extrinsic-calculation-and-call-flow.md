# 外参：从估计、读取到每次使用

> 代码基线：`0.9.97-M2` 工作区（含未推送的时间/GNSS 改动）。
> 目的：把“外参是怎么算出来的、存哪里、每次解算在哪里被调用、调用了多少次”按单步展开，供逐项核对。
> 本文不修改代码。

---

## 0. 一句话总览

当前外参不是运行中在线估计的，而是：

```text
离线/标定阶段估计一个相机↔IMU 小旋转
        ↓
写成 ExtrinsicConfig（rx/ry/rz，可选 3×3 m）
        ↓
运行时读 filesDir/extrinsic.json（或外部目录）
        ↓
在 FieldAnalyzer.gravityAt() 里对“相机系重力天顶”作用一次
        ↓
星图 / 日月 / 两体 / 结果页各自使用这个修正后的 up
```

关键点：

- **外参作用在相机系的天顶向量上**，不是作用在星图 rotation 上；
- 运行时 `gravityAt` 里作用一次；调用方不得再乘一次；
- 星垂是在外参之后、仅星光路径再作用一次；
- `ExtrinsicEstimator` 的手眼标定**不使用重力、星垂、GNSS**；
- 当前配置带 `m` 矩阵，界面 `angleDeg` 已改为“矩阵作用到相机方向上的最大夹角”，约 **5.67°**；
  旧的 `acos((trace)/3)` 会给 3.99°，`trace` 纯旋转角约 4.89°，`rx/ry/rz` 模长约 5.64°，三者不能混用。

---

## 1. 坐标系与符号

| 符号 | 含义 |
|---|---|
| `dev` | Android 设备坐标系：X 右、Y 上、Z 指向屏幕外（朝用户） |
| `cam` | Camera2 相机坐标系：X 右、Y 下、Z 指向景物 |
| `ICRS` | J2000 天球坐标 |
| `TOD` | 真赤道、真春分点 |
| `M_dev` | `DeviceFrame.cameraFromDevice(sensorOrientation)`，设备→相机 |
| `M_ext` | 外参修正矩阵/小旋转，作用在相机系方向 |
| `R` | 星图解算的 rotation，约定为 camera→ICRS(J2000) |
| `R_tod` | `Precession.icrsToTod(jdTt) · R`，camera→TOD |
| `b` | 加速度计零偏（设备系） |
| `S` | 加速度计刻度/轴间矩阵（可选） |
| `dt` | 星垂的设备系小倾角 |

### 1.1 当前设备的 `M_dev`

后置相机 `sensorOrientation=90`：

```text
M_dev = [
  [ 0, -1,  0],
  [-1,  0,  0],
  [ 0,  0, -1]
]
```

这个矩阵非常关键。历史问题中“原始传感器帧 vs 已转正画面”差一个滚转，就是这里造成的。

---

## 2. 外参的表示

### 2.1 两种形式

`ExtrinsicConfig` 支持：

1. 小旋转向量：

```text
rx, ry, rz          单位 rad
up_corrected = normalize((I + [r]×) · up)
```

2. 完整 3×3 矩阵（优先）：

```text
m = [m0..m8]        行优先
up_corrected = normalize(M · up)
```

`applyTo` 的实际代码：

```kotlin
if (m != null) {
    return unit(apply(m, up))
}
val mat = [
  [1, -rz, ry],
  [rz, 1, -rx],
  [-ry, rx, 1],
]
return unit(apply(mat, up))
```

注意：

- `m` 不保证严格正交旋转；它可以吸收刻度/轴间串扰；
- 因此 `m` 的“角度”不能直接用 `acos((trace−1)/2)` 或小旋转模长简单比较。

### 2.2 当前配置

`config/extrinsic.json`：

```text
rx = -0.00174
ry =  0.02681
rz = -0.09471

m = [0.9960206420637016, 0.09406802450023957, 0.026658446736853858,
     -0.09512199617683142, 0.9959788511588159, 1.7395982749753014E-4,
     -0.026899561824433225, -0.0033098052794361503, 1.0007228372309471]

source = two-body-refit-20261121
note   = 六位置零偏 + 两体天顶重拟，旧 2.81° → 4.89°
```

实际应用时：

- `applyTo` 使用 `m`；
- `rx/ry/rz` 只用于自动标定安全闸的差异比较；
- 旧界面的 `angleDeg=3.99°` 使用 `acos((m0+m4+m8)/3)`，不是纯旋转角；
- 按矩阵 trace 的纯旋转角约 **4.89°**；
- `rx/ry/rz` 的模长约 **5.64°**；
- 新的统一口径是矩阵映射最大差，约 **5.67°**。

这三个数不一致，是后续比较外参时必须先统一表示的原因。

### 2.3 手眼候选 1.37°

`ext-032514` 手眼结果：

```text
rx = -0.00709828928340311
ry = -0.018957166805805004
rz =  0.012798485075147843
|r| = 1.372°
source = app-handeye
m = null
```

与当前配置比较：

```text
当前 rx/ry/rz 向量：norm ≈ 5.64°
手眼候选：          norm = 1.37°
两者 rx/ry/rz 差：  ≈ 6.70°

矩阵作用到天顶方向的实际映射差：
  中位 ≈ 5.8°
  最大 ≈ 6.7°
```

所以：**这不是 2.6° 的小修正，而是约 6° 的矩阵替换。**

### 2.4 自动写入门闸的真实行为

`FieldSessionController` 自动写外参时：

```text
diffDeg = |rotationVector(exp(cfg.rx - cur.rx,
                              cfg.ry - cur.ry,
                              cfg.rz - cur.rz))|
if (cur != null && diffDeg > 3.0) → 不写入
else → 写 filesDir/extrinsic.json
```

因此：

- 当前配置与手眼 1.37° 的矩阵映射最大差约 6.73°（旧的 rx 差约 6.70°）；
- **6.73 > 3.0，新矩阵门闸会拦住，不会自动写入**；
- 但门闸比较的是 `rx/ry/rz`，不是 `m` 的实际映射；如果两者 `rx/ry/rz` 接近但 `m` 差很大，门闸可能失效。

---

## 3. 外参文件的读取顺序

`ExtrinsicConfig.load(context)`：

```text
1. context.filesDir/extrinsic.json        ← 私有，优先
2. context.getExternalFilesDir(null)/extrinsic.json
3. 没有文件 → null（不做修正）
```

首次安装：

`MainActivity` 调用 `DeviceParams.ensureInitialized()`：

- 若私有/外部都没有 `extrinsic.json`，写一个 **单位矩阵零值**：

```json
{"rx":0,"ry":0,"rz":0,"m":[1,0,0,0,1,0,0,0,1],"source":"default-zero"}
```

- 不评估、不从 APK assets 读取任何机器值；
- 升级安装不覆盖已有文件。

APK 本身不内置逐台外参；所以“同一版本 APK 在不同手机”会有不同外参（或零值）。

---

## 4. 运行时第一步：重力天顶

所有使用外参的路径最终都经过 `FieldAnalyzer.gravityAt()`。

### Step 4.1 选择时间锚点

```text
anchor =
  anchorNs > 0 ? anchorNs
  : meta.sensorTimestampNs > 0 ? meta.sensorTimestampNs
  : meta.elapsedRealtimeNs
```

- 优先曝光**开始**时刻（SENSOR_TIMESTAMP，REALTIME 基准）；
- 不用拍完/保存时刻，否则 1 s 曝光会引入约 1 s 手持误差。

### Step 4.2 截取 IMU 窗口

```text
windowNs = 750_000_000
near = imu.filter { |tNs - anchor| <= 750 ms }
```

- 窗口共 ±0.75 s；
- 少于 5 个样本 → 返回无效 `GravityEstimate`；
- 没有有效的重力时，后续大多数路径会跳过该帧或报错。

### Step 4.3 扣零偏 / 应用刻度矩阵

对每个加速度样本：

```text
a_corr = a_raw - bias
if (accelMap != null) a_corr = S · a_corr
```

优先级：

```text
manifest.accelBiasMg（新包记录）
  > 调用方 accelBiasOverride（旧包兜底）
  > FieldAnalyzer.accelBias 全局静态
```

manifest 的 `accel_map` 同理。

### Step 4.4 估计设备系重力

```text
up_dev = normalize(mean(a_corr))
```

静止判据：

```text
magStd / meanMag < 0.015
gyroMean < 0.015 rad/s
```

- 静止 → `isStatic=true`，`valid=true`（且样本≥5）；
- 非静止 → 有效标志为 false；
- `sigmaDeg` 是样本相对均值的夹角 RMS，不是绝对精度。

### Step 4.5 设备→相机

```text
up_est = normalize(M_dev · up_dev)
```

`M_dev` 来自 `sensorOrientation`；元数据错了，后面全错。

### Step 4.6 应用外参（唯一一次）

```text
up_cam =
  if (extrinsic == null) up_est
  else normalize(M_ext · up_est)
```

返回 `GravityEstimate(upCam, sigmaDeg, isStatic, samples)`。

**从这里开始，`upCam` 已经含外参。** 所有调用方直接使用，不得再次 `applyTo`。

---

## 5. 星光路径：外参 + 星垂 + 星图姿态

`FieldAnalyzer.analyze()` 的星光分支。

### Step 5.1 得到已含外参的重力天顶

```text
gravity = gravityAt(imu, meta, orientation,
                    extrinsic = M_ext,
                    accelBias = ...,
                    accelMap = ...)
if (!gravity.valid) → 该帧失败/跳过
```

### Step 5.2 星点检测与星图识别

```text
detection = FrameAnalyzer.analyze(lum, w, h, thresholdSigma)
plate = PlateSolver.solve(
            starCandidates,
            maxImageStars,
            matchToleranceDeg,
            upCam = gravity.upCam)  // 只用于折射反解
```

- 自动阈值阶梯：7σ → 5.5σ → 4σ → 9σ；
- 至少 4/5 颗匹配（广角/主摄门限不同）；
- 输出 `plate.rotation`（camera→ICRS）和 `attitudeSigmaDeg`。

### Step 5.3 星垂（只在这里）

```text
upForPos =
  if (starVertical != null)
      starVertical.correctUp(gravity.upCam, M_ext, orientation)
  else
      gravity.upCam
```

`correctUp` 内部：

```text
E = M_ext · M_dev
up_dev = normalize(E⁻¹ · up_cam)
up_dev' = normalize(up_dev + dt × up_dev)
up_cam' = normalize(E · up_dev')
```

所以：

- 星垂使用当前 `M_ext`；
- 外参一变，5.68° 星垂的作用也变；
- 星垂是**设备系**小倾角，外参是**相机系**方向修正，两者不是同一层。

### Step 5.4 岁差/章动

```text
R_tod = Precession.icrsToTod(context.jdTt) · plate.rotation
```

`PlateSolver` 的 rotation 是 ICRS/J2000；`PositionSolver` 的经度公式要 TOD，因此要左乘岁差/章动。

### Step 5.5 位置解算

```text
z = normalize(R_tod · upForPos)
δ = asin(z.z)
α = atan2(z.y, z.x)
lon = α - GAST
lat = geodeticFromGeocentric(δ)
```

误差椭圆：

```text
σ_angle = sqrt(gravitySigma² + attitudeSigma²)
σ_NS = σ_angle · 111320 m
σ_EW = sqrt(σ_NS² + (timeUncertaintySec · 465.1)²) / cosLat
95% 半长轴 = 2.4477 · max(σ_NS,σ_EW)
```

### Step 5.6 星图路径的关键调用点

- 外参：只在 `gravityAt` 内；
- 星垂：只在 `upForPos`；
- 不再对 `plate.rotation` 乘外参；
- 不再对最终 fix 做外参修正。

---

## 6. 太阳/月亮路径：外参用、星垂不用

`FieldAnalyzer` 日月分支 / `SessionJointAnalyzer` 日月提取。

### Step 6.1 重力

```text
gravity = gravityAt(..., extrinsic = M_ext, ...)
up = normalize(gravity.upCam)
```

### Step 6.2 图像中心

- 太阳：和背景做匹配滤波，找日面中心；
- 月亮：`Moon.fitDisk` 找月面中心/半径。

### Step 6.3 高度

```text
dir = normalize(cam.unproject(cx, cy))
altMeasured = asin(dot(dir, up))
```

### Step 6.4 与星历比较

```text
site = GNSS truth
ephem = sunEphemerisAt / Moon.ephemerisAt
altEphemeris = Moon.altitudeRad(site, ephem, frameUtc, gast)
```

### Step 6.5 关键区别

- 不使用 `StarVertical`；
- 不使用星图 rotation；
- 外参只通过 `up` 影响高度；
- 星垂 5.68° 如果误用到日月，会造成 5°+ 的系统高度偏差。

---

## 7. 两体姿态：外参只影响候选，不进入最终解

`FieldAnalyzer` 两体分支。

### Step 7.1 候选生成

```text
gravity = gravityAt(..., extrinsic = M_ext, ...)
up = gravity.upCam

moonFit = Moon.fitDisk(...)
moonDir = cam.unproject(moon center)

planetAlt = Moon.altitudeRad(site, planetEphem, time, gast)
moonAltMeas = asin(dot(moonDir, up))
moonAltExp = Moon.altitudeRad(site, moonEphem, time, gast)

predictedPlanetAlt = planetAlt + (moonAltMeas - moonAltExp)
```

然后在“与月亮角距=sep、高度=predictedPlanetAlt”的圆上搜索亮斑。

- 外参通过 `up` 改变候选位置；
- 如果外参错 6°，候选可能落到完全不同的亮斑。

### Step 7.2 最终两体解

```text
TwoBody.Obs(moon utc/gast/ra/dec/dist/camDir, sigma=0.15°)
TwoBody.Obs(planet ... sigma=0.3°)
TwoBody.solve(obs)
```

`TwoBody.solve`：

- 用 Wahba 拟合 ENU→相机姿态；
- **不显式使用 `M_ext`**；
- `Analyzer` 当前调用**不传 `upCamHint`**；
- 所以外参只通过“选到哪个候选”间接影响结果。

### Step 7.3 另一条实验路径

`SessionJointAnalyzer.tryHdrPlanetFix` 会：

- 用月亮中心 + 重力 up + 站心月亮方向构造粗姿态；
- 对行星做像素投影、找最近检测；
- 调 `TwoBody.solve(obs, upCam)` 带 up 约束；
- 这条路径才使用外参/IMU 较多，但仍是实验性。

---

## 8. 结果页 `SessionJointAnalyzer`

### 8.1 星光包

```text
bias = AccelBiasStore.load(context)?.bias
map  = AccelBiasStore.loadMap(context)
analysis = FieldAnalyzer.analyze(
    reader,
    catalog,
    ExtrinsicConfig.load(context),
    starVertical,
    accelBiasOverride = bias,
    accelMapOverride = map)
```

然后：

```text
每个成功帧的 fix + 95% 椭圆
→ 中位 lat/lon
→ JointSolver.FixObs
```

- 星垂由结果页设置传入；
- 外参仍只在 `gravityAt` 内作用一次；
- 多帧融合 fix 不是结果页使用的 fix（结果页用逐帧中位）。

### 8.2 日月包

```text
extrinsic = ExtrinsicConfig.load(context)
AccelBiasStore.load(context)?.let { FieldAnalyzer.accelBias = it.bias }

每帧：
    gravity = gravityAt(..., extrinsic = extrinsic)
    up = gravity.upCam
    dir = cam.unproject(center)
    alt = asin(dot(dir, up))
```

- 不使用星垂；
- HDR 长曝光帧跳过。

### 8.3 联合解算

`JointSolver` 只收到：

- 星光的 `FixObs`；
- 日月的 `AltObs(utcMillis, apparentAltRad, sigma)`；
- 每条观测已经由上述路径算好。

`JointSolver` **不再读取外参**。

---

## 9. 手眼外参估计（`ExtrinsicEstimator`）

这是 App 自动外参标定链路的完整单步。

### Step 9.1 前置条件

输入一个采集包：

```text
metas = frameMetas()
if (metas.size < 3) → 失败
intrinsics 必须存在
imu = readImu()
orientation = camera.sensorOrientation
```

### Step 9.2 逐帧静止过滤

```text
expEnd = sensorTimestampNs + exposureNs
expRows = IMU rows ∈ [sensorTimestampNs, expEnd]
expGyro = mean(|gyro|)
if (expGyro > 0.02 rad/s) → 剔除（曝光期间在动）
```

阈值约 1.1°/s。

### Step 9.3 逐帧星图解算

```text
for thr in [9σ, 7σ, 5.5σ, 4σ, 9σ]:
    det = FrameAnalyzer.analyze(...)
    starLike = det.detections.filter(StarSolveParams.accept)
    plate = PlateSolver.solve(
        starLike,
        maxImageStars = StarSolveParams.maxImageStars(cam),
        matchToleranceDeg = StarSolveParams.matchToleranceDeg(cam))
    if plate.matchedStars >= 4:
        solved += (meta, plate.rotation)
        break
```

注意：

- 这里**不传 upCam**，不使用重力/折射；
- 不使用外参；
- 不使用星垂；
- 不使用 GNSS。

### Step 9.4 构造相邻帧对

```text
A = R_iᵀ · R_{i+1}
B = HandEye.integrateGyroDebiased(
        imu,
        t0 = meta_i.sensorTimestampNs,
        t1 = meta_i+1.sensorTimestampNs,
        exposureNs = meta_i.exposureNs)
```

`integrateGyroDebiased`：

```text
win = clamp(exposureNs, 100 ms, 1 s) × 0.6

bias0 = mean(gyro in [t0, t0+win])
bias1 = mean(gyro in [t1, t1+win])
bias  = (bias0+bias1)/2

for rows in [t0,t1] sorted by t:
    trapezoid integrate (gyro - bias) dt
B = Rodrigues.exp(integral)
```

- 每个 bias 窗口至少 5 个样本；
- 帧间区间至少 3 个样本；
- 没有足够样本 → 该帧对丢弃。

### Step 9.5 基本门限

```text
if (solved.size < 3) → 失败
pairs.size < 4 → 失败
median(|A|) < 3° → 失败
```

### Step 9.6 转轴多样性

```text
axes = 每个 A 的旋转向量单位方向
axisSpread = max(两两轴夹角)
if (axes.size >= 2 && axisSpread < 15°) → 失败
```

只绕一个轴转（例如只有左右 pan）→ 手眼无解。

### Step 9.7 手眼求解

`HandEye.solve(pairs)`：

```text
对每对：
    va = rotationVector(A)
    vb = rotationVector(B)
    如果 |va| 或 |vb| < 0.5°：跳过
    a_i = va / |va|      // 星图轴
    b_i = vb / |vb|      // 陀螺轴
Wahba(b, a) → X        // 最小化 Σ|X·b_i - a_i|²
```

注意：它只用**旋转轴方向**，不直接用角度大小；角速度尺度由陀螺积分保证。

### Step 9.8 帧对鲁棒剔除

```text
repeat 4:
    X = HandEye.solve(use)
    residuals = 每对 |rotationVector(predᵀ·A)|
    worst = max(residuals)
    if worst <= 4°: break
    if use.size <= 3: break
    去掉 worst 那一对
```

### Step 9.9 转成相机↔设备修正

```text
x0 = DeviceFrame.cameraFromDevice(orientation)
corr = X · x0ᵀ
rv = rotationVector(corr)
angleDeg = |rv|
```

- `angleDeg > 15°` → 拒绝；
- 否则生成：

```text
ExtrinsicConfig(
    rx = rv.x,
    ry = rv.y,
    rz = rv.z,
    source = "app-handeye",
    note = "App 自标定 ...",
    m = null)
```

### Step 9.10 自动写入

`FieldSessionController` 在打包后：

```text
if (spec.estimateExtrinsic) {
    est = ExtrinsicEstimator.estimate(reader)
    if (est.config != null) {
        cur = ExtrinsicConfig.load(context)
        diff = |rv(exp(cfg.r - cur.r))|
        if (cur != null && diff > 3°) {
            不写入，只显示“差异过大”
        } else {
            写 filesDir/extrinsic.json
        }
    }
}
```

- 手眼输出是**相对离散安装朝向 x0 的绝对修正**，不是“相对当前配置的增量”；
- 安全闸用 `rx/ry/rz` 差，不是 `m` 的实际映射差；
- 当前配置带 `m` 时，这个门闸可能低估/高估真实变化。

---

## 10. 两体/天顶重拟外参（历史路径）

当前手机配置的 `source=two-body-refit-20261121` 来自这条离线路径，不是 App 手眼。

### Step 10.1 数据

需要同一机位、同一镜头、固定三脚架的：

- 短曝光月亮帧（月亮中心）；
- 长曝光行星帧（土星/木星/金星点源）。

### Step 10.2 月亮方向

```text
moonFit = Moon.fitDisk(短帧)
moonDir = normalize(cam.unproject(moonFit.cx, moonFit.cy))
```

### Step 10.3 行星方向

```text
planetEphem = Planets.geocentric(body, frameUtc)
moonEphem   = Moon.ephemerisAt(frameUtc)

角距门限 + 高度门限：
    sepMeasured ≈ sepEphem
    altMeasured ≈ planetAlt
→ 选亮斑作为 planetDir
```

### Step 10.4 两体天顶

```text
moonENU = ENU(Moon.altitudeRad, Moon.azimuthRad)
planetENU = ENU(planetAlt, planetAz)
R = Wahba([moonENU, planetENU], [moonDir, planetDir])
upTrue = R · [0,0,1]          // 独立于重力的天顶
upImu  = gravityAt(...).upCam // 当前外参下的 IMU 天顶
```

### Step 10.5 拟合外参修正

```text
Δ = Wahba(upImuList, upTrueList)
```

- `Δ` 是相机系里需要施加在“IMU 天顶”上的修正；
- 合成到当前外参：

```text
M_new = Δ · M_cur
```

- 用独立留出集（太阳/月亮包）比较高度残差，决定是否采纳。

### Step 10.6 当前配置的来源

`config/extrinsic.json` 备注：

```text
2026-11-21 六位置零偏 + 两体天顶重拟
旧 2.81° → 4.89°
留出集太阳高度残差 |mean| 1.17° → 0.49°
```

后续复核：

- `ExtrinsicRefitValidateTest` 再拟合额外 Δ=1.79° → 合成 5.11°；
- 但留出集 |mean| 从 0.607° 变 0.884°；
- 所以**没有采纳**，继续使用当前矩阵配置（新界面显示约 5.67°）。

---

## 11. 1.37° 手眼候选的实测差异

12 月 7 日：

```text
ext-032514 手眼包 → 1.37°（7 帧对，中位转动 31.4°）
```

对 12 月纯星空包：

```text
当前矩阵配置：单帧中位 51.0 km
1.37° 手眼配置：  单帧中位 4.8 km
```

对 11 月历史星光：

```text
当前配置：中位 32.9 km
1.37°：  中位 136.1 km
```

这组矛盾说明：

- 1.37° 不是“当前配置的微调”，而是约 6° 的矩阵替换；
- 它可能对应不同的物理安装/温度/标定纪元；
- 也可能同时需要重拟星垂（当前 5.68° 是按旧外参拟合的）；
- 不能只凭 12 月一个包就全局替换。

---

## 12. 逐项核对清单

### 计算阶段

- [ ] 采集包是否同一相机/同一内参/同一 `sensorOrientation`；
- [ ] 手眼帧是否曝光期间静止（gyro <0.02 rad/s）；
- [ ] 星点匹配数、plate RMS、帧间转动、转轴夹角；
- [ ] `HandEye.solve` 的 A/B 方向是否与代码一致；
- [ ] `corr = X · x0ᵀ` 的坐标系是否正确；
- [ ] 是否把 `angleDeg` 当成纯旋转角比较；
- [ ] 是否把 `rx/ry/rz` 与 `m` 混用；
- [ ] 自动写门闸比较的是 `rx` 差还是实际矩阵映射差。

### 调用阶段

- [ ] `gravityAt` 是否只作用一次外参；
- [ ] 星垂是否只在星光逐帧路径；
- [ ] 星光多帧融合是否误用了/漏用了星垂；
- [ ] 日月路径是否没有使用星垂；
- [ ] 两体候选是否使用修正后的 `up`；
- [ ] 结果页是否使用逐帧 fix，而不是融合 fix；
- [ ] 私有 `filesDir/extrinsic.json` 是否屏蔽了外部文件；
- [ ] 旧包是否走默认零外参；
- [ ] 时间修正后 `utcMs` 是否与手眼用的 sensor timestamp 混淆。

---

## 13. 公式速查

```text
# 设备→相机
up_est = normalize(M_dev · normalize(mean(accel - bias)))

# 外参
up_cam = normalize(M_ext · up_est)

# 星垂
E = M_ext · M_dev
up_dev = normalize(E⁻¹ · up_cam)
up_dev' = normalize(up_dev + dt × up_dev)
up_final = normalize(E · up_dev')

# 星图位置
R_tod = P · R_camera_to_icrs
z = normalize(R_tod · up_final)
lon = atan2(z.y, z.x) - GAST
lat = geodetic(asin(z.z))

# 手眼
A = R_iᵀ R_{i+1}
B = ∫(gyro - bias) dt
X = Wahba(axis(B) → axis(A))
corr = X · cameraFromDevice(orientation)ᵀ
```

---

## 14. 结论

外参问题不是单点：

1. **表示不统一**：`m`、`rx/ry/rz`、`angleDeg` 三个量不一致；
2. **作用层级多**：`gravityAt` 内一次，星垂再依赖外参一次；
3. **标定路径有两条**：手眼（不用重力）和两体天顶（依赖重力/星历）；
4. **验证数据跨纪元**：11 月和 12 月结果相反，不能直接混用；
5. **自动门闸不可靠**：比较 `rx` 而不是完整 `m`；
6. **星垂没有同步重拟**：当前 5.68° 只适配旧外参。

因此，任何“换外参”的测试必须同时记录/比较：

```text
外参矩阵 M
星垂 dt
加速度零偏
相机/内窥/朝向
标定纪元（时间、温度、安装）
验证数据来源
```
