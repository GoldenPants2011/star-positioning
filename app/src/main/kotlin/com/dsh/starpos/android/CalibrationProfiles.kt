// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos.android

import android.content.Context
import com.dsh.starpos.field.ExtrinsicConfig
import com.dsh.starpos.field.StarVertical
import java.io.File

/**
 * 成对外参/星垂 profile：
 *  - 每个 profile 独立保存 extrinsic.json + star-vertical.json（星垂带该外参指纹）；
 *  - 切换时原子地把两者同时写入 active 文件，避免只换外参导致旧星垂被拒绝；
 *  - frozen=true 时禁止改写该 profile（星垂自动/手动写入、切换回写都拒绝）；
 *  - 新星垂可在未激活的新 profile 上拟合，验证通过后再切换。
 */
object CalibrationProfiles {
    const val DIR = "profiles"
    const val ACTIVE = "active.txt"

    data class Info(
        val id: String,
        val name: String,
        val note: String,
        val frozen: Boolean,
        val active: Boolean,
        val extrinsic: ExtrinsicConfig,
        val starVertical: StarVertical,
    )

    data class FitResult(
        val wrote: Boolean,
        val safe: Boolean,
        val text: String,
        val reasons: List<String>,
    )

    private fun root(filesDir: File) = File(filesDir, DIR)
    private fun dirOf(filesDir: File, id: String) = File(root(filesDir), id)
    private fun safeId(id: String) = id.matches(Regex("[A-Za-z0-9_.-]+"))

    fun ensureInitialized(context: Context) = ensureInitialized(context.filesDir)

    @Synchronized
    fun ensureInitialized(filesDir: File): Boolean {
        val root = root(filesDir)
        root.mkdirs()
        val activeFile = File(filesDir, ACTIVE)
        val currentActive = activeFile.takeIf { it.isFile }?.readText()?.trim().orEmpty()
        if (currentActive.isNotEmpty() && dirOf(filesDir, currentActive).isDirectory) {
            return false
        }
        val existing = root.listFiles { f -> f.isDirectory && File(f, ExtrinsicConfig.FILE).isFile } ?: emptyArray()
        if (existing.isNotEmpty()) {
            activeFile.writeText(existing.maxByOrNull { it.lastModified() }!!.name)
            return false
        }
        val ext = ExtrinsicConfig.load(File(filesDir, ExtrinsicConfig.FILE))
            ?: ExtrinsicConfig(0.0, 0.0, 0.0, "初始零外参", "default-zero")
        val rawSv = StarVertical.load(File(filesDir, DeviceParams.STAR_VERTICAL_FILE))
        val sv = if (rawSv != null && (rawSv.extrinsicFingerprint.isBlank() || rawSv.extrinsicFingerprint == ext.fingerprint()))
            StarVertical(rawSv.dtRad, rawSv.note, rawSv.source, ext.fingerprint())
        else StarVertical(doubleArrayOf(0.0, 0.0, 0.0), "profile 初始零星垂（待拟合）", "default-zero", ext.fingerprint())
        val id = "default"
        val d = dirOf(filesDir, id); d.mkdirs()
        File(d, ExtrinsicConfig.FILE).writeText(ext.toJson())
        File(d, DeviceParams.STAR_VERTICAL_FILE).writeText(sv.toJson())
        File(d, "name.txt").writeText("当前配置")
        File(d, "note.txt").writeText("启动时从 active 文件迁移")
        File(d, "frozen.txt").writeText("0")
        activeFile.writeText(id)
        return true
    }

    fun activeId(filesDir: File): String {
        ensureInitialized(filesDir)
        return File(filesDir, ACTIVE).readText().trim()
    }

    fun activeId(context: Context): String {
        ensureInitialized(context)
        return activeId(context.filesDir)
    }

    @Synchronized
    fun list(filesDir: File): List<Info> {
        ensureInitialized(filesDir)
        val active = activeId(filesDir)
        val dirs = root(filesDir).listFiles { f -> f.isDirectory && safeId(f.name) } ?: emptyArray()
        val out = ArrayList<Info>()
        for (d in dirs) {
            val ext = ExtrinsicConfig.load(File(d, ExtrinsicConfig.FILE)) ?: continue
            val svRaw = StarVertical.load(File(d, DeviceParams.STAR_VERTICAL_FILE)) ?: StarVertical.DEFAULT
            val sv = if (svRaw.extrinsicFingerprint.isBlank() || svRaw.extrinsicFingerprint == ext.fingerprint()) svRaw
                else StarVertical(doubleArrayOf(0.0, 0.0, 0.0), "旧星垂与当前外参不匹配，按零修正", "incompatible", ext.fingerprint())
            out.add(Info(
                id = d.name,
                name = File(d, "name.txt").takeIf { it.isFile }?.readText()?.trim()?.ifBlank { d.name } ?: d.name,
                note = File(d, "note.txt").takeIf { it.isFile }?.readText()?.trim().orEmpty(),
                frozen = File(d, "frozen.txt").takeIf { it.isFile }?.readText()?.trim() == "1",
                active = d.name == active,
                extrinsic = ext,
                starVertical = sv,
            ))
        }
        return out.sortedWith(compareByDescending<Info> { it.active }.thenBy { it.name })
    }

