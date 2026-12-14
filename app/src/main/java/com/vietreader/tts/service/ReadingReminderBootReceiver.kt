package com.vietreader.tts.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.vietreader.tts.data.local.WordwaveLocalStorage

class ReadingReminderBootReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "ReadingReminderBoot"
        private const val ACTION_QUICKBOOT_POWERON = "android.intent.action.QUICKBOOT_POWERON"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != ACTION_QUICKBOOT_POWERON) return

        Log.i(TAG, "Device rebooted: restoring reading reminder schedule")
        val settings = WordwaveLocalStorage(context).loadAppSettings()
        ReadingReminderScheduler.scheduleReminder(
            context = context,
            enabled = settings.reminderEnabled,
            hour = settings.reminderHour,
            minute = settings.reminderMinute,
            days = settings.reminderDays
        )
    }
}
