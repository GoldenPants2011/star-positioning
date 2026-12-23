# JPL DE440s planetary/lunar ephemeris (offline kernel)

本目录保存 **NASA/JPL DE440s** 的原始 SPK 文件 `de440s.bsp`。0.9.131 起该文件的原始字节已复制到 `app/src/main/assets/de440s.bsp`，随 APK 内置并在首次启动时自动校验/安装，供生产太阳系星历使用；本目录保留上游来源/校验/许可说明。

## 文件

- `de440s.bsp` — 32,726,016 bytes
- SHA-256: `c1c7feeab882263fc493a9d5a5b2ddd71b54826cdf65d8d17a76126b260a49f2`
- MD5 (NAIF published): `3917ee56769db332790c751e2168843d`

## 覆盖与格式

- 覆盖：1849-12-26 至 2150-01-22（约 300 年，足够当前定位应用长期使用）
- 格式：NAIF SPK binary，Type 2 Chebyshev segments
- 含：太阳系行星、太阳、月球主要历表段
- 精度：JPL DE440 现代数值历表，行星方向精度远高于本项目角秒级星表匹配需求（km 级位置误差随距离换算到指向为角秒级）

## 获取路径与来源

本次通过 npm 镜像包 `@node-jhora/ephe@440.3.0` 下载，仅提取其中**未经修改的原始 NASA 文件** `de440s.bsp`，未复制/使用该 npm 包的 JavaScript 代码。

- 上游 NASA/JPL 原址：
  - https://ssd.jpl.nasa.gov/ftp/eph/planets/bsp/de440s.bsp
- NAIF 镜像：
  - https://naif.jpl.nasa.gov/pub/naif/generic_kernels/spk/planets/de440s.bsp
- 本次镜像 tarball：
  - https://registry.npmjs.org/@node-jhora/ephe/-/ephe-440.3.0.tgz
- 本文件校验与镜像 `NOTICE.md` 中 NASA 原文件 pinned size/SHA-256/MD5 一致。

## 许可证

- **NASA/JPL 历表数据文件 `de440s.bsp`**：美国联邦政府/NASA-JPL 制作的数据，按 NAIF/JPL 惯例为公共领域（public domain / U.S. Government work），可离线使用、复制和再分发；建议保留来源与引用。
- **npm 包 `@node-jhora/ephe` 自身的代码/包装**：其 `LICENSE` 是 source-available/商业许可（非开源）；本项目没有使用或复制它的代码，只取得嵌包发布、未经修改的 NASA 数据文件，因此该包装许可证不适用于本目录的 NASA 数据。
- 建议引用：
  R. S. Park, W. M. Folkner, J. G. Williams, D. H. Boggs,
  "The JPL Planetary and Lunar Ephemerides DE440 and DE441",
  *The Astronomical Journal* 161:105 (2021), https://doi.org/10.3847/1538-3881/abd414

## 生产使用现状（0.9.131）

- Kotlin 侧已实现 `SpkReader`（DAF/SPK Type2 Chebyshev）、`JplEphemeris`（ICRF/地心 TOD/站心视位置）与 `KernelInstaller`（流式复制 + SHA-256 + 原子落盘）；`EphemerisProvider` 统一供核心分析/解算/预览调用。时间用 UTC→TT→TDB，站心视位置已含光行时迭代、WGS84 椭球观测者、周年光行差、ICRS→TOD 岁差章动。
- 原用户开关已删除：APK 启动时 `EphemerisAvailability.ensureInstalled` 自动复用已校验文件或从 `assets/de440s.bsp` 安装；失败才由 provider 回退旧 Meeus/根数模型并在首页显示回退原因。
- APK 内 `assets/de440s.bsp` 与源文件字节一致；Gradle `noCompress += "bsp"` 以 Store 方式打包（约增加 32.7 MB）。不裁剪为部分段：太阳/月亮+五颗行星仍需约 28.1 MiB，节省约 3 MiB 且失去原始 SHA 可校验性。
- 对应单测：`KernelInstallerTest`、`EphemerisProviderTest`、`JplEphemerisTest`、`PlanetPointSourceAuditTest`；审计报告见 `docs/diagnostics/planet-point-source-audit-dec2.md`。
