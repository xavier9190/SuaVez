package xavier.pedro.suavez

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import xavier.pedro.suavez.data.model.Assignment
import xavier.pedro.suavez.data.model.AssignmentStatus
import xavier.pedro.suavez.data.model.House
import xavier.pedro.suavez.data.model.HouseRole
import xavier.pedro.suavez.data.model.Member
import xavier.pedro.suavez.data.model.PreferenceLevel
import xavier.pedro.suavez.data.model.Task
import xavier.pedro.suavez.data.model.TaskWeightLevel
import xavier.pedro.suavez.data.model.User
import xavier.pedro.suavez.data.repository.AssignmentRepository
import xavier.pedro.suavez.data.repository.DateCycleUtils
import xavier.pedro.suavez.data.repository.GreedyDecision
import xavier.pedro.suavez.data.repository.HouseRepository
import xavier.pedro.suavez.data.repository.RolloverPlan
import xavier.pedro.suavez.data.repository.SuaVezDataSource
import xavier.pedro.suavez.ui.MainShellDestination
import xavier.pedro.suavez.ui.state.AppDestination
import xavier.pedro.suavez.ui.state.InviteDeepLink
import xavier.pedro.suavez.ui.state.MainTab
import xavier.pedro.suavez.ui.state.SuaVezAppContainer
import xavier.pedro.suavez.ui.state.SuaVezSharedViewModel
import xavier.pedro.suavez.ui.state.SuaVezStateHolder
import xavier.pedro.suavez.ui.state.SuaVezUiState
import xavier.pedro.suavez.ui.state.TaskCategory
import xavier.pedro.suavez.ui.state.TaskDeadline
import xavier.pedro.suavez.ui.state.TaskFrequency
import xavier.pedro.suavez.data.repository.AuthSession
import xavier.pedro.suavez.notifications.HousePushManager
import xavier.pedro.suavez.notifications.ReminderMilestone
import xavier.pedro.suavez.notifications.ScheduledReminder
import xavier.pedro.suavez.notifications.TaskDeadlineNotifications
import xavier.pedro.suavez.notifications.TaskReminderScheduler
import xavier.pedro.suavez.ui.state.TasksFilter
import xavier.pedro.suavez.ui.state.UiUser
import xavier.pedro.suavez.ui.state.isHouseBalanced
import xavier.pedro.suavez.ui.toMainShellUiModel
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import java.util.TimeZone

private const val ADMIN_UID = "u_admin"
private const val MEMBER_UID = "u_membro"
private const val ADMIN_TOKEN = "token_admin"
private const val MEMBER_TOKEN = "token_member"
private const val TEST_HOUSE_ID = "house_test"

class SuaVezStateHolderTest {

