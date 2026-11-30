package xavier.pedro.suavez.notifications

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

class WorkManagerTaskReminderScheduler(
    private val context: Context,
    private val nowProvider: () -> Long = System::currentTimeMillis,
) : TaskReminderScheduler {

    private val workManager: WorkManager by lazy {
        WorkManager.getInstance(context.applicationContext)
    }

    override fun scheduleOrReplace(
        assignmentId: String,
        milestone: ReminderMilestone,
        taskTitle: String,
        triggerAtMillis: Long,
        scheduledTime: String?,
    ) {
        val delayMillis = (triggerAtMillis - nowProvider()).coerceAtLeast(0L)
        enqueueReminderWork(
            uniqueWorkName = TaskDeadlineNotifications.uniqueWorkName(assignmentId, milestone),
            assignmentId = assignmentId,
            milestone = milestone,
            taskTitle = taskTitle,
            scheduledTime = scheduledTime,
            delayMillis = delayMillis,
            tag = TaskDeadlineNotifications.WORK_TAG,
        )
    }

    override fun cancel(assignmentId: String, milestone: ReminderMilestone) {
        workManager.cancelUniqueWork(TaskDeadlineNotifications.uniqueWorkName(assignmentId, milestone))
    }

    override fun cancelAll() {
        workManager.cancelAllWorkByTag(TaskDeadlineNotifications.WORK_TAG)
    }

    override fun triggerImmediateTestNotification(taskTitle: String) {
        enqueueReminderWork(
            uniqueWorkName = TaskDeadlineNotifications.TEST_WORK_NAME,
            assignmentId = null,
            milestone = ReminderMilestone.BEFORE_24H,
            taskTitle = taskTitle,
            scheduledTime = null,
            delayMillis = 0L,
            tag = TaskDeadlineNotifications.TEST_WORK_TAG,
        )
    }

    private fun enqueueReminderWork(
        uniqueWorkName: String,
        assignmentId: String?,
        milestone: ReminderMilestone,
        taskTitle: String,
        scheduledTime: String?,
        delayMillis: Long,
        tag: String,
    ) {
        val builder = OneTimeWorkRequestBuilder<TaskDeadlineReminderWorker>()
            .setInputData(
                workDataOf(
                    TaskDeadlineNotifications.KEY_ASSIGNMENT_ID to assignmentId,
                    TaskDeadlineNotifications.KEY_TASK_TITLE to taskTitle,
                    TaskDeadlineNotifications.KEY_MILESTONE to milestone.name,
                    TaskDeadlineNotifications.KEY_SCHEDULED_TIME to scheduledTime,
                ),
            )
            .addTag(tag)
        if (delayMillis > 0L) {
            builder.setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
        }
        workManager.enqueueUniqueWork(
            uniqueWorkName,
            ExistingWorkPolicy.REPLACE,
            builder.build(),
        )
    }
}
