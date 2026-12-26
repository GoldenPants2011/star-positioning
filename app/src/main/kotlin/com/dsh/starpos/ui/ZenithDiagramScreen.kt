// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.dsh.starpos.android.CalibrationProfiles
import com.dsh.starpos.android.CatalogHolder
import com.dsh.starpos.android.DeviceParams
import com.dsh.starpos.core.BoundedLruCache
import com.dsh.starpos.field.ExtrinsicConfig
import com.dsh.starpos.field.ZenithErrorModel
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val ZENITH_DATA_CACHE_MAX = 4
private const val ZENITH_MAX_SELECTED = 12

/**
 * 天顶误差示意（0.9.135 星空底图版；0.9.136 全屏/旋转适配）：
 *  - 普通页：选择数据包、选帧、查看较小标准图、导出；
 *  - 点图或右上「⛶ 全屏」进入沉浸全屏（隐藏系统栏/页面控件），全屏版式让星野尽量占满屏幕；
 *  - 系统允许自动旋转（ACCELEROMETER_ROTATION=1）：全屏时请求 UNSPECIFIED，随手机方向重排为
 *    FULL_PORTRAIT(1080×2400) 或 FULL_LANDSCAPE(2400×1080)，画面内所有文字跟随横竖屏方向；
 *  - 系统锁定旋转：保持竖屏窗口，全屏内显示「旋转画面 90°」按钮；点按后把整个横版全屏视图
 *    （星野图+所有文字+悬浮控件）作为一层旋转90°，物理横持手机即可正向阅读；再点为恢复竖屏。
 *  - 仅缓存最近3张 Bitmap（LRU，键含版式）和最近4个包的分析结果。
 *  - GNSS 不可用不伪造真值/绝对误差；放大窗用相对估计天顶均值的离散并标“非真误差”。
 */
