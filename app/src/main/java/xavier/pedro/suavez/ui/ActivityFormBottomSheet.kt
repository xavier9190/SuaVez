package xavier.pedro.suavez.ui

import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.chip.Chip
import com.google.android.material.datepicker.CalendarConstraints
import com.google.android.material.datepicker.DateValidatorPointForward
import com.google.android.material.datepicker.MaterialDatePicker
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat
import kotlinx.coroutines.launch
import xavier.pedro.suavez.R
import xavier.pedro.suavez.data.model.Task
import xavier.pedro.suavez.data.model.TaskWeightLevel
import xavier.pedro.suavez.data.repository.DateCycleUtils
import xavier.pedro.suavez.databinding.BottomSheetActivityFormBinding
import xavier.pedro.suavez.databinding.DialogCustomRecurrenceBinding
import xavier.pedro.suavez.ui.state.SuaVezSharedViewModel
import xavier.pedro.suavez.ui.state.TaskCategory
import xavier.pedro.suavez.ui.state.TaskDeadline
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone

class ActivityFormBottomSheet : BottomSheetDialogFragment() {

    private var _binding: BottomSheetActivityFormBinding? = null
    private val binding get() = _binding!!

    private val sharedViewModel: SuaVezSharedViewModel by activityViewModels {
        SuaVezSharedViewModel.Factory
    }

    private var draft = ActivityFormDraft.forCreate(isAdmin = false)
    private var errors = ActivityFormErrors()
    private var initializedFromState = false
    private var isSyncingTitle = false

    private var deleteConfirmDialog: AlertDialog? = null
    private var confirmDeleteOpen = false
    private var deleteScopeSelection = 0 // 0 = apenas esta, 1 = esta e todas as próximas

    private var customRecurrenceDialog: AlertDialog? = null
    private var customDialogBinding: DialogCustomRecurrenceBinding? = null
    private var customDialogOpen = false
    private var customModalIntervalText = "1"
    private var customModalUnit = Task.INTERVAL_UNIT_WEEKS
    private var customModalDays: Set<Int> = emptySet()
    private var customModalDayOfMonth: Int = 1
    private var customModalRefDate: String = ""

    private val formMode: ActivityFormMode by lazy {
        val raw = arguments?.getString(ARG_MODE)
        ActivityFormMode.entries.firstOrNull { it.name == raw } ?: ActivityFormMode.CREATE
    }

    private val targetId: String? by lazy {
        arguments?.getString(ARG_TARGET_ID)
    }

    override fun onStart() {
        super.onStart()
        val bottomSheetDialog = dialog as? BottomSheetDialog ?: return
        bottomSheetDialog.behavior.apply {
            skipCollapsed = true
            state = BottomSheetBehavior.STATE_EXPANDED
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = BottomSheetActivityFormBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        restoreStateIfPresent(savedInstanceState)
        setupStaticLabels()
        setupListeners()
        reattachPickerListeners()

        if (initializedFromState) {
            isSyncingTitle = true
            binding.etActivityTitle.setText(draft.title)
            isSyncingTitle = false
            render()
            if (customDialogOpen) {
                showCustomRecurrenceDialog(restoreTransient = true)
            }
            if (confirmDeleteOpen) {
                showDeleteConfirmation()
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                sharedViewModel.uiState.collect { state ->
                    when (formMode) {
                        ActivityFormMode.CREATE -> {
                            if (!initializedFromState) {
                                draft = ActivityFormDraft.forCreate(isAdmin = state.isAdmin)
                                initializedFromState = true
                                render()
                            } else if (draft.isAdmin != state.isAdmin) {
                                draft = draft.copy(
                                    isAdmin = state.isAdmin,
                                    recurrence = if (!state.isAdmin) {
                                        ActivityFormRecurrence.UNICA
                                    } else {
                                        draft.recurrence
                                    },
                                )
                                render()
                            }
                        }

                        ActivityFormMode.EDIT_ASSIGNMENT -> {
                            val assignment = state.assignments.firstOrNull { it.id == targetId }
                            if (!state.isAdmin || assignment == null || assignment.justClaimedInSession) {
                                dismissAllowingStateLoss()
                                return@collect
                            }
                            if (!initializedFromState) {
                                draft = ActivityFormDraft.forEditAssignment(assignment, state.isAdmin)
                                initializedFromState = true
                                isSyncingTitle = true
                                binding.etActivityTitle.setText(draft.title)
                                isSyncingTitle = false
                                render()
                            }
                        }

                        ActivityFormMode.EDIT_RECURRING -> {
                            val recurring = state.recurringTasks.firstOrNull { it.id == targetId }
                            if (!state.isAdmin || recurring == null) {
                                dismissAllowingStateLoss()
                                return@collect
                            }
                            if (!initializedFromState) {
                                draft = ActivityFormDraft.forEditRecurring(recurring, state.isAdmin)
                                initializedFromState = true
                                isSyncingTitle = true
                                binding.etActivityTitle.setText(draft.title)
                                isSyncingTitle = false
                                render()
                            }
                        }
                    }
                }
            }
        }
    }

    private fun setupStaticLabels() {
        binding.chipCatLimpeza.text = TaskCategory.LIMPEZA.label
        binding.chipCatCompras.text = TaskCategory.COMPRAS.label
        binding.chipCatContas.text = TaskCategory.CONTAS.label
        binding.chipCatOutras.text = TaskCategory.OUTRAS.label

        binding.chipEffortLight.text = TaskWeightLevel.LIGHT.label
        binding.chipEffortMedium.text = TaskWeightLevel.MEDIUM.label
        binding.chipEffortHeavy.text = TaskWeightLevel.HEAVY.label
    }

    private fun weekdayButtons(rootBinding: BottomSheetActivityFormBinding): List<Pair<Int, TextView>> = listOf(
        Calendar.SUNDAY to rootBinding.btnDaySun,
        Calendar.MONDAY to rootBinding.btnDayMon,
        Calendar.TUESDAY to rootBinding.btnDayTue,
        Calendar.WEDNESDAY to rootBinding.btnDayWed,
        Calendar.THURSDAY to rootBinding.btnDayThu,
        Calendar.FRIDAY to rootBinding.btnDayFri,
        Calendar.SATURDAY to rootBinding.btnDaySat,
    )

    private fun modalWeekdayButtons(modalBinding: DialogCustomRecurrenceBinding): List<Pair<Int, TextView>> = listOf(
        Calendar.SUNDAY to modalBinding.btnModalDaySun,
        Calendar.MONDAY to modalBinding.btnModalDayMon,
        Calendar.TUESDAY to modalBinding.btnModalDayTue,
        Calendar.WEDNESDAY to modalBinding.btnModalDayWed,
        Calendar.THURSDAY to modalBinding.btnModalDayThu,
        Calendar.FRIDAY to modalBinding.btnModalDayFri,
        Calendar.SATURDAY to modalBinding.btnModalDaySat,
    )

    private fun setupListeners() {
        binding.etActivityTitle.doAfterTextChanged { text ->
            if (isSyncingTitle) return@doAfterTextChanged
            draft = draft.copy(title = text?.toString().orEmpty())
            if (errors.titleRequired) {
                errors = errors.copy(titleRequired = false)
                binding.tilActivityTitle.error = null
            }
        }

        binding.etActivityTitle.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                binding.etActivityTitle.clearFocus()
                true
            } else {
                false
            }
        }

