package com.github.kr328.clash.service.clash.module

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.getSystemService
import com.github.kr328.clash.common.compat.getColorCompat
import com.github.kr328.clash.common.compat.pendingIntentFlags
import com.github.kr328.clash.common.compat.startForegroundCompat
import com.github.kr328.clash.common.constants.Components
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.common.util.ticker
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.ProxySort
import com.github.kr328.clash.service.R
import com.github.kr328.clash.service.StatusProvider
import com.github.kr328.clash.service.store.ServiceStore
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import java.util.Locale
import java.util.concurrent.TimeUnit

class DynamicNotificationModule(service: Service) : Module<Unit>(service) {
    private val builder = NotificationCompat.Builder(service, StaticNotificationModule.CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_logo_service)
        .setOngoing(true)
        .setColor(service.getColorCompat(R.color.color_clash))
        .setOnlyAlertOnce(true)
        .setShowWhen(false)
        .setContentTitle("Not Selected")
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        // 代理是"用户主动开启、有明确起止"的持续活动，归类为传输类，
        // 系统判定能否提升为实时更新时会参考这个分类。
        .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
        // 请求提升为 Android 16 的实时更新（Live Updates）。
        // 是否真的请求由设置里的"上岛通知"开关决定，在 update() 里动态写入 extras，
        // 这样开关改完不用重启服务，下一秒就生效。
        .setContentIntent(
            PendingIntent.getActivity(
                service,
                R.id.nf_clash_status,
                Intent().setComponent(Components.MAIN_ACTIVITY)
                    .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                pendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT)
            )
        )
        // 展开卡片上的"停止"按钮。走外部控制入口，和桌面快捷方式用的是同一条链路。
        .addAction(
            R.drawable.ic_logo_service,
            service.getString(R.string.clash_action_stop),
            PendingIntent.getActivity(
                service,
                R.id.nf_clash_status + 1,
                Intent()
                    .setComponent(Components.EXTERNAL_CONTROL_ACTIVITY)
                    .setAction(Intents.ACTION_STOP_CLASH),
                pendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT)
            )
        )

    private val notificationManager = NotificationManagerCompat.from(service)

    private val store = ServiceStore(service)

    private var promotionChecked = false

    /**
     * 当前配置名。只作为展开后的次要信息，不再占 contentTitle，
     * 因为 contentTitle 会直接显示在状态栏胶囊上，必须是实时变化的。
     */
    @Volatile
    private var profileName: String = StatusProvider.currentProfile ?: "Not selected"

    /**
     * 当前选中的节点（名称 + 延迟）。
     *
     * 查询要过 JNI 再解析 JSON，比读流量贵得多，所以按固定间隔刷新，
     * 不跟着每秒的速度刷新一起走。节点本来也不会每秒变。
     */
    @Volatile
    private var currentNode: Pair<String, Int>? = null

    private var lastNodeQueryAt = 0L

    private fun refreshNodeIfNeeded() {
        val now = System.currentTimeMillis()

        // 还没拿到节点时快速重试：刚启动那会儿配置可能还没加载完，
        // 一次查不到就干等 10 秒，通知上会缺一行。
        val interval = if (currentNode == null) NODE_RETRY_INTERVAL_MS else NODE_QUERY_INTERVAL_MS

        if (now - lastNodeQueryAt < interval) return

        lastNodeQueryAt = now

        currentNode = runCatching {
            for (groupName in Clash.queryGroupNames(true)) {
                val group = Clash.queryGroup(groupName, ProxySort.Default)

                if (group.now.isNotEmpty()) {
                    val delay = group.proxies.firstOrNull { it.name == group.now }?.delay ?: 0

                    return@runCatching group.now to delay
                }
            }

            null
        }.getOrNull()
    }

    private fun checkPromotion(notification: Notification) {
        if (promotionChecked) return

        promotionChecked = true

        if (Build.VERSION.SDK_INT < 36) {
            Log.i("LiveUpdate: 系统 API ${Build.VERSION.SDK_INT} < 36，实时更新不可用，按普通通知展示")

            return
        }

        val manager = service.getSystemService<NotificationManager>()

        Log.i(
            "LiveUpdate: canPostPromoted=${manager?.canPostPromotedNotifications()}, " +
                "promotable=${notification.hasPromotableCharacteristics()}"
        )
    }

    private fun update() {
        refreshNodeIfNeeded()

        val now = Clash.queryTrafficNow()
        val total = Clash.queryTrafficTotal()

        val uploading = formatBytes(scaleRawTraffic(now ushr 32), 2)
        val downloading = formatBytes(scaleRawTraffic(now and 0xFFFFFFFF), 2)
        val downloaded = formatBytes(scaleRawTraffic(total and 0xFFFFFFFF), 1)

        val node = currentNode

        // 图标统一用应用 logo。
        // 之前试过把国旗渲染成 Bitmap 塞进 smallIcon，胶囊里确实是彩色的，
        // 但展开时系统会把它放大，emoji 变成一块黑色剪影，很难看。
        builder.setSmallIcon(R.drawable.ic_logo_service)

        // 按设置决定是否请求上岛。用 setExtras 整包替换，
        // 这样关掉开关后下一秒通知就不再带提升标记。
        builder.setExtras(
            Bundle().apply {
                if (store.promotedNotification) {
                    putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true)
                }
            }
        )

        val notification = builder
            // 胶囊只放一个国旗 emoji：左边是 smallIcon（应用 logo），右边是国旗。
            // 国旗是静态的，宽度天然固定，彻底避开数字宽度抖动的问题。
            .setContentTitle(flagOf(node?.first) ?: "运行中")
            // 展开第二行：节点与延迟。节点名开头的国旗要剥掉，
            // 否则会和上面那行的国旗重复显示两次。
            .setSubText(nodeLabel(node))
            // 展开第三行：实时双向速度 + 本次内核启动以来的累计下载
            .setContentText("↓$downloading  ↑$uploading  ·  累计 $downloaded")
            .build()

        checkPromotion(notification)

        // 必须用 startForeground 而不是 notify。
        //
        // 之前这里调 notificationManager.notify()，服务启动时虽然由
        // notifyLoadingNotification() 进过一次前台，但后续每秒的更新都没再声明前台身份。
        // 一旦通知因为任何原因失去前台资格（上岛后系统重新解释通知类型、通知被清理等），
        // isForeground 变成 false，系统就会把它当成"空闲服务"直接 stopService，
        // 日志里表现为 am_stop_idle_service + am_foreground_service_stop。
        //
        // 重复调用 startForeground 是安全的，它会更新通知并同时维持前台状态。
        service.startForegroundCompat(R.id.nf_clash_status, notification)
    }

    override suspend fun run() = coroutineScope {
        var shouldUpdate = service.getSystemService<PowerManager>()?.isInteractive ?: true

        val screenToggle = receiveBroadcast(false, Channel.CONFLATED) {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }

        val profileLoaded = receiveBroadcast(capacity = Channel.CONFLATED) {
            addAction(Intents.ACTION_PROFILE_LOADED)
        }

        val ticker = ticker(TimeUnit.SECONDS.toMillis(1))

        while (true) {
            select<Unit> {
                screenToggle.onReceive {
                    when (it.action) {
                        Intent.ACTION_SCREEN_ON ->
                            shouldUpdate = true
                        Intent.ACTION_SCREEN_OFF ->
                            shouldUpdate = false
                    }
                }
                profileLoaded.onReceive {
                    profileName = StatusProvider.currentProfile ?: "Not selected"
                }
                if (shouldUpdate) {
                    ticker.onReceive {
                        update()
                    }
                }
            }
        }
    }

    companion object {
        /**
         * Android 16 实时更新的请求键。
         * 与 androidx.core 1.17+ 的 NotificationCompat.Builder#setRequestPromotedOngoing
         * 内部使用的 extras 键完全一致。
         */
        private const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"

        /**
         * 节点信息的刷新间隔。状态栏胶囊每秒钟更新的是速度，
         * 节点名和延迟没必要这么频繁，10 秒一次足够。
         */
        private const val NODE_QUERY_INTERVAL_MS = 10_000L

        /**
         * 还没拿到节点时的重试间隔。刚启动时配置可能尚未加载完成，
         * 用更短的间隔重试，避免通知上缺一行。
         */
        private const val NODE_RETRY_INTERVAL_MS = 2_000L
    }
}

