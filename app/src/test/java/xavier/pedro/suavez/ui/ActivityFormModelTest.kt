package xavier.pedro.suavez.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xavier.pedro.suavez.data.model.Task
import xavier.pedro.suavez.ui.state.TaskCategory
import xavier.pedro.suavez.ui.state.TaskDeadline
import xavier.pedro.suavez.ui.state.TaskFrequency
import xavier.pedro.suavez.ui.state.UiAssignment
import xavier.pedro.suavez.ui.state.UiRecurringTask
import java.util.Calendar

class ActivityFormModelTest {

    @Test
    fun nonAdminCreateDefaultsToUnicaWithDateAndOptionalTime() {
        val draft = ActivityFormDraft.forCreate(isAdmin = false)
        assertEquals(ActivityFormRecurrence.UNICA, draft.effectiveRecurrence)
        assertFalse(draft.showTypeSelector)
        assertTrue(draft.showUniqueScheduleSection)
        assertFalse(draft.showRecurringScheduleSection)
        assertFalse(draft.noDeadline)
        assertFalse(draft.canDelete)

        val withDateAndTime = draft.copy(
            title = "  Limpar geladeira  ",
            category = TaskCategory.LIMPEZA,
            effortPoints = 5,
        ).withScheduledDate("2026-12-05").withScheduledTime("19:00")

        val result = withDateAndTime.validate()
        assertEquals(
            ActivityFormValidationResult.Valid(
                ActivityFormSubmission.CreateWeekly(
                    title = "Limpar geladeira",
                    category = TaskCategory.LIMPEZA,
                    points = 5,
                    deadline = TaskDeadline.SEM_PRAZO,
                    dataAgendada = "2026-12-05",
                    horario = "19:00",
                ),
            ),
            result,
        )

        val dateOnlyResult = withDateAndTime.withScheduledTime(null).validate()
        assertEquals(
            ActivityFormValidationResult.Valid(
                ActivityFormSubmission.CreateWeekly(
                    title = "Limpar geladeira",
                    category = TaskCategory.LIMPEZA,
                    points = 5,
                    deadline = TaskDeadline.SEM_PRAZO,
                    dataAgendada = "2026-12-05",
                    horario = null,
                ),
            ),
            dateOnlyResult,
        )
    }

    @Test
    fun uniqueActivityWithoutDateRequiresDateUnlessNoDeadlineToggled() {
        val oneOff = ActivityFormDraft.forCreate(isAdmin = true)
            .withRecurrence(ActivityFormRecurrence.UNICA)
            .copy(
                title = "Pagar conta de luz",
                category = TaskCategory.CONTAS,
                effortPoints = 2,
            )

        val invalid = oneOff.validate() as ActivityFormValidationResult.Invalid
        assertTrue(invalid.errors.scheduleDateRequired)
        assertFalse(invalid.errors.daysOfWeekRequired)

        val withNoDeadline = oneOff
            .withScheduledDate("2026-12-10")
            .withScheduledTime("14:30")
            .withNoDeadline(true)

        assertTrue(withNoDeadline.noDeadline)
        assertNull(withNoDeadline.scheduledDate)
        assertNull(withNoDeadline.scheduledTime)

        val valid = withNoDeadline.validate()
        assertEquals(
            ActivityFormValidationResult.Valid(
                ActivityFormSubmission.CreateWeekly(
                    title = "Pagar conta de luz",
                    category = TaskCategory.CONTAS,
                    points = 2,
                    deadline = TaskDeadline.SEM_PRAZO,
                    dataAgendada = null,
                    horario = null,
                ),
            ),
            valid,
        )
    }

