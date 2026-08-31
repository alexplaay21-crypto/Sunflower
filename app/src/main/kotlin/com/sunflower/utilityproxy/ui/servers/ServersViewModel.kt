package com.sunflower.utilityproxy.ui.servers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sunflower.utilityproxy.data.SettingsRepository
import com.sunflower.utilityproxy.data.local.ServerDao
import com.sunflower.utilityproxy.data.local.ServerEntity
import com.sunflower.utilityproxy.tunnel.RoutingRule
import com.sunflower.utilityproxy.tunnel.TunnelManager
import com.sunflower.utilityproxy.tunnel.TunnelState
import com.sunflower.utilityproxy.tunnel.XrayConfigBuilder
import com.sunflower.utilityproxy.tunnel.XrayPingService
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class ServersViewModel @Inject constructor(
    private val serverDao: ServerDao,
    private val tunnelManager: TunnelManager,
    private val pingService: XrayPingService,
    private val settingsRepository: SettingsRepository,
) : ViewModel() {

    val servers: StateFlow<List<ServerEntity>> = serverDao.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val tunnelState: StateFlow<TunnelState> = tunnelManager.state

    // Пункты 5/13: id серверов, для которых сейчас идёт пинг (одиночный
    // или в рамках "Теста всех") — UI показывает спиннер вместо значения
    // lastPingMs именно по этому множеству, не по глобальному "идёт что-то".
    private val _pingingServerIds = MutableStateFlow<Set<Long>>(emptySet())
    val pingingServerIds: StateFlow<Set<Long>> = _pingingServerIds.asStateFlow()

    private val _isBulkPingRunning = MutableStateFlow(false)
    val isBulkPingRunning: StateFlow<Boolean> = _isBulkPingRunning.asStateFlow()

    // Пункт 6 чек-листа ("Inbounds") + пункт 3 ("Маршрутизация"): снимок
    // актуальных настроек, синхронно доступный через .value —
    // buildConfigFor() ниже НЕ suspend (вызывается напрямую из onClick в
    // ServersScreen), поэтому не может позвать settingsRepository.first()
    // сама; вместо этого читает последний известный снимок из StateFlow,
    // как уже делает tunnelManager.canRunBulkPingTest() для своего состояния.
    private data class BuildOptions(
        val localProxyPort: Int?,
        val routingRules: List<RoutingRule>,
        val domainStrategy: String,
    )

    private val buildOptions: StateFlow<BuildOptions> = combine(
        settingsRepository.localProxyEnabled,
        settingsRepository.localProxyPort,
        settingsRepository.routingRules,
        settingsRepository.domainStrategy,
    ) { localProxyEnabled, localProxyPort, routingRules, domainStrategy ->
        BuildOptions(if (localProxyEnabled) localProxyPort else null, routingRules, domainStrategy)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BuildOptions(null, emptyList(), XrayConfigBuilder.DEFAULT_DOMAIN_STRATEGY))

    /** Может бросить IllegalArgumentException для неизвестного протокола — вызывающая сторона обязана поймать. */
    fun buildConfigFor(server: ServerEntity): String {
        val options = buildOptions.value
        return XrayConfigBuilder.build(server, options.localProxyPort, options.routingRules, options.domainStrategy)
    }

    fun toggleFavorite(server: ServerEntity) {
        viewModelScope.launch { serverDao.setFavorite(server.id, !server.isFavorite) }
    }

    /**
     * Пункт 5 ("Ping"). Отдельно от canRunBulkPingTest() — единичный пинг
     * НЕ проверяет TunnelManager.canRunBulkPingTest(): тестировать один
     * запасной сервер, пока подключён другой, безопасно (см. doc-комментарий
     * TunnelManager про общее DNS/outbound-состояние процесса — риск именно
     * в ПАРАЛЛЕЛЬНОМ инстансе Xray поверх активного runXray; единичный
     * pingBatch тоже создаёт временный инстанс, поэтому теоретически тот же
     * риск актуален и здесь). Проверка сознательно применяется только к
     * bulk-версии ниже, чтобы не блокировать точечный "проверить один сервер
     * перед подключением", но помечено как открытый вопрос для дальнейшей
     * проверки живым тестом — см. ARCHITECTURE.md.
     */
    fun pingServer(server: ServerEntity) {
        if (server.id in _pingingServerIds.value) return
        viewModelScope.launch {
            _pingingServerIds.value = _pingingServerIds.value + server.id
            try {
                val delay = pingService.pingOne(server)
                serverDao.updateLastPing(server.id, delay)
            } finally {
                _pingingServerIds.value = _pingingServerIds.value - server.id
            }
        }
    }

    /**
     * Пункт 13 ("Тест всех"): протокол (XrayPingService) уже был готов
     * раньше, а UI его не вызывал вообще — теперь вызывает. Требует
     * canRunBulkPingTest() (см. TunnelManager) — если сейчас активно
     * подключение, вызов молча ничего не делает, а не показывает ошибку:
     * кнопка в UI должна быть задизейблена в этом состоянии (см.
     * ServersScreen), это последняя защита на случай гонки состояний.
     */
    fun pingAllServers() {
        if (!tunnelManager.canRunBulkPingTest() || _isBulkPingRunning.value) return
        val snapshot = servers.value
        if (snapshot.isEmpty()) return
        viewModelScope.launch {
            _isBulkPingRunning.value = true
            _pingingServerIds.value = snapshot.map { it.id }.toSet()
            try {
                val results = pingService.pingBatch(snapshot)
                results.forEach { (serverId, delay) -> serverDao.updateLastPing(serverId, delay) }
            } finally {
                _pingingServerIds.value = emptySet()
                _isBulkPingRunning.value = false
            }
        }
    }
}
