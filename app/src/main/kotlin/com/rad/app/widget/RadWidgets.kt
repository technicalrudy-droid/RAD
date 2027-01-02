package com.rad.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.widget.RemoteViews
import com.rad.app.CommsService
import com.rad.app.CommsStateHolder
import com.rad.app.MainActivity
import com.rad.app.Prefs
import com.rad.app.R
import com.rad.core.SlotKind
import com.rad.core.SlotPresets

/**
 * Nothing-UI-themed 4x2 and 2x2 home screen widgets for RAD.
 * Synchronizes directly with Prefs + CommsStateHolder and routes quick taps through
 * RadWidgetActionReceiver so PING / STOP / CH / ARM work right from the home screen.
 */
object RadWidgets {
    const val ACTION_CYCLE_CHANNEL = "com.rad.app.widget.ACTION_CYCLE_CHANNEL"
    const val ACTION_TOGGLE_ARM = "com.rad.app.widget.ACTION_TOGGLE_ARM"
    const val ACTION_PING = "com.rad.app.widget.ACTION_PING"
    const val ACTION_STOP_ACK = "com.rad.app.widget.ACTION_STOP_ACK"

    private val COLOR_TEXT_PRIMARY = Color.parseColor("#F5F5F5")
    private val COLOR_TEXT_DARK = Color.parseColor("#121212")
    private val COLOR_TEXT_MUTED = Color.parseColor("#9E9EA4")
    private val COLOR_WHITE = Color.WHITE

    fun updateAll(context: Context) {
        val appCtx = context.applicationContext
        val mgr = AppWidgetManager.getInstance(appCtx)

        val ids4x2 = mgr.getAppWidgetIds(ComponentName(appCtx, RadWidget4x2Provider::class.java))
        if (ids4x2.isNotEmpty()) {
            mgr.updateAppWidget(ids4x2, build4x2Views(appCtx))
        }

        val ids2x2 = mgr.getAppWidgetIds(ComponentName(appCtx, RadWidget2x2Provider::class.java))
        if (ids2x2.isNotEmpty()) {
            mgr.updateAppWidget(ids2x2, build2x2Views(appCtx))
        }
    }