    @Test
    fun recurringWeeklyRequiresAtLeastOneDayAndFormatsSummary() {
        val recurring = ActivityFormDraft.forCreate(isAdmin = true)
            .withRecurrence(ActivityFormRecurrence.RECORRENTE)
            .copy(
                title = "Lavar banheiro",
                category = TaskCategory.LIMPEZA,
                effortPoints = 8,
            )

        assertTrue(recurring.showRecurringScheduleSection)
        assertFalse(recurring.showUniqueScheduleSection)

        val missingDays = recurring.validate() as ActivityFormValidationResult.Invalid
        assertTrue(missingDays.errors.daysOfWeekRequired)
        assertFalse(missingDays.errors.scheduleDateRequired)

        val configured = recurring
            .toggleWeekday(Calendar.FRIDAY)
            .toggleWeekday(Calendar.MONDAY)
            .toggleWeekday(Calendar.WEDNESDAY)
            .withScheduledTime("19:00")

        assertEquals("Toda semana: Seg, Qua, Sex · 19:00", configured.recurringSummary())

        val valid = configured.validate(defaultReferenceWeek = "2026-W49")
        assertEquals(
            ActivityFormValidationResult.Valid(
                ActivityFormSubmission.SaveRecurring(
                    editingId = null,
                    title = "Lavar banheiro",
                    category = TaskCategory.LIMPEZA,
                    points = 8,
                    frequency = TaskFrequency.SEMANAL,
                    diasSemana = listOf(Calendar.MONDAY, Calendar.WEDNESDAY, Calendar.FRIDAY),
                    horario = "19:00",
                    intervaloValor = 1,
                    intervaloUnidade = Task.INTERVAL_UNIT_WEEKS,
                    diaDoMes = null,
                    semanaReferencia = "2026-W49",
                ),
            ),
            valid,
        )
    }

    @Test
    fun recurringCustomWeeklyAndMonthlyFormatSummaryAndValidate() {
        val base = ActivityFormDraft.forCreate(isAdmin = true)
            .withRecurrence(ActivityFormRecurrence.RECORRENTE)
            .copy(
                title = "Pagar aluguel",
                category = TaskCategory.CONTAS,
                effortPoints = 5,
            )

        val customBiweekly = base
            .withCustomWeekly(interval = 2, days = setOf(Calendar.SATURDAY))
            .withScheduledTime("10:00")

        assertTrue(customBiweekly.isCustomRecurrence)
        assertFalse(customBiweekly.isMonthlyRecurrence)
        assertEquals("A cada 2 semanas: Sáb · 10:00", customBiweekly.recurringSummary())

        val biweeklySubmission = (customBiweekly.validate(defaultReferenceWeek = "2026-W49")
            as ActivityFormValidationResult.Valid).submission as ActivityFormSubmission.SaveRecurring
        assertEquals(TaskFrequency.QUINZENAL, biweeklySubmission.frequency)
        assertEquals(2, biweeklySubmission.intervaloValor)
        assertEquals(Task.INTERVAL_UNIT_WEEKS, biweeklySubmission.intervaloUnidade)
        assertEquals(listOf(Calendar.SATURDAY), biweeklySubmission.diasSemana)

        val customMonthly = customBiweekly
            .withCustomMonthly(interval = 1, dayOfMonth = 10, referenceDateOrWeek = "2026-12-10")
            .withScheduledTime("09:00")

        assertTrue(customMonthly.isCustomRecurrence)
        assertTrue(customMonthly.isMonthlyRecurrence)
        assertTrue(customMonthly.selectedDays.isEmpty())
        assertEquals("Todo mês no dia 10 · 09:00", customMonthly.recurringSummary())

        val monthlySubmission = (customMonthly.validate(defaultReferenceWeek = "2026-W49")
            as ActivityFormValidationResult.Valid).submission as ActivityFormSubmission.SaveRecurring
        assertEquals(TaskFrequency.MENSAL, monthlySubmission.frequency)
        assertEquals(1, monthlySubmission.intervaloValor)
        assertEquals(Task.INTERVAL_UNIT_MONTHS, monthlySubmission.intervaloUnidade)
        assertEquals(10, monthlySubmission.diaDoMes)
        assertTrue(monthlySubmission.diasSemana.isEmpty())
        assertEquals("2026-12-10", monthlySubmission.semanaReferencia)

        // Tocar um dia da semana volta do modo mensal para semanal
        val backToWeekly = customMonthly.toggleWeekday(Calendar.TUESDAY)
        assertFalse(backToWeekly.isMonthlyRecurrence)
        assertEquals(1, backToWeekly.intervalValue)
        assertNull(backToWeekly.dayOfMonth)
        assertEquals(setOf(Calendar.TUESDAY), backToWeekly.selectedDays)
    }

