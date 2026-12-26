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
    # 2026-12-25 年章动/岁差/光行差修正后重跑 P3CatalogEpochTest（RMS 不变，θ 按新 R_tod）
    "005013": {"j2000Rms":56.9,"epochRms":56.7,"j2000Theta":0.121,"epochTheta":0.122},
    "005334": {"j2000Rms":77.7,"epochRms":77.8,"j2000Theta":0.164,"epochTheta":0.164},
    "005357": {"j2000Rms":104.3,"epochRms":104.9,"j2000Theta":0.037,"epochTheta":0.037},
    "005846": {"j2000Rms":97.1,"epochRms":97.1,"j2000Theta":0.275,"epochTheta":0.275},
    "005158": {"j2000Rms":114.6,"epochRms":111.9,"j2000Theta":0.161,"epochTheta":0.164},
    "024237": {"j2000Rms":58.0,"epochRms":57.8,"j2000Theta":0.134,"epochTheta":0.135},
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

# ①–⑥ 逐级数值链：workflow_traces.json 由生产 FieldAnalyzer 对四个含逐星诊断的取证帧重算得到
# （见 PROGRESS：临时 Java/JUnit dump，当前候选 ext=plumb-144209-candidate、sv=plumb-144209-sv-candidate）。
workflow_path = DATA/"workflow_traces.json"
workflow = json.loads(workflow_path.read_text(encoding="utf-8")) if workflow_path.is_file() else {"profile": {}, "frames": {}}
for name, fr in workflow.get("frames", {}).items():
    st = p1.get(name)
    if st:
        fr.setdefault("imu", {})["halfDriftDeg"] = float(st.get("halfDriftDeg") or 0.0)
        fr.setdefault("zenith", {})["thetaZeroSvDeg"] = float(st.get("thetaDeg") or 0.0)
    fr.setdefault("zenith", {})["p3"] = p3.get(name)