        mapOf(
            binding.chipCatLimpeza to TaskCategory.LIMPEZA,
            binding.chipCatCompras to TaskCategory.COMPRAS,
            binding.chipCatContas to TaskCategory.CONTAS,
            binding.chipCatOutras to TaskCategory.OUTRAS,
        ).forEach { (chip, category) ->
            chip.setOnClickListener {
                draft = draft.copy(category = category)
                errors = errors.copy(categoryRequired = false)
                render()
            }
        }

        mapOf(
            binding.chipEffortLight to TaskWeightLevel.LIGHT.points,
            binding.chipEffortMedium to TaskWeightLevel.MEDIUM.points,
            binding.chipEffortHeavy to TaskWeightLevel.HEAVY.points,
        ).forEach { (chip, points) ->
            chip.setOnClickListener {
                draft = draft.copy(effortPoints = points)
                errors = errors.copy(effortRequired = false)
                render()
            }
        }

        binding.chipRecUnica.setOnClickListener {
            draft = draft.withRecurrence(ActivityFormRecurrence.UNICA)
            errors = errors.copy(
                recurrenceRequired = false,
                scheduleDateRequired = false,
                daysOfWeekRequired = false,
                dayOfMonthRequired = false,
            )
            render()
        }

        binding.chipRecRecorrente.setOnClickListener {
            draft = draft.withRecurrence(ActivityFormRecurrence.RECORRENTE)
            errors = errors.copy(
                recurrenceRequired = false,
                scheduleDateRequired = false,
                daysOfWeekRequired = false,
                dayOfMonthRequired = false,
            )
            render()
        }

        binding.chipNoDeadline.setOnClickListener {
            draft = draft.withNoDeadline(!draft.noDeadline)
            errors = errors.copy(scheduleDateRequired = false)
            render()
        }

        binding.rowUniqueDate.setOnClickListener {
            openDatePicker(
                tag = TAG_UNIQUE_DATE_PICKER,
                initialDateKey = draft.scheduledDate,
                restrictFromToday = true,
            )
        }

        binding.rowUniqueTime.setOnClickListener { openTimePicker() }
        binding.btnClearUniqueTime.setOnClickListener {
            draft = draft.withScheduledTime(null)
            render()
        }

        weekdayButtons(binding).forEach { (dayOfWeek, button) ->
            button.setOnClickListener {
                draft = draft.toggleWeekday(dayOfWeek)
                errors = errors.copy(daysOfWeekRequired = false, dayOfMonthRequired = false)
                render()
            }
        }

        binding.rowRecurringTime.setOnClickListener { openTimePicker() }
        binding.btnClearRecurringTime.setOnClickListener {
            draft = draft.withScheduledTime(null)
            render()
        }

        binding.chipCustomRecurrence.setOnClickListener {
            showCustomRecurrenceDialog(restoreTransient = false)
        }

