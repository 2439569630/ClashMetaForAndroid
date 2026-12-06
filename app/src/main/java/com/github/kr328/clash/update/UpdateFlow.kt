package com.github.kr328.clash.update

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.pm.PackageInfoCompat
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.store.UiStore
import com.github.kr328.clash.design.update.ApkDownloader
import com.github.kr328.clash.design.update.UpdateChecker
import com.github.kr328.clash.design.update.UpdateInfo
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

/**
 * 版本检查 → 提示 → 下载 → 安装 的完整流程。
 *
 * 全部依赖 GitHub：Releases API 拿版本和更新日志，Release 资产直链下 APK，
 * digest 字段拿 sha256 做校验。没有任何自建服务端。
 */
class UpdateFlow(
    private val context: Context,
    private val uiStore: UiStore,
    private val scope: CoroutineScope,
    private val onSummary: (String) -> Unit,
) {
    private var job: Job? = null

    val busy: Boolean
        get() = job?.isActive == true

    /** @param manual 手动点「检查更新」时为 true，允许弹窗；静默检查只更新摘要 */
    fun start(manual: Boolean) {
        if (busy) return

        job = scope.launch {
            try {
                val (currentName, currentCode) = currentVersion()

                if (manual) {
                    onSummary(context.getString(R.string.update_checking))
                } else if (System.currentTimeMillis() - uiStore.updateCheckedAt < CACHE_WINDOW_MS) {
                    // 静默模式命中缓存：不联网，只按上次结果刷新摘要
                    refreshSummary(currentName, currentCode)
                    return@launch
                }

                val latest = try {
                    UpdateChecker.fetchLatest()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("检查更新失败", e)

                    // 失败也记时间戳：静默检查据此退避，避免每次进页面都重试，
                    // 把本来就紧张的配额或带宽耗在无效请求上。
                    // 手动检查不受缓存限制，随时可以重试。
                    uiStore.updateCheckedAt = System.currentTimeMillis()

                    onSummary(context.getString(R.string.update_current_version, currentName))

                    if (manual) {
                        toast(context.getString(R.string.update_check_failed, e.message ?: "网络不可用"))
                    }

                    return@launch
                }

                // 记录检查时间与结果，供静默模式复用
                uiStore.updateCheckedAt = System.currentTimeMillis()
                uiStore.updateLatestCode = latest.versionCode
                uiStore.updateLatestName = latest.versionName

                val hasNew = latest.versionCode > 0 && latest.versionCode > currentCode

                refreshSummary(currentName, currentCode)

                if (!hasNew) {
                    if (manual) toast(context.getString(R.string.update_is_latest, currentName))
                    return@launch
                }

                if (!manual) return@launch  // 静默模式只更新摘要，不弹窗

                if (!confirmDownload(latest)) return@launch

                val apk = downloadWithProgress(latest) ?: return@launch

                if (!UpdateInstaller.canInstall(context)) {
                    toast(context.getString(R.string.update_need_permission))
                    UpdateInstaller.requestInstallPermission(context)
                    return@launch
                }

                UpdateInstaller.install(context, apk)
            } finally {
                refreshSummary(currentVersion().first, currentVersion().second)
            }
        }
    }

    fun cancel() {
        job?.cancel()
    }

    private fun refreshSummary(currentName: String, currentCode: Long) {
        val code = uiStore.updateLatestCode
        val name = uiStore.updateLatestName

        val text = if (code > currentCode && name.isNotEmpty())
            context.getString(R.string.update_new_available, name)
        else
            context.getString(R.string.update_current_version, currentName)

        onSummary(text)
    }

    private fun currentVersion(): Pair<String, Long> {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)

        return (info.versionName ?: "?") to PackageInfoCompat.getLongVersionCode(info)
    }

    /** 弹窗展示版本号和更新日志，返回用户是否点了「下载并安装」。 */
    private suspend fun confirmDownload(info: UpdateInfo): Boolean =
        suspendCancellableCoroutine { continuation ->
            val notes = info.notes.ifBlank { context.getString(R.string.update_no_notes) }

            val dialog = MaterialAlertDialogBuilder(context)
                .setTitle(context.getString(R.string.update_available_title, info.versionName))
                .setMessage(notes)
                .setPositiveButton(R.string.update_download) { _, _ ->
                    if (continuation.isActive) continuation.resume(true)
                }
                .setNegativeButton(R.string.update_later) { _, _ ->
                    if (continuation.isActive) continuation.resume(false)
                }
                .setCancelable(true)
                .setOnCancelListener {
                    if (continuation.isActive) continuation.resume(false)
                }
                .create()

            continuation.invokeOnCancellation { dialog.dismiss() }

            dialog.show()
        }

    /** 下载并显示进度；用户点「取消」时协程被取消，半成品保留供下次续传。 */
    private suspend fun downloadWithProgress(info: UpdateInfo): File? =
        withContext(Dispatchers.Main) {
            val mainHandler = Handler(Looper.getMainLooper())

            val status = TextView(context)
            val bar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                isIndeterminate = true
            }

            val container = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL

                val padding = (24 * resources.displayMetrics.density).toInt()

                setPadding(padding, padding / 2, padding, 0)

                addView(
                    status,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ),
                )
                addView(
                    bar,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ),
                )
            }

            status.text = context.getString(R.string.update_preparing)

            val cancelled = AtomicBoolean(false)
            val lastPercent = AtomicInteger(-1)

            val dialog = MaterialAlertDialogBuilder(context)
                .setTitle(R.string.update_downloading_title)
                .setView(container)
                .setCancelable(false)
                .setNegativeButton(R.string.cancel) { _, _ ->
                    cancelled.set(true)
                    cancel()
                }
                .create()

            dialog.show()

            try {
                ApkDownloader.download(context, info) { downloaded, total ->
                    if (cancelled.get()) return@download

                    // 百分比没变化就不刷 UI，避免每 64KB 就重排一次
                    val percent = if (total > 0) (downloaded * 100 / total).toInt() else -1

                    if (percent >= 0 && lastPercent.getAndSet(percent) == percent) return@download

                    mainHandler.post {
                        if (cancelled.get()) return@post

                        if (total > 0) {
                            bar.isIndeterminate = false
                            bar.progress = percent
                            status.text = context.getString(
                                R.string.update_progress,
                                formatSize(downloaded),
                                formatSize(total),
                            )
                        } else {
                            status.text = context.getString(
                                R.string.update_progress_unknown,
                                formatSize(downloaded),
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                toast(context.getString(R.string.update_download_cancelled))
                throw e
            } catch (e: Exception) {
                Log.w("下载更新失败", e)
                toast(context.getString(R.string.update_download_failed, e.message ?: ""))
                return@withContext null
            } finally {
                dialog.dismiss()
            }

            return@withContext ApkDownloader.apkFile(context, info.versionCode)
        }

    private fun formatSize(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"

        var value = bytes.toDouble()
        var unit = "B"

        for (next in listOf("KB", "MB", "GB")) {
            value /= 1024.0
            unit = next

            if (value < 1024.0) break
        }

        return String.format(java.util.Locale.US, "%.1f %s", value, unit)
    }

    private fun toast(text: String) {
        with(context) {
            Toast.makeText(this, text, Toast.LENGTH_LONG).show()
        }
    }

    companion object {
        /** 静默检查的节流窗口。GitHub 未认证限流是 60 次/小时，12 小时一次绰绰有余。 */
        private const val CACHE_WINDOW_MS = 12 * 60 * 60 * 1000L
    }
}
