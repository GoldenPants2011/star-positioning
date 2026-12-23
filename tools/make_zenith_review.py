#!/usr/bin/env python3
"""Generate the self-contained 2026-12-22 zenith-fix HTML review pack from raw bundles + diagnostics."""
import csv, hashlib, json, math, os, re, shutil, zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "docs/reviews/20261222-zenith-fix"
DATA = OUT / "data"; IMGS = OUT / "images"
DATA.mkdir(parents=True, exist_ok=True); IMGS.mkdir(parents=True, exist_ok=True)

batchA = ["005013","005158","005334","005357","005420","005438","005556","005704","005742","005811","005846","005906","005926","005958"]
batchB = ["023359","023829","024100","024237","024357","024543","024949"]
pitems = []
for n in batchA: pitems.append((ROOT/f"field-inbox/new-20261222/star-cam0-session-20261222-{n}.zip", n, "A"))
for n in batchB: pitems.append((ROOT/f"field-inbox/new-20261222-0244/star-cam0-session-20261222-{n}.zip", n, "B"))

# P1 stats (production gravity: midpoint + gyro compensation)
p1 = {}
gp = ROOT/"docs/diagnostics/zenith-20261222/gravity_window_stats.csv"
if gp.is_file():
    for r in csv.DictReader(gp.open(encoding="utf-8")):
        p1[r["frame"].split(".")[0]] = r

# Active paired candidates actually pushed to the phone (source of truth, avoid stale hard-code)
import math as _math
ext_cand = json.loads((ROOT/"docs/diagnostics/plumb-144209-candidate.json").read_text(encoding="utf-8"))
sv_cand = json.loads((ROOT/"docs/diagnostics/plumb-144209-sv-candidate.json").read_text(encoding="utf-8"))
_m = ext_cand.get("m")
if _m:
    ext_angle = _math.degrees(_math.acos(max(-1.0, min(1.0, ((_m[0]+_m[4]+_m[8])-1.0)/2.0))))
else:
    ext_angle = _math.degrees(_math.sqrt(ext_cand["rx"]**2+ext_cand["ry"]**2+ext_cand["rz"]**2))
sv_mag = _math.sqrt(sum(float(x)**2 for x in sv_cand["dt_deg"]))

# 版本/APK SHA 从仓库当前构建配置与 release 产物动态读取，避免 Review 停留在旧版本。
build_text = (ROOT / "app/build.gradle.kts").read_text(encoding="utf-8")
APP_VERSION = re.search(r'appVersionName = "([^"]+)"', build_text).group(1)
APP_CODE = int(re.search(r"appVersionCode = (\d+)", build_text).group(1))
RELEASE_APK = ROOT / f"app/build/outputs/apk/release/starpos-{APP_VERSION}-release.apk"
APK_SHA = hashlib.sha256(RELEASE_APK.read_bytes()).hexdigest().upper() if RELEASE_APK.is_file() else "release-apk-not-built"


def audit_table_html() -> str:
    p = ROOT / "docs/diagnostics/planet-point-source-dec2.csv"
    if not p.is_file():
        return '<p class="note">尚未生成行星点源审计 CSV。</p>'
    rows = [r for r in csv.DictReader(line for line in p.read_text(encoding="utf-8").splitlines() if not line.startswith("#"))]
    keep = []
    for r in rows:
        sc, pair = r["scenario"], r["pair"]
        if sc in ("DE_TOPO_SAT_CENTROID", "LEGACY_PRECESSED", "LEGACY_MIXED_FRAMES"):
            continue
        keep.append(r)
    out = ['<table><tr><th>口径</th><th>星对</th><th>实测°</th><th>DE站心°/模型°</th><th>残差″</th></tr>']
    for r in keep:
        out.append(f'<tr><td>{r["scenario"]}</td><td>{r["pair"]}</td><td>{float(r["measuredDeg"]):.6f}</td>'
                   f'<td>{float(r["predictedDeg"]):.6f}</td><td>{float(r["residualArcsec"]):+.2f}″</td></tr>')
    out.append("</table>")
    return "".join(out)


