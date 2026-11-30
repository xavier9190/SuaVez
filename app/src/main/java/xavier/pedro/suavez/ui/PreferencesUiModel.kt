package xavier.pedro.suavez.ui

import xavier.pedro.suavez.data.model.MIN_TASKS_FOR_ODEIO_EFFECT
import xavier.pedro.suavez.data.model.PreferenceLevel
import xavier.pedro.suavez.data.model.maxOdeioForTaskCount
import xavier.pedro.suavez.ui.state.SuaVezUiState
import xavier.pedro.suavez.ui.state.UiRecurringTask

data class PreferenceTaskItemUiModel(
    val task: UiRecurringTask,
    val selectedPreference: PreferenceLevel,
)

data class PreferencesUiModel(
    val items: List<PreferenceTaskItemUiModel>,
) {
    val isEmpty: Boolean get() = items.isEmpty()
    val maxOdeio: Int get() = maxOdeioForTaskCount(items.size)
    val usedOdeio: Int get() = items.count { it.selectedPreference == PreferenceLevel.ODEIO }
    val remainingOdeio: Int get() = (maxOdeio - usedOdeio).coerceAtLeast(0)
    val canMarkMoreOdeio: Boolean get() = usedOdeio < maxOdeio
    val isOdeioIgnoredInDistribution: Boolean
        get() = items.isNotEmpty() && items.size < MIN_TASKS_FOR_ODEIO_EFFECT
}

fun SuaVezUiState.toPreferencesUiModel(): PreferencesUiModel? {
    if (currentUser == null || currentHouse == null) return null
    val items = recurringTasks.map { task ->
        PreferenceTaskItemUiModel(
            task = task,
            selectedPreference = getMyPreference(task.id),
        )
    }
    return PreferencesUiModel(items = items)
}
