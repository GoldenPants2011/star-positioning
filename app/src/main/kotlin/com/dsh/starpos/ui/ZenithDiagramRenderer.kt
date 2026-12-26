// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import com.dsh.starpos.astro.CameraIntrinsics
import com.dsh.starpos.astro.Refraction
import com.dsh.starpos.astro.V
import com.dsh.starpos.astro.apply
import com.dsh.starpos.astro.transpose
import com.dsh.starpos.field.BundleReader
import com.dsh.starpos.field.ZenithErrorModel
import java.io.File
import java.text.SimpleDateFormat
import java.util.Arrays
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** 天顶图渲染版式：标准页、全屏竖屏、全屏横屏（0.9.136）。 */
enum class ZenithLayout(val key: String, val pixelWidth: Int, val pixelHeight: Int) {
    STANDARD("standard", 1080, 900),
    FULL_PORTRAIT("fullPortrait", 1080, 2400),
    FULL_LANDSCAPE("fullLandscape", 2400, 1080),
}

private data class ZenithLayoutSpec(
    val width: Int,
    val height: Int,
    val image: RectF,
    val data: RectF,
    val dataScale: Float,
    val notesLeft: Float,
    val notesTop: Float,
    val notesWidth: Float,
    val notesSize: Float,
    val notesLine: Float,
    val notesMaxY: Float,
    val footerLeft: Float,
    val footerTop: Float,
    val footerWidth: Float,
    val footerSize: Float,
)

/**
 * 天顶误差示意画布（0.9.135 星空底图版 → 0.9.136 全屏/横竖屏 + 网格平滑）。
 *
 * 星空图逻辑坐标固定 704×528（4:3），所有叠加（RA/Dec 网格/天顶/匹配星/右下放大窗）
 * 在该逻辑坐标系中绘制，再矢量缩放到 STANDARD/FULL_PORTRAIT/FULL_LANDSCAPE 的星野矩形；
 * 文字/网格随缩放重采样，全屏时星野占屏幕绝大部分。
 * 网格投影采用自适应细分（按像面弦长/中点偏差递归）并在低空平滑钳制折射，消除边缘折线/波浪。
 */
object ZenithDiagramRenderer {
    const val BITMAP_CACHE_MAX = 3
    private const val RA_STEP_DEG = 15.0
    private const val DEC_STEP_DEG = 5.0

    private val bg = 0xFF070B12.toInt()
    private val card = 0xFF101827.toInt()
    private val card2 = 0xFF0C1320.toInt()
    private val border = 0xFF26354D.toInt()
    private val text = 0xFFE6ECF7.toInt()
    private val dim = 0xFF8A93A6.toInt()
    private val faint = 0xFF66758C.toInt()
    private val accent = 0xFF7FB2FF.toInt()
    private val ok = 0xFF57D39B.toInt()
    private val warn = 0xFFFFB020.toInt()
    private val trueCol = 0xFF5AD8FF.toInt()
    private val estCol = 0xFFFFB020.toInt()
    private val pairCol = 0xFFC896FF.toInt()
    private val raGrid = 0xB050CDFF.toInt()
    private val decGrid = 0xB096FFAF.toInt()
    private val raLabel = 0xFF7BDAFF.toInt()
    private val decLabel = 0xFFA6FFBB.toInt()
    private val palette = intArrayOf(
        0xFFFFD246.toInt(), 0xFF6EDCFF.toInt(), 0xFFAAF08C.toInt(), 0xFFFF96C8.toInt(), 0xFFCDAAFF.toInt(),
        0xFFFF8A5B.toInt(), 0xFF6FE3D0.toInt(), 0xFFF2E06B.toInt(),
    )

    // 星空图内部逻辑坐标（不随版式变化）
    private val logicalImage = RectF(0f, 0f, 704f, 528f)
    private val logicalInset = RectF(logicalImage.right - 312f, logicalImage.bottom - 236f, logicalImage.right - 10f, logicalImage.bottom - 10f)
    // 右侧数据面板内部逻辑坐标（332×528）
    private val logicalData = RectF(0f, 0f, 332f, 528f)

    private fun spec(layout: ZenithLayout): ZenithLayoutSpec = when (layout) {
        ZenithLayout.STANDARD -> ZenithLayoutSpec(
            width = 1080, height = 900,
            image = RectF(16f, 112f, 720f, 640f), data = RectF(732f, 112f, 1064f, 640f), dataScale = 1f,
            notesLeft = 24f, notesTop = 664f, notesWidth = 1032f, notesSize = 19f, notesLine = 27f, notesMaxY = 824f,
            footerLeft = 24f, footerTop = 870f, footerWidth = 1032f, footerSize = 16f,
        )
        ZenithLayout.FULL_PORTRAIT -> ZenithLayoutSpec(
            width = 1080, height = 2400,
            image = RectF(12f, 108f, 1068f, 900f), // 1056×792 = 4:3，占满竖屏宽度
            data = RectF(208f, 918f, 872f, 1974f), dataScale = 2f, // 逻辑332×528放大2×
            notesLeft = 24f, notesTop = 2008f, notesWidth = 1032f, notesSize = 25f, notesLine = 35f, notesMaxY = 2200f,
            footerLeft = 24f, footerTop = 2238f, footerWidth = 1032f, footerSize = 20f,
        )
        ZenithLayout.FULL_LANDSCAPE -> ZenithLayoutSpec(
            width = 2400, height = 1080,
            // 星野尽量占满左侧全高；右侧压缩数据/姿态信息，最右留给全屏按钮栏（x≥2050）
            image = RectF(12f, 108f, 1292f, 1068f), // 1280×960 = 4:3，占画面约53%宽/全高
            data = RectF(1310f, 112f, 1758f, 825f), dataScale = 1.35f, // 448×713
            notesLeft = 1772f, notesTop = 134f, notesWidth = 278f, notesSize = 18f, notesLine = 26f, notesMaxY = 930f,
            footerLeft = 1772f, footerTop = 956f, footerWidth = 278f, footerSize = 15f,
        )
    }

