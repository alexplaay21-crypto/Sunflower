package com.sunflower.utilityproxy.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sunflower.utilityproxy.data.SettingsRepository
import com.sunflower.utilityproxy.tunnel.RoutingRule
import com.sunflower.utilityproxy.tunnel.XrayConfigBuilder
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class RoutingUiState(
    val rules: List<RoutingRule> = emptyList(),
    val domainStrategy: String = XrayConfigBuilder.DEFAULT_DOMAIN_STRATEGY,
)

/** Пункт 3 чек-листа ("Маршрутизация"). */
@HiltViewModel
class RoutingRulesViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
) : ViewModel() {

    val uiState: StateFlow<RoutingUiState> = combine(
        settingsRepository.routingRules,
        settingsRepository.domainStrategy,
    ) { rules, domainStrategy -> RoutingUiState(rules, domainStrategy) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RoutingUiState())

    fun addRule(rule: RoutingRule) {
        viewModelScope.launch { settingsRepository.setRoutingRules(uiState.value.rules + rule) }
    }

    fun removeRule(index: Int) {
        viewModelScope.launch {
            val updated = uiState.value.rules.toMutableList().also { it.removeAt(index) }
            settingsRepository.setRoutingRules(updated)
        }
    }

    /**
     * Порядок значим для Xray (первое совпадение побеждает, см.
     * doc-комментарий XrayConfigBuilder.buildRouting) — move вместо
     * drag-n-drop reorder (которого в этом проходе нет) даёт пользователю
     * хоть какой-то способ изменить порядок без пересоздания правил.
     */
    fun moveRule(index: Int, delta: Int) {
        val target = index + delta
        val rules = uiState.value.rules
        if (target !in rules.indices || index !in rules.indices) return
        viewModelScope.launch {
            val updated = rules.toMutableList()
            val item = updated.removeAt(index)
            updated.add(target, item)
            settingsRepository.setRoutingRules(updated)
        }
    }

    fun setDomainStrategy(value: String) {
        viewModelScope.launch { settingsRepository.setDomainStrategy(value) }
    }
}