    internal fun build4x2Views(context: Context): RemoteViews {
        val prefs = Prefs(context)
        val live = CommsStateHolder.state.value
        val isRunning = CommsService.current() != null
        val channels = if (isRunning) live.channels else prefs.channels
        val senders = if (isRunning) live.senders else prefs.senders
        val channelId = if (isRunning) live.channelId else prefs.channelId
        val senderId = if (isRunning) live.senderId else prefs.senderId
        val channelLabel = SlotPresets.resolveLabel(channels, SlotKind.CHANNEL, channelId)
        val senderLabel = SlotPresets.resolveLabel(senders, SlotKind.SENDER, senderId)
        val linkMode = if (isRunning) live.linkMode else prefs.linkMode
        val isArmed = if (isRunning) live.isArmed else prefs.isArmed
        val peerCount = if (isRunning) live.peerCount else 0
        val isAlarm = isRunning && live.isAlarmActive

        val rv = RemoteViews(context.packageName, R.layout.widget_rad_4x2)
        rv.setInt(
            R.id.widget_4x2_root,
            "setBackgroundResource",
            if (isAlarm) R.drawable.widget_bg_shell_alarm else R.drawable.widget_bg_shell,
        )

        rv.setTextViewText(R.id.w4_txt_channel, channelLabel)
        rv.setTextColor(R.id.w4_txt_channel, if (isArmed) COLOR_TEXT_PRIMARY else COLOR_TEXT_MUTED)
        rv.setInt(
            R.id.w4_btn_channel,
            "setBackgroundResource",
            if (isArmed) R.drawable.widget_btn_idle else R.drawable.widget_btn_muted,
        )

        rv.setTextViewText(R.id.w4_txt_id, "RAD · $senderLabel")
        rv.setTextViewText(R.id.w4_txt_mode, "${linkMode.label} P$peerCount")
        rv.setTextColor(R.id.w4_txt_mode, if (isArmed) COLOR_TEXT_PRIMARY else COLOR_TEXT_MUTED)
        rv.setInt(
            R.id.w4_btn_status,
            "setBackgroundResource",
            if (isArmed) R.drawable.widget_btn_idle else R.drawable.widget_btn_muted,
        )

        rv.setInt(
            R.id.w4_btn_arm,
            "setBackgroundResource",
            if (isArmed) R.drawable.widget_btn_armed else R.drawable.widget_btn_muted,
        )
        rv.setTextViewText(R.id.w4_txt_arm, if (isArmed) "ARMED" else "MUTED")
        rv.setTextColor(R.id.w4_txt_arm, if (isArmed) COLOR_WHITE else COLOR_TEXT_MUTED)
        rv.setImageViewResource(R.id.w4_img_arm, R.drawable.ic_rad_armed)
        rv.setInt(R.id.w4_img_arm, "setColorFilter", if (isArmed) COLOR_WHITE else COLOR_TEXT_MUTED)

        rv.setInt(
            R.id.w4_btn_ptt,
            "setBackgroundResource",
            if (isArmed) R.drawable.widget_btn_idle else R.drawable.widget_btn_muted,
        )
        rv.setTextColor(R.id.w4_txt_ptt, if (isArmed) COLOR_TEXT_PRIMARY else COLOR_TEXT_MUTED)
        rv.setInt(R.id.w4_img_ptt, "setColorFilter", if (isArmed) COLOR_WHITE else COLOR_TEXT_MUTED)

        if (isAlarm) {
            rv.setInt(R.id.w4_btn_ping, "setBackgroundResource", R.drawable.widget_btn_red)
            rv.setImageViewResource(R.id.w4_img_ping, R.drawable.ic_rad_ping_sending)
            rv.setInt(R.id.w4_img_ping, "setColorFilter", COLOR_WHITE)
            rv.setTextViewText(R.id.w4_txt_ping, live.alarmSenderId?.let { live.resolveSender(it) } ?: "ALERT")
            rv.setTextColor(R.id.w4_txt_ping, COLOR_WHITE)

            rv.setInt(R.id.w4_btn_stop, "setBackgroundResource", R.drawable.widget_btn_white)
            rv.setImageViewResource(R.id.w4_img_stop, R.drawable.ic_rad_ack_sent)
            rv.setInt(R.id.w4_img_stop, "setColorFilter", COLOR_TEXT_DARK)
            rv.setTextViewText(R.id.w4_txt_stop, "ACK")
            rv.setTextColor(R.id.w4_txt_stop, COLOR_TEXT_DARK)
        } else {
            rv.setInt(
                R.id.w4_btn_ping,
                "setBackgroundResource",
                if (isArmed) R.drawable.widget_btn_idle else R.drawable.widget_btn_muted,
            )
            rv.setImageViewResource(R.id.w4_img_ping, R.drawable.ic_rad_ping)
            rv.setInt(
                R.id.w4_img_ping,
                "setColorFilter",
                if (isArmed) Color.parseColor("#FFBD59") else COLOR_TEXT_MUTED,
            )
            rv.setTextViewText(R.id.w4_txt_ping, "PING")
            rv.setTextColor(R.id.w4_txt_ping, if (isArmed) COLOR_TEXT_PRIMARY else COLOR_TEXT_MUTED)

            rv.setInt(
                R.id.w4_btn_stop,
                "setBackgroundResource",
                if (isArmed) R.drawable.widget_btn_idle else R.drawable.widget_btn_muted,
            )
            rv.setImageViewResource(R.id.w4_img_stop, R.drawable.ic_rad_stop)
            rv.setInt(R.id.w4_img_stop, "setColorFilter", if (isArmed) COLOR_WHITE else COLOR_TEXT_MUTED)
            rv.setTextViewText(R.id.w4_txt_stop, "STOP")
            rv.setTextColor(R.id.w4_txt_stop, if (isArmed) COLOR_TEXT_PRIMARY else COLOR_TEXT_MUTED)
        }

        rv.setOnClickPendingIntent(R.id.w4_btn_channel, actionPendingIntent(context, ACTION_CYCLE_CHANNEL, 401))
        rv.setOnClickPendingIntent(R.id.w4_btn_status, openAppPendingIntent(context, 402))
        rv.setOnClickPendingIntent(R.id.w4_btn_arm, actionPendingIntent(context, ACTION_TOGGLE_ARM, 403))
        rv.setOnClickPendingIntent(R.id.w4_btn_ptt, openAppPendingIntent(context, 404))
        rv.setOnClickPendingIntent(R.id.w4_btn_ping, actionPendingIntent(context, ACTION_PING, 405))
        rv.setOnClickPendingIntent(R.id.w4_btn_stop, actionPendingIntent(context, ACTION_STOP_ACK, 406))
        return rv
    }