/**
 * 把字节数格式化成带固定小数位的字符串，例如 "552.96K"、"54.32M"、"1.1M"。
 *
 * 单位按 1024 进位，大于等于 1024 就进下一级，所以数字永远落在 1~1023 之间，
 * 不会出现 "1005B" 这种 4 位数字（那正是之前胶囊被撑开的原因）。
 *
 * @param bytes 字节数
 * @param decimals 保留几位小数。速度用 2 位，累计流量用 1 位。
 *
 * 注意：这里不做等宽补位。胶囊里只放国旗（静态），不再需要靠补齐来防抖；
 * 而展开卡片里补位会变成一串莫名其妙的空格，反而难看。
 */
private fun formatBytes(bytes: Long, decimals: Int): String {
    val safe = bytes.coerceAtLeast(0)

    if (safe < 1024) return "${safe}B"

    var value = safe.toDouble()
    var unit = "B"

    for (next in UNIT_STEPS) {
        value /= 1024.0
        unit = next

        if (value < 1024.0) break
    }

    return String.format(Locale.US, "%.${decimals}f%s", value, unit)
}

private val UNIT_STEPS = listOf("K", "M", "G", "T")

/**
 * 从打包的 Traffic 里取出**真实字节数**。
 *
 * 编码在 core/src/main/cpp/bridge_helper.c 的 down_scale_traffic()：
 * 高 2 位是单位档位，低 30 位是数值，且数值是**放大 100 倍**存的
 * （为了让 553.04 KiB 这种两位小数不被整数截断）。
 *
 * 例：553 KiB 编码成 type=1、data=55296，还原必须写成
 *     55296 * 1024 / 100 = 566231 字节
 *
 * 之前漏了最后的 /100，导致所有速度被放大 100 倍——0.54M/s 显示成 54M/s。
 */
