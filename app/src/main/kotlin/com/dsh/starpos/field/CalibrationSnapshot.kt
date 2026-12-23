// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos.field

/**
 * 采集时随包保存的校准快照。
 *
 * 目的：数据包换到另一台终端解算时，不依赖目标终端 private 目录里的
 * extrinsic.json / star-vertical.json / accel-bias.json。
 *
 * 原始帧/IMU/GNSS 不被修改；这里只是“分析该包时使用的设备参数”记录。
 */
class CalibrationSnapshot(
    val capturedAtUtcMs: Long,
    val extrinsic: ExtrinsicConfig?,
    val starVertical: StarVertical?,
    val accelBiasMg: DoubleArray? = null,
    val accelMap: DoubleArray? = null,
    val catalogLabel: String? = null,
    val note: String = "",
) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "schema" to 1,
        "captured_at_utc_ms" to capturedAtUtcMs,
        "extrinsic" to extrinsic?.let { e ->
            linkedMapOf(
                "rx" to e.rx,
                "ry" to e.ry,
                "rz" to e.rz,
                "note" to e.note,
                "source" to e.source,
                "m" to e.m?.toList(),
                "fingerprint" to e.fingerprint(),
            )
        },
        "star_vertical" to starVertical?.let { s ->
            linkedMapOf(
                "dt_deg" to listOf(
                    Math.toDegrees(s.dtRad[0]),
                    Math.toDegrees(s.dtRad[1]),
                    Math.toDegrees(s.dtRad[2]),
                ),
                "note" to s.note,
                "source" to s.source,
                "extrinsic_fingerprint" to s.extrinsicFingerprint,
                "magnitude_deg" to s.magnitudeDeg,
            )
        },
        "accel_bias_mg" to accelBiasMg?.toList(),
        "accel_map" to accelMap?.toList(),
        "catalog_label" to catalogLabel,
        "note" to note,
    )

    companion object {
        fun fromMap(m: Map<String, Any?>): CalibrationSnapshot? {
            if (m.isEmpty()) return null
            val eMap = m["extrinsic"]?.asMapOrNull()
            val extrinsic = eMap?.let { e ->
                val mm = (e["m"] as? List<*>)?.mapNotNull { (it as? Number)?.toDouble() }
                    ?.takeIf { it.size == 9 }?.toDoubleArray()
                ExtrinsicConfig(
                    rx = e.num("rx", 0.0),
                    ry = e.num("ry", 0.0),
                    rz = e.num("rz", 0.0),
                    note = e.str("note", ""),
                    source = e.str("source", "snapshot"),
                    m = mm,
                )
            }
            val sMap = m["star_vertical"]?.asMapOrNull()
            val sv = sMap?.let { s ->
                val deg = (s["dt_deg"] as? List<*>)?.mapNotNull { (it as? Number)?.toDouble() }
                    ?.takeIf { it.size == 3 } ?: return@let null
                StarVertical(
                    dtRad = doubleArrayOf(
                        Math.toRadians(deg[0]), Math.toRadians(deg[1]), Math.toRadians(deg[2]),
                    ),
                    note = s.str("note", ""),
                    source = s.str("source", "snapshot"),
                    extrinsicFingerprint = s.str("extrinsic_fingerprint", ""),
                )
            }
            val bias = (m["accel_bias_mg"] as? List<*>)?.mapNotNull { (it as? Number)?.toDouble() }
                ?.takeIf { it.size == 3 }?.toDoubleArray()
            val map = (m["accel_map"] as? List<*>)?.mapNotNull { (it as? Number)?.toDouble() }
                ?.takeIf { it.size == 9 }?.toDoubleArray()
            return CalibrationSnapshot(
                capturedAtUtcMs = m.long("captured_at_utc_ms", 0L),
                extrinsic = extrinsic,
                starVertical = sv,
                accelBiasMg = bias,
                accelMap = map,
                catalogLabel = m.str("catalog_label", "").ifBlank { null },
                note = m.str("note", ""),
            )
        }
    }
}
