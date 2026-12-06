package com.github.kr328.clash

import android.content.ComponentName
import android.content.pm.PackageManager
import androidx.core.content.pm.PackageInfoCompat
import com.github.kr328.clash.common.util.componentName
import com.github.kr328.clash.design.AppSettingsDesign
import com.github.kr328.clash.design.model.Behavior
import com.github.kr328.clash.design.store.UiStore.Companion.mainActivityAlias
import com.github.kr328.clash.design.update.ApkDownloader
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.update.UpdateFlow
import com.github.kr328.clash.util.ApplicationObserver
import kotlinx.coroutines.isActive
import kotlinx.coroutines.selects.select

class AppSettingsActivity : BaseActivity<AppSettingsDesign>(), Behavior {
    private var updateFlow: UpdateFlow? = null

    override suspend fun main() {
        val scope = this

        val packageInfo = packageManager.getPackageInfo(packageName, 0)
        val versionName = packageInfo.versionName ?: "?"
        val versionCode = PackageInfoCompat.getLongVersionCode(packageInfo)

        // 启动时清掉过期的下载残留：只保留"比当前版本新"的那一份，
        // 已装过的、旧版本的半成品全部删掉，避免 cacheDir 越攒越大。
        ApkDownloader.cleanup(this, uiStore.updateLatestCode.takeIf { it > versionCode })

        val design = AppSettingsDesign(
            this,
            uiStore,
            ServiceStore(this),
            this,
            clashRunning,
            ::onHideIconChange,
            versionName,
        ) {
            updateFlow?.start(manual = true)
        }

        setContentDesign(design)

        updateFlow = UpdateFlow(this, uiStore, scope) { design.setUpdateSummary(it) }

        // 静默检查：命中 12 小时缓存则不联网，只按上次结果刷新摘要；
        // 发现新版本也只改摘要文字，不弹窗打扰。
        updateFlow?.start(manual = false)

        while (isActive) {
            select<Unit> {
                events.onReceive {
                    when (it) {
                        Event.ClashStart, Event.ClashStop, Event.ServiceRecreated ->
                            recreate()
                        else -> Unit
                    }
                }
                design.requests.onReceive {
                    ApplicationObserver.createdActivities.forEach {
                        it.recreate()
                    }
                }
            }
        }
    }

    override var autoRestart: Boolean
        get() {
            val status = packageManager.getComponentEnabledSetting(
                RestartReceiver::class.componentName
            )

            return status == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        }
        set(value) {
            val status = if (value)
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            else
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED

            packageManager.setComponentEnabledSetting(
                RestartReceiver::class.componentName,
                status,
                PackageManager.DONT_KILL_APP,
            )
        }

    private fun onHideIconChange(hide: Boolean) {
        val newState = if (hide) {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        }
        packageManager.setComponentEnabledSetting(
            mainActivityAlias,
            newState,
            PackageManager.DONT_KILL_APP
        )
    }
}