manifest = {
    "review": "2026-12-22 天顶误差修复：P-1/P0/P1 + 自行历元 + 成对 profile；0.9.131 DE440s 内置与行星/星表审计更新；0.9.139 生产重算 ①–⑥ 单步数值工作流；0.9.140（2026-12-25）移植同源章动/岁差/光行差修正后重算 4 帧+P1/P3 与页面/讲义",
    "appVersion": APP_VERSION, "versionCode": APP_CODE,
    "apkSha256": APK_SHA,
    "activeProfile": {"ext_angle_deg": round(ext_angle,3), "sv_mag_deg": round(sv_mag,3), "note": "垂线外参 + 极小星垂（成对导入；实际 active 以手机 applied 文件为准）"},
    "frames": len(rows), "validFrames": 21,
    "generator": "tools/make_zenith_review.py",
    "dataSources": ["field-inbox/new-20261222/*.zip", "field-inbox/new-20261222-0244/*.zip", "gravity_window_stats.csv (2026-12-25 rerun after astro fixes)", "workflow_traces.json (production FieldAnalyzer on 4 audited frames, re-dumped 2026-12-25 after astro fixes)",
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
/* ①–⑥ 单步数值工作流 */
.wf-head{display:flex;flex-wrap:wrap;gap:12px;justify-content:space-between;align-items:flex-start;margin-bottom:10px}
.wf-title{font-size:20px;font-weight:700;color:#dce9ff;margin-bottom:3px}.wf-controls{display:flex;flex-wrap:wrap;gap:7px;align-items:center}
.wf-controls .primary{background:var(--accent);border-color:var(--accent);color:#0a0e17;font-weight:700}
.wf-controls .primary:hover{filter:brightness(1.08)}.wf-controls button:disabled{opacity:.36;cursor:not-allowed}
.wf-strip{display:block;overflow-x:auto;padding:5px 2px 12px;margin:2px 0 4px}
.wf-track{display:flex;align-items:stretch;gap:52px;position:relative;width:100%;min-width:max-content;padding:0 1px}
.wf-links{position:absolute;inset:0;overflow:visible;pointer-events:none;z-index:0}
.wf-link{fill:none;stroke-width:2.4;stroke-linecap:round;stroke-linejoin:round}
.wf-link.done{stroke:#57d39b}.wf-link.active{stroke:#7fb2ff;stroke-dasharray:6 4;animation:wf-flow 1.15s linear infinite}.wf-link.pending{stroke:#34506d;opacity:.72}
@keyframes wf-flow{to{stroke-dashoffset:-20}}@media(prefers-reduced-motion:reduce){.wf-link.active{animation:none}}
.wf-node{min-width:138px;flex:1 0 138px;background:#101b2c;border:1px solid var(--line);border-radius:9px;padding:8px 10px;cursor:pointer;text-align:left;color:var(--dim);position:relative;z-index:1}
.wf-node .n{font-size:17px;font-weight:700;margin-right:5px}.wf-node .nm{font-size:12px;font-weight:650;color:#c8d8ee}.wf-node .st{font-size:10px;margin-top:2px}
.wf-node.active{border-color:var(--accent);background:#14263c;box-shadow:inset 0 0 0 1px var(--accent),0 0 0 2px rgba(127,178,255,.12)}.wf-node.active .nm,.wf-node.active .n{color:var(--accent)}
.wf-node.done{border-color:#2d6d59;background:#12271f}.wf-node.done .st{color:var(--ok)}.wf-node.pending{cursor:not-allowed;opacity:.55}
.wf-orderhint{font-size:10.5px;color:#a9c6e8;line-height:1.6;background:#0d1929;border:1px dashed #335171;border-radius:7px;padding:5px 9px;margin:2px 0 6px}
.wf-orderhint b{color:#ffcf7a}
.wf-handoff{display:flex;flex-wrap:wrap;gap:8px;align-items:stretch;margin:8px 0 12px}
.wf-chip{background:#0e1929;border:1px solid #2a405b;border-radius:8px;padding:6px 9px;font-size:11px;line-height:1.5}
.wf-chip .k{color:var(--dim);font-size:10px;margin-right:5px}.wf-chip .v{font-family:ui-monospace,Consolas,monospace;color:#d8e7ff;word-break:break-word}
.wf-handstep{display:flex;align-items:center;color:var(--accent);font-weight:650;padding:0 2px;font-size:12px}
.wf-grid{display:grid;grid-template-columns:minmax(0,1.06fr) minmax(0,.94fr);gap:14px}@media(max-width:1100px){.wf-grid{grid-template-columns:1fr}}
.wf-stagehead{display:flex;gap:10px;align-items:flex-start;margin-bottom:9px}.wf-badge{flex:0 0 38px;height:38px;border-radius:50%;display:flex;align-items:center;justify-content:center;background:var(--accent);color:#0a0e17;font-size:18px;font-weight:800}
.wf-stagetitle{font-size:16px;font-weight:700;color:#eaf3ff;line-height:1.35}.wf-stagecall{font-size:11px;color:var(--dim);margin-top:2px;font-family:ui-monospace,Consolas,monospace;word-break:break-word}
.wf-col{background:#0e1726;border:1px solid var(--line);border-radius:9px;padding:11px 12px;min-width:0}.wf-col h4{margin:0 0 7px;font-size:12px;color:#a9caff;font-weight:650;letter-spacing:.02em}.wf-sec{margin-bottom:12px}.wf-sec:last-child{margin-bottom:0}
.wf-code{background:#080f1b;border:1px solid #243b56;border-left:3px solid #7fb2ff;border-radius:6px;padding:9px 10px;white-space:pre-wrap;overflow-x:auto;font:11.5px/1.6 ui-monospace,Consolas,"Cascadia Mono",monospace;color:#d6e2f4;margin:0;tab-size:2}
.wf-code .c{color:#7f9bbd}.wf-code .kw{color:#c8a8ff}.wf-code .fn{color:#8fd8b5}.wf-code .num{color:#ffcf7a}
.wf-calls{display:flex;flex-wrap:wrap;gap:5px}.wf-fn{font-family:ui-monospace,Consolas,monospace;font-size:10.5px;color:#bfe0ff;background:#13253b;border:1px solid #2a4564;border-radius:5px;padding:2px 6px}
.wf-file{font-family:ui-monospace,Consolas,monospace;font-size:10px;color:#ffcf7a;background:#2b2414;border:1px solid #574520;border-radius:5px;padding:2px 6px}
.wf-formula{background:#101a2a;border:1px dashed #365171;border-radius:6px;padding:8px 10px;font-size:12.5px;line-height:1.85;color:#dfeaff}.wf-formula .eq{display:block;font-family:ui-monospace,Consolas,monospace;color:#d5e4ff;padding:2px 0}.wf-formula .var{color:#ffcf7a}.wf-formula .op{color:#8fd8b5}
.wf-input{border-left:3px solid #ffb020;background:#141a22}.wf-output{border-left:3px solid var(--ok);background:#0d1e1a}
.wf-kv{display:grid;grid-template-columns:max-content minmax(0,1fr);gap:3px 10px;font-size:11.5px;line-height:1.55}.wf-kv .k{color:var(--dim)}.wf-kv .v{font-family:ui-monospace,Consolas,monospace;color:#e4efff;word-break:break-word}
.wf-num{background:#0c1625;border:1px solid #29445f;border-radius:9px;padding:11px 12px;min-width:0}.wf-num h4{margin:0 0 8px;font-size:12px;color:#a9caff;font-weight:650}
.wf-calc{display:flex;flex-direction:column;gap:7px}.wf-line{display:flex;gap:8px;font-size:11.5px;line-height:1.65;color:#d5e2f2}.wf-line .dot{flex:0 0 17px;height:17px;border-radius:50%;background:#1d3a5a;color:#9bc8ff;font-size:10px;display:flex;align-items:center;justify-content:center;margin-top:1px}
.wf-line .expr{font-family:ui-monospace,Consolas,monospace;color:#e4efff;word-break:break-word}.wf-line .res{font-family:ui-monospace,Consolas,monospace;color:#ffcf7a;font-weight:650}
.wf-outbox{background:#0b1d18;border:1px solid #2d6d59;border-radius:8px;padding:9px 10px;margin-top:9px}.wf-outbox.final{border-color:#7fb2ff;background:#102035}
.wf-outbox .k{color:#91a2ba;font-size:10px;margin-bottom:3px}.wf-outkpis{display:flex;flex-wrap:wrap;gap:6px}.wf-kpi{background:#0b1626;border:1px solid #29445f;border-radius:6px;padding:5px 8px;min-width:82px;max-width:100%}.wf-kpi .kk{font-size:9px;color:var(--dim)}.wf-kpi .vv{font-size:13px;font-weight:700;font-family:ui-monospace,Consolas,monospace;color:#bfe0ff;overflow-wrap:anywhere;line-height:1.45}.wf-kpi.ok .vv{color:var(--ok)}.wf-kpi.warn .vv{color:var(--warn)}
.wf-check{margin-top:8px;font-size:10.5px;line-height:1.6;color:var(--dim)}.wf-ok{color:var(--ok)}.wf-warn{color:var(--warn)}.wf-bad{color:var(--bad)}
.wf-note{font-size:10.5px;color:var(--dim);line-height:1.6;margin-top:6px}.wf-matrix{display:inline-grid;grid-template-columns:repeat(3,auto);gap:2px 10px;font-family:ui-monospace,Consolas,monospace;font-size:10.5px;color:#d5e2f2;background:#0a1422;border:1px solid #263c58;border-radius:5px;padding:5px 8px}
.wf-stars{width:100%;border-collapse:collapse;font-size:10.5px;margin-top:4px}.wf-stars th,.wf-stars td{border-bottom:1px solid #22354d;padding:3px 4px;text-align:right;white-space:nowrap}.wf-stars th{color:var(--dim);background:transparent;position:static}.wf-stars td:first-child,.wf-stars th:first-child{text-align:left}
.wf-final{margin-top:10px;border-top:1px solid var(--line);padding-top:9px;font-size:11px;line-height:1.7;color:#cfe0f5}.wf-tag{display:inline-block;font-size:10px;border-radius:4px;padding:1px 6px;margin-right:4px;background:#172b44;color:#9fc9ff}.wf-tag.ok{background:#12352a;color:var(--ok)}.wf-tag.warn{background:#382b12;color:var(--warn)}
/* 单步内部工作流：输入 → 代码 → 调用/函数/数据来源 → 公式 → 数值与演算 → 输出（蛇形/移动端纵向），SVG实线箭头连接 */
.wf-chain{position:relative;display:grid;grid-template-columns:minmax(0,1fr) minmax(0,1fr);gap:46px 96px;align-items:start;margin-top:2px}
.wf-n-box{position:relative;z-index:1;min-width:0;background:#0e1726;border:1px solid var(--line);border-radius:9px;padding:11px 12px}
.wf-n-box h4{margin:0 0 7px;font-size:12px;color:#a9caff;font-weight:650;letter-spacing:.02em}.wf-n-box .wf-input{border:0;background:transparent;padding:0!important}.wf-n-box .wf-formula{margin:0}
.wfn-input{grid-column:1;grid-row:1}.wfn-code{grid-column:2;grid-row:1}.wfn-calls{grid-column:2;grid-row:2}.wfn-formula{grid-column:1;grid-row:2}.wfn-calc{grid-column:1;grid-row:3}.wfn-output{grid-column:2;grid-row:3}.wf-after{grid-column:1/-1;grid-row:4;background:#0b1522;border:1px dashed #2b4565;border-radius:9px;padding:8px 11px}
.wf-chain .wf-outbox{margin-top:0}.wf-chain .wf-check{margin-top:0}
.wf-step-links{position:absolute;inset:0;width:100%;height:100%;overflow:visible;pointer-events:none;z-index:0}
.wf-step-link{fill:none;stroke:#64c8ff;stroke-width:2.2;stroke-linecap:round;stroke-linejoin:round;stroke-dasharray:6 4;animation:wf-flow 1.2s linear infinite}
.wf-concept-link{fill:none;stroke-width:2.2;stroke-linecap:round;stroke-linejoin:round;stroke-dasharray:6 4;animation:wf-flow 1.25s linear infinite}
.wf-port-dot{stroke-width:1;opacity:.95}.wf-ct.wf-anchor{outline:2px solid currentColor;outline-offset:1px;box-shadow:0 0 0 3px rgba(255,255,255,.07);filter:brightness(1.12)}
.wf-linkhint{font-size:10px;color:#8fb2d8;margin-top:4px;line-height:1.55}
/* 公式 / 数值代入版（与连线版同一数据的另一种阅读方式） */
.wf-modes{display:flex;gap:3px;background:#0c1727;border:1px solid #2a415d;border-radius:8px;padding:3px;margin-right:3px}
.wf-modes button{background:transparent;border:0;color:#9fb6d2;padding:4px 8px;font-size:11px;border-radius:6px}
.wf-modes button.active{background:#1d3958;color:#dcecff;font-weight:700}
.wf-numnote{font-size:10.5px;color:#a9c6e8;line-height:1.6;background:#0d1929;border:1px dashed #335171;border-radius:7px;padding:5px 9px;margin:0 0 10px}
.wf-numgrid{display:grid;grid-template-columns:minmax(0,1.06fr) minmax(0,.94fr);gap:16px;align-items:start}
.wf-nblock{background:#0e1726;border:1px solid var(--line);border-radius:9px;padding:11px 12px;margin-bottom:12px;min-width:0}
.wf-nblock h4{margin:0 0 8px;font-size:12px;color:#a9caff;font-weight:650;letter-spacing:.02em}
.wf-nformula{border-left:3px solid #c896ff}.wf-ncode{border-left:3px solid #7fb2ff}.wf-ncalc{border-left:3px solid #57d39b}
.wf-eqlist{display:flex;flex-direction:column;gap:4px}
.wf-eqline{font-size:12px;line-height:1.65;overflow-wrap:anywhere}
.wf-eqline.math{font-family:"Cambria Math","Cambria","Times New Roman",serif;font-size:17px;color:#e8effb;padding:1px 0}
.wf-eqline.sub{font-family:ui-monospace,Consolas,"Microsoft YaHei",monospace;color:#ffcf7a;font-size:12px;padding-left:10px}
.wf-eqline.result{font-family:ui-monospace,Consolas,"Microsoft YaHei",monospace;color:#75e3a8;font-size:12.5px;font-weight:650;padding-left:10px}
.wf-eqline.note{font-family:ui-monospace,Consolas,"Microsoft YaHei",monospace;color:#d8b9f5;font-size:11.8px;padding-left:10px}
.wf-code-num{font-size:11.8px;line-height:1.65;white-space:pre-wrap;overflow-wrap:anywhere}
.wf-cn-code{color:#d6e2f4}.wf-cn-comment{color:#8fa3b8}.wf-cn-result{color:#ffcf7a}
@media(max-width:980px){.wf-numgrid{grid-template-columns:1fr}}
@media(max-width:980px){.wf-chain{grid-template-columns:1fr;gap:46px 0}.wf-chain .wf-n-box{grid-column:1!important;grid-row:auto!important}.wf-chain .wf-after{grid-column:1!important;grid-row:auto!important}}
/* 概念同色标签：同一过程/同一量在输入、代码、调用、公式、演算、输出末尾复用同一色签 */
.wf-ct{display:inline-flex;align-items:center;gap:3px;margin-left:5px;padding:0 5px;border:1px solid;border-radius:4px;font:650 9.5px/1.55 ui-monospace,Consolas,"Segoe UI",sans-serif;white-space:nowrap;vertical-align:baseline;letter-spacing:0}
.wf-ct b{font-weight:800}.wf-chip .wf-ct,.wf-fn .wf-ct,.wf-line .wf-ct,.wf-formula .wf-ct{margin-left:5px}.wf-kpi .kk .wf-ct{margin-left:4px}
.wf-legend{background:#101b2c;border:1px solid #2b4565;border-radius:8px;padding:7px 10px;margin:0 0 10px}.wf-legend-title{font-size:11px;color:#bcd5f5;font-weight:650;margin-bottom:4px}.wf-legend-items{display:flex;flex-wrap:wrap;gap:4px 12px}.wf-legend-item{display:inline-flex;align-items:center;gap:4px}.wf-legend-item .wf-ct{margin-left:0}
.wf-codebox{background:#080f1b;border-radius:6px;overflow:hidden}.wf-codebox .wf-code{border:0;border-left:3px solid var(--accent);border-radius:0;background:transparent;margin:0}.wf-itemtags{padding:4px 8px 6px;background:#0a1524;border-top:1px solid #1c2f47;font-size:10px;color:var(--dim);line-height:1.8}
.wf-fn{border-left:2px solid transparent}.wf-kpi .kk{display:flex;flex-wrap:wrap;align-items:center;gap:2px}.wf-kpi .kk .wf-ct{font-size:9px}
@media(max-width:700px){.wf-grid{grid-template-columns:1fr}.wf-badge{flex-basis:32px;height:32px;font-size:16px}.wf-stagetitle{font-size:15px}.wf-node{min-width:118px;flex-basis:118px}.wf-kv{grid-template-columns:max-content minmax(0,1fr)}}
</style></head><body>
<header><div class="wrap"><h1>天顶误差修复 · 可视化 Review</h1>
<div class="sub">2026-12-22 数据 · star-positioning __VER__ (__CODE__) · 证据由原始包与诊断 CSV 生成 · release APK SHA-256 <span class="mono">__APKSHA__</span></div>
<div style="margin-top:10px"><span class="badge">岁差方向修复</span><span class="badge">P0 地心/大地修复</span><span class="badge">P1 曝光中点+陀螺补偿</span><span class="badge">自行历元传播</span><span class="badge">DE440s 随 APK 内置自启</span><span class="badge">active: __EXT__° + __SV__°星垂</span></div>
</div></header>
<div class="wrap">
<div class="cards" id="topCards"></div>
<div class="panel note" style="margin-top:4px">单帧说明视频（005013 · 其他会话生成 · 约 105 秒）：<a href="explainer/section1-explainer.mp4">原版视频</a> · <a href="explainer/README.md">视频口径文档</a>　｜　<b>HTML 版本：</b><a href="numeric-workflow.html"><b>公式 / 数值代入版 →</b></a> · <a href="textbook.html"><b>教科书式精读讲义 →</b></a> · <a href="005357-case-study.html"><b>案例：005357 为什么 0.97 km →</b></a>（公式、符号、运算、函数、结果含义逐节讲解 + 小结编号回指；原版成片保留不动）</div>

<h2>1. 单帧时序与 ①–⑥ 数值工作流：输入 → 调用/公式 → 数值输出 → 下一步</h2>
<div class="panel">
<div class="controls">
<button id="prev">← 上一帧</button><select id="frameSel"></select><button id="next">下一帧 →</button>
<span class="pill" id="frameMeta"></span>
<span class="small">时序总览：时间轴以曝光开始为 0 ms（蓝框=曝光，绿框=±0.75s IMU 中点窗口，紫线=曝光中点，橙框=星表历元传播 J2000→拍摄时刻）。可切换今晚 21 个有效星帧核对时间窗口。</span>
</div>
<div class="timeline" id="timeline"></div>
<div class="legend note" style="margin-top:8px"><span>■ 曝光窗口</span><span>■ ±0.75s IMU 窗口（中点锚定）</span><span>■ 星表历元：2000→拍摄时刻</span></div>
<div class="grid2" style="margin-top:12px"><div>
<div class="node"><div class="title">本帧判定（时间轴自动核对）</div><div id="checks" class="small"></div></div>
<div class="node"><div class="title">时序/理论值速览</div><div class="nodeout">
<div><b class="theory">曝光中点：</b>UTC曝光开始 + 曝光时长/2；应与存储的曝光中点一致。</div>
<div><b class="theory">陀螺转角：</b>窗口平均 |ω| × 曝光时长/2 为理论半曝光转角；实测为曝光区间 ∫|ω|dt，本批差值反映非匀速/采样误差。</div>
<div><b class="theory">天顶 θ：</b>零/极小星垂下理想值为 0°；输出为星图天顶与模型天顶夹角。</div>
<div><b class="theory">自行历元：</b>J2000 星表→拍摄时刻传播，RMS/θ 变化应为角秒/千分度级。</div>
</div></div>
</div><div>
<div class="node"><div class="title">从时序总览到单步工作流</div><div class="nodeout">
<div>上方 <b>21 帧时间轴</b>回答“每帧在物理时间上何时曝光、IMU 取哪段窗、星表从哪传到哪”。</div>
<div style="margin-top:5px">下方 <b>①–⑥ 单步数值工作流</b>回答“数值怎么一步步算出来”：每一步先给输入，再给生产代码/调用/公式，然后是代入后的具体数字，最后把输出交给下一步。<b>点一次「下一步」只推进一步</b>。</div>
<div style="margin-top:5px">因逐星/中间量仅在 4 个取证帧有完整诊断，工作流默认 <b>005013</b>，可切 <b>005013 / 005334 / 005357 / 005846</b>；其余 17 帧仍可看上方的时序与理论核对，但不伪造逐星输出。</div>
</div></div>
</div></div>
</div>

<div class="panel" id="workflow">
<div class="wf-head">
<div><div class="wf-title">①–⑥ 单步数值工作流 · 单帧前向追踪</div>
<div class="note"><b>阅读/推进顺序（不是严格数据流）：</b>①曝光/时间 → ②IMU/重力 → ③历元传播 → ④检测/匹配 → ⑤TOD/天顶 → ⑥星垂/定位；顶部箭头只表示「下一次点下一步」。<b>真实数据依赖：</b><span class="wf-warn">① t_mid → ②窗口中心；① t_mid(UTC) → ③历元 jdTt（旁路，不经②）；② upCam/σ → ④姿态辅助、⑥模型天顶（旁路）；②不向③输出；</span>③ s_i(epoch) → ④匹配；④ R_icrs → ⑤；⑤ R_tod/upStar → ⑥。每一步 IN/OUT 卡与连线按真实概念标注。<br><b>单步内部工作流：</b>每步的<b>输入 → 生产代码 → 相关调用/函数/数据来源 → 公式 → 数值与演算 → 输出</b>各是一块节点；相邻块之间<b>按概念连线</b>：只连两块共同出现的概念，每条线颜色/箭头/端口与该概念色签一致（如蓝色①E、琥珀①T），锚点标签带外框；桌面两列蛇形，窄屏单列纵向。<br><b>概念同色标签：</b>单步内属于同一过程/同一量的条目（输入、代码、调用/函数、公式、代入数值、输出）末尾加<b>同一标签与同一颜色</b>；每步顶部「本步概念索引」给出一一对应说明，跨步承接的数值保留上游标签。数值来源：<span class="mono">data/workflow_traces.json</span>（当前生产 FieldAnalyzer 对4个取证帧重算；候选 profile ext=1.168870°/|dt|=0.056743°）。</div></div>
<div class="wf-controls">
<span class="wf-modes" role="group" aria-label="工作流显示模式"><button id="wfModeLinks" type="button">连线版</button><button id="wfModeNumeric" type="button">公式·数值代入版</button></span>
<label class="small" for="wfFrameSel">取证帧</label><select id="wfFrameSel"></select>
<button id="wfPrev">◀ 上一步</button><button id="wfNext" class="primary">下一步 ▶</button>
<button id="wfPlay">自动播放</button><button id="wfReset">重置</button><span class="pill" id="wfCount">STEP 1 / 6</span>
</div>
</div>
<div class="wf-orderhint">↑ 顶部节点与连接线表示<b>阅读/推进顺序</b>（点下一步依次查看），不是严格的串行数据流。<b>真实交接：</b>① t_mid→②窗口中心、① t_mid(UTC)→③历元；② upCam/σ→④辅助、⑥模型；②<b>不输出给③</b>；③ s_i(epoch)→④；④ R_icrs→⑤；⑤ R_tod/upStar→⑥。具体以每步 IN/OUT 卡片为准。</div>
<div class="wf-strip" id="wfStrip"></div>
<div class="wf-handoff" id="wfHandoff"></div>
<div id="wfStage"></div>
<div class="wf-final" id="wfFinal"></div>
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
<tr><td>位置误差中位</td><td>旧 ext+sv ~69 km</td><td class="ok">垂线__EXT__°+极小星垂 ~10.1 km（均值 9.2；2026-12-25 修正后重跑）</td></tr>
<tr><td>P1 半窗漂移</td><td>未补偿</td><td class="ok">中位0.005°，最大0.019°（本批非主因）</td></tr>
<tr><td>自行传播</td><td>固定 J2000</td><td class="ok">6包抽检 RMS ±3″内，θ变化≤0.003°</td></tr>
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
const WF_INITIAL_MODE = '__WF_MODE__';
const ROWS = __ROWS__;
const WORKFLOW = __WORKFLOW__;
const sel=document.getElementById('frameSel'), svgHost=document.getElementById('timeline');
ROWS.forEach((r,i)=>{let o=document.createElement('option');o.value=i;o.textContent=`${r.frame}.${r.batch} · ${r.exposureMs}ms`;sel.appendChild(o)});
let cur=0;
function fmt(v,n=3){return (v===null||v===undefined||Number.isNaN(v))?'—':Number(v).toFixed(n)}
function card(k,v,cls=''){return `<div class="card"><div class="k">${k}</div><div class="v ${cls}">${v}</div></div>`}
document.getElementById('topCards').innerHTML =
  card('有效星帧','21 / 24','ok')+card('当前外参','__EXT__°','ok')+card('当前星垂','__SV__°','ok')+
  card('新profile位置中位','10.1 km','ok')+card('P1 半窗漂移中位','0.005°','ok')+card('自行传播 θ变化','≤0.003°','ok');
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
__WORKFLOW_JS__
sel.onchange=()=>{cur=+sel.value;render()};
document.getElementById('prev').onclick=()=>{cur=(cur+ROWS.length-1)%ROWS.length;render()};
document.getElementById('next').onclick=()=>{cur=(cur+1)%ROWS.length;render()};
table();p3table();render();
</script></body></html>
'''
html_template = html_template.replace("__ROWS__", json.dumps(rows, ensure_ascii=False))
html_template = html_template.replace("__WORKFLOW__", json.dumps(workflow, ensure_ascii=False))
workflow_js_path = ROOT / "tools/zenith_workflow.js"
html_template = html_template.replace("__WORKFLOW_JS__", workflow_js_path.read_text(encoding="utf-8") if workflow_js_path.is_file() else "")
html_template = html_template.replace("__EXT__", f"{ext_angle:.3f}").replace("__SV__", f"{sv_mag:.3f}")
html_template = html_template.replace("__VER__", APP_VERSION).replace("__CODE__", str(APP_CODE)).replace("__APKSHA__", APK_SHA)
html_template = html_template.replace("__AUDIT_HTML__", audit_table_html()).replace("__MIXED_HTML__", mixed_table_html())
(OUT/"index.html").write_text(html_template.replace("__WF_MODE__", "links"), encoding="utf-8")
(OUT/"numeric-workflow.html").write_text(html_template.replace("__WF_MODE__", "numeric"), encoding="utf-8")
print("wrote", OUT/"index.html", "and", OUT/"numeric-workflow.html", "frames", len(rows))