    internal fun build2x2Views(context: Context): RemoteViews {
        val prefs = Prefs(context)
        val live = CommsStateHolder.state.value
        val isRunning = CommsService.current() != null
        val channels = if (isRunning) live.channels else prefs.channels
        val channelId = if (isRunning) live.channelId else prefs.channelId
        val channelLabel = SlotPresets.resolveLabel(channels, SlotKind.CHANNEL, channelId)
        val isArmed = if (isRunning) live.isArmed else prefs.isArmed
        val isAlarm = isRunning && live.isAlarmActive

        val rv = RemoteViews(context.packageName, R.layout.widget_rad_2x2)
        rv.setInt(
            R.id.widget_2x2_root,
            "setBackgroundResource",
            if (isAlarm) R.drawable.widget_bg_shell_alarm else R.drawable.widget_bg_shell,
        )

        rv.setTextColor(R.id.w2_txt_brand, if (isArmed) COLOR_TEXT_PRIMARY else COLOR_TEXT_MUTED)
        rv.setInt(
            R.id.w2_btn_arm,
            "setBackgroundResource",
            if (isArmed) R.drawable.widget_btn_armed else R.drawable.widget_btn_muted,
        )
        rv.setTextViewText(R.id.w2_txt_arm, if (isArmed) "ON" else "OFF")
        rv.setTextColor(R.id.w2_txt_arm, if (isArmed) COLOR_WHITE else COLOR_TEXT_MUTED)

        if (isAlarm) {
            rv.setInt(R.id.w2_btn_ping, "setBackgroundResource", R.drawable.widget_btn_red)
            rv.setImageViewResource(R.id.w2_img_ping, R.drawable.ic_rad_ack_sent)
            rv.setInt(R.id.w2_img_ping, "setColorFilter", COLOR_WHITE)
            rv.setTextViewText(R.id.w2_txt_ping, "STOP")
            rv.setTextColor(R.id.w2_txt_ping, COLOR_WHITE)
            rv.setOnClickPendingIntent(R.id.w2_btn_ping, actionPendingIntent(context, ACTION_STOP_ACK, 203))
        } else {
            rv.setInt(
                R.id.w2_btn_ping,
                "setBackgroundResource",
                if (isArmed) R.drawable.widget_btn_idle else R.drawable.widget_btn_muted,
            )
            rv.setImageViewResource(R.id.w2_img_ping, R.drawable.ic_rad_ping)
            rv.setInt(
                R.id.w2_img_ping,
                "setColorFilter",
                if (isArmed) Color.parseColor("#FFBD59") else COLOR_TEXT_MUTED,
            )
            rv.setTextViewText(R.id.w2_txt_ping, "PING")
            rv.setTextColor(R.id.w2_txt_ping, if (isArmed) COLOR_TEXT_PRIMARY else COLOR_TEXT_MUTED)
            rv.setOnClickPendingIntent(R.id.w2_btn_ping, actionPendingIntent(context, ACTION_PING, 203))
        }

        rv.setTextViewText(R.id.w2_txt_channel, channelLabel)
        rv.setTextColor(R.id.w2_txt_channel, if (isArmed) COLOR_TEXT_PRIMARY else COLOR_TEXT_MUTED)
        rv.setInt(
            R.id.w2_btn_channel,
            "setBackgroundResource",
            if (isArmed) R.drawable.widget_btn_idle else R.drawable.widget_btn_muted,
        )
        rv.setInt(
            R.id.w2_btn_open,
            "setBackgroundResource",
            if (isArmed) R.drawable.widget_btn_idle else R.drawable.widget_btn_muted,
        )
        rv.setInt(R.id.w2_img_open, "setColorFilter", if (isArmed) COLOR_WHITE else COLOR_TEXT_MUTED)

        rv.setOnClickPendingIntent(R.id.w2_btn_arm, actionPendingIntent(context, ACTION_TOGGLE_ARM, 201))
        rv.setOnClickPendingIntent(R.id.w2_btn_channel, actionPendingIntent(context, ACTION_CYCLE_CHANNEL, 204))
        rv.setOnClickPendingIntent(R.id.w2_btn_open, openAppPendingIntent(context, 205))
        return rv
    }

    private fun actionPendingIntent(context: Context, action: String, requestCode: Int): PendingIntent {
        val intent = Intent(context, RadWidgetActionReceiver::class.java).apply {
            this.action = action
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun openAppPendingIntent(context: Context, requestCode: Int): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}

class RadWidget4x2Provider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        appWidgetManager.updateAppWidget(appWidgetIds, RadWidgets.build4x2Views(context))
    }
}

class RadWidget2x2Provider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        appWidgetManager.updateAppWidget(appWidgetIds, RadWidgets.build2x2Views(context))
    }
}

class RadWidgetActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val appCtx = context.applicationContext
        val prefs = Prefs(appCtx)
        when (intent.action) {
            RadWidgets.ACTION_CYCLE_CHANNEL -> {
                val next = SlotPresets.nextInCycle(prefs.channels, prefs.channelId)
                CommsService.setChannelId(appCtx, next)
            }

            RadWidgets.ACTION_TOGGLE_ARM -> {
                val isCurrentlyArmed = (CommsService.current() != null && CommsStateHolder.state.value.isArmed) ||
                    (CommsService.current() == null && prefs.isArmed)
                if (isCurrentlyArmed) {
                    CommsService.disarm(appCtx)
                } else {
                    prefs.isArmed = true
                    try {
                        CommsService.startArm(appCtx)
                    } catch (_: Exception) {
                        val open = Intent(appCtx, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        }
                        appCtx.startActivity(open)
                    }
                }
            }

            RadWidgets.ACTION_PING -> CommsService.sendPing(appCtx)
            RadWidgets.ACTION_STOP_ACK -> CommsService.stopAck(appCtx)
        }
        RadWidgets.updateAll(appCtx)
    }
}
