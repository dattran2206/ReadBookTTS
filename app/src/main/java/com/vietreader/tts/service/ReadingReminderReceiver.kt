package com.vietreader.tts.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.util.Log
import androidx.core.app.NotificationCompat
import com.vietreader.tts.MainActivity
import com.vietreader.tts.R
import com.vietreader.tts.data.local.WordwaveLocalStorage
import java.util.Calendar

class ReadingReminderReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "ReadingReminderReceiver"
        const val ACTION_TRIGGER_REMINDER = "com.vietreader.tts.action.TRIGGER_REMINDER"
        const val CHANNEL_ID = "wordwave_reading_reminder_channel"
        const val NOTIFICATION_ID = 3003
        private const val RESCHEDULE_COOLDOWN_MS = 60_000L
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != ACTION_TRIGGER_REMINDER) return

        Log.i(TAG, "Received reminder trigger broadcast")

        val storage = WordwaveLocalStorage(context)
        val settings = storage.loadAppSettings()

        // Re-schedule with a cooldown floor so an early-firing alarm never re-triggers within the same minute.
        val nowMillis = System.currentTimeMillis()
        ReadingReminderScheduler.scheduleReminder(
            context = context,
            enabled = settings.reminderEnabled,
            hour = settings.reminderHour,
            minute = settings.reminderMinute,
            days = settings.reminderDays,
            minTriggerMillis = nowMillis + RESCHEDULE_COOLDOWN_MS
        )

        if (!settings.reminderEnabled) {
            Log.d(TAG, "Reminders are disabled in settings")
            return
        }

        val currentDay = ReadingReminderScheduler.calendarDayToIsoDay(
            Calendar.getInstance().get(Calendar.DAY_OF_WEEK)
        )

        if (currentDay !in settings.reminderDays) {
            Log.d(TAG, "Today (day $currentDay) is not in selected reminder days: ${settings.reminderDays}")
            return
        }

        showNotification(context, settings.userName)
    }

    private fun showNotification(context: Context, userName: String) {
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return

        val channel = NotificationChannel(
            CHANNEL_ID,
            "Nhắc nhở đọc sách",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Thông báo nhắc nhở rèn luyện thói quen đọc sách hàng ngày"
            enableVibration(true)
        }
        notificationManager.createNotificationChannel(channel)

        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val largeIcon = try {
            BitmapFactory.decodeResource(context.resources, R.mipmap.ic_launcher)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to decode reminder notification icon", e)
            null
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .apply {
                if (largeIcon != null) setLargeIcon(largeIcon)
            }
            .setContentTitle("Đến giờ đọc sách rồi! 📖")
            .setContentText("Chào $userName, hãy dành chút thời gian thư giãn cùng những trang sách hôm nay nhé.")
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText("Chào $userName, hãy dành 15-30 phút thư giãn cùng giọng đọc thông minh của Wordwave hôm nay nhé!")
            )
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()

        try {
            notificationManager.notify(NOTIFICATION_ID, notification)
        } catch (e: SecurityException) {
            Log.w(TAG, "POST_NOTIFICATIONS permission not granted", e)
        }
    }
}
