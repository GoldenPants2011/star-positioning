// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.dsh.starpos.android.AccelBiasStore
import com.dsh.starpos.android.DiagLog
import com.dsh.starpos.android.ImuBiasCalibrator
import com.dsh.starpos.field.ArbitraryPoseBiasCalibration
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val BIAS_PLACE_SECONDS = 6
private const val BIAS_COLLECT_SECONDS = 12
private const val BIAS_MAX_POSES = 12

/**
 * IMU 加速度计零偏：任意姿态拟合（采集→标定进入；全屏弹窗）。
 *
 * 0.9.134 起：
 * - 独立全屏 Dialog；入口在采集→标定；FieldScreen 显示期间调用 pausePreview() 释放相机，关闭后恢复预览；
 * - 任意稳定姿态静置 12 s 采样，至少 6 个自动求解，建议 8–12（最多 12）；
 * - 与手机当前已存零偏/等效倾斜并列；仅手动点“保存并生效”才覆盖旧标定；
 * - 保存成功后按钮锁定为“已保存”（避免重复保存）；新增姿态或重新开始会解除锁定。
 */
/**
 * 全屏弹窗包装：入口在 采集 → 标定。FieldScreen 在其显示期间调用 controller.pausePreview()
 * 释放相机，因此弹窗覆盖期间相机不会亮/预览；关闭后 FieldScreen 再恢复预览。
 */
@Composable
fun BiasCalibrationDialog(onDismiss: () -> Unit) {
    var running by remember { mutableStateOf(false) }
    Dialog(
        onDismissRequest = { if (!running) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = AppBg) {
            BiasCalibrationScreen(onBack = onDismiss, onRunningChange = { running = it })
        }
    }
}

