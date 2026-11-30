package xavier.pedro.suavez.ui

import xavier.pedro.suavez.data.model.Task
import xavier.pedro.suavez.data.repository.DateCycleUtils
import xavier.pedro.suavez.ui.state.TaskCategory
import xavier.pedro.suavez.ui.state.TaskDeadline
import xavier.pedro.suavez.ui.state.TaskFrequency
import xavier.pedro.suavez.ui.state.UiAssignment
import xavier.pedro.suavez.ui.state.UiRecurringTask
import java.util.Calendar
import java.util.Locale

enum class ActivityFormMode {
    CREATE,
    EDIT_ASSIGNMENT,
    EDIT_RECURRING,
}

enum class ActivityFormRecurrence {
    UNICA,
    RECORRENTE,
}

data class ActivityFormErrors(
    val titleRequired: Boolean = false,
    val categoryRequired: Boolean = false,
    val effortRequired: Boolean = false,
    val recurrenceRequired: Boolean = false,
    val scheduleDateRequired: Boolean = false,
    val daysOfWeekRequired: Boolean = false,
    val dayOfMonthRequired: Boolean = false,
) {
    val hasErrors: Boolean
        get() = titleRequired || categoryRequired || effortRequired ||
            recurrenceRequired || scheduleDateRequired ||
            daysOfWeekRequired || dayOfMonthRequired
}

sealed interface ActivityFormSubmission {
    data class CreateWeekly(
        val title: String,
        val category: TaskCategory,
        val points: Int,
        val deadline: TaskDeadline,
        val dataAgendada: String?,
        val horario: String?,
    ) : ActivityFormSubmission

    data class UpdateWeekly(
        val assignmentId: String,
        val title: String,
        val category: TaskCategory,
        val points: Int,
        val deadline: TaskDeadline,
        val dataAgendada: String?,
        val horario: String?,
    ) : ActivityFormSubmission

    data class SaveRecurring(
        val editingId: String?,
        val title: String,
        val category: TaskCategory,
        val points: Int,
        val frequency: TaskFrequency,
        val diasSemana: List<Int>,
        val horario: String?,
        val intervaloValor: Int,
        val intervaloUnidade: String,
        val diaDoMes: Int?,
        val semanaReferencia: String,
    ) : ActivityFormSubmission
}

sealed interface ActivityFormValidationResult {
    data class Valid(val submission: ActivityFormSubmission) : ActivityFormValidationResult
    data class Invalid(val errors: ActivityFormErrors) : ActivityFormValidationResult
    data object Unauthorized : ActivityFormValidationResult
}

