# 第三方组件与数据（Third-Party Notices）

本文件记录仓库中包含或依赖的第三方作品及其许可。
分发本项目（源码或 APK）时，请一并保留本文件、根目录 [LICENSE](LICENSE) 与相关数据来源说明。

本项目**代码**的许可是 GNU General Public License v3.0 或更新版本（`GPL-3.0-or-later`），
见 [LICENSE](LICENSE)。但仓库中含第三方数据与素材，其许可与代码许可相互独立，见下。

---

## 1. 数据（随仓库与 APK 分发）

### 1.1 HYG Database v4.1

| 项 | 内容 |
|---|---|
| 文件 | `catalog/hygdata_v41.csv` |
| 作者 | David Nash |
| 来源 | <https://github.com/astronexus/HYG-Database> |
| 许可 | **CC BY-SA 4.0** — <https://creativecommons.org/licenses/by-sa/4.0/> |

### 1.2 派生的星表二进制

| 文件 | 来源与修改说明 | 许可 |
|---|---|---|
| `app/src/main/assets/stars.bin` | 由 `catalog/build_catalog.py` 从 HYG v4.1 生成；J2000 原始位置（含自行 `pmra/pmdec`），二进制打包格式 | **CC BY-SA 4.0** |
| `app/src/main/assets/stars-hybrid.bin` | HYG v4.1 的衍生数据：将 J2000 位置按自行传播到 **J2026.5**（参考历元 JD 2461224.625），保留原始 `pmra/pmdec` 供运行时按拍摄时刻继续传播；生产默认优先 | **CC BY-SA 4.0** |
| `app/src/main/assets/stars-j2016.bin` | HYG v4.1 的衍生数据：将 J2000 位置按自行传播到 **J2016.0**（参考历元 JD 2457389.0），保留 `pmra/pmdec`；保留作对照/兼容 | **CC BY-SA 4.0** |

三套星表均内嵌于 APK `assets/`。修改/衍生说明如上；再分发时请保留署名、许可链接与修改说明。

> **ShareAlike 的实际影响**：APK 内嵌了该数据，因此再分发 APK 时，数据部分仍需
> 保留署名并以 CC BY-SA 4.0 授权。
>
> **与代码许可的关系**：本项目代码为 GPL-3.0。Creative Commons 已声明
> CC BY-SA 4.0 与 GPLv3 **单向兼容**（CC BY-SA 4.0 的作品可以并入 GPLv3 作品），
> 因此把 HYG 数据与 GPL-3.0 代码一起分发是合规的，不需要额外授权。

### 1.3 NASA/JPL DE440s 行星/月球历表数据

| 项 | 内容 |
|---|---|
| 文件 | `ephemeris/de440s/de440s.bsp`（仓库源文件）与 `app/src/main/assets/de440s.bsp`（APK 内嵌副本，字节相同） |
| 大小 | 32,726,016 bytes |
| SHA-256 | `c1c7feeab882263fc493a9d5a5b2ddd71b54826cdf65d8d17a76126b260a49f2` |
| MD5（NAIF 发布校验） | `3917ee56769db332790c751e2168843d` |
| 覆盖 | 约 1849-12-26 至 2150-01-22；NAIF SPK Type 2 Chebyshev 段 |
| 制作/来源 | NASA/JPL；上游 <https://ssd.jpl.nasa.gov/ftp/eph/planets/bsp/de440s.bsp>；本项目通过 npm 镜像 `@node-jhora/ephe@440.3.0` 仅提取**未经修改的原始 NASA 数据文件**，未复制或使用该包的 JavaScript 代码 |
| 许可 | **U.S. Government public domain**（NASA/JPL 数据文件；可离线使用、复制、随 APK 再分发并保留来源/引用） |
| 说明文件 | `ephemeris/de440s/README.md` 与 APK 内 `assets/de440s-NOTICE.md`（内容与前者一致，随 APK 分发） |

建议引用：

> R. S. Park, W. M. Folkner, J. G. Williams, D. H. Boggs,
> "The JPL Planetary and Lunar Ephemerides DE440 and DE441",
> *The Astronomical Journal* 161:105 (2021), <https://doi.org/10.3847/1538-3881/abd414>

说明：`@node-jhora/ephe` 包装包自身的 LICENSE 不适用于上述 NASA 原始数据；本项目未使用其源码。
DE440s 数据独立于本项目 GPL 代码和 HYG 星表数据。

---

## 2. 代码依赖（Gradle，不随仓库分发源码）

| 依赖 | 许可/用途 |
|---|---|
| AndroidX：core-ktx、activity-compose、lifecycle-runtime-compose、Compose UI、Material3 | Apache-2.0（随 APK 运行时） |
| Kotlin 标准库 | Apache-2.0 |
| Apache Commons Math3 3.6.1 | Apache-2.0；用于 `astro/Linear.kt` 矩阵及 `field/ArbitraryPoseBiasCalibration.kt` 的对称矩阵特征值分解等 |
| JUnit 4.13.2（**仅测试**） | EPL-1.0（不进入发布产物） |
| Gradle Wrapper（`gradle/wrapper/gradle-wrapper.jar`） | Apache-2.0 |

