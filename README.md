# 星光定位（Star Position）· 现场采集与离线定位工作台

> 包名：`com.dsh.starpos` · 当前版本：`0.9.134-M2`（versionCode 186） · minSdk 30 / targetSdk 37
> 仓库：`GoldenPants2011/star-positioning`
>
> 接手/续做请先读 **[PROGRESS.md](PROGRESS.md)**（进度、决策、踩坑、下一步）。
> 本 README 面向"这个项目现在能做什么、怎么用、怎么构建、边界在哪"。

---

## 1. 项目是什么

在 **GNSS 被拒止 / 不可用** 的场景下，用手机相机 + 星图 + IMU 做天文定位的现场工具：

- **星光定位**：拍星空，识别星图，结合重力方向解算天顶 → 位置（单历元）；
- **太阳/月亮定位**：拍太阳/月亮圆面，结合星历、重力与时间解算位置（多历元可联合）；
- **两体 / 水镜**：同框天体、水面镜像等辅助约束（当前作为候选与诊断，未全部进入正式解）；
- **现场采集**：把定位所需的全套数据（RAW/YUV 帧、IMU、GNSS 真值、相机参数、日志）打成 ZIP，
  带回后离线分析；App 内也可对已采集包做太阳/月亮高度 + 星光 FixObs 的**联合解算与结果展示**；
- **标定**：IMU 任意姿态零偏拟合（0.9.132 起 UI 主流程；旧六面法保留在代码中作历史/对照）、点阵内参、星空手眼外参（离线自动估计 + 安全闸）；
- **垂线选线标定（方案B）**：人工点选两铅垂线 → 线脊拟合 → 消失点天顶 → 候选外参（不自动覆盖 active）；
- **成对外参/星垂 Profile**：独立保存 `extrinsic + star-vertical`、绑定指纹；支持冻结、用户切换、未激活 profile 的新星垂拟合；
- **星对矢量几何审计**：任意两星向量夹角/候选姿态共识，与 Wahba 独立交叉校验；
- **DE440s 内置星历（0.9.131）**：完整原始 NASA/JPL DE440s（32,726,016 B，SHA-256 `c1c7fe…a49f2`）已作为 APK asset 随包分发；首次启动自动复制到应用私有目录并校验 SHA-256，之后复用已校验文件。**没有 legacy/de440s 在线开关**；只有安装/解析失败时才回退旧模型，首页显示 DE440s 就绪或回退原因；`Planets.geocentric` 返回 DE440s ICRF 几何位置（水/金/火/木/土）；
- **统一太阳系星历**：`EphemerisProvider` 是生产分析/解算/预览的统一入口；生产默认全部走 DE440s：行星/太阳/月亮 `*GeocentricTod`，以及 `planet/sun/moonApparentTopocentric`（TDB、光行时迭代、WGS84 椭球站心、周年光行差、ICRS→TOD 岁差章动）。预览、行星种子、`Moon.solve` 已统一接入；内核不可用才回退旧 Meeus/根数模型（站心方法退回地心 TOD；首页标明回退）；
- **星表资产**：`stars.bin`（HYG J2000 原始）+ `stars-hybrid.bin`（J2000+自行到 J2026.5，默认优先）+ `stars-j2016.bin`（保留，可切换）；恒星表选择与太阳系星历相互独立；
- **标定 UX**：星垂工具可选最近20/50/100/200包；星空外参为“采集+自动评估”，垂线外参拆成⑤采集包 / ⑦人工选线评估；点阵板入口暂时隐藏；垂线选线搜索窗扩大到约线长15%（20–120px），模糊匹配最近亮/暗线脊。
- **可视化 Review**：自包含 HTML 时序图/理论值对比/证据包（`docs/reviews/`）。
- **无地图结果页**：WGS84 经纬度、UTM、局部 ENU、1σ/95% 概率椭圆、逐包贡献、误差图。

本项目是**实验/测量工具**，不是消费级导航；精度受几何、标定、系统误差限制，结果页会显式标注是否可信。

---

## 2. 主要功能

### 2.1 首页

- 自设计 Logo、名称、版本号、`powered by DSH` 徽章；
- 4 个上滑展开/下滑收起的面板：
  - **原理说明**：核心公式、各定位分支、术语表（正式定义 + 大白话）、联合解算/结果怎么读、高级设置影响；
  - **使用说明**：现场流程、镜头选择、水镜操作、内参适用场景、场景处理路径、重标定条件；
  - **状态聚合**：相机/内参/外参/IMU 实时采样/GNSS/时钟（可自动 NTP 对时）/电量/存储/版本；
  - **关于**：技术栈、隐私边界、DSH 说明。

### 2.2 现场采集

- **预检**（底部弹出标签）：相机 id/朝向/硬件级别/分辨率/焦距/RAW、曝光/ISO 范围、内参来源、外参、IMU 零偏、时钟；
- **相机与预览**：主摄 0 / 超广角 3 / 长焦 4；默认相机与预设可自动切镜头；
- **参数**：帧数、曝光（100 µs–8 s）、ISO、预览模式（自动/找星/跟随/月亮/太阳/白天月亮）、放大、HDR、预览调参；
- **预设**：夜景星空、月亮、太阳、白天月亮、水镜等；可新增/编辑/删除、**导入/导出 JSON**、指定镜头；
- **对准辅助**：磁罗盘方位/俯仰、候选天体、可见星数估计（按 FOV + Bortle 光污染）、水镜托盘距离；
- **采集**：手动/自动曝光，RAW 优先、YUV 兜底；太阳模式安全确认与曝光上限；
- **现场质量反馈**：检测星数、匹配数、云量、PSF、稳定度、可解算提示；
- **安全确认**：太阳滤镜、长曝光稳定、低存储提醒（<1 GB 弹窗）；
- **合成样例**：不拍照，生成带合成星点/IMU/GNSS 的完整采集包，用于验证打包/离线链路。

### 2.3 标定

- **IMU 零偏**（入口：设置 → IMU 标定 →「IMU 加速度计零偏标定（任意姿态拟合）」；独立全屏页面，不组合采集页、不启用相机。每个姿态任意稳定放置静置 12 s 自动采样，至少 6 个、建议 8–12 个不同朝向；不必六面正对重力或水平桌面。结果给出零偏、模长/等效倾斜、g、径向残差，并与手机已存零偏差值/Δ/倾斜并列；必须点“保存并生效”才覆盖旧值，保存成功后按钮锁定为“已保存”，新增姿态或重新开始后才可再次保存。模型只拟合零偏+重力模长，3×3 刻度/轴间由 AccelMap/星空自标定处理）；
- **内参**（点阵，手动 12 帧；内置 A4 点阵 PDF/PNG，可一键导出到 `下载/StarPosition`）；
- **外参**（三脚架星空手眼，手动 8 帧；采集结束后**离线自动估计并安全写入**，与现外参差 >3° 不写）；
- 标定结果/失败都会给原因与下一步；标定包与定位包按类型前缀区分。
- **本机参数不随 APK 分发**：星垂修正/外参/零偏首次安装写零值到 App 私有文件，
  升级只补缺失文件、不覆盖已有标定；预检里可看到星垂修正值。
- **双铅垂线候选**：采集→标定→⑤采集 PLUMB 包，⑦人工选线工具逐帧点两根线；自动沿线搜索线脊、求消失点并与 IMU 原始重力拟合，只写 `extrinsic-plumb-candidate.json` 独立备注；
- **成对 Profile**：采集→标定→⑧管理，每个 profile 含外参+绑指纹的星垂；支持冻结/切换/新星垂拟合入口；外部成对激活文件经启动校验后原子切换；
- **当前 phone active**（0.9.121 起）：垂线外参约 1.169° + 极小星垂约 0.0567°（App 两位小数显示 0.06°）；旧 profile 保留可切回。

### 2.4 会话（采集包）

- 列表、详情（真值/相机/内参/外参/备注）、重命名、分享 ZIP、**导出到下载**；
- 存储统计（包数、ZIP 大小、原始目录、可用空间）；
- **清理**：原始目录（仅删有 ZIP 的，保留 ZIP）、ZIP 多选/旧于 7/30/90/180 天、7 天回收站；
- 包名类型前缀：`sun-/moon-/star-/ext-/cal-` + 相机标签 `camX` + 时间，例如 `sun-cam0-session-20261125-...`。

