// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.starpos.android.CalibrationProfiles
import com.dsh.starpos.android.PlumbCalibrationStore
import com.dsh.starpos.android.StarVerticalTool
import com.dsh.starpos.field.StarVertical
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val PBg = Color(0xFF0A0E17)
private val PCard = Color(0xFF141D2C)
private val PAccent = Color(0xFF7FB2FF)
private val POk = Color(0xFF57D39B)
private val PWarn = Color(0xFFFFB020)
private val PBad = Color(0xFFFF6B6B)

@Composable
fun ProfilesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var profiles by remember { mutableStateOf(emptyList<CalibrationProfiles.Info>()) }
    var message by remember { mutableStateOf("") }
    var fitTarget by remember { mutableStateOf<CalibrationProfiles.Info?>(null) }
    var packages by remember { mutableStateOf(emptyList<File>()) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var force by remember { mutableStateOf(false) }
    var fitBusy by remember { mutableStateOf(false) }
    var fitText by remember { mutableStateOf("") }

    fun refresh() {
        profiles = runCatching { CalibrationProfiles.list(context) }.getOrDefault(emptyList())
    }
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { CalibrationProfiles.ensureInitialized(context) }; refresh() }
    LaunchedEffect(fitTarget?.id) {
        val t = fitTarget ?: return@LaunchedEffect
        packages = withContext(Dispatchers.IO) { runCatching { StarVerticalTool.starPackages(context, 12) }.getOrDefault(emptyList()) }
        selected = packages.map { it.name }.toSet()
        fitText = "目标 profile：${t.name} · 外参 ${t.extrinsic.angleDeg}° · 当前星垂 ${t.starVertical.magnitudeDeg}°\n" +
            "只用本次勾选的星光包，在当前 profile 的新外参下拟合；不会把外参或星垂自动切到 active。"
    }

    Column(Modifier.fillMaxSize().background(PBg).verticalScroll(rememberScrollState()).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("← 返回", color = PAccent) }
            Text("成对 Profile：外参 + 星垂", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
        Text("每个 profile 绑定自己的外参和星垂指纹；切换时同时切换两者。冻结开关打开后禁止改写该 profile。",
            color = Color(0xFF9AA5B8), fontSize = 11.sp, lineHeight = 15.sp)
        Spacer(Modifier.height(6.dp))
        val plumbCandidate = remember { runCatching { PlumbCalibrationStore.loadCandidate(context) }.getOrNull() }
        if (plumbCandidate != null) {
            OutlinedButton(onClick = {
                val id = CalibrationProfiles.createProfile(
                    context,
                    name = "垂线外参 %.3f°".format(plumbCandidate.angleDeg),
                    extrinsic = plumbCandidate,
                    starVertical = StarVertical(
                        doubleArrayOf(0.0, 0.0, 0.0),
                        note = "新外参配套星垂尚未拟合（暂置0）",
                        source = "profile-zero-pending-starvertical",
                    ),
                    note = "来源：已保存的垂线候选 · 待拟合配套星垂",
                )
                message = "已从候选创建 profile $id（星垂暂置0，未激活）"
                refresh()
            }) { Text("从已保存的垂线候选创建 profile（星垂暂置0）", color = PAccent, fontSize = 11.sp) }
            Spacer(Modifier.height(6.dp))
        }
        if (message.isNotEmpty()) {
            Text(message, color = PAccent, fontSize = 11.sp, modifier = Modifier.padding(bottom = 8.dp))
        }
        Button(onClick = { refresh(); message = "已刷新 profile 列表" },
            colors = ButtonDefaults.buttonColors(containerColor = PAccent, contentColor = Color(0xFF08101C))) { Text("刷新") }
        Spacer(Modifier.height(8.dp))
        if (profiles.isEmpty()) Text("还没有 profile", color = PWarn, fontSize = 12.sp)
        profiles.forEach { info ->
            Card(Modifier.fillMaxWidth().padding(vertical = 4.dp), colors = CardDefaults.cardColors(containerColor = PCard)) {
                Column(Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(info.name, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        if (info.active) Text("ACTIVE ", color = POk, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        if (info.frozen) Text("FROZEN", color = PWarn, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                    Text("id=${info.id} · 外参 %.3f°（%s）".format(info.extrinsic.angleDeg, info.extrinsic.source), color = Color(0xFFBFD0E8), fontSize = 11.sp)
                    Text("星垂 %.3f°（%s）".format(info.starVertical.magnitudeDeg, info.starVertical.source),
                        color = if (info.starVertical.source == "incompatible") PBad else Color(0xFFBFD0E8), fontSize = 11.sp)
                    if (info.starVertical.source == "incompatible") {
                        Text("旧星垂与新外参指纹不匹配，运行时会按零修正；请重新拟合星垂。", color = PBad, fontSize = 10.sp)
                    }
                    if (info.note.isNotBlank()) Text(info.note, color = Color(0xFF8F9DB2), fontSize = 10.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(
                            enabled = !info.active,
                            colors = ButtonDefaults.buttonColors(containerColor = POk, contentColor = Color(0xFF07170F)),
                            onClick = {
                                val ok = CalibrationProfiles.switchTo(context, info.id)
                                message = if (ok) "已切换：外参+星垂成对激活为 ${info.name}" else "切换失败：profile 无效或星垂指纹不匹配"
                                refresh()
                            },
                        ) { Text(if (info.active) "当前已激活" else "切换到此 profile") }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("冻结", color = Color(0xFFBFD0E8), fontSize = 11.sp)
                            Switch(checked = info.frozen, onCheckedChange = { checked ->
                                CalibrationProfiles.setFrozen(context, info.id, checked)
                                message = if (checked) "已冻结 ${info.name}：禁止写入/拟合覆盖" else "已解冻 ${info.name}"
                                refresh()
                            })
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(
                            enabled = !info.frozen && !fitBusy,
                            onClick = { fitTarget = info; fitText = ""; force = false },
                        ) { Text("新星垂拟合入口", color = PAccent, fontSize = 11.sp) }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Text("如何创建新 profile：\n1. 采集 → 标定 → ⑦ 打开垂线选线工具并保存候选外参；\n2. 在垂线结果卡片点「创建为成对 profile（星垂暂置0）」；\n3. 回到这里，对新 profile 点「新星垂拟合入口」，勾选星光包拟合并通过安全闸；\n4. 验证星垂后再点「切换到此 profile」，外参与星垂一起激活。",
            color = Color(0xFF7F8CA0), fontSize = 10.sp, lineHeight = 14.sp)
    }

    fitTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { if (!fitBusy) fitTarget = null },
            title = { Text("在 profile 下拟合星垂", color = Color.White, fontSize = 16.sp) },
            text = {
                Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState())) {
                    Text(fitText, color = if (fitText.contains("未写入")) PWarn else Color(0xFFBFD0E8), fontSize = 11.sp, lineHeight = 15.sp)
                    Spacer(Modifier.height(8.dp))
                    if (packages.isEmpty()) Text("没有可用星光包", color = PWarn, fontSize = 11.sp)
                    packages.forEach { f ->
                        Row(
                            Modifier.fillMaxWidth().clickable(enabled = !fitBusy) {
                                selected = if (f.name in selected) selected - f.name else selected + f.name
                            }.padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = f.name in selected, onCheckedChange = null, enabled = !fitBusy)
                            Text(f.name, color = Color(0xFFBFD0E8), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = force, onCheckedChange = { force = it }, enabled = !fitBusy)
                        Text("强制绕过安全闸（仍需星垂≤15°）", color = PWarn, fontSize = 11.sp)
                    }
                    Text("基线：该 profile 当前星垂（新 profile 即0）。评估仍比较星图天顶 RMS 与位置中位/均值/逐包退化。",
                        color = Color(0xFF8F9DB2), fontSize = 10.sp, lineHeight = 14.sp)
                }
            },
            confirmButton = {
                Button(enabled = !fitBusy && selected.isNotEmpty(), onClick = {
                    fitBusy = true
                    fitText = "正在拟合…（可能需几十秒）"
                    scope.launch {
                        val pkgs = packages.filter { it.name in selected }
                        val r = withContext(Dispatchers.IO) {
                            runCatching { CalibrationProfiles.fitStarVertical(context, target.id, pkgs, force) }.getOrNull()
                        }
                        fitText = r?.text ?: "拟合异常"
                        fitBusy = false
                        refresh()
                    }
                }) { Text(if (fitBusy) "拟合中…" else "拟合新星垂") }
            },
            dismissButton = {
                TextButton(enabled = !fitBusy, onClick = { fitTarget = null; refresh() }) { Text("关闭") }
            },
        )
    }
}
