package com.github.kr328.clash.common.constants

import android.content.ComponentName
import com.github.kr328.clash.common.util.packageName

object Components {
    private const val componentsPackageName = "com.github.kr328.clash"

    val MAIN_ACTIVITY = ComponentName(packageName, "$componentsPackageName.MainActivity")
    val PROPERTIES_ACTIVITY = ComponentName(packageName, "$componentsPackageName.PropertiesActivity")

    /**
     * 外部控制入口。通知上的"停止/启动"按钮通过它触发，
     * 它支持 START_CLASH / STOP_CLASH / TOGGLE_CLASH 三个 action。
     */
    val EXTERNAL_CONTROL_ACTIVITY =
        ComponentName(packageName, "$componentsPackageName.ExternalControlActivity")
}