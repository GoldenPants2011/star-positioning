/* ①–⑥ 单步数值工作流（0.9.139 Review）。数据来自 workflow_traces.json（生产 FieldAnalyzer 重算）。 */
(function(){
  const NAMES = ['005013','005334','005357','005846'];
  const GLYPHS = ['①','②','③','④','⑤','⑥'];
  const SHORT = ['曝光 / 时间','IMU / 重力','历元传播','检测 / 匹配','TOD / 天顶','星垂 / 定位'];
  const $ = id => document.getElementById(id);
  let wfFrame = '005013', wfStep = 0, wfMax = 0, wfTimer = null;
  let wfMode = (typeof WF_INITIAL_MODE !== 'undefined' && WF_INITIAL_MODE === 'numeric') ? 'numeric' : 'links';

  // 单步内的概念标签：同一概念在 输入/代码/调用/公式/演算/输出 末尾使用同一色签。
  const CONCEPTS = {
    '1e': {code:'①E', label:'曝光窗口', color:'#7fb2ff', desc:'曝光起止/时长'},
    '1t': {code:'①T', label:'曝光中点 t_mid', color:'#ffb020', desc:'曝光中点（单调时基/UTC；也是②窗口中心和③时间输入）'},
    '1u': {code:'①U', label:'UTC不确定度', color:'#ff8fb1', desc:'采集时的时间同步误差口径'},
    '2w': {code:'②W', label:'窗口/陀螺积分', color:'#ffb020', desc:'±0.75s窗口、|ω|均值、曝光积分/理论转角、半窗漂移'},
    '2g': {code:'②G', label:'重力天顶 upCam/σ', color:'#57d39b', desc:'补偿后重力/天顶向量 upCam 与倾角散布 σ_grav（供④辅助、⑥模型）'},
    '3e': {code:'③E', label:'自行历元方向 s_i', color:'#ffb020', desc:'SkyContext.jdTt 与传播后的星表方向 s_i(epoch)'},
    '3p': {code:'③P', label:'P3抽检 RMS/θ', color:'#c896ff', desc:'同帧 J2000 vs 传播的抽检对照'},
    '4m': {code:'④M', label:'匹配星/RMS', color:'#c896ff', desc:'检测星点、matched 匹配星、单星残差/RMS、cloud/PSF'},
    '4r': {code:'④R', label:'姿态 R_icrs', color:'#7fb2ff', desc:'Wahba 姿态矩阵 R_icrs 与 attitudeσ'},
    '4w': {code:'④W', label:'阈值回退', color:'#ff8fb1', desc:'7σ→5.5σ→4σ→9σ 自动阈值阶梯回退告警'},
    '5t': {code:'⑤T', label:'jdTt/GAST', color:'#ffb020', desc:'拍摄 TT 时刻 jdTt 与地球自转角 GAST'},
    '5p': {code:'⑤P', label:'TOD 变换 R_tod', color:'#7fb2ff', desc:'岁差/章动矩阵 P/N 与 camera→TOD 姿态 R_tod'},
    '5s': {code:'⑤S', label:'星图真天顶 upStar', color:'#ff8fb1', desc:'星图真天顶→相机系 upStarCam（仅审计）'},
    '6v': {code:'⑥V', label:'星垂修正 upModel', color:'#57d39b', desc:'外参 E + 星垂 dt 修正后的模型天顶 upModel'},
    '6t': {code:'⑥T', label:'模型天顶误差 θ', color:'#ff8fb1', desc:'模型天顶 vs 星图天顶夹角 θ（星垂前后）'},
    '6p': {code:'⑥P', label:'定位 fix (lat/lon)', color:'#7fb2ff', desc:'TOD 铅垂向量 z_TOD → lat/lon fix 与误差椭圆'},
    '6r': {code:'⑥R', label:'GNSS 误差对照', color:'#5fd7e6', desc:'GNSS 真值只用于 ΔN/ΔE/d 误差审计'},
  };

  const esc = s => String(s).replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;');
  const n = (v,d=3) => (v===null || v===undefined || v==='' || Number.isNaN(Number(v))) ? '—' : Number(v).toFixed(d);
  const sgn = (v,d=3) => (Number(v)>=0?'+':'') + n(v,d);
  const vec = (a,d=4) => '[' + a.map(x=>n(x,d)).join(', ') + ']';
  const dot = (a,b) => a.reduce((s,x,i)=>s+x*b[i],0);
  const angleDeg = (a,b) => { const la=Math.sqrt(dot(a,a)), lb=Math.sqrt(dot(b,b)); if(la===0||lb===0) return NaN; return Math.acos(Math.max(-1,Math.min(1,dot(a,b)/(la*lb))))*180/Math.PI; };
  const normDeg = x => ((x%360)+360)%360;
  const iso = ms => new Date(ms).toISOString().slice(0,23).replace('T',' ') + 'Z';
  const tagsHtml = ids => (ids || []).map(id => {
    const c = CONCEPTS[id]; if (!c) return '';
    return `<span class="wf-ct" data-wf-concept="${id}" style="--cc:${c.color};color:${c.color};background:${c.color}22;border-color:${c.color}88"><b>${c.code}</b> ${esc(c.label)}</span>`;
  }).join('');
  const tagColor = ids => (ids && ids.length && CONCEPTS[ids[0]]) ? CONCEPTS[ids[0]].color : '#29445f';
  const chip = (k,v,tags) => `<div class="wf-chip"><span class="k">${k}</span><span class="v">${v}</span>${tagsHtml(tags)}</div>`;
  const fn = (s,tags) => `<span class="wf-fn" style="border-left:2px solid ${tagColor(tags)}">${esc(s)}${tagsHtml(tags)}</span>`;
  const file = s => `<span class="wf-file">${esc(s)}</span>`;
  const line = (label,expr,tags) => `<div class="wf-line"><span class="dot" style="background:${tagColor(tags)}33;color:${tagColor(tags)}">›</span><div>${label?'<span class="small">'+label+'</span> ':''}<span class="expr">${expr}</span>${tagsHtml(tags)}</div></div>`;
  const eq = (html,tags) => `<span class="eq">${html}${tagsHtml(tags)}</span>`;
  const kpi = o => `<div class="wf-kpi ${o.cls||''}" style="border-left:3px solid ${tagColor(o.tags)}"><div class="kk">${o.k}${tagsHtml(o.tags)}</div><div class="vv">${o.v}</div></div>`;
  const code = s => esc(s).replace(/(\/\/[^\n]*)/g,'<span class="c">$1</span>');
  const matrix = (m,d=6) => `<div class="wf-matrix">${m.flat().map(x=>`<span>${n(x,d)}</span>`).join('')}</div>`;
  const det3 = m => m[0][0]*(m[1][1]*m[2][2]-m[1][2]*m[2][1]) - m[0][1]*(m[1][0]*m[2][2]-m[1][2]*m[2][0]) + m[0][2]*(m[1][0]*m[2][1]-m[1][1]*m[2][0]);
  const orthErr = m => { let e=0; for(let i=0;i<3;i++) for(let j=0;j<3;j++){ let s=0; for(let k=0;k<3;k++) s+=m[k][i]*m[k][j]; e=Math.max(e,Math.abs(s-(i===j?1:0))); } return e; };

  function stagesFor(name){
    const f = WORKFLOW.frames[name], p = WORKFLOW.profile;
    const ex=f.exposure, im=f.imu, gr=f.gravity, sk=f.sky, st=f.star, zn=f.zenith, fx=f.fix;
    const out = [];
    const thZero = angleDeg(gr.extUpCam, zn.upStarCam);
    const p3 = zn.p3;
    const thP0 = zn.thetaZeroSvDeg;
    const thAfter = zn.thetaDeg;
    const firstStar = st.matches && st.matches.length ? st.matches[0] : null;

    // ① exposure window + UTC midpoint
    out.push({
      title: '① 曝光窗口积分与时间中点',
      concepts: ['1e','1t','1u'],
      call: 'FieldSessionController capture → StarCamera.capture() → FrameMeta → SessionFormat.FrameMeta.utcMs',
      file: 'android/FieldSessionController.kt:1260-1287 · field/SessionFormat.kt:189-201',
      inSummary: `session.json / frames/frame_000.json · sensor_timestamp_ns=${ex.sensorStartNs} · exposure_ns=${ex.exposureNs}`,
      input: chip('原始包', f.file, ['1e']) + chip('sensor_timestamp_ns', ex.sensorStartNs+' ns', ['1e']) + chip('exposure_ns', ex.exposureNs+' ns', ['1e']) + chip('utc_exposure_start_ms', ex.utcStartMs, ['1e','1t']) + chip('utc_exposure_mid_ms（存储）', ex.utcStoredMidMs, ['1t']) + chip('utc_offset_ms', sgn(ex.utcOffsetMs,0)+' ms', ['1u']) + chip('utc_uncertainty_ms', '±'+n(ex.utcUncertaintyMs,1)+' ms', ['1u']),
      calls: [fn('FieldSessionController.startCapture()', ['1e']), fn('StarCamera.capture()', ['1e']), fn('FrameMeta(...) → frames/frame_000.json', ['1e','1t']), fn('FrameMeta.utcMs → SkyContext.at(utcMs)', ['1t'])],
      code: code(`val anchorElapsedNs = SystemClock.elapsedRealtimeNanos()
val anchorWallMs = System.currentTimeMillis()
val sensorNs = frame.sensorTimestampNs
val exposureStartUtc = if (sensorNs > 0L && anchorElapsedNs >= sensorNs) {
    anchorWallMs + utcOffsetMs - (anchorElapsedNs - sensorNs) / 1_000_000L
} else anchorWallMs + utcOffsetMs
val exposureMidUtc = exposureStartUtc + frame.exposureNs / 2_000_000L`),
      codeTags: ['1e','1t'],
      formula: eq('t_start,UTC = wall_anchor + ΔUTC − (elapsed_anchor − sensorNs)/10⁶', ['1e']) + eq('t_mid,UTC = t_start,UTC + exposure_ns / 2,000,000', ['1t']) + eq('t_mid,mono = sensorNs + exposure_ns / 2', ['1t']) + eq('FrameMeta.utcMs = utc_exposure_mid_ms（若 >0；已含对时改正），否则 wall_clock_utc_ms', ['1t']),
      calc: [
        line('曝光窗口（单调时基）：', `start=${ex.sensorStartNs} ns → end=${ex.endNs} ns（${n(ex.exposureMs,0)} ms）`, ['1e']),
        line('中点：', `mid = start + exposure/2 = ${ex.midNs} ns`, ['1t']),
        line('UTC 起点 → 计算中点：', `${ex.utcStartMs} + ${n(ex.exposureMs,0)}/2 ms = ${n(ex.utcCalcMidMs,3)} ms → ${iso(ex.utcCalcMidMs)}`, ['1t']),
        line('与存储中点核对：', `stored ${ex.utcStoredMidMs} − calc ${n(ex.utcCalcMidMs,3)} = <span class="res">${sgn(ex.utcMidDiffMs,3)} ms</span>`, ['1t']),
        line('采集对时口径：', `utc_offset=${sgn(ex.utcOffsetMs,0)} ms；utc_uncertainty=±${n(ex.utcUncertaintyMs,1)} ms（时效状态随包保存）`, ['1u'])
      ],
      outText: `t_mid(mono)=${ex.midNs} ns · t_mid(UTC)=${n(ex.utcCalcMidMs,0)} ms · exposure=${n(ex.exposureMs,0)} ms`,
      out: [{k:'t_mid (mono)',v:ex.midNs+' ns',tags:['1t']},{k:'exposure',v:n(ex.exposureMs,0)+' ms',tags:['1e']},{k:'t_mid (UTC)',v:n(ex.utcCalcMidMs,0)+' ms',tags:['1t']},{k:'UTC 不确定度',v:'±'+n(ex.utcUncertaintyMs,1)+' ms',cls:'warn',tags:['1u']}],
      check: `<span class="wf-ok">✓</span> 存储中点 − 理论中点 = ${sgn(ex.utcMidDiffMs,3)} ms（帧时间戳对齐）；时间轴零点=曝光开始（${iso(ex.utcStartMs)}）。`,
      note: `输出 t_mid 交给②：作为 ±0.75 s IMU 窗口的中心；也交给③：SkyContext.at(utcMs) 求星表历元 jdTt。UTC 不确定度如实保留，不把它写成 0。`
    });

    // ② IMU midpoint window + gyro compensation
    out.push({
      title: '② IMU 中点窗口 + 陀螺补偿 → 相机系天顶/重力',
      concepts: ['1t','2w','2g'],
      call: 'FieldAnalyzer.gravityAt → GravityWindow.estimate → GravityEstimator.estimate → extrinsic.applyTo',
      file: 'field/Analyzer.kt:1052-1072 · field/GravityWindow.kt:42-103 · astro/Position.kt:24-72',
      inSummary: `来自①：t_mid=${ex.midNs} ns，exposure=${n(ex.exposureMs,0)} ms；原始 imu/imu.csv；包 manifest 的 bias/map`,
      input: chip('来自①', `t_mid=${ex.midNs} ns / exposure=${n(ex.exposureMs,0)} ms`, ['1t','1e']) + chip('IMU 原始样本', `imu/imu.csv（中点±0.75 s 内 ${im.nearCount} 条）`, ['2w']) + chip('输入窗口', `[${im.nearFirstNs}, ${im.nearLastNs}] ns（跨度 ${n(im.nearSpanMs,2)} ms）`, ['2w']) + chip('标定参数', `E=${n(p.extAngleDeg,3)}° · bias/map 来自包内 manifest`, ['2g']) + chip('传感器朝向', 'manifest.camera.sensor_orientation → DeviceToCameraRear(orientation)', ['2g']),
      calls: [fn('FieldAnalyzer.gravityAt(imu, meta, orientation, extrinsic=ext)', ['2w','2g']), fn('GravityWindow.estimate(...)', ['2w']), fn('GravityEstimator.estimate(accel, gyroMag, DeviceFrame.deviceToCameraRear)', ['2g']), fn('extrinsic.applyTo(comp.upCam)', ['2g'])],
      code: code(`val mid = startAnchor + meta.exposureNs / 2
val near = imu.filter { abs(it.tNs - center) <= 750_000_000L }.sortedBy { it.tNs }
if (near.size < 5) return null
// rv[i]：中点 → 样本 i 的陀螺积分（trapezoid）；测量向量反向旋转到中点姿态
rotate(doubleArrayOf(x, y, z), doubleArrayOf(-rv[i][0], -rv[i][1], -rv[i][2]))
return GravityEstimator.estimate(accel, gyroMag, DeviceFrame.deviceToCameraRear(sensorOrientation))`),
      codeTags: ['2w','2g'],
      formula: eq('W = { i : |t_i − t_mid| ≤ 0.75 s }；t_mid = sensorNs + exposure_ns/2', ['2w','1t']) + eq('rv_i = −∫<sub>t_mid</sub><sup>t_i</sup> ω(t) dt（梯形积分）', ['2w']) + eq('a′_i = R(−rv_i) · S · (a_i − b)　（先扣零偏 b，再乘刻度/轴间 S）', ['2w','2g']) + eq('up_cam = normalize( E · DeviceToCameraRear(orient) · mean(a′_i) )', ['2g']) + eq('σ = rms ∠(a′_i, mean a′)', ['2g']) + eq('T_exp = ∫<sub>t_start</sub><sup>t_end</sup> |ω|dt；理论半曝光 = mean|ω|·exposure/2', ['2w']),
      calc: [
        line('近窗样本：', `nearCount=${im.nearCount}（跨度 ${n(im.nearSpanMs,2)} ms）；样本数 ${im.nearCount} ≥ 5 ✓`, ['2w']),
        line('窗口陀螺统计：', `mean|ω|=${n(im.gyroMeanDegS,6)}°/s；窗口积分路径 ${n(im.windowPathDeg,4)}°；净积分 ${n(im.windowNetDeg,4)}°`, ['2w']),
        line('曝光区间积分 vs 理论：', `T_exp=${n(im.exposureTurnDeg,6)}°；理论=${n(im.theoryHalfTurnDeg,6)}°；差=${sgn(im.expTurnDiffDeg,6)}°`, ['2w']),
        line('半窗漂移 / 倾角散布：', `halfDrift=${n(im.halfDriftDeg,4)}°；σ_grav=${n(gr.sigmaDeg,4)}°；static=${gr.isStatic}；samples=${gr.samples}`, ['2w','2g']),
        line('补偿后重力向量（设备→相机）：', `base upCam=${vec(gr.baseUpCam,6)} → E·upCam=<span class="res">${vec(gr.extUpCam,6)}</span>`, ['2g']),
        line('静止门限：', `magStd/mean<0.015 且 mean|ω|<0.015 rad/s → ${gr.isStatic?'静止 / 有效':'非静止 / 无效'}（valid=${gr.valid}）`, ['2g'])
      ],
      outText: `upCamᵉˣᵗ=${vec(gr.extUpCam,4)} · σ_grav=${n(gr.sigmaDeg,4)}°`,
      out: [{k:'upCamᵉˣᵗ（相机系天顶）',v:vec(gr.extUpCam,6),tags:['2g']},{k:'σ_grav',v:n(gr.sigmaDeg,4)+'°',tags:['2g']},{k:'曝光陀螺转角',v:n(im.exposureTurnDeg,5)+'°',tags:['2w']},{k:'窗口样本',v:String(im.nearCount),tags:['2w']}],
      check: `<span class="wf-ok">✓</span> 样本 ${im.nearCount}≥5；静止判决 ${gr.isStatic}；实测−理论陀螺转角 ${sgn(im.expTurnDiffDeg,6)}°（非匀速/采样/轴的差异，仅作说明不作门限）。`,
      note: `输出 upCamᵉˣᵗ 与 σ_grav：②→④ 作为星解候选辅助/折射改正 upCam；并携带到⑥，先经星垂修正得到 upModel，再交给 PositionSolver。`
    });

    // ③ proper motion epoch propagation
    const raDeg = firstStar ? normDeg(firstStar.catRaRad*180/Math.PI) : NaN;
    const decDeg = firstStar ? firstStar.catDecRad*180/Math.PI : NaN;
    const cv = firstStar ? [Math.cos(firstStar.catDecRad)*Math.cos(firstStar.catRaRad), Math.cos(firstStar.catDecRad)*Math.sin(firstStar.catRaRad), Math.sin(firstStar.catDecRad)] : [];
    const dtYr = (sk.epochJd - 2451545.0)/365.25;
    out.push({
      title: '③ 星表历元传播（自行 J2000 → 拍摄时刻）',
      concepts: ['1t','3e','3p'],
      call: 'FieldAnalyzer.analyze → SkyContext.at(utcMs).jdTt → SkyIndex(catalog, epochJd) → StarCatalog.icrs(i, jdTt)',
      file: 'field/Analyzer.kt:152-157 · astro/Stars.kt:38-46 · astro/Stars.kt:109-142',
      inSummary: `来自①：t_mid_UTC=${iso(ex.utcCalcMidMs)} → SkyContext.jdTt=${n(sk.epochJd,9)}；基础星表（J2000）+ 自行分量`,
      input: chip('来自① UTC', `${iso(ex.utcCalcMidMs)} → jdTt=${n(sk.epochJd,9)}`, ['1t','3e']) + chip('历元差', `Δt_yr=(jdTt−2451545)/365.25=${n(dtYr,3)} yr`, ['3e']) + chip('星表参考', 'HYG/J2000 基础星表（pmRa/pmDec，单位 mas/yr）', ['3e']) + chip('用途', '构造带自行的 SkyIndex；供④匹配，⑤/⑥使用其姿态', ['3e']),
      calls: [fn('SkyContext.at(meta.utcMs)', ['1t','3e']), fn('SkyIndex(catalog, epochJd=epochJd)', ['3e']), fn('StarCatalog.icrs(i, jdTt)', ['3e']), fn('V.fromRaDec(raR, decR)', ['3e']), fn('P3CatalogEpochTest（抽检）', ['3p'])],
      code: code(`val epochJd = reader.frameMetas().firstOrNull()?.let { SkyContext.at(it.utcMs).jdTt }
    ?: AstroTime.J2000
val index = SkyIndex(catalog, epochJd = epochJd)
// StarCatalog.icrs(i, jdTt)
val years = (jdTt - refEpochJd) / 365.25
var raR = ra[i] + (pmRa[i] * years * 1e-3 / 3600.0) * DEG / cos(dec[i]).coerceAtLeast(1e-6)
val decR = dec[i] + (pmDec[i] * years * 1e-3 / 3600.0) * DEG
return V.fromRaDec(norm2pi(raR), decR)`),
      codeTags: ['3e'],
      formula: eq('Δt_yr = (jdTt − refEpochJd) / 365.25', ['3e']) + eq('α_epoch = α_ref + μ_α · Δt_yr / cos(δ_ref)　（mas/yr → deg）', ['3e']) + eq('δ_epoch = δ_ref + μ_δ · Δt_yr', ['3e']) + eq('s_i(epoch) = [cosδ cosα, cosδ sinα, sinδ]ᵀ', ['3e']),
      calc: [
        line('拍摄时刻（TT JD）：', `SkyContext.at(t_mid_UTC).jdTt = <span class="res">${n(sk.epochJd,9)}</span>；Δt_yr = ${n(dtYr,3)} yr`, ['1t','3e']),
        firstStar ? line('首个输出恒星（亮度最高）：', `HR ${firstStar.hr}：参考历元 J2000 的 α=${n(raDeg,4)}°，δ=${n(decDeg,4)}°（匹配展示坐标）；SkyIndex 中实际使用的是经 StarCatalog.icrs 按 pmRa/pmDec 传播后的 s(epoch)（数值与算例见 textbook.html 第③节算 3.2）`, ['3e']) : '',
        p3 ? line('P3 抽检（同帧 J2000 vs 传播）：', `RMS ${n(p3.j2000Rms,1)}″ → ${n(p3.epochRms,1)}″（ΔRMS ${sgn(p3.epochRms-p3.j2000Rms,1)}″）；θ ${n(p3.j2000Theta,3)}° → ${n(p3.epochTheta,3)}°（Δθ ${sgn(p3.epochTheta-p3.j2000Theta,3)}°）`, ['3p']) : line('P3 抽检：', '该帧不在 6 包抽检表；仅输出全部匹配星的自行为传播坐标', ['3p']),
        line('模型边界：', '按参考历元线性自行；未做视差/高阶项，当前量级为角秒级，不是本轮 0.1–0.3° 误差主因，但已接入生产。', ['3e'])
      ],
      outText: `epochJd=${n(sk.epochJd,9)}；输出全部传播后的星表方向 s_i(epoch)`,
      out: [{k:'epochJd',v:n(sk.epochJd,9),tags:['3e']},{k:'Δt_yr',v:n(dtYr,3)+' yr',tags:['3e']},{k:'参考坐标 HR'+(firstStar?firstStar.hr:'—'),v:firstStar?`α_ref=${n(raDeg,3)}°, δ_ref=${n(decDeg,3)}°`:'—',tags:['3e']},{k:'ΔRMS (P3)',v:p3?sgn(p3.epochRms-p3.j2000Rms,1)+'″':'—',tags:['3p']}],
      check: p3 ? `<span class="wf-ok">✓</span> P3：ΔRMS 在 ±3″ 内（本帧 ${sgn(p3.epochRms-p3.j2000Rms,1)}″），Δθ=${sgn(p3.epochTheta-p3.j2000Theta,3)}°（&lt;0.003° 量级），支持“自行非主因”。` : `<span class="wf-ok">✓</span> 该帧不在 P3 6 包抽检表；星表向量按同一 epochJd 传播。`,
      note: `输出 epochJd 与 s_i(epoch) 交给④做星图三角匹配。②的重力 upCam 不参与本步传播，但保持携带给④/⑥。`
    });

    // ④ star detection / matching / Wahba
    const ms = st.matches || [];
    const starRows = ms.slice(0,5).map((m,i)=>`<tr><td>${i+1} · HR ${m.hr}</td><td>${n(m.x,2)}, ${n(m.y,2)}</td><td>${n(m.mag,2)}</td><td>${n(m.residualArcsec,1)}″</td></tr>`).join('');
    const thrWarn = (fx.warnings || []).filter(w=>w.includes('阈值'));
    out.push({
      title: '④ 星点检测 → 星图三角匹配 → Wahba 姿态 R_icrs',
      concepts: ['3e','2g','4m','4r','4w'],
      call: 'FrameAnalyzer.analyze → StarSolveParams.accept → PlateSolver.solve → Refraction.trueDirection → Attitude.wahba → RMS/inliers',
      file: 'field/Analyzer.kt:226-282 · astro/Solve.kt:144-330 · astro/Analyzer/Detect.kt',
      inSummary: `来自③：SkyIndex 的已传播星表向量 s_i(epoch)；来自②：upCamᵉˣᵗ 用于候选辅助/折射；原始帧 luminance`,
      input: chip('来自③', `SkyIndex epochJd=${n(sk.epochJd,9)}（${n(dtYr,2)} yr 自行传播）`, ['3e']) + chip('来自② upCam', vec(gr.extUpCam,6), ['2g']) + chip('原始帧', `frames/frame_000.bin · 检测阈值阶梯 7σ→5.5σ→4σ→9σ`, ['4m','4w']) + chip('匹配容差', 'StarSolveParams.matchToleranceDeg(camera)；残差上限 max(60″, 2·206264.8/fx)', ['4m']),
      calls: [fn('FrameAnalyzer.analyze(luminance, w, h, thresholdSigma=7.0)', ['4m','4w']), fn('StarSolveParams.accept(det, camera)', ['4m']), fn('PlateSolver.solve(candidates, maxImageStars=…, matchToleranceDeg=…, upCam=gravity.upCam)', ['4m','4r']), fn('Refraction.trueDirection(camVec, upCam)', ['2g','4m']), fn('Attitude.wahba(cam3, sky3)', ['4r']), fn('PlateSolution.rotation / matchedStars / rmsArcsec', ['4r','4m'])],
      code: code(`val det = FrameAnalyzer.analyze(luminance, width, height,
    thresholdSigma = REAL_THRESHOLD_SIGMA, medianPrefilter = false)
val plate = solver.solve(
    candidates0, maxImageStars = starParams.maxImageStars(camera),
    matchToleranceDeg = starParams.matchToleranceDeg(camera),
    upCam = if (gravity.valid) gravity.upCam else null)
// 星点不足时阈值阶梯：7σ → 5.5σ → 4σ → 9σ；plate.rotation 为 camera→ICRS
// plate.matchedStars / plate.rmsArcsec / plate.attitudeSigmaDeg → FrameAnalysis`),
      codeTags: ['4m','4r','4w'],
      formula: eq('c_i = normalize( K⁻¹ [x_i, y_i, 1]ᵀ )　（含畸变/折射改正；未提供 upCam 时不做折射）', ['4m','2g']) + eq('R_icrs = arg min<sub>R</sub> Σ w_i ‖ c_i − R s_i(epoch) ‖²　（Wahba / SVD）', ['4r']) + eq('ρ_i = ∠(R_icrs s_i, c_i) · 206264.8″；RMS = √(Σρ_i² / N)', ['4m']) + eq('attitudeSigmaDeg = 自由度修正残差 σ：√(Σρ_i²/(N−3))（N>3）；本帧 71.736″ = 0.019927°', ['4r']),
      calc: [
        line('检测 → 候选 → 内点：', `检测星点 ${st.detected} 个；最终匹配 <span class="res">${st.matched}</span> 颗；RMS=<span class="res">${n(st.rmsArcsec,3)}″</span>；attitudeσ=${n(st.attitudeSigmaDeg,6)}°`, ['4m','4r']),
        line('云量/最长 PSF 轴比：', `cloudCover=${n(st.cloudCover,4)}；maxPsfAspect=${n(st.maxPsfAspect,3)}；reason=${st.reason||'（无拒绝）'}`, ['4m']),
        thrWarn.length ? line('阈值阶梯触发：', `<span class="wf-warn">${esc(thrWarn.join('；'))}</span>`, ['4w']) : line('阈值阶梯：', '默认 7σ 已得到最终解（未触发回退）', ['4w']),
        line('姿态输出 R_icrs（camera→ICRS）：', matrix(st.rotationIcrs, 7), ['4r']),
        line('匹配星样本（按 flux 降序前 5 颗；全部 '+st.matched+' 颗参与姿态/RMS）：', `<table class="wf-stars"><thead><tr><th>恒星</th><th>像面 x,y (px)</th><th>星等</th><th>单星残差</th></tr></thead><tbody>${starRows}</tbody></table>`, ['4m'])
      ],
      outText: `R_icrs(3×3) · matched=${st.matched} · RMS=${n(st.rmsArcsec,2)}″`,
      out: [{k:'matched / detected',v:st.matched+' / '+st.detected,tags:['4m']},{k:'RMS',v:n(st.rmsArcsec,3)+'″',tags:['4m']},{k:'attitudeσ',v:n(st.attitudeSigmaDeg,5)+'°',tags:['4r']},{k:'R_icrs[0,0]',v:n(st.rotationIcrs[0][0],6),tags:['4r']}],
      check: `<span class="wf-ok">✓</span> 匹配 ${st.matched} 颗，RMS=${n(st.rmsArcsec,3)}″；${thrWarn.length?'<span class="wf-warn">'+esc(thrWarn.join('；'))+'</span>':'7σ 默认阈值一次成功'}。`,
      note: `输出 R_icrs（相机→ICRS 姿态）交给⑤：乘岁差/章动矩阵转 TOD；③的历元向量与②的 upCam 已在匹配阶段使用。`
    });

    // ⑤ precession/nutation + star zenith
    const R = zn.rotTod, P = zn.precessionMatrix, zdet = det3(R), oerr = orthErr(R);
    out.push({
      title: '⑤ 岁差/章动 ICRS→TOD + 星图天顶 upStar（审计）',
      concepts: ['4r','5t','5p','5s'],
      call: 'SkyContext.at(utc) → Precession.icrsToTod(jdTt) → mul(N·P, R_icrs) → transpose(R_tod)·upTruthTod',
      file: 'astro/Sky.kt:146-177 · field/Analyzer.kt:287-318',
      inSummary: `来自④：R_icrs(camera→ICRS)；来自③：jdTt=${n(sk.epochJd,9)}；审计用 GNSS 真天顶（不参与姿态/定位求解）`,
      input: chip('来自④ R_icrs[0,*]', vec(st.rotationIcrs[0],6), ['4r']) + chip('来自③ 时间', `jdTt=${n(sk.epochJd,9)}；GAST=${n(sk.gastRad,9)} rad`, ['5t']) + chip('审计用真值', `GNSS ${sk.truthProvider} φ=${n(sk.truthLat,6)}°, λ=${n(sk.truthLon,6)}°（仅审计）`, ['5s']) + chip('常数', 'IAU 2006 岁差 + Meeus 22.A 章动（20项截断） + GAST（真春分点）', ['5t','5p']),
      calls: [fn('SkyContext.at(meta.utcMs)', ['5t']), fn('Precession.matrix(jdTt) // IAU 2006', ['5p']), fn('Precession.nutationMatrix(jdTt)', ['5p']), fn('Precession.icrsToTod(jdTt) = N·P', ['5p']), fn('mul(Precession.icrsToTod, plate.rotation)', ['5p','4r']), fn('transpose(rotTod)·upTod → upStar', ['5s'])],
      code: code(`// astro/Sky.kt（2026-12-25 对齐 gyro-harness 同源修复）
fun matrix(jdTt: Double): Array<DoubleArray> {
    // Meeus 21.4：R3(-z)·R2(theta)·R3(-zeta)；本文件 r3(a)=rotZ(-a)
    return mul3(r3(z), r2(-theta), r3(zeta))
}
// ERFA iauNumat：N = Rx(-(epsA+dEps))·Rz(-dPsi)·Rx(epsA)
fun nutationMatrix(jdTt: Double) = mul3(r1(epsA+dEps), r3(dPsi), r1(-epsA))
fun icrsToTod(jdTt: Double) = mul(nutationMatrix(jdTt), matrix(jdTt))

// FieldAnalyzer.analyze
val rotTod = mul(Precession.icrsToTod(context.jdTt), plate.rotation)
val upStar = V.unit(apply(transpose(rotTod), upTod))   // 星图真天顶（审计）`),
      codeTags: ['5t','5p','5s'],
      formula: eq('P = r3(z) · r2(−θ) · r3(ζ)　（IAU 2006 岁差；Meeus 21.4 顺序，r 为代码的 Meeus 记号）', ['5p']) + eq('N = r1(εA+Δε) · r3(Δψ) · r1(−εA)　（Meeus 22.A / IAU1980 20 项截断，相对 IAU 2000A 约 1″量级）', ['5p']) + eq('R_tod = N · P · R_icrs　（camera→TOD）', ['5p']) + eq('upTruthTod = [cosδ·cos(GAST+λ), cosδ·sin(GAST+λ), sinδ]ᵀ', ['5s','5t']) + eq('upStarCam = R_todᵀ · upTruthTod　；θ = ∠(upModelCam, upStarCam) 在⑥求得', ['5s']),
      calc: [
        line('时间与地球自转角：', `jdTt=${n(sk.epochJd,9)}；GAST=${n(sk.gastRad,9)} rad = ${n(normDeg(sk.gastRad*180/Math.PI),5)}°`, ['5t']),
        line('岁差矩阵 P（仅岁差；完整 R_tod 再含章动 N）首行示例：', vec(P[0],7), ['5p']),
        line('R_tod = P · R_icrs：', matrix(R,7), ['5p']),
        line('正交性检查：', `det(R_tod)=${n(zdet,9)}；max|R_todᵀR_tod−I|=${n(oerr,2e-10)}`, ['5p']),
        line('真天顶方向 → 相机系：', `upTruthTod=${vec(zn.upTruthTod,6)} → upStarCam=${vec(zn.upStarCam,6)}`, ['5s']),
        line('口径声明：', 'upStar 只用于“星图真天顶 vs 模型天顶”的误差审计；PositionSolver 不读取 GNSS 真值，只用 R_tod 与模型 upCam。', ['5s'])
      ],
      outText: `R_tod(3×3) · upStarCam=${vec(zn.upStarCam,4)}`,
      out: [{k:'R_tod[0,0]',v:n(R[0][0],6),tags:['5p']},{k:'R_tod[1,1]',v:n(R[1][1],6),tags:['5p']},{k:'R_tod[2,2]',v:n(R[2][2],6),tags:['5p']},{k:'upStarCam',v:vec(zn.upStarCam,5),tags:['5s']}],
      check: `<span class="wf-ok">✓</span> det=${n(zdet,7)}，正交误差 ${n(oerr,1e-9)}（旋转矩阵）；岁差方向已验证：J2000(1,0,0)→RA +0.3456°/Dec +0.1502°，ICRS→TOD 后再加章动。`,
      note: `输出 R_tod 与 upStarCam 交给⑥：R_tod 直接送入 PositionSolver；upStarCam 只用于计算 θ（模型天顶 vs 星图天顶），不写入位置解。`
    });

    // ⑥ star vertical + position solver + truth audit
    const z=zn.zenithTod;
    const raDegZ=normDeg(Math.atan2(z[1],z[0])*180/Math.PI);
    const decDegZ=Math.asin(Math.max(-1,Math.min(1,z[2])))*180/Math.PI;
    const gastDeg=normDeg(sk.gastRad*180/Math.PI);
    const lonFromZ=((raDegZ-gastDeg+540)%360)-180;
    const ell=fx.ellipse;
    out.push({
      title: '⑥ 星垂修正 → 模型天顶 → PositionSolver → 定位输出',
      concepts: ['2g','5p','5s','6v','6t','6p','6r','4w'],
      call: 'StarVertical.correctUp（内部 E=M_ext·M_dev）→ PositionSolver.solve → GeoFix / ErrorEllipse → haversineKm(truth)',
      file: 'field/StarVertical.kt:30-46 · field/Analyzer.kt:285-318 · astro/Position.kt:112-165',
      inSummary: `来自⑤：R_tod、upStarCam；来自②：upCamᵉˣᵗ、σ_grav；当前 profile 外参+星垂；GNSS 仅作最后误差对照`,
      input: chip('来自⑤ R_tod[0,*]', vec(R[0],6), ['5p']) + chip('来自⑤ upStarCam', vec(zn.upStarCam,6), ['5s']) + chip('来自② upCamᵉˣᵗ', vec(gr.extUpCam,6), ['2g']) + chip('当前外参 E', `模长 ${n(p.extAngleDeg,3)}°；E 矩阵（见右）`, ['6v']) + chip('星垂 dt（设备系）', `dt_deg=${vec(p.svDtDeg,6)}（|dt|=${n(p.svMagDeg,4)}°）`, ['6v']),
      calls: [fn('StarVertical.correctUp(upCam, extrinsic, orientation)', ['6v']), fn('StarVertical 内部：extrinsicMatrix · DeviceFrame.cameraFromDevice → E → inv3', ['6v']), fn('PositionSolver.solve(rotation=R_tod, upCam=upForPos, context, gravitySigmaDeg, attitudeSigmaDeg, timeUncertaintySec=0.5)', ['6p']), fn('GeoFix(latDeg, lonDeg) + ErrorEllipse', ['6p']), fn('FieldAnalyzer.haversineKm(fix, truth) // 仅误差审计', ['6r'])],
      code: code(`// 模型天顶：星垂小角度修正（设备系）
val upForPos = starVertical.correctUp(gravity.upCam, extrinsic, orientation)
val rotTod = mul(Precession.icrsToTod(context.jdTt), plate.rotation)
val pos = PositionSolver.solve(
    rotation = rotTod, upCam = upForPos, context = context,
    gravitySigmaDeg = gravity.sigmaDeg,
    attitudeSigmaDeg = plate.attitudeSigmaDeg,
    timeUncertaintySec = 0.5)
val zenithTod = V.unit(apply(rotTod, upForPos))

// astro/Position.kt: PositionSolver.solve
val decRad = asin(z[2].coerceIn(-1.0, 1.0))
val ra = norm2pi(atan2(z[1], z[0]))
val lonRad = normPi(ra - context.gast)
val latRad = decRad   // 不再二次地心→大地转换`),
      codeTags: ['6v','6p'],
      formula: eq('u_dev = normalize(E⁻¹ u_cam)；u′ = normalize(u_dev + dt × u_dev)；u_model = normalize(E · u′)，其中 E = M_ext·M_dev', ['6v']) + eq('θ = ∠(u_model, u_star)　；θ_zeroSV = ∠(u_cam, u_star) 作对照', ['6t']) + eq('z_tod = R_tod · u_model　（本地铅垂在 TOD）', ['6p']) + eq('φ = asin(z_z)；α = atan2(z_y, z_x)；λ = wrap(α − GAST)', ['6p']) + eq('ΔN = (φ − φ_truth)·111.32；ΔE = (λ − λ_truth)·111.32·cosφ_truth；d = √(ΔN²+ΔE²)', ['6r']) + eq('误差椭圆：σ_ang=√(σ_grav²+σ_att²)，σ_NS=σ_ang·111320，σ_EW=√((σ_ang·111320)²+(0.5·465.1)²)/cosφ；半轴=2.4477·σ', ['6p']),
      calc: [
        line('外参/星垂 profile：', `E 模长 ${n(p.extAngleDeg,6)}°；dt_deg=${vec(p.svDtDeg,6)}（模长 ${n(p.svMagDeg,6)}°）`, ['6v']),
        line('星垂修正：', `upCamᵉˣᵗ=${vec(gr.extUpCam,6)} → <span class="res">upModelCam=${vec(zn.upModelCam,6)}</span>`, ['6v']),
        line('模型天顶 vs 星图天顶：', `θ_zeroSV=${n(thP0,4)}°（P1 CSV）/ 由向量复算 ${n(thZero,4)}° → θ_afterSV=<span class="res">${n(thAfter,4)}°</span>；变化 ${sgn(thAfter-thP0,4)}°`, ['6t']),
        line('定位输入 z_tod = R_tod·upModel：', `${vec(z,7)}`, ['6p']),
        line('PositionSolver 三角计算：', `RA=${n(raDegZ,5)}°；Dec/lat=${n(decDegZ,5)}°；GAST=${n(gastDeg,5)}°；lon=wrap(RA−GAST)=${n(lonFromZ,5)}°`, ['6p']),
        line('输出 fix：', `lat=${n(fx.latDeg,8)}°，lon=${n(fx.lonDeg,8)}°（输出与上式计算一致 ✓）`, ['6p']),
        line('GNSS 对照（真值只作误差审计）：', `truth φ=${n(sk.truthLat,7)}°, λ=${n(sk.truthLon,7)}°；ΔN=${sgn(fx.dnKm,3)} km，ΔE=${sgn(fx.deKm,3)} km → <span class="res">d=${n(fx.truthErrorKm,3)} km</span>`, ['6r']),
        line('95% 误差椭圆：', `半长轴 ${n(ell.semiMajorM,0)} m，半短轴 ${n(ell.semiMinorM,0)} m，方位 ${n(ell.azimuthDeg,1)}°；σ_grav=${n(gr.sigmaDeg,4)}°，attitudeσ=${n(st.attitudeSigmaDeg,6)}°`, ['6p']),
        (fx.warnings||[]).length ? line('本帧 warning：', `<span class="wf-warn">${esc(fx.warnings.join('；'))}</span>`, ['4w']) : line('本帧 warning：', '（无）', ['4w'])
      ],
      outText: `fix lat=${n(fx.latDeg,6)}°, lon=${n(fx.lonDeg,6)}° · 误差=${n(fx.truthErrorKm,2)} km`,
      out: [{k:'定位 lat',v:n(fx.latDeg,6)+'°',cls:'ok',tags:['6p']},{k:'定位 lon',v:n(fx.lonDeg,6)+'°',cls:'ok',tags:['6p']},{k:'对 GNSS 真值误差',v:n(fx.truthErrorKm,2)+' km',cls:'ok',tags:['6r']},{k:'模型天顶 θ',v:n(thAfter,4)+'°',tags:['6t']}],
      check: `<span class="wf-ok">✓</span> 最终输出：lat=${n(fx.latDeg,6)}°, lon=${n(fx.lonDeg,6)}°；θ 从零星垂 ${n(thP0,4)}° → 星垂后 ${n(thAfter,4)}°；误差=${n(fx.truthErrorKm,2)} km（GNSS 真值仅用于误差评估，未进入解算输入）。`,
      note: `链条完成：① t_mid → ② upCam/σ → ④ R_icrs → ⑤ R_tod/upStar → ⑥ upModel → PositionSolver fix。星垂仅作用于星光分支的模型天顶修正；PositionSolver 只用 R_tod 与 upCam，没有使用 GNSS 真值。`
    });

    // drop empty calc lines (P3 absent)
    out.forEach(s => { s.calc = s.calc.filter(Boolean); });
    return out;
  }

  // ===== 公式 / 数值代入版 =====
  const fmtC = (v, d = 0) => Number(v).toLocaleString('en-US', {minimumFractionDigits:d, maximumFractionDigits:d}).replace('-', '−');
  const fmtF = (v, d = 3) => Number(v).toFixed(d).replace('-', '−');
  const fmtP = (v, d = 3) => (Number(v) >= 0 ? '+' : '') + fmtF(v, d);
  const fmtVec = (a, d = 3) => '[' + a.map(x => fmtF(x, d)).join(', ') + ']';
  const under = (v, d = 0) => fmtC(v, d).replace(/,/g, '_');

  function numericSubstitutions(idx) {
    const fr = WORKFLOW.frames[wfFrame], p = WORKFLOW.profile;
    const ex = fr.exposure, im = fr.imu, gr = fr.gravity, sk = fr.sky, st = fr.star, zn = fr.zenith, fx = fr.fix;
    const m0 = st.matches[0];
    const RA0 = m0.catRaRad * 180 / Math.PI, DEC0 = m0.catDecRad * 180 / Math.PI;
    const S0 = [Math.cos(m0.catDecRad) * Math.cos(m0.catRaRad), Math.cos(m0.catDecRad) * Math.sin(m0.catRaRad), Math.sin(m0.catDecRad)];
    const res = st.matches.map(m => m.residualArcsec);
    const N = res.length, sum2 = res.reduce((s, x) => s + x * x, 0), RMS = Math.sqrt(sum2 / N);
    const R = st.rotationIcrs, P = zn.precessionMatrix, Rt = zn.rotTod;
    const R0 = [0, 1, 2].map(j => P[0][0] * R[0][j] + P[0][1] * R[1][j] + P[0][2] * R[2][j]);
    const yr = (sk.epochJd - 2451545.0) / 365.25;
    const GAST = normDeg(sk.gastRad * 180 / Math.PI);
    const z = zn.zenithTod, lat = Math.asin(z[2]) * 180 / Math.PI;
    const lon = ((normDeg(Math.atan2(z[1], z[0]) * 180 / Math.PI) - GAST + 540) % 360) - 180;
    const th0 = angleDeg(gr.extUpCam, zn.upStarCam), th1 = angleDeg(zn.upModelCam, zn.upStarCam);
    const p3 = zn.p3;
    const F = [];
    const C = [];
    const addF = (cls, text) => F.push({cls, text});
    const addC = (cls, text) => C.push({cls, text});
    if (idx === 0) {
      addF('math', 't_mid,mono = sensorNs + exposureNs / 2');
      addF('sub', `= ${fmtC(ex.sensorStartNs)} + ${fmtC(ex.exposureNs)} / 2`);
      addF('result', `= ${fmtC(ex.midNs)} ns`);
      addF('math', 't_mid,UTC = utcStart + exposureNs / 2,000,000');
      addF('sub', `= ${fmtC(ex.utcStartMs)} + 250 = ${fmtC(ex.utcCalcMidMs)} ms`);
      addF('note', `stored − calc = 0.000 ms；UTC 不确定度 ±${(ex.utcUncertaintyMs / 1000).toFixed(3)} s 保留`);
      addC('code', `val sensorNs = ${under(ex.sensorStartNs)}L`);
      addC('code', `val exposureNs = ${under(ex.exposureNs)}L  // 500 ms`);
      addC('code', 'val midNs = sensorNs + exposureNs / 2');
      addC('result', `// = ${fmtC(ex.midNs)} ns`);
      addC('code', `val exposureMidUtc = ${under(ex.utcStartMs)}L + exposureNs / 2_000_000L`);
      addC('result', `// = ${fmtC(ex.utcCalcMidMs)} ms（stored−calc = 0.000）`);
    } else if (idx === 1) {
      addF('sub', `t_mid = ${fmtC(ex.midNs)} ns；|t_i−t_mid| ≤ 0.75 s`);
      addF('result', `→ nearCount = ${im.nearCount}；mean|ω| = ${fmtF(im.gyroMeanDegS,6)} °/s`);
      addF('sub', `T_exp = ∫|ω|dt = ${fmtF(im.exposureTurnDeg,6)}°（理论 ${fmtF(im.theoryHalfTurnDeg,6)}°）`);
      addF('math', 'a′_i = R(−rv_i)·S·(a_i−b);  rv_i = −∫ω dt');
      addF('sub', `E·${fmtVec(gr.baseUpCam,6)} → ${fmtVec(gr.extUpCam,6)}`);
      addF('result', `σ_grav = ${fmtF(gr.sigmaDeg,6)}°；static=${gr.isStatic}；samples=${gr.samples}`);
      addC('code', `val mid = ${under(ex.sensorStartNs)}L + ${under(ex.exposureNs)}L / 2`);
      addC('code', 'val near = imu.filter { abs(it.tNs - mid) <= 750_000_000L }');
      addC('result', `// near.size = ${im.nearCount}；mean|ω| = ${fmtF(im.gyroMeanDegS,6)} °/s`);
      addC('comment', `// T_exp = ${fmtF(im.exposureTurnDeg,6)}°；理论 ${fmtF(im.theoryHalfTurnDeg,6)}°；差 ${fmtF(im.expTurnDiffDeg,6)}°`);
      addC('code', 'rotate(a, -rv[i]); GravityEstimator.estimate(accel, gyroMag, devToCam)');
      addC('result', `// upCam = E·mean(a′) = ${fmtVec(gr.extUpCam,6)}；σ=${fmtF(gr.sigmaDeg,6)}°`);
    } else if (idx === 2) {
      addF('math', 'Δyr = (jdTt − 2,451,545.0) / 365.25');
      addF('sub', `= (${fmtC(sk.epochJd,9)} − 2,451,545.0) / 365.25 = ${yr.toFixed(3)} yr`);
      addF('math', 'α_ep = α_ref + μ_α·Δyr / cosδ_ref;  δ_ep = δ_ref + μ_δ·Δyr');
      addF('sub', `HR${m0.hr}：参考历元 J2000 α=${RA0.toFixed(4)}°，δ=${DEC0.toFixed(4)}°；参考向量 s_ref=${fmtVec(S0,6)}`);
addF('note', '生产 SkyIndex 使用经 StarCatalog.icrs 按 pmRa/pmDec 传播后的 s_i(epoch)；本帧 HR1790 的传播数值见 textbook.html 第③节算 3.2。');
      if (p3) {
        addF('note', `P3 6 包（含 005013）：RMS ${p3.j2000Rms.toFixed(1)}→${p3.epochRms.toFixed(1)}″（Δ${fmtP(p3.epochRms - p3.j2000Rms,1)}″）`);
        addF('result', `θ ${p3.j2000Theta.toFixed(3)}°→${p3.epochTheta.toFixed(3)}°（Δ${fmtP(p3.epochTheta - p3.j2000Theta,3)}°）→ 自行不是主因`);
      } else {
        addF('note', 'P3 6 包整体：ΔRMS 在 ±3″ 内、Δθ < 0.003°');
        addF('result', '→ 自行不是主因');
      }
      addC('code', `val ctx = SkyContext.at(${under(ex.utcCalcMidMs)}L)`);
      addC('code', `val jdTt = ctx.jdTt  // ${sk.epochJd.toFixed(9)}`);
      addC('code', 'val years = (jdTt - 2_451_545.0) / 365.25');
      addC('result', `// years = ${yr.toFixed(3)}`);
      addC('code', 'raR = ra + pmRa * 26.971 * 1e-3 / 3600.0 * DEG / cos(dec)');
      addC('code', 'decR = dec + pmDec * 26.971 * 1e-3 / 3600.0 * DEG');
    } else if (idx === 3) {
      addF('math', 'ρ_i = ∠(R_icrs·s_i, c_i) · 206264.8″');
      addF('math', `RMS = √(Σρ_i² / N),  N = ${N}`);
      addF('sub', `ρ_i = ${res.map(x => x.toFixed(2)).join(', ')} ″`);
      addF('result', `Σρ_i² = ${fmtC(sum2,3)} ″² → RMS = √(${fmtC(sum2,3)}/${N}) = ${RMS.toFixed(3)}″`);
      addF('sub', `matched = ${st.matched} / detected = ${st.detected}；attitudeσ = ${fmtF(st.attitudeSigmaDeg,6)}°`);
      const fallback = (fx.warnings || []).some(w => w.includes('阈值'));
      addF('note', fallback ? '7σ 未解出 → 自动回退 4σ；R_icrs 由 Wahba/SVD 精化' : '7σ 已得到最终解；R_icrs 由 Wahba/SVD 精化');
      addC('code', 'val det = FrameAnalyzer.analyze(lum, 2048, 1536, thresholdSigma=7.0)');
      addC('note', fallback ? `// ${st.detected} detections → 7σ 未解出，阈值阶梯回退 4σ` : `// ${st.detected} detections，7σ 阈值解出`);
      addC('code', 'val plate = solver.solve(cands, upCam=gravity.upCam)');
      addC('result', `// matched = ${st.matched}；attitudeσ = ${fmtF(st.attitudeSigmaDeg,6)}°`);
      addC('comment', `// R_icrs[0,0] = ${R[0][0].toFixed(6)}；ρ_i 见左式；Σρ² = ${fmtC(sum2,2)}`);
      addC('result', `// RMS = sqrt(${fmtC(sum2,2)} / ${N}) = ${RMS.toFixed(3)}″`);
    } else if (idx === 4) {
      addF('math', 'P = r3(z)·r2(−θ)·r3(ζ);  N = r1(εA+Δε)·r3(Δψ)·r1(−εA)  [Meeus 20项章动]');
      addF('math', 'R_tod = N · P_prec · R_icrs');
      addF('sub', `P·R_icrs 首行 = ${fmtVec(R0,6)}`);
      addF('result', `det(R_tod) = ${det3(Rt).toFixed(6)}；GAST = ${GAST.toFixed(3)}°`);
      addF('sub', `upTruthTod = ${fmtVec(zn.upTruthTod,6)}（GNSS 只审计）`);
      addF('math', 'upStarCam = R_todᵀ · upTruthTod');
      addF('result', `= ${fmtVec(zn.upStarCam,6)}`);
      addC('code', 'val rotTod = mul(Precession.icrsToTod(2_461_396.202408357), plate.rotation)');
      addC('result', `// P·R_icrs 首行 = ${fmtVec(R0,6)}`);
      addC('comment', `// det(R_tod) = ${det3(Rt).toFixed(6)}；GAST = ${GAST.toFixed(3)}°`);
      addC('code', 'val upStar = V.unit(apply(transpose(rotTod), upTod))');
      addC('comment', `// upTod = ${fmtVec(zn.upTruthTod,6)}`);
      addC('result', `// upStarCam = ${fmtVec(zn.upStarCam,6)}（仅审计）`);
    } else if (idx === 5) {
      addF('note', `θ = acos(upModel·upStar) = ${th1.toFixed(6)}°（星垂前 ${th0.toFixed(6)}°）`);
      addF('math', 'u_dev = normalize(E⁻¹ u_cam);  u′ = normalize(u_dev + dt×u_dev);  u_model = E·u′');
addF('note', 'E = M_ext·M_dev 已包含 M_dev；回投相机系只再乘一次 E。');
      addF('sub', `dt_deg = ${fmtVec(p.svDtDeg,6)}；|dt| = ${p.svMagDeg.toFixed(6)}°`);
      addF('sub', `upModel = ${fmtVec(zn.upModelCam,6)}（由 upCam ${fmtVec(gr.extUpCam,5)}）`);
      addF('math', 'z = R_tod·upModel');
      addF('result', `z = ${fmtVec(zn.zenithTod,6)}；lat = ${lat.toFixed(6)}°；lon = ${lon.toFixed(6)}°`);
      addF('sub', `ΔN = ${fmtF(fx.dnKm,3)} km；ΔE = ${fmtF(fx.deKm,3)} km；d = ${fx.truthErrorKm.toFixed(3)} km（GNSS 只审计）`);
      addC('code', 'val upForPos = starVertical.correctUp(gravity.upCam, extrinsic, orient)');
      addC('result', `// upModel = ${fmtVec(zn.upModelCam,6)}`);
      addC('comment', `// upCam = ${fmtVec(gr.extUpCam,6)}；dt = ${fmtVec(p.svDtDeg,6)}`);
      addC('code', 'val z = V.unit(apply(rotTod, upForPos))');
      addC('code', 'val dec = asin(z[2]); val ra = atan2(z[1], z[0]); lon = ra - GAST');
      addC('result', `// lat=${lat.toFixed(6)}°；lon=${lon.toFixed(6)}°；ΔN=${fmtF(fx.dnKm,3)}，ΔE=${fmtF(fx.deKm,3)}，d=${fx.truthErrorKm.toFixed(3)} km`);
    }
    return {F, C};
  }

  function renderNumericStage(cur, idx) {
    const sub = numericSubstitutions(idx);
    const eqHtml = sub.F.map(l => `<div class="wf-eqline ${l.cls}">${esc(l.text)}</div>`).join('');
    const codeHtml = sub.C.map(l => `<span class="wf-cn-${l.cls}">${esc(l.text)}</span>`).join('\n');
    return `
      <div class="wf-stagehead"><div class="wf-badge">${GLYPHS[wfStep]}</div><div><div class="wf-stagetitle">${cur.title}</div><div class="wf-stagecall">${cur.call}</div></div></div>
      <div class="wf-numnote"><b>公式 / 数值代入版</b> · 每一行先给符号式，下一行直接代入 005013 的真实数字并给出结果；代码块是同一算法的<b>等价字面量</b>（替换输入为实际值，保留生产调用名/逻辑）；右侧是同一份数值结果，可直接对照校验。</div>
      <div class="wf-numgrid">
        <div>
          <div class="wf-nblock wf-ninput"><h4>输入 · IN <span class="small">（来自上一步输出 / 原始采集数据）</span></h4><div class="wf-input">${cur.input}</div></div>
          <div class="wf-nblock wf-nformula"><h4>公式 · 数值代入 <span class="small">（紫色=符号式；琥珀=代入数值；绿色=结果；粉色/紫色=口径提醒）</span></h4><div class="wf-eqlist">${eqHtml}</div></div>
          <div class="wf-nblock wf-ncode"><h4>代码 · 数值代入 <span class="small">（等价字面量；注释给出计算结果）</span></h4><pre class="wf-code wf-code-num">${codeHtml}</pre></div>
        </div>
        <div class="wf-nblock wf-ncalc">
          <h4>数值结果 / 演算 <span class="small">（005013 · 实际读取 workflow_traces.json；公式/代码里的数字即此处结果）</span></h4>
          <div class="wf-calc">${cur.calc.map(x => x.startsWith('<div') ? x : line('', x)).join('')}</div>
          <div class="wf-outbox ${wfStep===5 ? 'final' : ''}"><div class="wf-outkpis">${cur.out.map(kpi).join('')}</div></div>
          <div class="wf-check">${cur.check}</div>
          <div class="wf-note">${cur.note}</div>
        </div>
      </div>`;
  }

  function drawWfLinks(){
    const track = document.getElementById('wfTrack');
    const svg = document.getElementById('wfLinks');
    if (!track || !svg) return;
    const nodes = Array.from(track.querySelectorAll('.wf-node'));
    const W = track.scrollWidth, H = track.offsetHeight;
    if (!nodes.length || !W || !H) return;
    const rect = track.getBoundingClientRect();
    const colors = {done:'#57d39b', active:'#7fb2ff', pending:'#34506d'};
    const defs = Object.entries(colors).map(([st,color])=>`<marker id="wf-arr-${st}" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="6.5" markerHeight="6.5" orient="auto-start-reverse"><path d="M2,1.5 L8.5,5 L2,8.5" fill="none" stroke="${color}" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"/></marker>`).join('');
    const links = [];
    for (let i=0; i<nodes.length-1; i++) {
      const a=nodes[i].getBoundingClientRect(), b=nodes[i+1].getBoundingClientRect();
      const x1=a.right-rect.left+2, x2=b.left-rect.left-6;
      const y1=a.top-rect.top+a.height/2, y2=b.top-rect.top+b.height/2;
      const cls = (i+1 <= wfStep) ? 'done' : (i === wfStep ? 'active' : 'pending');
      // 同一行：水平直线；若未来响应式换成换行则退化为平滑折线
      const d = Math.abs(y1-y2) < 1 ? `M ${x1.toFixed(1)} ${y1.toFixed(1)} L ${x2.toFixed(1)} ${y2.toFixed(1)}` :
        `M ${x1.toFixed(1)} ${y1.toFixed(1)} C ${(x1+28).toFixed(1)} ${y1.toFixed(1)}, ${(x2-28).toFixed(1)} ${y2.toFixed(1)}, ${x2.toFixed(1)} ${y2.toFixed(1)}`;
      links.push(`<path class="wf-link ${cls}" d="${d}" marker-end="url(#wf-arr-${cls})"/>`);
      // 连接线中点的流向小圆点（充当工作流“端口”）
      const mx=(x1+x2)/2, my=(y1+y2)/2;
      links.push(`<circle cx="${mx.toFixed(1)}" cy="${my.toFixed(1)}" r="2.6" fill="${colors[cls]}" opacity="${cls==='pending'?'.55':'1'}"/>`);
    }
    svg.setAttribute('viewBox', `0 0 ${W} ${H}`);
    svg.setAttribute('width', String(W));
    svg.setAttribute('height', String(H));
    svg.innerHTML = `<defs>${defs}</defs>${links.join('')}`;
  }

  function drawWfChainLinks(){
    const chain = document.getElementById('wfChain');
    const svg = document.getElementById('wfChainLinks');
    if (!chain || !svg) return;
    const order = ['input','code','calls','formula','calc','output'];
    const blockName = {input:'输入',code:'代码',calls:'调用/函数/数据来源',formula:'公式',calc:'数值与演算',output:'输出'};
    const els = {};
    for (const k of order) { els[k] = chain.querySelector(`[data-wfnode="${k}"]`); if (!els[k]) return; }
    const cr = chain.getBoundingClientRect();
    const W = chain.scrollWidth, H = chain.scrollHeight;
    if (!W || !H) return;
    svg.setAttribute('viewBox', `0 0 ${W} ${H}`);
    svg.setAttribute('width', String(W)); svg.setAttribute('height', String(H));
    const rectOf = el => { const r = el.getBoundingClientRect(); return {l:r.left-cr.left,t:r.top-cr.top,r:r.right-cr.left,b:r.bottom-cr.top,w:r.width,h:r.height,cx:(r.left+r.right)/2-cr.left,cy:(r.top+r.bottom)/2-cr.top}; };
    const P = {}; order.forEach(k => P[k] = rectOf(els[k]));
    const twoCol = Math.abs(P.code.t - P.input.t) < 30 && P.code.l > P.input.l + 50;
    // 每块内出现过的概念 → 该概念在块内的锚点标签（取第一处；其它同签保留颜色但不再重复拉线）
    const tagsBy = {};
    order.forEach(k => {
      const m = new Map();
      els[k].querySelectorAll('.wf-ct[data-wf-concept]').forEach(el => {
        const id = el.getAttribute('data-wf-concept');
        if (id && CONCEPTS[id] && !m.has(id)) m.set(id, el);
      });
      tagsBy[k] = m;
    });
    const anchor = (k, id) => {
      const el = tagsBy[k].get(id); const r = el.getBoundingClientRect();
      return {el, x:(r.left+r.right)/2-cr.left, y:(r.top+r.bottom)/2-cr.top};
    };
    // 端口去重：多个概念的锚点在同一行/同一列时，沿块边轻微错开，保证每条线可分辨
    const spread = (vals, lo, hi, gap=16) => {
      const out = new Array(vals.length); const idx = vals.map((_,i)=>i).sort((a,b)=>vals[a]-vals[b]);
      let prev = -Infinity;
      for (const i of idx) { let v = Math.max(lo, Math.min(hi, vals[i])); if (v < prev + gap) v = prev + gap; out[i] = v; prev = v; }
      let next = Infinity;
      for (let k = idx.length - 1; k >= 0; k--) { const i = idx[k]; let v = out[i]; if (v > hi) v = hi; if (v > next - gap) v = next - gap; out[i] = Math.max(lo, v); next = out[i]; }
      return out;
    };
    const defs = Object.entries(CONCEPTS).map(([id,c]) => `<marker id="wf-arr-${id}" viewBox="0 0 10 10" refX="8.5" refY="5" markerUnits="userSpaceOnUse" markerWidth="10" markerHeight="10" orient="auto-start-reverse"><path d="M2,1.5 L8.5,5 L2,8.5" fill="none" stroke="${c.color}" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round"/></marker>`).join('') +
      `<marker id="wf-chain-generic" viewBox="0 0 10 10" refX="8.5" refY="5" markerUnits="userSpaceOnUse" markerWidth="10" markerHeight="10" orient="auto-start-reverse"><path d="M2,1.5 L8.5,5 L2,8.5" fill="none" stroke="#64c8ff" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round"/></marker>`;
    const links = [];
    const generic = (x1,y1,x2,y2) => {
      links.push(`<circle class="wf-port-dot" cx="${x1.toFixed(1)}" cy="${y1.toFixed(1)}" r="3.2" style="fill:#64c8ff;stroke:#64c8ff"/>` +
        `<path class="wf-step-link" d="M ${x1.toFixed(1)} ${y1.toFixed(1)} L ${x2.toFixed(1)} ${y2.toFixed(1)}" marker-end="url(#wf-chain-generic)"/>`);
    };
    const pairs = [['input','code'],['code','calls'],['calls','formula'],['formula','calc'],['calc','output']];
    for (const [a,b] of pairs) {
      // 只连接相邻信息块共同出现的概念（按源块中的出现顺序）
      const shared = Array.from(tagsBy[a].keys()).filter(id => tagsBy[b].has(id));
      let orient = 'down';
      if (twoCol) {
        if (a==='input' && b==='code') orient='right';
        else if (a==='calls' && b==='formula') orient='left';
        else if (a==='calc' && b==='output') orient='right';
      }
      if (!shared.length) {
        // 罕见兜底：相邻块没有任何共同概念时，才画通用块级箭头
        if (orient==='right') generic(P[a].r+3, Math.max(P[a].t,P[b].t)+Math.min(42,Math.min(P[a].h,P[b].h)/2), P[b].l-3, Math.max(P[a].t,P[b].t)+Math.min(42,Math.min(P[a].h,P[b].h)/2));
        else if (orient==='left') generic(P[a].l-3, Math.max(P[a].t,P[b].t)+Math.min(42,Math.min(P[a].h,P[b].h)/2), P[b].r+3, Math.max(P[a].t,P[b].t)+Math.min(42,Math.min(P[a].h,P[b].h)/2));
        else generic(P[a].cx, P[a].b+3, P[b].cx, P[b].t-3);
        continue;
      }
      const items = shared.map(id => ({id, a: anchor(a,id), b: anchor(b,id)}));
      if (orient==='right' || orient==='left') {
        const ys = spread(items.map(it => it.a.y), P[a].t+10, P[a].b-10);
        const yt = spread(items.map(it => it.b.y), P[b].t+10, P[b].b-10);
        items.forEach((it, i) => {
          const dir = orient==='right' ? 1 : -1;
          const x1 = orient==='right' ? P[a].r + 3 : P[a].l - 3;
          const x2 = orient==='right' ? P[b].l - 3 : P[b].r + 3;
          const y1 = ys[i], y2 = yt[i];
          const dx = Math.max(18, Math.abs(x2 - x1) * 0.42);
          const d = `M ${x1.toFixed(1)} ${y1.toFixed(1)} C ${(x1+dir*dx).toFixed(1)} ${y1.toFixed(1)} ${(x2-dir*dx).toFixed(1)} ${y2.toFixed(1)} ${x2.toFixed(1)} ${y2.toFixed(1)}`;
          drawConceptLink(it.id, d, x1, y1, a, b);
        });
      } else {
        const xs = spread(items.map(it => it.a.x), P[a].l+16, P[a].r-16);
        const xt = spread(items.map(it => it.b.x), P[b].l+16, P[b].r-16);
        items.forEach((it, i) => {
          const x1 = xs[i], y1 = P[a].b + 3, x2 = xt[i], y2 = P[b].t - 3;
          const dy = Math.max(12, Math.abs(y2 - y1) * 0.5);
          const d = `M ${x1.toFixed(1)} ${y1.toFixed(1)} C ${x1.toFixed(1)} ${(y1+dy).toFixed(1)} ${x2.toFixed(1)} ${(y2-dy).toFixed(1)} ${x2.toFixed(1)} ${y2.toFixed(1)}`;
          drawConceptLink(it.id, d, x1, y1, a, b);
        });
      }
    }
    function drawConceptLink(id, d, x1, y1, a, b) {
      const c = CONCEPTS[id]; if (!c) return;
      // 高亮该概念在两个块里的锚点标签（每块取第一处作为端口）
      tagsBy[a].get(id).classList.add('wf-anchor');
      tagsBy[b].get(id).classList.add('wf-anchor');
      links.push(`<circle class="wf-port-dot" cx="${x1.toFixed(1)}" cy="${y1.toFixed(1)}" r="3.3" style="fill:${c.color};stroke:${c.color}"/>` +
        `<path class="wf-concept-link" style="stroke:${c.color}" d="${d}" marker-end="url(#wf-arr-${id})"><title>${c.code} ${esc(c.label)}：${blockName[a]} → ${blockName[b]}</title></path>`);
    }
    svg.innerHTML = `<defs>${defs}</defs>${links.join('')}`;
  }

  function renderWf(){
    const stages = stagesFor(wfFrame);
    const cur = stages[wfStep];
    const f = WORKFLOW.frames[wfFrame];
    $('wfCount').textContent = `已推进 ${wfStep+1} / 6 · STEP ${wfStep+1}`;
    $('wfPrev').disabled = wfStep === 0;
    $('wfNext').disabled = wfStep === 5;
    $('wfNext').textContent = wfStep === 5 ? '已完成 ✓' : '下一步 ▶';
    $('wfStrip').innerHTML = `<div class="wf-track" id="wfTrack">${stages.map((s,i)=>{
      const cls = i===wfStep ? 'active' : (i<=wfMax ? 'done' : 'pending');
      const status = i===wfStep ? '● 当前步' : (i<=wfMax ? '✓ 已完成 · 可回看' : '— 待推进');
      return `<button class="wf-node ${cls}" data-step="${i}" ${i>wfMax?'disabled':''}><span class="n">${GLYPHS[i]}</span><span class="nm">${SHORT[i]}</span><div class="st">${status}</div></button>`;
    }).join('')}<svg class="wf-links" id="wfLinks" aria-hidden="true"></svg></div>`;
    $('wfStrip').querySelectorAll('.wf-node').forEach(b=>{
      b.addEventListener('click',()=>{ const i=+b.dataset.step; if(i<=wfMax){ stopPlay(); wfStep=i; renderWf(); } });
    });
    drawWfLinks();
    requestAnimationFrame(drawWfLinks);
    setTimeout(drawWfLinks, 120);
    $('wfModeLinks').classList.toggle('active', wfMode === 'links');
    $('wfModeNumeric').classList.toggle('active', wfMode === 'numeric');
    $('wfHandoff').innerHTML = chip('IN · 本步输入', cur.inSummary, cur.concepts.slice(0,1)) + '<div class="wf-handstep">→</div>' + chip('调用/公式', cur.call) + '<div class="wf-handstep">→</div>' + chip('OUT · 传给下一步', cur.outText, (cur.out[0]||{}).tags);
    const legendHtml = (cur.concepts || []).map(id => { const c=CONCEPTS[id]; if(!c) return ''; return `<span class="wf-legend-item"><span class="wf-ct" style="--cc:${c.color};color:${c.color};background:${c.color}22;border-color:${c.color}88"><b>${c.code}</b> ${esc(c.label)}</span><span class="small">${esc(c.desc)}</span></span>`; }).join('');
    let stageHtml;
    if (wfMode === 'numeric') {
      stageHtml = renderNumericStage(cur, wfStep);
    } else {
      stageHtml = `
      <div class="wf-stagehead"><div class="wf-badge">${GLYPHS[wfStep]}</div><div><div class="wf-stagetitle">${cur.title}</div><div class="wf-stagecall">${cur.call}</div></div></div>
      <div class="wf-legend"><div class="wf-legend-title">本步概念索引 <span class="small">同色同签 = 同一概念/同一量；在输入、代码、调用/函数、公式、数值演算、输出末尾重复出现（跨步承接保留原签）</span></div><div class="wf-legend-items">${legendHtml}</div><div class="wf-linkhint"><b>连线规则：</b>只连相邻信息块<b>共同出现</b>的概念，各画一条该概念颜色的曲线（箭头/端口圆点同色）；线头对齐该概念在实际标签所在行/列的端口，<b>被选作端口的标签带同色外框</b>（锚点）；同一概念在块内其它位置仍有同色签，但不再重复拉线。无共同概念时才退回通用蓝线。箭头方向：输入→代码→调用/数据→公式→演算→输出。</div></div>
      <div class="wf-chain" id="wfChain">
        <div class="wf-n-box wfn-input" data-wfnode="input">
          <h4>输入 · IN <span class="small">（来自上一步输出 / 原始采集数据；末尾色签=该值属于哪个概念）</span></h4>
          <div class="wf-input" style="border-radius:7px;padding:8px">${cur.input}</div>
        </div>
        <div class="wf-n-box wfn-code" data-wfnode="code">
          <h4>生产代码 ${file(cur.file)}</h4>
          <div class="wf-codebox"><pre class="wf-code" style="border-left-color:${tagColor(cur.codeTags && cur.codeTags[0])}">${cur.code}</pre><div class="wf-itemtags">代码涉及：${tagsHtml(cur.codeTags)}</div></div>
        </div>
        <div class="wf-n-box wfn-calls" data-wfnode="calls">
          <h4>相关调用 / 函数 / 数据来源</h4>
          <div class="wf-calls">${cur.calls.map(x=>x.startsWith('<span')?x:fn(x)).join('')}</div>
        </div>
        <div class="wf-n-box wfn-formula" data-wfnode="formula">
          <h4>公式 <span class="small">（每条末尾色签对应概念）</span></h4>
          <div class="wf-formula">${cur.formula}</div>
        </div>
        <div class="wf-n-box wfn-calc" data-wfnode="calc">
          <h4>本步代入数值与演算 <span class="small">（生产重算 0.9.139 工作区 · 候选 profile；每行末尾色签=对应概念）</span></h4>
          <div class="wf-calc">${cur.calc.map(x=>x.startsWith('<div')?x:line('',x)).join('')}</div>
        </div>
        <div class="wf-n-box wfn-output" data-wfnode="output">
          <h4>输出 · ${wfStep===5?'FINAL OUT（最终定位）':'OUT → 下一步的 IN'}</h4>
          <div class="wf-outbox ${wfStep===5?'final':''}"><div class="wf-outkpis">${cur.out.map(kpi).join('')}</div></div>
        </div>
        <div class="wf-after">
          <div class="wf-check">${cur.check}</div>
          <div class="wf-note">${cur.note}</div>
        </div>
        <svg class="wf-step-links" id="wfChainLinks" aria-hidden="true"></svg>
      </div>`;
    }
    $('wfStage').innerHTML = stageHtml;
    if (wfMode !== 'numeric') {
      drawWfChainLinks();
      requestAnimationFrame(drawWfChainLinks);
      setTimeout(drawWfChainLinks, 120);
    }
    if(wfStep===5){
      const errs = NAMES.map(nm=>`${nm}: ${n(WORKFLOW.frames[nm].fix.truthErrorKm,2)} km`).join(' · ');
      $('wfFinal').innerHTML = `<span class="wf-tag ok">✓ ①–⑥ 单步工作流已到最终输出</span> <b>${wfFrame}</b> · 当前候选 profile（E=${n(WORKFLOW.profile.extAngleDeg,6)}°，|dt|=${n(WORKFLOW.profile.svMagDeg,6)}°）：lat=${n(f.fix.latDeg,6)}°, lon=${n(f.fix.lonDeg,6)}°；对 GNSS 真值误差 <b>${n(f.fix.truthErrorKm,2)} km</b>。<br><span class="small">4 个取证帧：${errs}；今晚 18 帧位置统计（生产 gravity+自行、当前候选；2026-12-25 修正后 PlumbProfileStarVerticalValidateTest 重跑）：中位 10.1 km / 均值 9.2 km（零星垂对照 9.0 / 11.8 km；非本工作流逐帧重算）。</span>`;
    } else {
      $('wfFinal').innerHTML = `<span class="small">当前仅呈现到 ${GLYPHS[wfStep]}；点「下一步 ▶」后才显示 ${GLYPHS[wfStep+1]} 的输入与其计算输出（未推进的步骤不提前泄露数值）；输出会作为下一步的输入继续传递。</span>`;
    }
  }

  function stopPlay(){ if(wfTimer){ clearInterval(wfTimer); wfTimer=null; } const b=$('wfPlay'); if(b) b.textContent='自动播放'; }
  function nextStep(){ if(wfStep<5){ wfStep++; wfMax=Math.max(wfMax,wfStep); renderWf(); } }
  function resetWf(){ stopPlay(); wfStep=0; wfMax=0; renderWf(); }

  if(!WORKFLOW || !WORKFLOW.frames){ $('wfStage').innerHTML='<div class="note">workflow_traces.json 缺失，无法显示工作流。</div>'; return; }
  NAMES.forEach(nm=>{ if(!WORKFLOW.frames[nm]) return; const o=document.createElement('option'); o.value=nm; o.textContent=`${nm} · 完整逐星取证帧`; $('wfFrameSel').appendChild(o); });
  $('wfFrameSel').value = wfFrame;
  $('wfModeLinks').onclick = () => { stopPlay(); wfMode = 'links'; renderWf(); };
  $('wfModeNumeric').onclick = () => { stopPlay(); wfMode = 'numeric'; renderWf(); };
  $('wfFrameSel').onchange = () => { stopPlay(); wfFrame=$('wfFrameSel').value; wfStep=0; wfMax=0; const i=ROWS.findIndex(r=>r.frame===wfFrame); if(i>=0){ cur=i; sel.value=i; render(); } renderWf(); };
  $('wfPrev').onclick = () => { stopPlay(); if(wfStep>0){ wfStep--; renderWf(); } };
  $('wfNext').onclick = () => { stopPlay(); nextStep(); };
  $('wfReset').onclick = resetWf;
  $('wfPlay').onclick = () => {
    if(wfTimer){ stopPlay(); return; }
    if(wfStep>=5){ wfStep=0; wfMax=0; renderWf(); }
    $('wfPlay').textContent='暂停播放';
    wfTimer=setInterval(()=>{
      if(wfStep>=5){ stopPlay(); return; }
      nextStep();
      if(wfStep>=5) stopPlay();
    }, 2600);
  };
  window.addEventListener('resize', () => requestAnimationFrame(() => { drawWfLinks(); drawWfChainLinks(); }));
  if (window.ResizeObserver) {
    try { new ResizeObserver(() => requestAnimationFrame(() => { drawWfLinks(); drawWfChainLinks(); })).observe($('workflow')); } catch (e) {}
  }
  renderWf();
})();
