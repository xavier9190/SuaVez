package xavier.pedro.suavez.ui

import xavier.pedro.suavez.ui.state.SuaVezUiState
import xavier.pedro.suavez.ui.state.TasksFilter
import xavier.pedro.suavez.ui.state.UiAssignment
import xavier.pedro.suavez.ui.state.UiMember
import xavier.pedro.suavez.ui.state.firstNameOf

sealed interface TaskAssigneeBadge {
    data object Open : TaskAssigneeBadge
    data class Assigned(val uid: String, val displayName: String) : TaskAssigneeBadge
}

data class TasksFilterChipUiModel(
    val filter: TasksFilter,
    val label: String,
    val isSelected: Boolean,
)

data class TaskItemUiModel(
    val assignment: UiAssignment,
    val isSuaVez: Boolean,
    val showCheckbox: Boolean = true,
    val canToggleDone: Boolean = true,
    val canClaim: Boolean = false,
    val canUnclaim: Boolean = false,
    val canEdit: Boolean = false,
    val assigneeBadge: TaskAssigneeBadge? = null,
) {
    val hasActions: Boolean get() = canClaim || canUnclaim || canEdit
}

data class TasksUiModel(
    val firstName: String,
    val weekNumber: Int,
    val memberCount: Int,
    val donePoints: Int,
    val totalPoints: Int,
    val pendingPoints: Int,
    val doneFraction: Float,
    val pendingFraction: Float,
    val isQuotaCompleted: Boolean,
    val pendingCount: Int,
    val myTasks: List<TaskItemUiModel>,
    val activeFilter: TasksFilter = TasksFilter.Mine,
    val showAdminFilters: Boolean = false,
    val filterChips: List<TasksFilterChipUiModel> = emptyList(),
    val filteredMemberFirstName: String? = null,
    val houseName: String,
    val houseDoneCount: Int,
    val houseTotalCount: Int,
    val houseCompletionPercent: Int,
    val houseProgressFraction: Float,
    val houseRemainingCount: Int,
    val visibleAvatars: List<UiMember>,
    val openTasksCount: Int,
    val openPreviewTasks: List<UiAssignment>,
    val extraOpenTasksCount: Int,
)

fun SuaVezUiState.toTasksUiModel(): TasksUiModel? {
    val user = currentUser ?: return null
    val house = currentHouse ?: return null

    val activeFilter = effectiveTasksFilter
    val membersByUid = members.associateBy { it.uid }
    val filterChips = if (isAdmin) {
        buildList {
            add(TasksFilterChipUiModel(TasksFilter.Mine, "Minhas", activeFilter == TasksFilter.Mine))
            add(TasksFilterChipUiModel(TasksFilter.All, "Todos", activeFilter == TasksFilter.All))
            members.forEach { member ->
                val first = firstNameOf(member.nome)
                val label = if (member.uid == user.uid) "$first (você)" else first
                val memberFilter = TasksFilter.Member(member.uid)
                add(TasksFilterChipUiModel(memberFilter, label, activeFilter == memberFilter))
            }
        }
    } else {
        emptyList()
    }

    val filteredAssignments = when (activeFilter) {
        TasksFilter.Mine -> myAssignments
        TasksFilter.All -> assignments.sortedWith(
            compareBy<UiAssignment>(
                { it.isDone },
                { it.deadline?.urgencyOrder ?: 99 },
                { !it.assigneeUid.isNullOrBlank() },
            ),
        )
        is TasksFilter.Member -> {
            val memberList = assignments.filter { it.assigneeUid == activeFilter.uid }
            val pending = memberList.filter { !it.isDone }
                .sortedBy { it.deadline?.urgencyOrder ?: 99 }
            val done = memberList.filter { it.isDone }
            pending + done
        }
    }

    val firstPendingId = if (activeFilter == TasksFilter.Mine) {
        filteredAssignments.firstOrNull { !it.isDone }?.id
    } else {
        null
    }

    val taskItems = filteredAssignments.map { assignment ->
        val assigneeUid = assignment.assigneeUid
        val isOpen = assigneeUid.isNullOrBlank() && !assignment.isDone
        val isOwnTask = assigneeUid == user.uid
        val badge = if (activeFilter == TasksFilter.Mine) {
            null
        } else if (assigneeUid.isNullOrBlank()) {
            TaskAssigneeBadge.Open
        } else {
            val displayName = membersByUid[assigneeUid]?.let { firstNameOf(it.nome) } ?: "Morador"
            TaskAssigneeBadge.Assigned(uid = assigneeUid, displayName = displayName)
        }
        TaskItemUiModel(
            assignment = assignment,
            isSuaVez = activeFilter == TasksFilter.Mine && !assignment.isDone && assignment.id == firstPendingId,
            showCheckbox = !isOpen,
            canToggleDone = isOwnTask,
            canClaim = isOpen,
            canUnclaim = !assignment.isDone && !assigneeUid.isNullOrBlank() && (isOwnTask || isAdmin),
            canEdit = !assignment.isDone && isAdmin,
            assigneeBadge = badge,
        )
    }

    val filteredMemberFirstName = (activeFilter as? TasksFilter.Member)?.uid?.let { uid ->
        membersByUid[uid]?.let { firstNameOf(it.nome) }
    }

    val donePts = myDonePoints
    val totalPts = myTotalPoints
    val pendingPts = myPendingPoints
    val doneFraction = if (totalPts > 0) {
        (donePts.toFloat() / totalPts.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val pendingFraction = if (totalPts > 0) {
        (pendingPts.toFloat() / totalPts.toFloat()).coerceIn(0f, 1f - doneFraction)
    } else {
        0f
    }

    val houseDone = houseDoneCount
    val houseTotal = houseTotalCount
    val houseProgressFraction = if (houseTotal > 0) {
        (houseDone.toFloat() / houseTotal.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    val openList = openAssignments
    val openPreview = openList.take(2)

    return TasksUiModel(
        firstName = firstNameOf(user.nome),
        weekNumber = house.semanaNumero,
        memberCount = members.size,
        donePoints = donePts,
        totalPoints = totalPts,
        pendingPoints = pendingPts,
        doneFraction = doneFraction,
        pendingFraction = pendingFraction,
        isQuotaCompleted = pendingPts <= 0,
        pendingCount = filteredAssignments.count { !it.isDone },
        myTasks = taskItems,
        activeFilter = activeFilter,
        showAdminFilters = isAdmin,
        filterChips = filterChips,
        filteredMemberFirstName = filteredMemberFirstName,
        houseName = house.nome,
        houseDoneCount = houseDone,
        houseTotalCount = houseTotal,
        houseCompletionPercent = houseCompletionPercent,
        houseProgressFraction = houseProgressFraction,
        houseRemainingCount = (houseTotal - houseDone).coerceAtLeast(0),
        visibleAvatars = members.take(5),
        openTasksCount = openList.size,
        openPreviewTasks = openPreview,
        extraOpenTasksCount = (openList.size - openPreview.size).coerceAtLeast(0),
    )
}