### 2.5 结果页（无地图）

- **设备内解算**：太阳/月亮视高度 + 星光 FixObs 联合（两体 FixObs 接口已支持，自动提取尚未接入；同地点/同镜头/同设备为前提）；
- 坐标：**WGS84 经纬度为主**，UTM/高斯投影，局部 ENU（参考原点可选解算点/GNSS 真值）；
- **1σ 与 95% 概率椭圆**（半轴/方位/面积）；
- 有 GNSS 真值才显示误差与 T 级；无真值只显示内部椭圆并明确"未验证"；
- 逐包贡献（观测数/残差）、留包复核点误差图、自适应比例尺、N-S 方向；
- **系统偏差迁移**：用有真值的参考包估计垂直偏差 δv，手动确认后迁移到无真值包；
- 水镜包：反射像检测 → 镜像天顶 vs IMU 天顶对照（诊断，未进入位置解）；
- **镜头一致性**：所选包镜头不一致默认拒绝解算，需确认各自已标定；
- 当前参数提示（坐标格式/星垂修正/误差底噪/剔除复核点/星表）；
- **复制结果 / 导出结果 JSON**。

### 2.6 设置

- **外观**：夜视（琥珀）全 App 统一、**色觉辅助（蓝/橙）**；
- **高级**：
  - 自动 NTP 对时、NTP 服务器选择（阿里云/中国池/亚洲池/全球池/Cloudflare/Google + 自定义，支持测试连接）；
  - 星光垂直修正开关（StarVertical，来自星光+GNSS 真值标定拟合）；
  - 默认相机、坐标格式（十进制度/DMS）；
  - 联解系统误差底噪、结果页剔除复核点数量；
  - 光污染等级（Bortle 1/3/5/7/9）；
  - 星表版本：J2000 / HYBRID（J2026.5 默认）/ J2016.0；
  - 曝光/ISO 预设管理（导入/导出 JSON）；
- **诊断**：自检、浏览诊断日志（文件最近 2000 行，级别着色，过滤）、分享日志；
- **数据与隐私**：存储位置/用途、清理入口、版本/仓库说明。

### 2.7 分析与算法

- 星表：HYG v41（mag ≤ 7，15,559 颗，含自行）；J2000 原始、HYBRID（J2026.5，默认优先）、J2016.0 三个版本；生产求解按拍摄时刻继续把自行传播到 epoch；70 包混合星表评估（74 个真实帧，23 有解）显示三者有解判定/匹配数完全一致，配对误差差均值 ≤0.12 m、最大 1.2 m，RMS 差最大 0.02″（详见 `docs/diagnostics/mixed-catalog-eval-20261222.md`）；
- 星图识别：三角形哈希 + RANSAC/假设检验；姿态：Wahba/SVD；
- 星对矢量几何：`StarPairGeometry` 逐对夹角、两星候选姿态共识、加权 Wahba 精化（独立审计）；
- 天体：生产默认 DE440s（NASA/JPL SPK Type2，TDB；水/金/火/木/土 + 太阳 + 月亮）；地心 TOD 用于星图/日月高度/行星角距，站心视位置用于绝对方向审计（光行时迭代、WGS84 椭球站心、周年光行差、岁差章动）；`Planets.kt` 的 Meeus 根数模型与 `Moon.kt` 的 Meeus 47 仅作 kernel 缺失/损坏时回退；
- 时间/坐标：IAU2006 **正向** ICRS→TOD 岁差（2026-12 修复方向）+ IAU2000A 章动（截断）、GAST、Bennett 折射、WGS84；`PositionSolver` 直接用铅垂方向赤纬作为大地纬度（修复重复地心→大地转换）；
- 重力：曝光中点（SensorTimestamp + exposureNs/2）±0.75s 窗口 + 陀螺积分姿态补偿；样本不足回退旧路径；accel bias→map 顺序保持；
- 定位：星光单历元 T1；日月高度与联合解算（可估钟差 δt / 垂直偏差 δv）；
- 结果：1σ/95% 椭圆、DOP/残差、逐包贡献、留包复核、系统偏差迁移。

---

## 3. 现场工作流（推荐）

1. **设备准备**：标定（零偏 → 内参 → 外参），设置默认相机/NTP/星表；
2. **到达现场**：状态聚合确认时钟/存储/权限；**每次外场先 NTP 对时或确认时钟新鲜**，不要靠待机保持时间；
3. **采集**：选预设 → 确认镜头 → 对准辅助找星/找日月 → 开始采集（同一地点至少上午+下午，方位覆盖 ≥60°）；
4. **命名**：包名自动带类型+镜头+时间；必要时改名；
5. **导出**：分享/导出 ZIP（自动标记"已导出"）；
6. **离线分析**：把 ZIP 放到 `field-inbox/`，用 JVM 分析/联合解算；
7. **App 内结果**：结果页勾选同地点/同镜头包 → 联合解算/单包解算 → 有真值校验，无真值只给椭圆；
8. **清理**：会话页/清理页删除原始目录（保留 ZIP）、旧包进回收站。

---

## 4. 构建与测试

```powershell
. E:\dsh-toolchain\env.ps1
cd D:\Documents\deepseek-harness\default-workspace\star-positioning

.\gradlew.bat :app:testDebugUnitTest    # 快测试（重型实验默认排除）
.\gradlew.bat :app:assembleDebug        # 产出 app/build/outputs/apk/debug/starpos-<版本>-debug.apk
```

- 版本号只在 `app/build.gradle.kts` 的 `appVersionCode` / `appVersionName` 修改；
- APK 内置资产（`app/src/main/assets/`）：
  - `stars.bin`（HYG J2000，由 `catalog/build_catalog.py` 生成）；
  - `stars-hybrid.bin`（J2000 按自行传播到 J2026.5，保留 pmra/pmdec，默认优先）；
  - `stars-j2016.bin`（同表按自行传播到 J2016.0，可切换对照）；
  - `de440s.bsp`（NASA/JPL 原始 DE440s，32,726,016 B，SHA-256 `c1c7feeab882263fc493a9d5a5b2ddd71b54826cdf65d8d17a76126b260a49f2`，1849–2150）+ `de440s-NOTICE.md`；`androidResources.noCompress += "bsp"`，APK 内以 Store 方式存放；
- 重型实验（含真实采集包/长时分析）需要 `-PfullAnalysis=true --tests "*Xxx*"`；
- 设备安装：`adb install -r app/build/outputs/apk/debug/starpos-<版本>-debug.apk`。
- DE440s 源文件保留在 `ephemeris/de440s/de440s.bsp`（与 assets 内副本字节一致）；许可证/使用注意见同目录 `README.md`；离线核验脚本 `tools/verify_de440s.py`。
- DE440s 启动安装：`android/EphemerisAvailability.ensureInstalled` → 复用已校验外部/应用目录文件，或由 `astro/ephemeris/KernelInstaller.installFrom` 流式复制 assets 到 `filesDir/de440s.bsp`（边写 `.tmp` 边算 SHA-256，长度+哈希通过后原子替换）→ `JplEphemeris.install`。失败则卸载并回退旧模型；无用户选择开关。
- 新增/相关单测：`KernelInstallerTest`（内置资产大小/SHA、原子安装、坏哈希/短流过不了且不破坏旧文件）、`EphemerisProviderTest`（自动启用/卸载回退/太阳月亮站心视差符号与量级）、`JplEphemerisTest`（SPK 对参考值）、`PlanetPointSourceAuditTest`、`MixedCatalogEvalAllTest`、`MixedCatalogEvalTest`。

---

## 5. 代码结构

