package com.sunflower.utilityproxy.ui.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sunflower.utilityproxy.data.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class InstalledAppInfo(val packageName: String, val label: String)

/**
 * Пункт 4 чек-листа ("Прокси для выбранных приложений"). Список — только
 * launchable-приложения (у которых есть launcher intent), не вообще все
 * установленные пакеты (включая системные сервисы без UI) — это ровно то
 * подмножество, для которого <queries> в манифесте даёт видимость на
 * Android 11+ (см. комментарий там), и ровно то, что имеет смысл выбирать
 * пользователю ("какие приложения используют VPN" — не про фоновые
 * системные процессы).
 */
@HiltViewModel
class AppSelectionViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository,
) : ViewModel() {

    private val _apps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    val apps: StateFlow<List<InstalledAppInfo>> = _apps.asStateFlow()

    private val _isLoading = MutableStateFlow(true)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    val enabled: StateFlow<Boolean> = settingsRepository.perAppProxyEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val selectedPackages: StateFlow<Set<String>> = settingsRepository.perAppProxyPackages
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val pm = context.packageManager
            // getInstalledApplications(0) на Android 11+ без <queries> вернул
            // бы отфильтрованный список — но манифест уже объявляет
            // <queries><intent action=MAIN>>, поэтому launchable-приложения
            // видны. getLaunchIntentForPackage(...) != null — дополнительный
            // фильтр именно на "есть иконка в лаунчере", а не просто
            // "технически виден PackageManager'у".
            val installed = pm.getInstalledApplications(0)
                .filter { pm.getLaunchIntentForPackage(it.packageName) != null }
                .map { InstalledAppInfo(it.packageName, pm.getApplicationLabel(it).toString()) }
                .distinctBy { it.packageName }
                .sortedBy { it.label.lowercase() }
            _apps.value = installed
            _isLoading.value = false
        }
    }

    fun setEnabled(value: Boolean) {
        viewModelScope.launch { settingsRepository.setPerAppProxyEnabled(value) }
    }

    fun toggle(packageName: String) {
        viewModelScope.launch {
            val current = settingsRepository.perAppProxyPackages.first()
            val updated = if (packageName in current) current - packageName else current + packageName
            settingsRepository.setPerAppProxyPackages(updated)
        }
    }
}
