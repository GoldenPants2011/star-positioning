// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos.android

import android.content.Context
import com.dsh.starpos.field.ExtrinsicConfig
import java.io.File

/**
 * 室内铅垂线结果只保存为“候选外参 + 独立备注”，不覆盖当前 active extrinsic。
 * 切换外参时必须连同星垂一起切换/重拟（星垂文件带旧外参指纹）。
 */
object PlumbCalibrationStore {
    const val CANDIDATE_FILE = "extrinsic-plumb-candidate.json"

    fun saveCandidate(context: Context, cfg: ExtrinsicConfig): File? = runCatching {
        val f = File(context.filesDir, CANDIDATE_FILE)
        f.writeText(cfg.toJson())
        context.getExternalFilesDir(null)?.let { dir ->
            runCatching { File(dir, CANDIDATE_FILE).writeText(cfg.toJson()) }
        }
        f
    }.getOrNull()

    fun loadCandidate(context: Context): ExtrinsicConfig? =
        ExtrinsicConfig.load(File(context.filesDir, CANDIDATE_FILE))
            ?: context.getExternalFilesDir(null)?.let { ExtrinsicConfig.load(File(it, CANDIDATE_FILE)) }
}
