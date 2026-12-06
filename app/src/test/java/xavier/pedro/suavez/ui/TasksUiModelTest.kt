package xavier.pedro.suavez.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xavier.pedro.suavez.data.model.HouseRole
import xavier.pedro.suavez.ui.state.SuaVezUiState
import xavier.pedro.suavez.ui.state.TaskCategory
import xavier.pedro.suavez.ui.state.TaskDeadline
import xavier.pedro.suavez.ui.state.TaskFrequency
import xavier.pedro.suavez.ui.state.TasksFilter
import xavier.pedro.suavez.ui.state.UiAssignment
import xavier.pedro.suavez.ui.state.UiHouse
import xavier.pedro.suavez.ui.state.UiMember
import xavier.pedro.suavez.ui.state.UiRecurringTask
import xavier.pedro.suavez.ui.state.UiUser

class TasksUiModelTest {

    private val user = UiUser(uid = "u1", nome = "Ana Clara Silva", email = "ana@example.com")
    private val house = UiHouse(id = "h1", nome = "República Sol", codigoConvite = "SV-1234", semanaNumero = 14)

    @Test
    fun returnsNullWhenUserOrHouseMissing() {
        assertNull(SuaVezUiState(currentUser = null, currentHouse = house).toTasksUiModel())
        assertNull(SuaVezUiState(currentUser = user, currentHouse = null).toTasksUiModel())
    }

    @Test
    fun greetingWeekAndMemberCountDerivedCleanly() {
        val state = SuaVezUiState(
            currentUser = user,
            currentHouse = house,
            members = listOf(
                UiMember("u1", "Ana Clara", HouseRole.ADMIN, 10),
                UiMember("u2", "Bruno", HouseRole.MEMBER, 5),
                UiMember("u3", "Carla", HouseRole.MEMBER, 8),
            ),
        )

        val model = state.toTasksUiModel()!!
        assertEquals("Ana", model.firstName)
        assertEquals(14, model.weekNumber)
        assertEquals(3, model.memberCount)
        assertEquals("República Sol", model.houseName)
    }

    @Test
    fun quotaFractionsHandleNormalZeroAndCompletedCases() {
        val zeroState = SuaVezUiState(currentUser = user, currentHouse = house)
        val zeroModel = zeroState.toTasksUiModel()!!
        assertEquals(0, zeroModel.totalPoints)
        assertEquals(0f, zeroModel.doneFraction, 0.0001f)
        assertEquals(0f, zeroModel.pendingFraction, 0.0001f)
        assertTrue(zeroModel.isQuotaCompleted)

        val partialState = SuaVezUiState(
            currentUser = user,
            currentHouse = house,
            members = listOf(UiMember("u1", "Ana", HouseRole.ADMIN, 5)),
            recurringTasks = listOf(
                UiRecurringTask("r1", "Lavar louça", TaskCategory.LIMPEZA, 10, TaskFrequency.SEMANAL),
            ),
            assignments = listOf(
                assignment("a1", TaskDeadline.HOJE, pontos = 5, assigneeUid = "u1", isDone = true),
                assignment("a2", TaskDeadline.SABADO, pontos = 5, assigneeUid = "u1", isDone = false),
            ),
        )
        val partialModel = partialState.toTasksUiModel()!!
        assertEquals(5, partialModel.donePoints)
        assertEquals(10, partialModel.totalPoints)
        assertEquals(5, partialModel.pendingPoints)
        assertEquals(0.5f, partialModel.doneFraction, 0.0001f)
        assertEquals(0.5f, partialModel.pendingFraction, 0.0001f)
        assertFalse(partialModel.isQuotaCompleted)

        val completedState = partialState.copy(
            assignments = listOf(
                assignment("a1", TaskDeadline.HOJE, pontos = 8, assigneeUid = "u1", isDone = true),
                assignment("a2", TaskDeadline.SABADO, pontos = 2, assigneeUid = "u1", isDone = true),
            ),
        )
        val completedModel = completedState.toTasksUiModel()!!
        assertEquals(10, completedModel.donePoints)
        assertEquals(0, completedModel.pendingPoints)
        assertEquals(1f, completedModel.doneFraction, 0.0001f)
        assertEquals(0f, completedModel.pendingFraction, 0.0001f)
        assertTrue(completedModel.isQuotaCompleted)
    }