    private fun p(size: Float, color: Int, bold: Boolean = false, mono: Boolean = false, stroke: Boolean = false, strokeW: Float = 2f): Paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textSize = size
            typeface = Typeface.create(if (mono) "monospace" else "sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
            if (stroke) {
                style = Paint.Style.STROKE
                strokeWidth = strokeW
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
        }

    /**
     * @param page 真实帧页号（0..frames.size-1）；不是帧内数据页。无可用帧时画空态。
     * @param layout 标准页 / 全屏竖屏 / 全屏横屏。
     */
    fun render(data: ZenithErrorModel.PackageDiagram, page: Int, layout: ZenithLayout = ZenithLayout.STANDARD): Bitmap {
        val sp = spec(layout)
        val frame = data.frameAt(page)
        val bmp = Bitmap.createBitmap(sp.width, sp.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(bg)
        drawHeader(c, data, frame, sp.width)
        drawStarPanel(c, data, frame, sp.image)
        drawDataPanel(c, data, frame, sp)
        drawFooter(c, data, frame, sp)
        return bmp
    }

    private fun drawHeader(c: Canvas, data: ZenithErrorModel.PackageDiagram, frame: ZenithErrorModel.FramePoint?, width: Int) {
        c.drawText("天顶误差示意", 24f, 48f, p(34f, text, bold = true))
        val shortName = data.fileName.removeSuffix(".zip")
        val sub = if (frame != null) "$shortName · 帧 #${frame.frameIndex} · 星空底图 + RA/Dec 网格 + 天顶" else "$shortName · 无可用帧"
        c.drawText(sub, 24f, 83f, p(19f, dim))
        val label = if (data.gnssAvailable) "GNSS 可用 ±%.1f m".format(Locale.US, data.truthAccuracyM ?: Double.NaN)
        else "GNSS 不可用 · 无真值"
        val tp = p(20f, if (data.gnssAvailable) ok else warn, bold = true)
        val tw = tp.measureText(label)
        val right = width - 22f
        val left = right - tw - 28f
        c.drawRoundRect(RectF(left, 22f, right, 62f), 20f, 20f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (data.gnssAvailable) 0xFF12362C.toInt() else 0xFF3D2D12.toInt(); style = Paint.Style.FILL
        })
        c.drawText(label, left + 14f, 50f, tp)
    }

    // ==================== 星空底图 + 投影叠加（逻辑坐标 704×528，由画布缩放） ====================

    private fun drawStarPanel(c: Canvas, data: ZenithErrorModel.PackageDiagram, frame: ZenithErrorModel.FramePoint?, dest: RectF) {
        val sx = dest.width() / logicalImage.width()
        val sy = dest.height() / logicalImage.height()
        c.save()
        c.translate(dest.left, dest.top)
        c.scale(sx, sy)
        if (frame == null) {
            c.drawRoundRect(logicalImage, 14f, 14f, Paint().apply { color = card2; style = Paint.Style.FILL })
            c.drawRoundRect(logicalImage, 14f, 14f, p(2f, border, stroke = true))
            val msg = "无可用星光帧（需有效星光姿态 + IMU 重力）"
            val pp = p(25f, dim)
            c.drawText(msg, logicalImage.centerX() - pp.measureText(msg) / 2f, logicalImage.centerY(), pp)
            c.restore()
            return
        }
        c.drawRoundRect(logicalImage, 14f, 14f, Paint().apply { color = card2; style = Paint.Style.FILL })
        val cam = frame.camera
        val rot = frame.rotationTod
        val starBmp = loadStarBitmap(data.filePath, frame.frameIndex, dest.width().toInt(), dest.height().toInt())
        if (starBmp != null) {
            c.drawBitmap(starBmp, null, logicalImage, Paint(Paint.FILTER_BITMAP_FLAG))
            starBmp.recycle()
        } else {
            c.drawRect(logicalImage, Paint().apply { color = 0xFF070B12.toInt(); style = Paint.Style.FILL })
            c.drawText("星空底图不可读（包/帧不存在？）；叠加网格仍按星图姿态绘制", logicalImage.left + 16f, logicalImage.top + 72f, p(18f, warn))
        }
        if (cam == null || rot == null) {
            c.drawRoundRect(logicalImage, 14f, 14f, p(2f, border, stroke = true))
            c.drawText("缺少相机姿态/内参，无法叠加 RA/Dec 网格", logicalImage.left + 16f, logicalImage.top + 62f, p(20f, warn))
            c.restore()
            return
        }
        // 略暗一层，让细网格和标签在亮星/灰底上可读
        c.drawRect(logicalImage, Paint().apply { color = 0x33000000; style = Paint.Style.FILL })
        c.save()
        c.clipRect(logicalImage)
        val refZenithTod = frame.upModelCam?.let { V.unit(apply(rot, it)) }
        val labelRects = ArrayList<RectF>()
        drawSkyGrid(c, cam, rot, refZenithTod, labelRects)
        drawMatchedStars(c, cam, frame)
        drawZenithOnImage(c, cam, frame)
        c.restore()
        drawInset(c, cam, frame)
        c.drawRoundRect(logicalImage, 14f, 14f, p(2f, border, stroke = true))
        c.restore()
    }

    /** 平滑折射：地平线下将高度角钳在 0°（常数修正），避免 Bennett 公式在低空分支处跳变造成网格折线。 */
    private fun apparentSmooth(uTod: DoubleArray, zenithTod: DoubleArray): DoubleArray {
        val u = V.unit(uTod); val z = V.unit(zenithTod)
        val altDeg = 90.0 - Math.toDegrees(V.angle(u, z))
        val hh = max(altDeg, 0.0)
        val corr = Math.toRadians(Refraction.correctionArcsec(hh) / 3600.0)
        if (abs(corr) < 1e-10) return u
        val perp = V.sub(z, V.scale(u, V.dot(z, u)))
        val pn = V.norm(perp)
        if (pn < 1e-9) return u
        return V.unit(V.add(V.scale(u, cos(corr)), V.scale(V.scale(perp, 1.0 / pn), sin(corr))))
    }

    private fun projectSky(cam: CameraIntrinsics, rot: Array<DoubleArray>, refZenithTod: DoubleArray?, skyTod: DoubleArray): PointF? {
        val s = if (refZenithTod != null) apparentSmooth(V.unit(skyTod), refZenithTod) else V.unit(skyTod)
        val camVec = apply(transpose(rot), s)
        // 靠近相机平面/镜头后方不参与投影；避免 z→0 时像面坐标发散造成折线
        if (camVec[2] <= 0.05) return null
        val pp = cam.project(camVec) ?: return null
        val x = (pp[0] / cam.width).toFloat() * logicalImage.width()
        val y = (pp[1] / cam.height).toFloat() * logicalImage.height()
        if (!x.isFinite() || !y.isFinite()) return null
        val limit = 10f * max(logicalImage.width(), logicalImage.height())
        if (abs(x) > limit || abs(y) > limit) return null
        return PointF(x, y)
    }

    /**
     * 自适应细分绘制一条投影曲线：按逻辑像面弦长/中点偏离不断二分，
     * 边缘高曲率区域自动加密，中低曲率区域保持少量点，避免固定粗采样产生的波浪/折线。
     */
    private fun drawProjectedCurve(
        c: Canvas,
        paint: Paint,
        tStart: Double,
        tEnd: Double,
        baseStep: Double,
        project: (Double) -> PointF?,
    ) {
        val path = Path()
        var penDown = false
        val margin = 46f
        fun segment(t0: Double, p0: PointF?, t1: Double, p1: PointF?, depth: Int) {
            if (p0 == null && p1 == null) { penDown = false; return }
            if (p0 == null || p1 == null) {
                if (depth < 9) {
                    val tm = (t0 + t1) * 0.5; val pm = project(tm)
                    segment(t0, p0, tm, pm, depth + 1); segment(tm, pm, t1, p1, depth + 1)
                } else penDown = false
                return
            }
            val minX = min(p0.x, p1.x); val maxX = max(p0.x, p1.x)
            val minY = min(p0.y, p1.y); val maxY = max(p0.y, p1.y)
            if (maxX < logicalImage.left - margin || minX > logicalImage.right + margin ||
                maxY < logicalImage.top - margin || minY > logicalImage.bottom + margin) { penDown = false; return }
            val dx = p1.x - p0.x; val dy = p1.y - p0.y
            val chord = hypot(dx.toDouble(), dy.toDouble()).toFloat()
            if (depth < 8) {
                val tm = (t0 + t1) * 0.5
                val needRefine: Boolean
                var pm: PointF? = null
                if (chord > 9f || depth == 0) {
                    needRefine = true
                    pm = project(tm)
                    if (pm == null) {
                        segment(t0, p0, tm, null, depth + 1); segment(tm, null, t1, p1, depth + 1); return
                    }
                    // 子段端点均落在可见矩形附近/内部：继续细分为短弦；若整个子段仍远在画外则可停止
                    val near = (maxX > logicalImage.left - margin && minX < logicalImage.right + margin && maxY > logicalImage.top - margin && minY < logicalImage.bottom + margin)
                    if (!near) { penDown = false; return }
                    segment(t0, p0, tm, pm, depth + 1); segment(tm, pm, t1, p1, depth + 1); return
                } else {
                    pm = project(tm)
                    if (pm == null) {
                        segment(t0, p0, tm, null, depth + 1); segment(tm, null, t1, p1, depth + 1); return
                    }
                    val denom = chord.coerceAtLeast(1e-4f)
                    val dev = abs((pm.x - p0.x) * dy - (pm.y - p0.y) * dx) / denom
                    if (dev > 0.28f) {
                        segment(t0, p0, tm, pm, depth + 1); segment(tm, pm, t1, p1, depth + 1); return
                    }
                }
            }
            if (!penDown) { path.moveTo(p0.x, p0.y); penDown = true }
            path.lineTo(p1.x, p1.y)
        }
        val n = ceil((tEnd - tStart) / baseStep).toInt().coerceAtLeast(1)
        var prevT = tStart
        var prevP = project(tStart)
        for (i in 1..n) {
            val t = tStart + (tEnd - tStart) * i / n
            val pt = project(t)
            segment(prevT, prevP, t, pt, 0)
            prevT = t; prevP = pt
        }
        c.drawPath(path, paint)
    }

    private fun drawSkyGrid(
        c: Canvas, cam: CameraIntrinsics, rot: Array<DoubleArray>, refZenithTod: DoubleArray?,
        labelRects: MutableList<RectF>,
    ) {
        fun projSky(skyTod: DoubleArray): PointF? = projectSky(cam, rot, refZenithTod, skyTod)
        val raPaint = p(2.0f, raGrid, stroke = true).apply { strokeWidth = 2.0f; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }
        val decPaint = p(2.0f, decGrid, stroke = true).apply { strokeWidth = 2.0f; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }
        val raLabelCandidates = ArrayList<Pair<Double, ArrayList<PointF>>>()

        // 赤经线：每15°一条，固定 RA 扫 Dec
        var raDeg = 0.0
        while (raDeg < 360.0) {
            val raRad = Math.toRadians(raDeg)
            fun projectDec(deg: Double): PointF? = projSky(V.fromRaDec(raRad, Math.toRadians(deg)))
            drawProjectedCurve(c, raPaint, -86.0, 86.0, 1.0) { projectDec(it) }
            val visible = ArrayList<PointF>()
            var d = -86.0
            while (d <= 86.001) {
                projectDec(d)?.let { if (logicalImage.contains(it.x, it.y)) visible.add(it) }
                d += 1.5
            }
            if (visible.isNotEmpty()) raLabelCandidates.add(raDeg to visible)
            raDeg += RA_STEP_DEG
        }
        // 赤纬线：每5°一条，固定 Dec 扫 RA；每10°标注
        val decLabelCandidates = ArrayList<Pair<Double, ArrayList<PointF>>>()
        var decDeg = -80.0
        while (decDeg <= 80.001) {
            val decRad = Math.toRadians(decDeg)
            fun projectRa(deg: Double): PointF? = projSky(V.fromRaDec(Math.toRadians(deg), decRad))
            drawProjectedCurve(c, decPaint, 0.0, 360.0, 1.0) { projectRa(it) }
            if (Math.round(decDeg).toInt() % 10 == 0) {
                val visible = ArrayList<PointF>()
                var r = 0.0
                while (r <= 360.001) {
                    projectRa(r)?.let { if (logicalImage.contains(it.x, it.y)) visible.add(it) }
                    r += 1.5
                }
                if (visible.isNotEmpty()) decLabelCandidates.add(decDeg to visible)
            }
            decDeg += DEC_STEP_DEG
        }
        // 先画曲线/标签候选后再放标签（都位于逻辑坐标；Canvas 已按星野矩形缩放）
        for ((ra, visible) in raLabelCandidates) {
            val outsideInset = visible.filter { it.x < logicalInset.left - 10 || it.y < logicalInset.top - 10 }
            val v = (if (outsideInset.isNotEmpty()) outsideInset else visible).maxByOrNull { it.y } ?: continue
            val hours = ra / 15.0
            val hh = hours.toInt().coerceIn(0, 23); val mm = Math.round((hours - hh) * 60).toInt() % 60
            drawGridLabel(c, "RA %02dh%02dm".format(Locale.US, hh, mm), v.x + 4f, v.y + 4f, raLabel, labelRects)
        }
        for ((dec, visible) in decLabelCandidates) {
            val outsideInset = visible.filter { it.x < logicalInset.left - 10 || it.y < logicalInset.top - 10 }
            val v = (if (outsideInset.isNotEmpty()) outsideInset else visible).minByOrNull { it.x } ?: continue
            drawGridLabel(c, "Dec %+.0f°".format(Locale.US, dec), v.x + 6f, v.y, decLabel, labelRects)
        }
    }

    private fun drawGridLabel(c: Canvas, label: String, x0: Float, y0: Float, color: Int, used: MutableList<RectF>) {
        val tp = p(16f, color, bold = true)
        val w = tp.measureText(label) + 10f
        val h = 21f
        var x = x0.coerceIn(logicalImage.left + 4f, logicalImage.right - w - 4f)
        var y = y0.coerceIn(logicalImage.top + 4f, logicalImage.bottom - h - 4f)
        var rect = RectF(x, y, x + w, y + h)
        if (rect.intersect(logicalInset)) { y = (logicalInset.top - h - 4f).coerceAtLeast(logicalImage.top + 4f); rect = RectF(x, y, x + w, y + h) }
        if (used.any { RectF.intersects(it, rect) || RectF.intersects(RectF(it.left - 3f, it.top - 3f, it.right + 3f, it.bottom + 3f), rect) }) return
        used.add(rect)
        c.drawRoundRect(rect, 4f, 4f, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = 0xE608101A.toInt(); style = Paint.Style.FILL })
        c.drawText(label, rect.left + 5f, rect.top + 16f, tp)
    }