> Apache-2.0 与 GPLv3 兼容，因此上述运行时依赖可与本项目一起分发。
> JUnit 仅用于测试，不进入发布产物。

---

## 3. 项目自制素材与代码（随项目许可，GPL-3.0-or-later）

- 全部 Kotlin 源码（`app/src/main/kotlin/**` 与 `app/src/test/kotlin/**`）：GPL-3.0-or-later，均带 `SPDX-License-Identifier: GPL-3.0-or-later`；
- `docs/ui/*.png` —— 真机界面截图；
- `calibration-pattern/*.pdf` / `*.png` —— 内参点阵标定图（程序生成）；
- `app/src/main/res/mipmap-*/*.webp` —— 应用图标；
- `release/` 下的 APK 为本项目源码的构建产物（内含 GPL 代码、HYG 派生星表与 NASA DE440s 数据）；再分发时请同时保留本文件、LICENSE、README 与数据来源/归属说明。

### 3.1 0.9.131–0.9.134 新增内容许可核对（2026-12-23）

| 新增内容 | 许可/核对结果 |
|---|---|
| `SpkReader.kt`、`JplEphemeris.kt`、`KernelInstaller.kt`、`EphemerisProvider.kt`、`EphemerisAvailability.kt`（DE440s 读取/安装/统一星历） | 本项目独立实现的 Kotlin 算法（DAF/SPK Type2 读取、球面/站心几何、光行时迭代、Levenberg–Marquardt 等），**GPL-3.0-or-later**；未复制 npm 包装代码、NAIF Toolkit 或 jplephem 源码；只读取公共领域 NASA 数据 |
| `ArbitraryPoseBiasCalibration.kt`、`BiasCalibrationScreen.kt`、`ImuBiasCalibrator.kt` 改动、`DiagLog.kt` 改动（任意姿态零偏/全屏标定/日志修复） | 本项目原创 Kotlin 代码，**GPL-3.0-or-later**；零偏拟合的 LM/球面初值/覆盖检查为自写，特征值分解调用 Apache Commons Math3（Apache-2.0，已在 §2 保留声明）；无新增第三方源码 |
| `app/src/main/assets/de440s.bsp` + `de440s-NOTICE.md` | NASA/JPL DE440s 原始数据 **public domain**；NOTICE 与仓库 `ephemeris/de440s/README.md` 一致并随 APK 打包；已在 §1.3 与 README §9 写明来源、SHA、引用与 npm 包装许可边界 |
| `app/src/main/assets/stars.bin`、`stars-hybrid.bin`、`stars-j2016.bin` | 均 HYG v4.1 派生数据，**CC BY-SA 4.0**；本文件 §1.2 已写明三个文件、J2026.5/J2016.0 修改方式和运行时传播；与 README §9 一致 |
| `ephemeris/de440s/de440s.bsp`（仓库源文件） | 同上，NASA/JPL public domain；与 APK asset 字节一致（SHA-256 见 §1.3） |
| `THIRD-PARTY.md` / `README.md` / `PROGRESS.md` / `ephemeris/de440s/README.md` 更新 | 文档文字为本项目原创，GPL-3.0-or-later；引用第三方名称/URL/论文题录仅作归属与许可说明，不改变各自许可 |
| `release/starpos-0.9.134-M2-release.apk` | 本项目 0.9.134 源码构建产物（release 证书签名）；内含上述 GPL 代码、HYG 衍生数据与 NASA DE440s 数据；按 §1/§2/§3 分别遵守；源码随本仓库提供 |
| **0.9.135 新增**：`ZenithErrorModel.kt`、`ZenithDiagramRenderer.kt`、`ZenithDiagramScreen.kt`、`core/BoundedLruCache.kt`、`ZenithErrorModelTest.kt` | 天顶误差示意图/数据模型/LRU 缓存为本项目原创 Kotlin 代码，**GPL-3.0-or-later**（带 SPDX 头）；使用 Android `Canvas`/`Bitmap` SDK（API 平台）与项目自有 GPL 代码，无新增第三方素材或数据；不改变上述代码/数据许可 |
| **0.9.136 变更**：`ZenithDiagramRenderer.kt`、`ZenithDiagramScreen.kt`、`AndroidManifest.xml`、`HomeScreen.kt`、`ZenithErrorModelTest.kt` | 全屏/横竖版式、自适应旋转/手动旋转、RA/Dec 网格自适应细分平滑均在本项目原有 GPL-3.0-or-later 代码内实现；使用 Android/AndroidX 平台 SDK（平台/既有 Apache-2.0 依赖，见 §1），无新增第三方素材、数据或依赖；不改变既有代码/数据许可 |
| **0.9.137 变更**：`ZenithDiagramRenderer.kt`、`ZenithDiagramScreen.kt`、`Analyzer.kt`、`ZenithErrorModel.kt`、`ZenithErrorModelTest.kt`、`HomeScreen.kt` | 连续旋转/横版紧凑排版/星对矢量天顶（调用项目自有 `StarPairGeometry.consensus` 与 `FieldAnalyzer` 数据）均为本项目原创 GPL-3.0-or-later 代码；使用原有 Android/AndroidX 平台 SDK 与项目内算法，无新增第三方素材、数据或依赖；不改变既有代码/数据许可 |
| **0.9.138 变更**：`FieldScreen.kt`、`SessionsScreen.kt`、`ResultsScreen.kt`、`HomeScreen.kt`、`PackageTypeFilter.kt`、`StarVerticalTool.kt` | 星垂弹窗滚动/固定底栏/手动评估、类型多选图标筛选、外参列表过滤与仅评估入口均为本项目原创 GPL-3.0-or-later 代码，使用原有 Android/AndroidX 平台 SDK 与项目自有算法/数据；无新增第三方素材、依赖或数据；`ext-current-instance.zip` 为本地构建目录的临时识别测试实例（由项目旧采集包改写元数据构造，未纳入发布/未随 APK 分发，测试后从手机删除）；不改变既有代码/数据许可 |
| **0.9.139 变更**：`FieldSessionController.kt`、`FieldScreen.kt`、`HomeScreen.kt`、`SettingsScreen.kt`、`Clock.kt`、`GnssRecorder.kt`、`GnssTimeTrustGate.kt`、`GnssTimeTrustTest.kt` | 对准辅助GPS实时联动/折叠、GNSS时间可信安全闸、GNSS/手动对时来源记录与界面均为本项目原创 GPL-3.0-or-later 代码，使用原有 Android/AndroidX 平台 SDK（LocationManager、GnssStatus等）与项目自有时钟/星历算法；无新增第三方素材、数据或依赖；不改变既有代码/数据许可 |
| 新增测试/工具（`KernelInstallerTest`、`EphemerisProviderTest`、`PlanetPointSourceAuditTest`、`MixedCatalogEvalAllTest`、`ArbitraryPoseBiasCalibrationTest`、`DiagLogMergeTest`、`tools/*.py` 等） | 本项目原创测试/工具，GPL-3.0-or-later（Python 工具为项目辅助脚本，不复制第三方代码）；仅用于开发/验证，不改变运行时第三方许可 |

