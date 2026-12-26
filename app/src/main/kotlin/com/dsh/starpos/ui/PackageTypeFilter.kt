// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 会话/解算页的数据包类型筛选：并列图标、可多重勾选。 */
data class PackageTypeOption(val key: String, val glyph: String, val label: String, val color: Color)

val PACKAGE_TYPE_OPTIONS = listOf(
    PackageTypeOption("star", "★", "星光", Color(0xFFFFD246)),
    PackageTypeOption("sun", "☀", "太阳", Color(0xFFFFB020)),
    PackageTypeOption("moon", "☾", "月亮", Color(0xFF8CCBFF)),
    PackageTypeOption("ext", "⚙", "外参", Color(0xFFC896FF)),
    PackageTypeOption("cal", "▦", "标定", Color(0xFF57D39B)),
    PackageTypeOption("legacy", "○", "旧版", Color(0xFF9AA5B8)),
)

val PACKAGE_TYPE_KEYS: Set<String> = PACKAGE_TYPE_OPTIONS.map { it.key }.toSet()

fun packageTypeLabel(kind: String): String = PACKAGE_TYPE_OPTIONS.firstOrNull { it.key == kind }?.label ?: kind

@Composable
fun PackageTypeFilterRow(
    selected: Set<String>,
    onToggle: (String) -> Unit,
    onSelectAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PACKAGE_TYPE_OPTIONS.forEach { opt ->
            val on = opt.key in selected
            Column(
                Modifier.width(44.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (on) opt.color.copy(alpha = 0.16f) else Color(0xFF101827))
                    .border(1.dp, if (on) opt.color else Color(0xFF26354D), RoundedCornerShape(8.dp))
                    .clickable { onToggle(opt.key) }
                    .padding(top = 5.dp, bottom = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // 小方框作为多选标记（避免依赖可能缺失的特殊勾选字形）
                    Box(
                        Modifier.size(9.dp).clip(RoundedCornerShape(2.dp))
                            .background(if (on) opt.color else Color(0xFF0B1320))
                            .border(1.dp, if (on) opt.color else Color(0xFF43536B), RoundedCornerShape(2.dp)),
                    )
                    Spacer(Modifier.width(3.dp))
                    Text(opt.glyph, color = if (on) opt.color else Color(0xFF6E7B90), fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(1.dp))
                Text(opt.label, color = if (on) AppText else AppDim, fontSize = 9.sp, maxLines = 1)
            }
        }
        Text(
            "全选",
            color = AppAccent,
            fontSize = 10.sp,
            modifier = Modifier.clickable { onSelectAll() }.padding(horizontal = 3.dp, vertical = 8.dp),
        )
    }
}