private fun scaleRawTraffic(value: Long): Long {
    val type = (value ushr 30) and 0x3L
    val data = value and 0x3FFFFFFFL

    // 注意 type=0（不足 1 KiB）是直接存原始字节、没有乘 100 的，
    // 所以只有 1/2/3 三档需要把 100 除回来。
    return when (type) {
        1L -> data * 1024L / 100L
        2L -> data * 1024L * 1024L / 100L
        3L -> data * 1024L * 1024L * 1024L / 100L
        else -> data
    }
}

/**
 * 展开卡片第二行：节点名 + 延迟。
 *
 * 节点名开头的国旗要剥掉，因为通知第一行（contentTitle）已经放了同一个国旗，
 * 不剥就会连着两行都显示国旗，看起来像排版错乱。
 */
private fun nodeLabel(node: Pair<String, Int>?): String {
    if (node == null) return ""

    val name = node.first
    val flag = flagOf(name)
    val stripped = if (flag != null) name.removePrefix(flag).trimStart() else name

    // 万一节点名只有国旗（剥完是空串），退回原名，总比显示一个孤零零的 "120ms" 好
    val label = stripped.ifEmpty { name }

    return "$label · ${node.second}ms"
}

/**
 * 从节点名开头取国旗 emoji。
 *
 * 节点名一般形如 "🇯🇵 日本 03"，前两个 code point 落在 U+1F1E6..U+1F1FF
 * （区域指示符）区间，合起来就是一面国旗。取不到就返回 null，由调用方兜底。
 */
private fun flagOf(nodeName: String?): String? {
    if (nodeName == null) return null

    val points = nodeName.codePoints().toArray()

    if (points.size < 2) return null
    if (points[0] !in 0x1F1E6..0x1F1FF || points[1] !in 0x1F1E6..0x1F1FF) return null

    return String(Character.toChars(points[0])) + String(Character.toChars(points[1]))
}
