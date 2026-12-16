# 1.37° 手眼自举复跑与合成校准沙盘

> 日期：2026-12-16 · 对应工作区 0.9.101 · 无天空/无手机环境完成。
> 数据：`field-inbox/ext-cam0-session-20261207-032514.zip`（12 月 7 日手眼标定包）。

## 1. 手眼自举稳定性

测试：`ExtrinsicBootstrapTest`  
做法：重新收集与 `ExtrinsicEstimator` 相同的相邻帧对（0→1 … 6→7），再用 `HandEye.solve` 对子集求解；外参修正角 = `rotationVector(X·X0ᵀ)`。

### 全量与留一

```text
全部 7 对:              1.372°
原 ExtrinsicEstimator:  1.37°（7 帧对，中位转动 31.4°）
留一:  n=7  min 1.177°  中位 1.381°  max 1.482°
```

留一明细：

| 去掉的帧对 | 修正角 |
|---|---:|
| 0→1 | 1.379° |
| 1→2 | 1.381° |
| 2→3 | 1.177° |
| 3→4 | 1.482° |
| 4→5 | 1.467° |
| 5→6 | 1.464° |
| 6→7 | 1.351° |

### 子集

```text
全部 5 对子集 (21 组): min 1.086°  median 1.468°  max 1.852°
全部 4 对子集 (35 组): min 1.069°  median 1.476°  max 2.061°
前半 3 对:              2.811°
后半 4 对:              1.183°
```

### 解读

- 1.37° 不是由某一帧对单独拉出来的：留一全部在 1.18–1.48°。
- 但对帧对选择并非完全稳定：4/5 对子集可到 1.85–2.06°，前半段 3 对给 2.811°；
- 后半段 4 对只有 1.183°，说明前段帧对/几何条件在拉高结果，可能是动作/积分/轴多样性或帧质量的时间差异；
- 所有子集结果都远离当前 3.99°；自举范围不能单独解释 3.99° vs 1.37°，仍需结合纪元、温度、安装状态。
- 结论仍是：**1.37° 可用于提示/研究，但跨纪元替换前必须保持门闸，不自动写入。**

## 2. 合成校准沙盘

新增/修改：

- `SyntheticSession.build(..., truthExtrinsic, truthStarVertical)`：
  - 按已知外参/星垂反算 IMU 真值，让实际 `FieldAnalyzer` 链路输出合成场景的相机天顶；
  - 默认参数 null，保持旧合成包行为；
  - capture 记录注入的已知外参/星垂（用于复盘）。
- `SyntheticCalibrationSandboxTest`：
  1. 注入 `rx=1.2°, ry=-0.8°, rz=0.5°` 与星垂 `dt=(0.4,-0.3,0.2)°`；
  2. 运行实际 `FieldAnalyzer`：
     ```text
     有校准:   逐帧误差约 39.8–40.7 km
     无校准:   逐帧误差约 184 km
     融合:     0.3 km（3 帧融合；95% 半长轴 13 km）
     ```
  3. 验证网络 GNSS / `:last-known` 不能作真值，synthetic 测试数据仍可；
  4. 验证帧时间优先 `utcExposureMidMs`，旧字段回退；
  5. 验证星垂安全闸与矩阵映射门闸纯逻辑。

### 关键修复

- `GnssRow.trusted` 排除 `gps:last-known`（旧的 `startsWith("gps")` 会误判）；
- capture 写 `truthRow` 改用 `trusted`；
- 沙盘开始时临时清空 `FieldAnalyzer.accelBias/accelMap`，避免其它测试的全局状态污染。

## 3. 沙盘能证明什么 / 不能证明什么

能证明：

- 外参 + 星垂通过实际重力/位置链路被正确调用；
- 合成场景下校正能显著改善定位，且融合路径包含星垂/零偏/折射；
- GNSS 真值过滤、时间优先级、安全闸逻辑按预期；
- 修改这些路径时无天空也能做回归。

不能证明：

- 真实 1.37° 是当前设备的真值（仍需新纪元星包/温度数据）；
- 自动写入 UI 在 Android 真机上的完整交互（当前无手机，仅纯逻辑测试）；
- 相机温度漂移、真实 GNSS 干扰、云/拖尾等现场条件。

## 4. 复跑命令

```powershell
. E:\dsh-toolchain\env.ps1
cd star-positioning
.\gradlew.bat :app:testDebugUnitTest --tests "*ExtrinsicBootstrapTest*" --rerun-tasks
.\gradlew.bat :app:testDebugUnitTest --tests "*SyntheticCalibrationSandboxTest*" --rerun-tasks
.\gradlew.bat :app:testDebugUnitTest
```