    @Test
    fun editAssignmentPrefillsScheduledDateOrSemPrazoAndLegacyDeadline() {
        val scheduledAssignment = UiAssignment(
            id = "a10",
            recurringTaskId = "r1",
            titulo = "Limpar cozinha",
            categoria = TaskCategory.LIMPEZA,
            pontos = 5,
            deadline = null,
            dataAgendada = "2026-12-03",
            horario = "18:30",
            semana = "2026-W49",
            assigneeUid = null,
        )
        val scheduledDraft = ActivityFormDraft.forEditAssignment(scheduledAssignment, isAdmin = true)
        assertFalse(scheduledDraft.noDeadline)
        assertEquals("2026-12-03", scheduledDraft.scheduledDate)
        assertEquals("18:30", scheduledDraft.scheduledTime)

        val legacySemPrazo = UiAssignment(
            id = "a42",
            recurringTaskId = null,
            titulo = "Organizar despensa",
            categoria = TaskCategory.OUTRAS,
            pontos = 3,
            deadline = null,
            assigneeUid = null,
        )
        val semPrazoDraft = ActivityFormDraft.forEditAssignment(legacySemPrazo, isAdmin = true)
        assertTrue(semPrazoDraft.noDeadline)
        assertEquals(2, semPrazoDraft.effortPoints)
        assertTrue(semPrazoDraft.canDelete)

        val legacySabado = UiAssignment(
            id = "a99",
            recurringTaskId = null,
            titulo = "Compras do mês",
            categoria = TaskCategory.COMPRAS,
            pontos = 5,
            deadline = TaskDeadline.SABADO,
            semana = "2026-W49",
            assigneeUid = null,
        )
        val sabadoDraft = ActivityFormDraft.forEditAssignment(legacySabado, isAdmin = true)
        assertFalse(sabadoDraft.noDeadline)
        assertEquals("2026-12-05", sabadoDraft.scheduledDate)

        val legacyPastHoje = UiAssignment(
            id = "a100",
            recurringTaskId = null,
            titulo = "Regar plantas",
            categoria = TaskCategory.OUTRAS,
            pontos = 2,
            deadline = TaskDeadline.HOJE,
            semana = "2020-W01",
            assigneeUid = null,
        )
        val pastHojeDraft = ActivityFormDraft.forEditAssignment(legacyPastHoje, isAdmin = true)
        assertFalse(pastHojeDraft.noDeadline)
        assertNull(pastHojeDraft.scheduledDate)
        assertEquals(TaskDeadline.HOJE, pastHojeDraft.legacyDeadline)
        assertTrue(pastHojeDraft.validate(targetId = "a100") is ActivityFormValidationResult.Valid)
    }

