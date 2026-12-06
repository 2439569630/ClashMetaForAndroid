package com.github.kr328.clash

import android.content.Intent
import androidx.core.content.pm.PackageInfoCompat
import com.github.kr328.clash.design.HelpDesign
import com.github.kr328.clash.design.update.ApkDownloader
import com.github.kr328.clash.update.UpdateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 关于页：检查更新 + 帮助链接。
 *
 * 页面渲染必须排在所有耗时操作之前。
 *
 * 之前这里先调了 Bridge.nativeCoreVersion() 去拿内核版本，而 Bridge 的 init 会
 * System.loadLibrary("bridge")——连带把 60 MB 的 libclash.so 和 Go 运行时加载进
 * UI 进程，再 nativeInit 一遍。这段时间窗口里没有任何内容，就是用户看到的"黑一下"。
 *
 * 现在改成：先 setContentDesign 让首帧出来，再在协程里做 IO 和网络。
 * 内核版本也不再显示——为了一个版本号把整个内核塞进 UI 进程不值得。
 */
class HelpActivity : BaseActivity<HelpDesign>() {
    private var updateFlow: UpdateFlow? = null

    override suspend fun main() {
        val scope = this

        // PackageManager 查询是内存缓存，开销可以忽略
        val versionName = packageManager.getPackageInfo(packageName, 0).versionName ?: "?"

        val design = HelpDesign(
            this,
            versionName,
            onCheckUpdate = { updateFlow?.start(manual = true) },
        ) {
            startActivity(Intent(Intent.ACTION_VIEW).setData(it))
        }

        // 先把页面挂上去，首帧立刻可见
        setContentDesign(design)

        updateFlow = UpdateFlow(this, uiStore, scope) { design.setUpdateSummary(it) }

        // 清残留是磁盘 IO，不能放在首帧之前
        launch(Dispatchers.IO) {
            val versionCode = PackageInfoCompat.getLongVersionCode(
                packageManager.getPackageInfo(packageName, 0)
            )

            ApkDownloader.cleanup(
                this@HelpActivity,
                uiStore.updateLatestCode.takeIf { it > versionCode },
            )
        }

        // 静默检查：命中 12 小时缓存就不联网，只按上次结果刷新摘要
        updateFlow?.start(manual = false)

        while (isActive) {
            events.receive()
        }
    }
}