```
app/src/main/kotlin/com/dsh/starpos/
  astro/     时间/岁差章动/折射、星表与索引、相机内参/畸变、检测、Wahba/星图识别、
             位置与椭圆、太阳/月亮/行星、两体/水镜、合成星空
  core/      时钟与 SNTP、门控/模式、结果 JSON、误差预算
  field/     采集包读写、离线分析、外参估计、星垂修正、联合解算、UTM/存储
  android/   Camera2/传感器/GNSS、会话控制器、标定存储、星表缓存、日志、EphemerisAvailability（内置星历自动安装/状态）
  ui/        首页/采集/会话/结果/设置/自检/日志/清理/预设（Compose Material3）
app/src/test/kotlin/...   算法/相机/时钟/合成解算/标定/联合解算等测试
catalog/                   星表构建脚本与 HYG CSV
calibration-pattern/       点阵 PDF/PNG 源文件
config/                    外参/星垂等配置
field-inbox/               现场采集包投放区（.gitignore，不入库）
docs/                      需求/UI 截图等
docs/diagnostics/          天顶/岁差/DE440s/行星点源正式审计/混合星表评估报告与 CSV
docs/reviews/              HTML Review Pack（时序图/理论值/证据）
docs/function-index.md     全量 Kotlin fun/class/object 符号索引（自动生成，916 项）
ephemeris/de440s/          NASA DE440s 原始 kernel + README（公共领域数据；构建时复制到 app/src/main/assets）
app/src/main/assets/       stars*.bin 星表、de440s.bsp + NOTICE、calibration-pattern；随 APK 内置
tools/                     make_zenith_review.py / verify_de440s.py / build_function_index.py
```

---

## 6. 数据与隐私

- 帧、IMU、GNSS 全部在**本机**处理；除用户主动点"网络对时/分享/导出"外不联网；
- 采集包含位置信息，属于敏感数据：**不公开上传**、不用于跟踪他人；仓库与分支当前均为私有；
- 分享/导出由用户显式操作；ZIP 在 `Android/data/com.dsh.starpos/files/sessions`，可删除/回收站；
- **开源准备**：0.9.88 已重写历史并清除调试用第三方素材；许可证已补齐
  （代码 GPL-3.0；HYG 星表及其派生数据 CC BY-SA 4.0），
  见 [LICENSE](LICENSE) 与 [THIRD-PARTY.md](THIRD-PARTY.md)。
  `PROGRESS.md` 中仍保留少量本机绝对路径，可按需脱敏。

---

## 7. 已知限制（诚实边界）

1. **联合解算精度仍依赖几何与系统项**：太阳/月亮单历元几何弱；实测同一批数据有 200 km 级误差，
   加入星光 FixObs 的样本曾到 17.7 km（T1），不能保证普遍达到 T1；
2. 星光分支垂直修正（StarVertical）与**特定外参指纹**绑定；旧 5.677° 星垂是错误岁差框架下的经验补偿，岁差/地心转换修复后当前推荐垂线外参约 1.17° + 极小星垂约 0.057°（手机 active），换外参/换机/重标定必须成对重拟；
3. 结果页内部椭圆只反映随机误差，**系统误差可能使其偏乐观**；无 GNSS 真值时不给 T 级；
4. 内参自标定只拟合 fx/fy/cx/cy；强畸变镜头/广角边缘精度有限；
5. 两体/水镜/月亮轨道等分支在 App 内结果页仅部分接入（FixObs/高度联合为主）；
6. 星表为 HYG（Hipparcos 系亮星），未内置 Gaia 暗星；J2016 与 J2000+自行等价；
7. 旧包若没有类型前缀/备注，结果页不自动识别；可用重命名补类型；
8. 发射/推广前仍需多设备、多地点、多天气的外场验证；
9. **时钟失准是系统性误差**：1 s 时间误差≈0.4 km 东西向（30°N），且不会被 1σ 椭圆完整反映，详见 §11。
10. **旧模型回退精度有限**：APK 内置 DE440s 正常时生产不会走旧模型；若首次安装校验/解析失败，则会回退旧 `Moon.kt` Meeus + `Planets.kt` 根数模型（行星误差数角分–0.4°、无完整站心视位置），且站心方法退回地心 TOD；首页星历行明确显示“旧星历回退”，此状态不能用于高精度行星绝对审计；
11. **Dec2 行星点源审计的边界**：生产 DE440s + 统一站心 TOD + 月缘圆拟合下，月–火/月–木角距残差约 118–130″、火–木约 −28″（均约 0.2–0.85 px）；旧饱和质心口径月–行约 0.14° 主要反映质心偏差，不能当作历表误差。只有 1 包/1 夜；短帧 2 ms 月亮仍饱和，需补月亮不过曝短帧与行星未饱和帧后才能做 1″ 级/地面定位声明；
12. **星垂长曝光验证缺失**：P1 中点+陀螺补偿已默认，但长曝光/手持真机验证仍待做；旧外参/星垂经验只适用于对应参考系与 profile。

---

## 8. 文档索引

- **[PROGRESS.md](PROGRESS.md)**：逐轮实现记录、决策、踩坑、待办（最详细）；
- `../docs/star-positioning-requirements.md`：原始需求；
- `docs/ui/*.png`：主要界面真机截图；
- `calibration-pattern/dot-grid-9x13-20mm-A4.pdf/.png`：内参点阵。
- `docs/reviews/20261222-zenith-fix/index.html`：自包含 HTML Review（单帧时序图/理论值对比/全帧表/证据）；
- `docs/diagnostics/zenith-20261222-fix-1-3.md`：岁差/地心转换修复 + 新参考系复评；
- `docs/diagnostics/zenith-20261222-p1-p3-report.md`：P1/P2/P3 续跑；
- `docs/diagnostics/zenith-20261222/ephemeris-de440s-audit.md`：DE440s 与现有 Sun/Moon/Planets 核验；
- `docs/diagnostics/zenith-20261222/three-body-dec2-de440s-audit.md`：Dec2 三体同框 DE440s 复核；
- `docs/diagnostics/planet-point-source-audit-dec2.md` 与 `planet-point-source-dec2.csv`：0.9.131 生产 Kotlin 行星点源正式审计（Dec2 月+火+木；含圆拟合/饱和质心/地心/旧框架对照）；
- `docs/diagnostics/mixed-catalog-eval-20261222.md` 与 `mixed-catalog-eval-20261222.csv`：70 星包/74 真实帧的 J2000/HYBRID/J2016 混合星表评估（含批次、失败原因、逐帧配对差）；
- `docs/diagnostics/imu-bias-before-arbitrary-fit.md`：0.9.132 任意姿态拟合前手机旧零偏记录（25.3/−19.6/1.2 mg；高精度值及复现方式）；
- `docs/diagnostics/imu-bias-arbitrary-pose-trial-20261223.md`：真机12姿态任意姿态试采评估（新旧零偏对比/覆盖/残差/g）；
- `docs/diagnostics/app-diag-log-audit-20261223.md`：App 诊断日志失效根因与 0.9.133 修复/验证；
- `ephemeris/de440s/README.md`：kernel 来源/校验/许可证/接入注意；
- `docs/function-index.md`：全量 Kotlin 函数/类型索引（自动生成，916 项）。

---

## 9. 许可证

本项目以 **GNU General Public License v3.0 或更新版本（GPL-3.0-or-later）** 发布，
完整条款见 [LICENSE](LICENSE)。

```text
星光定位 (Star Position)
Copyright (C) 2026 GoldenPants2011

This program is free software: you can redistribute it and/or modify
it under the terms of the GNU General Public License as published by
the Free Software Foundation, either version 3 of the License, or
(at your option) any later version.

This program is distributed in the hope that it will be useful,
but WITHOUT ANY WARRANTY; without even the implied warranty of
MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
GNU General Public License for more details.

You should have received a copy of the GNU General Public License
along with this program.  If not, see <https://www.gnu.org/licenses/>.
```

- **分发 APK 即属于分发二进制**：按 GPL-3.0 §6，需向接收者提供对应源码
  （给出本仓库链接即可），并保留上述版权与担保声明；
- **星表数据**：HYG Database v4.1（David Nash，<https://github.com/astronexus/HYG-Database>）及其派生的 `app/src/main/assets/stars.bin`（J2000 原始）、`stars-hybrid.bin`（自行传播到 J2026.5，保留 `pmra/pmdec`，生产默认）、`stars-j2016.bin`（自行传播到 J2016.0）均为 **CC BY-SA 4.0**（<https://creativecommons.org/licenses/by-sa/4.0/>）。修改说明与署名要求见 [THIRD-PARTY.md](THIRD-PARTY.md) §1.1–1.2；三套星表均随 APK 分发，运行时继续按拍摄时刻传播自行。Creative Commons 已声明 CC BY-SA 4.0 与 GPLv3 **单向兼容**，因此可与 GPL-3.0 代码合并分发；
- **第三方组件**：AndroidX / Compose / Kotlin / Commons-Math3 均为 Apache-2.0，
  与 GPLv3 兼容；JUnit 仅用于测试。详见 [THIRD-PARTY.md](THIRD-PARTY.md)。
