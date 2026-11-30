package xavier.pedro.suavez.notifications

enum class ReminderMilestone(
    val workSuffix: String,
    val offsetMillis: Long,
) {
    BEFORE_24H("24h", 24L * 60L * 60L * 1000L),
    BEFORE_1H("1h", 1L * 60L * 60L * 1000L),
}

data class ScheduledReminder(
    val assignmentId: String,
    val milestone: ReminderMilestone,
    val taskTitle: String,
    val triggerAtMillis: Long,
    val scheduledTime: String? = null,
)

interface TaskReminderScheduler {
    fun scheduleOrReplace(
        assignmentId: String,
        milestone: ReminderMilestone,
        taskTitle: String,
        triggerAtMillis: Long,
        scheduledTime: String? = null,
    )

    fun cancel(assignmentId: String, milestone: ReminderMilestone)

    fun cancelAll()

    fun triggerImmediateTestNotification(taskTitle: String = DEFAULT_TEST_TASK_TITLE)

    companion object {
        const val DEFAULT_TEST_TASK_TITLE = "Lavar o banheiro"
    }
}

object NoOpTaskReminderScheduler : TaskReminderScheduler {
    override fun scheduleOrReplace(
        assignmentId: String,
        milestone: ReminderMilestone,
        taskTitle: String,
        triggerAtMillis: Long,
        scheduledTime: String?,
    ) = Unit

    override fun cancel(assignmentId: String, milestone: ReminderMilestone) = Unit

    override fun cancelAll() = Unit

    override fun triggerImmediateTestNotification(taskTitle: String) = Unit
}