data class ActivityFormDraft(
    val mode: ActivityFormMode,
    val isAdmin: Boolean,
    val title: String = "",
    val category: TaskCategory? = null,
    val effortPoints: Int? = null,
    val recurrence: ActivityFormRecurrence? = null,
    val noDeadline: Boolean = false,
    val scheduledDate: String? = null,
    val scheduledTime: String? = null,
    val legacyDeadline: TaskDeadline? = null,
    val selectedDays: Set<Int> = emptySet(),
    val intervalValue: Int = 1,
    val intervalUnit: String = Task.INTERVAL_UNIT_WEEKS,
    val dayOfMonth: Int? = null,
    val referenceWeekOrDate: String = "",
) {
    val isEditing: Boolean
        get() = mode != ActivityFormMode.CREATE

    val effectiveRecurrence: ActivityFormRecurrence?
        get() = when {
            mode == ActivityFormMode.EDIT_RECURRING -> ActivityFormRecurrence.RECORRENTE
            mode == ActivityFormMode.EDIT_ASSIGNMENT -> ActivityFormRecurrence.UNICA
            !isAdmin -> ActivityFormRecurrence.UNICA
            else -> recurrence
        }

    val showTypeSelector: Boolean
        get() = !isEditing && isAdmin

    val showUniqueScheduleSection: Boolean
        get() = effectiveRecurrence == ActivityFormRecurrence.UNICA

    val showRecurringScheduleSection: Boolean
        get() = effectiveRecurrence == ActivityFormRecurrence.RECORRENTE

    val isMonthlyRecurrence: Boolean
        get() = intervalUnit.equals(Task.INTERVAL_UNIT_MONTHS, ignoreCase = true)

    val isCustomRecurrence: Boolean
        get() = intervalValue > 1 || isMonthlyRecurrence

    val canDelete: Boolean
        get() = isEditing && isAdmin

    fun withRecurrence(selected: ActivityFormRecurrence): ActivityFormDraft =
        copy(recurrence = selected)

    fun withNoDeadline(enabled: Boolean): ActivityFormDraft =
        if (enabled) {
            copy(
                noDeadline = true,
                scheduledDate = null,
                scheduledTime = null,
                legacyDeadline = null,
            )
        } else {
            copy(noDeadline = false)
        }

    fun withScheduledDate(dateKey: String): ActivityFormDraft =
        copy(
            noDeadline = false,
            scheduledDate = dateKey.trim().takeIf { it.isNotEmpty() },
            legacyDeadline = null,
        )

    fun withScheduledTime(time: String?): ActivityFormDraft =
        copy(scheduledTime = time?.trim()?.takeIf { it.isNotEmpty() })

    fun toggleWeekday(dayOfWeek: Int): ActivityFormDraft {
        if (dayOfWeek !in Calendar.SUNDAY..Calendar.SATURDAY) return this
        val baseDays = if (isMonthlyRecurrence) emptySet() else selectedDays
        val updated = if (dayOfWeek in baseDays) baseDays - dayOfWeek else baseDays + dayOfWeek
        return copy(
            selectedDays = updated,
            intervalValue = if (isMonthlyRecurrence) 1 else intervalValue.coerceAtLeast(1),
            intervalUnit = Task.INTERVAL_UNIT_WEEKS,
            dayOfMonth = null,
        )
    }

    fun withCustomWeekly(interval: Int, days: Set<Int>): ActivityFormDraft =
        copy(
            intervalValue = interval.coerceAtLeast(1),
            intervalUnit = Task.INTERVAL_UNIT_WEEKS,
            selectedDays = days.filter { it in Calendar.SUNDAY..Calendar.SATURDAY }.toSet(),
            dayOfMonth = null,
        )

    fun withCustomMonthly(
        interval: Int,
        dayOfMonth: Int,
        referenceDateOrWeek: String? = null,
    ): ActivityFormDraft = copy(
        intervalValue = interval.coerceAtLeast(1),
        intervalUnit = Task.INTERVAL_UNIT_MONTHS,
        selectedDays = emptySet(),
        dayOfMonth = dayOfMonth.coerceIn(1, 31),
        referenceWeekOrDate = referenceDateOrWeek?.takeIf { it.isNotBlank() } ?: referenceWeekOrDate,
    )

    fun recurringSummary(): String? {
        val cleanTime = scheduledTime?.trim()?.takeIf { it.isNotEmpty() }
        val base = if (isMonthlyRecurrence) {
            val day = dayOfMonth ?: return null
            if (intervalValue <= 1) {
                "Todo mês no dia $day"
            } else {
                "A cada $intervalValue meses no dia $day"
            }
        } else {
            val ordered = WEEKDAY_ORDER.filter { it in selectedDays }
            if (ordered.isEmpty()) return null
            when {
                ordered.size == WEEKDAY_ORDER.size && intervalValue <= 1 -> "Todos os dias"
                intervalValue <= 1 -> "Toda semana: ${ordered.joinToString(", ") { WEEKDAY_SHORT_LABELS.getValue(it) }}"
                else -> "A cada $intervalValue semanas: ${ordered.joinToString(", ") { WEEKDAY_SHORT_LABELS.getValue(it) }}"
            }
        }
        return if (cleanTime != null) "$base · $cleanTime" else base
    }

    fun validate(
        targetId: String? = null,
        defaultReferenceWeek: String = DateCycleUtils.currentIsoWeekKey(),
    ): ActivityFormValidationResult {
        if (!isAdmin && (isEditing || recurrence == ActivityFormRecurrence.RECORRENTE || effectiveRecurrence == ActivityFormRecurrence.RECORRENTE)) {
            return ActivityFormValidationResult.Unauthorized
        }
        val cleanTitle = title.trim()
        val chosenRecurrence = effectiveRecurrence
        val cleanDate = scheduledDate?.trim()?.takeIf { it.isNotEmpty() }
        val cleanTime = scheduledTime?.trim()?.takeIf { it.isNotEmpty() }

        val needsDate = showUniqueScheduleSection &&
            !noDeadline &&
            cleanDate == null &&
            (legacyDeadline == null || legacyDeadline == TaskDeadline.SEM_PRAZO)
        val validDays = WEEKDAY_ORDER.filter { it in selectedDays }
        val needsDays = showRecurringScheduleSection && !isMonthlyRecurrence && validDays.isEmpty()
        val needsMonthDay = showRecurringScheduleSection && isMonthlyRecurrence && (dayOfMonth == null || dayOfMonth !in 1..31)

        val errors = ActivityFormErrors(
            titleRequired = cleanTitle.isEmpty(),
            categoryRequired = category == null,
            effortRequired = effortPoints == null || effortPoints !in VALID_EFFORT_POINTS,
            recurrenceRequired = showTypeSelector && chosenRecurrence == null,
            scheduleDateRequired = needsDate,
            daysOfWeekRequired = needsDays,
            dayOfMonthRequired = needsMonthDay,
        )
        if (errors.hasErrors) return ActivityFormValidationResult.Invalid(errors)

        val chosenCategory = category!!
        val chosenPoints = effortPoints!!
        val submission = when (chosenRecurrence!!) {
            ActivityFormRecurrence.UNICA -> {
                val finalDate = if (noDeadline) null else cleanDate
                val finalTime = if (noDeadline) null else cleanTime
                val finalDeadline = when {
                    noDeadline || finalDate != null -> TaskDeadline.SEM_PRAZO
                    else -> legacyDeadline ?: TaskDeadline.SEM_PRAZO
                }
                if (mode == ActivityFormMode.EDIT_ASSIGNMENT) {
                    val id = targetId?.takeIf { it.isNotBlank() }
                        ?: return ActivityFormValidationResult.Unauthorized
                    ActivityFormSubmission.UpdateWeekly(
                        assignmentId = id,
                        title = cleanTitle,
                        category = chosenCategory,
                        points = chosenPoints,
                        deadline = finalDeadline,
                        dataAgendada = finalDate,
                        horario = finalTime,
                    )
                } else {
                    ActivityFormSubmission.CreateWeekly(
                        title = cleanTitle,
                        category = chosenCategory,
                        points = chosenPoints,
                        deadline = finalDeadline,
                        dataAgendada = finalDate,
                        horario = finalTime,
                    )
                }
            }

            ActivityFormRecurrence.RECORRENTE -> {
                val editingId = if (mode == ActivityFormMode.EDIT_RECURRING) {
                    targetId?.takeIf { it.isNotBlank() }
                        ?: return ActivityFormValidationResult.Unauthorized
                } else {
                    null
                }
                val normalizedInterval = intervalValue.coerceAtLeast(1)
                val normalizedUnit = if (isMonthlyRecurrence) {
                    Task.INTERVAL_UNIT_MONTHS
                } else {
                    Task.INTERVAL_UNIT_WEEKS
                }
                val derivedFrequency = when {
                    isMonthlyRecurrence -> TaskFrequency.MENSAL
                    normalizedInterval == 2 -> TaskFrequency.QUINZENAL
                    normalizedInterval == 1 && validDays.size == WEEKDAY_ORDER.size -> TaskFrequency.DIARIA
                    else -> TaskFrequency.SEMANAL
                }
                ActivityFormSubmission.SaveRecurring(
                    editingId = editingId,
                    title = cleanTitle,
                    category = chosenCategory,
                    points = chosenPoints,
                    frequency = derivedFrequency,
                    diasSemana = if (isMonthlyRecurrence) emptyList() else validDays,
                    horario = cleanTime,
                    intervaloValor = normalizedInterval,
                    intervaloUnidade = normalizedUnit,
                    diaDoMes = if (isMonthlyRecurrence) dayOfMonth else null,
                    semanaReferencia = referenceWeekOrDate.ifBlank { defaultReferenceWeek },
                )
            }
        }
        return ActivityFormValidationResult.Valid(submission)
    }

    companion object {
        val VALID_EFFORT_POINTS = setOf(2, 5, 8)
        val WEEKDAY_ORDER = listOf(
            Calendar.SUNDAY,
            Calendar.MONDAY,
            Calendar.TUESDAY,
            Calendar.WEDNESDAY,
            Calendar.THURSDAY,
            Calendar.FRIDAY,
            Calendar.SATURDAY,
        )
        val WEEKDAY_SHORT_LABELS = mapOf(
            Calendar.SUNDAY to "Dom",
            Calendar.MONDAY to "Seg",
            Calendar.TUESDAY to "Ter",
            Calendar.WEDNESDAY to "Qua",
            Calendar.THURSDAY to "Qui",
            Calendar.FRIDAY to "Sex",
            Calendar.SATURDAY to "Sáb",
        )

        fun forCreate(isAdmin: Boolean): ActivityFormDraft = ActivityFormDraft(
            mode = ActivityFormMode.CREATE,
            isAdmin = isAdmin,
            recurrence = if (isAdmin) null else ActivityFormRecurrence.UNICA,
        )

        fun forEditAssignment(assignment: UiAssignment, isAdmin: Boolean): ActivityFormDraft {
            val cleanDate = assignment.dataAgendada?.trim()?.takeIf { it.isNotEmpty() }
            val cleanTime = assignment.horario?.trim()?.takeIf { it.isNotEmpty() }
            if (cleanDate != null) {
                return ActivityFormDraft(
                    mode = ActivityFormMode.EDIT_ASSIGNMENT,
                    isAdmin = isAdmin,
                    title = assignment.titulo,
                    category = assignment.categoria,
                    effortPoints = assignment.effortLevel.points,
                    recurrence = ActivityFormRecurrence.UNICA,
                    noDeadline = false,
                    scheduledDate = cleanDate,
                    scheduledTime = cleanTime,
                )
            }
            val legacy = assignment.deadline
            if (legacy == null || legacy == TaskDeadline.SEM_PRAZO) {
                return ActivityFormDraft(
                    mode = ActivityFormMode.EDIT_ASSIGNMENT,
                    isAdmin = isAdmin,
                    title = assignment.titulo,
                    category = assignment.categoria,
                    effortPoints = assignment.effortLevel.points,
                    recurrence = ActivityFormRecurrence.UNICA,
                    noDeadline = cleanTime == null,
                    scheduledTime = cleanTime,
                )
            }
            val resolvedDate = resolveLegacyDeadlineDate(legacy, assignment.semana)
            return ActivityFormDraft(
                mode = ActivityFormMode.EDIT_ASSIGNMENT,
                isAdmin = isAdmin,
                title = assignment.titulo,
                category = assignment.categoria,
                effortPoints = assignment.effortLevel.points,
                recurrence = ActivityFormRecurrence.UNICA,
                noDeadline = false,
                scheduledDate = resolvedDate,
                scheduledTime = cleanTime,
                legacyDeadline = if (resolvedDate == null) legacy else null,
            )
        }

        fun forEditRecurring(task: UiRecurringTask, isAdmin: Boolean): ActivityFormDraft {
            val isMonthly = task.intervaloUnidade.equals(Task.INTERVAL_UNIT_MONTHS, ignoreCase = true) ||
                (task.diaDoMes != null && task.diasSemana.isEmpty()) ||
                (task.diasSemana.isEmpty() && task.frequencia == TaskFrequency.MENSAL)

            if (isMonthly) {
                return ActivityFormDraft(
                    mode = ActivityFormMode.EDIT_RECURRING,
                    isAdmin = isAdmin,
                    title = task.titulo,
                    category = task.categoria,
                    effortPoints = task.effortLevel.points,
                    recurrence = ActivityFormRecurrence.RECORRENTE,
                    scheduledTime = task.horario,
                    intervalValue = task.intervaloValor.coerceAtLeast(1),
                    intervalUnit = Task.INTERVAL_UNIT_MONTHS,
                    dayOfMonth = (task.diaDoMes ?: 1).coerceIn(1, 31),
                    referenceWeekOrDate = task.semanaReferencia,
                )
            }

            val days = when {
                task.diasSemana.isNotEmpty() -> task.diasSemana.filter { it in 1..7 }.toSet()
                task.frequencia == TaskFrequency.DIARIA -> WEEKDAY_ORDER.toSet()
                else -> setOf(Calendar.SUNDAY)
            }
            val interval = if (task.diasSemana.isEmpty() && task.frequencia == TaskFrequency.QUINZENAL) {
                maxOf(task.intervaloValor, 2)
            } else {
                task.intervaloValor.coerceAtLeast(1)
            }
            return ActivityFormDraft(
                mode = ActivityFormMode.EDIT_RECURRING,
                isAdmin = isAdmin,
                title = task.titulo,
                category = task.categoria,
                effortPoints = task.effortLevel.points,
                recurrence = ActivityFormRecurrence.RECORRENTE,
                scheduledTime = task.horario,
                selectedDays = days,
                intervalValue = interval,
                intervalUnit = Task.INTERVAL_UNIT_WEEKS,
                referenceWeekOrDate = task.semanaReferencia,
            )
        }

        private fun resolveLegacyDeadlineDate(deadline: TaskDeadline, weekKey: String?): String? {
            if (weekKey.isNullOrBlank()) return null
            val weekDates = DateCycleUtils.datesOfIsoWeek(weekKey)
            if (weekDates.size < 7) return null
            return when (deadline) {
                TaskDeadline.SABADO -> weekDates[5]
                TaskDeadline.DOMINGO -> weekDates[6]
                TaskDeadline.HOJE -> {
                    val cal = Calendar.getInstance()
                    if (DateCycleUtils.currentIsoWeekKey(cal) == weekKey) {
                        String.format(
                            Locale.US,
                            "%04d-%02d-%02d",
                            cal.get(Calendar.YEAR),
                            cal.get(Calendar.MONTH) + 1,
                            cal.get(Calendar.DAY_OF_MONTH),
                        )
                    } else {
                        null
                    }
                }
                TaskDeadline.SEM_PRAZO -> null
            }
        }
    }
}