    fun list(context: Context): List<Info> {
        ensureInitialized(context)
        return list(context.filesDir)
    }

    @Synchronized
    fun createProfile(
        filesDir: File,
        name: String,
        extrinsic: ExtrinsicConfig,
        starVertical: StarVertical,
        note: String = "",
    ): String {
        ensureInitialized(filesDir)
        var id = "p" + System.currentTimeMillis().toString(36)
        var n = 0
        while (dirOf(filesDir, id).exists()) { id = "p" + System.currentTimeMillis().toString(36) + "_" + (++n) }
        val d = dirOf(filesDir, id); d.mkdirs()
        val sv = StarVertical(starVertical.dtRad, starVertical.note, starVertical.source, extrinsic.fingerprint())
        File(d, ExtrinsicConfig.FILE).writeText(extrinsic.toJson())
        File(d, DeviceParams.STAR_VERTICAL_FILE).writeText(sv.toJson())
        File(d, "name.txt").writeText(name.trim().ifBlank { id })
        File(d, "note.txt").writeText(note.trim())
        File(d, "frozen.txt").writeText("0")
        return id
    }

    fun createProfile(
        context: Context,
        name: String,
        extrinsic: ExtrinsicConfig,
        starVertical: StarVertical,
        note: String = "",
    ): String = createProfile(context.filesDir, name, extrinsic, starVertical, note)

    @Synchronized
    fun switchTo(context: Context, id: String): Boolean {
        ensureInitialized(context)
        return switchTo(context.filesDir, id)
    }

    @Synchronized
    fun switchTo(filesDir: File, id: String): Boolean {
        ensureInitialized(filesDir)
        if (!safeId(id)) return false
        val d = dirOf(filesDir, id)
        val ext = ExtrinsicConfig.load(File(d, ExtrinsicConfig.FILE)) ?: return false
        val sv = StarVertical.load(File(d, DeviceParams.STAR_VERTICAL_FILE)) ?: StarVertical.DEFAULT
        // 只能启用与目标外参指纹匹配的星垂
        if (!sv.extrinsicFingerprint.isBlank() && sv.extrinsicFingerprint != ext.fingerprint()) return false
        val stamped = StarVertical(sv.dtRad, sv.note, sv.source, ext.fingerprint())
        File(filesDir, ExtrinsicConfig.FILE).writeText(ext.toJson())
        File(filesDir, DeviceParams.STAR_VERTICAL_FILE).writeText(stamped.toJson())
        File(filesDir, ACTIVE).writeText(id)
        return true
    }

    @Synchronized
    fun setFrozen(context: Context, id: String, frozen: Boolean): Boolean {
        return setFrozen(context.filesDir, id, frozen)
    }

    @Synchronized
    fun setFrozen(filesDir: File, id: String, frozen: Boolean): Boolean {
        ensureInitialized(filesDir)
        val d = dirOf(filesDir, id)
        if (!d.isDirectory) return false
        File(d, "frozen.txt").writeText(if (frozen) "1" else "0")
        return true
    }

    fun isFrozen(filesDir: File, id: String): Boolean =
        File(dirOf(filesDir, id), "frozen.txt").takeIf { it.isFile }?.readText()?.trim() == "1"

    fun isActiveFrozen(context: Context): Boolean {
        ensureInitialized(context)
        return isFrozen(context.filesDir, activeId(context.filesDir))
    }

    /**
     * 一次性外部成对导入：用户把 extrinsic 与 star-vertical 放到外部私有目录的
     * profile-activate-extrinsic.json / profile-activate-star-vertical.json 后重启 App；
     * 校验星垂指纹与目标外参一致，创建新 profile 并成对切为 active，成功后改名 .applied。
     */
    @Synchronized
    fun importExternalPairIfPresent(context: Context): String? {
        ensureInitialized(context)
        val dir = context.getExternalFilesDir(null) ?: return null
        val ef = File(dir, "profile-activate-extrinsic.json")
        val sf = File(dir, "profile-activate-star-vertical.json")
        if (!ef.isFile || !sf.isFile) return null
        val ext = runCatching { ExtrinsicConfig.load(ef) }.getOrNull() ?: return null
        val sv = runCatching { StarVertical.load(sf) }.getOrNull() ?: return null
        if (!sv.extrinsicFingerprint.isBlank() && sv.extrinsicFingerprint != ext.fingerprint()) return null
        val id = createProfile(
            context, "垂线外参 %.3f°".format(ext.angleDeg), ext, sv,
            "外部成对导入（extrinsic + star-vertical）",
        )
        if (!switchTo(context, id)) return null
        runCatching { ef.renameTo(File(dir, ef.name + ".applied")) }
        runCatching { sf.renameTo(File(dir, sf.name + ".applied")) }
        return id
    }

    /** 把 active 文件同步回 active profile；frozen 时拒绝覆盖 profile。 */
    @Synchronized
    fun syncActiveFromFiles(context: Context): Boolean = syncActiveFromFiles(context.filesDir)

