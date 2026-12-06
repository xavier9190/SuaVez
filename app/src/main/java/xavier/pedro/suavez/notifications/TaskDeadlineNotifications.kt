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
    const val NEW_TASKS_CHANNEL_ID = "suavez_new_tasks"
    const val EXTRA_OPEN_DESTINATION = "extra_open_destination"
    const val DESTINATION_OPEN_TASKS = "open_tasks"
    const val PUSH_TYPE_NEW_TASK = "NEW_TASK"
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
        val deadlinesChannel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.notification_channel_deadlines_name),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = context.getString(R.string.notification_channel_deadlines_desc)
        }
        val newTasksChannel = NotificationChannel(
            NEW_TASKS_CHANNEL_ID,
            context.getString(R.string.notification_channel_new_tasks_name),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = context.getString(R.string.notification_channel_new_tasks_desc)
        }
        manager.createNotificationChannel(deadlinesChannel)
        manager.createNotificationChannel(newTasksChannel)
    }

    data class NewTaskPushPayload(
        val houseId: String,
        val taskTitle: String,
        val creatorUid: String,
        val assignmentId: String,
    )

    fun parseNewTaskPushForUser(
        data: Map<String, String>,
        activeHouseId: String?,
        currentUserUid: String?,
    ): NewTaskPushPayload? {
        if (data["type"] != PUSH_TYPE_NEW_TASK) return null
        val houseId = data["houseId"]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val taskTitle = data["taskTitle"]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val creatorUid = data["creatorUid"]?.trim().orEmpty()
        val assignmentId = data["assignmentId"]?.trim().orEmpty()
        if (activeHouseId.isNullOrBlank() || houseId != activeHouseId) return null
        if (currentUserUid.isNullOrBlank() || creatorUid == currentUserUid) return null
        return NewTaskPushPayload(
            houseId = houseId,
            taskTitle = taskTitle,
            creatorUid = creatorUid,
            assignmentId = assignmentId,
        )
    }

    fun newTaskNotificationBody(taskTitle: String): String =
        "$taskTitle acabou de ser criada — cuida marcar a atividade!"

    fun newTaskNotificationId(assignmentId: String, taskTitle: String): Int {
        val seed = assignmentId.ifBlank { taskTitle }
        val raw = "new_task_$seed".hashCode() and 0x7FFFFFFF
        return if (raw == TEST_NOTIFICATION_ID) raw + 1 else raw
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
