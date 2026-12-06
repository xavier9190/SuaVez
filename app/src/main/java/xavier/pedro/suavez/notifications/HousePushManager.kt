package xavier.pedro.suavez.notifications

import android.content.Context
import androidx.core.content.edit
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONObject
import xavier.pedro.suavez.BuildConfig
import java.net.HttpURLConnection
import java.net.URL

interface HousePushManager {
    fun syncActiveHouse(houseId: String, userUid: String)
    fun clearActiveHouse()
    suspend fun notifyNewTask(houseId: String, taskTitle: String, assignmentId: String? = null)
}

object NoOpHousePushManager : HousePushManager {
    override fun syncActiveHouse(houseId: String, userUid: String) = Unit
    override fun clearActiveHouse() = Unit
    override suspend fun notifyNewTask(houseId: String, taskTitle: String, assignmentId: String?) = Unit
}

class FcmHousePushManager(context: Context) : HousePushManager {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun readActiveHouseId(): String? =
        prefs.getString(KEY_ACTIVE_HOUSE_ID, null)?.takeIf { it.isNotBlank() }

    fun readCurrentUserUid(): String? =
        prefs.getString(KEY_CURRENT_USER_UID, null)?.takeIf { it.isNotBlank() }

    override fun syncActiveHouse(houseId: String, userUid: String) {
        val cleanHouseId = houseId.trim()
        val cleanUid = userUid.trim()
        if (cleanHouseId.isEmpty() || cleanUid.isEmpty()) return

        val previousHouseId = readActiveHouseId()
        if (previousHouseId != null && previousHouseId != cleanHouseId) {
            runCatching {
                FirebaseMessaging.getInstance().unsubscribeFromTopic(topicForHouse(previousHouseId))
            }
        }
        prefs.edit {
            putString(KEY_ACTIVE_HOUSE_ID, cleanHouseId)
            putString(KEY_CURRENT_USER_UID, cleanUid)
        }
        runCatching {
            FirebaseMessaging.getInstance().subscribeToTopic(topicForHouse(cleanHouseId))
        }
    }

    override fun clearActiveHouse() {
        val previousHouseId = readActiveHouseId()
        prefs.edit {
            remove(KEY_ACTIVE_HOUSE_ID)
            remove(KEY_CURRENT_USER_UID)
        }
        if (previousHouseId != null) {
            runCatching {
                FirebaseMessaging.getInstance().unsubscribeFromTopic(topicForHouse(previousHouseId))
            }
        }
    }

    fun resubscribeIfActive() {
        val activeHouseId = readActiveHouseId() ?: return
        runCatching {
            FirebaseMessaging.getInstance().subscribeToTopic(topicForHouse(activeHouseId))
        }
    }

    override suspend fun notifyNewTask(
        houseId: String,
        taskTitle: String,
        assignmentId: String?,
    ) {
        val endpoint = BuildConfig.NOTIFY_NEW_TASK_URL.trim()
        if (endpoint.isEmpty()) return

        val idToken = runCatching {
            FirebaseAuth.getInstance().currentUser?.getIdToken(false)?.await()?.token
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: return

        val payload = JSONObject().apply {
            put("houseId", houseId)
            put("taskTitle", taskTitle)
            if (!assignmentId.isNullOrBlank()) {
                put("assignmentId", assignmentId)
            }
        }.toString()

        withContext(Dispatchers.IO) {
            runCatching {
                val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 8_000
                    readTimeout = 8_000
                    doOutput = true
                    setRequestProperty("Authorization", "Bearer $idToken")
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                }
                try {
                    connection.outputStream.use { out ->
                        out.write(payload.toByteArray(Charsets.UTF_8))
                    }
                    connection.responseCode
                } finally {
                    connection.disconnect()
                }
            }
        }
    }

    companion object {
        private const val PREFS_NAME = "suavez_push_state"
        private const val KEY_ACTIVE_HOUSE_ID = "active_house_id"
        private const val KEY_CURRENT_USER_UID = "current_user_uid"

        fun topicForHouse(houseId: String): String = "house_$houseId"
    }
}
