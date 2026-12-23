// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.dsh.starpos.android.DiagLog
import com.dsh.starpos.ui.StarPosApp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DiagLog.init(this)
        DiagLog.i("App", "MainActivity.onCreate")
        com.dsh.starpos.android.DeviceParams.ensureInitialized(this)
        com.dsh.starpos.android.AccelBiasStore.loadAndApply(this)
        com.dsh.starpos.android.CalibrationProfiles.importExternalPairIfPresent(this)
        // DE440s 随 APK 内置：启动时自动校验/安装，无需用户选择；失败则由 provider 回退旧模型。
        com.dsh.starpos.android.EphemerisAvailability.ensureInstalled(this)
        setContent { StarPosApp() }
    }

    override fun onStop() {
        super.onStop()
        // 进后台/切走时刷盘；0.9.133 起 DiagLog 每条也立即 flush。
        DiagLog.flush()
    }
}