        binding.btnSubmitActivity.setOnClickListener { submitForm() }
        binding.btnDeleteActivity.setOnClickListener { showDeleteConfirmation() }
        binding.btnCancelActivity.setOnClickListener { dismiss() }
    }

    private fun openDatePicker(
        tag: String,
        initialDateKey: String?,
        restrictFromToday: Boolean,
    ) {
        if (childFragmentManager.findFragmentByTag(tag) != null) return
        val todayUtc = todayUtcMillis()
        val initialSelection = parseDateKeyToUtcMillis(initialDateKey) ?: todayUtc

        val builder = MaterialDatePicker.Builder.datePicker()
            .setTitleText(R.string.hint_select_date)
            .setSelection(initialSelection)

        if (restrictFromToday) {
            builder.setCalendarConstraints(
                CalendarConstraints.Builder()
                    .setValidator(DateValidatorPointForward.from(todayUtc))
                    .build(),
            )
        }

        val picker = builder.build()
        attachDatePickerListener(picker, tag)
        picker.show(childFragmentManager, tag)
    }

    private fun openTimePicker() {
        if (childFragmentManager.findFragmentByTag(TAG_TIME_PICKER) != null) return
        val (hour, minute) = parseTimeOrDefault(draft.scheduledTime)
        val picker = MaterialTimePicker.Builder()
            .setTimeFormat(TimeFormat.CLOCK_24H)
            .setInputMode(MaterialTimePicker.INPUT_MODE_CLOCK)
            .setHour(hour)
            .setMinute(minute)
            .setTitleText(R.string.label_activity_recurring_time)
            .build()
        attachTimePickerListener(picker)
        picker.show(childFragmentManager, TAG_TIME_PICKER)
    }

    private fun reattachPickerListeners() {
        (childFragmentManager.findFragmentByTag(TAG_UNIQUE_DATE_PICKER) as? MaterialDatePicker<*>)?.let {
            attachDatePickerListener(it, TAG_UNIQUE_DATE_PICKER)
        }
        (childFragmentManager.findFragmentByTag(TAG_MODAL_MONTH_DATE_PICKER) as? MaterialDatePicker<*>)?.let {
            attachDatePickerListener(it, TAG_MODAL_MONTH_DATE_PICKER)
        }
        (childFragmentManager.findFragmentByTag(TAG_TIME_PICKER) as? MaterialTimePicker)?.let {
            attachTimePickerListener(it)
        }
    }

    private fun attachDatePickerListener(picker: MaterialDatePicker<*>, tag: String) {
        picker.clearOnPositiveButtonClickListeners()
        picker.addOnPositiveButtonClickListener { selection ->
            val millis = (selection as? Long) ?: return@addOnPositiveButtonClickListener
            val dateKey = formatUtcMillisToDateKey(millis)
            if (tag == TAG_UNIQUE_DATE_PICKER) {
                draft = draft.withScheduledDate(dateKey)
                errors = errors.copy(scheduleDateRequired = false)
                render()
            } else if (tag == TAG_MODAL_MONTH_DATE_PICKER) {
                val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US).apply {
                    timeInMillis = millis
                }
                customModalDayOfMonth = cal.get(Calendar.DAY_OF_MONTH).coerceIn(1, 31)
                customModalRefDate = dateKey
                customDialogBinding?.let { modal ->
                    modal.tvModalMonthDayValue.text =
                        getString(R.string.month_day_value, customModalDayOfMonth)
                    modal.tvErrorCustomRecurrence.isVisible = false
                }
            }
        }
    }

    private fun attachTimePickerListener(picker: MaterialTimePicker) {
        picker.clearOnPositiveButtonClickListeners()
        picker.addOnPositiveButtonClickListener {
            val formatted = String.format(Locale.US, "%02d:%02d", picker.hour, picker.minute)
            draft = draft.withScheduledTime(formatted)
            render()
        }
    }

    private fun showCustomRecurrenceDialog(restoreTransient: Boolean) {
        if (!restoreTransient) {
            customModalIntervalText = draft.intervalValue.coerceAtLeast(1).toString()
            customModalUnit = if (draft.isMonthlyRecurrence) {
                Task.INTERVAL_UNIT_MONTHS
            } else {
                Task.INTERVAL_UNIT_WEEKS
            }
            customModalDays = draft.selectedDays
            customModalDayOfMonth = draft.dayOfMonth ?: Calendar.getInstance().get(Calendar.DAY_OF_MONTH)
            customModalRefDate = draft.referenceWeekOrDate
        }

        val modalBinding = DialogCustomRecurrenceBinding.inflate(layoutInflater)
        customDialogBinding = modalBinding
        modalBinding.etRepeatInterval.setText(customModalIntervalText)
        modalBinding.etRepeatInterval.setSelection(customModalIntervalText.length)

        fun renderModal() {
            val isMonths = customModalUnit == Task.INTERVAL_UNIT_MONTHS
            styleChip(modalBinding.chipUnitWeeks, !isMonths, sectionHasError = false)
            styleChip(modalBinding.chipUnitMonths, isMonths, sectionHasError = false)
            modalBinding.layoutCustomWeeks.isVisible = !isMonths
            modalBinding.layoutCustomMonths.isVisible = isMonths

            modalWeekdayButtons(modalBinding).forEach { (dayOfWeek, button) ->
                styleCircleDayButton(
                    button = button,
                    selected = dayOfWeek in customModalDays,
                    hasError = false,
                )
            }
            modalBinding.tvModalMonthDayValue.text =
                getString(R.string.month_day_value, customModalDayOfMonth.coerceIn(1, 31))
        }

        modalBinding.etRepeatInterval.doAfterTextChanged { text ->
            customModalIntervalText = text?.toString().orEmpty()
            modalBinding.tvErrorCustomRecurrence.isVisible = false
        }
        modalBinding.chipUnitWeeks.setOnClickListener {
            customModalUnit = Task.INTERVAL_UNIT_WEEKS
            modalBinding.tvErrorCustomRecurrence.isVisible = false
            renderModal()
        }
        modalBinding.chipUnitMonths.setOnClickListener {
            customModalUnit = Task.INTERVAL_UNIT_MONTHS
            modalBinding.tvErrorCustomRecurrence.isVisible = false
            renderModal()
        }
        modalWeekdayButtons(modalBinding).forEach { (dayOfWeek, button) ->
            button.setOnClickListener {
                customModalDays = if (dayOfWeek in customModalDays) {
                    customModalDays - dayOfWeek
                } else {
                    customModalDays + dayOfWeek
                }
                modalBinding.tvErrorCustomRecurrence.isVisible = false
                renderModal()
            }
        }
        modalBinding.rowModalMonthDay.setOnClickListener {
            val initialKey = customModalRefDate.takeIf { it.matches(DATE_KEY_REGEX) }
                ?: fallbackDateKeyForMonthDay(customModalDayOfMonth)
            openDatePicker(
                tag = TAG_MODAL_MONTH_DATE_PICKER,
                initialDateKey = initialKey,
                restrictFromToday = false,
            )
        }

        renderModal()

        customDialogOpen = true
        customRecurrenceDialog?.setOnDismissListener(null)
        customRecurrenceDialog?.dismiss()
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.dialog_custom_recurrence_title)
            .setView(modalBinding.root)
            .setNegativeButton(R.string.action_cancel) { _, _ ->
                customDialogOpen = false
                customDialogBinding = null
            }
            .setPositiveButton(R.string.action_save, null)
            .setOnDismissListener {
                customDialogOpen = false
                customDialogBinding = null
            }
            .create()
        customRecurrenceDialog = dialog
        dialog.show()

        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
            val interval = customModalIntervalText.trim().toIntOrNull()
            if (interval == null || interval < 1) {
                modalBinding.tvErrorCustomRecurrence.setText(R.string.error_custom_recurrence_interval)
                modalBinding.tvErrorCustomRecurrence.isVisible = true
                return@setOnClickListener
            }
            if (customModalUnit == Task.INTERVAL_UNIT_MONTHS) {
                if (customModalDayOfMonth !in 1..31) {
                    modalBinding.tvErrorCustomRecurrence.setText(R.string.error_custom_recurrence_month_day)
                    modalBinding.tvErrorCustomRecurrence.isVisible = true
                    return@setOnClickListener
                }
                draft = draft.withCustomMonthly(
                    interval = interval,
                    dayOfMonth = customModalDayOfMonth,
                    referenceDateOrWeek = customModalRefDate,
                )
            } else {
                if (customModalDays.isEmpty()) {
                    modalBinding.tvErrorCustomRecurrence.setText(R.string.error_custom_recurrence_days)
                    modalBinding.tvErrorCustomRecurrence.isVisible = true
                    return@setOnClickListener
                }
                draft = draft.withCustomWeekly(interval = interval, days = customModalDays)
            }
            errors = errors.copy(daysOfWeekRequired = false, dayOfMonthRequired = false)
            customDialogOpen = false
            customDialogBinding = null
            dialog.dismiss()
            render()
        }
    }

    private fun submitForm() {
        val currentWeek = sharedViewModel.uiState.value.currentWeekKey
            ?: DateCycleUtils.currentIsoWeekKey()
        when (val result = draft.validate(targetId = targetId, defaultReferenceWeek = currentWeek)) {
            is ActivityFormValidationResult.Invalid -> {
                errors = result.errors
                render()
            }

            ActivityFormValidationResult.Unauthorized -> {
                dismissAllowingStateLoss()
            }

            is ActivityFormValidationResult.Valid -> {
                val stateHolder = sharedViewModel.stateHolder
                when (val submission = result.submission) {
                    is ActivityFormSubmission.CreateWeekly -> {
                        stateHolder.addWeeklyTask(
                            title = submission.title,
                            category = submission.category,
                            points = submission.points,
                            deadline = submission.deadline,
                            dataAgendada = submission.dataAgendada,
                            horario = submission.horario,
                        )
                    }

                    is ActivityFormSubmission.UpdateWeekly -> {
                        stateHolder.updateWeeklyAssignment(
                            assignmentId = submission.assignmentId,
                            title = submission.title,
                            category = submission.category,
                            points = submission.points,
                            deadline = submission.deadline,
                            dataAgendada = submission.dataAgendada,
                            horario = submission.horario,
                        )
                    }

                    is ActivityFormSubmission.SaveRecurring -> {
                        stateHolder.saveRecurringTask(
                            editingId = submission.editingId,
                            title = submission.title,
                            category = submission.category,
                            points = submission.points,
                            frequency = submission.frequency,
                            diasSemana = submission.diasSemana,
                            horario = submission.horario,
                            intervaloValor = submission.intervaloValor,
                            intervaloUnidade = submission.intervaloUnidade,
                            diaDoMes = submission.diaDoMes,
                            semanaReferencia = submission.semanaReferencia,
                        )
                    }
                }
                dismiss()
            }
        }
    }

    private fun showDeleteConfirmation() {
        if (!draft.canDelete || targetId.isNullOrBlank()) return
        val isRecurringTask = draft.mode == ActivityFormMode.EDIT_RECURRING
        val currentState = sharedViewModel.uiState.value
        val assignment = if (!isRecurringTask) {
            currentState.assignments.firstOrNull { it.id == targetId }
        } else {
            null
        }
        val isRecurringInstance = !isRecurringTask && !assignment?.recurringTaskId.isNullOrBlank()
        val displayTitle = if (isRecurringTask) {
            currentState.recurringTasks.firstOrNull { it.id == targetId }?.titulo ?: draft.title
        } else {
            assignment?.titulo ?: draft.title
        }

        confirmDeleteOpen = true
        deleteConfirmDialog?.setOnDismissListener(null)
        deleteConfirmDialog?.dismiss()

        val builder = MaterialAlertDialogBuilder(requireContext())
        if (isRecurringInstance) {
            val options = arrayOf(
                getString(R.string.option_delete_only_this),
                getString(R.string.option_delete_this_and_future),
            )
            builder
                .setTitle(R.string.dialog_delete_recurring_instance_title)
                .setSingleChoiceItems(options, deleteScopeSelection) { _, which ->
                    deleteScopeSelection = which
                }
                .setNegativeButton(R.string.action_cancel) { _, _ ->
                    confirmDeleteOpen = false
                }
                .setPositiveButton(R.string.action_confirm_delete) { _, _ ->
                    confirmDeleteOpen = false
                    val id = targetId ?: return@setPositiveButton
                    if (deleteScopeSelection == 1) {
                        sharedViewModel.stateHolder.deleteRecurringAssignmentAndFuture(id)
                    } else {
                        sharedViewModel.stateHolder.deleteWeeklyAssignment(id)
                    }
                    dismiss()
                }
        } else {
            val titleRes = if (isRecurringTask) {
                R.string.dialog_delete_recurring_title
            } else {
                R.string.dialog_delete_activity_title
            }
            val message = if (isRecurringTask) {
                getString(R.string.dialog_delete_recurring_message, displayTitle)
            } else {
                getString(R.string.dialog_delete_activity_message, displayTitle)
            }
            builder
                .setTitle(titleRes)
                .setMessage(message)
                .setNegativeButton(R.string.action_cancel) { _, _ ->
                    confirmDeleteOpen = false
                }
                .setPositiveButton(R.string.action_confirm_delete) { _, _ ->
                    confirmDeleteOpen = false
                    val id = targetId ?: return@setPositiveButton
                    if (isRecurringTask) {
                        sharedViewModel.stateHolder.deleteRecurringTask(id)
                    } else {
                        sharedViewModel.stateHolder.deleteWeeklyAssignment(id)
                    }
                    dismiss()
                }
        }

        deleteConfirmDialog = builder
            .setOnDismissListener { confirmDeleteOpen = false }
            .show()
    }

    private fun render() {
        if (_binding == null) return
        val ctx = requireContext()

        binding.tvSheetTitle.setText(
            when (draft.mode) {
                ActivityFormMode.EDIT_RECURRING -> R.string.sheet_activity_edit_recurring_title
                ActivityFormMode.EDIT_ASSIGNMENT -> R.string.sheet_activity_edit_title
                ActivityFormMode.CREATE -> R.string.sheet_activity_create_title
            },
        )
        binding.tvModeChip.isVisible = draft.isEditing
        if (draft.isEditing) {
            binding.tvModeChip.setText(
                if (draft.mode == ActivityFormMode.EDIT_RECURRING) {
                    R.string.sheet_activity_badge_recurring
                } else {
                    R.string.sheet_activity_badge_unique
                },
            )
        }

        binding.etActivityTitle.setHint(
            if (draft.showRecurringScheduleSection) {
                R.string.hint_activity_title_recurring
            } else {
                R.string.hint_activity_title_unique
            },
        )

        bindRequiredLabel(binding.tvLabelTitle, R.string.label_activity_title, errors.titleRequired)
        binding.tilActivityTitle.error = if (errors.titleRequired) {
            getString(R.string.error_activity_title)
        } else {
            null
        }

        bindRequiredLabel(binding.tvLabelCategory, R.string.label_activity_category, errors.categoryRequired)
        binding.tvErrorCategory.isVisible = errors.categoryRequired
        styleChip(binding.chipCatLimpeza, draft.category == TaskCategory.LIMPEZA, errors.categoryRequired)
        styleChip(binding.chipCatCompras, draft.category == TaskCategory.COMPRAS, errors.categoryRequired)
        styleChip(binding.chipCatContas, draft.category == TaskCategory.CONTAS, errors.categoryRequired)
        styleChip(binding.chipCatOutras, draft.category == TaskCategory.OUTRAS, errors.categoryRequired)

        bindRequiredLabel(binding.tvLabelEffort, R.string.label_activity_effort, errors.effortRequired)
        binding.tvErrorEffort.isVisible = errors.effortRequired
        styleChip(
            binding.chipEffortLight,
            draft.effortPoints == TaskWeightLevel.LIGHT.points,
            errors.effortRequired,
            ChipTone.DEFAULT,
        )
        styleChip(
            binding.chipEffortMedium,
            draft.effortPoints == TaskWeightLevel.MEDIUM.points,
            errors.effortRequired,
            ChipTone.EFFORT_MEDIA,
        )
        styleChip(
            binding.chipEffortHeavy,
            draft.effortPoints == TaskWeightLevel.HEAVY.points,
            errors.effortRequired,
            ChipTone.EFFORT_PESADA,
        )

        binding.layoutSectionRecurrence.isVisible = draft.showTypeSelector
        if (draft.showTypeSelector) {
            bindRequiredLabel(
                binding.tvLabelRecurrence,
                R.string.label_activity_recurrence,
                errors.recurrenceRequired,
            )
            binding.tvErrorRecurrence.isVisible = errors.recurrenceRequired
            styleChip(
                binding.chipRecUnica,
                draft.effectiveRecurrence == ActivityFormRecurrence.UNICA,
                errors.recurrenceRequired,
            )
            styleChip(
                binding.chipRecRecorrente,
                draft.effectiveRecurrence == ActivityFormRecurrence.RECORRENTE,
                errors.recurrenceRequired,
            )
        }

        binding.layoutSectionUniqueSchedule.isVisible = draft.showUniqueScheduleSection
        if (draft.showUniqueScheduleSection) {
            binding.tvLabelUniqueSchedule.setTextColor(
                ContextCompat.getColor(ctx, if (errors.scheduleDateRequired) R.color.pref_odeio_texto else R.color.tinta),
            )
            styleChip(binding.chipNoDeadline, draft.noDeadline, sectionHasError = false)
            binding.layoutUniquePickers.isVisible = !draft.noDeadline
            binding.tvErrorUniqueDate.isVisible = errors.scheduleDateRequired

            val formattedDate = draft.scheduledDate?.let(::formatDateKeyForDisplay)
                ?: draft.legacyDeadline?.label
            if (formattedDate != null) {
                binding.tvUniqueDateValue.text = formattedDate
                binding.tvUniqueDateValue.setTextColor(ContextCompat.getColor(ctx, R.color.tinta))
            } else {
                binding.tvUniqueDateValue.setText(R.string.hint_select_date)
                binding.tvUniqueDateValue.setTextColor(ContextCompat.getColor(ctx, R.color.tinta_suave))
            }
            binding.rowUniqueDate.strokeColor = ContextCompat.getColor(
                ctx,
                if (errors.scheduleDateRequired) R.color.pref_odeio else R.color.linha,
            )

            renderOptionalTime(binding.tvUniqueTimeValue, binding.btnClearUniqueTime)
        }

        binding.layoutSectionRecurringSchedule.isVisible = draft.showRecurringScheduleSection
        if (draft.showRecurringScheduleSection) {
            val recurringError = errors.daysOfWeekRequired || errors.dayOfMonthRequired
            bindRequiredLabel(
                binding.tvLabelRecurringDays,
                R.string.label_activity_recurring_days,
                recurringError,
            )
            binding.tvErrorRecurringSchedule.isVisible = recurringError
            if (errors.dayOfMonthRequired) {
                binding.tvErrorRecurringSchedule.setText(R.string.error_activity_recurring_month_day)
            } else {
                binding.tvErrorRecurringSchedule.setText(R.string.error_activity_recurring_days)
            }

            weekdayButtons(binding).forEach { (dayOfWeek, button) ->
                val selected = !draft.isMonthlyRecurrence && dayOfWeek in draft.selectedDays
                styleCircleDayButton(
                    button = button,
                    selected = selected,
                    hasError = errors.daysOfWeekRequired,
                )
            }

            renderOptionalTime(binding.tvRecurringTimeValue, binding.btnClearRecurringTime)

            styleChip(
                binding.chipCustomRecurrence,
                selected = draft.isCustomRecurrence,
                sectionHasError = errors.dayOfMonthRequired,
            )

            val summary = draft.recurringSummary()
            binding.tvRecurringSummary.isVisible = summary != null
            if (summary != null) {
                binding.tvRecurringSummary.text = summary
            }
        }

        binding.btnSubmitActivity.setText(
            if (draft.isEditing) R.string.action_save_changes else R.string.action_create_activity,
        )
        binding.btnDeleteActivity.isVisible = draft.canDelete
        binding.btnCancelActivity.isVisible = !draft.canDelete
        if (draft.canDelete) {
            binding.btnDeleteActivity.setText(
                if (draft.mode == ActivityFormMode.EDIT_RECURRING) {
                    R.string.action_delete_recurring_task
                } else {
                    R.string.action_delete_activity
                },
            )
        }
    }

    private fun renderOptionalTime(valueView: TextView, clearButton: View) {
        val ctx = requireContext()
        val hasTime = !draft.scheduledTime.isNullOrBlank()
        clearButton.isVisible = hasTime
        if (hasTime) {
            valueView.text = draft.scheduledTime
            valueView.setTextColor(ContextCompat.getColor(ctx, R.color.tinta))
        } else {
            valueView.setText(R.string.hint_select_time_optional)
            valueView.setTextColor(ContextCompat.getColor(ctx, R.color.tinta_suave))
        }
    }

    private fun styleCircleDayButton(button: TextView, selected: Boolean, hasError: Boolean) {
        val ctx = requireContext()
        val bgColor = ContextCompat.getColor(ctx, if (selected) R.color.verde_casa else R.color.superficie)
        val strokeColor = ContextCompat.getColor(
            ctx,
            when {
                selected -> R.color.verde_casa
                hasError -> R.color.pref_odeio
                else -> R.color.linha
            },
        )
        val textColor = ContextCompat.getColor(ctx, if (selected) R.color.superficie else R.color.tinta_suave)
        val strokePx = (1.5f * resources.displayMetrics.density).toInt().coerceAtLeast(1)

        button.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 999f
            setColor(bgColor)
            setStroke(strokePx, strokeColor)
        }
        button.setTextColor(textColor)
    }

    private fun bindRequiredLabel(view: TextView, labelRes: Int, hasError: Boolean) {
        val ctx = requireContext()
        val label = getString(labelRes)
        val star = " *"
        val span = SpannableStringBuilder(label).apply {
            val start = length
            append(star)
            setSpan(
                ForegroundColorSpan(ContextCompat.getColor(ctx, R.color.pref_odeio)),
                start,
                length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        view.text = span
        view.setTextColor(
            ContextCompat.getColor(ctx, if (hasError) R.color.pref_odeio_texto else R.color.tinta),
        )
    }

    private fun styleChip(
        chip: Chip,
        selected: Boolean,
        sectionHasError: Boolean,
        tone: ChipTone = ChipTone.DEFAULT,
    ) {
        val ctx = requireContext()
        val nightMode = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

        val bgColor: Int
        val strokeColor: Int
        val textColor: Int

        if (selected) {
            when (tone) {
                ChipTone.DEFAULT -> {
                    bgColor = ContextCompat.getColor(ctx, R.color.nevoa)
                    strokeColor = ContextCompat.getColor(ctx, R.color.verde_casa)
                    textColor = ContextCompat.getColor(ctx, R.color.verde_fundo)
                }

                ChipTone.EFFORT_MEDIA -> {
                    bgColor = ContextCompat.getColor(ctx, R.color.ambar_vez_suave)
                    strokeColor = ContextCompat.getColor(ctx, R.color.ambar_traco)
                    textColor = ContextCompat.getColor(ctx, R.color.ambar_vez_texto)
                }

                ChipTone.EFFORT_PESADA -> {
                    bgColor = ColorUtils.setAlphaComponent(
                        ContextCompat.getColor(ctx, R.color.pref_odeio),
                        if (nightMode) 56 else 31,
                    )
                    strokeColor = ContextCompat.getColor(ctx, R.color.pref_odeio)
                    textColor = ContextCompat.getColor(ctx, R.color.pref_odeio_texto)
                }
            }
        } else {
            bgColor = ContextCompat.getColor(ctx, R.color.superficie)
            strokeColor = ContextCompat.getColor(
                ctx,
                if (sectionHasError) R.color.pref_odeio else R.color.linha,
            )
            textColor = ContextCompat.getColor(ctx, R.color.tinta_suave)
        }

        chip.chipBackgroundColor = ColorStateList.valueOf(bgColor)
        chip.chipStrokeColor = ColorStateList.valueOf(strokeColor)
        chip.setTextColor(textColor)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_INITIALIZED, initializedFromState)
        outState.putBoolean(STATE_IS_ADMIN, draft.isAdmin)
        outState.putString(STATE_TITLE, draft.title)
        outState.putString(STATE_CATEGORY, draft.category?.name)
        draft.effortPoints?.let { outState.putInt(STATE_EFFORT, it) }
        outState.putString(STATE_RECURRENCE, draft.recurrence?.name)
        outState.putBoolean(STATE_NO_DEADLINE, draft.noDeadline)
        outState.putString(STATE_SCHEDULED_DATE, draft.scheduledDate)
        outState.putString(STATE_SCHEDULED_TIME, draft.scheduledTime)
        outState.putString(STATE_LEGACY_DEADLINE, draft.legacyDeadline?.name)
        outState.putIntArray(STATE_SELECTED_DAYS, draft.selectedDays.toIntArray())
        outState.putInt(STATE_INTERVAL_VALUE, draft.intervalValue)
        outState.putString(STATE_INTERVAL_UNIT, draft.intervalUnit)
        draft.dayOfMonth?.let { outState.putInt(STATE_DAY_OF_MONTH, it) }
        outState.putString(STATE_REFERENCE_WEEK, draft.referenceWeekOrDate)

        outState.putBoolean(STATE_ERR_TITLE, errors.titleRequired)
        outState.putBoolean(STATE_ERR_CATEGORY, errors.categoryRequired)
        outState.putBoolean(STATE_ERR_EFFORT, errors.effortRequired)
        outState.putBoolean(STATE_ERR_RECURRENCE, errors.recurrenceRequired)
        outState.putBoolean(STATE_ERR_SCHEDULE_DATE, errors.scheduleDateRequired)
        outState.putBoolean(STATE_ERR_DAYS_OF_WEEK, errors.daysOfWeekRequired)
        outState.putBoolean(STATE_ERR_DAY_OF_MONTH, errors.dayOfMonthRequired)

        outState.putBoolean(STATE_CONFIRM_DELETE, confirmDeleteOpen)
        outState.putInt(STATE_DELETE_SCOPE, deleteScopeSelection)

        outState.putBoolean(STATE_CUSTOM_DIALOG_OPEN, customDialogOpen)
        outState.putString(STATE_CUSTOM_INTERVAL, customModalIntervalText)
        outState.putString(STATE_CUSTOM_UNIT, customModalUnit)
        outState.putIntArray(STATE_CUSTOM_DAYS, customModalDays.toIntArray())
        outState.putInt(STATE_CUSTOM_DAY_OF_MONTH, customModalDayOfMonth)
        outState.putString(STATE_CUSTOM_REF_DATE, customModalRefDate)
    }

    private fun restoreStateIfPresent(savedInstanceState: Bundle?) {
        if (savedInstanceState == null) return
        initializedFromState = savedInstanceState.getBoolean(STATE_INITIALIZED, false)
        if (!initializedFromState) return

        val restoredCategory = savedInstanceState.getString(STATE_CATEGORY)
            ?.let { name -> TaskCategory.entries.firstOrNull { it.name == name } }
        val restoredEffort = if (savedInstanceState.containsKey(STATE_EFFORT)) {
            savedInstanceState.getInt(STATE_EFFORT)
        } else {
            null
        }
        val restoredRecurrence = savedInstanceState.getString(STATE_RECURRENCE)
            ?.let { name -> ActivityFormRecurrence.entries.firstOrNull { it.name == name } }
        val restoredLegacyDeadline = savedInstanceState.getString(STATE_LEGACY_DEADLINE)
            ?.let { name -> TaskDeadline.entries.firstOrNull { it.name == name } }
        val restoredDayOfMonth = if (savedInstanceState.containsKey(STATE_DAY_OF_MONTH)) {
            savedInstanceState.getInt(STATE_DAY_OF_MONTH)
        } else {
            null
        }

        draft = ActivityFormDraft(
            mode = formMode,
            isAdmin = savedInstanceState.getBoolean(STATE_IS_ADMIN, false),
            title = savedInstanceState.getString(STATE_TITLE, ""),
            category = restoredCategory,
            effortPoints = restoredEffort,
            recurrence = restoredRecurrence,
            noDeadline = savedInstanceState.getBoolean(STATE_NO_DEADLINE, false),
            scheduledDate = savedInstanceState.getString(STATE_SCHEDULED_DATE),
            scheduledTime = savedInstanceState.getString(STATE_SCHEDULED_TIME),
            legacyDeadline = restoredLegacyDeadline,
            selectedDays = savedInstanceState.getIntArray(STATE_SELECTED_DAYS)?.toSet().orEmpty(),
            intervalValue = savedInstanceState.getInt(STATE_INTERVAL_VALUE, 1).coerceAtLeast(1),
            intervalUnit = savedInstanceState.getString(STATE_INTERVAL_UNIT, Task.INTERVAL_UNIT_WEEKS),
            dayOfMonth = restoredDayOfMonth,
            referenceWeekOrDate = savedInstanceState.getString(STATE_REFERENCE_WEEK, ""),
        )

        errors = ActivityFormErrors(
            titleRequired = savedInstanceState.getBoolean(STATE_ERR_TITLE, false),
            categoryRequired = savedInstanceState.getBoolean(STATE_ERR_CATEGORY, false),
            effortRequired = savedInstanceState.getBoolean(STATE_ERR_EFFORT, false),
            recurrenceRequired = savedInstanceState.getBoolean(STATE_ERR_RECURRENCE, false),
            scheduleDateRequired = savedInstanceState.getBoolean(STATE_ERR_SCHEDULE_DATE, false),
            daysOfWeekRequired = savedInstanceState.getBoolean(STATE_ERR_DAYS_OF_WEEK, false),
            dayOfMonthRequired = savedInstanceState.getBoolean(STATE_ERR_DAY_OF_MONTH, false),
        )
        confirmDeleteOpen = savedInstanceState.getBoolean(STATE_CONFIRM_DELETE, false)
        deleteScopeSelection = savedInstanceState.getInt(STATE_DELETE_SCOPE, 0)

        customDialogOpen = savedInstanceState.getBoolean(STATE_CUSTOM_DIALOG_OPEN, false)
        customModalIntervalText = savedInstanceState.getString(STATE_CUSTOM_INTERVAL, "1")
        customModalUnit = savedInstanceState.getString(STATE_CUSTOM_UNIT, Task.INTERVAL_UNIT_WEEKS)
        customModalDays = savedInstanceState.getIntArray(STATE_CUSTOM_DAYS)?.toSet().orEmpty()
        customModalDayOfMonth = savedInstanceState.getInt(STATE_CUSTOM_DAY_OF_MONTH, 1)
        customModalRefDate = savedInstanceState.getString(STATE_CUSTOM_REF_DATE, "")
    }

    override fun onDestroyView() {
        deleteConfirmDialog?.setOnDismissListener(null)
        deleteConfirmDialog?.dismiss()
        deleteConfirmDialog = null

        customRecurrenceDialog?.setOnDismissListener(null)
        customRecurrenceDialog?.dismiss()
        customRecurrenceDialog = null
        customDialogBinding = null

        super.onDestroyView()
        _binding = null
    }

    private enum class ChipTone {
        DEFAULT,
        EFFORT_MEDIA,
        EFFORT_PESADA,
    }

    companion object {
        const val TAG = "ActivityFormBottomSheet"

        private const val TAG_UNIQUE_DATE_PICKER = "tag_unique_date_picker"
        private const val TAG_MODAL_MONTH_DATE_PICKER = "tag_modal_month_date_picker"
        private const val TAG_TIME_PICKER = "tag_time_picker"
        private val DATE_KEY_REGEX = Regex("^(\\d{4})-(\\d{2})-(\\d{2})$")

        private const val ARG_MODE = "arg_mode"
        private const val ARG_TARGET_ID = "arg_target_id"

        private const val STATE_INITIALIZED = "state_initialized"
        private const val STATE_IS_ADMIN = "state_is_admin"
        private const val STATE_TITLE = "state_title"
        private const val STATE_CATEGORY = "state_category"
        private const val STATE_EFFORT = "state_effort"
        private const val STATE_RECURRENCE = "state_recurrence"
        private const val STATE_NO_DEADLINE = "state_no_deadline"
        private const val STATE_SCHEDULED_DATE = "state_scheduled_date"
        private const val STATE_SCHEDULED_TIME = "state_scheduled_time"
        private const val STATE_LEGACY_DEADLINE = "state_legacy_deadline"
        private const val STATE_SELECTED_DAYS = "state_selected_days"
        private const val STATE_INTERVAL_VALUE = "state_interval_value"
        private const val STATE_INTERVAL_UNIT = "state_interval_unit"
        private const val STATE_DAY_OF_MONTH = "state_day_of_month"
        private const val STATE_REFERENCE_WEEK = "state_reference_week"
        private const val STATE_ERR_TITLE = "state_err_title"
        private const val STATE_ERR_CATEGORY = "state_err_category"
        private const val STATE_ERR_EFFORT = "state_err_effort"
        private const val STATE_ERR_RECURRENCE = "state_err_recurrence"
        private const val STATE_ERR_SCHEDULE_DATE = "state_err_schedule_date"
        private const val STATE_ERR_DAYS_OF_WEEK = "state_err_days_of_week"
        private const val STATE_ERR_DAY_OF_MONTH = "state_err_day_of_month"
        private const val STATE_CONFIRM_DELETE = "state_confirm_delete"
        private const val STATE_DELETE_SCOPE = "state_delete_scope"
        private const val STATE_CUSTOM_DIALOG_OPEN = "state_custom_dialog_open"
        private const val STATE_CUSTOM_INTERVAL = "state_custom_interval"
        private const val STATE_CUSTOM_UNIT = "state_custom_unit"
        private const val STATE_CUSTOM_DAYS = "state_custom_days"
        private const val STATE_CUSTOM_DAY_OF_MONTH = "state_custom_day_of_month"
        private const val STATE_CUSTOM_REF_DATE = "state_custom_ref_date"

        private fun todayUtcMillis(): Long {
            val local = Calendar.getInstance()
            return GregorianCalendar(TimeZone.getTimeZone("UTC"), Locale.US).apply {
                clear()
                set(local.get(Calendar.YEAR), local.get(Calendar.MONTH), local.get(Calendar.DAY_OF_MONTH), 0, 0, 0)
            }.timeInMillis
        }

        private fun parseDateKeyToUtcMillis(dateKey: String?): Long? {
            val match = dateKey?.trim()?.let { DATE_KEY_REGEX.matchEntire(it) } ?: return null
            val year = match.groupValues[1].toIntOrNull() ?: return null
            val month = match.groupValues[2].toIntOrNull() ?: return null
            val day = match.groupValues[3].toIntOrNull() ?: return null
            return GregorianCalendar(TimeZone.getTimeZone("UTC"), Locale.US).apply {
                isLenient = false
                clear()
                set(year, month - 1, day, 0, 0, 0)
                runCatching { timeInMillis }.getOrElse { return null }
            }.timeInMillis
        }

        private fun formatUtcMillisToDateKey(utcMillis: Long): String {
            val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US).apply {
                timeInMillis = utcMillis
            }
            return String.format(
                Locale.US,
                "%04d-%02d-%02d",
                cal.get(Calendar.YEAR),
                cal.get(Calendar.MONTH) + 1,
                cal.get(Calendar.DAY_OF_MONTH),
            )
        }

        private fun fallbackDateKeyForMonthDay(dayOfMonth: Int): String {
            val cal = Calendar.getInstance()
            val clampedDay = dayOfMonth.coerceIn(1, cal.getActualMaximum(Calendar.DAY_OF_MONTH))
            return String.format(
                Locale.US,
                "%04d-%02d-%02d",
                cal.get(Calendar.YEAR),
                cal.get(Calendar.MONTH) + 1,
                clampedDay,
            )
        }

        private fun formatDateKeyForDisplay(dateKey: String): String {
            val millis = parseDateKeyToUtcMillis(dateKey) ?: return dateKey
            val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US).apply {
                timeInMillis = millis
            }
            val weekday = ActivityFormDraft.WEEKDAY_SHORT_LABELS[cal.get(Calendar.DAY_OF_WEEK)].orEmpty()
            return String.format(
                Locale.US,
                "%s, %02d/%02d/%04d",
                weekday,
                cal.get(Calendar.DAY_OF_MONTH),
                cal.get(Calendar.MONTH) + 1,
                cal.get(Calendar.YEAR),
            )
        }

        private fun parseTimeOrDefault(time: String?): Pair<Int, Int> {
            val parts = time?.trim()?.split(":")
            val hour = parts?.getOrNull(0)?.toIntOrNull()?.takeIf { it in 0..23 } ?: 9
            val minute = parts?.getOrNull(1)?.toIntOrNull()?.takeIf { it in 0..59 } ?: 0
            return hour to minute
        }

        fun newCreateInstance(): ActivityFormBottomSheet = ActivityFormBottomSheet().apply {
            arguments = Bundle().apply {
                putString(ARG_MODE, ActivityFormMode.CREATE.name)
            }
        }

        fun newEditAssignmentInstance(assignmentId: String): ActivityFormBottomSheet =
            ActivityFormBottomSheet().apply {
                arguments = Bundle().apply {
                    putString(ARG_MODE, ActivityFormMode.EDIT_ASSIGNMENT.name)
                    putString(ARG_TARGET_ID, assignmentId)
                }
            }

        fun newEditRecurringTaskInstance(taskId: String): ActivityFormBottomSheet =
            ActivityFormBottomSheet().apply {
                arguments = Bundle().apply {
                    putString(ARG_MODE, ActivityFormMode.EDIT_RECURRING.name)
                    putString(ARG_TARGET_ID, taskId)
                }
            }
    }
}