- **DE440s 历表数据**：`ephemeris/de440s/de440s.bsp` 及 APK `assets/de440s.bsp` 均为 NASA/JPL 原始数据（U.S. Government public domain，可随应用复制再分发；SHA-256 `c1c7fe…a49f2`，32,726,016 B；保留 Park et al. 2021 引用与来源说明）。来自 npm 包装包的只是未经修改的 NASA 数据文件，未复制其 source-available 代码。详见 [THIRD-PARTY.md](THIRD-PARTY.md) §1.3、`ephemeris/de440s/README.md` 与 APK 内 `assets/de440s-NOTICE.md`。
- **0.9.131–0.9.134 新增代码/数据核查**：`SpkReader`/`JplEphemeris`/`KernelInstaller`/`EphemerisProvider`（DE440s 接入与安装）、`ArbitraryPoseBiasCalibration`/`BiasCalibrationScreen`（任意姿态零偏/全屏标定）、`DiagLog`/日志浏览修复及测试均为本项目原创 Kotlin 代码（GPL-3.0-or-later）；新增 `de440s.bsp` 为 NASA 公共领域数据并已在 APK 内附 NOTICE；新增/保留的三套 HYG 派生星表为 CC BY-SA 4.0；Commons Math3 等依赖的 Apache-2.0 声明继续有效。逐项对照见 [THIRD-PARTY.md](THIRD-PARTY.md) §3.1；所有 Kotlin 源文件均已检查带 `SPDX-License-Identifier: GPL-3.0-or-later`。

SPDX 标识：`GPL-3.0-or-later`（代码） · `CC-BY-SA-4.0`（星表数据）

---

## 10. 发布构建（release 签名）

发布签名密钥**不放进仓库**，通过环境变量提供：

```powershell
$env:STARPOS_RELEASE_STORE_FILE="D:\\path\\to\\starpos-release.jks"
$env:STARPOS_RELEASE_STORE_PASSWORD="..."
$env:STARPOS_RELEASE_KEY_ALIAS="starpos-release"
$env:STARPOS_RELEASE_KEY_PASSWORD="..."
.\gradlew.bat :app:assembleRelease
```

产物：`app/build/outputs/apk/release/starpos-<version>-release.apk`。

未设置这些环境变量时，release 会退回 debug 签名（仅用于现场测试，不能作为正式发布签名）。
签名密钥和密码必须离线备份；丢失后将无法再更新已发布应用。

> 从 debug 签名版本切换到正式 release 签名版本时，Android 会因签名不同拒绝覆盖安装，
> 需要先卸载旧 debug 版本。

---

## 11. 时钟误差与位置误差（重要）

时间不是"辅助信息"，它直接参与地球自转相位（GAST）和天体位置计算。
**1 秒时间误差 = 15.041″ 经度误差**；换算成地面距离：

```text
Δ经度(°) = 0.00417806 × Δt(s)
东西向距离 ≈ 111.32 km/° × cos(纬度) × Δ经度(°)
```

| 时间误差 Δt | 经度误差 | 赤道 | 30°N/S | 45°N/S | 60°N/S |
| --- | --- | --- | --- | --- | --- |
| 0.1 s | 0.00042° | 46 m | 40 m | 33 m | 23 m |
| 1 s | 0.00418° | 465 m | 403 m | 329 m | 233 m |
| 10 s | 0.0418° | 4.65 km | 4.03 km | 3.29 km | 2.33 km |
| 60 s | 0.251° | 27.9 km | 24.2 km | 19.7 km | 14.0 km |
| **70 s** | **0.293°** | **32.6 km** | **28.2 km** | **23.0 km** | **16.3 km** |
| 300 s | 1.25° | 139.6 km | 120.9 km | 98.7 km | 69.8 km |

结论：

- **0.1 s 级**才对应几十米；**1 s 级**已对应约 0.4 km；**70 s** 在 30°N 约 **28 km** 的纯经度偏差；
- 星光模式下，时间误差主要旋转天球 → **经度**误差；纬度通常受影响较小，因此结果看起来"位置有值"并不代表时间没问题；
- 日月高度联合可把部分公共钟差作为参数估计，但在单天体/短弧几何下它与经度高度相关，不能当作"自动修正时钟"；
- 这个误差是**系统性**的，结果页的 1σ/95% 椭圆通常不会把它算进去；有 GNSS 真值时误差会直接体现，无真值时可能"看起来很正常"。

### 11.1 本机长期脱网的实际含义

- 一台脱网待机一年、与 NTP 差 **70 s** 的手机，平均频率偏差约 **2.2 ppm**，在普通晶振的正常范围内；
- 但 App 离线时**无法知道**真实偏差，只能用保守模型：`ClockMonitor` 按 **30 ppm** 估计漂移，超过 **7 天**未对时即标记 `STALE_TIME`，超过 1 s 不确定度也拒绝 T1/T2；
- 因此这种机器在现场应显示"时钟作废/需对时"，**不应**继续用它的时间出定位结果；如果仍能解出并给 T 级，属于需要排查的 bug；
- 操作建议：外场前用 NTP（或 GNSS 时间）对时；没有网络时，至少用已知可靠时间手动校准，并记录对时时刻；不要靠"一直待机"保持时间。

### 11.2 现场验收口径

| 目标误差 | 对时钟的要求（30°N 参考） |
| --- | --- |
| 约 50 m | 时间误差 < 0.12 s |
| 约 500 m | 时间误差 < 1.2 s |
| 约 5 km | 时间误差 < 12 s |
| T1 的 50 km 线 | 时间误差 < 约 120 s（但此时时间误差已占满预算，不应接受） |

实际使用中建议把 NTP 对时作为采集前必做步骤；时间不新鲜时，任何"看起来合理"的结果都只能当诊断，不能当定位结果。

---

## 12. 版本与编辑历史（补全至 0.9.131）

> 本节补齐旧 README 停留在 0.9.109 时缺失的迭代记录；完整逐轮细节见 [PROGRESS.md](PROGRESS.md)。

### 12.1 早期里程碑（0.9.x）

| 版本段 | 主要内容 |
|---|---|
| 0.9.28–0.9.49 | 夜间预览/太阳月亮预览、HDR 双曝光、NTP 曝光时间戳、六位置 IMU 零偏、手眼外参自标定、水镜/广角诊断 |
| 0.9.50–0.9.88 | 水镜配对、对准辅助、UI 重设计、联合解算 `JointSolver`、J2000/J2016 星表、日志浏览、存储清理/回收站、色觉辅助、自检与导出 |
| 0.9.89–0.9.101 | 设备参数外置零值、预检星垂、结果页第4 Tab、旧包类型推断、星垂自动评估/安全闸、GNSS 完整性、外参矩阵表示与指纹失效、T1 复跑/跨终端对时 |

### 12.2 0.9.102–0.9.131 逐版本说明