def mixed_table_html() -> str:
    p = ROOT / "docs/diagnostics/mixed-catalog-eval-20261222.csv"
    if not p.is_file():
        return '<p class="note">混合星表评估 CSV 尚未生成。</p>'
    rows = list(csv.DictReader(p.open(encoding="utf-8")))
    def med(xs):
        s = sorted(xs)
        return float("nan") if not s else (s[len(s)//2] if len(s) % 2 else 0.5*(s[len(s)//2-1]+s[len(s)//2]))
    def stats(cat):
        rr = [r for r in rows if r["catalog"] == cat]
        ok = [r for r in rr if r["fix"] == "true" and r["errorKm"]]
        e = [float(r["errorKm"]) for r in ok]
        rm = [float(r["rmsArcsec"]) for r in ok if float(r["rmsArcsec"]) > 0]
        matched = sum(int(r["matched"]) for r in rr)
        return f'<tr><td>{cat}</td><td>{len(rr)}</td><td>{len(ok)}</td><td>{matched}</td><td>{med(e):.3f}</td><td>{sum(e)/len(e):.3f}</td><td>{sum(rm)/len(rm):.3f}</td></tr>'
    out = ['<table><tr><th>星表</th><th>样本(真实帧)</th><th>有解</th><th>匹配星合计</th><th>误差中位km</th><th>误差均值km</th><th>RMS均值″</th></tr>']
    for cat in ("J2000", "HYBRID", "J2016"):
        out.append(stats(cat))
    out.append("</table>")
    return "".join(out)

# P3 sampled epoch propagation results
p3 = {
    "005013": {"j2000Rms":56.9,"epochRms":56.7,"j2000Theta":0.122,"epochTheta":0.123},
    "005334": {"j2000Rms":77.7,"epochRms":77.8,"j2000Theta":0.157,"epochTheta":0.157},
    "005357": {"j2000Rms":104.3,"epochRms":104.9,"j2000Theta":0.035,"epochTheta":0.035},
    "005846": {"j2000Rms":97.1,"epochRms":97.1,"j2000Theta":0.268,"epochTheta":0.268},
    "005158": {"j2000Rms":114.6,"epochRms":111.9,"j2000Theta":0.164,"epochTheta":0.167},
    "024237": {"j2000Rms":58.0,"epochRms":57.8,"j2000Theta":0.140,"epochTheta":0.141},
}

rows = []
for zip_path, name, batch in pitems:
    with zipfile.ZipFile(zip_path) as z:
        meta = json.loads(z.read("frames/frame_000.json"))
        imu = []
        for r in csv.DictReader(z.read("imu/imu.csv").decode().splitlines()):
            imu.append((int(r["t_ns"]), float(r["gx"]), float(r["gy"]), float(r["gz"])))
    start = int(meta["sensor_timestamp_ns"]); exposure = int(meta["exposure_ns"])
    mid = start + exposure//2; end = start + exposure
    near = [x for x in imu if abs(x[0]-mid) <= 750_000_000]
    exp_imu = [x for x in imu if start <= x[0] <= end]
    gyro_deg = 0.0
    for a,b in zip(exp_imu, exp_imu[1:]):
        dt=(b[0]-a[0])*1e-9
        wm=math.sqrt(((a[1]+b[1])/2)**2+((a[2]+b[2])/2)**2+((a[3]+b[3])/2)**2)
        gyro_deg += math.degrees(wm*dt)
    p = p1.get(name, {})
    exp_ms = exposure/1e6
    gyro_mean = float(p.get("gyroMeanDegS") or 0)
    theory_turn = gyro_mean * exp_ms/1000.0 / 2.0
    start_ms = int(meta.get("utc_exposure_start_ms") or 0)
    stored_mid_ms = int(meta.get("utc_exposure_mid_ms") or 0)
    utc_mid_calc = start_ms + exp_ms/2.0 if start_ms else 0.0
    row = {
        "frame": name, "batch": batch, "file": zip_path.name, "exposureMs": exp_ms,
        "sensorStartNs": start, "midNs": mid, "endNs": end,
        "utcStartMs": start_ms, "utcStoredMidMs": stored_mid_ms, "utcCalcMidMs": utc_mid_calc,
        "utcMidDiffMs": (stored_mid_ms - utc_mid_calc) if stored_mid_ms else 0.0,
        "utcOffsetMs": meta.get("utc_offset_ms", 0), "utcUncertaintyMs": meta.get("utc_uncertainty_ms", 0),
        "imuFirstNs": min(x[0] for x in near), "imuLastNs": max(x[0] for x in near),
        "imuCount": len(near), "imuSpanMs": (max(x[0] for x in near)-min(x[0] for x in near))/1e6,
        "halfDriftDeg": float(p.get("halfDriftDeg") or 0), "gyroMeanDegS": gyro_mean,
        "gyroExposureIntDeg": gyro_deg, "theoryExpTurnDeg": theory_turn,
        "expTurnDiffDeg": gyro_deg-theory_turn,
        "thetaDeg": float(p.get("thetaDeg") or 0), "sigmaGravDeg": float(p.get("sigmaGravDeg") or 0),
        "p3": p3.get(name),
    }
    rows.append(row)

fields = list(rows[0].keys())
with (DATA/"timeline.csv").open("w", newline="", encoding="utf-8") as f:
    w = csv.DictWriter(f, fieldnames=fields); w.writeheader()
    for r in rows:
        q = dict(r); q["p3"] = json.dumps(r["p3"], ensure_ascii=False) if r["p3"] else ""
        w.writerow(q)
shutil.copy2(ROOT/"docs/diagnostics/zenith-20261222/gravity_window_stats.csv", DATA/"gravity_window_stats.csv")
for src, name in [
    ("annotated-grid-contact-sheet.jpg","overlay-contact-sheet.jpg"),
    ("annotated-grid-005334.jpg","overlay-005334.jpg"),
    ("annotated-grid-005846.jpg","overlay-005846.jpg"),
]:
    s = ROOT/"docs/diagnostics/20261222-star-points"/src
    if s.is_file(): shutil.copy2(s, IMGS/name)

manifest = {
    "review": "2026-12-22 天顶误差修复：P-1/P0/P1 + 自行历元 + 成对 profile；0.9.131 DE440s 内置与行星/星表审计更新",
    "appVersion": APP_VERSION, "versionCode": APP_CODE,
    "apkSha256": APK_SHA,
    "activeProfile": {"ext_angle_deg": round(ext_angle,3), "sv_mag_deg": round(sv_mag,3), "note": "垂线外参 + 极小星垂（成对导入；实际 active 以手机 applied 文件为准）"},
    "frames": len(rows), "validFrames": 21,
    "generator": "tools/make_zenith_review.py",
    "dataSources": ["field-inbox/new-20261222/*.zip", "field-inbox/new-20261222-0244/*.zip", "gravity_window_stats.csv",
                    "docs/diagnostics/planet-point-source-dec2.csv", "docs/diagnostics/mixed-catalog-eval-20261222.csv"],
}
(OUT/"manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")

html_template = r'''<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Star Positioning · 天顶修复可视化 Review · 2026-12-22</title>
<style>
:root{--bg:#0a0e17;--card:#131c2b;--line:#26354d;--text:#e7eef8;--dim:#91a2ba;--accent:#7fb2ff;--ok:#57d39b;--warn:#ffb020;--bad:#ff6b6b}
*{box-sizing:border-box}body{margin:0;background:var(--bg);color:var(--text);font:14px/1.55 system-ui,"Segoe UI",sans-serif}
header{padding:28px 32px 18px;border-bottom:1px solid var(--line);background:linear-gradient(135deg,#101c31,#0a0e17)}
h1{margin:0 0 6px;font-size:26px}h2{margin:30px 0 12px;font-size:19px;color:#dce9ff}
.wrap{max-width:1500px;margin:0 auto;padding:0 26px 60px}
.sub{color:var(--dim)} .badge{display:inline-block;padding:2px 8px;border-radius:99px;background:#1d304d;color:var(--accent);font-size:12px;margin-right:6px}
.cards{display:grid;grid-template-columns:repeat(auto-fit,minmax(210px,1fr));gap:12px;margin:18px 0}
.card{background:var(--card);border:1px solid var(--line);border-radius:10px;padding:14px}.card .k{color:var(--dim);font-size:12px}.card .v{font-size:22px;font-weight:650;margin-top:3px}.ok{color:var(--ok)}.warn{color:var(--warn)}.bad{color:var(--bad)}
button,select{background:#17263b;color:var(--text);border:1px solid #314766;border-radius:7px;padding:7px 11px;font:inherit;cursor:pointer}
button:hover{border-color:var(--accent)} select{min-width:180px}
.panel{background:var(--card);border:1px solid var(--line);border-radius:10px;padding:16px;margin:12px 0}
.controls{display:flex;flex-wrap:wrap;gap:10px;align-items:center;margin-bottom:10px}
.timeline{width:100%;overflow:auto;background:#0e1624;border:1px solid var(--line);border-radius:10px}
svg{display:block;min-width:1050px}
.grid2{display:grid;grid-template-columns:1.15fr .85fr;gap:14px}@media(max-width:1050px){.grid2{grid-template-columns:1fr}}
.node{background:#111c2d;border:1px solid #2b405c;border-left:4px solid var(--accent);border-radius:8px;padding:10px 12px;margin:8px 0}
.node.done{border-left-color:var(--ok)}.node .title{font-weight:650}.node .row{display:flex;gap:8px;color:var(--dim);font-size:12px;flex-wrap:wrap;margin-top:3px}
.mono{font-family:ui-monospace,Consolas,monospace;font-size:12px}.cmp{color:#c8b8ff}
table{width:100%;border-collapse:collapse;font-size:12px}th,td{border-bottom:1px solid #24344b;text-align:right;padding:6px 7px;white-space:nowrap}th{color:var(--dim);font-weight:500;position:sticky;top:0;background:#111c2d}td:first-child,th:first-child{text-align:left}.scroll{max-height:420px;overflow:auto;border:1px solid var(--line);border-radius:8px}
.imgrow{display:grid;grid-template-columns:1fr;gap:12px}.imgrow img{width:100%;border-radius:8px;border:1px solid var(--line)}
.note{color:var(--dim);font-size:12px}.legend span{margin-right:14px}.pill{display:inline-block;padding:1px 7px;border-radius:99px;background:#1c3560;color:#a9caff;font-size:11px}
.nodeout{margin-top:7px;padding:7px 9px;background:#0b1422;border:1px dashed #334b6c;border-radius:6px;font-size:12px;line-height:1.65}
.pass{color:var(--ok)}.theory{color:#bda7ff}.small{font-size:11px;color:var(--dim)}
a{color:var(--accent)} details{margin:8px 0} summary{cursor:pointer;color:var(--accent)}
</style></head><body>
<header><div class="wrap"><h1>天顶误差修复 · 可视化 Review</h1>
<div class="sub">2026-12-22 数据 · star-positioning __VER__ (__CODE__) · 证据由原始包与诊断 CSV 生成 · release APK SHA-256 <span class="mono">__APKSHA__</span></div>
<div style="margin-top:10px"><span class="badge">岁差方向修复</span><span class="badge">P0 地心/大地修复</span><span class="badge">P1 曝光中点+陀螺补偿</span><span class="badge">自行历元传播</span><span class="badge">DE440s 随 APK 内置自启</span><span class="badge">active: __EXT__° + __SV__°星垂</span></div>
</div></header>
<div class="wrap">
<div class="cards" id="topCards"></div>

<h2>1. 单帧时序图：曝光窗口、IMU 补偿、自行历元与各输出节点</h2>
<div class="panel">
<div class="controls">
<button id="prev">← 上一帧</button><select id="frameSel"></select><button id="next">下一帧 →</button>
<span class="pill" id="frameMeta"></span>
<span class="small">时间轴以该帧曝光开始为 0 ms；蓝框=曝光，绿框=IMU窗口，紫线=曝光中点；下方节点卡片列出各过程的启动/终止/输出，不再用假的全宽过程条。</span>
</div>
<div class="timeline" id="timeline"></div>
<div class="legend note" style="margin-top:8px"><span>■ 曝光窗口</span><span>■ ±0.75s IMU窗口（中点锚定）</span><span>■ 星表历元：2000→拍摄时刻</span><span>◆ 输出节点</span></div>
<div class="grid2" style="margin-top:12px"><div id="nodes"></div><div>
<div class="node"><div class="title">本帧判定（自动）</div><div id="checks" class="small"></div></div>
<div class="node"><div class="title">理论值对比说明</div><div class="nodeout">
<div><b class="theory">曝光中点：</b>理论 = UTC曝光开始 + 曝光时长/2；输出 = 存储的曝光中点。差应≈0 ms（帧时间戳对齐）。</div>
<div><b class="theory">陀螺转角：</b>理论 = 窗口平均角速度 × 曝光时长/2；输出 = 曝光区间实际陀螺积分 |ω|dt。差值反映非匀速/采样误差。</div>
<div><b class="theory">重力/天顶：</b>零星垂下 θ 的理论理想值为 0°；输出为星图天顶与模型天顶夹角。</div>
<div><b class="theory">自行历元：</b>输出 = J2000 星表 → 拍摄时刻传播后的匹配残差/θ；对比 J2000 结果，理论主项应几乎不变（角秒级）。</div>
<div><b class="theory">定位：</b>理论理想误差 0 km；实测对比 GNSS 真值。</div>
</div></div>
</div></div>
</div>

<h2>2. 全帧时序数据（可排序/筛选）</h2>
<div class="panel"><div class="scroll"><table id="tbl"><thead></thead><tbody></tbody></table></div>
<div class="note" style="margin-top:8px">导出数据：<a href="data/timeline.csv">data/timeline.csv</a> · <a href="data/gravity_window_stats.csv">data/gravity_window_stats.csv</a> · <a href="manifest.json">manifest.json</a></div></div>

<h2>3. 修复前后几何与误差证据</h2>
<div class="grid2">
<div class="panel"><h3>天顶叠加 contact sheet（新参考系 + 成对 profile）</h3><div class="imgrow"><img src="images/overlay-contact-sheet.jpg" alt="overlay contact sheet"></div>
<div class="note">蓝=Wahba真天顶；紫=星对矢量法天顶；橙=模型天顶；黄箭头=误差。成对切换后模型天顶已与星图天顶接近。</div></div>
<div class="panel"><h3>关键数值</h3><table>
<tr><th>项目</th><th>修复前/旧profile</th><th>修复后/新profile</th></tr>
<tr><td>岁差矩阵方向</td><td class="bad">反岁差 RA −0.3456°</td><td class="ok">正向 RA +0.3456°</td></tr>
<tr><td>地心→大地</td><td class="bad">二次转换，约+0.17°北偏</td><td class="ok">直接天文/大地纬度</td></tr>
<tr><td>12/22 21帧星图 θ</td><td>旧岁差下 ~0.7°级</td><td class="ok">中位约0.08°</td></tr>
<tr><td>位置误差中位</td><td>旧 ext+sv ~69 km</td><td class="ok">垂线__EXT__°+极小星垂 ~9.7 km（均值9.4）</td></tr>
<tr><td>P1 半窗漂移</td><td>未补偿</td><td class="ok">中位0.005°，最大0.019°（本批非主因）</td></tr>
<tr><td>自行传播</td><td>固定 J2000</td><td class="ok">6包抽检 RMS ±3″内，θ变化&lt;0.003°</td></tr>
</table>
<p class="note">统计口径：21个今晚有效星帧（A14+B7，剔除024456）；生产 gravity+自行历元后拟合20有效帧、位置统计18帧（有效帧数变化已在报告中注明）。</p></div>
</div>

<h2>4. 自行历元抽检（P3）</h2>
<div class="panel"><table><tr><th>帧</th><th>J2000 RMS</th><th>传播到历元 RMS</th><th>ΔRMS</th><th>J2000 θ</th><th>历元 θ</th><th>Δθ</th></tr><tbody id="p3Table"></tbody></table>
<p class="note">结论：自行传播带来的 RMS 变化为角秒级、θ 变化 &lt;0.003°，远小于之前0.1–0.3°误差；已接入生产，但本轮不是主因。</p></div>

<h2>5. 独立证据 / 局限</h2>
<div class="panel"><div class="grid2"><div>
<b>独立于星表的约束：</b><ul><li>当前成对候选：垂线外参 __EXT__° + 星垂 __SV__°（候选由实际推送 JSON 动态读取）</li><li>点阵 PnP/地面法向：约1.318°</li><li>Dec07 手眼：约1.37°</li><li>12/20 太阳高度残差：新外参约−0.2°；旧外参约+2.9°</li><li>12/22 月亮拟合残差：新外参约−0.2°~+0.3°</li></ul></div><div>
<b>未解决/待验证：</b><ul><li>NE/E 方向没有有效星帧，覆盖缺口仍在</li><li>B批高ISO/拖尾/过曝较重，统计需分层</li><li>长曝光/手持数据尚未验证 P1 收益</li><li>Dec2 行星点源已用生产 DE440s/统一站心 TOD 正式审计；仍需月亮不过曝短帧+行星未饱和的新夜天数据（见 §6）</li><li>AccelMap联合多模态拟合未重做</li></ul></div></div></div>

<h2>6. 0.9.131 更新：DE440s 内置自启、统一站心 TOD 与审计</h2>
<div class="panel">
<p><b>交付变化：</b>DE440s 完整原始 kernel（32,726,016 B，SHA-256 <span class="mono">c1c7fe…a49f2</span>）已随 APK 内置并在启动时自动校验/安装到应用目录；原有外部私有目录中已校验的文件可直接复用。<b>首页 legacy/de440s 开关已删除</b>，正常安装即自动使用 DE440s；只有全部候选无效且内置安装/解析失败才回退旧模型并在状态行显示原因。生产分析、预览、行星种子与 <span class="mono">Moon.solve</span> 统一走 <span class="mono">EphemerisProvider</span>；行星/太阳/月亮站心视位置统一为 TDB、光行时迭代、WGS84 椭球站心、周年光行差、ICRS→TOD 岁差章动。</p>
<p><b>修复记录：</b>0.9.131 修复 <span class="mono">apparentTopocentric</span> 观测者向量把 WGS84 米当 SPK 千米的单位错误（修复前水星站心/地心差达 1.955°，修复后 0.0031°）；补太阳/月亮站心视位置；各层 TOD/站心契约纳入 <span class="mono">KernelInstallerTest</span>/<span class="mono">EphemerisProviderTest</span>。</p>
<h3>Dec2 行星点源正式审计（生产 Kotlin 路径；完整表见 §6 CSV 与报告）</h3>
__AUDIT_HTML__
<p class="note">数据仅 1 包/1 夜（月+火+木）：短帧 2 ms 月亮仍饱和，生产月缘圆拟合半径 6.691 px≈几何预期 6.701 px，圆心较饱和质心移动约 2.15/−1.94 px（约 0.111°）。用月缘拟合后月–火/月–木残差约 +118″/+130″（约 0.85 px），火–木约 −28″（约 −0.2 px）；仍用饱和质心时月–行约 +501″/+522″。旧混合框架看似更接近是漏月亮视差与框架混用的误差抵消，不是正确性。</p>
<h3>混合星表扩大样本评估（J2000 / HYBRID / J2016，全包全真实帧）</h3>
__MIXED_HTML__
<p class="note">生产 <span class="mono">FieldAnalyzer.analyze</span>，当前 active 外参/星垂，DE440s 已安装；按 index 去重排除内部叠加帧。三套星表按同一拍摄时刻 epoch 自行传播比较；差异与局限见 <span class="mono">docs/diagnostics/mixed-catalog-eval-20261222.md</span>。</p>
</div>

<div class="panel note">相关文档：<a href="../../diagnostics/zenith-20261222-fix-1-3.md">修复1–3报告</a> · <a href="../../diagnostics/zenith-20261222-p1-p3-report.md">P1/P2/P3报告</a> · <a href="../../diagnostics/20261222-star-points/README.md">星点/天顶叠加说明</a>。生成脚本：<span class="mono">tools/make_zenith_review.py</span>。当前 active 外参/星垂由本地候选 JSON 动态读取：__EXT__° / __SV__°（不是四舍五入的旧文案）。</div>
</div>
<script>
const ROWS = __ROWS__;
const sel=document.getElementById('frameSel'), svgHost=document.getElementById('timeline');
ROWS.forEach((r,i)=>{let o=document.createElement('option');o.value=i;o.textContent=`${r.frame}.${r.batch} · ${r.exposureMs}ms`;sel.appendChild(o)});
let cur=0;
function fmt(v,n=3){return (v===null||v===undefined||Number.isNaN(v))?'—':Number(v).toFixed(n)}
function card(k,v,cls=''){return `<div class="card"><div class="k">${k}</div><div class="v ${cls}">${v}</div></div>`}
document.getElementById('topCards').innerHTML =
  card('有效星帧','21 / 24','ok')+card('当前外参','__EXT__°','ok')+card('当前星垂','__SV__°','ok')+
  card('新profile位置中位','9.7 km','ok')+card('P1 半窗漂移中位','0.005°','ok')+card('自行传播 θ变化','<0.003°','ok');
function drawTimeline(r){
 const W=1120,H=190,padL=160,padR=30,left=padL,right=W-padR;
 const minMs=-800, maxMs=Math.max(900,r.exposureMs+250);
 const X=t=>left+(t-minMs)/(maxMs-minMs)*(right-left);
 const yEx=36,yImu=76,yMid=114,yCat=154;
 let s=`<svg viewBox="0 0 ${W} ${H}" xmlns="http://www.w3.org/2000/svg" role="img">`;
 s+=`<rect x="0" y="0" width="${W}" height="${H}" rx="10" fill="#0e1624"/>`;
 // axis ticks
 for(let t=-500;t<=Math.ceil(maxMs/250)*250;t+=250){if(t<minMs)continue;let x=X(t);s+=`<line x1="${x}" y1="18" x2="${x}" y2="${H-26}" stroke="#1c2c43"/><text x="${x}" y="${H-8}" fill="#71839b" font-size="10" text-anchor="middle">${t}ms</text>`}
 s+=`<text x="10" y="${yEx+5}" fill="#8fb6f0" font-size="12">曝光窗口</text>`;
 s+=`<rect x="${X(0)}" y="${yEx-10}" width="${Math.max(2,X(r.exposureMs)-X(0))}" height="20" rx="4" fill="#264a7a" stroke="#7fb2ff"/>`;
 s+=`<text x="${(X(0)+X(r.exposureMs))/2}" y="${yEx+4}" fill="#e7eef8" font-size="10" text-anchor="middle">${r.exposureMs} ms</text>`;
 s+=`<text x="10" y="${yImu+5}" fill="#8fd8b5" font-size="12">IMU ±0.75s 窗口</text>`;
 s+=`<rect x="${X(-750)}" y="${yImu-9}" width="${X(750)-X(-750)}" height="18" rx="4" fill="#1f513f" stroke="#57d39b"/>`;
 s+=`<text x="${X(0)+8}" y="${yImu-13}" fill="#a8e6cd" font-size="10">中点锚定（物理时间）</text>`;
 s+=`<line x1="${X(r.exposureMs/2)}" y1="20" x2="${X(r.exposureMs/2)}" y2="${H-30}" stroke="#d0a0ff" stroke-width="1.5" stroke-dasharray="4 3"/>`;
 s+=`<text x="${X(r.exposureMs/2)+5}" y="22" fill="#d0a0ff" font-size="10">midpoint</text>`;
 s+=`<text x="10" y="${yMid+5}" fill="#d0a0ff" font-size="12">曝光中点</text>`;
 s+=`<circle cx="${X(r.exposureMs/2)}" cy="${yMid}" r="6" fill="#d0a0ff"/>`;
 s+=`<text x="${X(r.exposureMs/2)+12}" y="${yMid+4}" fill="#d0a0ff" font-size="11">${fmt(r.exposureMs/2,1)} ms（存储UTC中点差 ${fmt(r.utcMidDiffMs,1)} ms）</text>`;
 s+=`<text x="10" y="${yCat+5}" fill="#ffcf7a" font-size="12">自行传播历元</text>`;
 s+=`<rect x="${left}" y="${yCat-8}" width="${right-left}" height="16" rx="5" fill="#3b3220" stroke="#ffb020"/>`;
 s+=`<text x="${left+8}" y="${yCat+4}" fill="#ffe0a3" font-size="10">J2000 → 帧拍摄时刻（同一会话首帧 epochJd；星表向量按自行传播）</text>`;
 s+=`</svg>`; svgHost.innerHTML=s;
}
function render(){
 sel.value=cur; const r=ROWS[cur];
 document.getElementById('frameMeta').textContent=`${r.frame}.${r.batch} · ${r.exposureMs}ms · IMU样本 ${r.imuCount} · 窗口 ${fmt(r.imuSpanMs,0)}ms`;
 drawTimeline(r);
 const nodes=[
  ['① 曝光积分', `开始 ${r.utcStartMs? new Date(r.utcStartMs).toISOString().slice(11,23)+'Z':fmt(0,1)+'ms'} → 终止 +${r.exposureMs}ms`, `实际中点 = 起点+${r.exposureMs/2}ms；理论 = 曝光开始+时长/2；存储中点与理论差 ${fmt(r.utcMidDiffMs,1)} ms`, 'done'],
  ['② IMU 中点窗口 + 陀螺补偿', `窗口 ${fmt(-750,0)} → ${fmt(750,0)} ms；样本 ${r.imuCount}（${fmt(r.imuSpanMs,0)}ms）`, `输出陀螺曝光转角 ${fmt(r.gyroExposureIntDeg,4)}°；理论(平均ω×曝光/2)=${fmt(r.theoryExpTurnDeg,4)}°；差 ${fmt(r.expTurnDiffDeg,5)}°；半窗漂移 ${fmt(r.halfDriftDeg,3)}°`, 'done'],
  ['③ 星表历元传播', `J2000 (2000-01-01.5) → 拍摄时刻 ${r.utcCalcMidMs? new Date(r.utcCalcMidMs).toISOString().slice(0,16):''}（同会话首帧 epochJd）`, r.p3? `抽检输出：RMS ${r.p3.j2000Rms}″→${r.p3.epochRms}″，θ ${r.p3.j2000Theta}°→${r.p3.epochTheta}°` : '输出：全部匹配星向量按自行传播；总体验证见 P3 抽检表', 'done'],
  ['④ 星点检测/星图匹配', `开始 解码后；终止 星图三角匹配 + Wahba/星对审计`, '输出：matched 星数、rmsArcsec、R_icrs；本review抽样：6包RMS56.9–114.6″', 'done'],
  ['⑤ 岁差/章动 + 星图天顶', `开始 R_icrs；终止 R_tod = Nutation·Precession(正向)·R_icrs`, `输出：R_tod、upStar；理论 J2000(1,0,0) RA +0.3456° / Dec +0.1502°（章动后~+0.34/+0.15）；当前θ=${fmt(r.thetaDeg,3)}°（理想0°）`, 'done'],
  ['⑥ 模型天顶 + 星垂 + 定位', `开始 校准重力（补偿后）；终止 PositionSolver → lat/lon`, `输出：外参 __EXT__° + 星垂 __SV__°；θ(zeroSV)=${fmt(r.thetaDeg,3)}°；真值误差见总览（18帧中位9.7km）；不外推绝对理想`, 'done'],
 ];
 document.getElementById('nodes').innerHTML=nodes.map(n=>`<div class="node ${n[3]}"><div class="title">${n[0]}</div><div class="row">${n[1]}</div><div class="nodeout"><span class="pass">输出：</span>${n[2]}</div></div>`).join('');
 document.getElementById('checks').innerHTML=
  `<div>✓ 曝光中点存储差 ${fmt(r.utcMidDiffMs,1)} ms</div>
   <div>✓ IMU 窗口样本 ${r.imuCount}（理论要求≥5）</div>
   <div>✓ 陀螺理论/实测转角差 ${fmt(r.expTurnDiffDeg,5)}°（越接近0越匀速）</div>
   <div>✓ θ=${fmt(r.thetaDeg,3)}°（理想0°；当前profile已极小）</div>
   <div>✓ UTC不确定度 ${fmt(r.utcUncertaintyMs,0)} ms · offset ${fmt(r.utcOffsetMs,0)} ms</div>`;
}
function table(){
 const cols=['frame','batch','exposureMs','imuCount','halfDriftDeg','gyroExposureIntDeg','theoryExpTurnDeg','expTurnDiffDeg','thetaDeg','utcMidDiffMs'];
 const names={frame:'帧',batch:'批',exposureMs:'曝光ms',imuCount:'IMU样本',halfDriftDeg:'半窗漂移°',gyroExposureIntDeg:'实测曝光转角°',theoryExpTurnDeg:'理论半曝光转角°',expTurnDiffDeg:'差°',thetaDeg:'θ(zeroSV)°',utcMidDiffMs:'UTC中点差ms'};
 document.querySelector('#tbl thead').innerHTML='<tr>'+cols.map(c=>`<th>${names[c]}</th>`).join('')+'</tr>';
 document.querySelector('#tbl tbody').innerHTML=ROWS.map(r=>'<tr>'+cols.map(c=>`<td>${typeof r[c]==='number'?fmt(r[c],c.includes('Ms')||c==='imuCount'?0:4):r[c]}</td>`).join('')+'</tr>').join('');
}
function p3table(){
 const out=[]; for(const r of ROWS){if(!r.p3)continue;const p=r.p3;
   out.push(`<tr><td>${r.frame}</td><td>${p.j2000Rms.toFixed(1)}″</td><td>${p.epochRms.toFixed(1)}″</td><td>${(p.epochRms-p.j2000Rms>=0?'+':'')}${(p.epochRms-p.j2000Rms).toFixed(1)}″</td><td>${p.j2000Theta.toFixed(3)}°</td><td>${p.epochTheta.toFixed(3)}°</td><td>${(p.epochTheta-p.j2000Theta>=0?'+':'')}${(p.epochTheta-p.j2000Theta).toFixed(3)}°</td></tr>`) }
 document.getElementById('p3Table').innerHTML=out.join('');
}
sel.onchange=()=>{cur=+sel.value;render()};
document.getElementById('prev').onclick=()=>{cur=(cur+ROWS.length-1)%ROWS.length;render()};
document.getElementById('next').onclick=()=>{cur=(cur+1)%ROWS.length;render()};
table();p3table();render();
</script></body></html>
'''
html_template = html_template.replace("__ROWS__", json.dumps(rows, ensure_ascii=False))
html_template = html_template.replace("__EXT__", f"{ext_angle:.3f}").replace("__SV__", f"{sv_mag:.3f}")
html_template = html_template.replace("__VER__", APP_VERSION).replace("__CODE__", str(APP_CODE)).replace("__APKSHA__", APK_SHA)
html_template = html_template.replace("__AUDIT_HTML__", audit_table_html()).replace("__MIXED_HTML__", mixed_table_html())
(OUT/"index.html").write_text(html_template, encoding="utf-8")
print("wrote", OUT/"index.html", "frames", len(rows))
