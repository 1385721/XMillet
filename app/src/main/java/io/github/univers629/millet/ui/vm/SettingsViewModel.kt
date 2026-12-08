package io.github.univers629.millet.ui.vm

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.univers629.millet.core.PrefsSnapshot
import io.github.univers629.millet.core.SystemBatteryOptimizationHelper
import io.github.univers629.millet.ui.BackupRestoreHelper
import io.github.univers629.millet.ui.data.PolicyRepository
import io.github.univers629.millet.ui.data.RuntimeAndAppsRepository
import io.github.univers629.millet.ui.util.AppUpdateController
import io.github.univers629.millet.ui.util.AppUpdateStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Immutable
data class SettingsUiState(
    val prefs: PrefsSnapshot = PrefsSnapshot(),
    val updateStatus: AppUpdateStatus = AppUpdateStatus.Idle,
    val availableUpdateVersion: String? = null,
)

/**
 * 设置页 ViewModel：直连 [PolicyRepository.prefsFlow] 与 [AppUpdateController.uiState]，
 * 彻底取代局部拷贝状态与 `configVersion++`。
 */
class SettingsViewModel(
    private val policyRepo: PolicyRepository,
    private val runtimeRepo: RuntimeAndAppsRepository,
) : ViewModel() {

    val uiState: StateFlow<SettingsUiState> = combine(
        policyRepo.prefsFlow,
        AppUpdateController.uiState,
    ) { prefs, update ->
        SettingsUiState(
            prefs = prefs,
            updateStatus = update.status,
            availableUpdateVersion = update.availableRelease?.versionName,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = SettingsUiState(prefs = policyRepo.prefsFlow.value),
    )

    fun setBooleanPref(key: String, value: Boolean) {
        policyRepo.setBoolean(key, value)
    }

    fun setDetailedLogging(enabled: Boolean) {
        policyRepo.setDetailedLogging(enabled)
    }

    fun setLogLevel(level: String, syncIsLog: Boolean) {
        policyRepo.setLogLevel(level, syncIsLog)
    }

    suspend fun importBackupJson(context: Context, json: String): Boolean {
        val appContext = context.applicationContext ?: context
        val previousWhite = policyRepo.prefsFlow.value.whiteAppSet
        val synced = withContext(Dispatchers.IO) {
            BackupRestoreHelper.importFromJson(appContext, json)
        }
        policyRepo.refreshAllFromPrefs()
        val currentWhite = policyRepo.prefsFlow.value.whiteAppSet
        viewModelScope.launch {
            reconcilePrimaryWhiteBatteryPolicies(appContext, previousWhite, currentWhite)
            runtimeRepo.refreshBatteryUnrestricted()
            runtimeRepo.refreshRuntimeAndProcesses(visible = false)
        }
        return synced
    }

    suspend fun resetToDefaults(context: Context): Boolean {
        val appContext = context.applicationContext ?: context
        val previousWhite = policyRepo.prefsFlow.value.whiteAppSet
        val synced = withContext(Dispatchers.IO) {
            BackupRestoreHelper.resetToDefaults(appContext)
        }
        policyRepo.refreshAllFromPrefs()
        val currentWhite = policyRepo.prefsFlow.value.whiteAppSet
        viewModelScope.launch {
            reconcilePrimaryWhiteBatteryPolicies(appContext, previousWhite, currentWhite)
            runtimeRepo.refreshBatteryUnrestricted()
            runtimeRepo.refreshRuntimeAndProcesses(visible = false)
        }
        return synced
    }

    private suspend fun reconcilePrimaryWhiteBatteryPolicies(
        context: Context,
        previousWhite: Set<String>,
        currentWhite: Set<String>,
    ) {
        val prevPrimary = previousWhite.filterTo(LinkedHashSet()) { '#' !in it }
        val nextPrimary = currentWhite.filterTo(LinkedHashSet()) { '#' !in it }
        for (pkg in prevPrimary - nextPrimary) {
            try {
                SystemBatteryOptimizationHelper.restoreAppBatteryOptimizationToDefault(context, pkg)
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
            }
        }
        for (pkg in nextPrimary - prevPrimary) {
            try {
                SystemBatteryOptimizationHelper.setAppIgnoringBatteryOptimization(context, pkg)
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
            }
        }
    }
}