| 版本 | 关键变更 |
|---|---|
| 0.9.102 | 跨终端校准快照；飞机模式延迟对时流程 |
| 0.9.103 / 0.9.104 | 延迟对时真机验证；候选索引与流程整理 |
| 0.9.105 | 结果页延迟对时检查点 |
| 0.9.106 | 采集页相机参数固定/显示修正 |
| 0.9.107 / 0.9.108 | 12/21 外参/星垂失效排查；预览锁星对齐修正 |
| 0.9.109 | 非星空外参采集入口框架（PLUMB_CALIBRATION / DOTGRID_CALIBRATION 只打包不改配置） |
| 0.9.110 | 星垂拟合补 ICRS→TOD 岁差/章动；新增位置误差安全闸 |
| 0.9.111 | 修复 `StarVerticalTool.fit` 模长二次 toDegrees（5.68°误算325°）；新增12/22星包审计 |
| 0.9.112 | 修复锁星追踪 misses 无条件累加导致无标记 |
| 0.9.113 | 预览候选暗背景/小面积/近圆过滤；修复锁星圈画到建筑纹理 |
| 0.9.114 | 加入向量两两夹角法（后更名星对矢量几何法）；`PlateSolution.starPairAudit`自动审计 |
| 0.9.115 | 星对矢量法共识优化：夹角门限预筛、点乘支持度评分、单次加权Wahba精化 |
| 0.9.116 | 方法统一更名为“星对矢量几何法”：`StarPairGeometry`、`starPairAudit` 等；测试/HTML标签同步 |
| 0.9.117 | 室内双铅垂线方案B：人工选线工具（`PlumbCalibrationSolver`/`PlumbCalibrationScreen`）、候选JSON；当时旧候选1.164°（生产 gravity 改动前；后续重测候选约1.169°）；预览候选数显示/轨迹清理 |
| 0.9.118 | 成对 Profile（外参+星垂指纹）、冻结开关、未激活profile的新星垂拟合入口；ProfileScreen |
| 0.9.119 | Profile页“从已保存垂线候选创建profile（星垂暂0）”快捷入口 |
| 0.9.120 | **修复 `Precession.matrix` 反岁差方向**（约0.7°误差）；**修复PositionSolver重复地心→大地转换**（约0.17°/18.9km北偏）；`Synthetic`/测试同步；新参考系复评 |
| 0.9.121 | 生产接入曝光中点窗口+陀螺姿态补偿（`GravityWindow`）；恒星自行传播到拍摄历元；外部成对激活导入；手机active切换为垂线外参约1.169°+极小星垂约0.0567°；HTML Review与DE440s核验 |
| 0.9.122 | DE440s 预置到手机外部私有目录（此时仅显示/保存偏好）；引入 `stars-hybrid.bin`；星垂直范围 20/50/100/200；垂线选线搜索窗 15%（20–120 px）；点阵入口隐藏 |
| 0.9.123 | 独立 Kotlin `SpkReader`/`JplEphemeris` 读取 DE440s 并与参考值核对；`Planets.geocentric` 在 DE 已安装时走 DE；恢复 `stars-j2016.bin`，设置三选 J2000/HYBRID/J2016；星垂范围/垂线搜索窗 |
| 0.9.124 | 结果页默认使用当前 active profile（不再被旧包 calibration 快照覆盖）；修复 005013 等旧快照误差 |
| 0.9.125 | 结果页加“使用包内历史 calibration 快照”开关（默认关）；误差图自适应网格/自适应小范围椭圆 |
| 0.9.126 | 星空外参曾拆为采集+②b手动评估列表（`ext-`/EXTRINSIC）；`EphemerisProvider`/`geocentricTod`/`apparentTopocentric` 初版 |
| 0.9.127 | 恢复星空外参采集后自动评估并保留②b手动列表；`JointSolver` 行星种子切 provider |
| 0.9.128 | `Analyzer`/`SessionJointAnalyzer` 行星分支切 `planetGeocentricTod`；`apparentTopocentric` 加周年光行差 |
| 0.9.129 | 修正 DE440s 月球地心向量为 `3→301 − 3→399`；新增 `sunGeocentricTod`/`moonGeocentricTod` 并切上层日月调用 |
| 0.9.130 | `apparentTopocentric` 使用精确 WGS84 椭球观测者向量与 TDB−TT 周期项；版本 0.9.130-M2 (182) 已装手机 |
| 0.9.131 | **DE440s 随 APK 内置**（assets 原始 kernel + NOTICE，Store 不压缩），启动自动复制/校验 SHA-256 并安装；**移除 legacy/de440s 用户开关**，首页只显示自动就绪/回退；核心+预览+种子+`Moon.solve` 统一走 `EphemerisProvider`；修复站心观测者向量 m/km 单位错误；新增太阳/月亮站心视位置；新增 `KernelInstallerTest`/`EphemerisProviderTest`/生产 Dec2 行星点源审计/70 包混合星表评估；更新报告与 README |
| 0.9.132 | **IMU 任意姿态零偏拟合**：`ArbitraryPoseBiasCalibration`（代数球面初值+LM，径向残差 Σ(‖a_i−b‖−g)²，覆盖/抖动/残差警告）；新 `BiasCalibrationDialog`：12 s×至少6（建议8–12）个任意姿态、与已存零偏差值/等效倾斜对比、手动保存才生效；旧六面法保留历史。先记录旧零偏 25.3/−19.6/1.2 mg（高精度 25.331927/−19.578361/1.160718 mg，等效倾斜 1.83495°）到 `docs/diagnostics/imu-bias-before-arbitrary-fit.md` |
| 0.9.133 | **诊断日志修复**：DiagLog 每条立即 flush（原来20条）+ onStop flush + 格式化/ring/写文件同锁；新增 `recent()` 合并磁盘历史+当前内存（原日志浏览按文件/内存行数二选一，旧历史会盖住当前会话）；日志浏览/弹窗/分享改用 recent/flush；任意姿态标定新增全部 DiagLog 埋点（打开/采集/接受拒绝/拟合/保存/重置/报错）；`DiagLogMergeTest` 5 个；默认全套 82 suites/167 tests 通过；APK 已构建未安装（被0.9.134取代） |
| 0.9.134 | **保存锁定 + 全屏标定页 + 说明更新**：任意姿态“保存并生效”成功后按钮禁用并显示“已保存”，新增姿态/重新开始解除；`BiasCalibrationScreen` 独立全屏路由（无相机构成），入口移至设置→IMU标定，采集页不再承载IMU零偏；首页“原理说明”新增“IMU零偏与任意姿态拟合”，术语加任意姿态模长拟合/等效倾斜；“使用说明”新增任意姿态标定怎么用/诊断日志怎么用；旧六面法保留历史。安装验证见 PROGRESS §220 |

### 12.3 当前配置与验证状态（截至 0.9.132）

- 生产安装：`0.9.134-M2` / versionCode 186；APK 文件名 `starpos-0.9.134-M2-release.apk`，大小 **59,302,095 B**，SHA-256 `1DEBD375AC03AC893AB680D7A07D370657AE099EE1228048C891AB6FF6C07E89`（release 证书 CN=Star Position, SHA-256 指纹 25f913…f012a；已安装到手机，详见 `PROGRESS.md` 0.9.133/0.9.134 条目）；
- 当前手机 active profile：外参约 **1.169°**、星垂模长约 **0.0567°**（两位显示0.06°），成对绑定；旧 profile 保留未删除；
- 12/22 21有效帧修复后（垂线外参+零/极小星垂）：星图天顶θ中位约0.08°、位置中位约9–10 km/均值约9–12 km（统计帧数见对应报告）；
- `0.9.121` 的 `FieldAnalyzer.gravityAt` 已默认中点+陀螺补偿；`SkyIndex` 生产路径已使用拍摄时刻自行历元；
- 星历：`0.9.131` APK 内置 DE440s 自动启用（旧模型仅异常回退）；新增行星点源正式审计（Dec2，生产 Kotlin 站心 TOD）与扩大样本混合星表评估；
- IMU 零偏：`0.9.132` 起 UI 为任意姿态拟合（旧六面解保留代码历史）；`0.9.134` 把入口移到设置页并改为独立全屏页面（标定时相机不启用），修复保存后按钮可重复点击：保存成功锁定“已保存”。真机 12 姿态试采（0.9.132）新偏置 `25.54, −18.86, 1.18 mg`（模长31.77mg、倾斜1.824°、g9.7855、RMS0.0081 m/s²）与旧六面值 `25.33, −19.58, 1.16 mg` 差 `(+0.21,+0.72,+0.02) mg`、倾斜 −0.011°；用户已在 0.9.132 点保存，0.9.134 设置页/标定页显示当前已存 `(25.5, −18.9, 1.2) mg（12-23 21:15）`，日志记录精确拟合 `(25.54, −18.86, 1.18)`；试采评估见 `docs/diagnostics/imu-bias-arbitrary-pose-trial-20261223.md`；
- **未做/待做**：长时间曝光/手持 P1 真机验证、AccelMap 多模态联合拟合、NE/E 天区补采、月亮不过曝短帧+行星未饱和短曝的新绝对审计。

---

## 13. 函数词汇表（核心/公开函数）

> 全量 916 个 `fun/class/object/interface` 声明（含 private 辅助）见自动索引 [docs/function-index.md](docs/function-index.md)。下面按模块解释**入口和核心函数**；理解本项目的计算链路读这一节即可。

### 13.1 astro：时间、坐标与姿态

