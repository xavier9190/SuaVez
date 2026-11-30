package xavier.pedro.suavez.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import xavier.pedro.suavez.R

object TaskDeadlineNotifications {
    const val CHANNEL_ID = "task_deadlines"
    const val WORK_TAG = "task_deadline_reminder"
    const val TEST_WORK_TAG = "task_deadline_test_tag"
    const val TEST_WORK_NAME = "task_deadline_test"
    const val KEY_ASSIGNMENT_ID = "assignment_id"
    const val KEY_TASK_TITLE = "task_title"
    const val KEY_MILESTONE = "reminder_milestone"
    const val KEY_SCHEDULED_TIME = "scheduled_time"
    const val TEST_NOTIFICATION_ID = 9001

    fun uniqueWorkName(assignmentId: String, milestone: ReminderMilestone): String =
        "task_deadline_${assignmentId}_${milestone.workSuffix}"

    fun notificationBody(
        milestone: ReminderMilestone,
        taskTitle: String,
        scheduledTime: String? = null,
    ): String = when (milestone) {
        ReminderMilestone.BEFORE_24H -> {
            val cleanTime = scheduledTime?.trim()?.takeIf { it.isNotEmpty() }
            if (cleanTime != null) {
                "Falta 1 dia para o prazo de $taskTitle ($cleanTime) acabar!"
            } else {
                "Falta 1 dia para o prazo de $taskTitle acabar!"
            }
        }
        ReminderMilestone.BEFORE_1H -> "Sua tarefa $taskTitle vence em 1 hora!"
    }

    fun notificationIdFor(assignmentId: String, milestone: ReminderMilestone): Int {
        val raw = "${assignmentId}_${milestone.workSuffix}".hashCode() and 0x7FFFFFFF
        return if (raw == TEST_NOTIFICATION_ID) raw + 1 else raw
    }

    fun ensureNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.notification_channel_deadlines_name),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = context.getString(R.string.notification_channel_deadlines_desc)
        }
        manager.createNotificationChannel(channel)
    }

    fun hasNotificationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }
    }
}
