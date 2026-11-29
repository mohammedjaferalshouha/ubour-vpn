package com.ubour.vpn.receiver

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.ubour.vpn.UbourApplication
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class BatteryPromptReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        val ctx = context ?: return
        when (intent?.action) {
            ACTION_BATTERY_IGNORE -> {
                cancelBatteryNotification(ctx)
                notifyPromptDismissed()
            }
            ACTION_BATTERY_DONT_SHOW -> {
                ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_BATTERY_DONT_SHOW_AGAIN, true)
                    .apply()
                cancelBatteryNotification(ctx)
                notifyPromptDismissed()
            }
        }
    }

    companion object {
        const val PREFS_NAME = "ubour_settings"
        const val KEY_BATTERY_DONT_SHOW_AGAIN = "battery_prompt_dont_show_again"
        const val ACTION_BATTERY_IGNORE = "com.ubour.vpn.BATTERY_PROMPT_IGNORE"
        const val ACTION_BATTERY_DONT_SHOW = "com.ubour.vpn.BATTERY_PROMPT_DONT_SHOW"
        const val EXTRA_BATTERY_PROMPT_APPROVE = "extra_battery_prompt_approve"

        private val _dismissVersion = MutableStateFlow(0L)
        val dismissVersion: StateFlow<Long> = _dismissVersion.asStateFlow()

        fun notifyPromptDismissed() {
            _dismissVersion.value = _dismissVersion.value + 1L
        }

        fun cancelBatteryNotification(context: Context) {
            try {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                nm?.cancel(UbourApplication.BATTERY_PROMPT_NOTIFICATION_ID)
            } catch (_: Exception) {
            }
        }
    }
}