@Composable
fun ZenithDiagramScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val configuration = LocalConfiguration.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var viewer by rememberSaveable { mutableStateOf(false) }
    // 系统锁定方向时的手动旋转：0/1/2/3 = 画面已顺时针转 0°/90°/180°/270°，可连续循环。
    var rotationSteps by rememberSaveable { mutableStateOf(0) }
    var autoRotate by remember { mutableStateOf(readSystemAutoRotate(context)) }

    BackHandler {
        if (viewer) { rotationSteps = 0; viewer = false } else onBack()
    }

    val root = remember { File(context.getExternalFilesDir(null) ?: context.filesDir, "sessions") }
    var allFiles by remember { mutableStateOf(listZipFiles(root)) }
    var selectedIds by remember { mutableStateOf<List<String>>(emptyList()) }
    var initialized by remember { mutableStateOf(false) }
    var showPicker by remember { mutableStateOf(false) }
    var currentIdx by remember { mutableStateOf(0) }
    var dataPage by remember { mutableStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var currentData by remember { mutableStateOf<ZenithErrorModel.PackageDiagram?>(null) }
    var errorMsg by remember { mutableStateOf("") }
    var pendingPng by remember { mutableStateOf<Bitmap?>(null) }
    var pendingCsv by remember { mutableStateOf<String?>(null) }
    val bitmapCache = remember { BoundedLruCache<String, Bitmap>(ZenithDiagramRenderer.BITMAP_CACHE_MAX) }
    val dataCache = remember { BoundedLruCache<String, ZenithErrorModel.PackageDiagram>(ZENITH_DATA_CACHE_MAX) }
    DisposableEffect(Unit) {
        onDispose {
            bitmapCache.clear()
            dataCache.clear()
        }
    }

    // 系统自动旋转开关的实时状态：回到本页/设置变化时刷新（不用轮询）
    DisposableEffect(lifecycleOwner, context) {
        val resolver = context.contentResolver
        val contentObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { autoRotate = readSystemAutoRotate(context) }
        }
        runCatching {
            resolver.registerContentObserver(Settings.System.getUriFor(Settings.System.ACCELEROMETER_ROTATION), false, contentObserver)
        }
        val lifeObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) autoRotate = readSystemAutoRotate(context)
        }
        lifecycleOwner.lifecycle.addObserver(lifeObserver)
        onDispose {
            runCatching { resolver.unregisterContentObserver(contentObserver) }
            lifecycleOwner.lifecycle.removeObserver(lifeObserver)
        }
    }
    LaunchedEffect(autoRotate) { if (autoRotate) rotationSteps = 0 }

    // 只有沉浸全屏才改变 Activity 方向：自动旋转开→UNSPECIFIED（尊重系统设置）；锁→强制竖屏窗口
    DisposableEffect(viewer, autoRotate, activity) {
        if (viewer) {
            runCatching {
                activity?.requestedOrientation =
                    if (autoRotate) ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
        }
        onDispose {
            if (viewer) runCatching { activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
        }
    }
    // 全屏隐藏状态栏/导航栏，退出恢复
    DisposableEffect(viewer, activity) {
        val controller = activity?.let { WindowInsetsControllerCompat(it.window, it.window.decorView) }
        if (viewer) {
            controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller?.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller?.show(WindowInsetsCompat.Type.systemBars())
        }
        onDispose { controller?.show(WindowInsetsCompat.Type.systemBars()) }
    }

    val windowLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val viewerLayout = if (autoRotate) {
        if (windowLandscape) ZenithLayout.FULL_LANDSCAPE else ZenithLayout.FULL_PORTRAIT
    } else {
        // 奇数次旋转：横版自然层（转90/270°后填入竖屏窗口）；偶数次：竖版自然层（0/180°）。
        if (rotationSteps % 2 == 1) ZenithLayout.FULL_LANDSCAPE else ZenithLayout.FULL_PORTRAIT
    }
    val layout = if (viewer) viewerLayout else ZenithLayout.STANDARD

    val catalog = remember { runCatching { CatalogHolder.catalog(context) }.getOrNull() }
    val activeProfile = remember { runCatching { CalibrationProfiles.list(context).firstOrNull { it.active } }.getOrNull() }
    val ext = remember { activeProfile?.extrinsic ?: ExtrinsicConfig.load(File(context.filesDir, ExtrinsicConfig.FILE)) }
    val sv = remember { activeProfile?.starVertical ?: DeviceParams.starVertical(context) }

    // 导出 PNG（当前显示的示意图：普通页=标准图，全屏=当前全屏版式；横置手动旋转时导出未旋转的自然横版）
    val pngLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        val bmp = pendingPng
        pendingPng = null
        if (uri != null && bmp != null) {
            val ok = runCatching {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                } ?: error("无法打开输出流")
            }.isSuccess
            Toast.makeText(context, if (ok) "PNG 已导出" else "PNG 导出失败", Toast.LENGTH_SHORT).show()
        }
    }
    // 导出 CSV（当前包全部可用帧）
    val csvLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val csv = pendingCsv
        pendingCsv = null
        if (uri != null && csv != null) {
            val ok = runCatching {
                context.contentResolver.openOutputStream(uri)?.use { it.write(csv.toByteArray(Charsets.UTF_8)) }
                    ?: error("无法打开输出流")
            }.isSuccess
            Toast.makeText(context, if (ok) "CSV 已导出" else "CSV 导出失败", Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(allFiles) {
        if (!initialized) {
            initialized = true
            if (allFiles.isNotEmpty()) {
                val first = allFiles.firstOrNull { it.name.startsWith("star-") } ?: allFiles.first()
                selectedIds = listOf(first.name)
                currentIdx = 0
            }
        }
    }
    val selectedFiles = remember(selectedIds, allFiles) { selectedIds.mapNotNull { id -> allFiles.firstOrNull { it.name == id } } }
    val currentFile = selectedFiles.getOrNull(currentIdx.coerceIn(0, maxOf(0, selectedFiles.size - 1)))

    // 分析当前包（必要时）并渲染当前帧/版式；只保留有限数量的 Bitmap/分析结果。
    LaunchedEffect(currentFile?.absolutePath, dataPage, catalog, layout) {
        val f = currentFile
        if (f == null) {
            bitmap = null; currentData = null; loading = false; errorMsg = ""
            return@LaunchedEffect
        }
        bitmap = null
        loading = true
        errorMsg = ""
        try {
            val cat = catalog ?: error("星表加载失败")
            var d = dataCache.get(f.name)
            if (d == null) {
                d = withContext(Dispatchers.IO) { ZenithErrorModel.analyze(f, cat, ext, sv) }
                dataCache.put(f.name, d)
            }
            currentData = d
            val pages = d.pageCount()
            if (dataPage !in 0 until pages) {
                dataPage = (pages - 1).coerceAtLeast(0)
                return@LaunchedEffect
            }
            val key = "${f.name}|$dataPage|${layout.key}"
            var b = bitmapCache.get(key)
            if (b == null) {
                b = withContext(Dispatchers.Default) { ZenithDiagramRenderer.render(d, dataPage, layout) }
                bitmapCache.put(key, b)
            }
            bitmap = b
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            errorMsg = "分析/渲染失败：${t.message ?: t.javaClass.simpleName}"
            bitmap = null
        } finally {
            loading = false
        }
    }

    val pg = currentData
    val pages = pg?.pageCount() ?: 1
    val safePage = dataPage.coerceIn(0, maxOf(0, pages - 1))
    val frame = pg?.frameAt(safePage)
    val baseName = (currentFile?.name ?: "zenith").removeSuffix(".zip").replace(Regex("[^A-Za-z0-9._-]"), "_")
    val pageLabel = "帧 ${safePage + 1}/$pages · #${frame?.frameIndex ?: "—"}"
    val canPrev = safePage > 0 && !loading
    val canNext = safePage < pages - 1 && !loading
    val exportPng: () -> Unit = {
        val b = bitmap
        if (b != null && !loading) {
            pendingPng = b
            val suffix = if (viewer) "-${layout.key}" else ""
            pngLauncher.launch("zenith-$baseName-f${frame?.frameIndex ?: safePage}$suffix.png")
        }
    }
    val exportCsv: () -> Unit = {
        val d = pg
        if (d != null && !loading) {
            pendingCsv = ZenithErrorModel.csv(d)
            csvLauncher.launch("zenith-$baseName.csv")
        }
    }

    if (viewer) {
        val compactPageLabel = "${safePage + 1}/$pages·#${frame?.frameIndex ?: "—"}"
        val viewerArgs: @Composable (Modifier) -> Unit = { mod ->
            ZenithFullscreenViewer(
                modifier = mod,
                bitmap = bitmap,
                loading = loading,
                errorMsg = errorMsg,
                autoRotate = autoRotate,
                rotationSteps = rotationSteps,
                landscapeRail = layout == ZenithLayout.FULL_LANDSCAPE,
                pageLabel = pageLabel,
                compactPageLabel = compactPageLabel,
                canPrev = canPrev,
                canNext = canNext,
                canExportCsv = pg != null && !loading,
                onPrev = { dataPage = (safePage - 1).coerceAtLeast(0) },
                onNext = { dataPage = (safePage + 1).coerceAtMost(pages - 1) },
                onExit = { rotationSteps = 0; viewer = false },
                onRotate = { rotationSteps = (rotationSteps + 1) % 4 },
                onExportPng = exportPng,
                onExportCsv = exportCsv,
            )
        }
        if (!autoRotate && rotationSteps != 0) {
            // 系统锁定方向：窗口仍竖屏，但把整个自然全屏层（图+文字+按钮）连续旋转 90/180/270°。
            // 奇数次=自然横版层(高×宽)填入竖屏；偶数次(180°)=自然竖版层(宽×高)倒置。
            val wDp = configuration.screenWidthDp
            val hDp = configuration.screenHeightDp
            val naturalW = if (rotationSteps % 2 == 1) hDp else wDp
            val naturalH = if (rotationSteps % 2 == 1) wDp else hDp
            Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                Box(
                    Modifier.requiredSize(width = naturalW.dp, height = naturalH.dp)
                        .graphicsLayer { rotationZ = rotationSteps * 90f },
                ) { viewerArgs(Modifier.fillMaxSize()) }
            }
        } else {
            viewerArgs(Modifier.fillMaxSize())
        }
        return
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().background(AppBg)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("← 返回", color = AppAccent, fontSize = 13.sp, modifier = Modifier.clickable { onBack() }.padding(8.dp))
            Spacer(Modifier.weight(1f))
            Text("天顶误差示意", color = AppText, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            Text(
                "全屏",
                color = if (bitmap != null) AppAccent else AppDim,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clickable(enabled = bitmap != null) { rotationSteps = 0; viewer = true }.padding(8.dp),
            )
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(onClick = { showPicker = true }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp)) {
                    Text("选择数据包（${selectedIds.size}）", fontSize = 11.sp)
                }
                TextButton(
                    enabled = currentIdx > 0,
                    onClick = { currentIdx = (currentIdx - 1).coerceAtLeast(0); dataPage = 0 },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                ) { Text("‹ 上一包", fontSize = 11.sp) }
                Text("包 ${if (selectedIds.isEmpty()) 0 else currentIdx + 1}/${selectedIds.size}", color = AppDim, fontSize = 11.sp)
                TextButton(
                    enabled = currentIdx < selectedFiles.size - 1,
                    onClick = { currentIdx = (currentIdx + 1).coerceAtMost(selectedFiles.size - 1); dataPage = 0 },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                ) { Text("下一包 ›", fontSize = 11.sp) }
            }

            when {
                selectedIds.isEmpty() -> {
                    Text("还没有选择数据包。点“选择数据包”勾选星光采集包（可多选）。", color = AppDim, fontSize = 12.sp, lineHeight = 18.sp, modifier = Modifier.padding(vertical = 16.dp))
                }
                loading && bitmap == null -> {
                    Row(Modifier.fillMaxWidth().padding(vertical = 24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                        CircularProgressIndicator(Modifier.width(22.dp).height(22.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text("正在分析当前包并生成示意图…", color = AppDim, fontSize = 12.sp)
                    }
                }
            }
            if (errorMsg.isNotEmpty()) {
                Text(errorMsg, color = AppBad, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(vertical = 6.dp))
            }
            val bmp = bitmap
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "天顶误差示意图；点按进入全屏",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth()
                        .aspectRatio(bmp.width.toFloat() / bmp.height.toFloat())
                        .clickable { rotationSteps = 0; viewer = true },
                )
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(
                        enabled = safePage > 0 && !loading,
                        onClick = { dataPage = (safePage - 1).coerceAtLeast(0) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
                    ) { Text("‹ 上一帧", fontSize = 11.sp) }
                    Text("示意图 ${safePage + 1}/$pages · 帧 #${frame?.frameIndex ?: "—"}", color = AppDim, fontSize = 11.sp)
                    Button(
                        enabled = safePage < pages - 1 && !loading,
                        onClick = { dataPage = (safePage + 1).coerceAtMost(pages - 1) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) { Text("下一帧 ›", fontSize = 11.sp) }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        enabled = bitmap != null && !loading,
                        onClick = { rotationSteps = 0; viewer = true },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) { Text("全屏查看（大星野）", fontSize = 11.sp) }
                    TextButton(
                        enabled = !loading,
                        onClick = exportPng,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) { Text("导出 PNG", fontSize = 11.sp) }
                    TextButton(
                        enabled = !loading && pg != null,
                        onClick = exportCsv,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) { Text("导出 CSV", fontSize = 11.sp) }
                }
                Text(
                    "读图：每张图以该帧真实星空亮度图为底，青色/绿色网格是把当帧 TOD 赤经/赤纬按星图姿态投到像面；橙色十字=估计天顶（星光姿态 + IMU/外参/星垂），青色十字=GNSS 真天顶（可用时），紫色菱形=星对矢量天顶（星对夹角候选共识+Wahba 姿态×GNSS真顶；仅GNSS真值可用时显示），黄圈编号对应最亮5颗匹配星。画面右下是“天顶误差矢量（放大）”：GNSS 可用时原点=真天顶、箭头=估计−真，并有紫色星对矢量天顶菱形与星对−真差；没有 GNSS 真值时只画估计天顶，小窗改为相对估计均值的离散并明确标注“非真误差”。\n全屏：点图或右上「全屏」进入沉浸全屏。自动旋转开启时随手机方向自动重排竖/横版，图内文字正向跟随；系统锁定旋转时显示「旋转画面 90°/继续旋转 90°」按钮，每次点按整张图连同文字、放大窗和按钮一起顺时针再转 90°，可连续 0→90→180→270→0 循环，不再只切换一次。横版全屏把星野放大到1280×960（占左侧全高），右侧真值/姿态信息用更小字号/更窄缩进排列，控制按钮移入最右竖栏，不遮星图；竖版仍为大星野+下方数据。\n右侧是简化逐帧数据；多帧/多包用上/下一帧翻页，PNG 导出当前自然版式/帧（全屏时导出大图，旋转状态导出未旋转的自然版式），CSV 导出当前包全部可用帧（含 E/N、RA/Dec、星对支持数/星对−真差）。网格边缘已按像面曲率自适应细分平滑显示。",
                    color = AppDim, fontSize = 11.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 4.dp, bottom = 20.dp),
                )
            } else if (selectedIds.isNotEmpty() && !loading && errorMsg.isEmpty()) {
                Text("正在准备…", color = AppDim, fontSize = 12.sp, modifier = Modifier.padding(vertical = 12.dp))
            }
        }
    }

    if (showPicker) {
        var picked by remember { mutableStateOf(selectedIds.toSet()) }
        AlertDialog(
            onDismissRequest = { showPicker = false },
            title = { Text("选择采集包（已选 ${picked.size}，最多 $ZENITH_MAX_SELECTED 个）", fontSize = 16.sp) },
            text = {
                Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                    Text("可多选；星光包才能画天顶，其他类型会显示“无可用星光帧”。分析使用当前 active 外参/星垂/星表，不改标定。", color = AppDim, fontSize = 11.sp, lineHeight = 16.sp)
                    Spacer(Modifier.height(4.dp))
                    if (allFiles.isEmpty()) Text("还没有采集包（先到采集页拍照）。", color = AppDim, fontSize = 12.sp, modifier = Modifier.padding(vertical = 12.dp))
                    allFiles.forEach { f ->
                        val checked = f.name in picked
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                picked = when {
                                    checked -> picked - f.name
                                    picked.size < ZENITH_MAX_SELECTED -> picked + f.name
                                    else -> picked
                                }
                            }.padding(vertical = 1.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = checked, onCheckedChange = { on ->
                                picked = when {
                                    on && f.name !in picked && picked.size < ZENITH_MAX_SELECTED -> picked + f.name
                                    !on -> picked - f.name
                                    else -> picked
                                }
                            })
                            Text(shortZenithName(f.name), color = AppText, fontSize = 11.sp, maxLines = 2, lineHeight = 15.sp)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    selectedIds = allFiles.map { it.name }.filter { it in picked }
                    currentIdx = 0
                    dataPage = 0
                    showPicker = false
                }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { showPicker = false }) { Text("取消") } },
        )
    }
}

