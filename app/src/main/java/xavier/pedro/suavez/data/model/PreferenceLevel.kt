package xavier.pedro.suavez.data.model

import kotlin.math.floor

const val MIN_TASKS_FOR_ODEIO_EFFECT = 3
const val ODEIO_MAX_RATIO = 0.2

fun maxOdeioForTaskCount(taskCount: Int): Int =
    if (taskCount <= 0) 0 else floor(taskCount * ODEIO_MAX_RATIO).toInt().coerceAtLeast(1)

enum class PreferenceLevel(val label: String) {
    ODEIO("Odeio"),
    TANTO_FAZ("Tanto faz"),
    GOSTO("Gosto");

    companion object {
        fun fromString(value: String?): PreferenceLevel {
            return entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: TANTO_FAZ
        }
    }
}
