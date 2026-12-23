// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos.ui

import android.graphics.Bitmap
import android.view.View
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.starpos.android.DiagLog
import com.dsh.starpos.android.CalibrationProfiles
import com.dsh.starpos.android.PlumbCalibrationStore
import com.dsh.starpos.astro.CameraIntrinsics
import com.dsh.starpos.astro.V
import com.dsh.starpos.field.BundleReader
import com.dsh.starpos.field.ExtrinsicConfig
import com.dsh.starpos.field.FieldAnalyzer
import com.dsh.starpos.field.PlumbCalibrationSolver
import com.dsh.starpos.field.StarVertical
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.min

private val PlumbBg = Color(0xFF0A0E17)
private val PlumbCard = Color(0xFF141D2C)
private val PlumbAccent = Color(0xFF7FB2FF)
private val PlumbOk = Color(0xFF57D39B)
private val PlumbWarn = Color(0xFFFFB020)
private val PlumbBad = Color(0xFFFF6B6B)
private val Line1Color = Color(0xFF57D39B)
private val Line2Color = Color(0xFFFFB020)

private data class PlumbFrameUi(
    val index: Int,
    val bitmap: ImageBitmap,
    val lum: FloatArray,
    val width: Int,
    val height: Int,
    val intr: CameraIntrinsics,
    val rawUp: DoubleArray?,
)

private fun plumbPackages(context: android.content.Context): List<File> {
    val root = File(context.getExternalFilesDir(null) ?: context.filesDir, "sessions")
    return (root.listFiles { f -> f.isFile && f.name.endsWith(".zip") } ?: emptyArray())
        .sortedByDescending { it.lastModified() }
        .filter { f ->
            if (!f.name.startsWith("cal-")) return@filter false
            runCatching {
                BundleReader.open(f).use { r ->
                    (r.manifest.capture["non_star_calibration"] as? String) == "plumb" ||
                        (r.manifest.note ?: "").contains("PLUMB_CALIBRATION", true) ||
                        (r.manifest.capture["note"] as? String ?: "").contains("PLUMB", true)
                }
            }.getOrDefault(false)
        }
}

private fun loadPlumbFrame(file: File, index: Int): PlumbFrameUi {
    BundleReader.open(file).use { r ->
        val intrRaw = r.manifest.intrinsics ?: error("包内没有内参")
        val meta = r.frameMetas().firstOrNull { it.index == index } ?: r.frameMetas()[index]
        val lf = r.loadFrame(meta.index)
        val intr = intrRaw.toCameraIntrinsics(lf.width, lf.height)
        val orientation = r.manifest.camera?.sensorOrientation ?: 90
        val bias = r.manifest.accelBiasMg?.map { it * 9.80665e-3 }?.toDoubleArray()
            ?: doubleArrayOf(26.3e-3 * 9.80665, -20.0e-3 * 9.80665, 1.4e-3 * 9.80665)
        val g = FieldAnalyzer.gravityAt(
            r.readImu(), meta, orientation, extrinsic = null, accelBias = bias, accelMap = r.manifest.accelMap,
        )
        val rawUp = if (g.valid && g.samples >= 5) V.unit(g.upCam) else null
        val pixels = IntArray(lf.width * lf.height)
        for (i in pixels.indices) {
            val v = lf.luminance[i].coerceIn(0f, 1f).toDouble().let { Math.pow(it, 0.65) }
            val c = (v * 255).toInt().coerceIn(0, 255)
            pixels[i] = (0xFF shl 24) or (c shl 16) or (c shl 8) or c
        }
        val bmp = Bitmap.createBitmap(lf.width, lf.height, Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels, 0, lf.width, 0, 0, lf.width, lf.height)
        return PlumbFrameUi(meta.index, bmp.asImageBitmap(), lf.luminance, lf.width, lf.height, intr, rawUp)
    }
}