结论：既有 `LICENSE`（GPL-3.0-or-later）、HYG CC BY-SA 4.0 与第三方依赖声明继续适用；本次补齐了 **DE440s public domain 数据**与 **新增三个 HYG 派生星表**的明确归属、修改说明和引用，未发现新增代码需要引入其他开源许可或已复制未授权代码。若未来修改/替换上述数据或新增依赖，请同步更新本文件和 APK 内 notice。

---

## 4. 历史重写与许可范围说明

本项目在 **0.9.88** 进行过一次历史重写（提交 `7292190`，三条分支均已同步），
已从全部 ref 中清除早期调试用的第三方图片素材（原 `real-images/` 目录）、
真实坐标与设备信息。因此当前仓库**不存在来源不明的第三方图片**。

例外：`app/src/main/res/drawable/dsh_badge.png` —— DeepSeek Harness 徽标，
按其来源项目的条款使用，不在本项目 GPL-3.0 授权范围内。

---

## 5. 署名示例

分发本项目的修改版或二进制时，请在 README、关于页面或发布说明中保留：

```text
This product includes data from the HYG Database v4.1 by David Nash,
licensed under CC BY-SA 4.0 (https://creativecommons.org/licenses/by-sa/4.0/).
The derived star catalogs (stars.bin, stars-hybrid.bin, stars-j2016.bin)
are modified HYG data: proper motions propagated to J2000/J2026.5/J2016.0
and converted to a binary format; runtime propagation continues to each frame epoch.

This product includes NASA/JPL DE440s planetary and lunar ephemeris data,
a U.S. Government public-domain work. Source: NASA/JPL Solar System Dynamics,
https://ssd.jpl.nasa.gov/ftp/eph/planets/bsp/de440s.bsp
Citation: R. S. Park, W. M. Folkner, J. G. Williams, D. H. Boggs,
"The JPL Planetary and Lunar Ephemerides DE440 and DE441",
The Astronomical Journal 161:105 (2021), https://doi.org/10.3847/1538-3881/abd414

Star Position (https://github.com/GoldenPants2011/star-positioning)
Copyright (C) 2026 GoldenPants2011 — licensed under GNU GPL v3.0.
```