| 函数/成员 | 作用与输入输出 |
|---|---|
| `AstroTime.utcToJd / julianDay / ttFromUtc` | UTC/日期→儒略日、TT转换；星历/岁差计算的时间基础 |
| `Precession.matrix(jdTt)` | ICRS/J2000→当日平赤道；**已修为正向**（r3(zeta)…），数值回归RA+0.3456°/Dec+0.1502°@2026-12-22 |
| `Precession.nutationMatrix(jdTt)` / `icrsToTod(jdTt)` | 章动矩阵/合成ICRS→TOD；星图姿态转位置框架的关键 |
| `Aberration.apply(u,jdTt)` | 一阶周年光行差；DE440s `sun/moon/planetApparentTopocentric` 使用；旧 Meeus 月亮回退模型内部另有近似 |
| `Refraction.trueDirection / apparent / correctionArcsec` | 视方向↔真方向折射改正（Bennett，1010hPa/10℃），星图匹配和日月高度使用 |
| `SkyContext.at(utcMs)` | 返回GAST、jdTt、时间上下文 |
| `V.dot/cross/norm/unit/angle/fromRaDec/raOf/decOf` | 3维向量基础运算（点乘/叉乘/归一化/角距） |
| `SkyIndex(catalog, magLimit, epochJd)` / `vectorOf(i)` | 恒星检索索引；按参考历元+自行传播到拍摄时刻；`PlateSolver`用它匹配 |
| `CameraIntrinsics.unproject/project` | 像素↔相机单位方向；支持针孔/鱼眼及径向切向畸变参数 |
| `FrameAnalyzer.analyze(lum,w,h,thresholdSigma)` | 星点/亮斑连通域检测+质心/峰值/面积/aspect；PlateSolver输入 |
| `PlateSolver.solve(detections,...,upCam)` | 三角形哈希→候选姿态→Wahba精化→残差/匹配星/`starPairAudit`；输出 `PlateSolution` |
| `Attitude.wahba(cams, skys, weights)` | 加权Wahba/SVD求相机→天球最优旋转 |
| `StarPairGeometry.rotationFromStarPair / starPairResiduals / consensus / audit` | 两星向量构造候选姿态、全部星对夹角残差、共识支持度投票+加权Wahba精化、审计结果 |
| `GravityEstimator.estimate(accel,gyro,deviceToCamera)` | 旧路径：窗口平均加速度→device→camera单位重力；静止/倾角sigma判断 |
| `GravityWindow.estimate(imu,meta,orientation,bias,map)` | **P1新路径**：曝光中点±0.75s窗口、陀螺积分逐样本旋转补偿、bias→map、平均/sigma/静止判断 |
| `PositionSolver.solve(rotation,upCam,context,...)` | R_tod·upCam→TOD天顶→RA/Dec→经度/纬度（纬度=赤纬，不再二次地心转换）；可选误差椭圆/warnings |
| `TwoBody.solve(obs)` / `Moon.Site` / `Moon.altitudeRad` | 两体/多天体+重力up约束的位置/姿态候选；用于实验性行星/月亮土星联合定位 |
| `Moon.ephemerisAt / sunEphemerisAt / fitDisk / solveOrbit` | 旧 Meeus47 月亮、太阳视位置（TOD）；`fitDisk` 月缘圆拟合仍在生产审计使用；生产日月方向经 `EphemerisProvider` 优先 DE440s，旧模型仅回退 |
| `Planets.geocentric(body,utcMs)` / `Planets.all` | ICRF/J2000 地心几何位置：DE440s 已安装（默认）时返回 JPL 结果；旧低精度根数模型（误差数角分–0.4°）仅回退/对照；上层 TOD 请用 `EphemerisProvider` |
| `EphemerisProvider.planet/sun/moonGeocentricTod` | 太阳系统一 TOD 地心方向门面：DE440s 正常时走 JPL；否则回退旧 Meeus/根数模型（行星先正向岁差）；`isDe440sActive()` 查当前来源 |
| `EphemerisProvider.planet/sun/moonApparentTopocentric` | 统一站心视位置（TOD）：DE440s 路径含 TDB、光行时迭代、WGS84 椭球站心、周年光行差、岁差章动；旧回退只能返回地心 TOD（质量降级） |
| `JplEphemeris.geocentric/geocentricTod/apparentTopocentric` | SPK 求值核心：地心几何、TOD、站心视位置；`moonApparentTopocentric`/`sunApparentTopocentric` 同样从 SSB 目标减速时刻−观测时刻地球−站心计算；`geocentric` 供 ICRF 对照；内置后由 `EphemerisAvailability` 自动安装 |
| `KernelInstaller.installFrom/isValid/sha256` | 内置 DE440s 流式复制与 SHA-256 校验（`.tmp` 原子替换）、完整性检查；纯 JVM 可单测 |
| `EphemerisAvailability.ensureInstalled/statusText` | Android 启动自动就绪：复用已校验外部/应用目录 kernel 或从 assets 安装；失败回退旧模型并记录原因；首页只显示状态，无来源开关 |
| `AccelMapCalibration.solve/applyMap` | 星图/重力样本拟合3×3 IMU刻度/轴间矩阵S（当前仅离线工具，不自动写入） |
| `ArbitraryPoseBiasCalibration.solve(samples, poseStds)` | **0.9.132 新**：任意姿态零偏拟合；模型 a_i=b+g·u_i、‖u_i‖=1；代数球面初值+LM 最小化 Σ(‖a_i−b‖−g)²，同时求 b、g；检查姿态方向覆盖/抖动/径向残差并输出 warnings；至少6个姿态，建议8–12个；只拟合零偏+重力模长 |
| `BiasCalibrationScreen`（ui，0.9.134 重命名/改写） | 任意姿态标定全屏页面（设置→IMU标定进入；不组合相机预览）：任意稳定姿态静置12 s自动采集、至少6个自动求解、显示旧/新零偏 Δ/倾斜/g/RMS/警告、各姿态均值与残差；仅点击“保存并生效”才写 `AccelBiasStore`（否则旧零偏保留）；保存成功后按钮锁定“已保存”，新增姿态/重新开始解除；全屏不启用相机 |
| `Synthetic.render(catalog,scene)` | 合成星空/IMU/GNSS打包，用于端到端和回归测试 |
| `DeviceFrame.cameraFromDevice / deviceToCameraRear` | 按SENSOR_ORIENTATION把设备系转换到相机系 |

### 13.2 field：采集包、分析、外参/星垂/Profile

| 函数/成员 | 作用 |
|---|---|
| `BundleReader.open/loadFrame/frameMetas/readImu/readGnss/readNotes` | 读取ZIP/目录采集包：帧RAW16/8、IMU、GNSS、元数据；旧包缺字段兼容 |
| `FrameMeta.utcMs` | 优先 `utcExposureMidMs` 曝光中点修正UTC，否则回退 `wallClockUtcMs`；星图/星历/联合解算统一使用 |
| `FieldAnalyzer.analyze(reader,catalog,extrinsic,starVertical,...)` | 单会话全链路分析：星图姿态/位置、日月高度、两体/行星候选、真值误差；返回 `SessionAnalysis` |
| `FieldAnalyzer.gravityAt(imu,meta,orientation,anchorNs,extrinsic,bias,map)` | 重力入口；默认先走 `GravityWindow` 中点+陀螺补偿，不足回退旧窗口；最后乘 extrinsic |
| `ExtrinsicConfig.load(file) / toJson / matrix / fingerprint / applyTo / maxMappingDiffDeg` | 外参矩阵（小旋转+可选完整m）、读写/JSON、稳定指纹、作用到相机方向、角度比较/安全闸 |
| `StarVertical.load/toJson/correctUp/magnitudeDeg` | 星光专用垂直修正dt；`correctUp` 在设备系小旋转后经E·Mdev还原到相机系；文件带外参指纹 |
| `StarVerticalTool.starPackages/evaluate/fit/fitWith/autoEvaluateAndWrite/safetyReasons/positionReasons/write` | 星垂包扫描、当前vs候选评估、自由拟合dt（可指定profile外参）、自动/强制写入安全闸、写文件（active冻结阻止） |
| `PlumbCalibrationSolver.fitLine/fitFrame/solve` | 人工点击线段→垂直搜索线脊→总最小二乘→两线消失点→IMU Wahba候选外参；fitFrame输出每帧结果，solve做安全闸 |
| `CalibrationProfiles.ensureInitialized/list/createProfile/switchTo/setFrozen/saveStarVertical/fitStarVertical/importExternalPairIfPresent` | 成对外参/星垂档案迁移/列表/创建、原子切换、冻结保护、保存/拟合星垂、外部成对导入（校验指纹后切换） |
| `DeviceParams.ensureInitialized/starVertical/invalidateStarVerticalAfterExtrinsic` | 首次写零参数；读取与当前外参指纹匹配的星垂；外参变化时旧星垂备份移除 |
| `ImuShake.analyze(rows,anchorNs)` | 半窗漂移/陀螺均值/倾角sigma统计 |
| `ExtrinsicEstimator.estimate(reader,catalog)` | 星空手眼外参估计（短曝光、多姿态、相对旋转） |
| `JointSolver` / `SessionJointAnalyzer` | 多包联合位置解、FixObs/AltObs处理、HDR行星三体等实验分支；输出FixObs/高度/残差 |
| `PlumbCalibrationStore.saveCandidate/loadCandidate` | 只保存/读取候选外参JSON（`extrinsic-plumb-candidate.json`），不改active |
| `AccelMapCalibration` / `FieldAnalyzer.accelBias/accelMap` | 加速度计偏移/矩阵候选路径；当前默认仍由 `AccelBiasStore` 管理 |

