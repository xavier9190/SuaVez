package xavier.pedro.suavez.ui

import android.content.res.ColorStateList
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.ContextCompat
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import kotlinx.coroutines.launch
import xavier.pedro.suavez.R
import xavier.pedro.suavez.databinding.FragmentTasksBinding
import xavier.pedro.suavez.databinding.ItemOpenTaskPreviewBinding
import xavier.pedro.suavez.databinding.ItemTaskCardBinding
import xavier.pedro.suavez.ui.state.SuaVezSharedViewModel
import xavier.pedro.suavez.ui.state.TasksFilter
import xavier.pedro.suavez.ui.state.avatarIndexFor
import xavier.pedro.suavez.ui.state.initialsOf
import java.util.Locale
import kotlin.math.roundToInt

class TasksFragment : Fragment() {

    private var _binding: FragmentTasksBinding? = null
    private val binding get() = _binding!!

    private val sharedViewModel: SuaVezSharedViewModel by activityViewModels {
        SuaVezSharedViewModel.Factory
    }

    private var renderedFilterChips: List<TasksFilterChipUiModel> = emptyList()
    private var isSyncingFilterChips = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentTasksBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.btnAddActivityTop.setOnClickListener { openCreateActivitySheet() }
        binding.btnCreateActivityDashed.setOnClickListener { openCreateActivitySheet() }
        binding.btnEmptyOpenTasks.setOnClickListener { openOpenTasks() }
        binding.btnViewOpenTasks.setOnClickListener { openOpenTasks() }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                sharedViewModel.uiState.collect { state ->
                    val model = state.toTasksUiModel() ?: return@collect
                    renderTasksUi(model)
                }
            }
        }
    }

    private fun openCreateActivitySheet() {
        if (childFragmentManager.findFragmentByTag(ActivityFormBottomSheet.TAG) == null &&
            !childFragmentManager.isStateSaved
        ) {
            ActivityFormBottomSheet.newCreateInstance()
                .show(childFragmentManager, ActivityFormBottomSheet.TAG)
        }
    }

    private fun openOpenTasks() {
        findNavController().navigate(R.id.action_tasksFragment_to_openTasksFragment)
    }

    private fun renderTasksUi(model: TasksUiModel) {
        val ctx = requireContext()

        // 1. Saudação
        binding.tvGreeting.text = getString(R.string.tasks_greeting, model.firstName)
        binding.tvWeekMeta.text = if (model.memberCount == 1) {
            getString(R.string.tasks_week_meta_singular, model.weekNumber)
        } else {
            getString(R.string.tasks_week_meta_plural, model.weekNumber, model.memberCount)
        }

        // 2. Sua cota da semana
        if (model.isQuotaCompleted) {
            binding.tvQuotaStatusChip.text = getString(R.string.tasks_quota_completed)
            ViewCompat.setBackgroundTintList(
                binding.tvQuotaStatusChip,
                ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.nevoa)),
            )
            binding.tvQuotaStatusChip.setTextColor(ContextCompat.getColor(ctx, R.color.verde_fundo))
        } else {
            binding.tvQuotaStatusChip.text = getString(R.string.tasks_quota_pending_pts, model.pendingPoints)
            ViewCompat.setBackgroundTintList(
                binding.tvQuotaStatusChip,
                ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.ambar_vez_suave)),
            )
            binding.tvQuotaStatusChip.setTextColor(ContextCompat.getColor(ctx, R.color.ambar_vez_texto))
        }

        val doneStr = model.donePoints.toString()
        val suffixStr = getString(R.string.tasks_quota_points_suffix, model.totalPoints)
        val quotaSpan = SpannableStringBuilder(doneStr).apply {
            setSpan(AbsoluteSizeSpan(40, true), 0, doneStr.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(StyleSpan(Typeface.BOLD), 0, doneStr.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(
                ForegroundColorSpan(ContextCompat.getColor(ctx, R.color.verde_casa)),
                0,
                doneStr.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
            val suffixStart = length
            append(suffixStr)
            setSpan(AbsoluteSizeSpan(16, true), suffixStart, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(
                ForegroundColorSpan(ContextCompat.getColor(ctx, R.color.tinta_suave)),
                suffixStart,
                length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        binding.tvQuotaPoints.text = quotaSpan
        binding.quotaProgressBar.setProgress(model.doneFraction, model.pendingFraction)

        // 3. Tarefas da semana (com filtros para Admin)
        binding.tvTasksSectionTitle.text = when (model.activeFilter) {
            TasksFilter.Mine -> getString(R.string.tasks_my_section_title)
            TasksFilter.All -> getString(R.string.tasks_all_section_title)
            is TasksFilter.Member -> getString(
                R.string.tasks_member_section_title,
                model.filteredMemberFirstName.orEmpty(),
            )
        }
        binding.tvPendingCountChip.text = if (model.pendingCount == 1) {
            getString(R.string.tasks_pending_one)
        } else {
            getString(R.string.tasks_pending_many, model.pendingCount)
        }
        renderAdminFilterChips(model)

        if (model.myTasks.isEmpty()) {
            binding.cardEmptyTasks.isVisible = true
            binding.llMyTasksContainer.isVisible = false
            binding.llMyTasksContainer.removeAllViews()
            renderContextualEmptyState(model)
        } else {
            binding.cardEmptyTasks.isVisible = false
            binding.llMyTasksContainer.isVisible = true
            binding.llMyTasksContainer.removeAllViews()
            model.myTasks.forEach { item ->
                val cardBinding = ItemTaskCardBinding.inflate(
                    layoutInflater,
                    binding.llMyTasksContainer,
                    false,
                )
                bindTaskCard(cardBinding, item)
                binding.llMyTasksContainer.addView(cardBinding.root)
            }
        }

        // 4. Ritmo da casa + prévia de Tarefas abertas
        binding.tvHouseRhythmSubtitle.text = getString(R.string.tasks_rhythm_subtitle, model.houseName)
        binding.tvHousePct.text = getString(R.string.tasks_rhythm_pct, model.houseCompletionPercent)
        binding.circularHouseProgress.progress = (model.houseProgressFraction * 100f)
            .roundToInt()
            .coerceIn(0, 100)
        binding.tvHouseDoneSummary.text = getString(
            R.string.tasks_rhythm_done_summary,
            model.houseDoneCount,
            model.houseTotalCount,
        )
        binding.tvHouseRemaining.text = if (model.houseRemainingCount > 0) {
            getString(R.string.tasks_rhythm_remaining, model.houseRemainingCount)
        } else {
            getString(R.string.tasks_rhythm_all_done)
        }

        renderMemberAvatars(model.visibleAvatars)

        binding.tvOpenTasksCountChip.text = String.format(Locale.getDefault(), "%d", model.openTasksCount)
        if (model.openPreviewTasks.isEmpty()) {
            binding.tvOpenTasksEmpty.isVisible = true
            binding.llOpenTasksPreview.isVisible = false
            binding.llOpenTasksPreview.removeAllViews()
            binding.tvOpenTasksExtra.isVisible = false
        } else {
            binding.tvOpenTasksEmpty.isVisible = false
            binding.llOpenTasksPreview.isVisible = true
            binding.llOpenTasksPreview.removeAllViews()
            model.openPreviewTasks.forEachIndexed { index, openTask ->
                val rowBinding = ItemOpenTaskPreviewBinding.inflate(
                    layoutInflater,
                    binding.llOpenTasksPreview,
                    false,
                )
                rowBinding.dividerOpenPreview.isVisible = index > 0
                val effortStyle = requireContext().effortVisualStyle(openTask.effortLevel)
                ViewCompat.setBackgroundTintList(
                    rowBinding.flOpenIconCircle,
                    ColorStateList.valueOf(effortStyle.bg),
                )
                rowBinding.ivOpenTaskIcon.setImageResource(openTask.iconHint.iconRes())
                rowBinding.ivOpenTaskIcon.imageTintList = ColorStateList.valueOf(effortStyle.iconTint)
                rowBinding.tvOpenTaskTitle.text = openTask.titulo
                ViewCompat.setBackgroundTintList(
                    rowBinding.tvOpenTaskEffort,
                    ColorStateList.valueOf(effortStyle.bg),
                )
                rowBinding.tvOpenTaskEffort.setTextColor(effortStyle.pillText)
                rowBinding.tvOpenTaskEffort.text = formatPoints(openTask.pontos)
                binding.llOpenTasksPreview.addView(rowBinding.root)
            }
            binding.tvOpenTasksExtra.isVisible = model.extraOpenTasksCount > 0
            if (model.extraOpenTasksCount > 0) {
                binding.tvOpenTasksExtra.text = if (model.extraOpenTasksCount == 1) {
                    getString(R.string.tasks_open_preview_extra_one)
                } else {
                    getString(R.string.tasks_open_preview_extra_many, model.extraOpenTasksCount)
                }
            }
        }
    }

    private fun bindTaskCard(cardBinding: ItemTaskCardBinding, item: TaskItemUiModel) {
        val ctx = requireContext()
        val task = item.assignment
        val showSuaVez = item.isSuaVez && !task.isDone
        val nightMode = ctx.isNightMode()

        cardBinding.viewSuaVezAccent.isVisible = showSuaVez
        cardBinding.tvSuaVezBadge.isVisible = showSuaVez
        when (val badge = item.assigneeBadge) {
            null -> cardBinding.tvAssigneeBadge.isVisible = false
            TaskAssigneeBadge.Open -> {
                cardBinding.tvAssigneeBadge.isVisible = true
                cardBinding.tvAssigneeBadge.text = getString(R.string.tasks_badge_open)
                ViewCompat.setBackgroundTintList(
                    cardBinding.tvAssigneeBadge,
                    ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.ambar_vez_suave)),
                )
                cardBinding.tvAssigneeBadge.setTextColor(ContextCompat.getColor(ctx, R.color.ambar_vez_texto))
            }
            is TaskAssigneeBadge.Assigned -> {
                cardBinding.tvAssigneeBadge.isVisible = true
                cardBinding.tvAssigneeBadge.text = badge.displayName
                ViewCompat.setBackgroundTintList(
                    cardBinding.tvAssigneeBadge,
                    ColorStateList.valueOf(ContextCompat.getColor(ctx, AVATAR_COLORS[avatarIndexFor(badge.uid)])),
                )
                cardBinding.tvAssigneeBadge.setTextColor(ContextCompat.getColor(ctx, R.color.tinta))
            }
        }
        if (showSuaVez) {
            val amberStart = ColorUtils.setAlphaComponent(
                ContextCompat.getColor(ctx, R.color.ambar_vez),
                if (nightMode) 41 else 28,
            )
            val surface = ContextCompat.getColor(ctx, R.color.superficie)
            cardBinding.flTaskContent.background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(amberStart, surface, surface),
            )
        } else {
            cardBinding.flTaskContent.background = null
        }

        cardBinding.btnTaskCheckbox.isVisible = item.showCheckbox
        cardBinding.viewCheckboxBox.setBackgroundResource(
            if (task.isDone) R.drawable.bg_checkbox_checked else R.drawable.bg_checkbox_unchecked,
        )
        cardBinding.ivCheckboxCheck.isVisible = task.isDone
        cardBinding.ivCheckboxCheck.imageTintList = ColorStateList.valueOf(
            ContextCompat.getColor(ctx, if (nightMode) R.color.parede else R.color.white),
        )

        val effortStyle = ctx.effortVisualStyle(task.effortLevel)
        ViewCompat.setBackgroundTintList(
            cardBinding.flTaskIconCircle,
            ColorStateList.valueOf(effortStyle.bg),
        )
        cardBinding.ivTaskIcon.setImageResource(task.iconHint.iconRes())
        cardBinding.ivTaskIcon.imageTintList = ColorStateList.valueOf(effortStyle.iconTint)
        cardBinding.flTaskIconCircle.alpha = if (task.isDone) 0.55f else 1f

        cardBinding.tvTaskTitle.text = task.titulo
        cardBinding.tvTaskTitle.paintFlags = if (task.isDone) {
            cardBinding.tvTaskTitle.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
        } else {
            cardBinding.tvTaskTitle.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
        }
        cardBinding.tvTaskTitle.setTextColor(
            ContextCompat.getColor(ctx, if (task.isDone) R.color.tinta_apagada else R.color.tinta),
        )
        cardBinding.tvTaskMeta.text = task.metaLabel()

        ViewCompat.setBackgroundTintList(
            cardBinding.tvEffortPill,
            ColorStateList.valueOf(effortStyle.bg),
        )
        cardBinding.tvEffortPill.setTextColor(effortStyle.pillText)
        cardBinding.tvEffortPill.text = formatPoints(task.pontos)
        cardBinding.tvEffortPill.alpha = if (task.isDone) 0.55f else 1f

        if (item.canToggleDone) {
            val onToggle = View.OnClickListener {
                sharedViewModel.stateHolder.toggleTaskDone(task.id)
            }
            cardBinding.btnTaskCheckbox.alpha = 1f
            cardBinding.btnTaskCheckbox.isClickable = true
            cardBinding.btnTaskCheckbox.contentDescription = getString(R.string.cd_toggle_task, task.titulo)
            cardBinding.cardTaskRoot.isClickable = true
            cardBinding.cardTaskRoot.setOnClickListener(onToggle)
            cardBinding.btnTaskCheckbox.setOnClickListener(onToggle)
        } else {
            cardBinding.cardTaskRoot.setOnClickListener(null)
            cardBinding.cardTaskRoot.isClickable = false
            cardBinding.btnTaskCheckbox.setOnClickListener(null)
            cardBinding.btnTaskCheckbox.isClickable = false
            cardBinding.btnTaskCheckbox.alpha = 0.5f
            cardBinding.btnTaskCheckbox.contentDescription = getString(
                if (task.isDone) R.string.cd_task_status_done else R.string.cd_task_status_pending,
                task.titulo,
            )
        }

        cardBinding.btnTaskMore.isVisible = item.hasActions
        cardBinding.btnTaskMore.contentDescription = getString(R.string.cd_task_more_actions, task.titulo)
        cardBinding.btnTaskMore.setOnClickListener { anchor ->
            showTaskActionsMenu(anchor, item)
        }
    }

    private fun renderAdminFilterChips(model: TasksUiModel) {
        binding.hsvAdminTaskFilters.isVisible = model.showAdminFilters
        if (!model.showAdminFilters) {
            if (renderedFilterChips.isNotEmpty()) {
                renderedFilterChips = emptyList()
                binding.chipGroupTaskFilters.removeAllViews()
            }
            return
        }
        if (model.filterChips == renderedFilterChips) return
        renderedFilterChips = model.filterChips

        val ctx = requireContext()
        val checkedStates = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        val bgColors = ColorStateList(
            checkedStates,
            intArrayOf(
                ContextCompat.getColor(ctx, R.color.nevoa),
                ContextCompat.getColor(ctx, R.color.superficie),
            ),
        )
        val strokeColors = ColorStateList(
            checkedStates,
            intArrayOf(
                ContextCompat.getColor(ctx, R.color.verde_casa),
                ContextCompat.getColor(ctx, R.color.linha),
            ),
        )
        val textColors = ColorStateList(
            checkedStates,
            intArrayOf(
                ContextCompat.getColor(ctx, R.color.verde_fundo),
                ContextCompat.getColor(ctx, R.color.tinta_suave),
            ),
        )

        isSyncingFilterChips = true
        binding.chipGroupTaskFilters.removeAllViews()
        model.filterChips.forEach { chipModel ->
            val chip = Chip(ctx).apply {
                id = View.generateViewId()
                text = chipModel.label
                isCheckable = true
                isCheckedIconVisible = false
                isChecked = chipModel.isSelected
                chipBackgroundColor = bgColors
                chipStrokeColor = strokeColors
                chipStrokeWidth = ctx.dp(1).toFloat()
                setTextColor(textColors)
                setOnClickListener {
                    if (!isSyncingFilterChips) {
                        sharedViewModel.stateHolder.setTasksFilter(chipModel.filter)
                    }
                }
            }
            binding.chipGroupTaskFilters.addView(chip)
        }
        isSyncingFilterChips = false
    }

    private fun renderContextualEmptyState(model: TasksUiModel) {
        when (model.activeFilter) {
            TasksFilter.Mine -> {
                binding.tvEmptyTasksTitle.setText(R.string.tasks_empty_title)
                binding.tvEmptyTasksSubtitle.setText(R.string.tasks_empty_subtitle)
                binding.btnEmptyOpenTasks.isVisible = true
            }
            TasksFilter.All -> {
                binding.tvEmptyTasksTitle.setText(R.string.tasks_empty_all_title)
                binding.tvEmptyTasksSubtitle.setText(R.string.tasks_empty_all_subtitle)
                binding.btnEmptyOpenTasks.isVisible = false
            }
            is TasksFilter.Member -> {
                binding.tvEmptyTasksTitle.setText(R.string.tasks_empty_member_title)
                binding.tvEmptyTasksSubtitle.text = getString(
                    R.string.tasks_empty_member_subtitle,
                    model.filteredMemberFirstName.orEmpty(),
                )
                binding.btnEmptyOpenTasks.isVisible = false
            }
        }
    }

    private fun showTaskActionsMenu(anchor: View, item: TaskItemUiModel) {
        val task = item.assignment
        val popup = PopupMenu(requireContext(), anchor)
        if (item.canClaim) {
            popup.menu.add(0, MENU_ACTION_CLAIM, 0, R.string.action_claim_activity)
        }
        if (item.canUnclaim) {
            popup.menu.add(0, MENU_ACTION_UNCLAIM, 1, R.string.action_unclaim_task)
        }
        if (item.canEdit) {
            popup.menu.add(0, MENU_ACTION_EDIT, 2, R.string.action_edit_activity)
        }
        popup.setOnMenuItemClickListener { menuItem ->
            when (menuItem.itemId) {
                MENU_ACTION_CLAIM -> {
                    sharedViewModel.stateHolder.claimOpenTask(task.id)
                    true
                }
                MENU_ACTION_UNCLAIM -> {
                    confirmUnclaimTask(task.id, task.titulo)
                    true
                }
                MENU_ACTION_EDIT -> {
                    openEditAssignmentSheet(task.id)
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    private fun confirmUnclaimTask(assignmentId: String, title: String) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.dialog_unclaim_task_title)
            .setMessage(getString(R.string.dialog_unclaim_task_message, title))
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.action_confirm_unclaim) { _, _ ->
                sharedViewModel.stateHolder.unclaimTask(assignmentId)
            }
            .show()
    }

    private fun openEditAssignmentSheet(assignmentId: String) {
        if (childFragmentManager.findFragmentByTag(ActivityFormBottomSheet.TAG) == null &&
            !childFragmentManager.isStateSaved
        ) {
            ActivityFormBottomSheet.newEditAssignmentInstance(assignmentId)
                .show(childFragmentManager, ActivityFormBottomSheet.TAG)
        }
    }

    private fun renderMemberAvatars(members: List<xavier.pedro.suavez.ui.state.UiMember>) {
        val ctx = requireContext()
        binding.llMemberAvatars.removeAllViews()
        val sizePx = ctx.dp(32)
        val overlapPx = ctx.dp(8)
        val borderPx = ctx.dp(2)
        val borderColor = ContextCompat.getColor(ctx, R.color.superficie)
        val textColor = ContextCompat.getColor(ctx, R.color.verde_fundo)
        val typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

        members.forEachIndexed { index, member ->
            val avatarView = TextView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(sizePx, sizePx).apply {
                    if (index > 0) marginStart = -overlapPx
                }
                gravity = Gravity.CENTER
                text = initialsOf(member.nome)
                textSize = 12f
                this.typeface = typeface
                setTextColor(textColor)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(ContextCompat.getColor(ctx, AVATAR_COLORS[avatarIndexFor(member.uid)]))
                    setStroke(borderPx, borderColor)
                }
            }
            binding.llMemberAvatars.addView(avatarView)
        }
    }

    private fun formatPoints(points: Int): String = if (points == 1) {
        getString(R.string.tasks_effort_pt_singular, points)
    } else {
        getString(R.string.tasks_effort_pts_plural, points)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        renderedFilterChips = emptyList()
        _binding = null
    }

    private companion object {
        const val MENU_ACTION_CLAIM = 1
        const val MENU_ACTION_UNCLAIM = 2
        const val MENU_ACTION_EDIT = 3
    }
}
