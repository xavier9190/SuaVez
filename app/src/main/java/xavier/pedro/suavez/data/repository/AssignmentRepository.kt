package xavier.pedro.suavez.data.repository

import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import xavier.pedro.suavez.data.model.Assignment
import xavier.pedro.suavez.data.model.AssignmentStatus
import xavier.pedro.suavez.data.model.House
import xavier.pedro.suavez.data.model.Member
import xavier.pedro.suavez.data.model.MIN_TASKS_FOR_ODEIO_EFFECT
import xavier.pedro.suavez.data.model.PreferenceLevel
import xavier.pedro.suavez.data.model.Task
import xavier.pedro.suavez.ui.state.TaskCategory
import xavier.pedro.suavez.ui.state.TaskDeadline
import xavier.pedro.suavez.ui.state.TaskFrequency
import java.util.Locale
import kotlin.math.roundToInt

data class GreedyDecision(
    val assignmentId: String,
    val memberUid: String,
    val memberName: String,
)

data class RolloverPlan(
    val newWeekKey: String,
    val rolledOverAssignments: List<Assignment>,
    val catalogAssignments: List<Assignment>,
)

class AssignmentRepository(
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance(),
) {

    private fun houseDoc(houseId: String) =
        firestore.collection(HouseRepository.COLLECTION_HOUSES).document(houseId)

    private fun assignmentsCol(houseId: String) =
        houseDoc(houseId).collection(HouseRepository.SUBCOLLECTION_ASSIGNMENTS)

    private fun membersCol(houseId: String) =
        houseDoc(houseId).collection(HouseRepository.SUBCOLLECTION_MEMBERS)

    private fun tasksCol(houseId: String) =
        houseDoc(houseId).collection(HouseRepository.SUBCOLLECTION_TASKS)

    fun observeWeekAssignments(
        houseId: String,
        semana: String = DateCycleUtils.currentIsoWeekKey(),
    ): Flow<List<Assignment>> = callbackFlow {
        val registration = assignmentsCol(houseId)
            .whereEqualTo("semana", semana)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    close(error)
                    return@addSnapshotListener
                }
                val items = snapshot?.documents?.mapNotNull { doc ->
                    doc.toObject(Assignment::class.java)?.copy(id = doc.id)
                }.orEmpty()
                trySend(items)
            }
        awaitClose { registration.remove() }
    }

    suspend fun claimOpenTask(
        houseId: String,
        assignmentId: String,
        memberUid: String,
        memberName: String,
    ): Result<Unit> = runCatching {
        assignmentsCol(houseId).document(assignmentId)
            .update(
                mapOf(
                    "status" to AssignmentStatus.ATRIBUIDA.name,
                    "responsavelUid" to memberUid,
                    "responsavelNome" to memberName,
                    "distribuidaAutomaticamente" to false,
                ),
            )
            .await()
    }

    suspend fun unclaimTask(
        houseId: String,
        assignmentId: String,
    ): Result<Unit> = runCatching {
        assignmentsCol(houseId).document(assignmentId)
            .update(
                mapOf(
                    "status" to AssignmentStatus.PENDENTE.name,
                    "responsavelUid" to null,
                    "responsavelNome" to null,
                    "distribuidaAutomaticamente" to false,
                ),
            )
            .await()
    }

    suspend fun addWeeklyTask(
        houseId: String,
        title: String,
        category: TaskCategory,
        points: Int,
        deadline: TaskDeadline = TaskDeadline.SEM_PRAZO,
        createdByUid: String,
        semana: String = DateCycleUtils.currentIsoWeekKey(),
        descricao: String = "",
        dataAgendada: String? = null,
        horario: String? = null,
    ): Result<Assignment> = runCatching {
        val cleanTitle = title.trim()
        require(cleanTitle.isNotEmpty()) { "O título da tarefa não pode ser vazio." }

        val cleanDate = dataAgendada?.trim()?.takeIf { it.isNotEmpty() }
        val cleanTime = horario?.trim()?.takeIf { it.isNotEmpty() }
        val targetWeek = cleanDate?.let { DateCycleUtils.isoWeekKeyForDate(it) } ?: semana

        val docRef = assignmentsCol(houseId).document()
        val assignment = Assignment(
            id = docRef.id,
            semana = targetWeek,
            taskId = null,
            titulo = cleanTitle,
            descricao = descricao.trim(),
            peso = points,
            deadline = if (cleanDate != null) null else deadline.name,
            dataAgendada = cleanDate,
            horario = cleanTime,
            categoriaId = category.name.lowercase(Locale.ROOT),
            categoriaNome = category.label,
            status = AssignmentStatus.PENDENTE.name,
            responsavelUid = null,
            responsavelNome = null,
            ehAvulsa = true,
            ehRollover = false,
            urgente = cleanDate == null && deadline == TaskDeadline.HOJE,
            semanaOrigem = null,
            distribuidaAutomaticamente = false,
            criadaPorUid = createdByUid,
        )
        docRef.set(assignment).await()
        assignment
    }

    suspend fun updateWeeklyAssignment(
        houseId: String,
        assignmentId: String,
        title: String,
        category: TaskCategory,
        points: Int,
        deadline: TaskDeadline = TaskDeadline.SEM_PRAZO,
        dataAgendada: String? = null,
        horario: String? = null,
    ): Result<Unit> = runCatching {
        val cleanTitle = title.trim()
        require(cleanTitle.isNotEmpty()) { "O título da tarefa não pode ser vazio." }

        val cleanDate = dataAgendada?.trim()?.takeIf { it.isNotEmpty() }
        val cleanTime = horario?.trim()?.takeIf { it.isNotEmpty() }

        val docRef = assignmentsCol(houseId).document(assignmentId)
        val snap = docRef.get().await()
        val isRollover = snap.getBoolean("ehRollover") == true
        val currentWeek = snap.getString("semana").orEmpty()
        val targetWeek = cleanDate?.let { DateCycleUtils.isoWeekKeyForDate(it) } ?: currentWeek

        val updates = mutableMapOf<String, Any?>(
            "titulo" to cleanTitle,
            "peso" to points,
            "deadline" to if (cleanDate != null) null else deadline.name,
            "dataAgendada" to cleanDate,
            "horario" to cleanTime,
            "categoriaId" to category.name.lowercase(Locale.ROOT),
            "categoriaNome" to category.label,
            "urgente" to (isRollover || (cleanDate == null && deadline == TaskDeadline.HOJE)),
        )
        if (targetWeek.isNotBlank()) {
            updates["semana"] = targetWeek
        }
        docRef.update(updates).await()
    }

    suspend fun deleteAssignment(
        houseId: String,
        assignmentId: String,
    ): Result<Unit> = runCatching {
        assignmentsCol(houseId).document(assignmentId)
            .delete()
            .await()
    }

    suspend fun deleteRecurringAssignmentAndFuture(
        houseId: String,
        assignmentId: String,
        recurringTaskId: String,
        fromWeekKey: String = DateCycleUtils.currentIsoWeekKey(),
        fromDateKey: String? = null,
        hardDeleteTask: Boolean = false,
    ): Result<Unit> = runCatching {
        val batch = firestore.batch()
        batch.delete(assignmentsCol(houseId).document(assignmentId))

        val relatedAssignments = assignmentsCol(houseId)
            .whereEqualTo("taskId", recurringTaskId)
            .get()
            .await()

        relatedAssignments.documents.forEach { doc ->
            val docWeek = doc.getString("semana").orEmpty()
            val docDate = doc.getString("dataAgendada")
            val isDone = doc.getString("status") == AssignmentStatus.CONCLUIDA.name
            val isTargetOrFuture = doc.id == assignmentId ||
                docWeek > fromWeekKey ||
                (docWeek == fromWeekKey && (fromDateKey == null || docDate == null || docDate >= fromDateKey))
            if (!isDone && isTargetOrFuture) {
                batch.delete(doc.reference)
            }
        }

        val taskRef = tasksCol(houseId).document(recurringTaskId)
        if (hardDeleteTask) {
            batch.delete(taskRef)
        } else {
            batch.update(taskRef, "ativa", false)
        }
        batch.commit().await()
    }

    suspend fun setTaskCompleted(
        houseId: String,
        assignment: Assignment,
        completed: Boolean,
        monthKey: String = DateCycleUtils.currentMonthKey(),
    ): Result<Unit> = runCatching {
        require(assignment.id.isNotBlank()) { "O identificador da tarefa não pode ser vazio." }
        val assignmentRef = assignmentsCol(houseId).document(assignment.id)

        firestore.runTransaction { transaction ->
            val snap = transaction.get(assignmentRef)
            val remote = snap.toObject(Assignment::class.java)?.copy(id = snap.id)
                ?: return@runTransaction
            if (remote.isConcluida() == completed) return@runTransaction

            val assigneeUid = remote.responsavelUid
            val pointsDelta = remote.peso.toLong()

            val (targetMonthKey, signedDelta) = if (completed) {
                transaction.update(
                    assignmentRef,
                    mapOf(
                        "status" to AssignmentStatus.CONCLUIDA.name,
                        "concluidaEm" to FieldValue.serverTimestamp(),
                    ),
                )
                monthKey to pointsDelta
            } else {
                val originMonthKey = DateCycleUtils.monthKeyFrom(
                    timestamp = remote.concluidaEm,
                    fallbackMonthKey = monthKey,
                )
                val revertedStatus = if (assigneeUid.isNullOrBlank()) {
                    AssignmentStatus.PENDENTE.name
                } else {
                    AssignmentStatus.ATRIBUIDA.name
                }
                transaction.update(
                    assignmentRef,
                    mapOf(
                        "status" to revertedStatus,
                        "concluidaEm" to null,
                    ),
                )
                originMonthKey to -pointsDelta
            }

            if (!assigneeUid.isNullOrBlank()) {
                transaction.update(
                    membersCol(houseId).document(assigneeUid),
                    FieldPath.of("pontosPorMes", targetMonthKey),
                    FieldValue.increment(signedDelta),
                )
            }
        }.await()
    }

    suspend fun distributePendingTasks(
        houseId: String,
        semana: String = DateCycleUtils.currentIsoWeekKey(),
        monthKey: String = DateCycleUtils.currentMonthKey(),
    ): Result<List<GreedyDecision>> = runCatching {
        val membersSnap = membersCol(houseId).get().await()
        val members = membersSnap.documents.mapNotNull { doc ->
            doc.toObject(Member::class.java)?.copy(uid = doc.id)
        }
        if (members.isEmpty()) return@runCatching emptyList()

        val tasksSnap = tasksCol(houseId).whereEqualTo("ativa", true).get().await()
        val recurringTasks = tasksSnap.documents.mapNotNull { doc ->
            doc.toObject(Task::class.java)?.copy(id = doc.id)
        }

        val assignmentsSnap = assignmentsCol(houseId)
            .whereEqualTo("semana", semana)
            .get()
            .await()
        val weekAssignments = assignmentsSnap.documents.mapNotNull { doc ->
            doc.toObject(Assignment::class.java)?.copy(id = doc.id)
        }

        val decisions = computeGreedyDistribution(
            weekAssignments = weekAssignments,
            recurringTasks = recurringTasks,
            members = members,
            monthKey = monthKey,
        )
        if (decisions.isEmpty()) return@runCatching emptyList()

        val batch = firestore.batch()
        decisions.forEach { decision ->
            val ref = assignmentsCol(houseId).document(decision.assignmentId)
            batch.update(
                ref,
                mapOf(
                    "status" to AssignmentStatus.ATRIBUIDA.name,
                    "responsavelUid" to decision.memberUid,
                    "responsavelNome" to decision.memberName,
                    "distribuidaAutomaticamente" to true,
                ),
            )
        }
        batch.commit().await()
        decisions
    }

    suspend fun ensureCurrentWeekAndRollover(
        houseId: String,
        targetWeekKey: String = DateCycleUtils.currentIsoWeekKey(),
    ): Result<RolloverPlan?> = runCatching {
        val houseRef = houseDoc(houseId)
        val houseSnap = houseRef.get().await()
        if (!houseSnap.exists()) return@runCatching null

        val house = houseSnap.toObject(House::class.java)?.copy(id = houseSnap.id)
            ?: return@runCatching null
        val previousWeek = house.semanaAtual

        if (previousWeek == targetWeekKey) {
            return@runCatching null
        }

        val previousAssignments = if (previousWeek.isNotBlank()) {
            assignmentsCol(houseId)
                .whereEqualTo("semana", previousWeek)
                .get()
                .await()
                .documents
                .mapNotNull { doc -> doc.toObject(Assignment::class.java)?.copy(id = doc.id) }
        } else {
            emptyList()
        }

        val existingNewWeekAssignments = assignmentsCol(houseId)
            .whereEqualTo("semana", targetWeekKey)
            .get()
            .await()
            .documents
            .mapNotNull { doc -> doc.toObject(Assignment::class.java)?.copy(id = doc.id) }

        val activeCatalogTasks = tasksCol(houseId)
            .whereEqualTo("ativa", true)
            .get()
            .await()
            .documents
            .mapNotNull { doc -> doc.toObject(Task::class.java)?.copy(id = doc.id) }

        firestore.runTransaction { transaction ->
            // Reads-before-writes obrigatório no SDK do Firestore
            val freshHouseSnap = transaction.get(houseRef)
            if (!freshHouseSnap.exists()) return@runTransaction null
            val freshHouse = freshHouseSnap.toObject(House::class.java)?.copy(id = freshHouseSnap.id)
                ?: return@runTransaction null

            if (freshHouse.semanaAtual == targetWeekKey) {
                return@runTransaction null
            }
            check(freshHouse.semanaAtual == previousWeek) {
                "Semana atual da casa mudou concorrentemente (${freshHouse.semanaAtual} != $previousWeek)."
            }

            val refreshedPreviousAssignments = previousAssignments
                .filter { !it.isConcluida() }
                .mapNotNull { old ->
                    if (old.id.isBlank()) {
                        old
                    } else {
                        val snap = transaction.get(assignmentsCol(houseId).document(old.id))
                        snap.toObject(Assignment::class.java)?.copy(id = snap.id)
                    }
                }

            val plan = buildWeekRolloverPlan(
                previousWeekKey = previousWeek,
                newWeekKey = targetWeekKey,
                previousWeekAssignments = refreshedPreviousAssignments,
                activeCatalogTasks = activeCatalogTasks,
                existingNewWeekAssignments = existingNewWeekAssignments,
                createdByUid = freshHouse.criadaPorUid,
            )

            // Remover pendentes da semana anterior ao fazer rollover para a nova semana
            refreshedPreviousAssignments
                .filter { !it.isConcluida() && it.id.isNotBlank() }
                .forEach { oldIncomplete ->
                    transaction.delete(assignmentsCol(houseId).document(oldIncomplete.id))
                }

            plan.rolledOverAssignments.forEach { rolloverItem ->
                val docRef = if (rolloverItem.id.isNotBlank()) {
                    assignmentsCol(houseId).document(rolloverItem.id)
                } else {
                    assignmentsCol(houseId).document()
                }
                transaction.set(docRef, rolloverItem.copy(id = docRef.id))
            }

            plan.catalogAssignments.forEach { catalogItem ->
                val docRef = if (catalogItem.id.isNotBlank()) {
                    assignmentsCol(houseId).document(catalogItem.id)
                } else {
                    assignmentsCol(houseId).document()
                }
                transaction.set(docRef, catalogItem.copy(id = docRef.id))
            }

            transaction.update(houseRef, "semanaAtual", targetWeekKey)
            plan
        }.await()
    }

    companion object {

        fun computeGreedyDistribution(
            weekAssignments: List<Assignment>,
            recurringTasks: List<Task>,
            members: List<Member>,
            monthKey: String = DateCycleUtils.currentMonthKey(),
            targetWeekKey: String? = weekAssignments.firstOrNull()?.semana?.takeIf { it.isNotBlank() },
        ): List<GreedyDecision> {
            if (members.isEmpty()) return emptyList()

            val open = weekAssignments
                .filter { it.responsavelUid.isNullOrBlank() && !it.isConcluida() }
                .sortedByDescending { it.peso }
            if (open.isEmpty()) return emptyList()

            val activeTasks = recurringTasks.filter { it.ativa }
            val totalCatalogPoints = activeTasks.sumOf { task ->
                val occurrences = if (!targetWeekKey.isNullOrBlank()) {
                    DateCycleUtils.calculateOccurrencesInWeek(task, targetWeekKey).size
                } else if (task.diasSemana.isNotEmpty()) {
                    task.diasSemana.distinct().size
                } else {
                    1
                }
                task.peso * occurrences
            }
            val quota = if (totalCatalogPoints > 0) {
                (totalCatalogPoints.toDouble() / members.size).roundToInt().toDouble()
            } else {
                val totalWeekPoints = weekAssignments.sumOf { it.peso }
                (totalWeekPoints.toDouble() / members.size).roundToInt().toDouble()
            }
            val toleranceLimit = quota * 1.10

            val currentLoad = members.associate { m ->
                val load = weekAssignments
                    .filter { it.responsavelUid == m.uid }
                    .sumOf { it.peso }
                m.uid to load
            }.toMutableMap()

            val decisions = mutableListOf<GreedyDecision>()

            val ignoreOdeio = activeTasks.size < MIN_TASKS_FOR_ODEIO_EFFECT

            for (task in open) {
                val refTaskId = task.taskId
                fun prefOf(m: Member): PreferenceLevel =
                    if (!refTaskId.isNullOrBlank()) m.getPreferenceFor(refTaskId)
                    else PreferenceLevel.TANTO_FAZ

                var candidates = members.filter { m ->
                    (ignoreOdeio || prefOf(m) != PreferenceLevel.ODEIO) &&
                        ((currentLoad[m.uid] ?: 0) + task.peso) <= toleranceLimit
                }
                if (candidates.isEmpty()) {
                    candidates = members.filter { m -> ignoreOdeio || prefOf(m) != PreferenceLevel.ODEIO }
                }
                if (candidates.isEmpty()) {
                    candidates = members
                }

                val chosen = candidates.sortedWith(
                    compareByDescending<Member> { m -> quota - (currentLoad[m.uid] ?: 0) }
                        .thenByDescending { m -> if (prefOf(m) == PreferenceLevel.GOSTO) 1 else 0 }
                        .thenBy { m -> m.getPointsForMonth(monthKey) }
                ).first()

                decisions.add(
                    GreedyDecision(
                        assignmentId = task.id,
                        memberUid = chosen.uid,
                        memberName = chosen.nome,
                    ),
                )
                currentLoad[chosen.uid] = (currentLoad[chosen.uid] ?: 0) + task.peso
            }

            return decisions
        }

        fun catalogAssignmentId(weekKey: String, taskId: String): String =
            "${weekKey}_task_${taskId}"

        fun rolloverAssignmentId(weekKey: String, oldAssignmentId: String): String =
            "${weekKey}_rollover_${oldAssignmentId}"

        fun buildRecurringOccurrenceAssignment(
            weekKey: String,
            task: Task,
            dateKey: String,
            createdByUid: String = "",
        ): Assignment {
            val freq = task.frequencia.toTaskFrequency()
            val deterministicId = if (task.id.isNotBlank()) {
                DateCycleUtils.buildDeterministicAssignmentId(weekKey, task.id, dateKey)
            } else {
                ""
            }
            return Assignment(
                id = deterministicId,
                semana = weekKey,
                taskId = task.id,
                titulo = task.titulo,
                descricao = task.descricao,
                peso = task.peso,
                deadline = if (freq == TaskFrequency.DIARIA) TaskDeadline.HOJE.name else TaskDeadline.DOMINGO.name,
                dataAgendada = dateKey,
                horario = task.horario,
                categoriaId = task.categoriaId,
                categoriaNome = task.categoriaNome,
                status = AssignmentStatus.PENDENTE.name,
                responsavelUid = null,
                responsavelNome = null,
                ehAvulsa = false,
                ehRollover = false,
                urgente = freq == TaskFrequency.DIARIA,
                semanaOrigem = null,
                distribuidaAutomaticamente = false,
                criadaPorUid = task.criadaPorUid.ifBlank { createdByUid },
                concluidaEm = null,
            )
        }

        fun buildWeekRolloverPlan(
            previousWeekKey: String,
            newWeekKey: String,
            previousWeekAssignments: List<Assignment>,
            activeCatalogTasks: List<Task>,
            existingNewWeekAssignments: List<Assignment> = emptyList(),
            createdByUid: String = "",
        ): RolloverPlan {
            val existingIds = existingNewWeekAssignments
                .mapNotNull { it.id.ifBlank { null } }
                .toSet()

            val rolledOver = previousWeekAssignments
                .filter { !it.isConcluida() }
                .map { old ->
                    val deterministicId = old.id
                        .takeIf { it.isNotBlank() }
                        ?.let { rolloverAssignmentId(newWeekKey, it) }
                        .orEmpty()
                    old.copy(
                        id = deterministicId,
                        semana = newWeekKey,
                        deadline = TaskDeadline.HOJE.name,
                        status = AssignmentStatus.PENDENTE.name,
                        responsavelUid = null,
                        responsavelNome = null,
                        ehRollover = true,
                        urgente = true,
                        semanaOrigem = old.semanaOrigem ?: previousWeekKey.ifBlank { null },
                        distribuidaAutomaticamente = false,
                        concluidaEm = null,
                    )
                }
                .filter { it.id.isBlank() || it.id !in existingIds }

            val existingCatalogKeys = existingNewWeekAssignments
                .filter { !it.ehRollover }
                .flatMap { existing ->
                    listOfNotNull(
                        existing.id.takeIf { it.isNotBlank() },
                        existing.taskId?.let { tid ->
                            existing.dataAgendada?.let { d -> "${tid}_${d}" } ?: tid
                        },
                    )
                }
                .toSet()

            val catalogInstances = activeCatalogTasks
                .filter { it.ativa }
                .flatMap { task ->
                    val occurrences = DateCycleUtils.calculateOccurrencesInWeek(task, newWeekKey)
                    occurrences.mapNotNull { dateKey ->
                        val deterministicId = if (task.id.isNotBlank()) {
                            DateCycleUtils.buildDeterministicAssignmentId(newWeekKey, task.id, dateKey)
                        } else {
                            ""
                        }
                        val legacyId = if (task.id.isNotBlank()) catalogAssignmentId(newWeekKey, task.id) else ""
                        val alreadyExists = deterministicId in existingIds ||
                            deterministicId in existingCatalogKeys ||
                            "${task.id}_${dateKey}" in existingCatalogKeys ||
                            (occurrences.size == 1 && (legacyId in existingIds || task.id in existingCatalogKeys))
                        if (alreadyExists) {
                            null
                        } else {
                            buildRecurringOccurrenceAssignment(newWeekKey, task, dateKey, createdByUid)
                        }
                    }
                }

            return RolloverPlan(
                newWeekKey = newWeekKey,
                rolledOverAssignments = rolledOver,
                catalogAssignments = catalogInstances,
            )
        }
    }
}
