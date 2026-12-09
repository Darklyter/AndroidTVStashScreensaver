package com.stash.screensaver

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The configuration form, reachable both from the launcher activity and from the system's
 * Screen saver settings (declared as the dream's settingsActivity). Everything is one scrolling
 * column so a D-pad can walk it top to bottom without hidden panes.
 */
class SettingsActivity : AppCompatActivity() {

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val client = StashClient()

    private lateinit var config: AppConfig

    private lateinit var address: EditText
    private lateinit var port: EditText
    private lateinit var apiKey: EditText
    private lateinit var testResult: TextView

    private lateinit var retrieveCount: EditText
    private lateinit var portraitPercent: EditText
    private lateinit var displayCount: EditText
    private lateinit var targetCoverage: EditText
    private lateinit var scaleVariance: EditText
    private lateinit var refreshDelay: EditText
    private lateinit var delayVariance: EditText
    private lateinit var customBgColor: EditText

    private lateinit var includedTags: EditText
    private lateinit var excludedTags: EditText
    private lateinit var includedStudios: EditText

    private lateinit var autoFill: CheckBox
    private lateinit var kenBurns: CheckBox
    private lateinit var includeChildStudios: CheckBox
    private lateinit var useGalleryMetadata: CheckBox

    private lateinit var orientationGroup: RadioGroup
    private lateinit var resolutionGroup: RadioGroup
    private lateinit var bgColorGroup: RadioGroup
    private lateinit var genderGroup: RadioGroup

    private lateinit var criteriaContainer: LinearLayout
    private lateinit var noCriteriaLabel: TextView

    private lateinit var claimScreensaver: CheckBox
    private lateinit var activationStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        config = AppConfig.load(this)
        bindViews()
        populate()
        wireUp()
    }

    private fun bindViews() {
        address = findViewById(R.id.et_stash_address)
        port = findViewById(R.id.et_stash_port)
        apiKey = findViewById(R.id.et_api_key)
        testResult = findViewById(R.id.tv_test_result)

        retrieveCount = findViewById(R.id.et_retrieve_count)
        portraitPercent = findViewById(R.id.et_portrait_percent)
        displayCount = findViewById(R.id.et_display_count)
        targetCoverage = findViewById(R.id.et_target_coverage)
        scaleVariance = findViewById(R.id.et_scale_variance)
        refreshDelay = findViewById(R.id.et_refresh_delay)
        delayVariance = findViewById(R.id.et_delay_variance)
        customBgColor = findViewById(R.id.et_custom_bg_color)

        includedTags = findViewById(R.id.et_included_tags)
        excludedTags = findViewById(R.id.et_excluded_tags)
        includedStudios = findViewById(R.id.et_included_studios)

        autoFill = findViewById(R.id.cb_auto_fill)
        kenBurns = findViewById(R.id.cb_ken_burns)
        includeChildStudios = findViewById(R.id.cb_include_child_studios)
        useGalleryMetadata = findViewById(R.id.cb_use_gallery_metadata)

        orientationGroup = findViewById(R.id.rg_orientation)
        resolutionGroup = findViewById(R.id.rg_resolution)
        bgColorGroup = findViewById(R.id.rg_bg_color)
        genderGroup = findViewById(R.id.rg_gender)

        criteriaContainer = findViewById(R.id.ll_weighted_criteria)
        noCriteriaLabel = findViewById(R.id.tv_no_criteria)

        claimScreensaver = findViewById(R.id.cb_claim_screensaver)
        activationStatus = findViewById(R.id.tv_activation_status)
    }

    // The numeric fields are read back with toIntOrNull(), which only accepts ASCII digits, so
    // they must be written as ASCII too — locale-formatted numerals would not survive the round
    // trip. That is exactly what SetTextI18n warns about, and exactly what is wanted here.
    @SuppressLint("SetTextI18n")
    private fun populate() {
        address.setText(config.stashAddress)
        port.setText(config.stashPort)
        apiKey.setText(config.apiKey)

        retrieveCount.setText(config.retrieveCount.toString())
        portraitPercent.setText(config.portraitPercent.toString())
        displayCount.setText(config.displayCount.toString())
        targetCoverage.setText(config.targetCoveragePercent.toString())
        scaleVariance.setText(config.scaleVariancePercent.toString())
        refreshDelay.setText(config.refreshDelaySeconds.toString())
        delayVariance.setText(config.delayVariancePercent.toString())
        customBgColor.setText(config.bgCustomHex)

        includedTags.setText(config.includedTags)
        excludedTags.setText(config.excludedTags)
        includedStudios.setText(config.includedStudios)

        autoFill.isChecked = config.autoFill
        claimScreensaver.isChecked = config.claimScreensaver
        kenBurns.isChecked = config.kenBurnsEnabled
        includeChildStudios.isChecked = config.includeChildStudios
        useGalleryMetadata.isChecked = config.useGalleryMetadata

        findViewById<RadioButton>(
            when (config.imageOrientation) {
                "landscape" -> R.id.rb_landscape
                "both" -> R.id.rb_both
                else -> R.id.rb_portrait
            }
        ).isChecked = true

        findViewById<RadioButton>(
            when (config.resMode) {
                "high" -> R.id.rb_res_high
                "1080p" -> R.id.rb_res_1080p
                "4k" -> R.id.rb_res_4k
                else -> R.id.rb_res_auto
            }
        ).isChecked = true

        findViewById<RadioButton>(
            when (config.bgColorType) {
                "grey" -> R.id.rb_grey
                "white" -> R.id.rb_white
                "other" -> R.id.rb_other
                else -> R.id.rb_black
            }
        ).isChecked = true

        findViewById<RadioButton>(
            if (config.splashGender == "male") R.id.rb_male else R.id.rb_female
        ).isChecked = true

        config.weightedCriteria.forEach { addCriterionRow(it) }

        refreshActivationStatus()
        applyDependentFieldStates()
    }

    private fun wireUp() {
        bgColorGroup.setOnCheckedChangeListener { _, checkedId ->
            customBgColor.visibility = if (checkedId == R.id.rb_other) View.VISIBLE else View.GONE
        }
        orientationGroup.setOnCheckedChangeListener { _, _ -> applyDependentFieldStates() }
        autoFill.setOnCheckedChangeListener { _, _ -> applyDependentFieldStates() }

        findViewById<Button>(R.id.btn_set_screensaver).setOnClickListener {
            val message = when (ScreensaverInstaller.apply(this)) {
                ScreensaverInstaller.Result.APPLIED -> R.string.screensaver_applied
                ScreensaverInstaller.Result.ALREADY_ACTIVE -> R.string.screensaver_already
                ScreensaverInstaller.Result.NO_PERMISSION -> R.string.screensaver_needs_grant
                ScreensaverInstaller.Result.FAILED -> R.string.screensaver_failed
            }
            // The grant message carries the adb command, which is far too long for a toast.
            if (message != R.string.screensaver_needs_grant) {
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
            }
            refreshActivationStatus()
        }

        findViewById<Button>(R.id.btn_add_criterion).setOnClickListener {
            addCriterionRow(WeightedCriterion())
        }

        findViewById<Button>(R.id.btn_test_connection).setOnClickListener {
            testResult.setText(R.string.status_testing)
            val snapshot = collect()
            scope.launch {
                testResult.text = client.testConnection(snapshot)
            }
        }

        findViewById<Button>(R.id.btn_save).setOnClickListener {
            collect().save(this)
            Toast.makeText(this, R.string.settings_saved, Toast.LENGTH_SHORT).show()
            finish()
        }

        findViewById<Button>(R.id.btn_cancel).setOnClickListener { finish() }
    }

    /**
     * Reports whether this app is the selected system screensaver, and when it is not, why —
     * either the setting simply points elsewhere, or the privileged permission needed to change
     * it has not been granted, in which case the exact adb command is shown.
     */
    private fun refreshActivationStatus() {
        activationStatus.text = when {
            ScreensaverInstaller.isActive(this) -> getString(R.string.screensaver_active)
            !ScreensaverInstaller.hasPermission(this) ->
                getString(R.string.screensaver_needs_grant, ScreensaverInstaller.adbCommand(this))
            else -> getString(
                R.string.screensaver_inactive,
                ScreensaverInstaller.activeComponent(this) ?: getString(R.string.screensaver_none)
            )
        }
    }

    /**
     * Greys out the fields that the current mode ignores, so it is obvious that (say) the
     * portrait share does nothing while a single orientation is selected.
     */
    private fun applyDependentFieldStates() {
        val bothOrientations = orientationGroup.checkedRadioButtonId == R.id.rb_both
        setEnabled(portraitPercent, bothOrientations)

        val fixedCount = !autoFill.isChecked
        setEnabled(displayCount, fixedCount)

        customBgColor.visibility =
            if (bgColorGroup.checkedRadioButtonId == R.id.rb_other) View.VISIBLE else View.GONE
    }

    private fun setEnabled(field: EditText, enabled: Boolean) {
        field.isEnabled = enabled
        field.alpha = if (enabled) 1f else 0.4f
    }

    // ---------------------------------------------------------------- weighted pool rows

    private fun addCriterionRow(criterion: WeightedCriterion) {
        val row = LayoutInflater.from(this)
            .inflate(R.layout.item_weighted_criterion, criteriaContainer, false)

        val typeSpinner = row.findViewById<Spinner>(R.id.sp_criterion_type)
        val adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            listOf(
                getString(R.string.criterion_type_tag),
                getString(R.string.criterion_type_performer),
                getString(R.string.criterion_type_studio)
            )
        )
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        typeSpinner.adapter = adapter
        typeSpinner.setSelection(
            when (criterion.type) {
                CriterionType.PERFORMER -> 1
                CriterionType.STUDIO -> 2
                CriterionType.TAG -> 0
            }
        )

        row.findViewById<EditText>(R.id.et_criterion_id)
            .setText(if (criterion.id > 0) criterion.id.toString() else "")
        row.findViewById<EditText>(R.id.et_criterion_weight)
            .setText(if (criterion.weightPercent > 0) criterion.weightPercent.toInt().toString() else "")

        row.findViewById<Button>(R.id.btn_remove_criterion).setOnClickListener {
            criteriaContainer.removeView(row)
            updateNoCriteriaLabel()
        }

        criteriaContainer.addView(row)
        updateNoCriteriaLabel()
    }

    private fun updateNoCriteriaLabel() {
        noCriteriaLabel.visibility =
            if (criteriaContainer.childCount == 0) View.VISIBLE else View.GONE
    }

    /** Reads every row back, dropping incomplete ones (a blank ID or a zero weight does nothing). */
    private fun readCriteria(): MutableList<WeightedCriterion> {
        val result = mutableListOf<WeightedCriterion>()
        for (i in 0 until criteriaContainer.childCount) {
            val row = criteriaContainer.getChildAt(i)
            val id = row.findViewById<EditText>(R.id.et_criterion_id).text.toString().trim().toIntOrNull() ?: 0
            val weight = row.findViewById<EditText>(R.id.et_criterion_weight).text.toString().trim().toDoubleOrNull() ?: 0.0
            if (id <= 0 || weight <= 0.0) continue
            val type = when (row.findViewById<Spinner>(R.id.sp_criterion_type).selectedItemPosition) {
                1 -> CriterionType.PERFORMER
                2 -> CriterionType.STUDIO
                else -> CriterionType.TAG
            }
            result.add(WeightedCriterion(type, id, weight))
        }
        return result
    }

    // ---------------------------------------------------------------- form -> config

    private fun collect(): AppConfig {
        val defaults = AppConfig()
        return AppConfig(
            stashAddress = address.text.toString().trim(),
            stashPort = port.text.toString().trim(),
            apiKey = apiKey.text.toString().trim(),

            retrieveCount = intOr(retrieveCount, defaults.retrieveCount).coerceIn(1, 5000),
            imageOrientation = when (orientationGroup.checkedRadioButtonId) {
                R.id.rb_landscape -> "landscape"
                R.id.rb_both -> "both"
                else -> "portrait"
            },
            portraitPercent = intOr(portraitPercent, defaults.portraitPercent).coerceIn(0, 100),
            includedTags = includedTags.text.toString().trim(),
            excludedTags = excludedTags.text.toString().trim(),
            includedStudios = includedStudios.text.toString().trim(),
            includeChildStudios = includeChildStudios.isChecked,
            useGalleryMetadata = useGalleryMetadata.isChecked,
            weightedCriteria = readCriteria(),

            autoFill = autoFill.isChecked,
            displayCount = intOr(displayCount, defaults.displayCount).coerceIn(1, 24),
            targetCoveragePercent = intOr(targetCoverage, defaults.targetCoveragePercent).coerceIn(10, 95),
            scaleVariancePercent = intOr(scaleVariance, defaults.scaleVariancePercent).coerceIn(0, 90),

            refreshDelaySeconds = intOr(refreshDelay, defaults.refreshDelaySeconds).coerceIn(2, 3600),
            delayVariancePercent = intOr(delayVariance, defaults.delayVariancePercent).coerceIn(0, 100),
            kenBurnsEnabled = kenBurns.isChecked,

            bgColorType = when (bgColorGroup.checkedRadioButtonId) {
                R.id.rb_grey -> "grey"
                R.id.rb_white -> "white"
                R.id.rb_other -> "other"
                else -> "black"
            },
            bgCustomHex = customBgColor.text.toString().trim().ifEmpty { defaults.bgCustomHex },
            splashGender = if (genderGroup.checkedRadioButtonId == R.id.rb_male) "male" else "female",
            claimScreensaver = claimScreensaver.isChecked,
            resMode = when (resolutionGroup.checkedRadioButtonId) {
                R.id.rb_res_high -> "high"
                R.id.rb_res_1080p -> "1080p"
                R.id.rb_res_4k -> "4k"
                else -> "auto"
            }
        )
    }

    private fun intOr(field: EditText, fallback: Int): Int =
        field.text.toString().trim().toIntOrNull() ?: fallback

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