    @Test
    fun loginAndNavigationFlow() = runBlocking {
        val fake = FakeSuaVezDataSource()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(dataSource = fake, scope = testScope)
        try {
            assertEquals(AppDestination.Login, state.uiState.value.destination)

            state.signInWithGoogleIdToken(ADMIN_TOKEN)
            assertEquals(AppDestination.Main, state.uiState.value.destination)
            assertEquals(MainTab.TASKS, state.uiState.value.activeTab)
            assertEquals(ADMIN_UID, state.uiState.value.currentUser?.uid)
            assertTrue(state.uiState.value.isAdmin)
            // Sem tarefas mockadas iniciais
            assertTrue(state.uiState.value.recurringTasks.isEmpty())
            assertTrue(state.uiState.value.assignments.isEmpty())

            state.openOpenTasks()
            assertEquals(AppDestination.OpenTasks, state.uiState.value.destination)
            assertEquals(MainTab.TASKS, state.uiState.value.activeTab)

            assertTrue(state.navigateBack())
            assertEquals(AppDestination.Main, state.uiState.value.destination)

            state.selectTab(MainTab.HOUSE)
            assertEquals(MainTab.HOUSE, state.uiState.value.activeTab)
            assertTrue(state.navigateBack())
            assertEquals(MainTab.TASKS, state.uiState.value.activeTab)

            state.signOut()
            assertEquals(AppDestination.Login, state.uiState.value.destination)
            assertNull(state.uiState.value.currentUser)

            state.signInWithGoogleIdToken(MEMBER_TOKEN)
            assertEquals(AppDestination.Main, state.uiState.value.destination)
            assertEquals(MEMBER_UID, state.uiState.value.currentUser?.uid)
            assertFalse(state.uiState.value.isAdmin)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun testProfileWithoutHouseCanCreateOrJoinHouseWithEmptyTasks() = runBlocking {
        val fake = FakeSuaVezDataSource(startWithoutHouse = true)
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(dataSource = fake, scope = testScope)
        try {
            state.signInWithGoogleIdToken(MEMBER_TOKEN)

            assertEquals(AppDestination.NoHouse, state.uiState.value.destination)
            assertEquals(MainTab.HOUSE, state.uiState.value.activeTab)
            assertNull(state.uiState.value.currentHouse)

            // Sem casa não navega para Tarefas nem Preferências
            state.selectTab(MainTab.TASKS)
            assertEquals(MainTab.HOUSE, state.uiState.value.activeTab)

            state.createHouse("República Sol")
            assertEquals(AppDestination.Main, state.uiState.value.destination)
            assertEquals(MainTab.TASKS, state.uiState.value.activeTab)
            assertEquals("República Sol", state.uiState.value.currentHouse?.nome)
            assertTrue(state.uiState.value.isAdmin)
            assertTrue(state.uiState.value.recurringTasks.isEmpty())
            assertTrue(state.uiState.value.assignments.isEmpty())
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun togglingTaskUpdatesMemberPointsAndUndoReverts() = runBlocking {
        val fake = FakeSuaVezDataSource()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(dataSource = fake, scope = testScope)
        try {
            state.signInWithGoogleIdToken(ADMIN_TOKEN)

            state.addWeeklyTask("Lavar louça", TaskCategory.LIMPEZA, 5, TaskDeadline.HOJE)
            val openTask = state.uiState.value.openAssignments.single()
            state.claimOpenTask(openTask.id)

            assertEquals(0, state.uiState.value.myDonePoints)
            assertEquals(5, state.uiState.value.myPendingPoints)
            assertEquals(1, state.uiState.value.myPendingCount)

            state.toggleTaskDone(openTask.id)

            assertEquals(5, state.uiState.value.myDonePoints)
            assertEquals(0, state.uiState.value.myPendingCount)
            assertEquals(5, state.uiState.value.memberWeeklyPoints(ADMIN_UID))
            assertEquals("Desfazer", state.uiState.value.snackbar?.actionLabel)

            state.uiState.value.snackbar?.onAction?.invoke()
            assertEquals(0, state.uiState.value.myDonePoints)
            assertEquals(1, state.uiState.value.myPendingCount)
            assertEquals(0, state.uiState.value.memberWeeklyPoints(ADMIN_UID))
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun claimingAndDistributingPendingTasksRespectsPreferencesAndLoad() = runBlocking {
        val fake = FakeSuaVezDataSource()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(dataSource = fake, scope = testScope)
        try {
            state.signInWithGoogleIdToken(ADMIN_TOKEN)

            state.saveRecurringTask(
                editingId = null,
                title = "Lavar banheiro",
                category = TaskCategory.LIMPEZA,
                points = 8,
                frequency = TaskFrequency.SEMANAL,
            )
            state.saveRecurringTask(
                editingId = null,
                title = "Limpar fogão",
                category = TaskCategory.LIMPEZA,
                points = 5,
                frequency = TaskFrequency.SEMANAL,
            )
            state.saveRecurringTask(
                editingId = null,
                title = "Varrer sala",
                category = TaskCategory.LIMPEZA,
                points = 3,
                frequency = TaskFrequency.SEMANAL,
            )
            val recurringId = state.uiState.value.recurringTasks.first { it.titulo == "Lavar banheiro" }.id
            state.setPreference(recurringId, PreferenceLevel.ODEIO)

            state.addWeeklyTask("Tirar o lixo", TaskCategory.LIMPEZA, 2, TaskDeadline.HOJE)
            assertEquals(4, state.uiState.value.openAssignments.size)

            state.distributePendingTasks()
            assertEquals(0, state.uiState.value.openAssignments.size)

            val bathroomAssignment = state.uiState.value.assignments.first { it.recurringTaskId == recurringId }
            assertEquals(MEMBER_UID, bathroomAssignment.assigneeUid)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun nonAdminCannotModifyRecurringTasksOrDistribute() = runBlocking {
        val fake = FakeSuaVezDataSource()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(dataSource = fake, scope = testScope)
        try {
            state.signInWithGoogleIdToken(MEMBER_TOKEN)

            assertFalse(state.uiState.value.isAdmin)
            state.saveRecurringTask(null, "Teste", TaskCategory.OUTRAS, 2, TaskFrequency.SEMANAL)
            assertEquals(0, state.uiState.value.recurringTasks.size)

            state.addWeeklyTask("Avulsa", TaskCategory.OUTRAS, 2, TaskDeadline.DOMINGO)
            assertEquals(1, state.uiState.value.openAssignments.size)

            state.distributePendingTasks()
            assertEquals(1, state.uiState.value.openAssignments.size)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun recurringTaskCrudAndDeletionRemovesPendingWeekAssignments() = runBlocking {
        val fake = FakeSuaVezDataSource()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(dataSource = fake, scope = testScope)
        try {
            state.signInWithGoogleIdToken(ADMIN_TOKEN)

            state.saveRecurringTask(
                editingId = null,
                title = "Limpar fogão",
                category = TaskCategory.LIMPEZA,
                points = 5,
                frequency = TaskFrequency.SEMANAL,
            )
            assertEquals(1, state.uiState.value.recurringTasks.size)
            assertEquals(1, state.uiState.value.openAssignments.size)

            state.saveRecurringTask(
                editingId = null,
                title = "Aspirar sala",
                category = TaskCategory.LIMPEZA,
                points = 5,
                frequency = TaskFrequency.SEMANAL,
            )
            assertEquals(2, state.uiState.value.recurringTasks.size)
            assertEquals(2, state.uiState.value.openAssignments.size)
            val opened = state.uiState.value.openAssignments.first { it.titulo == "Aspirar sala" }
            assertEquals("Aspirar sala", opened.titulo)

            val aspirarId = opened.recurringTaskId!!
            state.saveRecurringTask(
                editingId = aspirarId,
                title = "Aspirar sala e tapete",
                category = TaskCategory.LIMPEZA,
                points = 8,
                frequency = TaskFrequency.QUINZENAL,
            )
            val editedTask = state.uiState.value.recurringTasks.first { it.id == aspirarId }
            assertEquals("Aspirar sala e tapete", editedTask.titulo)
            assertEquals(8, editedTask.pontos)
            assertEquals(TaskFrequency.QUINZENAL, editedTask.frequencia)
            assertEquals(
                "Aspirar sala e tapete",
                state.uiState.value.openAssignments.first { it.recurringTaskId == aspirarId }.titulo,
            )

            state.deleteRecurringTask(aspirarId)
            assertEquals(1, state.uiState.value.recurringTasks.size)
            assertEquals(1, state.uiState.value.openAssignments.size)
            val deletedAspirar = fake.allTasksForHouse(TEST_HOUSE_ID).first { it.id == aspirarId }
            assertFalse(deletedAspirar.ativa)

            // Tarefa recorrente excluída preserva atribuições já concluídas e não entra na distribuição
            state.saveRecurringTask(
                editingId = null,
                title = "Lavar quintal",
                category = TaskCategory.LIMPEZA,
                points = 5,
                frequency = TaskFrequency.SEMANAL,
            )
            val quintalOpen = state.uiState.value.openAssignments.first { it.titulo == "Lavar quintal" }
            val quintalId = quintalOpen.recurringTaskId!!
            state.claimOpenTask(quintalOpen.id)
            state.toggleTaskDone(quintalOpen.id)

            state.deleteRecurringTask(quintalId)
            assertEquals(1, state.uiState.value.recurringTasks.size)
            assertFalse(fake.allTasksForHouse(TEST_HOUSE_ID).first { it.id == quintalId }.ativa)
            val preservedDone = state.uiState.value.assignments.single { it.recurringTaskId == quintalId }
            assertTrue(preservedDone.isDone)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun preferenceAndBalanceRulesMatchSpec() = runBlocking {
        val fake = FakeSuaVezDataSource()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(dataSource = fake, scope = testScope)
        try {
            state.signInWithGoogleIdToken(ADMIN_TOKEN)
            state.saveRecurringTask(null, "Lavar louça", TaskCategory.LIMPEZA, 3, TaskFrequency.DIARIA)

            val taskId = state.uiState.value.recurringTasks.single().id
            state.setPreference(taskId, PreferenceLevel.GOSTO)
            assertEquals(PreferenceLevel.GOSTO, state.uiState.value.getMyPreference(taskId))

            assertTrue(isHouseBalanced(listOf(34, 32, 31)))
            assertFalse(isHouseBalanced(listOf(40, 20)))

            assertEquals(TaskWeightLevel.LIGHT, TaskWeightLevel.fromPoints(2))
            assertEquals(TaskWeightLevel.MEDIUM, TaskWeightLevel.fromPoints(5))
            assertEquals(TaskWeightLevel.HEAVY, TaskWeightLevel.fromPoints(8))
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun adminCanRenameTransferAndLeaveOrDestroyHouse() = runBlocking {
        val fake = FakeSuaVezDataSource()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(dataSource = fake, scope = testScope)
        try {
            state.signInWithGoogleIdToken(ADMIN_TOKEN)
            state.renameHouse("Casa Nova")
            assertEquals("Casa Nova", state.uiState.value.currentHouse?.nome)

            val member = state.uiState.value.members.first { it.role == HouseRole.MEMBER }
            state.transferAdminAndLeave(member.uid)

            assertEquals(AppDestination.NoHouse, state.uiState.value.destination)
            assertNull(state.uiState.value.currentHouse)

            // Membro agora é admin e pode destruir a casa
            state.signInWithGoogleIdToken(MEMBER_TOKEN)
            assertTrue(state.uiState.value.isAdmin)
            state.destroyHouse()
            assertEquals(AppDestination.NoHouse, state.uiState.value.destination)
            assertNull(state.uiState.value.currentHouse)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun adminCanEditAndDeleteOpenWeeklyTaskButMemberCannot() = runBlocking {
        val fake = FakeSuaVezDataSource()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(dataSource = fake, scope = testScope)
        try {
            state.signInWithGoogleIdToken(ADMIN_TOKEN)
            state.addWeeklyTask("Lavar varanda", TaskCategory.LIMPEZA, 5, TaskDeadline.SABADO)
            val created = state.uiState.value.openAssignments.first { it.titulo == "Lavar varanda" }

            state.updateWeeklyAssignment(
                assignmentId = created.id,
                title = "Lavar varanda e quintal",
                category = TaskCategory.OUTRAS,
                points = 8,
                deadline = TaskDeadline.HOJE,
            )
            val updated = state.uiState.value.openAssignments.first { it.id == created.id }
            assertEquals("Lavar varanda e quintal", updated.titulo)
            assertEquals(TaskCategory.OUTRAS, updated.categoria)
            assertEquals(8, updated.pontos)
            assertEquals(TaskDeadline.HOJE, updated.deadline)

            // Membro comum não pode editar nem excluir tarefa aberta
            state.signOut()
            state.signInWithGoogleIdToken(MEMBER_TOKEN)
            assertFalse(state.uiState.value.isAdmin)
            state.updateWeeklyAssignment(created.id, "Hackeado", TaskCategory.LIMPEZA, 2, TaskDeadline.DOMINGO)
            state.deleteWeeklyAssignment(created.id)
            assertTrue(state.uiState.value.openAssignments.any { it.id == created.id && it.titulo == "Lavar varanda e quintal" })

            // Admin consegue excluir a tarefa aberta
            state.signOut()
            state.signInWithGoogleIdToken(ADMIN_TOKEN)
            state.deleteWeeklyAssignment(created.id)
            assertFalse(state.uiState.value.openAssignments.any { it.id == created.id })
            assertEquals("Atividade excluída", state.uiState.value.snackbar?.message)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun sharedContainerAndViewModelPreserveStateAndObserversAcrossNavigation() = runBlocking {
        val fake = FakeSuaVezDataSource()
        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val container = SuaVezAppContainer(dataSource = fake, appScope = appScope)
        val factory = SuaVezSharedViewModel.factory { container }

        val loginStore = ViewModelStore()
        val mainStore = ViewModelStore()
        try {
            val loginVm = ViewModelProvider(loginStore, factory)[SuaVezSharedViewModel::class.java]
            val mainVm = ViewModelProvider(mainStore, factory)[SuaVezSharedViewModel::class.java]

            assertSame(loginVm.stateHolder, mainVm.stateHolder)
            assertSame(loginVm.uiState, mainVm.uiState)

            loginVm.stateHolder.signInWithGoogleIdToken(ADMIN_TOKEN)
            assertEquals(AppDestination.Main, mainVm.uiState.value.destination)

            // Simula LoginActivity.finish() limpando seu ViewModelStore: observadores continuam ativos
            loginStore.clear()

            mainVm.stateHolder.addWeeklyTask("Regar plantas", TaskCategory.OUTRAS, 2, TaskDeadline.HOJE)
            assertEquals(1, mainVm.uiState.value.openAssignments.size)
            assertEquals("Regar plantas", mainVm.uiState.value.openAssignments.single().titulo)
        } finally {
            mainStore.clear()
            appScope.cancel()
        }
    }

    @Test
    fun noHouseUserCanJoinExistingHouseByCodeAndHandleInvalidCode() = runBlocking {
        val fake = FakeSuaVezDataSource(startWithoutHouse = true)
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(dataSource = fake, scope = testScope)
        try {
            state.signInWithGoogleIdToken(ADMIN_TOKEN)
            state.createHouse("Casa Compartilhada")
            val inviteCode = state.uiState.value.currentHouse?.codigoConvite
            assertNotNull(inviteCode)
            state.signOut()

            state.signInWithGoogleIdToken(MEMBER_TOKEN)
            assertEquals(AppDestination.NoHouse, state.uiState.value.destination)
            assertNull(state.uiState.value.currentHouse)

            state.joinHouseByCode("SV-9999")
            assertEquals(AppDestination.NoHouse, state.uiState.value.destination)
            assertNull(state.uiState.value.currentHouse)
            assertTrue(state.uiState.value.snackbar?.message?.contains("Nenhuma casa encontrada") == true)

            val rawNormalizedInput = inviteCode!!.replace("-", "").lowercase(Locale.ROOT)
            state.joinHouseByCode(rawNormalizedInput)
            assertEquals(AppDestination.Main, state.uiState.value.destination)
            assertEquals(MainTab.TASKS, state.uiState.value.activeTab)
            assertEquals(inviteCode, state.uiState.value.currentHouse?.codigoConvite)
            assertFalse(state.uiState.value.isAdmin)
            assertTrue(state.uiState.value.snackbar?.message?.contains("Você entrou na") == true)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun noHouseProfileTabNavigationAndBackBehavior() = runBlocking {
        val fake = FakeSuaVezDataSource(startWithoutHouse = true)
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(dataSource = fake, scope = testScope)
        try {
            state.signInWithGoogleIdToken(MEMBER_TOKEN)
            assertEquals(AppDestination.NoHouse, state.uiState.value.destination)
            assertEquals(MainTab.HOUSE, state.uiState.value.activeTab)

            state.selectTab(MainTab.PROFILE)
            assertEquals(AppDestination.NoHouse, state.uiState.value.destination)
            assertEquals(MainTab.PROFILE, state.uiState.value.activeTab)

            assertTrue(state.navigateBack())
            assertEquals(AppDestination.NoHouse, state.uiState.value.destination)
            assertEquals(MainTab.HOUSE, state.uiState.value.activeTab)

            assertFalse(state.navigateBack())
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun mainShellUiModelMapsTabsTopBarAndDestinationsCorrectly() = runBlocking {
        val fake = FakeSuaVezDataSource(startWithoutHouse = true)
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(dataSource = fake, scope = testScope)
        try {
            state.signInWithGoogleIdToken(ADMIN_TOKEN)

            val noHouseShell = state.uiState.value.toMainShellUiModel()
            assertFalse(noHouseShell.hasHouse)
            assertEquals(listOf(MainTab.HOUSE, MainTab.PROFILE), noHouseShell.visibleTabs)
            assertEquals(MainTab.HOUSE, noHouseShell.selectedTab)
            assertEquals(MainShellDestination.NO_HOUSE, noHouseShell.destination)
            assertTrue(noHouseShell.showTopBar)
            assertNull(noHouseShell.houseTitle)
            assertNotNull(noHouseShell.avatarUser)

            state.selectTab(MainTab.PROFILE)
            val noHouseProfileShell = state.uiState.value.toMainShellUiModel()
            assertEquals(listOf(MainTab.HOUSE, MainTab.PROFILE), noHouseProfileShell.visibleTabs)
            assertEquals(MainTab.PROFILE, noHouseProfileShell.selectedTab)
            assertEquals(MainShellDestination.PROFILE, noHouseProfileShell.destination)
            assertNull(noHouseProfileShell.avatarUser)

            state.createHouse("Casa dos Amigos")
            val mainTasksShell = state.uiState.value.toMainShellUiModel()
            assertTrue(mainTasksShell.hasHouse)
            assertEquals(
                listOf(MainTab.TASKS, MainTab.PREFERENCES, MainTab.HOUSE, MainTab.PROFILE),
                mainTasksShell.visibleTabs,
            )
            assertEquals(MainTab.TASKS, mainTasksShell.selectedTab)
            assertEquals(MainShellDestination.TASKS, mainTasksShell.destination)
            assertTrue(mainTasksShell.showTopBar)
            assertEquals("Casa dos Amigos", mainTasksShell.houseTitle)
            assertNotNull(mainTasksShell.avatarUser)

            state.selectTab(MainTab.PROFILE)
            val mainProfileShell = state.uiState.value.toMainShellUiModel()
            assertEquals(MainShellDestination.PROFILE, mainProfileShell.destination)
            assertNull(mainProfileShell.avatarUser)

            state.openOpenTasks()
            val openTasksShell = state.uiState.value.toMainShellUiModel()
            assertEquals(MainShellDestination.OPEN_TASKS, openTasksShell.destination)
            assertEquals(MainTab.TASKS, openTasksShell.selectedTab)
            assertFalse(openTasksShell.showTopBar)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun signInAsClearsPriorLoginErrorSnackbarOnSubsequentSuccess() = runBlocking {
        val fake = FakeSuaVezDataSource()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(dataSource = fake, scope = testScope)
        try {
            fake.nextSignInError = IllegalStateException("Falha simulada de rede")
            state.signInWithGoogleIdToken(ADMIN_TOKEN)
            assertNull(state.uiState.value.currentUser)
            assertTrue(state.uiState.value.snackbar?.message?.contains("Erro ao entrar") == true)

            state.signInWithGoogleIdToken(ADMIN_TOKEN)
            assertNotNull(state.uiState.value.currentUser)
            assertNull(state.uiState.value.snackbar)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun signOutClearsActiveSnackbar() = runBlocking {
        val fake = FakeSuaVezDataSource()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(dataSource = fake, scope = testScope)
        try {
            state.signInWithGoogleIdToken(ADMIN_TOKEN)
            state.addWeeklyTask("Lavar louça", TaskCategory.LIMPEZA, 5, TaskDeadline.HOJE)
            val openTask = state.uiState.value.openAssignments.single()
            state.claimOpenTask(openTask.id)
            state.toggleTaskDone(openTask.id)
            assertNotNull(state.uiState.value.snackbar)

            state.signOut()
            assertNull(state.uiState.value.currentUser)
            assertNull(state.uiState.value.snackbar)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun mainShellUiModelGuardsOpenTasksWithoutHouse() {
        val uiState = SuaVezUiState(
            currentUser = UiUser(uid = "u_1", nome = "Ana", email = "ana@suavez.app"),
            currentHouse = null,
            activeTab = MainTab.TASKS,
            destination = AppDestination.OpenTasks,
        )

        val shell = uiState.toMainShellUiModel()

        assertFalse(shell.hasHouse)
        assertEquals(MainTab.HOUSE, shell.selectedTab)
        assertEquals(MainShellDestination.NO_HOUSE, shell.destination)
        assertTrue(shell.showTopBar)
    }

    @Test
    fun startSignInCompletesRolloverAndStartsObservingHouseWhenLoginScopeIsCancelled() = runBlocking {
        val fake = FakeSuaVezDataSource()
        fake.addWeeklyTask(
            houseId = TEST_HOUSE_ID,
            title = "Limpar cozinha",
            category = TaskCategory.LIMPEZA,
            points = 5,
            deadline = TaskDeadline.HOJE,
            createdByUid = ADMIN_UID,
            semana = DateCycleUtils.currentIsoWeekKey(),
        )
        val rolloverStarted = CompletableDeferred<Unit>()
        val rolloverRelease = CompletableDeferred<Unit>()
        fake.rolloverStarted = rolloverStarted
        fake.rolloverRelease = rolloverRelease

        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val container = SuaVezAppContainer(dataSource = fake, appScope = appScope)
        val factory = SuaVezSharedViewModel.factory { container }
        val loginStore = ViewModelStore()
        val mainStore = ViewModelStore()
        val loginActivityScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val loginVm = ViewModelProvider(loginStore, factory)[SuaVezSharedViewModel::class.java]
            val mainVm = ViewModelProvider(mainStore, factory)[SuaVezSharedViewModel::class.java]

            // Simula LoginActivity observando currentUser != null e chamando finish() imediatamente
            loginActivityScope.launch {
                loginVm.uiState.collect { state ->
                    if (state.currentUser != null) {
                        loginStore.clear()
                        loginActivityScope.cancel()
                    }
                }
            }

            loginVm.stateHolder.startGoogleSignIn(ADMIN_TOKEN)
            rolloverStarted.await()

            assertNotNull(mainVm.uiState.value.currentUser)
            assertFalse(loginVm.viewModelScope.isActive)
            assertFalse(fake.ensureCurrentWeekCompleted)
            assertTrue(mainVm.uiState.value.assignments.isEmpty())

            rolloverRelease.complete(Unit)

            assertTrue(fake.ensureCurrentWeekCompleted)
            assertFalse(mainVm.uiState.value.isAuthenticating)
            assertNull(mainVm.uiState.value.snackbar)
            assertEquals(listOf("Limpar cozinha"), mainVm.uiState.value.assignments.map { it.titulo })
        } finally {
            loginActivityScope.cancel()
            loginStore.clear()
            mainStore.clear()
            appScope.cancel()
        }
    }

    @Test
    fun setPreferencePersistsShowsSnackbarHandlesErrorsAndSkipsNoOp() = runBlocking {
        val fake = FakeSuaVezDataSource()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(dataSource = fake, scope = testScope)
        try {
            state.signInWithGoogleIdToken(ADMIN_TOKEN)
            state.saveRecurringTask(null, "Lavar banheiro", TaskCategory.LIMPEZA, 8, TaskFrequency.SEMANAL)
            val taskId = state.uiState.value.recurringTasks.single().id
            state.clearSnackbar()

            // Tocar no nível padrão já ativo (TANTO_FAZ) não grava nem dispara snackbar
            state.setPreference(taskId, PreferenceLevel.TANTO_FAZ)
            assertEquals(0, fake.updatePreferenceCalls)
            assertNull(state.uiState.value.snackbar)

            // Alterar para GOSTO persiste e exibe snackbar
            state.setPreference(taskId, PreferenceLevel.GOSTO)
            assertEquals(1, fake.updatePreferenceCalls)
            assertEquals(PreferenceLevel.GOSTO, state.uiState.value.getMyPreference(taskId))
            assertEquals("Preferência salva", state.uiState.value.snackbar?.message)

            // Tocar no mesmo nível já salvo não repete escrita
            state.clearSnackbar()
            state.setPreference(taskId, PreferenceLevel.GOSTO)
            assertEquals(1, fake.updatePreferenceCalls)
            assertNull(state.uiState.value.snackbar)

            // Falha ao persistir exibe erro
            fake.nextPreferenceError = IllegalStateException("offline")
            state.setPreference(taskId, PreferenceLevel.ODEIO)
            assertEquals(2, fake.updatePreferenceCalls)
            assertEquals(PreferenceLevel.GOSTO, state.uiState.value.getMyPreference(taskId))
            assertTrue(
                state.uiState.value.snackbar?.message?.startsWith("Erro ao salvar preferência:") == true,
            )
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun setPreferenceEnforcesTwentyPercentOdeioLimitAndAllowsReallocation() = runBlocking {
        val fake = FakeSuaVezDataSource()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(dataSource = fake, scope = testScope)
        try {
            state.signInWithGoogleIdToken(ADMIN_TOKEN)
            state.saveRecurringTask(null, "Lavar banheiro", TaskCategory.LIMPEZA, 8, TaskFrequency.SEMANAL)
            state.saveRecurringTask(null, "Limpar fogão", TaskCategory.LIMPEZA, 5, TaskFrequency.SEMANAL)
            state.saveRecurringTask(null, "Tirar lixo", TaskCategory.LIMPEZA, 2, TaskFrequency.SEMANAL)
            val tasks = state.uiState.value.recurringTasks
            val t1 = tasks[0].id
            val t2 = tasks[1].id
            state.clearSnackbar()

            // Com 3 tarefas, limite de ODEIO é 1: primeira marcação funciona
            state.setPreference(t1, PreferenceLevel.ODEIO)
            assertEquals(1, fake.updatePreferenceCalls)
            assertEquals(PreferenceLevel.ODEIO, state.uiState.value.getMyPreference(t1))

            // Tentar marcar uma segunda tarefa como ODEIO é bloqueado
            state.clearSnackbar()
            state.setPreference(t2, PreferenceLevel.ODEIO)
            assertEquals(1, fake.updatePreferenceCalls)
            assertEquals(PreferenceLevel.TANTO_FAZ, state.uiState.value.getMyPreference(t2))
            assertTrue(state.uiState.value.snackbar?.message?.contains("realocar", ignoreCase = true) == true)

            // Realocar t1 para TANTO_FAZ libera a vaga e permite marcar t2 como ODEIO
            state.setPreference(t1, PreferenceLevel.TANTO_FAZ)
            state.setPreference(t2, PreferenceLevel.ODEIO)
            assertEquals(3, fake.updatePreferenceCalls)
            assertEquals(PreferenceLevel.ODEIO, state.uiState.value.getMyPreference(t2))
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun adminCanRenameTransferAndDestroyHouseWithValidationGuards() = runBlocking {
        val fake = FakeSuaVezDataSource()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(dataSource = fake, scope = testScope)
        try {
            state.signInWithGoogleIdToken(ADMIN_TOKEN)
            val originalName = state.uiState.value.currentHouse?.nome

            // Nome com menos de 2 caracteres não dispara alteração
            state.renameHouse(" A ")
            assertEquals(originalName, state.uiState.value.currentHouse?.nome)

            // Nome válido renomeia a casa
            state.renameHouse("  República Central  ")
            assertEquals("República Central", state.uiState.value.currentHouse?.nome)
            assertEquals("Casa renomeada para \"República Central\"", state.uiState.value.snackbar?.message)

            // Admin não pode sair usando leaveHouseAsMember sem transferir administração
            state.leaveHouseAsMember()
            assertNotNull(state.uiState.value.currentHouse)

            // Transferir para si mesmo ou UID inexistente é ignorado
            state.transferAdminAndLeave(ADMIN_UID)
            assertNotNull(state.uiState.value.currentHouse)
            state.transferAdminAndLeave("uid_inexistente")
            assertNotNull(state.uiState.value.currentHouse)

            // Tarefa pendente do admin que transferiu e saiu volta para tarefas abertas
            state.addWeeklyTask("Passar pano", TaskCategory.LIMPEZA, 5, TaskDeadline.HOJE)
            val adminPendingId = state.uiState.value.openAssignments.single().id
            state.claimOpenTask(adminPendingId)
            assertEquals(1, state.uiState.value.myAssignments.size)

            // Transferir administração para outro morador redireciona admin para NoHouse
            state.transferAdminAndLeave(MEMBER_UID)
            assertNull(state.uiState.value.currentHouse)
            assertEquals(AppDestination.NoHouse, state.uiState.value.destination)
            assertEquals(MainTab.HOUSE, state.uiState.value.activeTab)
            assertEquals("Você saiu da casa", state.uiState.value.snackbar?.message)

            // Antigo membro agora é admin, vê a tarefa reaberta e pode destruir a casa
            state.signOut()
            state.signInWithGoogleIdToken(MEMBER_TOKEN)
            assertTrue(state.uiState.value.isAdmin)
            assertEquals(listOf(adminPendingId), state.uiState.value.openAssignments.map { it.id })
            state.destroyHouse()
            assertNull(state.uiState.value.currentHouse)
            assertEquals(AppDestination.NoHouse, state.uiState.value.destination)
            assertEquals("Casa excluída", state.uiState.value.snackbar?.message)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun memberCanLeaveHouseAndCannotRenameTransferOrDestroy() = runBlocking {
        val fake = FakeSuaVezDataSource()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(dataSource = fake, scope = testScope)
        try {
            state.signInWithGoogleIdToken(ADMIN_TOKEN)
            state.addWeeklyTask("Lavar louça", TaskCategory.LIMPEZA, 5, TaskDeadline.HOJE)
            val originalName = state.uiState.value.currentHouse!!.nome
            state.signOut()

            state.signInWithGoogleIdToken(MEMBER_TOKEN)
            assertFalse(state.uiState.value.isAdmin)
            val taskId = state.uiState.value.openAssignments.single().id
            state.claimOpenTask(taskId)

            // Morador comum não consegue renomear, transferir nem destruir a casa
            state.renameHouse("Casa Hackeada")
            assertEquals(originalName, state.uiState.value.currentHouse?.nome)
            state.transferAdminAndLeave(ADMIN_UID)
            assertNotNull(state.uiState.value.currentHouse)
            state.destroyHouse()
            assertNotNull(state.uiState.value.currentHouse)

            // Morador comum consegue sair da casa e é redirecionado para NoHouse
            state.leaveHouseAsMember()
            assertNull(state.uiState.value.currentHouse)
            assertEquals(AppDestination.NoHouse, state.uiState.value.destination)
            assertEquals(MainTab.HOUSE, state.uiState.value.activeTab)
            assertEquals("Você saiu da casa", state.uiState.value.snackbar?.message)

            // Tarefa pendente do morador que saiu voltou para tarefas abertas
            state.signOut()
            state.signInWithGoogleIdToken(ADMIN_TOKEN)
            assertEquals(1, state.uiState.value.openAssignments.size)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun restoreSessionWithActiveHouseNavigatesToMain() = runBlocking {
        val fake = FakeSuaVezDataSource(initialActiveUid = ADMIN_UID)
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(dataSource = fake, scope = testScope)
        try {
            state.restoreSession()

            assertEquals(AppDestination.Main, state.uiState.value.destination)
            assertEquals(MainTab.TASKS, state.uiState.value.activeTab)
            assertEquals(ADMIN_UID, state.uiState.value.currentUser?.uid)
            assertEquals("https://example.com/admin.jpg", state.uiState.value.currentUser?.fotoUrl)
            assertEquals(TEST_HOUSE_ID, state.uiState.value.currentHouse?.id)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun restoreSessionWithoutHouseNavigatesToNoHouse() = runBlocking {
        val fake = FakeSuaVezDataSource(startWithoutHouse = true, initialActiveUid = MEMBER_UID)
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(dataSource = fake, scope = testScope)
        try {
            state.restoreSession()

            assertEquals(AppDestination.NoHouse, state.uiState.value.destination)
            assertEquals(MainTab.HOUSE, state.uiState.value.activeTab)
            assertEquals(MEMBER_UID, state.uiState.value.currentUser?.uid)
            assertNull(state.uiState.value.currentHouse)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun restoreSessionWithoutActiveUserStaysOnLogin() = runBlocking {
        val fake = FakeSuaVezDataSource(initialActiveUid = null)
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(dataSource = fake, scope = testScope)
        try {
            state.restoreSession()

            assertEquals(AppDestination.Login, state.uiState.value.destination)
            assertNull(state.uiState.value.currentUser)
            assertFalse(state.uiState.value.isAuthenticating)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun googleSignInPreservesExistingCurrentHouseIdAndLoadsPhoto() = runBlocking {
        val fake = FakeSuaVezDataSource()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(dataSource = fake, scope = testScope)
        try {
            state.signInWithGoogleIdToken(ADMIN_TOKEN)
            assertEquals(TEST_HOUSE_ID, state.uiState.value.currentHouse?.id)
            assertEquals("https://example.com/admin.jpg", state.uiState.value.currentUser?.fotoUrl)

            state.signOut()
            assertEquals(AppDestination.Login, state.uiState.value.destination)
            assertEquals(1, fake.signOutCalls)

            // Re-login com a mesma conta deve preservar currentHouseId existente
            state.signInWithGoogleIdToken(ADMIN_TOKEN)
            assertEquals(AppDestination.Main, state.uiState.value.destination)
            assertEquals(TEST_HOUSE_ID, state.uiState.value.currentHouse?.id)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun googleSignInFailureShowsErrorAndStaysOnLogin() = runBlocking {
        val fake = FakeSuaVezDataSource()
        fake.nextSignInError = IllegalStateException("Token Google inválido")
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(dataSource = fake, scope = testScope)
        try {
            state.signInWithGoogleIdToken(ADMIN_TOKEN)

            assertEquals(AppDestination.Login, state.uiState.value.destination)
            assertNull(state.uiState.value.currentUser)
            assertFalse(state.uiState.value.isAuthenticating)
            assertTrue(state.uiState.value.snackbar?.message?.contains("Token Google inválido") == true)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun restoreSessionIfNeededIsIdempotentAndResetsOnSignOut() = runBlocking {
        val fake = FakeSuaVezDataSource(initialActiveUid = null)
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(dataSource = fake, scope = testScope)
        try {
            state.restoreSessionIfNeeded()
            assertEquals(1, fake.restoreCalls)
            assertEquals(AppDestination.Login, state.uiState.value.destination)

            // Segunda chamada na mesma sessão deslogada não deve consultar novamente
            fake.activeUid = ADMIN_UID
            state.restoreSessionIfNeeded()
            assertEquals(1, fake.restoreCalls)
            assertNull(state.uiState.value.currentUser)

            // Após login e signOut, restoreSessionIfNeeded deve voltar a restaurar
            state.signInWithGoogleIdToken(ADMIN_TOKEN)
            state.signOut()
            fake.activeUid = ADMIN_UID
            state.restoreSessionIfNeeded()
            assertEquals(2, fake.restoreCalls)
            assertEquals(ADMIN_UID, state.uiState.value.currentUser?.uid)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun claimingOpenTaskSchedulesEligibleDeadlinesAndIgnoresIneligibleOrPastOnes() = runBlocking {
        val zoneId = ZoneId.of("America/Recife")
        val timeZone = TimeZone.getTimeZone(zoneId)
        val mondayW16 = ZonedDateTime.of(2026, 4, 13, 8, 0, 0, 0, zoneId).toInstant().toEpochMilli()
        val expectedFriday9am = ZonedDateTime.of(2026, 4, 17, 9, 0, 0, 0, zoneId).toInstant().toEpochMilli()
        val expectedSaturday8am = ZonedDateTime.of(2026, 4, 18, 8, 0, 0, 0, zoneId).toInstant().toEpochMilli()
        val expectedSaturday9am = ZonedDateTime.of(2026, 4, 18, 9, 0, 0, 0, zoneId).toInstant().toEpochMilli()
        val expectedSunday8am = ZonedDateTime.of(2026, 4, 19, 8, 0, 0, 0, zoneId).toInstant().toEpochMilli()
        var currentNow = mondayW16

        val fake = FakeSuaVezDataSource(initialWeekKey = "2026-W16")
        val scheduler = FakeTaskReminderScheduler()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(
            dataSource = fake,
            scope = testScope,
            reminderScheduler = scheduler,
            nowProvider = { currentNow },
            timeZoneProvider = { timeZone },
        )
        try {
            state.signInWithGoogleIdToken(ADMIN_TOKEN)
            state.addWeeklyTask("Lavar banheiro", TaskCategory.LIMPEZA, 8, TaskDeadline.SABADO)
            state.addWeeklyTask("Fazer feira", TaskCategory.COMPRAS, 5, TaskDeadline.DOMINGO)
            state.addWeeklyTask("Tirar lixo", TaskCategory.LIMPEZA, 2, TaskDeadline.HOJE)
            state.addWeeklyTask("Organizar armário", TaskCategory.OUTRAS, 2, TaskDeadline.SEM_PRAZO)

            val byTitle = state.uiState.value.openAssignments.associateBy { it.titulo }
            val banheiroId = byTitle.getValue("Lavar banheiro").id
            val feiraId = byTitle.getValue("Fazer feira").id
            state.claimOpenTask(banheiroId)
            state.claimOpenTask(feiraId)
            state.claimOpenTask(byTitle.getValue("Tirar lixo").id)
            state.claimOpenTask(byTitle.getValue("Organizar armário").id)

            assertEquals(4, scheduler.scheduled.size)
            assertEquals(
                ScheduledReminder(banheiroId, ReminderMilestone.BEFORE_24H, "Lavar banheiro", expectedFriday9am),
                scheduler.scheduled[banheiroId to ReminderMilestone.BEFORE_24H],
            )
            assertEquals(
                ScheduledReminder(banheiroId, ReminderMilestone.BEFORE_1H, "Lavar banheiro", expectedSaturday8am),
                scheduler.scheduled[banheiroId to ReminderMilestone.BEFORE_1H],
            )
            assertEquals(
                ScheduledReminder(feiraId, ReminderMilestone.BEFORE_24H, "Fazer feira", expectedSaturday9am),
                scheduler.scheduled[feiraId to ReminderMilestone.BEFORE_24H],
            )
            assertEquals(
                ScheduledReminder(feiraId, ReminderMilestone.BEFORE_1H, "Fazer feira", expectedSunday8am),
                scheduler.scheduled[feiraId to ReminderMilestone.BEFORE_1H],
            )

            // Com relógio após sexta 09:00 e antes de sábado 08:00, nova tarefa SABADO agenda apenas 1h
            currentNow = expectedFriday9am + 60_000L
            state.addWeeklyTask("Lavar quintal", TaskCategory.LIMPEZA, 5, TaskDeadline.SABADO)
            val lateId = state.uiState.value.openAssignments.first { it.titulo == "Lavar quintal" }.id
            state.claimOpenTask(lateId)
            assertNull(scheduler.scheduled[lateId to ReminderMilestone.BEFORE_24H])
            assertEquals(
                ScheduledReminder(lateId, ReminderMilestone.BEFORE_1H, "Lavar quintal", expectedSaturday8am),
                scheduler.scheduled[lateId to ReminderMilestone.BEFORE_1H],
            )

            // Com relógio após sábado 08:00, nenhum marco é agendado
            currentNow = expectedSaturday8am + 60_000L
            state.addWeeklyTask("Lavar varanda", TaskCategory.LIMPEZA, 5, TaskDeadline.SABADO)
            val expiredId = state.uiState.value.openAssignments.first { it.titulo == "Lavar varanda" }.id
            state.claimOpenTask(expiredId)
            assertTrue(scheduler.forAssignment(expiredId).isEmpty())
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun greedyDistributionSchedulesRemindersOnlyForCurrentUser() = runBlocking {
        val zoneId = ZoneId.of("America/Recife")
        val timeZone = TimeZone.getTimeZone(zoneId)
        val mondayW16 = ZonedDateTime.of(2026, 4, 13, 8, 0, 0, 0, zoneId).toInstant().toEpochMilli()
        val expectedFriday9am = ZonedDateTime.of(2026, 4, 17, 9, 0, 0, 0, zoneId).toInstant().toEpochMilli()
        val expectedSaturday8am = ZonedDateTime.of(2026, 4, 18, 8, 0, 0, 0, zoneId).toInstant().toEpochMilli()

        val fake = FakeSuaVezDataSource(initialWeekKey = "2026-W16")
        val scheduler = FakeTaskReminderScheduler()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(
            dataSource = fake,
            scope = testScope,
            reminderScheduler = scheduler,
            nowProvider = { mondayW16 },
            timeZoneProvider = { timeZone },
        )
        try {
            state.signInWithGoogleIdToken(ADMIN_TOKEN)
            state.addWeeklyTask("Tarefa pesada", TaskCategory.LIMPEZA, 8, TaskDeadline.SABADO)
            state.addWeeklyTask("Tarefa média", TaskCategory.COMPRAS, 5, TaskDeadline.SABADO)

            state.distributePendingTasks()

            val myAssigned = state.uiState.value.assignments.filter { it.assigneeUid == ADMIN_UID }
            val otherAssigned = state.uiState.value.assignments.filter { it.assigneeUid == MEMBER_UID }
            assertEquals(1, myAssigned.size)
            assertEquals(1, otherAssigned.size)
            val myId = myAssigned.first().id
            assertEquals(
                setOf(
                    myId to ReminderMilestone.BEFORE_24H,
                    myId to ReminderMilestone.BEFORE_1H,
                ),
                scheduler.scheduled.keys,
            )
            assertEquals(expectedFriday9am, scheduler.scheduled[myId to ReminderMilestone.BEFORE_24H]?.triggerAtMillis)
            assertEquals(expectedSaturday8am, scheduler.scheduled[myId to ReminderMilestone.BEFORE_1H]?.triggerAtMillis)
            assertTrue(scheduler.forAssignment(otherAssigned.first().id).isEmpty())
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun editingTitleOrDeadlineReschedulesOrCancelsAndDeletingCancels() = runBlocking {
        val zoneId = ZoneId.of("America/Recife")
        val timeZone = TimeZone.getTimeZone(zoneId)
        val mondayW16 = ZonedDateTime.of(2026, 4, 13, 8, 0, 0, 0, zoneId).toInstant().toEpochMilli()
        val expectedFriday9am = ZonedDateTime.of(2026, 4, 17, 9, 0, 0, 0, zoneId).toInstant().toEpochMilli()
        val expectedSaturday8am = ZonedDateTime.of(2026, 4, 18, 8, 0, 0, 0, zoneId).toInstant().toEpochMilli()
        val expectedSaturday9am = ZonedDateTime.of(2026, 4, 18, 9, 0, 0, 0, zoneId).toInstant().toEpochMilli()
        val expectedSunday8am = ZonedDateTime.of(2026, 4, 19, 8, 0, 0, 0, zoneId).toInstant().toEpochMilli()

        val fake = FakeSuaVezDataSource(initialWeekKey = "2026-W16")
        val scheduler = FakeTaskReminderScheduler()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(
            dataSource = fake,
            scope = testScope,
            reminderScheduler = scheduler,
            nowProvider = { mondayW16 },
            timeZoneProvider = { timeZone },
        )
        try {
            state.signInWithGoogleIdToken(ADMIN_TOKEN)
            state.addWeeklyTask("Lavar banheiro", TaskCategory.LIMPEZA, 5, TaskDeadline.SABADO)
            val id = state.uiState.value.openAssignments.single().id
            state.claimOpenTask(id)
            assertEquals(
                ScheduledReminder(id, ReminderMilestone.BEFORE_24H, "Lavar banheiro", expectedFriday9am),
                scheduler.scheduled[id to ReminderMilestone.BEFORE_24H],
            )
            assertEquals(
                ScheduledReminder(id, ReminderMilestone.BEFORE_1H, "Lavar banheiro", expectedSaturday8am),
                scheduler.scheduled[id to ReminderMilestone.BEFORE_1H],
            )

            state.updateWeeklyAssignment(id, "Lavar suíte", TaskCategory.LIMPEZA, 5, TaskDeadline.DOMINGO)
            assertEquals(
                ScheduledReminder(id, ReminderMilestone.BEFORE_24H, "Lavar suíte", expectedSaturday9am),
                scheduler.scheduled[id to ReminderMilestone.BEFORE_24H],
            )
            assertEquals(
                ScheduledReminder(id, ReminderMilestone.BEFORE_1H, "Lavar suíte", expectedSunday8am),
                scheduler.scheduled[id to ReminderMilestone.BEFORE_1H],
            )

            state.updateWeeklyAssignment(id, "Lavar suíte", TaskCategory.LIMPEZA, 5, TaskDeadline.HOJE)
            assertTrue(scheduler.forAssignment(id).isEmpty())
            assertTrue((id to ReminderMilestone.BEFORE_24H) in scheduler.cancelCalls)
            assertTrue((id to ReminderMilestone.BEFORE_1H) in scheduler.cancelCalls)

            state.updateWeeklyAssignment(id, "Lavar suíte", TaskCategory.LIMPEZA, 5, TaskDeadline.SABADO)
            assertEquals(2, scheduler.forAssignment(id).size)

            state.deleteWeeklyAssignment(id)
            assertTrue(scheduler.forAssignment(id).isEmpty())
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun completingAndUndoingTaskCancelsAndReschedulesReminder() = runBlocking {
        val zoneId = ZoneId.of("America/Recife")
        val timeZone = TimeZone.getTimeZone(zoneId)
        val mondayW16 = ZonedDateTime.of(2026, 4, 13, 8, 0, 0, 0, zoneId).toInstant().toEpochMilli()
        val expectedFriday9am = ZonedDateTime.of(2026, 4, 17, 9, 0, 0, 0, zoneId).toInstant().toEpochMilli()
        val expectedSaturday8am = ZonedDateTime.of(2026, 4, 18, 8, 0, 0, 0, zoneId).toInstant().toEpochMilli()

        val fake = FakeSuaVezDataSource(initialWeekKey = "2026-W16")
        val scheduler = FakeTaskReminderScheduler()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(
            dataSource = fake,
            scope = testScope,
            reminderScheduler = scheduler,
            nowProvider = { mondayW16 },
            timeZoneProvider = { timeZone },
        )
        try {
            state.signInWithGoogleIdToken(ADMIN_TOKEN)
            state.addWeeklyTask("Lavar banheiro", TaskCategory.LIMPEZA, 5, TaskDeadline.SABADO)
            val id = state.uiState.value.openAssignments.single().id
            state.claimOpenTask(id)
            assertEquals(expectedFriday9am, scheduler.scheduled[id to ReminderMilestone.BEFORE_24H]?.triggerAtMillis)
            assertEquals(expectedSaturday8am, scheduler.scheduled[id to ReminderMilestone.BEFORE_1H]?.triggerAtMillis)

            state.toggleTaskDone(id)
            assertTrue(scheduler.forAssignment(id).isEmpty())
            assertTrue((id to ReminderMilestone.BEFORE_24H) in scheduler.cancelCalls)
            assertTrue((id to ReminderMilestone.BEFORE_1H) in scheduler.cancelCalls)

            state.uiState.value.snackbar?.onAction?.invoke()
            assertEquals(expectedFriday9am, scheduler.scheduled[id to ReminderMilestone.BEFORE_24H]?.triggerAtMillis)
            assertEquals(expectedSaturday8am, scheduler.scheduled[id to ReminderMilestone.BEFORE_1H]?.triggerAtMillis)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun unassigningAndWeekRolloverCancelPreviousRemindersAndScheduleNewWeek() = runBlocking {
        val zoneId = ZoneId.of("America/Recife")
        val timeZone = TimeZone.getTimeZone(zoneId)
        val mondayW16 = ZonedDateTime.of(2026, 4, 13, 8, 0, 0, 0, zoneId).toInstant().toEpochMilli()
        val expectedFridayW17 = ZonedDateTime.of(2026, 4, 24, 9, 0, 0, 0, zoneId).toInstant().toEpochMilli()
        val expectedSaturdayW17 = ZonedDateTime.of(2026, 4, 25, 8, 0, 0, 0, zoneId).toInstant().toEpochMilli()

        val fake = FakeSuaVezDataSource(initialWeekKey = "2026-W16")
        val scheduler = FakeTaskReminderScheduler()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(
            dataSource = fake,
            scope = testScope,
            reminderScheduler = scheduler,
            nowProvider = { mondayW16 },
            timeZoneProvider = { timeZone },
        )
        try {
            state.signInWithGoogleIdToken(ADMIN_TOKEN)
            state.addWeeklyTask("Lavar banheiro", TaskCategory.LIMPEZA, 5, TaskDeadline.SABADO)
            val w16Id = state.uiState.value.openAssignments.single().id
            state.claimOpenTask(w16Id)
            assertEquals(2, scheduler.forAssignment(w16Id).size)

            fake.setAssignmentAssignee(TEST_HOUSE_ID, w16Id, null, null)
            assertTrue(scheduler.forAssignment(w16Id).isEmpty())

            state.claimOpenTask(w16Id)
            assertEquals(2, scheduler.forAssignment(w16Id).size)

            val w17Task = Assignment(
                id = "2026-W17_task_t1",
                semana = "2026-W17",
                taskId = "t1",
                titulo = "Passar pano",
                peso = 5,
                deadline = TaskDeadline.SABADO.name,
                categoriaId = "limpeza",
                categoriaNome = "Limpeza",
                status = AssignmentStatus.ATRIBUIDA.name,
                responsavelUid = ADMIN_UID,
                responsavelNome = "Admin Teste",
            )
            fake.advanceHouseToWeek(TEST_HOUSE_ID, "2026-W17", listOf(w17Task))

            assertTrue(scheduler.forAssignment(w16Id).isEmpty())
            assertTrue((w16Id to ReminderMilestone.BEFORE_24H) in scheduler.cancelCalls)
            assertTrue((w16Id to ReminderMilestone.BEFORE_1H) in scheduler.cancelCalls)
            assertEquals(
                ScheduledReminder(w17Task.id, ReminderMilestone.BEFORE_24H, "Passar pano", expectedFridayW17),
                scheduler.scheduled[w17Task.id to ReminderMilestone.BEFORE_24H],
            )
            assertEquals(
                ScheduledReminder(w17Task.id, ReminderMilestone.BEFORE_1H, "Passar pano", expectedSaturdayW17),
                scheduler.scheduled[w17Task.id to ReminderMilestone.BEFORE_1H],
            )
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun leaveDestroyAndSignOutCallCancelAllAndTriggerTestNotificationWorks() = runBlocking {
        val zoneId = ZoneId.of("America/Recife")
        val timeZone = TimeZone.getTimeZone(zoneId)
        val mondayW16 = ZonedDateTime.of(2026, 4, 13, 8, 0, 0, 0, zoneId).toInstant().toEpochMilli()

        // Member leave + signOut
        val fakeMember = FakeSuaVezDataSource(initialWeekKey = "2026-W16")
        val schedulerMember = FakeTaskReminderScheduler()
        val scopeMember = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val memberState = SuaVezStateHolder(
            dataSource = fakeMember,
            scope = scopeMember,
            reminderScheduler = schedulerMember,
            nowProvider = { mondayW16 },
            timeZoneProvider = { timeZone },
        )
        try {
            memberState.signInWithGoogleIdToken(MEMBER_TOKEN)
            memberState.addWeeklyTask("Limpar fogão", TaskCategory.LIMPEZA, 5, TaskDeadline.SABADO)
            val id = memberState.uiState.value.openAssignments.single().id
            memberState.claimOpenTask(id)
            assertEquals(2, schedulerMember.scheduled.size)

            memberState.triggerTestNotification()
            assertEquals(listOf("Limpar fogão"), schedulerMember.immediateTestTitles)
            assertEquals("Notificação de teste disparada", memberState.uiState.value.snackbar?.message)

            val callsBeforeLeave = schedulerMember.cancelAllCalls
            memberState.leaveHouseAsMember()
            assertTrue(schedulerMember.scheduled.isEmpty())
            assertEquals(callsBeforeLeave + 1, schedulerMember.cancelAllCalls)

            memberState.triggerTestNotification()
            assertEquals(
                listOf("Limpar fogão", TaskReminderScheduler.DEFAULT_TEST_TASK_TITLE),
                schedulerMember.immediateTestTitles,
            )

            val callsBeforeSignOut = schedulerMember.cancelAllCalls
            memberState.signOut()
            assertEquals(callsBeforeSignOut + 1, schedulerMember.cancelAllCalls)
        } finally {
            scopeMember.cancel()
        }

        // Admin transferAdminAndLeave + destroyHouse
        val fakeAdmin = FakeSuaVezDataSource(initialWeekKey = "2026-W16")
        val schedulerAdmin = FakeTaskReminderScheduler()
        val scopeAdmin = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val adminState = SuaVezStateHolder(
            dataSource = fakeAdmin,
            scope = scopeAdmin,
            reminderScheduler = schedulerAdmin,
            nowProvider = { mondayW16 },
            timeZoneProvider = { timeZone },
        )
        try {
            adminState.signInWithGoogleIdToken(ADMIN_TOKEN)
            adminState.addWeeklyTask("Lavar banheiro", TaskCategory.LIMPEZA, 5, TaskDeadline.SABADO)
            val id = adminState.uiState.value.openAssignments.single().id
            adminState.claimOpenTask(id)
            assertEquals(2, schedulerAdmin.scheduled.size)

            val callsBeforeTransfer = schedulerAdmin.cancelAllCalls
            adminState.transferAdminAndLeave(MEMBER_UID)
            assertTrue(schedulerAdmin.scheduled.isEmpty())
            assertEquals(callsBeforeTransfer + 1, schedulerAdmin.cancelAllCalls)

            adminState.createHouse("Nova Casa")
            val callsBeforeDestroy = schedulerAdmin.cancelAllCalls
            adminState.destroyHouse()
            assertEquals(callsBeforeDestroy + 1, schedulerAdmin.cancelAllCalls)
        } finally {
            scopeAdmin.cancel()
        }
    }

    @Test
    fun coldStartReconciliationClearsStalePersistedReminders() = runBlocking {
        val zoneId = ZoneId.of("America/Recife")
        val timeZone = TimeZone.getTimeZone(zoneId)
        val mondayW16 = ZonedDateTime.of(2026, 4, 13, 8, 0, 0, 0, zoneId).toInstant().toEpochMilli()
        val expectedFridayW16 = ZonedDateTime.of(2026, 4, 17, 9, 0, 0, 0, zoneId).toInstant().toEpochMilli()
        val expectedSaturdayW16 = ZonedDateTime.of(2026, 4, 18, 8, 0, 0, 0, zoneId).toInstant().toEpochMilli()

        val fake = FakeSuaVezDataSource(initialActiveUid = ADMIN_UID, initialWeekKey = "2026-W16")
        val activeTask = fake.addWeeklyTask(
            houseId = TEST_HOUSE_ID,
            title = "Lavar banheiro",
            category = TaskCategory.LIMPEZA,
            points = 5,
            deadline = TaskDeadline.SABADO,
            createdByUid = ADMIN_UID,
            semana = "2026-W16",
        ).getOrThrow()
        fake.setAssignmentAssignee(TEST_HOUSE_ID, activeTask.id, ADMIN_UID, "Admin Teste")

        val scheduler = FakeTaskReminderScheduler().apply {
            scheduled["stale_w15_task" to ReminderMilestone.BEFORE_24H] =
                ScheduledReminder("stale_w15_task", ReminderMilestone.BEFORE_24H, "Antiga", mondayW16 + 1_000L)
        }
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(
            dataSource = fake,
            scope = testScope,
            reminderScheduler = scheduler,
            nowProvider = { mondayW16 },
            timeZoneProvider = { timeZone },
        )
        try {
            state.restoreSession()

            assertNull(scheduler.scheduled["stale_w15_task" to ReminderMilestone.BEFORE_24H])
            assertEquals(1, scheduler.cancelAllCalls)
            assertEquals(
                mapOf(
                    (activeTask.id to ReminderMilestone.BEFORE_24H) to
                        ScheduledReminder(activeTask.id, ReminderMilestone.BEFORE_24H, "Lavar banheiro", expectedFridayW16),
                    (activeTask.id to ReminderMilestone.BEFORE_1H) to
                        ScheduledReminder(activeTask.id, ReminderMilestone.BEFORE_1H, "Lavar banheiro", expectedSaturdayW16),
                ),
                scheduler.scheduled,
            )
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun scheduledDateAndTimeReconciles24hAnd1hAndUpdatesOnEdit() = runBlocking {
        val zoneId = ZoneId.of("America/Recife")
        val timeZone = TimeZone.getTimeZone(zoneId)
        val mondayW46 = ZonedDateTime.of(2026, 11, 9, 8, 0, 0, 0, zoneId).toInstant().toEpochMilli()
        val expected24h = ZonedDateTime.of(2026, 11, 10, 19, 0, 0, 0, zoneId).toInstant().toEpochMilli()
        val expected1h = ZonedDateTime.of(2026, 11, 11, 18, 0, 0, 0, zoneId).toInstant().toEpochMilli()
        val updated24h = ZonedDateTime.of(2026, 11, 11, 9, 0, 0, 0, zoneId).toInstant().toEpochMilli()
        val updated1h = ZonedDateTime.of(2026, 11, 12, 8, 0, 0, 0, zoneId).toInstant().toEpochMilli()

        val fake = FakeSuaVezDataSource(initialWeekKey = "2026-W46")
        val scheduler = FakeTaskReminderScheduler()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(
            dataSource = fake,
            scope = testScope,
            reminderScheduler = scheduler,
            nowProvider = { mondayW46 },
            timeZoneProvider = { timeZone },
        )
        try {
            state.signInWithGoogleIdToken(ADMIN_TOKEN)
            state.addWeeklyTask(
                title = "Tirar lixo",
                category = TaskCategory.LIMPEZA,
                points = 2,
                deadline = TaskDeadline.SEM_PRAZO,
                dataAgendada = "2026-11-11",
                horario = "19:00",
            )
            val id = state.uiState.value.openAssignments.single().id
            state.claimOpenTask(id)

            assertEquals(
                ScheduledReminder(id, ReminderMilestone.BEFORE_24H, "Tirar lixo", expected24h, "19:00"),
                scheduler.scheduled[id to ReminderMilestone.BEFORE_24H],
            )
            assertEquals(
                ScheduledReminder(id, ReminderMilestone.BEFORE_1H, "Tirar lixo", expected1h, "19:00"),
                scheduler.scheduled[id to ReminderMilestone.BEFORE_1H],
            )

            // Editar para dia seguinte sem horário -> usa 09:00 padrão
            state.updateWeeklyAssignment(
                assignmentId = id,
                title = "Tirar lixo",
                category = TaskCategory.LIMPEZA,
                points = 2,
                deadline = TaskDeadline.SEM_PRAZO,
                dataAgendada = "2026-11-12",
                horario = null,
            )
            assertEquals(
                ScheduledReminder(id, ReminderMilestone.BEFORE_24H, "Tirar lixo", updated24h, null),
                scheduler.scheduled[id to ReminderMilestone.BEFORE_24H],
            )
            assertEquals(
                ScheduledReminder(id, ReminderMilestone.BEFORE_1H, "Tirar lixo", updated1h, null),
                scheduler.scheduled[id to ReminderMilestone.BEFORE_1H],
            )

            // Remover data e deixar SEM_PRAZO -> cancela ambos
            state.updateWeeklyAssignment(
                assignmentId = id,
                title = "Tirar lixo",
                category = TaskCategory.LIMPEZA,
                points = 2,
                deadline = TaskDeadline.SEM_PRAZO,
                dataAgendada = null,
                horario = null,
            )
            assertTrue(scheduler.forAssignment(id).isEmpty())
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun savingRecurringTaskAutoSyncsCurrentWeekOccurrencesAndDeleteScopesWork() = runBlocking {
        val fake = FakeSuaVezDataSource(initialWeekKey = "2026-W46")
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(dataSource = fake, scope = testScope)
        try {
            state.signInWithGoogleIdToken(ADMIN_TOKEN)
            state.saveRecurringTask(
                editingId = null,
                title = "Tirar lixo",
                category = TaskCategory.LIMPEZA,
                points = 2,
                diasSemana = listOf(2, 4, 6), // Seg, Qua, Sex
                horario = "19:00",
                intervaloValor = 1,
                intervaloUnidade = Task.INTERVAL_UNIT_WEEKS,
            )

            assertEquals(3, state.uiState.value.openAssignments.size)
            assertEquals(
                listOf("2026-11-09", "2026-11-11", "2026-11-13"),
                state.uiState.value.openAssignments.mapNotNull { it.dataAgendada }.sorted(),
            )

            val taskId = state.uiState.value.recurringTasks.single().id
            // Editar para apenas Seg e Sex deve remover Qua
            state.saveRecurringTask(
                editingId = taskId,
                title = "Tirar lixo orgânico",
                category = TaskCategory.LIMPEZA,
                points = 5,
                diasSemana = listOf(2, 6),
                horario = "20:00",
                intervaloValor = 1,
                intervaloUnidade = Task.INTERVAL_UNIT_WEEKS,
            )
            assertEquals(2, state.uiState.value.openAssignments.size)
            assertTrue(state.uiState.value.openAssignments.all { it.titulo == "Tirar lixo orgânico" && it.horario == "20:00" })

            // Excluir apenas 1 ocorrência mantém a outra e o catálogo
            val segId = state.uiState.value.openAssignments.first { it.dataAgendada == "2026-11-09" }.id
            state.deleteWeeklyAssignment(segId)
            assertEquals(1, state.uiState.value.openAssignments.size)
            assertEquals(1, state.uiState.value.recurringTasks.size)

            // Excluir "esta e todas as próximas" remove instância restante e o catálogo
            val sexId = state.uiState.value.openAssignments.single().id
            state.deleteRecurringAssignmentAndFuture(sexId)
            assertTrue(state.uiState.value.openAssignments.isEmpty())
            assertTrue(state.uiState.value.recurringTasks.isEmpty())
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun addWeeklyTaskWithFutureDateSchedulesIntoTargetIsoWeek() = runBlocking {
        val fake = FakeSuaVezDataSource(initialWeekKey = "2026-W46")
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(dataSource = fake, scope = testScope)
        try {
            state.signInWithGoogleIdToken(ADMIN_TOKEN)
            state.addWeeklyTask(
                title = "Pagar IPVA",
                category = TaskCategory.CONTAS,
                points = 5,
                deadline = TaskDeadline.SEM_PRAZO,
                dataAgendada = "2026-12-02",
                horario = "14:00",
            )
            // Não aparece na semana atual (2026-W46), mas foi gravada na 2026-W49
            assertTrue(state.uiState.value.openAssignments.isEmpty())
            assertEquals(
                listOf("2026-W49"),
                fake.allAssignments(TEST_HOUSE_ID).map { it.semana },
            )
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun unclaimTaskByAssigneeMovesToOpenTasksClearsSessionFlagAndCancelsReminders() = runBlocking {
        val fake = FakeSuaVezDataSource(initialWeekKey = "2026-W46")
        val scheduler = FakeTaskReminderScheduler()
        val now = ZonedDateTime.of(2026, 11, 10, 10, 0, 0, 0, ZoneId.of("UTC"))
            .toInstant()
            .toEpochMilli()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(
            dataSource = fake,
            scope = testScope,
            reminderScheduler = scheduler,
            nowProvider = { now },
            timeZoneProvider = { TimeZone.getTimeZone("UTC") },
        )
        try {
            state.signInWithGoogleIdToken(MEMBER_TOKEN)
            state.addWeeklyTask(
                title = "Tirar lixo",
                category = TaskCategory.LIMPEZA,
                points = 2,
                deadline = TaskDeadline.SEM_PRAZO,
                dataAgendada = "2026-11-11",
                horario = "19:00",
            )
            val id = state.uiState.value.openAssignments.single().id
            state.claimOpenTask(id)

            assertEquals(1, state.uiState.value.myAssignments.size)
            assertTrue(state.uiState.value.myAssignments.single().justClaimedInSession)
            assertEquals(2, scheduler.forAssignment(id).size)

            state.unclaimTask(id)

            assertEquals(1, fake.unclaimCalls)
            assertTrue(state.uiState.value.myAssignments.isEmpty())
            val openTask = state.uiState.value.openAssignments.single()
            assertEquals(id, openTask.id)
            assertFalse(openTask.isDone)
            assertNull(openTask.assigneeUid)
            assertFalse(openTask.justClaimedInSession)
            assertEquals(AssignmentStatus.PENDENTE.name, fake.allAssignments(TEST_HOUSE_ID).single().status)
            assertEquals("Atividade devolvida para Tarefas abertas", state.uiState.value.snackbar?.message)
            assertTrue(scheduler.forAssignment(id).isEmpty())
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun unclaimTaskByAdminWorksForOtherMemberTask() = runBlocking {
        val fake = FakeSuaVezDataSource()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(dataSource = fake, scope = testScope)
        try {
            state.signInWithGoogleIdToken(ADMIN_TOKEN)
            state.addWeeklyTask("Lavar louça", TaskCategory.LIMPEZA, 5, TaskDeadline.HOJE)
            val id = state.uiState.value.openAssignments.single().id
            fake.setAssignmentAssignee(TEST_HOUSE_ID, id, MEMBER_UID, "Membro Teste")

            state.unclaimTask(id)

            assertEquals(1, fake.unclaimCalls)
            val openTask = state.uiState.value.openAssignments.single()
            assertFalse(openTask.isDone)
            assertNull(openTask.assigneeUid)
            assertEquals(AssignmentStatus.PENDENTE.name, fake.allAssignments(TEST_HOUSE_ID).single().status)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun unclaimTaskBlocksCompletedTasksAndUnauthorizedMember() = runBlocking {
        val fake = FakeSuaVezDataSource()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(dataSource = fake, scope = testScope)
        try {
            state.signInWithGoogleIdToken(MEMBER_TOKEN)
            state.addWeeklyTask("Tarefa do admin", TaskCategory.OUTRAS, 2, TaskDeadline.HOJE)
            val adminTaskId = state.uiState.value.openAssignments.single().id
            fake.setAssignmentAssignee(TEST_HOUSE_ID, adminTaskId, ADMIN_UID, "Admin Teste")

            // Membro comum não pode desvincular tarefa de outro morador
            state.unclaimTask(adminTaskId)
            assertEquals(0, fake.unclaimCalls)
            assertEquals(ADMIN_UID, state.uiState.value.assignments.single().assigneeUid)

            // Tarefa concluída pelo próprio responsável também é bloqueada
            state.addWeeklyTask("Minha tarefa", TaskCategory.LIMPEZA, 2, TaskDeadline.HOJE)
            val memberTaskId = state.uiState.value.openAssignments.single().id
            state.claimOpenTask(memberTaskId)
            state.toggleTaskDone(memberTaskId)
            assertTrue(state.uiState.value.assignments.first { it.id == memberTaskId }.isDone)

            state.unclaimTask(memberTaskId)
            assertEquals(0, fake.unclaimCalls)

            // Mesmo como Admin, tarefa concluída não pode ser desvinculada
            state.signOut()
            state.signInWithGoogleIdToken(ADMIN_TOKEN)
            state.unclaimTask(memberTaskId)
            assertEquals(0, fake.unclaimCalls)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun adminTasksFilterResetsOnMemberRemovalOrDemotionAndBlocksToggleOnOthers() = runBlocking {
        val fake = FakeSuaVezDataSource()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(dataSource = fake, scope = testScope)
        try {
            state.signInWithGoogleIdToken(ADMIN_TOKEN)
            state.addWeeklyTask("Lavar quintal", TaskCategory.LIMPEZA, 5, TaskDeadline.HOJE)
            val openTaskId = state.uiState.value.openAssignments.single().id

            // Admin não pode marcar tarefa aberta como concluída diretamente
            state.toggleTaskDone(openTaskId)
            assertFalse(state.uiState.value.assignments.single().isDone)

            // Admin não pode marcar tarefa de outro morador como concluída
            fake.setAssignmentAssignee(TEST_HOUSE_ID, openTaskId, MEMBER_UID, "Membro Teste")
            state.toggleTaskDone(openTaskId)
            assertFalse(state.uiState.value.assignments.single().isDone)

            // Filtro por morador é aceito pelo Admin e reseta ao remover o morador
            state.setTasksFilter(TasksFilter.Member(MEMBER_UID))
            assertEquals(TasksFilter.Member(MEMBER_UID), state.uiState.value.tasksFilter)

            state.removeMember(MEMBER_UID)
            assertEquals(TasksFilter.Mine, state.uiState.value.tasksFilter)

            // Ao perder papel de Admin, filtro All reseta para Mine
            fake.joinHouseByCode(
                state.uiState.value.currentHouse!!.codigoConvite,
                User(uid = MEMBER_UID, nome = "Membro Teste", email = "membro@suavez.app"),
            )
            state.setTasksFilter(TasksFilter.All)
            assertEquals(TasksFilter.All, state.uiState.value.tasksFilter)
            state.promoteToAdmin(MEMBER_UID)
            assertFalse(state.uiState.value.isAdmin)
            assertEquals(TasksFilter.Mine, state.uiState.value.tasksFilter)

            // Morador comum não consegue ativar filtro All
            state.setTasksFilter(TasksFilter.All)
            assertEquals(TasksFilter.Mine, state.uiState.value.tasksFilter)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun pushTopicSyncsAndClearsAcrossHouseAndSessionLifecycle() = runBlocking {
        val fake = FakeSuaVezDataSource(startWithoutHouse = true)
        val push = FakeHousePushManager()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(dataSource = fake, scope = testScope, pushManager = push)
        try {
            // Restaurar sessão sem casa limpa tópico
            fake.setActiveUserWithoutHouse(MEMBER_UID)
            state.restoreSession()
            assertEquals(0, push.syncedHouses.size)
            assertEquals(1, push.clearCalls)

            // Criar casa assina tópico da nova casa
            state.createHouse("República Push")
            val createdHouseId = state.uiState.value.currentHouse!!.id
            assertEquals(listOf(createdHouseId to MEMBER_UID), push.syncedHouses)

            // Destruir casa limpa tópico
            state.destroyHouse()
            assertEquals(2, push.clearCalls)

            // Logout limpa tópico
            state.signOut()
            assertEquals(3, push.clearCalls)

            // Entrar em casa existente e sair como membro
            val seeded = FakeSuaVezDataSource()
            val push2 = FakeHousePushManager()
            val state2 = SuaVezStateHolder(dataSource = seeded, scope = testScope, pushManager = push2)
            state2.signInWithGoogleIdToken(MEMBER_TOKEN)
            val inviteCode = state2.uiState.value.currentHouse!!.codigoConvite
            assertEquals(listOf(TEST_HOUSE_ID to MEMBER_UID), push2.syncedHouses)
            state2.leaveHouseAsMember()
            assertEquals(1, push2.clearCalls)

            // Entrar via código e transferir admin ao sair
            state2.signOut()
            assertEquals(2, push2.clearCalls)
            state2.signInWithGoogleIdToken(MEMBER_TOKEN)
            assertEquals(3, push2.clearCalls)
            state2.joinHouseByCode(inviteCode)
            assertEquals(listOf(TEST_HOUSE_ID to MEMBER_UID, TEST_HOUSE_ID to MEMBER_UID), push2.syncedHouses)

            state2.signOut()
            assertEquals(4, push2.clearCalls)
            state2.signInWithGoogleIdToken(ADMIN_TOKEN)
            state2.transferAdminAndLeave(MEMBER_UID)
            assertEquals(5, push2.clearCalls)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun pushDispatchesOnceOnNewTasksAndNeverOnEditsRolloverOrMissingWeekOccurrence() = runBlocking {
        val fixedWeek = "2026-W20"
        val fake = FakeSuaVezDataSource(initialWeekKey = fixedWeek)
        val push = FakeHousePushManager()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(dataSource = fake, scope = testScope, pushManager = push)
        try {
            state.signInWithGoogleIdToken(ADMIN_TOKEN)

            // 1. Atividade única dispara 1 push
            state.addWeeklyTask("Comprar café", TaskCategory.COMPRAS, 2, TaskDeadline.HOJE)
            val createdAssignmentId = state.uiState.value.openAssignments.single().id
            assertEquals(1, push.sentPushes.size)
            assertEquals(
                FakeHousePushManager.SentPush(TEST_HOUSE_ID, "Comprar café", createdAssignmentId),
                push.sentPushes.single(),
            )

            // 2. Edição de atividade única, desvincular e rollover NÃO disparam
            state.claimOpenTask(createdAssignmentId)
            state.unclaimTask(createdAssignmentId)
            state.updateWeeklyAssignment(createdAssignmentId, "Comprar filtro", TaskCategory.COMPRAS, 2, TaskDeadline.HOJE)
            fake.advanceHouseToWeek(TEST_HOUSE_ID, "2026-W21")
            assertEquals(1, push.sentPushes.size)

            // 3. Recorrente nova com múltiplos dias na semana dispara exatamente 1 push
            state.saveRecurringTask(
                editingId = null,
                title = "Regar plantas",
                category = TaskCategory.OUTRAS,
                points = 2,
                frequency = TaskFrequency.SEMANAL,
                diasSemana = listOf(java.util.Calendar.MONDAY, java.util.Calendar.WEDNESDAY, java.util.Calendar.FRIDAY),
            )
            assertEquals(2, push.sentPushes.size)
            assertEquals("Regar plantas", push.sentPushes[1].taskTitle)

            // 4. Edição da recorrente NÃO dispara
            val recurringId = state.uiState.value.recurringTasks.single().id
            state.saveRecurringTask(
                editingId = recurringId,
                title = "Regar plantas editado",
                category = TaskCategory.OUTRAS,
                points = 2,
                frequency = TaskFrequency.SEMANAL,
                diasSemana = listOf(java.util.Calendar.MONDAY),
            )
            assertEquals(2, push.sentPushes.size)

            // 5. Recorrente mensal sem ocorrência na semana atual (2026-W21 é 18..24/05/2026; dia 1 não cai nela) NÃO dispara
            state.saveRecurringTask(
                editingId = null,
                title = "Pagar aluguel",
                category = TaskCategory.CONTAS,
                points = 5,
                frequency = TaskFrequency.MENSAL,
                intervaloValor = 1,
                intervaloUnidade = Task.INTERVAL_UNIT_MONTHS,
                diaDoMes = 1,
                semanaReferencia = "2026-05-01",
            )
            assertEquals(2, push.sentPushes.size)

            // 6. Falha no envio do push é isolada e não quebra criação nem exibe erro
            push.failOnNotify = true
            state.addWeeklyTask("Limpar varanda", TaskCategory.LIMPEZA, 5, TaskDeadline.SABADO)
            assertTrue(state.uiState.value.assignments.any { it.titulo == "Limpar varanda" })
            assertEquals("Tarefa \"Limpar varanda\" adicionada", state.uiState.value.snackbar?.message)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun openTasksDeepLinkWorksOnWarmAndColdStartAndPushPayloadFiltersCreatorAndHouse() = runBlocking {
        val fake = FakeSuaVezDataSource()
        fake.setActiveUser(MEMBER_UID)
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(dataSource = fake, scope = testScope)
        try {
            // Cold start: deep link chega antes da sessão ser restaurada
            state.requestOpenTasksDeepLink()
            assertEquals(AppDestination.Login, state.uiState.value.destination)

            state.restoreSession()
            assertEquals(AppDestination.OpenTasks, state.uiState.value.destination)

            // Volta para Tasks e dispara deep link com sessão ativa (warm start)
            assertTrue(state.navigateBack())
            assertEquals(AppDestination.Main, state.uiState.value.destination)
            state.requestOpenTasksDeepLink()
            assertEquals(AppDestination.OpenTasks, state.uiState.value.destination)
        } finally {
            testScope.cancel()
        }

        // Filtro puro da data-message FCM
        val valid = TaskDeadlineNotifications.parseNewTaskPushForUser(
            data = mapOf(
                "type" to "NEW_TASK",
                "houseId" to "h1",
                "taskTitle" to "Lavar louça",
                "creatorUid" to "other_user",
                "assignmentId" to "a1",
            ),
            activeHouseId = "h1",
            currentUserUid = "me",
        )
        assertNotNull(valid)
        assertEquals(
            "Lavar louça acabou de ser criada — cuida marcar a atividade!",
            TaskDeadlineNotifications.newTaskNotificationBody(valid!!.taskTitle),
        )

        // Ignora mensagem criada pelo próprio usuário
        assertNull(
            TaskDeadlineNotifications.parseNewTaskPushForUser(
                data = mapOf(
                    "type" to "NEW_TASK",
                    "houseId" to "h1",
                    "taskTitle" to "Lavar louça",
                    "creatorUid" to "me",
                ),
                activeHouseId = "h1",
                currentUserUid = "me",
            ),
        )

        // Ignora mensagem de outra casa
        assertNull(
            TaskDeadlineNotifications.parseNewTaskPushForUser(
                data = mapOf(
                    "type" to "NEW_TASK",
                    "houseId" to "h2",
                    "taskTitle" to "Lavar louça",
                    "creatorUid" to "other_user",
                ),
                activeHouseId = "h1",
                currentUserUid = "me",
            ),
        )
    }

    @Test
    fun inviteDeepLinkParsesHttpsAndCustomSchemeAndRejectsInvalidUrls() {
        assertEquals(
            "https://suavez-b5a1e.web.app/entrar?codigo=SV-1234",
            InviteDeepLink.buildInviteUrl("sv1234"),
        )
        assertEquals(
            "SV-1234",
            InviteDeepLink.extractInviteCode("https://suavez-b5a1e.web.app/entrar?codigo=sv1234&utm_source=wa"),
        )
        assertEquals(
            "SV-1234",
            InviteDeepLink.extractInviteCode("suavez://entrar?codigo=SV-1234"),
        )
        assertNull(InviteDeepLink.extractInviteCode("https://outro.com/entrar?codigo=SV-1234"))
        assertNull(InviteDeepLink.extractInviteCode("https://suavez-b5a1e.web.app/outra?codigo=SV-1234"))
        assertNull(InviteDeepLink.extractInviteCode("https://suavez-b5a1e.web.app/entrar?codigo=INVALIDO"))
    }

    @Test
    fun inviteDeepLinkAutoJoinsAfterLoginAndPromptsWhenInAnotherHouse() = runBlocking {
        val fake = FakeSuaVezDataSource(startWithoutHouse = true)
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = SuaVezStateHolder(dataSource = fake, scope = testScope)
        try {
            // Cria duas casas distintas com usuários diferentes
            state.signInWithGoogleIdToken(ADMIN_TOKEN)
            state.createHouse("Casa Um")
            val codeOne = state.uiState.value.currentHouse!!.codigoConvite
            state.signOut()

            val codeTwo = fake.createHouse(
                "Casa Dois",
                User(uid = "u_admin_2", nome = "Admin 2", email = "a2@suavez.app"),
            ).getOrThrow().codigoConvite

            // Cold start: link chega antes do login -> entra automaticamente após logar
            state.requestInviteDeepLink(codeOne)
            assertNull(state.uiState.value.currentHouse)
            state.signInWithGoogleIdToken(MEMBER_TOKEN)
            assertEquals(codeOne, state.uiState.value.currentHouse?.codigoConvite)
            assertNull(state.uiState.value.pendingSwitchHouseCode)

            // Mesmo código da casa atual: não abre prompt de troca
            state.requestInviteDeepLink(codeOne)
            assertNull(state.uiState.value.pendingSwitchHouseCode)

            // Código de outra casa: pede confirmação e troca ao confirmar
            state.requestInviteDeepLink(codeTwo)
            assertEquals(codeTwo, state.uiState.value.pendingSwitchHouseCode)
            state.confirmSwitchHouse()
            assertNull(state.uiState.value.pendingSwitchHouseCode)
            assertEquals(codeTwo, state.uiState.value.currentHouse?.codigoConvite)
        } finally {
            testScope.cancel()
        }
    }
}

private class FakeHousePushManager : HousePushManager {
    data class SentPush(val houseId: String, val taskTitle: String, val assignmentId: String?)

    val syncedHouses = mutableListOf<Pair<String, String>>()
    var clearCalls: Int = 0
    val sentPushes = mutableListOf<SentPush>()
    var failOnNotify: Boolean = false

    override fun syncActiveHouse(houseId: String, userUid: String) {
        syncedHouses += houseId to userUid
    }

    override fun clearActiveHouse() {
        clearCalls += 1
    }

    override suspend fun notifyNewTask(houseId: String, taskTitle: String, assignmentId: String?) {
        if (failOnNotify) throw IllegalStateException("Falha de rede simulada")
        sentPushes += SentPush(houseId, taskTitle, assignmentId)
    }
}

private class FakeTaskReminderScheduler : TaskReminderScheduler {
    val scheduled = linkedMapOf<Pair<String, ReminderMilestone>, ScheduledReminder>()
    val scheduleCalls = mutableListOf<ScheduledReminder>()
    val cancelCalls = mutableListOf<Pair<String, ReminderMilestone>>()
    var cancelAllCalls: Int = 0
    val immediateTestTitles = mutableListOf<String>()

    fun forAssignment(assignmentId: String): List<ScheduledReminder> =
        scheduled.values.filter { it.assignmentId == assignmentId }

    override fun scheduleOrReplace(
        assignmentId: String,
        milestone: ReminderMilestone,
        taskTitle: String,
        triggerAtMillis: Long,
        scheduledTime: String?,
    ) {
        val reminder = ScheduledReminder(assignmentId, milestone, taskTitle, triggerAtMillis, scheduledTime)
        scheduled[assignmentId to milestone] = reminder
        scheduleCalls += reminder
    }

    override fun cancel(assignmentId: String, milestone: ReminderMilestone) {
        scheduled.remove(assignmentId to milestone)
        cancelCalls += assignmentId to milestone
    }

    override fun cancelAll() {
        scheduled.clear()
        cancelAllCalls += 1
    }

    override fun triggerImmediateTestNotification(taskTitle: String) {
        immediateTestTitles += taskTitle
    }
}

private class FakeSuaVezDataSource(
    startWithoutHouse: Boolean = false,
    initialActiveUid: String? = null,
    initialWeekKey: String = DateCycleUtils.currentIsoWeekKey(),
) : SuaVezDataSource {
    var nextSignInError: Throwable? = null
    var nextPreferenceError: Throwable? = null
    var updatePreferenceCalls: Int = 0
    var unclaimCalls: Int = 0
    var restoreCalls: Int = 0
    var signOutCalls: Int = 0

    fun setActiveUser(uid: String) {
        activeUid = uid
    }

    fun setActiveUserWithoutHouse(uid: String) {
        users[uid] = User(
            uid = uid,
            nome = "Usuário $uid",
            email = "$uid@suavez.app",
            currentHouseId = null,
        )
        activeUid = uid
    }
    var activeUid: String? = initialActiveUid
    var rolloverStarted: CompletableDeferred<Unit>? = null
    var rolloverRelease: CompletableDeferred<Unit>? = null
    var ensureCurrentWeekCompleted: Boolean = false
    private var idSeq = 1
    private val monthKey = DateCycleUtils.currentMonthKey()
    private var weekKey = initialWeekKey

    private val users = mutableMapOf<String, User>()
    private val houses = MutableStateFlow<Map<String, House>>(emptyMap())
    private val membersByHouse = MutableStateFlow<Map<String, List<Member>>>(emptyMap())
    private val tasksByHouse = MutableStateFlow<Map<String, List<Task>>>(emptyMap())
    private val assignmentsByHouse = MutableStateFlow<Map<String, List<Assignment>>>(emptyMap())

    init {
        val adminUser = User(
            uid = ADMIN_UID,
            nome = "Admin Teste",
            email = "admin@suavez.app",
            fotoUrl = "https://example.com/admin.jpg",
            currentHouseId = if (startWithoutHouse) null else TEST_HOUSE_ID,
        )
        val memberUser = User(
            uid = MEMBER_UID,
            nome = "Membro Teste",
            email = "membro@suavez.app",
            fotoUrl = "https://example.com/member.jpg",
            currentHouseId = if (startWithoutHouse) null else TEST_HOUSE_ID,
        )
        users[ADMIN_UID] = adminUser
        users[MEMBER_UID] = memberUser

        if (!startWithoutHouse) {
            val house = House(
                id = TEST_HOUSE_ID,
                nome = "Casa Sua Vez",
                codigoConvite = "SV-1000",
                criadaPorUid = ADMIN_UID,
                semanaAtual = weekKey,
            )
            houses.value = mapOf(house.id to house)
            membersByHouse.value = mapOf(
                house.id to listOf(
                    Member(
                        uid = ADMIN_UID,
                        nome = adminUser.nome,
                        fotoUrl = adminUser.fotoUrl,
                        papel = HouseRole.ADMIN.name,
                        pontosPorMes = mapOf(monthKey to 0),
                    ),
                    Member(
                        uid = MEMBER_UID,
                        nome = memberUser.nome,
                        fotoUrl = memberUser.fotoUrl,
                        papel = HouseRole.MEMBER.name,
                        pontosPorMes = mapOf(monthKey to 0),
                    ),
                ),
            )
        }
    }

    override fun observeHouse(houseId: String): Flow<House?> =
        houses.map { it[houseId] }

    override fun observeMembers(houseId: String): Flow<List<Member>> =
        membersByHouse.map { it[houseId].orEmpty() }

    override fun observeTasks(houseId: String): Flow<List<Task>> =
        tasksByHouse.map { map -> map[houseId].orEmpty().filter { it.ativa } }

    override fun observeWeekAssignments(houseId: String, semana: String): Flow<List<Assignment>> =
        assignmentsByHouse.map { map -> map[houseId].orEmpty().filter { it.semana == semana } }

    override suspend fun restoreSession(): Result<AuthSession?> = runCatching {
        restoreCalls += 1
        val uid = activeUid ?: return@runCatching null
        val user = users[uid] ?: return@runCatching null
        val house = user.currentHouseId?.let { houses.value[it] }
        val members = house?.let { membersByHouse.value[it.id].orEmpty() }.orEmpty()
        AuthSession(user = user, house = house, members = members)
    }

    override suspend fun signInWithGoogleIdToken(idToken: String): Result<AuthSession> =
        runCatching {
            nextSignInError?.let { error ->
                nextSignInError = null
                throw error
            }
            val uid = when (idToken) {
                ADMIN_TOKEN -> ADMIN_UID
                MEMBER_TOKEN -> MEMBER_UID
                else -> "u_$idToken"
            }
            val existing = users[uid]
            val user = existing?.copy(
                nome = existing.nome.ifBlank { "Usuário $uid" },
                email = existing.email.ifBlank { "$uid@suavez.app" },
            ) ?: User(
                uid = uid,
                nome = "Usuário $uid",
                email = "$uid@suavez.app",
                fotoUrl = "https://example.com/$uid.jpg",
                currentHouseId = null,
            )
            users[uid] = user
            activeUid = uid
            val house = user.currentHouseId?.let { houses.value[it] }
            val members = house?.let { membersByHouse.value[it.id].orEmpty() }.orEmpty()
            AuthSession(user = user, house = house, members = members)
        }

    override suspend fun signOut(): Result<Unit> = runCatching {
        signOutCalls += 1
        activeUid = null
    }

    override suspend fun createHouse(houseName: String, creator: User): Result<House> = runCatching {
        val clean = houseName.trim()
        require(clean.isNotEmpty())
        val id = "house_${idSeq++}"
        val house = House(
            id = id,
            nome = clean,
            codigoConvite = HouseRepository.formatInviteCode(1000 + idSeq),
            criadaPorUid = creator.uid,
            semanaAtual = weekKey,
        )
        houses.value = houses.value + (id to house)
        membersByHouse.value = membersByHouse.value + (
            id to listOf(
                Member(
                    uid = creator.uid,
                    nome = creator.nome,
                    papel = HouseRole.ADMIN.name,
                    pontosPorMes = mapOf(monthKey to 0),
                ),
            )
            )
        users[creator.uid] = creator.copy(currentHouseId = id)
        house
    }

    override suspend fun joinHouseByCode(inviteCode: String, user: User): Result<House> = runCatching {
        val normalized = HouseRepository.normalizeInviteCode(inviteCode)
        val house = houses.value.values.firstOrNull { it.codigoConvite == normalized }
            ?: error("Nenhuma casa encontrada para o código informado.")
        val current = membersByHouse.value[house.id].orEmpty()
        if (current.none { it.uid == user.uid }) {
            membersByHouse.value = membersByHouse.value + (
                house.id to current + Member(
                    uid = user.uid,
                    nome = user.nome,
                    papel = HouseRole.MEMBER.name,
                    pontosPorMes = mapOf(monthKey to 0),
                )
                )
        }
        users[user.uid] = user.copy(currentHouseId = house.id)
        house
    }

    override suspend fun renameHouse(houseId: String, newName: String): Result<Unit> = runCatching {
        val house = houses.value[houseId] ?: error("Casa não encontrada")
        houses.value = houses.value + (houseId to house.copy(nome = newName.trim()))
    }

    override suspend fun promoteToAdmin(
        houseId: String,
        currentAdminUid: String,
        targetMemberUid: String,
    ): Result<Unit> = runCatching {
        val updated = membersByHouse.value[houseId].orEmpty().map { member ->
            when (member.uid) {
                targetMemberUid -> member.copy(papel = HouseRole.ADMIN.name)
                currentAdminUid -> member.copy(papel = HouseRole.MEMBER.name)
                else -> member
            }
        }
        membersByHouse.value = membersByHouse.value + (houseId to updated)
    }

    override suspend fun removeMember(houseId: String, memberUid: String): Result<Unit> = runCatching {
        val currentWeek = houses.value[houseId]?.semanaAtual ?: DateCycleUtils.currentIsoWeekKey()
        membersByHouse.value = membersByHouse.value + (
            houseId to membersByHouse.value[houseId].orEmpty().filterNot { it.uid == memberUid }
            )
        assignmentsByHouse.value = assignmentsByHouse.value + (
            houseId to assignmentsByHouse.value[houseId].orEmpty().map {
                if (HouseRepository.shouldReopenAssignmentOnMemberRemoval(it, memberUid, currentWeek)) {
                    HouseRepository.reopenAssignmentOnMemberRemoval(it)
                } else {
                    it
                }
            }
            )
        users[memberUid]?.let { users[memberUid] = it.copy(currentHouseId = null) }
    }

    override suspend fun transferAdminAndLeave(
        houseId: String,
        leavingAdminUid: String,
        newAdminUid: String,
    ): Result<Unit> = runCatching {
        promoteToAdmin(houseId, leavingAdminUid, newAdminUid).getOrThrow()
        removeMember(houseId, leavingAdminUid).getOrThrow()
    }

    override suspend fun leaveHouseAsMember(houseId: String, memberUid: String): Result<Unit> =
        removeMember(houseId, memberUid)

    override suspend fun destroyHouse(houseId: String): Result<Unit> = runCatching {
        membersByHouse.value[houseId].orEmpty().forEach { member ->
            users[member.uid]?.let { users[member.uid] = it.copy(currentHouseId = null) }
        }
        houses.value = houses.value - houseId
        membersByHouse.value = membersByHouse.value - houseId
        tasksByHouse.value = tasksByHouse.value - houseId
        assignmentsByHouse.value = assignmentsByHouse.value - houseId
    }

    override suspend fun updatePreference(
        houseId: String,
        uid: String,
        taskId: String,
        level: PreferenceLevel,
    ): Result<Unit> = runCatching {
        updatePreferenceCalls++
        nextPreferenceError?.let { error ->
            nextPreferenceError = null
            throw error
        }
        val updated = membersByHouse.value[houseId].orEmpty().map { member ->
            if (member.uid == uid) {
                member.copy(preferences = member.preferences + (taskId to level.name))
            } else {
                member
            }
        }
        membersByHouse.value = membersByHouse.value + (houseId to updated)
    }

    override suspend fun saveRecurringTask(
        houseId: String,
        editingId: String?,
        title: String,
        category: TaskCategory,
        points: Int,
        frequency: TaskFrequency,
        diasSemana: List<Int>,
        horario: String?,
        intervaloValor: Int,
        intervaloUnidade: String,
        diaDoMes: Int?,
        semanaReferencia: String,
        createdByUid: String,
        semanaAtual: String,
    ): Result<Task> = runCatching {
        val clean = title.trim()
        val task = Task(
            id = editingId ?: "task_${idSeq++}",
            titulo = clean,
            peso = points,
            pesoNivel = TaskWeightLevel.fromPoints(points).name,
            frequencia = frequency.name,
            diasSemana = diasSemana.filter { it in 1..7 }.distinct(),
            horario = horario?.trim()?.takeIf { it.isNotEmpty() },
            intervaloValor = intervaloValor.coerceAtLeast(1),
            intervaloUnidade = intervaloUnidade.ifBlank { Task.INTERVAL_UNIT_WEEKS },
            diaDoMes = diaDoMes,
            semanaReferencia = semanaReferencia.ifBlank { semanaAtual },
            categoriaId = category.name.lowercase(Locale.ROOT),
            categoriaNome = category.label,
            ativa = true,
            criadaPorUid = createdByUid,
        )
        val currentTasks = tasksByHouse.value[houseId].orEmpty()
        val updatedTasks = if (editingId == null) {
            currentTasks + task
        } else {
            currentTasks.map { if (it.id == editingId) task else it }
        }
        tasksByHouse.value = tasksByHouse.value + (houseId to updatedTasks)

        val occurrences = DateCycleUtils.calculateOccurrencesInWeek(task, semanaAtual)
        val occSet = occurrences.toSet()
        val currentAssignments = assignmentsByHouse.value[houseId].orEmpty()
        val remaining = currentAssignments.mapNotNull { existing ->
            if (existing.semana == semanaAtual && existing.taskId == task.id) {
                if (existing.isConcluida()) {
                    existing
                } else if (existing.dataAgendada != null && existing.dataAgendada in occSet) {
                    existing.copy(
                        titulo = task.titulo,
                        peso = task.peso,
                        horario = task.horario,
                        categoriaId = task.categoriaId,
                        categoriaNome = task.categoriaNome,
                    )
                } else {
                    null
                }
            } else {
                existing
            }
        }
        val existingDates = remaining
            .filter { it.semana == semanaAtual && it.taskId == task.id }
            .mapNotNull { it.dataAgendada }
            .toSet()
        val newAssignments = occurrences.filter { it !in existingDates }.map { dateKey ->
            Assignment(
                id = DateCycleUtils.buildDeterministicAssignmentId(semanaAtual, task.id, dateKey),
                semana = semanaAtual,
                taskId = task.id,
                titulo = task.titulo,
                peso = task.peso,
                deadline = null,
                dataAgendada = dateKey,
                horario = task.horario,
                categoriaId = task.categoriaId,
                categoriaNome = task.categoriaNome,
                status = AssignmentStatus.PENDENTE.name,
                ehAvulsa = false,
                criadaPorUid = createdByUid,
            )
        }
        assignmentsByHouse.value = assignmentsByHouse.value + (houseId to (newAssignments + remaining))
        task
    }

    override suspend fun deleteRecurringTask(
        houseId: String,
        recurringTaskId: String,
        semanaAtual: String,
    ): Result<Unit> = runCatching {
        tasksByHouse.value = tasksByHouse.value + (
            houseId to tasksByHouse.value[houseId].orEmpty().map {
                if (it.id == recurringTaskId) it.copy(ativa = false) else it
            }
            )
        assignmentsByHouse.value = assignmentsByHouse.value + (
            houseId to assignmentsByHouse.value[houseId].orEmpty().filterNot {
                it.semana == semanaAtual && it.taskId == recurringTaskId && !it.isConcluida()
            }
            )
    }

    override suspend fun ensureCurrentWeekAndRollover(houseId: String): Result<RolloverPlan?> {
        rolloverStarted?.complete(Unit)
        rolloverRelease?.await()
        ensureCurrentWeekCompleted = true
        return Result.success(null)
    }

    override suspend fun addWeeklyTask(
        houseId: String,
        title: String,
        category: TaskCategory,
        points: Int,
        deadline: TaskDeadline,
        createdByUid: String,
        semana: String,
        dataAgendada: String?,
        horario: String?,
    ): Result<Assignment> = runCatching {
        val cleanDate = dataAgendada?.trim()?.takeIf { it.isNotEmpty() }
        val targetWeek = cleanDate?.let { DateCycleUtils.isoWeekKeyForDate(it) } ?: semana
        val assignment = Assignment(
            id = "assign_${idSeq++}",
            semana = targetWeek,
            taskId = null,
            titulo = title.trim(),
            peso = points,
            deadline = if (cleanDate != null) null else deadline.name,
            dataAgendada = cleanDate,
            horario = horario?.trim()?.takeIf { it.isNotEmpty() },
            categoriaId = category.name.lowercase(Locale.ROOT),
            categoriaNome = category.label,
            status = AssignmentStatus.PENDENTE.name,
            ehAvulsa = true,
            urgente = cleanDate == null && deadline == TaskDeadline.HOJE,
            criadaPorUid = createdByUid,
        )
        assignmentsByHouse.value = assignmentsByHouse.value + (
            houseId to (listOf(assignment) + assignmentsByHouse.value[houseId].orEmpty())
            )
        assignment
    }

    override suspend fun updateWeeklyAssignment(
        houseId: String,
        assignmentId: String,
        title: String,
        category: TaskCategory,
        points: Int,
        deadline: TaskDeadline,
        dataAgendada: String?,
        horario: String?,
    ): Result<Unit> = runCatching {
        val cleanDate = dataAgendada?.trim()?.takeIf { it.isNotEmpty() }
        assignmentsByHouse.value = assignmentsByHouse.value + (
            houseId to assignmentsByHouse.value[houseId].orEmpty().map { item ->
                if (item.id == assignmentId) {
                    item.copy(
                        semana = cleanDate?.let { DateCycleUtils.isoWeekKeyForDate(it) } ?: item.semana,
                        titulo = title.trim(),
                        peso = points,
                        deadline = if (cleanDate != null) null else deadline.name,
                        dataAgendada = cleanDate,
                        horario = horario?.trim()?.takeIf { it.isNotEmpty() },
                        categoriaId = category.name.lowercase(Locale.ROOT),
                        categoriaNome = category.label,
                        urgente = cleanDate == null && deadline == TaskDeadline.HOJE,
                    )
                } else {
                    item
                }
            }
            )
    }

    override suspend fun deleteAssignment(
        houseId: String,
        assignmentId: String,
    ): Result<Unit> = runCatching {
        assignmentsByHouse.value = assignmentsByHouse.value + (
            houseId to assignmentsByHouse.value[houseId].orEmpty().filterNot { it.id == assignmentId }
            )
    }

    override suspend fun deleteRecurringAssignmentAndFuture(
        houseId: String,
        assignmentId: String,
        recurringTaskId: String,
        fromWeekKey: String,
        fromDateKey: String?,
    ): Result<Unit> = runCatching {
        tasksByHouse.value = tasksByHouse.value + (
            houseId to tasksByHouse.value[houseId].orEmpty().map {
                if (it.id == recurringTaskId) it.copy(ativa = false) else it
            }
            )
        assignmentsByHouse.value = assignmentsByHouse.value + (
            houseId to assignmentsByHouse.value[houseId].orEmpty().filterNot { item ->
                val isTargetOrFuture = item.id == assignmentId ||
                    item.semana > fromWeekKey ||
                    (item.semana == fromWeekKey && (fromDateKey == null || item.dataAgendada == null || item.dataAgendada >= fromDateKey))
                item.id == assignmentId || (item.taskId == recurringTaskId && !item.isConcluida() && isTargetOrFuture)
            }
            )
    }

    fun allAssignments(houseId: String): List<Assignment> =
        assignmentsByHouse.value[houseId].orEmpty()

    override suspend fun claimOpenTask(
        houseId: String,
        assignmentId: String,
        memberUid: String,
        memberName: String,
    ): Result<Unit> = runCatching {
        val updated = assignmentsByHouse.value[houseId].orEmpty().map {
            if (it.id == assignmentId) {
                it.copy(
                    status = AssignmentStatus.ATRIBUIDA.name,
                    responsavelUid = memberUid,
                    responsavelNome = memberName,
                )
            } else {
                it
            }
        }
        assignmentsByHouse.value = assignmentsByHouse.value + (houseId to updated)
    }

    override suspend fun unclaimTask(
        houseId: String,
        assignmentId: String,
    ): Result<Unit> = runCatching {
        unclaimCalls++
        val updated = assignmentsByHouse.value[houseId].orEmpty().map {
            if (it.id == assignmentId) {
                it.copy(
                    status = AssignmentStatus.PENDENTE.name,
                    responsavelUid = null,
                    responsavelNome = null,
                    distribuidaAutomaticamente = false,
                )
            } else {
                it
            }
        }
        assignmentsByHouse.value = assignmentsByHouse.value + (houseId to updated)
    }

    override suspend fun setTaskCompleted(
        houseId: String,
        assignment: Assignment,
        completed: Boolean,
    ): Result<Unit> = runCatching {
        if (assignment.isConcluida() == completed) return@runCatching
        val delta = if (completed) assignment.peso else -assignment.peso
        val updatedAssignments = assignmentsByHouse.value[houseId].orEmpty().map {
            if (it.id == assignment.id) {
                val status = when {
                    completed -> AssignmentStatus.CONCLUIDA.name
                    it.responsavelUid.isNullOrBlank() -> AssignmentStatus.PENDENTE.name
                    else -> AssignmentStatus.ATRIBUIDA.name
                }
                it.copy(status = status)
            } else {
                it
            }
        }
        assignmentsByHouse.value = assignmentsByHouse.value + (houseId to updatedAssignments)

        val uid = assignment.responsavelUid
        if (!uid.isNullOrBlank()) {
            val updatedMembers = membersByHouse.value[houseId].orEmpty().map { member ->
                if (member.uid == uid) {
                    val prev = member.getPointsForMonth(monthKey)
                    member.copy(pontosPorMes = member.pontosPorMes + (monthKey to (prev + delta)))
                } else {
                    member
                }
            }
            membersByHouse.value = membersByHouse.value + (houseId to updatedMembers)
        }
    }

    override suspend fun distributePendingTasks(
        houseId: String,
        semana: String,
    ): Result<List<GreedyDecision>> = runCatching {
        val members = membersByHouse.value[houseId].orEmpty()
        val tasks = tasksByHouse.value[houseId].orEmpty().filter { it.ativa }
        val weekAssignments = assignmentsByHouse.value[houseId].orEmpty().filter { it.semana == semana }
        val decisions = AssignmentRepository.computeGreedyDistribution(
            weekAssignments = weekAssignments,
            recurringTasks = tasks,
            members = members,
            monthKey = monthKey,
        )
        val byId = decisions.associateBy { it.assignmentId }
        val updated = assignmentsByHouse.value[houseId].orEmpty().map { item ->
            val decision = byId[item.id]
            if (decision != null) {
                item.copy(
                    status = AssignmentStatus.ATRIBUIDA.name,
                    responsavelUid = decision.memberUid,
                    responsavelNome = decision.memberName,
                    distribuidaAutomaticamente = true,
                )
            } else {
                item
            }
        }
        assignmentsByHouse.value = assignmentsByHouse.value + (houseId to updated)
        decisions
    }

    fun allTasksForHouse(houseId: String): List<Task> = tasksByHouse.value[houseId].orEmpty()

    fun setAssignmentAssignee(
        houseId: String,
        assignmentId: String,
        assigneeUid: String?,
        assigneeName: String?,
    ) {
        val updated = assignmentsByHouse.value[houseId].orEmpty().map { item ->
            if (item.id == assignmentId) {
                item.copy(
                    responsavelUid = assigneeUid,
                    responsavelNome = assigneeName,
                    status = if (assigneeUid == null) {
                        AssignmentStatus.PENDENTE.name
                    } else {
                        AssignmentStatus.ATRIBUIDA.name
                    },
                )
            } else {
                item
            }
        }
        assignmentsByHouse.value = assignmentsByHouse.value + (houseId to updated)
    }

    fun advanceHouseToWeek(
        houseId: String,
        newWeekKey: String,
        newAssignments: List<Assignment> = emptyList(),
    ) {
        weekKey = newWeekKey
        houses.value[houseId]?.let { house ->
            houses.value = houses.value + (houseId to house.copy(semanaAtual = newWeekKey))
        }
        assignmentsByHouse.value = assignmentsByHouse.value + (
            houseId to (assignmentsByHouse.value[houseId].orEmpty() + newAssignments)
        )
    }
}