@Composable
fun BiasCalibrationScreen(onBack: () -> Unit, onRunningChange: (Boolean) -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val calibrator = remember { ImuBiasCalibrator(context) }
    val samples = remember { mutableStateListOf<DoubleArray>() }
    val stds = remember { mutableStateListOf<Double>() }
    var running by remember { mutableStateOf(false) }
    var phase by remember { mutableStateOf("idle") }
    var seconds by remember { mutableStateOf(0) }
    var msg by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<ArbitraryPoseBiasCalibration.Result?>(null) }
    var stored by remember { mutableStateOf(AccelBiasStore.load(context)) }
    var saved by remember { mutableStateOf(false) }
    val mg = 9.80665 / 1000.0

    BackHandler {
        if (!running) onBack()
    }
    LaunchedEffect(running) { onRunningChange(running) }
    DisposableEffect(Unit) {
        onDispose {
            calibrator.cancel()
            DiagLog.i("BiasCal", "screen closed samples=${samples.size} result=${if (result != null) "yes" else "no"} saved=$saved")
        }
    }
    LaunchedEffect(Unit) {
        val s = stored
        DiagLog.i(
            "BiasCal",
            if (s != null) "screen open stored bias mg=(%.2f, %.2f, %.2f) savedAt=%d".format(
                s.bias[0] / mg, s.bias[1] / mg, s.bias[2] / mg, s.savedAtUtcMs)
            else "screen open no stored bias",
        )
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().background(AppBg)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "← 返回",
                color = if (running) AppDim else AppAccent,
                fontSize = 13.sp,
                modifier = Modifier.clickable(enabled = !running) { onBack() }.padding(8.dp),
            )
            Spacer(Modifier.weight(1f))
            Text("IMU 零偏标定", color = AppText, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            Text("全屏 · 相机不启用", color = AppDim, fontSize = 10.sp)
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp)) {
            Text("任意姿态拟合", color = AppAccent, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            Text(
                "每次把手机放在任意稳定姿态（不必凑六面、不必水平；可斜靠、侧放或垫书/夹具），" +
                    "点采集后静置 $BIAS_COLLECT_SECONDS s。至少 6 个姿态，建议 8–12 个；" +
                    "尽量覆盖屏幕朝上/朝下、左右侧、不同倾斜方向。镜头/按键凸起只要不晃动即可。",
                color = AppDim, fontSize = 12.sp, lineHeight = 18.sp,
            )
            Spacer(Modifier.height(10.dp))
            stored?.let { s ->
                Text(
                    "当前已存零偏：%.1f, %.1f, %.1f mg（%s）· 等效倾斜 %.2f°".format(
                        s.bias[0] / mg, s.bias[1] / mg, s.bias[2] / mg,
                        SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(s.savedAtUtcMs)),
                        Math.toDegrees(kotlin.math.atan(kotlin.math.sqrt(s.bias.sumOf { it * it }) / 9.80665)),
                    ),
                    color = AppAccent, fontSize = 12.sp, lineHeight = 18.sp,
                )
            } ?: Text("当前没有已存标定（首次安装零值）", color = AppDim, fontSize = 12.sp)
            Spacer(Modifier.height(10.dp))

            Text(
                "已采姿态 ${samples.size}/$BIAS_MAX_POSES（至少 ${ArbitraryPoseBiasCalibration.MIN_POSES} 个后可求解；建议 8–12 个）",
                color = if (samples.size >= ArbitraryPoseBiasCalibration.MIN_POSES) AppOk else AppAccent,
                fontSize = 13.sp,
            )
            if (running) {
                Text(
                    if (phase == "place") "请摆好下一个任意姿态，${seconds}s 后自动开始采集（不用点屏幕）"
                    else "采集中… 剩余 ${seconds}s（保持静止，不要碰手机）",
                    color = AppWarn, fontSize = 13.sp, lineHeight = 18.sp,
                )
            }
            Spacer(Modifier.height(6.dp))
            Button(
                enabled = !running && samples.size < BIAS_MAX_POSES,
                onClick = {
                    msg = ""
                    running = true
                    DiagLog.i(
                        "BiasCal",
                        "collect start pose #${samples.size + 1} place=${BIAS_PLACE_SECONDS}s collect=${BIAS_COLLECT_SECONDS}s",
                    )
                    scope.launch {
                        try {
                            phase = "place"
                            seconds = BIAS_PLACE_SECONDS
                            repeat(BIAS_PLACE_SECONDS) {
                                delay(1000)
                                seconds--
                            }
                            calibrator.startPose()
                            phase = "collect"
                            seconds = BIAS_COLLECT_SECONDS
                            repeat(BIAS_COLLECT_SECONDS) {
                                delay(1000)
                                seconds--
                            }
                            val r = calibrator.endPose()
                            running = false
                            phase = "idle"
                            seconds = 0
                            if (r == null) {
                                msg = "采样太少，本姿态重来"
                                DiagLog.w("BiasCal", "pose #${samples.size + 1} rejected: too few samples")
                            } else if (!r.second.isFinite() || r.second > ArbitraryPoseBiasCalibration.POSE_STD_WARN_MPS2) {
                                msg = "本姿态抖动 %.3f m/s² 偏大，未记录；请放到更稳的表面/保持静止后重采".format(r.second)
                                DiagLog.w("BiasCal", "pose #${samples.size + 1} rejected: std=%.4f m/s²".format(r.second))
                            } else {
                                samples.add(r.first)
                                stds.add(r.second)
                                // 新增姿态后结果会变化，允许再次保存（即便之前保存过旧结果）。
                                saved = false
                                DiagLog.i(
                                    "BiasCal",
                                    "pose #${samples.size} accepted std=%.4f mean=(%.5f,%.5f,%.5f) m/s²".format(
                                        r.second, r.first[0], r.first[1], r.first[2]),
                                )
                                msg = "已记录姿态 #${samples.size}（抖动 %.3f m/s²；还需 %d 个达到 6 个，建议采到 8–12 个）".format(
                                    r.second, (ArbitraryPoseBiasCalibration.MIN_POSES - samples.size).coerceAtLeast(0),
                                )
                                if (samples.size >= ArbitraryPoseBiasCalibration.MIN_POSES) {
                                    val fit = ArbitraryPoseBiasCalibration.solve(samples.toList(), stds.toList())
                                    result = fit
                                    if (fit == null) {
                                        DiagLog.w("BiasCal", "fit failed n=${samples.size}")
                                    } else {
                                        DiagLog.i(
                                            "BiasCal",
                                            "fit n=${fit.poseCount} biasMg=(%.2f,%.2f,%.2f) magMg=%.2f tiltDeg=%.3f g=%.4f rms=%.4f maxRes=%.4f converged=%s warnings=%s".format(
                                                fit.bias[0] / mg, fit.bias[1] / mg, fit.bias[2] / mg,
                                                fit.biasMagMg, fit.tiltErrorDeg, fit.g, fit.rmsMps2, fit.maxResidualMps2,
                                                fit.converged, fit.warnings.joinToString("; ").ifEmpty { "none" },
                                            ),
                                        )
                                    }
                                }
                            }
                        } catch (e: CancellationException) {
                            calibrator.cancel()
                            running = false
                            DiagLog.i("BiasCal", "collect cancelled")
                            throw e
                        } catch (t: Throwable) {
                            calibrator.cancel()
                            running = false
                            phase = "idle"
                            msg = "采集中断：${t.message ?: t.javaClass.simpleName}"
                            DiagLog.e("BiasCal", "collect error: ${t.javaClass.simpleName}: ${t.message}")
                        }
                    }
                },
            ) {
                Text(
                    if (samples.isEmpty()) "采集第 1 个姿态（静置 $BIAS_COLLECT_SECONDS s）"
                    else if (samples.size < BIAS_MAX_POSES) "加采一个姿态（#${samples.size + 1}，静置 $BIAS_COLLECT_SECONDS s）"
                    else "已采满 $BIAS_MAX_POSES 个姿态",
                )
            }
            if (msg.isNotEmpty()) Text(msg, color = AppDim, fontSize = 12.sp, lineHeight = 17.sp)
            Spacer(Modifier.height(8.dp))

            if (samples.isNotEmpty()) {
                Text("已采姿态均值（设备系）", color = AppDim, fontSize = 11.sp)
                for (i in samples.indices) {
                    val a = samples[i]
                    val mag = kotlin.math.sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2]).coerceAtLeast(1e-9)
                    Text(
                        "#%d |a|=%.3f m/s² σ=%.3f 方向=(%+.2f,%+.2f,%+.2f)".format(
                            i + 1, mag, stds.getOrElse(i) { 0.0 }, a[0] / mag, a[1] / mag, a[2] / mag,
                        ),
                        fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = AppDim, lineHeight = 16.sp,
                    )
                }
                Spacer(Modifier.height(8.dp))
            }

            val r = result
            if (r == null) {
                if (samples.size >= ArbitraryPoseBiasCalibration.MIN_POSES) {
                    Text("拟合失败：姿态不足/数值奇异，请重新开始", color = AppWarn, fontSize = 12.sp)
                }
            } else {
                Text("任意姿态拟合结果（${r.poseCount} 个姿态）", color = AppOk, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "零偏 = (%.2f, %.2f, %.2f) mg".format(r.bias[0] / mg, r.bias[1] / mg, r.bias[2] / mg),
                    color = AppText, fontFamily = FontFamily.Monospace, fontSize = 15.sp,
                )
                Text("模长 %.2f mg · 等效倾斜 %.3f° · g=%.4f m/s²".format(r.biasMagMg, r.tiltErrorDeg, r.g),
                    color = AppAccent, fontSize = 13.sp)
                Text("径向残差 RMS %.4f m/s²（最大 %.4f m/s²）".format(r.rmsMps2, r.maxResidualMps2),
                    color = if (r.rmsMps2 <= ArbitraryPoseBiasCalibration.RESIDUAL_RMS_WARN_MPS2) AppOk else AppWarn,
                    fontSize = 13.sp)
                stored?.let { s ->
                    Text(
                        "较已存零偏 Δ = (%+.2f, %+.2f, %+.2f) mg；等效倾斜 %.3f° → %.3f°".format(
                            (r.bias[0] - s.bias[0]) / mg, (r.bias[1] - s.bias[1]) / mg, (r.bias[2] - s.bias[2]) / mg,
                            Math.toDegrees(kotlin.math.atan(kotlin.math.sqrt(s.bias.sumOf { it * it }) / 9.80665)),
                            r.tiltErrorDeg,
                        ),
                        color = AppAccent, fontSize = 12.sp, lineHeight = 17.sp,
                    )
                }
                if (!r.converged) Text("警告：数值未完全收敛，请增加不同朝向重试", color = AppWarn, fontSize = 12.sp)
                r.warnings.forEach { Text("警告：$it", color = AppWarn, fontSize = 12.sp, lineHeight = 17.sp) }
                Text(
                    "各姿态径向残差(m/s²)：" + r.residualsMps2.joinToString(" ") { "%+.3f".format(it) },
                    color = AppDim, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 16.sp,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "模型：a_i = b + g·u_i（只拟合零偏+重力模长，假设刻度/轴间≈单位阵；刻度/轴间由 AccelMap 处理）。" +
                        "不会自动覆盖旧标定；保存成功后按钮锁定为“已保存”，避免重复保存。",
                    color = AppDim, fontSize = 11.sp, lineHeight = 16.sp,
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        enabled = !saved && !running,
                        onClick = {
                            if (!saved) {
                                val okSave = AccelBiasStore.save(
                                    context, r.bias, r.g, r.rmsMps2,
                                    note = "任意姿态拟合（${r.poseCount}个姿态）",
                                )
                                if (okSave) {
                                    saved = true
                                    stored = AccelBiasStore.load(context)
                                    msg = "已保存并生效：零偏 (%.1f, %.1f, %.1f) mg".format(
                                        r.bias[0] / mg, r.bias[1] / mg, r.bias[2] / mg,
                                    )
                                    DiagLog.i("BiasCal", "save pressed saved new arbitrary-pose bias n=${r.poseCount}")
                                } else {
                                    msg = "保存失败，可重试"
                                    DiagLog.e("BiasCal", "save failed n=${r.poseCount}")
                                }
                            }
                        },
                    ) { Text(if (saved) "已保存" else "保存并生效") }
                    Spacer(Modifier.width(8.dp))
                    TextButton(
                        enabled = !running,
                        onClick = {
                            calibrator.cancel()
                            samples.clear(); stds.clear(); result = null; saved = false; msg = ""
                            stored = AccelBiasStore.load(context)
                            DiagLog.i("BiasCal", "reset session; samples cleared")
                        },
                    ) { Text("重新开始") }
                }
                if (saved) {
                    Text("已保存并生效；按钮已锁定，重新采样或新增姿态后才会再次允许保存。", color = AppOk, fontSize = 11.sp, lineHeight = 16.sp)
                }
            }
            Spacer(Modifier.height(28.dp))
        }
    }
}