    private fun drawMatchedStars(c: Canvas, cam: CameraIntrinsics, frame: ZenithErrorModel.FramePoint) {
        frame.matchedStars.take(5).forEachIndexed { i, star ->
            val sx = (star.x.toFloat() / cam.width) * logicalImage.width()
            val sy = (star.y.toFloat() / cam.height) * logicalImage.height()
            if (!logicalImage.contains(sx, sy)) return@forEachIndexed
            val col = palette[i % palette.size]
            val rr = 20f
            c.drawCircle(sx, sy, rr, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCCFFD246.toInt(); style = Paint.Style.STROKE; strokeWidth = 2.6f })
            c.drawCircle(sx, sy, 2.5f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = col; style = Paint.Style.FILL })
            val bx = sx + rr * 0.72f; val by = sy - rr * 0.9f; val br = 11f
            c.drawCircle(bx, by, br, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xF00F1926.toInt(); style = Paint.Style.FILL })
            c.drawCircle(bx, by, br, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = col; style = Paint.Style.STROKE; strokeWidth = 2f })
            val num = "${i + 1}"
            val np = p(17f, col, bold = true)
            c.drawText(num, bx - np.measureText(num) / 2f, by + 6f, np)
        }
    }

    private fun drawZenithOnImage(c: Canvas, cam: CameraIntrinsics, frame: ZenithErrorModel.FramePoint) {
        fun projCam(vec: DoubleArray?): PointF? {
            vec ?: return null
            val u = V.unit(vec)
            if (u[2] <= 0.05) return null
            val pp = cam.project(u) ?: return null
            return PointF(
                (pp[0] / cam.width).toFloat() * logicalImage.width(),
                (pp[1] / cam.height).toFloat() * logicalImage.height(),
            )
        }
        val modelPt = projCam(frame.upModelCam)
        val truthPt = projCam(frame.upTruthCam)
        val pairPt = projCam(frame.upPairCam)
        if (modelPt != null && truthPt != null && logicalImage.contains(modelPt.x, modelPt.y) && logicalImage.contains(truthPt.x, truthPt.y)) {
            c.drawLine(truthPt.x, truthPt.y, modelPt.x, modelPt.y, p(2.6f, 0xFFFFE066.toInt(), stroke = true))
        }
        fun inside(pt: PointF?): Boolean = pt != null && logicalImage.contains(pt.x, pt.y)
        fun crossMarker(pt: PointF, col: Int) {
            c.drawCircle(pt.x, pt.y, 12f, p(3f, col, stroke = true))
            c.drawLine(pt.x - 18f, pt.y, pt.x + 18f, pt.y, p(3f, col, stroke = true))
            c.drawLine(pt.x, pt.y - 18f, pt.x, pt.y + 18f, p(3f, col, stroke = true))
        }
        fun diamondMarker(pt: PointF, col: Int) {
            val path = Path().apply {
                moveTo(pt.x, pt.y - 14f); lineTo(pt.x + 14f, pt.y); lineTo(pt.x, pt.y + 14f); lineTo(pt.x - 14f, pt.y); close()
            }
            c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0x66C896FF.toInt(); style = Paint.Style.FILL
            })
            c.drawPath(path, p(3.4f, col, stroke = true))
        }
        val placed = ArrayList<RectF>()
        // 全屏查看层的顶部按钮在竖版时悬浮于星图左上角（约逻辑 x<300, y<96）；标签避让它，保证星对/真/模型文字可读。
        val chromeAvoid = RectF(0f, 0f, 300f, 96f)
        fun drawTag(pt: PointF, label: String, col: Int) {
            val tp = p(18f, col, bold = true)
            val w = tp.measureText(label) + 12f
            val h = 24f
            val candidates = listOf(
                Pair(pt.x + 18f, pt.y + 16f), Pair(pt.x + 18f, pt.y - 32f),
                Pair(pt.x - w - 18f, pt.y + 16f), Pair(pt.x - w - 18f, pt.y - 32f),
                Pair(pt.x - w / 2f, pt.y + 24f), Pair(pt.x - w / 2f, pt.y - 38f),
                Pair(pt.x + 18f, pt.y + 62f), Pair(pt.x - w - 18f, pt.y + 62f),
                Pair(pt.x - w / 2f, pt.y + 96f), Pair(pt.x + 18f, pt.y - 78f),
            )
            var chosen: RectF? = null
            for ((cx, cy) in candidates) {
                val x = cx.coerceIn(logicalImage.left + 4f, logicalImage.right - w - 4f)
                var y = cy.coerceIn(logicalImage.top + 4f, logicalImage.bottom - h - 4f)
                var r = RectF(x, y, x + w, y + h)
                if (RectF.intersects(r, logicalInset)) {
                    y = (logicalInset.top - h - 4f).coerceAtLeast(logicalImage.top + 4f)
                    r = RectF(x, y, x + w, y + h)
                }
                if (placed.none { RectF.intersects(it, r) } && !RectF.intersects(r, chromeAvoid)) { chosen = r; break }
            }
            val r = chosen ?: run {
                val x = (pt.x + 18f).coerceIn(logicalImage.left + 4f, logicalImage.right - w - 4f)
                val y = (pt.y + 24f).coerceIn(logicalImage.top + 4f, logicalImage.bottom - h - 4f)
                RectF(x, y, x + w, y + h)
            }
            placed.add(r)
            c.drawRoundRect(r, 5f, 5f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE608101A.toInt(); style = Paint.Style.FILL })
            c.drawText(label, r.left + 6f, r.top + 18f, tp)
        }
        var outsideCount = 0
        fun drawOutside(label: String, col: Int) {
            outsideCount++
            val tp = p(17f, col, bold = true)
            val lx = logicalImage.left + 12f
            val ly = logicalImage.top + 104f + outsideCount * 24f
            c.drawRoundRect(RectF(lx, ly, lx + tp.measureText(label) + 14f, ly + 22f), 4f, 4f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE608101A.toInt(); style = Paint.Style.FILL })
            c.drawText(label, lx + 7f, ly + 17f, tp)
        }
        // 先画标记（不遮挡）：真天顶十字、模型十字、紫菱形星对矢量天顶
        if (frame.upTruthCam != null && inside(truthPt)) crossMarker(truthPt!!, trueCol)
        if (inside(modelPt)) crossMarker(modelPt!!, estCol)
        if (inside(pairPt)) diamondMarker(pairPt!!, pairCol)
        // 标签避让：真天顶、星对矢量天顶、估计天顶依次放到不重叠位置
        if (frame.upTruthCam != null) {
            if (inside(truthPt)) drawTag(truthPt!!, "真天顶(GNSS)", trueCol) else drawOutside("真天顶(GNSS)在画外", trueCol)
        }
        if (frame.upPairCam != null) {
            if (inside(pairPt)) drawTag(pairPt!!, "星对矢量天顶", pairCol) else drawOutside("星对矢量天顶在画外", pairCol)
        }
        if (inside(modelPt)) drawTag(modelPt!!, "估计天顶（模型）", estCol) else drawOutside("估计天顶在画外", estCol)
        if (frame.upTruthCam == null) {
            val msg = "GNSS 不可用：无真天顶标记/真误差"
            val tp = p(17f, warn, bold = true)
            c.drawRoundRect(RectF(logicalImage.left + 12f, logicalImage.top + 10f, logicalImage.left + 12f + tp.measureText(msg) + 14f, logicalImage.top + 34f), 4f, 4f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE608101A.toInt(); style = Paint.Style.FILL })
            c.drawText(msg, logicalImage.left + 19f, logicalImage.top + 28f, tp)
        }
    }

    // ==================== 图像右下：误差矢量放大（逻辑坐标） ====================

    private fun drawInset(c: Canvas, cam: CameraIntrinsics, frame: ZenithErrorModel.FramePoint) {
        val r = logicalInset
        c.drawRoundRect(r, 12f, 12f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xF00B141F.toInt(); style = Paint.Style.FILL })
        c.drawRoundRect(r, 12f, 12f, p(2f, 0xFF3B566E.toInt(), stroke = true))
        c.drawText("天顶误差矢量（放大）", r.left + 11f, r.top + 24f, p(18.5f, text, bold = true))
        val sub = if (frame.upTruthCam != null) "原点=真；箭头=估计−真；紫菱形=星对天顶" else "GNSS不可用：仅相对均值离散（非真误差）"
        c.drawText(sub, r.left + 11f, r.top + 45f, p(13f, if (frame.upTruthCam != null) dim else warn))
        val cx = r.left + 76f; val cy = r.top + 134f
        val axLen = 58f
        c.drawLine(r.left + 14f, cy, r.left + 158f, cy, p(1f, 0xFF2D4155.toInt(), stroke = true))
        c.drawLine(cx, r.top + 62f, cx, r.top + 206f, p(1f, 0xFF2D4155.toInt(), stroke = true))
        fun projPx(vec: DoubleArray?): PointF? {
            vec ?: return null
            val u = V.unit(vec)
            if (u[2] <= 0.05) return null
            val pp = cam.project(u) ?: return null
            return PointF((pp[0] / cam.width).toFloat() * logicalImage.width(), (pp[1] / cam.height).toFloat() * logicalImage.height())
        }
        val tp = projPx(frame.upTruthCam); val mp = projPx(frame.upModelCam)
        val pp = projPx(frame.upPairCam)
        var dx = 0f; var dy = 0f; var haveVec = false
        var normalized = false
        var kUsed = 1f
        if (frame.upTruthCam != null) {
            if (tp != null && mp != null) {
                dx = mp.x - tp.x; dy = mp.y - tp.y
                haveVec = hypot(dx.toDouble(), dy.toDouble()) > 0.01
                normalized = true
            }
        } else {
            val e = frame.relativeEastArcsec.toFloat(); val n = frame.relativeNorthArcsec.toFloat()
            val mag = hypot(e.toDouble(), n.toDouble()).toFloat()
            if (mag > 0.01f) { dx = e / mag * axLen; dy = -n / mag * axLen; haveVec = true; normalized = true }
        }
        if (haveVec) {
            val len = hypot(dx.toDouble(), dy.toDouble()).toFloat()
            if (len > 0.01f) {
                val k = if (normalized) axLen / len.coerceAtLeast(0.01f) else min(1f, axLen / len)
                kUsed = k
                val ex = cx + dx * k; val ey = cy + dy * k
                c.drawLine(cx, cy, ex, ey, p(3.2f, 0xFFFFD84D.toInt(), stroke = true))
                drawArrowHead(c, cx, cy, ex, ey, 0xFFFFD84D.toInt(), 9f)
                c.drawCircle(ex, ey, 5.5f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFD84D.toInt(); style = Paint.Style.FILL })
            }
        }
        if (frame.upTruthCam != null) {
            c.drawLine(cx - 8f, cy, cx + 8f, cy, p(2.6f, trueCol, stroke = true))
            c.drawLine(cx, cy - 8f, cx, cy + 8f, p(2.6f, trueCol, stroke = true))
            c.drawCircle(cx, cy, 6f, p(2.4f, trueCol, stroke = true))
        } else {
            c.drawCircle(cx, cy, 6f, p(2.4f, estCol, stroke = true))
        }
        // 紫菱形=星对矢量天顶（与真天顶同一放大比例；通常靠近原点，因与 Wahba 真天顶只差很小）
        if (frame.upTruthCam != null && tp != null && pp != null) {
            val px = cx + (pp.x - tp.x) * kUsed
            val py = cy + (pp.y - tp.y) * kUsed
            val path = Path().apply {
                moveTo(px, py - 7f); lineTo(px + 7f, py); lineTo(px, py + 7f); lineTo(px - 7f, py); close()
            }
            c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x99C896FF.toInt(); style = Paint.Style.FILL })
            c.drawPath(path, p(2.2f, pairCol, stroke = true))
        }
        val x0 = r.left + 166f
        var y = r.top + 78f
        fun fmtComp(v: Double): String = if (abs(v) >= 600.0) "%+.1f′".format(Locale.US, v / 60.0) else "%+.1f″".format(Locale.US, v)
        if (frame.errorArcsec != null) {
            val main = "Δθ = %.1f″".format(Locale.US, frame.errorArcsec)
            c.drawText(main, x0, y, p(if (main.length > 12) 15f else 18f, 0xFFFFE699.toInt(), bold = true)); y += 24f
            c.drawText("E = ${fmtComp(frame.errorEastArcsec ?: 0.0)}", x0, y, p(14f, accent, mono = true)); y += 21f
            c.drawText("N = ${fmtComp(frame.errorNorthArcsec ?: 0.0)}", x0, y, p(14f, accent, mono = true)); y += 23f
            if (tp != null && mp != null) {
                c.drawText("像面 dx=%+.1f".format(Locale.US, dx), x0, y, p(14f, dim)); y += 18f
                c.drawText("     dy=%+.1f px".format(Locale.US, dy), x0, y, p(14f, dim))
            }
            val pd = frame.pairZenithDiffArcsec
            if (pd != null) {
                val s = if (pd >= 600.0) "星对−真 %.1f′".format(Locale.US, pd / 60.0) else "星对−真 %.1f″".format(Locale.US, pd)
                c.drawText(s, x0, r.top + 182f, p(13f, pairCol, bold = true))
            }
        } else {
            val relMain = "相对 %.1f″".format(Locale.US, frame.relativeArcsec)
            c.drawText(relMain, x0, y, p(if (relMain.length > 12) 14f else 16f, 0xFFFFD48A.toInt(), bold = true)); y += 24f
            c.drawText("E = ${fmtComp(frame.relativeEastArcsec)}", x0, y, p(14f, warn, mono = true)); y += 20f
            c.drawText("N = ${fmtComp(frame.relativeNorthArcsec)}", x0, y, p(14f, warn, mono = true)); y += 23f
            c.drawText("GNSS不可用", x0, y, p(14.5f, warn, bold = true)); y += 18f
            c.drawText("非真误差", x0, y, p(14.5f, warn, bold = true))
        }
        if (frame.upTruthCam != null && (tp == null || mp == null)) {
            c.drawText("天顶在镜头后方/不可投影", r.left + 11f, r.bottom - 12f, p(13f, dim))
        }
    }

    private fun drawArrowHead(c: Canvas, fromX: Float, fromY: Float, toX: Float, toY: Float, col: Int, size: Float) {
        val dx = toX - fromX; val dy = toY - fromY
        val len = hypot(dx.toDouble(), dy.toDouble()).toFloat()
        if (len < 4f) return
        val ux = dx / len; val uy = dy / len
        val bx = toX - ux * size; val by = toY - uy * size
        val px = -uy; val py = ux
        val path = Path().apply {
            moveTo(toX, toY)
            lineTo(bx + px * size * 0.45f, by + py * size * 0.45f)
            lineTo(bx - px * size * 0.45f, by - py * size * 0.45f)
            close()
        }
        c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = col; style = Paint.Style.FILL })
    }

    // ==================== 右侧简化数据面板（逻辑坐标 332×528，由画布缩放） ====================

    private fun drawDataPanel(c: Canvas, data: ZenithErrorModel.PackageDiagram, frame: ZenithErrorModel.FramePoint?, sp: ZenithLayoutSpec) {
        c.save()
        c.translate(sp.data.left, sp.data.top)
        c.scale(sp.dataScale, sp.dataScale)
        c.clipRect(logicalData)
        drawDataPanelLogical(c, data, frame)
        c.restore()
    }

    private fun drawDataPanelLogical(c: Canvas, data: ZenithErrorModel.PackageDiagram, frame: ZenithErrorModel.FramePoint?) {
        c.drawRoundRect(logicalData, 14f, 14f, Paint().apply { color = card; style = Paint.Style.FILL })
        c.drawRoundRect(logicalData, 14f, 14f, p(2f, border, stroke = true))
        val x = logicalData.left + 12f
        if (frame == null) {
            c.drawText("逐帧数据", x, 38f, p(24f, text, bold = true))
            c.drawText("无可用星光帧", x, 78f, p(19f, dim))
            c.drawText("请检查：IMU 重力是否有效、内参是否可用、星图是否识别成功。", x, 112f, p(15.5f, dim))
            return
        }
        c.drawText("帧 #${frame.frameIndex}", x, 38f, p(24f, text, bold = true))
        c.drawText(if (data.gnssAvailable) "GNSS真值" else "无GNSS真值", logicalData.right - 12f - p(15f, if (data.gnssAvailable) ok else warn).measureText(if (data.gnssAvailable) "GNSS真值" else "无GNSS真值"), 36f, p(15f, if (data.gnssAvailable) ok else warn, bold = true))
        var y = 70f
        if (frame.errorArcsec != null) {
            c.drawText("估计−真天顶：%.1f″".format(Locale.US, frame.errorArcsec), x, y, p(20f, 0xFFFFE699.toInt(), bold = true)); y += 23f
            c.drawText("E %+.1f″  N %+.1f″".format(Locale.US, frame.errorEastArcsec ?: 0.0, frame.errorNorthArcsec ?: 0.0), x, y, p(17f, accent, mono = true)); y += 25f
        } else {
            c.drawText("相对离散：%.1f″".format(Locale.US, frame.relativeArcsec), x, y, p(19f, warn, bold = true)); y += 23f
            c.drawText("E %+.1f″  N %+.1f″".format(Locale.US, frame.relativeEastArcsec, frame.relativeNorthArcsec), x, y, p(17f, warn, mono = true)); y += 25f
            c.drawText("相对估计均值，非真误差", x, y - 4f, p(14f, dim)); y += 7f
        }
        c.drawText("星图匹配 %d · RMS %.1f″".format(Locale.US, frame.matched, frame.rmsArcsec), x, y, p(16.5f, text)); y += 22f
        c.drawText("重力σ %.3f°".format(Locale.US, frame.gravitySigmaDeg), x, y, p(15.5f, dim)); y += 21f
        frame.truthErrorKm?.let { c.drawText("本帧位置差 %.1f km".format(Locale.US, it), x, y, p(15.5f, dim)); y += 21f }
        if (frame.upPairCam != null) {
            val pd = frame.pairZenithDiffArcsec
            val diff = if (pd == null) "—" else if (pd >= 600.0) "%.2f°".format(Locale.US, pd / 3600.0) else "%.1f″".format(Locale.US, pd)
            c.drawText("星对矢量天顶 Δ$diff · ${frame.pairSupport}/${frame.pairTotal}", x, y, p(13.5f, pairCol, bold = true)); y += 20f
        } else {
            c.drawText("星对矢量天顶：无（需GNSS真值）", x, y, p(13f, dim)); y += 20f
        }
        val utc = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(frame.utcMs))
        c.drawText("UTC $utc", x, y, p(14.5f, faint)); y += 9f
        c.drawLine(x, y, logicalData.right - 12f, y, p(1.3f, border, stroke = true)); y += 27f
        val stars = frame.matchedStars.take(5)
        c.drawText(if (frame.matchedStars.size > 5) "匹配星（亮度前5/${frame.matchedStars.size}）" else "匹配星（亮度前${stars.size}）", x, y, p(16.5f, accent, bold = true)); y += 25f
        if (stars.isEmpty()) {
            c.drawText("此帧没有逐星记录（旧包/未保存 matches）", x, y, p(15f, dim))
        } else {
            stars.forEachIndexed { i, s ->
                val col = palette[i % palette.size]
                c.drawText("#${i + 1} HR${s.hr}  mag %.2f  res %.1f″".format(Locale.US, s.mag, s.residualArcsec), x, y, p(16f, col, bold = true)); y += 20f
                c.drawText("px(%.0f,%.0f)  α %s  δ %s".format(Locale.US, s.x, s.y, raHm(s.catalogRaRad), decDm(s.catalogDecRad)), x + 8f, y, p(13.5f, dim)); y += 31f
            }
        }
    }

    private fun raHm(rad: Double): String {
        val h = (Math.toDegrees(rad).let { if (it < 0) it + 360.0 else it }) / 15.0
        val hh = h.toInt().coerceIn(0, 23); val mm = ((h - hh) * 60).toInt().coerceIn(0, 59)
        return "%02dh%02dm".format(Locale.US, hh, mm)
    }

    private fun decDm(rad: Double): String {
        val d = Math.toDegrees(rad); val sign = if (d >= 0) "+" else "-"; val a = abs(d)
        val dd = a.toInt(); val mm = ((a - dd) * 60).toInt().coerceIn(0, 59)
        return "%s%d°%02d′".format(Locale.US, sign, dd, mm)
    }

    // ==================== 页脚说明 ====================

    private fun noteLines(data: ZenithErrorModel.PackageDiagram): List<String> {
        val all = ArrayList<String>()
        for (n in data.notes) all.add("• $n")
        all.add("• 网格由星图姿态 R_tod 将当帧 TOD 赤经/赤纬投到像面（含折射改正）；边缘网格按像面曲率自适应细分平滑显示；底图为该帧原始亮度对比度拉伸。")
        all.add("• 每张图只画一帧；多帧/多包用“上一帧/下一帧”翻页；右侧只列最亮5颗匹配星（完整帧数据导CSV）。")
        return all
    }

    private fun drawFooter(c: Canvas, data: ZenithErrorModel.PackageDiagram, frame: ZenithErrorModel.FramePoint?, sp: ZenithLayoutSpec) {
        val np = p(sp.notesSize, dim)
        val lines = ArrayList<String>()
        for (raw in noteLines(data)) wrapText(raw, sp.notesWidth, np).forEach { lines.add(it) }
        if (lines.isEmpty()) lines.add("• 使用当前 active 标定生成。")
        var y = sp.notesTop
        for (line in lines) {
            if (y > sp.notesMaxY) break
            c.drawText(line, sp.notesLeft, y, np)
            y += sp.notesLine
        }
        val fp = p(sp.footerSize, faint)
        var fy = sp.footerTop
        val footer = wrapText("数据与示意图均由本机生成 · 示意图 LRU 缓存最多 ${BITMAP_CACHE_MAX} 张 · 可导出 PNG / CSV", sp.footerWidth, fp)
        for (line in footer) {
            if (fy > sp.height - 4f) break
            c.drawText(line, sp.footerLeft, fy, fp)
            fy += sp.footerSize + 4f
        }
    }

    private fun wrapText(text: String, maxWidth: Float, paint: Paint): List<String> {
        val out = ArrayList<String>()
        for (para in text.split('\n')) {
            if (para.isEmpty()) { out.add(""); continue }
            val sb = StringBuilder()
            for (ch in para) {
                if (sb.isNotEmpty() && paint.measureText(sb.toString() + ch) > maxWidth) {
                    out.add(sb.toString()); sb.clear()
                }
                sb.append(ch)
            }
            if (sb.isNotEmpty()) out.add(sb.toString())
        }
        return out
    }

    // ==================== 星空亮度底图 ====================

    private fun loadStarBitmap(filePath: String, frameIndex: Int, tw: Int, th: Int): Bitmap? {
        if (filePath.isBlank() || tw <= 0 || th <= 0) return null
        return runCatching {
            BundleReader.open(File(filePath)).use { r ->
                val f = r.loadFrame(frameIndex)
                val lum = f.luminance; val sw = f.width; val sh = f.height
                if (sw <= 0 || sh <= 0 || lum.isEmpty()) return@use null
                val stride = max(1, lum.size / 60000)
                val count = (lum.size + stride - 1) / stride
                val samples = FloatArray(count)
                var k = 0
                var idx = 0
                while (idx < lum.size && k < count) { samples[k++] = lum[idx]; idx += stride }
                Arrays.sort(samples, 0, k)
                val lo = samples[(k * 0.005).toInt().coerceIn(0, k - 1)]
                val hi = samples[(k * 0.9985).toInt().coerceIn(0, k - 1)]
                val span = (hi - lo).coerceAtLeast(1e-5f)
                val pix = IntArray(tw * th)
                for (y in 0 until th) {
                    val sy = ((y + 0.5f) * sh / th).toInt().coerceIn(0, sh - 1)
                    for (x in 0 until tw) {
                        val sx = ((x + 0.5f) * sw / tw).toInt().coerceIn(0, sw - 1)
                        var g = ((lum[sy * sw + sx] - lo) / span).coerceIn(0f, 1f)
                        g = Math.pow(g.toDouble(), 0.62).toFloat()
                        val v = (g * 255f).toInt().coerceIn(0, 255)
                        pix[y * tw + x] = Color.rgb(v, v, (v * 0.96f).toInt().coerceIn(0, 255))
                    }
                }
                Bitmap.createBitmap(pix, tw, th, Bitmap.Config.ARGB_8888)
            }
        }.getOrNull()
    }
}
