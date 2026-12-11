package com.github.kr328.clash

import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.design.R
import com.github.kr328.clash.core.model.Proxy
import com.github.kr328.clash.core.model.ProxySort
import com.github.kr328.clash.design.ProxyDesign
import com.github.kr328.clash.design.model.ProxyState
import com.github.kr328.clash.design.ui.ToastDuration
import com.github.kr328.clash.util.withClash
import kotlinx.coroutines.CancellationException
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

class ProxyActivity : BaseActivity<ProxyDesign>() {
    override suspend fun main() {
        val mode = withClash { queryOverride(Clash.OverrideSlot.Session).mode }
        val names = withClash { queryProxyGroupNames(uiStore.proxyExcludeNotSelectable) }
        val states = List(names.size) { ProxyState("?") }
        val unorderedStates = names.indices.map { names[it] to states[it] }.toMap()
        val reloadLock = Semaphore(10)

        val design = ProxyDesign(
            this,
            mode,
            names,
            uiStore
        )

        setContentDesign(design)

        design.requests.send(ProxyDesign.Request.ReloadAll)

        while (isActive) {
            select<Unit> {
                events.onReceive {
                    when (it) {
                        Event.ProfileLoaded -> {
                            val newNames = withClash {
                                queryProxyGroupNames(uiStore.proxyExcludeNotSelectable)
                            }

                            if (newNames != names) {
                                startActivity(ProxyActivity::class.intent)

                                finish()
                            }
                        }
                        else -> Unit
                    }
                }
                design.requests.onReceive {
                    when (it) {
                        ProxyDesign.Request.ReLaunch -> {
                            startActivity(ProxyActivity::class.intent)

                            finish()
                        }
                        ProxyDesign.Request.ReloadAll -> {
                            names.indices.forEach { idx ->
                                design.requests.trySend(ProxyDesign.Request.Reload(idx))
                            }
                        }
                        is ProxyDesign.Request.Reload -> {
                            launch {
                                val group = reloadLock.withPermit {
                                    withClash {
                                        queryProxyGroup(names[it.index], uiStore.proxySort)
                                    }
                                }
                                val state = states[it.index]

                                state.now = group.now

                                design.updateGroup(
                                    it.index,
                                    group.proxies,
                                    group.type == "Selector",
                                    state,
                                    unorderedStates
                                )
                            }
                        }
                        is ProxyDesign.Request.Select -> {
                            withClash {
                                patchSelector(names[it.index], it.name)

                                states[it.index].now = it.name
                            }

                            design.requestRedrawVisible()
                        }
                        is ProxyDesign.Request.UrlTest -> {
                            launch {
                                val groupName = names[it.index]

                                // 健康检查本身是挂起调用，放到独立协程里跑，
                                // 这样主流程可以同时轮询中间结果，逐个刷新界面。
                                val checking = launch {
                                    try {
                                        withClash {
                                            healthCheck(groupName)
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        Log.w("Health check for $groupName failed", e)
                                    }
                                }

                                try {
                                    // mihomo 每测完一个节点就把延迟写回，
                                    // 所以这里能读到渐进的结果，而不是等全部结束。
                                    while (checking.isActive) {
                                        val group = withClash {
                                            queryProxyGroup(groupName, ProxySort.Default)
                                        }

                                        val delays = group.proxies
                                            .filter { proxy -> !proxy.isGroup }
                                            .associate { proxy -> proxy.name to proxy.delay }

                                        design.updateDelays(it.index, delays)

                                        delay(120)
                                    }
                                } finally {
                                    design.requests.send(ProxyDesign.Request.Reload(it.index))
                                }
                            }
                        }
                        is ProxyDesign.Request.BandwidthTest -> {
                            launch {
                                val groupName = it.name.ifEmpty { names.firstOrNull() ?: "" }
                                if (groupName.isEmpty()) return@launch

                                design.showToast(
                                    getString(R.string.bandwidth_testing),
                                    ToastDuration.Short
                                )

                                try {
                                    val result = withClash { bandwidthTest(groupName) }
                                    if (result.success) {
                                        val speed = formatSpeed(result.bps)
                                        val used = formatBytes(result.bytes)
                                        design.showToast(
                                            getString(
                                                R.string.bandwidth_result,
                                                result.node,
                                                used,
                                                result.elapsedMs,
                                                speed
                                            ),
                                            ToastDuration.Long
                                        )
                                    } else {
                                        design.showToast(
                                            getString(
                                                R.string.bandwidth_test_failed,
                                                result.error ?: "unknown error"
                                            ),
                                            ToastDuration.Long
                                        )
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    Log.w("Bandwidth test failed", e)
                                    design.showToast(
                                        getString(R.string.bandwidth_test_failed, e.message ?: "unknown error"),
                                        ToastDuration.Long
                                    )
                                }
                            }
                        }
                        is ProxyDesign.Request.PatchMode -> {
                            design.showModeSwitchTips()

                            withClash {
                                val o = queryOverride(Clash.OverrideSlot.Session)

                                o.mode = it.mode

                                patchOverride(Clash.OverrideSlot.Session, o)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatSpeed(bps: Double): String {
    return when {
        bps >= 1_000_000 -> String.format(Locale.getDefault(), "%.2f MB/s", bps / 1_000_000.0)
        bps >= 1_000 -> String.format(Locale.getDefault(), "%.0f KB/s", bps / 1_000.0)
        else -> String.format(Locale.getDefault(), "%.0f B/s", bps)
    }
}

private fun formatBytes(bytes: Long): String {
    return when {
        bytes >= 1_000_000 -> String.format(Locale.getDefault(), "%.2f MB", bytes / 1_000_000.0)
        bytes >= 1_000 -> String.format(Locale.getDefault(), "%.0f KB", bytes / 1_000.0)
        else -> "$bytes B"
    }
}