    @Test
    fun myTasksOrderedByUrgencyAndSuaVezMarksOnlyFirstPending() {
        val state = SuaVezUiState(
            currentUser = user,
            currentHouse = house,
            assignments = listOf(
                assignment("done_hoje", TaskDeadline.HOJE, pontos = 2, assigneeUid = "u1", isDone = true),
                assignment("pending_domingo", TaskDeadline.DOMINGO, pontos = 5, assigneeUid = "u1", isDone = false),
                assignment("pending_sem_prazo", null, pontos = 2, assigneeUid = "u1", isDone = false),
                assignment("pending_hoje", TaskDeadline.HOJE, pontos = 8, assigneeUid = "u1", isDone = false),
                assignment("other_member", TaskDeadline.HOJE, pontos = 5, assigneeUid = "u2", isDone = false),
            ),
        )

        val model = state.toTasksUiModel()!!
        assertEquals(
            listOf("pending_hoje", "pending_domingo", "pending_sem_prazo", "done_hoje"),
            model.myTasks.map { it.assignment.id },
        )
        assertEquals(3, model.pendingCount)
        assertTrue(model.myTasks[0].isSuaVez)
        assertFalse(model.myTasks[1].isSuaVez)
        assertFalse(model.myTasks[2].isSuaVez)
        assertFalse(model.myTasks[3].isSuaVez)
    }

    @Test
    fun allDoneTasksYieldZeroPendingAndNoSuaVez() {
        val state = SuaVezUiState(
            currentUser = user,
            currentHouse = house,
            assignments = listOf(
                assignment("a1", TaskDeadline.HOJE, pontos = 2, assigneeUid = "u1", isDone = true),
            ),
        )

        val model = state.toTasksUiModel()!!
        assertEquals(0, model.pendingCount)
        assertTrue(model.myTasks.none { it.isSuaVez })
    }

    @Test
    fun houseRhythmCapsAvatarsAtFiveAndOpenPreviewAtTwo() {
        val members = (1..7).map { i ->
            UiMember("u$i", "Morador $i", if (i == 1) HouseRole.ADMIN else HouseRole.MEMBER, i * 2)
        }
        val assignments = listOf(
            assignment("done1", TaskDeadline.HOJE, pontos = 2, assigneeUid = "u1", isDone = true),
            assignment("done2", TaskDeadline.HOJE, pontos = 5, assigneeUid = "u2", isDone = true),
            assignment("mine_pending", TaskDeadline.SABADO, pontos = 5, assigneeUid = "u1", isDone = false),
            assignment("open1", TaskDeadline.HOJE, pontos = 2, assigneeUid = null, isDone = false),
            assignment("open2", TaskDeadline.SABADO, pontos = 5, assigneeUid = null, isDone = false),
            assignment("open3", TaskDeadline.DOMINGO, pontos = 8, assigneeUid = null, isDone = false),
            assignment("open4", TaskDeadline.SEM_PRAZO, pontos = 2, assigneeUid = null, isDone = false),
        )

        val state = SuaVezUiState(
            currentUser = user,
            currentHouse = house,
            members = members,
            assignments = assignments,
        )

        val model = state.toTasksUiModel()!!
        assertEquals(5, model.visibleAvatars.size)
        assertEquals(listOf("u1", "u2", "u3", "u4", "u5"), model.visibleAvatars.map { it.uid })
        assertEquals(2, model.houseDoneCount)
        assertEquals(7, model.houseTotalCount)
        assertEquals(5, model.houseRemainingCount)
        assertEquals(29, model.houseCompletionPercent)
        assertEquals(2f / 7f, model.houseProgressFraction, 0.0001f)
        assertEquals(4, model.openTasksCount)
        assertEquals(listOf("open1", "open2"), model.openPreviewTasks.map { it.id })
        assertEquals(2, model.extraOpenTasksCount)
    }

