package xavier.pedro.suavez.notifications

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import xavier.pedro.suavez.MainActivity
import xavier.pedro.suavez.R

class SuaVezFirebaseMessagingService : FirebaseMessagingService() {

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        FcmHousePushManager(applicationContext).resubscribeIfActive()
    }

    @SuppressLint("MissingPermission")
    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        val pushManager = FcmHousePushManager(applicationContext)
        val payload = TaskDeadlineNotifications.parseNewTaskPushForUser(
            data = remoteMessage.data,
            activeHouseId = pushManager.readActiveHouseId(),
            currentUserUid = pushManager.readCurrentUserUid(),
        ) ?: return

        TaskDeadlineNotifications.ensureNotificationChannel(applicationContext)
        if (!TaskDeadlineNotifications.hasNotificationPermission(applicationContext)) {
            return
        }

        val notificationId = TaskDeadlineNotifications.newTaskNotificationId(
            assignmentId = payload.assignmentId,
            taskTitle = payload.taskTitle,
        )
        val launchIntent = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(TaskDeadlineNotifications.EXTRA_OPEN_DESTINATION, TaskDeadlineNotifications.DESTINATION_OPEN_TASKS)
        }
        val pendingIntent = PendingIntent.getActivity(
            applicationContext,
            notificationId,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val body = getString(R.string.notification_new_task_body, payload.taskTitle)
        val notification = NotificationCompat.Builder(applicationContext, TaskDeadlineNotifications.NEW_TASKS_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_suavez_mark)
            .setContentTitle(getString(R.string.notification_new_task_title))
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        NotificationManagerCompat.from(applicationContext).notify(notificationId, notification)
    }
}