    @Test
    fun editRecurringPrefillsNewAndLegacyTasks() {
        val customTask = UiRecurringTask(
            id = "r9",
            titulo = "Tirar lixo",
            categoria = TaskCategory.LIMPEZA,
            pontos = 4,
            frequencia = TaskFrequency.SEMANAL,
            diasSemana = listOf(Calendar.MONDAY, Calendar.THURSDAY),
            horario = "20:00",
            intervaloValor = 1,
            intervaloUnidade = Task.INTERVAL_UNIT_WEEKS,
            semanaReferencia = "2026-W48",
        )
        val draft = ActivityFormDraft.forEditRecurring(customTask, isAdmin = true)
        assertEquals(5, draft.effortPoints)
        assertEquals(setOf(Calendar.MONDAY, Calendar.THURSDAY), draft.selectedDays)
        assertEquals("20:00", draft.scheduledTime)
        assertEquals("2026-W48", draft.referenceWeekOrDate)

        val valid = draft.validate(targetId = "r9")
        assertEquals(
            ActivityFormValidationResult.Valid(
                ActivityFormSubmission.SaveRecurring(
                    editingId = "r9",
                    title = "Tirar lixo",
                    category = TaskCategory.LIMPEZA,
                    points = 5,
                    frequency = TaskFrequency.SEMANAL,
                    diasSemana = listOf(Calendar.MONDAY, Calendar.THURSDAY),
                    horario = "20:00",
                    intervaloValor = 1,
                    intervaloUnidade = Task.INTERVAL_UNIT_WEEKS,
                    diaDoMes = null,
                    semanaReferencia = "2026-W48",
                ),
            ),
            valid,
        )

        val legacyMonthly = UiRecurringTask(
            id = "r10",
            titulo = "Pagar internet",
            categoria = TaskCategory.CONTAS,
            pontos = 2,
            frequencia = TaskFrequency.MENSAL,
        )
        val monthlyDraft = ActivityFormDraft.forEditRecurring(legacyMonthly, isAdmin = true)
        assertTrue(monthlyDraft.isMonthlyRecurrence)
        assertEquals(1, monthlyDraft.dayOfMonth)
    }

    @Test
    fun validateReportsAllMissingFieldsSimultaneously() {
        val adminEmpty = ActivityFormDraft.forCreate(isAdmin = true)
        val invalidAdmin = adminEmpty.validate() as ActivityFormValidationResult.Invalid
        assertTrue(invalidAdmin.errors.titleRequired)
        assertTrue(invalidAdmin.errors.categoryRequired)
        assertTrue(invalidAdmin.errors.effortRequired)
        assertTrue(invalidAdmin.errors.recurrenceRequired)
        assertFalse(invalidAdmin.errors.scheduleDateRequired)
        assertFalse(invalidAdmin.errors.daysOfWeekRequired)

        val recurringEmpty = adminEmpty.withRecurrence(ActivityFormRecurrence.RECORRENTE)
        val invalidRecurring = recurringEmpty.validate() as ActivityFormValidationResult.Invalid
        assertTrue(invalidRecurring.errors.daysOfWeekRequired)
        assertFalse(invalidRecurring.errors.scheduleDateRequired)
    }

    @Test
    fun nonAdminIsUnauthorizedForEditOrRecurring() {
        val editAssignment = ActivityFormDraft(
            mode = ActivityFormMode.EDIT_ASSIGNMENT,
            isAdmin = false,
            title = "Algo",
            category = TaskCategory.LIMPEZA,
            effortPoints = 2,
            noDeadline = true,
        )
        assertEquals(ActivityFormValidationResult.Unauthorized, editAssignment.validate(targetId = "a1"))

        val editRecurring = ActivityFormDraft(
            mode = ActivityFormMode.EDIT_RECURRING,
            isAdmin = false,
            title = "Algo",
            category = TaskCategory.LIMPEZA,
            effortPoints = 2,
            selectedDays = setOf(Calendar.SUNDAY),
        )
        assertEquals(ActivityFormValidationResult.Unauthorized, editRecurring.validate(targetId = "r1"))

        val createRecurring = ActivityFormDraft(
            mode = ActivityFormMode.CREATE,
            isAdmin = false,
            title = "Algo",
            category = TaskCategory.LIMPEZA,
            effortPoints = 2,
            recurrence = ActivityFormRecurrence.RECORRENTE,
            selectedDays = setOf(Calendar.SUNDAY),
        )
        assertEquals(ActivityFormValidationResult.Unauthorized, createRecurring.validate())
    }
}