    @Test
    fun taskCardActionsRespectRoleAndCompletionStatus() {
        val memberState = SuaVezUiState(
            currentUser = user,
            currentHouse = house,
            members = listOf(UiMember("u1", "Ana", HouseRole.MEMBER, 0)),
            assignments = listOf(
                assignment("pending", TaskDeadline.HOJE, pontos = 2, assigneeUid = "u1", isDone = false),
                assignment("done", TaskDeadline.HOJE, pontos = 2, assigneeUid = "u1", isDone = true),
            ),
        )
        val memberModel = memberState.toTasksUiModel()!!
        val memberPending = memberModel.myTasks.first { it.assignment.id == "pending" }
        val memberDone = memberModel.myTasks.first { it.assignment.id == "done" }
        assertTrue(memberPending.canUnclaim)
        assertFalse(memberPending.canEdit)
        assertTrue(memberPending.hasActions)
        assertFalse(memberDone.hasActions)

        val adminState = memberState.copy(
            members = listOf(UiMember("u1", "Ana", HouseRole.ADMIN, 0)),
        )
        val adminModel = adminState.toTasksUiModel()!!
        val adminPending = adminModel.myTasks.first { it.assignment.id == "pending" }
        val adminDone = adminModel.myTasks.first { it.assignment.id == "done" }
        assertTrue(adminPending.canUnclaim)
        assertTrue(adminPending.canEdit)
        assertTrue(adminPending.hasActions)
        assertFalse(adminDone.canUnclaim)
        assertFalse(adminDone.canEdit)
        assertFalse(adminDone.hasActions)
    }

    @Test
    fun nonAdminHidesFiltersAndForcesMineFilter() {
        val state = SuaVezUiState(
            currentUser = user,
            currentHouse = house,
            members = listOf(
                UiMember("u1", "Ana Clara", HouseRole.MEMBER, 0),
                UiMember("u2", "Bruno Lima", HouseRole.ADMIN, 0),
            ),
            assignments = listOf(
                assignment("mine", TaskDeadline.HOJE, pontos = 2, assigneeUid = "u1", isDone = false),
                assignment("other", TaskDeadline.HOJE, pontos = 5, assigneeUid = "u2", isDone = false),
                assignment("open", TaskDeadline.HOJE, pontos = 5, assigneeUid = null, isDone = false),
            ),
            tasksFilter = TasksFilter.All,
        )

        val model = state.toTasksUiModel()!!
        assertFalse(model.showAdminFilters)
        assertTrue(model.filterChips.isEmpty())
        assertEquals(TasksFilter.Mine, model.activeFilter)
        assertEquals(listOf("mine"), model.myTasks.map { it.assignment.id })
        assertNull(model.myTasks.single().assigneeBadge)
    }

    @Test
    fun adminAllFilterShowsAssignedAndOpenTasksWithBadgesAndPermissions() {
        val state = SuaVezUiState(
            currentUser = user,
            currentHouse = house,
            members = listOf(
                UiMember("u1", "Ana Clara", HouseRole.ADMIN, 10),
                UiMember("u2", "Bruno Lima", HouseRole.MEMBER, 5),
            ),
            recurringTasks = listOf(
                UiRecurringTask("r1", "Lavar louça", TaskCategory.LIMPEZA, 10, TaskFrequency.SEMANAL),
            ),
            assignments = listOf(
                assignment("done_other", TaskDeadline.HOJE, pontos = 2, assigneeUid = "u2", isDone = true),
                assignment("pending_other", TaskDeadline.DOMINGO, pontos = 5, assigneeUid = "u2", isDone = false),
                assignment("pending_mine", TaskDeadline.SABADO, pontos = 2, assigneeUid = "u1", isDone = false),
                assignment("open_urgent", TaskDeadline.HOJE, pontos = 8, assigneeUid = null, isDone = false),
            ),
            tasksFilter = TasksFilter.All,
        )

        val model = state.toTasksUiModel()!!
        assertTrue(model.showAdminFilters)
        assertEquals(
            listOf("Minhas", "Todos", "Ana (você)", "Bruno"),
            model.filterChips.map { it.label },
        )
        assertEquals(listOf(false, true, false, false), model.filterChips.map { it.isSelected })
        assertEquals(
            listOf("open_urgent", "pending_mine", "pending_other", "done_other"),
            model.myTasks.map { it.assignment.id },
        )
        assertEquals(3, model.pendingCount)
        assertEquals(5, model.pendingPoints)
        assertEquals(5, model.totalPoints)
        assertEquals(0, model.donePoints)

        val openItem = model.myTasks[0]
        assertEquals(TaskAssigneeBadge.Open, openItem.assigneeBadge)
        assertFalse(openItem.showCheckbox)
        assertFalse(openItem.canToggleDone)
        assertTrue(openItem.canClaim)
        assertFalse(openItem.canUnclaim)
        assertTrue(openItem.canEdit)

        val ownItem = model.myTasks[1]
        assertEquals(TaskAssigneeBadge.Assigned("u1", "Ana"), ownItem.assigneeBadge)
        assertTrue(ownItem.showCheckbox)
        assertTrue(ownItem.canToggleDone)
        assertTrue(ownItem.canUnclaim)
        assertTrue(ownItem.canEdit)

        val otherPending = model.myTasks[2]
        assertEquals(TaskAssigneeBadge.Assigned("u2", "Bruno"), otherPending.assigneeBadge)
        assertTrue(otherPending.showCheckbox)
        assertFalse(otherPending.canToggleDone)
        assertTrue(otherPending.canUnclaim)
        assertTrue(otherPending.canEdit)

        val otherDone = model.myTasks[3]
        assertEquals(TaskAssigneeBadge.Assigned("u2", "Bruno"), otherDone.assigneeBadge)
        assertTrue(otherDone.showCheckbox)
        assertFalse(otherDone.canToggleDone)
        assertFalse(otherDone.hasActions)
    }