@Composable
fun PlumbCalibrationScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var packages by remember { mutableStateOf<List<File>>(emptyList()) }
    var pkg by remember { mutableStateOf<File?>(null) }
    var frameCount by remember { mutableStateOf(0) }
    var frameIndex by remember { mutableStateOf(0) }
    var loaded by remember { mutableStateOf<PlumbFrameUi?>(null) }
    var loading by remember { mutableStateOf(false) }
    var taps by remember { mutableStateOf<List<Pair<Double, Double>>>(emptyList()) }
    var results by remember { mutableStateOf<Map<Int, PlumbCalibrationSolver.FrameResult>>(emptyMap()) }
    var fitting by remember { mutableStateOf(false) }
    var solving by remember { mutableStateOf(false) }
    var solution by remember { mutableStateOf<PlumbCalibrationSolver.Solution?>(null) }
    var message by remember { mutableStateOf("") }
    var viewSize by remember { mutableStateOf(IntSize.Zero) }
    var showSaveDone by remember { mutableStateOf(false) }
    var showProfileCreated by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        packages = withContext(Dispatchers.IO) { plumbPackages(context) }
    }
    LaunchedEffect(pkg) {
        solution = null; results = emptyMap(); taps = emptyList(); message = ""; loaded = null
        val p = pkg ?: return@LaunchedEffect
        frameCount = withContext(Dispatchers.IO) { BundleReader.open(p).use { it.frameMetas().size } }
        frameIndex = 0
    }
    LaunchedEffect(pkg, frameIndex) {
        val p = pkg ?: return@LaunchedEffect
        loading = true; taps = emptyList()
        loaded = withContext(Dispatchers.IO) { runCatching { loadPlumbFrame(p, frameIndex) }.getOrNull() }
        loading = false
    }
    val currentResult = results[frameIndex]
    val goodCount = results.values.count { it.ok }
    val allDone = frameCount > 0 && goodCount >= 3 && results.values.count { !it.ok } == 0 && results.size == frameCount

    Column(Modifier.fillMaxSize().background(PlumbBg).verticalScroll(rememberScrollState()).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("← 返回", color = PlumbAccent) }
            Text("室内铅垂线外参 · 人工选线", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
        if (pkg == null) {
            Text("选择 PLUMB 标定包（每帧点两根线的端点，算法沿线搜索亮/暗线脊并求消失点）",
                color = Color(0xFF9AA5B8), fontSize = 12.sp)
            Spacer(Modifier.height(10.dp))
            if (packages.isEmpty()) {
                Card(colors = CardDefaults.cardColors(containerColor = PlumbCard)) {
                    Text("没有找到 PLUMB_CALIBRATION 标定包。请先在采集→标定→⑤双铅垂线外参拍 8 帧并打包。",
                        color = PlumbWarn, fontSize = 12.sp, modifier = Modifier.padding(14.dp))
                }
            }
            packages.forEach { f ->
                Card(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    colors = CardDefaults.cardColors(containerColor = PlumbCard),
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text(f.name, color = Color.White, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val n = runCatching { BundleReader.open(f).use { it.frameMetas().size } }.getOrDefault(0)
                        val note = runCatching { BundleReader.open(f).use { it.manifest.note } }.getOrNull() ?: ""
                        Text("$n 帧 · $note", color = Color(0xFF9AA5B8), fontSize = 11.sp)
                        Spacer(Modifier.height(6.dp))
                        Button(onClick = { pkg = f }, colors = ButtonDefaults.buttonColors(containerColor = PlumbAccent, contentColor = Color(0xFF08101C))) {
                            Text("用这个包选线")
                        }
                    }
                }
            }
            return@Column
        }
        val p = pkg!!
        Text(p.name, color = Color.White, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text("帧 ${frameIndex + 1} / $frameCount · 已确认有效帧 $goodCount · 每帧按顺序点：线1起点 → 线1终点 → 线2起点 → 线2终点",
            color = Color(0xFF9AA5B8), fontSize = 11.sp, lineHeight = 15.sp)
        if (loaded != null) {
            Text("IMU 原始天顶：${if (loaded!!.rawUp != null) "可用" else "不可用（请勿用此帧）"} · 原始帧 ${loaded!!.width}×${loaded!!.height}",
                color = if (loaded!!.rawUp != null) PlumbOk else PlumbBad, fontSize = 11.sp)
        }
        Spacer(Modifier.height(8.dp))
        Box(
            Modifier.fillMaxWidth().aspectRatio(4f / 3f).background(Color.Black)
                .onSizeChanged { viewSize = it }
                .pointerInput(loaded?.index, fitting) {
                    detectTapGestures { offset ->
                        val im = loaded ?: return@detectTapGestures
                        if (fitting || solving || taps.size >= 4) return@detectTapGestures
                        val s = min(viewSize.width / im.width.toFloat(), viewSize.height / im.height.toFloat())
                        val ox = (viewSize.width - im.width * s) / 2f
                        val oy = (viewSize.height - im.height * s) / 2f
                        val px = ((offset.x - ox) / s).toDouble().coerceIn(0.0, (im.width - 1).toDouble())
                        val py = ((offset.y - oy) / s).toDouble().coerceIn(0.0, (im.height - 1).toDouble())
                        val nt = taps + Pair(px, py)
                        taps = nt
                        if (nt.size == 4) {
                            fitting = true
                            scope.launch {
                                val res = withContext(Dispatchers.Default) {
                                    PlumbCalibrationSolver.fitFrame(
                                        im.index, im.lum, im.width, im.height, im.intr, im.rawUp,
                                        PlumbCalibrationSolver.TapPair(
                                            PlumbCalibrationSolver.Tap(nt[0].first, nt[0].second),
                                            PlumbCalibrationSolver.Tap(nt[1].first, nt[1].second),
                                        ),
                                        PlumbCalibrationSolver.TapPair(
                                            PlumbCalibrationSolver.Tap(nt[2].first, nt[2].second),
                                            PlumbCalibrationSolver.Tap(nt[3].first, nt[3].second),
                                        ),
                                    )
                                }
                                results = results + (im.index to res)
                                message = if (res.ok) "帧 ${im.index + 1} 选线成功" else "帧 ${im.index + 1}：${res.note}"
                                fitting = false
                                solution = null
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            val im = loaded
            if (im != null) {
                Image(bitmap = im.bitmap, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                Canvas(Modifier.matchParentSize()) {
                    val s = min(size.width / im.width.toFloat(), size.height / im.height.toFloat())
                    val ox = (size.width - im.width * s) / 2f
                    val oy = (size.height - im.height * s) / 2f
                    fun toOffset(x: Double, y: Double) = Offset(ox + x.toFloat() * s, oy + y.toFloat() * s)
                    if (taps.size >= 2) drawLine(Line1Color, toOffset(taps[0].first, taps[0].second), toOffset(taps[1].first, taps[1].second), strokeWidth = 3f)
                    if (taps.size >= 4) drawLine(Line2Color, toOffset(taps[2].first, taps[2].second), toOffset(taps[3].first, taps[3].second), strokeWidth = 3f)
                    taps.forEachIndexed { i, t ->
                        val c = if (i < 2) Line1Color else Line2Color
                        drawCircle(c, radius = 9f, center = toOffset(t.first, t.second), style = Stroke(3f))
                        drawCircle(c, radius = 3f, center = toOffset(t.first, t.second))
                    }
                }
            }
            if (loading || fitting) {
                Text(if (loading) "正在加载帧…" else "正在沿线搜索亮点/暗线并拟合…", color = Color.White, fontSize = 13.sp,
                    modifier = Modifier.background(Color(0xCC000000)).padding(10.dp))
            }
        }
        Text(
            when {
                taps.size < 2 -> "已点 ${taps.size}/4：请点第 1 根线（绿）的起点/终点"
                taps.size < 4 -> "已点 ${taps.size}/4：请继续点第 2 根线（橙）的起点/终点"
                currentResult == null -> "正在拟合两根线…"
                currentResult.ok -> "线1 RMS %.2fpx · 线2 RMS %.2fpx · 线解天顶与 IMU 原始差 %.2f°".format(
                    currentResult.line1?.rmsPx ?: 0.0, currentResult.line2?.rmsPx ?: 0.0, currentResult.imuDiffDeg)
                else -> currentResult.note
            },
            color = if (currentResult != null && !currentResult.ok) PlumbBad else Color(0xFFBFD0E8), fontSize = 11.sp, lineHeight = 15.sp,
        )
        if (message.isNotEmpty()) Text(message, color = Color(0xFF9AA5B8), fontSize = 11.sp)
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(enabled = !fitting && !solving, onClick = {
                results = results - frameIndex
                taps = emptyList(); solution = null; message = ""
            }) { Text("重选本帧") }
            OutlinedButton(enabled = frameIndex > 0 && !fitting && !solving, onClick = { frameIndex-- }) { Text("上一帧") }
            OutlinedButton(enabled = frameIndex + 1 < frameCount && !fitting && !solving, onClick = { frameIndex++ }) { Text("下一帧") }
            TextButton(enabled = !fitting && !solving, onClick = { taps = emptyList(); message = "" }) { Text("清空点击") }
        }
        Spacer(Modifier.height(6.dp))
        Button(
            enabled = !fitting && !solving && goodCount >= 3,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = PlumbAccent, contentColor = Color(0xFF08101C)),
            onClick = {
                solving = true; message = "正在用有效帧拟合外参…"; showSaveDone = false; showProfileCreated = false
                scope.launch {
                    val res = withContext(Dispatchers.Default) {
                        PlumbCalibrationSolver.solve(results.values.sortedBy { it.index }, "室内双铅垂线（人工选线，${p.name.removeSuffix(".zip")}）")
                    }
                    solution = res
                    solving = false
                    message = if (res == null) "有效帧不足 3，无法拟合外参" else if (res.safe) "拟合完成，通过安全闸" else "拟合结果未通过安全闸：${res.reasons.joinToString("；")}"
                }
            },
        ) { Text(if (solving) "拟合中…" else "用已确认有效帧解算外参（$goodCount 帧）") }

        solution?.let { sol ->
            Card(Modifier.fillMaxWidth().padding(top = 10.dp), colors = CardDefaults.cardColors(containerColor = PlumbCard)) {
                Column(Modifier.padding(12.dp)) {
                    Text("候选外参（不会自动写入当前配置）", color = PlumbAccent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(4.dp))
                    Text("修正 %.3f°  rx=%.3f°  ry=%.3f°  rz=%.3f°".format(
                        sol.config.angleDeg, Math.toDegrees(sol.config.rx), Math.toDegrees(sol.config.ry), Math.toDegrees(sol.config.rz)),
                        color = Color.White, fontSize = 13.sp)
                    Text("有效帧 %d / %d · 外参残差 RMS %.3f° · 最大 %.3f° · 安全闸：%s".format(
                        sol.framesUsed, sol.framesTotal, sol.rmsDeg, sol.maxDeg, if (sol.safe) "通过" else sol.reasons.joinToString("；")),
                        color = if (sol.safe) PlumbOk else PlumbWarn, fontSize = 11.sp, lineHeight = 15.sp)
                    val cur = runCatching { ExtrinsicConfig.load(context) }.getOrNull()
                    if (cur != null) Text("当前 active 外参：%.3f°（%s）——未切换".format(cur.angleDeg, cur.source), color = Color(0xFF9AA5B8), fontSize = 10.sp)
                    Text("提示：星垂文件带外参指纹，切换外参后旧星垂会失效；应作为成对配置切换或重拟星垂。", color = PlumbWarn, fontSize = 10.sp, lineHeight = 14.sp)
                    Spacer(Modifier.height(6.dp))
                    Button(
                        enabled = sol.safe && !showSaveDone,
                        colors = ButtonDefaults.buttonColors(containerColor = PlumbOk, contentColor = Color(0xFF07170F)),
                        onClick = {
                            val saved = PlumbCalibrationStore.saveCandidate(context, sol.config)
                            if (saved != null) {
                                showSaveDone = true
                                message = "候选外参已保存到 ${saved.name}（当前外参未改变，未推送）"
                                DiagLog.i("Plumb", "saved candidate angle=%.3f rms=%.3f".format(sol.config.angleDeg, sol.rmsDeg))
                            } else message = "候选保存失败"
                        },
                    ) { Text(if (showSaveDone) "已保存候选" else "保存为候选外参（独立备注）") }
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(
                        enabled = sol.safe && !showProfileCreated,
                        onClick = {
                            val newId = CalibrationProfiles.createProfile(
                                context,
                                name = "垂线外参 %.3f°".format(sol.config.angleDeg),
                                extrinsic = sol.config,
                                starVertical = StarVertical(
                                    doubleArrayOf(0.0, 0.0, 0.0),
                                    note = "新外参配套星垂尚未拟合（暂置0）",
                                    source = "profile-zero-pending-starvertical",
                                ),
                                note = "来源：${p.name.removeSuffix(".zip")} · 有效${sol.framesUsed}帧 · RMS %.3f° · 待拟合配套星垂".format(sol.rmsDeg),
                            )
                            showProfileCreated = true
                            message = "已创建成对 profile $newId（星垂暂置0，未激活）；请到采集→标定→⑧为该 profile 拟合新星垂"
                        },
                    ) { Text(if (showProfileCreated) "已创建 profile（星垂待拟合）" else "创建为成对 profile（星垂暂置0）") }
                }
            }
        }
        Spacer(Modifier.height(20.dp))
        Text("流程：每帧点击两根线 → 沿点击线段搜索 ±10–45px 内的亮/暗线脊并做总体最小二乘 → 两线求交得相机系铅垂方向 → 与同帧 IMU 原始重力做 Wahba → 候选外参。\n" +
            "当前只保存 files/extrinsic-plumb-candidate.json 并把副本写外部私有目录；不覆盖 active extrinsic / star-vertical。",
            color = Color(0xFF7F8CA0), fontSize = 10.sp, lineHeight = 14.sp)
    }
}
