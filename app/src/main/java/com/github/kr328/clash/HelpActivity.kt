package com.github.kr328.clash

import android.content.Intent
import androidx.core.content.pm.PackageInfoCompat
import com.github.kr328.clash.core.bridge.Bridge
import com.github.kr328.clash.design.HelpDesign
import com.github.kr328.clash.design.update.ApkDownloader
import com.github.kr328.clash.update.UpdateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * 关于页：应用版本、内核版本、检查更新，以及原有的帮助链接。
 *
 * 以前这里是「帮助」页，而「关于」只是一个显示版号的弹窗。两者信息高度重叠，
 * 合并成一页后既有了放更新的位置，也少了一层菜单。
 */
class HelpActivity : BaseActivity<HelpDesign>() {
    private var updateFlow: UpdateFlow? = null

    override suspend fun main() {
        val scope = this

        val packageInfo = packageManager.getPackageInfo(packageName, 0)
        val versionName = packageInfo.versionName ?: "?"
        val versionCode = PackageInfoCompat.getLongVersionCode(packageInfo)

        val coreVersion = withContext(Dispatchers.IO) {
            runCatching { Bridge.nativeCoreVersion().replace("_", "-") }.getOrDefault("?")
        }

        // 清掉过期下载残留，只保留比当前版本新的那一份
        ApkDownloader.cleanup(this, uiStore.updateLatestCode.takeIf { it > versionCode })

        val design = HelpDesign(
            this,
            versionName,
            coreVersion,
            onCheckUpdate = { updateFlow?.start(manual = true) },
        ) {
            startActivity(Intent(Intent.ACTION_VIEW).setData(it))
        }

        setContentDesign(design)

        updateFlow = UpdateFlow(this, uiStore, scope) { design.setUpdateSummary(it) }

        // 静默检查：命中 12 小时缓存就不联网，只按上次结果刷新摘要
        updateFlow?.start(manual = false)

        while (isActive) {
            events.receive()
        }
    }
}