    @Test
    fun adminMemberFilterShowsOnlyMemberTasksAndResetsSafelyWhenMissing() {
        val baseState = SuaVezUiState(
            currentUser = user,
            currentHouse = house,
            members = listOf(
                UiMember("u1", "Ana Clara", HouseRole.ADMIN, 10),
                UiMember("u2", "Bruno Lima", HouseRole.MEMBER, 5),
            ),
            assignments = listOf(
                assignment("mine", TaskDeadline.HOJE, pontos = 5, assigneeUid = "u1", isDone = true),
                assignment("bruno_pending", TaskDeadline.SABADO, pontos = 5, assigneeUid = "u2", isDone = false),
                assignment("bruno_done", TaskDeadline.HOJE, pontos = 2, assigneeUid = "u2", isDone = true),
            ),
            tasksFilter = TasksFilter.Member("u2"),
        )

        val memberModel = baseState.toTasksUiModel()!!
        assertEquals(TasksFilter.Member("u2"), memberModel.activeFilter)
        assertEquals("Bruno", memberModel.filteredMemberFirstName)
        assertEquals(listOf("bruno_pending", "bruno_done"), memberModel.myTasks.map { it.assignment.id })
        assertEquals(1, memberModel.pendingCount)
        // Cota do topo continua sendo a do Admin logado
        assertEquals(5, memberModel.donePoints)
        assertEquals(5, memberModel.totalPoints)

        // Se Bruno sair da casa, volta com segurança para Minhas
        val afterRemoval = baseState.copy(members = listOf(UiMember("u1", "Ana Clara", HouseRole.ADMIN, 10)))
            .toTasksUiModel()!!
        assertEquals(TasksFilter.Mine, afterRemoval.activeFilter)
        assertEquals(listOf("mine"), afterRemoval.myTasks.map { it.assignment.id })

        // Se Ana perder papel Admin, volta com segurança para Minhas
        val afterDemotion = baseState.copy(
            members = listOf(
                UiMember("u1", "Ana Clara", HouseRole.MEMBER, 10),
                UiMember("u2", "Bruno Lima", HouseRole.ADMIN, 5),
            ),
        ).toTasksUiModel()!!
        assertEquals(TasksFilter.Mine, afterDemotion.activeFilter)
        assertFalse(afterDemotion.showAdminFilters)
    }

    private fun assignment(
        id: String,
        deadline: TaskDeadline?,
        pontos: Int,
        assigneeUid: String?,
        isDone: Boolean,
    ): UiAssignment = UiAssignment(
        id = id,
        recurringTaskId = null,
        titulo = "Tarefa $id",
        categoria = TaskCategory.LIMPEZA,
        pontos = pontos,
        deadline = deadline,
        assigneeUid = assigneeUid,
        isDone = isDone,
    )
}