### 13.3 android/core/ui 关键入口

| 函数/成员 | 作用 |
|---|---|
| `StarCamera` (`openPreview/probeStars/analyzeProbe/resetProbe`) | Camera2预览、找星探针、预览候选过滤/锁星支撑；`PreviewProbe.starCandidateCount`区分候选与原始亮点 |
| `FieldSessionController` (`startCapture/setPreviewMode/startStarProbe/gravityAt`) | 采集状态机、手动标定、实时预览/锁星轨迹、NTP/星历对时接入 |
| `CatalogHolder.catalog/index` | HYG星表/索引进程内缓存（J2000/HYBRID默认/J2016） |
| `CalibrationProfiles`（android包） | 成对profile管理、切换/冻结、外部成对导入、按profile拟合星垂 |
| `ClockMonitor/AndroidTimeSource/SNTP`（core） | 自动NTP、offset/uncertainty/stale判定，为曝光中点UTC和定位提供时间质量 |
| `StarPosApp` / `FieldScreen` / `ProfilesScreen` / `PlumbCalibrationScreen` / `ResultsScreen` | Compose UI顶层；导航/预检/采集/标定/Profile/结果展示 |
| `make_zenith_review.py` / `verify_de440s.py` / `build_function_index.py` | HTML Review生成、DE440s对比核验、全量函数索引生成 |

> 函数索引是机器提取的，签名/行号可定位源码；本项目对函数/对象的详细行为以源码与本文件为准。新增/重命名公共函数后请运行 `python tools/build_function_index.py` 更新索引。

## 14. 专业术语、缩写词汇表

| 术语/缩写 | 含义/在本项目中的位置 |
|---|---|
| GNSS | 全球导航卫星系统（GPS/北斗等）；采集真值和现场定位参考 |
| NTP / SNTP | 网络时间协议/简化版；对时并估计UTC offset/uncertainty |
| UTC / TT / TDB / TAI | 协调世界时/地球时/质心力学时/国际原子时；星历用TDB/TT，元数据用UTC |
| JD / jdTt / JD_UTC | 儒略日；`jdTt`为TT历元，星历DE用TDB儒略日 |
| ICRS / J2000 | 国际天球参考系/J2000历元；星表/DE440输出常用 |
| TOD | 真赤道真春分点（True of Date）；星图姿态转位置、日月视位置使用 |
| RA / Dec | 赤经/赤纬 |
| GAST / LST | 格林尼治/本地视恒星时；经度=RA−GAST |
| 岁差 / 章动 | 地轴长期进动/周期摆动；`Precession.icrsToTod` |
| 光行时 / 周年光行差 / 站心视差 | 太阳系天体视位置修正项；DE440s `*ApparentTopocentric` 已实现（光行时迭代、WGS84 椭球站心、周年光行差），地心 TOD 不含这些项 |
| WGS84 | 地球椭球参考系；当前`PositionSolver`直接用天文/大地纬度近似，旧的e²二次转换已移除 |
| ENU / UTM | 东-北-天本地切平面/通用横轴墨卡托投影；结果页坐标显示 |
| 外参 E (Extrinsic) | 相机↔IMU/安装修正；`ExtrinsicConfig`；矩阵 m/指纹 |
| 内参 K | fx/fy/cx/cy及畸变；`CameraIntrinsics` |
| StarVertical / dt | 星光分支经验设备系小倾角修正；只进PositionSolver模型天顶；必须绑定外参指纹 |
| Profile | 成对外参+星垂配置；可冻结/切换；切换原子写active文件 |
| 冻结 Frozen | profile保护位；禁止写入/自动改写；active冻结时拒绝外部导入 |
| accel bias / accel map | 加计零偏/3×3刻度轴间矩阵；六面法或任意姿态模长拟合只能估 bias（+g），S 需 AccelMap 多模态/星图自标定验证；0.9.132 起 UI 用任意姿态拟合并保留旧六面解对照 |
| 曝光中点 | 采集帧有效姿态时刻≈sensor_timestamp+exposure/2；P1窗口中心 |
| IMU | 惯性测量单元（加速度计+陀螺）；`ImuRow` |
| P1 | 本文档中的P1：曝光中点重力窗口+陀螺姿态补偿（已在0.9.121默认接入） |
| 半窗漂移 | 窗口前半/后半平均重力夹角；`ImuShake.driftDeg`；P1判断量 |
| 星图匹配 / Plate Solve | 星点检测→三角形/星对→对应星表→姿态R/Wahba |
| Wahba / Procrustes | 向量配置最小二乘求旋转；`Attitude.wahba`；需det=+1避免镜像 |
| 星对矢量几何法 | 任取两星向量构造候选姿态，所有候选按支持度共识+加权Wahba；原名“两两法” |
| 共识支持度 | 候选姿态下落在角度容差内的匹配星数/总星数 |
| RANSAC / SVD / Hessian | 随机一致采样/奇异值分解/二阶导数矩阵，用于姿态、残差与可辨识性 |
| 单星 RMS / Δθ / θ | 星点角残差RMS；模型天顶与星图天顶夹角；越小位置越准 |
| 真值误差 / de,dn | 与GNSS真值比；东向/北向公里误差 |
| T1 / T2 | 历史上的精度等级/验收目标（非国际标准）；T1约≤50km，T2更宽；仅作内部目标 |
| HDR 双曝光 | 同一次采集短帧拍月亮+长帧拍暗行星/背景；注意月亮/行星饱和质心偏差 |
| PSF / FWHM / 圆面拟合 | 点扩散函数/半高全宽/行星月面盘中心拟合；饱和时须降曝光或边缘拟合 |
| FOV / ROI / Bortle | 视场/感兴趣区域/光污染等级 |
| 折射 Bennett | 地平附近大气折射改正，星图/日月高度使用 |
| 光轴 / upCam / upStar / upModel | 相机光轴/相机系重力模型方向/星图解算真天顶/外参+星垂模型天顶 |
| DE440s / SPK / Type2 | NASA JPL数值行星历表短版（1849–2150）/NAIF SPK格式/切比雪夫段Type2；`ephemeris/de440s/` 原始文件 + `app/src/main/assets/de440s.bsp` 随 APK 内置自动启用 |
| 中心天体/站心/地心/日心 | 位置参考中心；DE440有太阳系质心/地球质心/站心视差 |
| 光行时迭代 | 太阳/月亮/行星按光发出时刻位置反复求视方向；`JplEphemeris.lightTimeGeocentric` 已实现 4 次迭代 |
| AccelMap联合拟合 | 星图+日月高度+垂线+点阵共同约束对称S/bias/E，防止S吸收参考系误差 |
| 自行 (proper motion) / 历元传播 | 恒星角位置随时间移动；`SkyIndex(epochJd)`按拍摄时刻传播；影响约角秒级 |
| 露水/水镜/镜像 | 水面反射像辅助定天顶；当前诊断/实验分支 |
| RAW16 / YUV / ISO / exposureNs | 图像格式/感光度/曝光时长（纳秒）；元数据内 |
| 星垂失效 | 外参变化后旧星垂指纹不匹配，运行时不应用（避免错误修正） |
| 静态质量 / valid | 加速度波动/陀螺门限、样本数≥5等对gravity的有效性判断 |
| 1σ / 95% 概率椭圆 / CEP95 | 随机误差统计量与结果页误差椭圆；不包含慢变系统误差 |
| 星表 HYG v41 | 项目亮星星表；CC BY-SA 4.0；J2000/HYBRID（J2026.5默认）/J2016 派生，三套均随 APK 内置 |
| 第三方 DE440s 数据许可 | NASA/JPL U.S. Government public domain；`@node-jhora/ephe`包装代码另有source-available许可，本项目未复制其代码 |