/**
 * 全屏查看层：黑底、大图 Fit 居中。
 * - 横版（自动横屏或手动旋转到横版）：控制按钮放在最右侧竖栏，星野不再被顶/底条遮挡；
 * - 竖版：顶部退出/旋转(仅系统锁定旋转时)，底部翻帧/导出。
 * 手动旋转按 90° 连续循环（rotationSteps 0..3），整层（图+文字+按钮）一起转；按钮始终可继续旋转。
 */
@Composable
private fun ZenithFullscreenViewer(
    modifier: Modifier,
    bitmap: Bitmap?,
    loading: Boolean,
    errorMsg: String,
    autoRotate: Boolean,
    rotationSteps: Int,
    landscapeRail: Boolean,
    pageLabel: String,
    compactPageLabel: String,
    canPrev: Boolean,
    canNext: Boolean,
    canExportCsv: Boolean,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onExit: () -> Unit,
    onRotate: () -> Unit,
    onExportPng: () -> Unit,
    onExportCsv: () -> Unit,
) {
    val rotateLabel = if (rotationSteps == 0) "旋转画面 90°" else "继续旋转 90°"
    Box(modifier.background(Color.Black)) {
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "天顶误差示意全屏图",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        } else if (loading) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = Color(0xFF7FB2FF))
                Spacer(Modifier.height(10.dp))
                Text("正在生成全屏大图…", color = Color(0xFFB8C4D8), fontSize = 13.sp)
            }
        }
        if (errorMsg.isNotEmpty()) {
            Text(errorMsg, color = AppBad, fontSize = 13.sp, modifier = Modifier.align(Alignment.Center).padding(24.dp))
        }
        if (landscapeRail) {
            // 横版：右侧竖栏落在渲染器预留的空白区（x≥2050px），不遮星图/数据/说明
            Column(
                Modifier.align(Alignment.CenterEnd).padding(end = 4.dp, top = 6.dp, bottom = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.End,
            ) {
                ViewerPill("退出全屏", onClick = onExit, compact = true)
                if (!autoRotate) ViewerPill(rotateLabel, onClick = onRotate, compact = true)
                ViewerPill("‹ 上一帧", enabled = canPrev, onClick = onPrev, compact = true)
                Text(
                    compactPageLabel,
                    color = Color(0xFFE6ECF7),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.background(Color(0xB30A101A), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 5.dp),
                )
                ViewerPill("下一帧 ›", enabled = canNext, onClick = onNext, compact = true)
                ViewerPill("导出 PNG", enabled = bmp != null && !loading, onClick = onExportPng, compact = true)
                ViewerPill("导出 CSV", enabled = canExportCsv, onClick = onExportCsv, compact = true)
            }
        } else {
            Row(
                Modifier.align(Alignment.TopStart).padding(start = 10.dp, top = 44.dp, end = 10.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ViewerPill("退出全屏", onClick = onExit)
                if (!autoRotate) ViewerPill(rotateLabel, onClick = onRotate)
            }
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color(0xB3000000))) {
                Row(
                    Modifier.align(Alignment.Center).padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ViewerPill("‹ 上一帧", enabled = canPrev, onClick = onPrev)
                    Text(
                        pageLabel,
                        color = Color(0xFFE6ECF7),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.background(Color(0xB30A101A), RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 7.dp),
                    )
                    ViewerPill("下一帧 ›", enabled = canNext, onClick = onNext)
                    ViewerPill("导出 PNG", enabled = bmp != null && !loading, onClick = onExportPng)
                    ViewerPill("导出 CSV", enabled = canExportCsv, onClick = onExportCsv)
                }
            }
        }
    }
}

@Composable
private fun ViewerPill(label: String, enabled: Boolean = true, compact: Boolean = false, onClick: () -> Unit) {
    Text(
        label,
        color = if (enabled) Color(0xFFE6ECF7) else Color(0xFF7C8798),
        fontSize = if (compact) 11.sp else 12.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .background(Color(0xC00A101A), RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = if (compact) 8.dp else 10.dp, vertical = if (compact) 6.dp else 7.dp),
    )
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun readSystemAutoRotate(context: Context): Boolean = runCatching {
    Settings.System.getInt(context.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1
}.getOrDefault(false)

private fun listZipFiles(root: File): List<File> =
    root.listFiles { f -> f.isFile && f.name.endsWith(".zip", ignoreCase = true) }
        ?.sortedByDescending { it.lastModified() } ?: emptyList()

private fun shortZenithName(name: String): String =
    name.removeSuffix(".zip").replace("-cam0-session-", " · ").replace("session-", "")
