package com.github.kr328.clash.service

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.github.kr328.clash.common.compat.getColorCompat
import com.github.kr328.clash.common.compat.pendingIntentFlags
import com.github.kr328.clash.common.constants.Components
import com.github.kr328.clash.common.constants.Intents

/**
 * 代理停止后留下的"墓碑"通知。
 *
 * 前台服务一停，那条实时更新通知会被系统连带移除，用户就没有恢复入口了。
 * 所以停止时由外部再发一条普通通知，它不依赖服务生命周期，带一个"启动代理"按钮。
 *
 * 注意：这条通知不请求提升为实时更新（Live Updates）。提升的前提是"有正在进行的活动"，
 * 已停止的状态去申请提升会被系统拒绝或降级，用普通通知才是正确做法。
 */
object StoppedNotification {
    private const val CHANNEL_ID = "clash_stopped_channel"

    /**
     * 用一个和前台服务通知不同的 ID，避免服务停止时把这条一起带走。
     */
    const val NOTIFICATION_ID = 0x0C1A5

    fun show(context: Context) {
        val manager = NotificationManagerCompat.from(context)

        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(context.getString(R.string.clash_stopped_channel))
                .build()
        )

        val startIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            Intent()
                .setComponent(Components.EXTERNAL_CONTROL_ACTIVITY)
                .setAction(Intents.ACTION_START_CLASH),
            pendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT)
        )

        val contentIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID + 1,
            Intent()
                .setComponent(Components.MAIN_ACTIVITY)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            pendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT)
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_logo_service)
            .setColor(context.getColorCompat(R.color.color_clash))
            .setContentTitle(context.getString(R.string.clash_stopped_title))
            .setContentText(context.getString(R.string.clash_stopped_content))
            .setContentIntent(contentIntent)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(
                R.drawable.ic_logo_service,
                context.getString(R.string.clash_stopped_action_start),
                startIntent
            )
            .build()

        manager.notify(NOTIFICATION_ID, notification)
    }

    fun cancel(context: Context) {
        NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
    }
}