    @Synchronized
    fun syncActiveFromFiles(filesDir: File): Boolean {
        ensureInitialized(filesDir)
        val id = activeId(filesDir)
        if (isFrozen(filesDir, id)) return false
        val ext = ExtrinsicConfig.load(File(filesDir, ExtrinsicConfig.FILE)) ?: return false
        val sv = StarVertical.load(File(filesDir, DeviceParams.STAR_VERTICAL_FILE)) ?: return false
        val d = dirOf(filesDir, id); d.mkdirs()
        File(d, ExtrinsicConfig.FILE).writeText(ext.toJson())
        File(d, DeviceParams.STAR_VERTICAL_FILE).writeText(sv.toJson())
        return true
    }

    @Synchronized
    fun saveStarVertical(context: Context, id: String, vertical: StarVertical): Boolean {
        return saveStarVertical(context.filesDir, id, vertical)
    }

    @Synchronized
    fun saveStarVertical(filesDir: File, id: String, vertical: StarVertical): Boolean {
        ensureInitialized(filesDir)
        val d = dirOf(filesDir, id)
        if (!d.isDirectory || isFrozen(filesDir, id)) return false
        val ext = ExtrinsicConfig.load(File(d, ExtrinsicConfig.FILE)) ?: return false
        val stamped = StarVertical(vertical.dtRad, vertical.note, vertical.source, ext.fingerprint())
        File(d, DeviceParams.STAR_VERTICAL_FILE).writeText(stamped.toJson())
        if (id == activeId(filesDir)) {
            File(filesDir, DeviceParams.STAR_VERTICAL_FILE).writeText(stamped.toJson())
        }
        return true
    }

    /**
     * 在指定 profile 的新外参下拟合并评估星垂：基线是该 profile 当前星垂（对新 profile 即0星垂），
     * 通过星图RMS安全闸 + 位置误差安全闸（或 force）后写入该 profile；不自动切换 active。
     */
    fun fitStarVertical(
        context: Context,
        id: String,
        packages: List<File>,
        force: Boolean = false,
    ): FitResult {
        ensureInitialized(context)
        val info = list(context).firstOrNull { it.id == id } ?: return FitResult(false, false, "profile 不存在", listOf("profile 不存在"))
        if (info.frozen) return FitResult(false, false, "profile 已冻结，禁止写入星垂", listOf("已冻结"))
        val ext = info.extrinsic
        val current = info.starVertical
        val evalCur = StarVerticalTool.evaluate(context, packages, current, ext)
        val fit = StarVerticalTool.fitWith(context, packages, ext, current)
            ?: return FitResult(false, false, "星垂拟合失败：有效帧不足（需≥5帧）", listOf("有效帧不足"))
        val evalCand = StarVerticalTool.evaluate(context, packages, fit.vertical, ext)
        val perPackage = ArrayList<Triple<String, Double, Double>>()
        for (zip in packages) {
            val cur = runCatching { StarVerticalTool.evaluate(context, listOf(zip), current, ext) }.getOrNull()
            val cand = runCatching { StarVerticalTool.evaluate(context, listOf(zip), fit.vertical, ext) }.getOrNull()
            if (cur != null && cand != null) perPackage.add(Triple(zip.name, cur.medianWithKm, cand.medianWithKm))
        }
        val posReasons = StarVerticalTool.positionReasons(evalCur, evalCand, perPackage)
        val reasons = fit.reasons + posReasons
        val allowed = (fit.safe && posReasons.isEmpty()) || force
        val wrote = allowed && saveStarVertical(context, id, fit.vertical)
        val action = when {
            wrote && force -> "已强制写入该 profile"
            wrote -> "通过安全闸并写入该 profile"
            fit.safe && posReasons.isNotEmpty() -> "未写入：位置误差安全闸未通过"
            allowed -> "允许写入但写文件失败"
            else -> "未写入：安全闸未通过"
        }
        val text = buildString {
            append("数据来源：").append(packages.joinToString("、") { it.name.removeSuffix(".zip") }).append('\n')
            append("包 ${evalCur.packages} · 帧 ${evalCur.frames} · 会话 ${fit.sessions}\n")
            append("当前星垂 %.3f° → 中位 %.1f km / 均值 %.1f km\n".format(current.magnitudeDeg, evalCur.medianWithKm, evalCur.meanWithKm))
            append("候选星垂 %.3f° → 中位 %.1f km / 均值 %.1f km（星图天顶 RMS %.3f° / 修正前 %.3f°）\n".format(
                fit.vertical.magnitudeDeg, evalCand.medianWithKm, evalCand.meanWithKm, fit.rmsDeg, fit.beforeRmsDeg))
            append("逐包中位：").append(perPackage.joinToString("；") { "${it.first.removeSuffix(".zip")} %.1f→%.1f km".format(it.second, it.third) }).append('\n')
            append("安全闸：").append(if (reasons.isEmpty()) "通过" else reasons.joinToString("；")).append('\n')
            append("动作：").append(action)
        }
        return FitResult(wrote, reasons.isEmpty(), text, reasons)
    }
}