## 15. DE440s 集成现状（0.9.131：已随 APK 内置并自动启用）

### 15.1 交付形态与启动流程

- **已内置**：`app/src/main/assets/de440s.bsp` 为 NASA/JPL 原始未修改 kernel（32,726,016 B，SHA-256 `c1c7feeab882263fc493a9d5a5b2ddd71b54826cdf65d8d17a76126b260a49f2`，1849-12-26–2150-01-22），同目录 `de440s-NOTICE.md` 保留来源/引用/许可说明；Gradle 设 `noCompress += "bsp"`，APK 内以 Store 方式存放（debug APK 实测条目 `assets/de440s.bsp` 32,726,016 B、compress method 0）。
- **自动安装**：`MainActivity.onCreate` 调 `EphemerisAvailability.ensureInstalled`。优先复用外部私有目录或应用 `filesDir` 中已通过完整性校验的文件；否则从 assets 流式复制到 `filesDir/de440s.bsp.tmp`，边写边算 SHA-256，长度/哈希匹配后原子替换为 `de440s.bsp`，再 `JplEphemeris.install`。原先已推送到手机外部私有目录的同一 kernel 可继续复用，不需重复复制。
- **无来源开关**：`ephemeris_provider` 偏好与首页 legacy/de440s 切换已删除；首页状态只显示“DE440s 自动启用 …”或“旧星历回退 … 原因”。只有全部候选文件无效且内置资产安装/解析失败时才回退旧模型。
- **未裁剪**：只用太阳/月亮/五颗行星仍需约 28.1 MiB 的段，相对原始 31.2 MiB 仅省约 3 MiB，且重打包会失去原始 SHA 可校验性；因此随 APK 保留完整原文件。

### 15.2 已落地的模块/API

```text
astro/ephemeris/SpkReader.kt       纯 Kotlin NAIF DAF/SPK Type2 Chebyshev 读取
astro/ephemeris/JplEphemeris.kt    DE440s 高层：ICRF 几何 / 地心 TOD / 站心视位置
astro/ephemeris/KernelInstaller.kt 流式复制+长度/SHA-256 校验+原子落盘；isValid/sha256
android/EphemerisAvailability.kt   启动自动安装/复用/回退、状态文本；无用户选择
astro/EphemerisProvider.kt         太阳系统一门面（核心分析/解算/预览）
```

实际方法：

- `JplEphemeris.geocentric(body, utcMs)`：ICRF/J2000 地心几何位置（旧调用/数值对照约定）；
- `JplEphemeris.geocentricTod(body/…Sun/Moon)`：ICRF 几何→岁差章动 TOD 地心方向；
- `JplEphemeris.apparentTopocentric(body, utcMs, latDeg, lonDeg)`：行星站心视位置（TOD）；
- `JplEphemeris.sunApparentTopocentric(utcMs, latDeg, lonDeg)`、`moonApparentTopocentric(...)`：太阳/月亮站心视位置（TOD）；
- `EphemerisProvider.*GeocentricTod` / `*ApparentTopocentric`：生产统一入口；DE 不可用时回退旧模型，站心方法回退为地心 TOD；
- `EphemerisProvider.isDe440sActive()`：当前是否 DE 生效；首页/测试用。

### 15.3 计算口径

1. **时间**：UTC→TT（当前 TT−UTC=69.184 s）→TDB（加周期项 ~1.657 ms·sin g，见 `tdbSec`）；SPK 段覆盖 1849–2150，越界抛错由调用方 `runCatching` 回退/跳过；
2. **月球向量**：由 SPK `0→3`（SSB→EMB）、`3→399`（EMB→Earth）、`3→301`（EMB→Moon）组合；地心月球 = `3→301 − 3→399`，地球 = `0→3 + 3→399`；太阳 = `0→10`；行星含 Mercury/Venus 质心偏移段；
3. **站心观测量**：`moonApparentTopocentric`/`sunApparentTopocentric`/`planetApparentTopocentric` 对 SSB 目标做 4 次光行时迭代（目标取减速时刻、地球固定在观测时刻），减 WGS84 椭球观测者地心向量（`6378.137 km` 尺度，注意 SPK 单位 km；此前 m/km 混用把视差放大约 1000 倍，水星站心/地心差曾达 1.955°，0.9.131 修复后为 0.0031°，测试锁定该量级），加一阶周年光行差，再 ICRS→TOD（岁差+章动）；
4. **不包含**：大气折射（由上层高度模型/观测处理）、高阶光行差、引力偏折、太阳/行星盘面形状修正；本轮残差量级 ~30″–130″，这些在 1″ 级审计前需另补；
5. **视半径注意**：`Moon.Ephemeris.angularRadiusRad` 固定用月球半径 1737.4 km，只适用于月球；太阳请用 `acos/atan(696340 / distanceKm)`（预览已改）。

### 15.4 验证与审计（本轮）

- 单元：`KernelInstallerTest` 断言 assets 大小/SHA 与原始 kernel 一致、流式安装成功且临时文件清理、坏哈希/短/超长流拒绝且旧目标不被破坏；`EphemerisProviderTest` 断言安装后 provider 走 DE（与旧模型可区分）、卸载后回退一致、站心-地心差与月/日视差符号量级；`JplEphemerisTest` 对参考位置/距离；
- 行星点源正式审计：`PlanetPointSourceAuditTest` + `docs/diagnostics/planet-point-source-audit-dec2.md` + CSV：Dec2 月+火+木，生产 DE440s/统一站心 TOD + `Moon.fitDisk` 后月–火/月–木残差约 **+118.2″/+129.5″**，火–木 **−28.3″**；旧饱和质心月–行约 **+500.9″/+521.7″**（0.14° 级），证明主要偏差是月亮质心而非历表；旧混合框架残差约 +0.17–0.18° 是漏月亮视差与框架混用的误差抵消；
- 混合星表：`MixedCatalogEvalAllTest` 对 70 个星包（2026-12-22 两批 69 个单帧包 + 2026-12-07 1 个 5 真实帧旧包；内部叠加帧 −1 不计）共 74 个真实帧对照 J2000/HYBRID/J2016；全帧有解 23/74（31.1%），三套有解/失败/匹配完全一致；配对误差差均值 ≤0.12 m、最大 1.2 m，RMS 差最大 0.02″；结论：三套星表等价到亚米/百分之一角秒量级，当前瓶颈是星图求解率（PLATE_SOLVE_FAILED 25、TOO_FEW_MATCHED_STARS 16、TRAILING 8、NOT_STATIC 2），不是星表历元；两批新数据同夜，仅 Dec07 包跨夜，非完整跨月；结果见 `docs/diagnostics/mixed-catalog-eval-20261222.md` 与 CSV；
- 尚未做：月亮不过曝短帧+行星未饱和的新夜天数据绝对姿态审计；70 包均为同夜/两批且无跨月，旧 Dec7 包结果见评估报告限制。

### 15.5 体积与许可

- 内置后 APK 体积增加约 32.7 MB（未压缩 asset）；release 为 **59,269,323 B**（约 56.5 MiB，较 0.9.130 release 的 26,540,939 B 增加约 32.8 MB），SHA-256 `8217C2E9B9C8AC2CACAF5CAD3532D13E7C3E30D7B806BD19D10DA99E826BEFD2`；debug 为 68,945,364 B（未签名存档；正式安装以 release 为准）；
- NASA/JPL DE440s 原始数据为 U.S. Government public domain，可随 APK 复制/再分发并保留引用（Park et al. 2021, AJ 161:105）；本项目只提取未经修改的 NASA 数据文件，未复制 npm 包装包 `@node-jhora/ephe` 的 source-available 代码；APK 内 `assets/de440s-NOTICE.md` 与 `ephemeris/de440s/README.md` 记录来源/校验/许可。
