package com.sunflower.utilityproxy.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.sunflower.utilityproxy.tunnel.RoutingRule
import com.sunflower.utilityproxy.tunnel.XrayConfigBuilder
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "sunflower_settings")

@Singleton
class SettingsRepository @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private object Keys {
        val KILL_SWITCH = booleanPreferencesKey("kill_switch")
        val ALLOW_LAN = booleanPreferencesKey("allow_lan")
        val AUTO_CONNECT = booleanPreferencesKey("auto_connect")
        val THEME = stringPreferencesKey("theme") // "system" | "light" | "dark"
        val DEVICE_ID = stringPreferencesKey("device_id") // пункт 4: НЕ IMEI/IMSI, случайный UUID
        val AUTOSTART_ON_BOOT = booleanPreferencesKey("autostart_on_boot")
        val UPDATE_INTERVAL = stringPreferencesKey("update_interval") // "never"|"6h"|"12h"|"daily", пункт 14
        val LAST_CONNECTED_SERVER_ID = longPreferencesKey("last_connected_server_id")
        // Пункт 4 чек-листа ("Прокси для выбранных приложений").
        val PER_APP_PROXY_ENABLED = booleanPreferencesKey("per_app_proxy_enabled")
        val PER_APP_PROXY_PACKAGES = stringSetPreferencesKey("per_app_proxy_packages")
        // Пункт 6 чек-листа ("Inbounds") — локальный SOCKS5-прокси.
        val LOCAL_PROXY_ENABLED = booleanPreferencesKey("local_proxy_enabled")
        val LOCAL_PROXY_PORT = intPreferencesKey("local_proxy_port")
        // Пункт 3 чек-листа ("Маршрутизация").
        val ROUTING_RULES_JSON = stringPreferencesKey("routing_rules_json")
        val DOMAIN_STRATEGY = stringPreferencesKey("domain_strategy")
    }

    val killSwitch: Flow<Boolean> = context.dataStore.data.map { it[Keys.KILL_SWITCH] ?: false }
    val allowLan: Flow<Boolean> = context.dataStore.data.map { it[Keys.ALLOW_LAN] ?: false }
    val autoConnect: Flow<Boolean> = context.dataStore.data.map { it[Keys.AUTO_CONNECT] ?: false }
    val theme: Flow<String> = context.dataStore.data.map { it[Keys.THEME] ?: "system" }
    val autostartOnBoot: Flow<Boolean> = context.dataStore.data.map { it[Keys.AUTOSTART_ON_BOOT] ?: false }
    val updateInterval: Flow<String> = context.dataStore.data.map { it[Keys.UPDATE_INTERVAL] ?: "never" }

    /**
     * Пункт 43 промта (виджет "по нажатию: подключение... выбранного
     * сервера") и реальный автозапуск при загрузке (пункт 31) — обоим
     * нужно одно и то же понятие "последний использованный сервер".
     * null = ни разу не подключались успешно.
     */
    val lastConnectedServerId: Flow<Long?> = context.dataStore.data.map { it[Keys.LAST_CONNECTED_SERVER_ID] }

    /**
     * Пункт 4 чек-листа: "только выбранные приложения используют VPN"
     * (Android VpnService.Builder.addAllowedApplication — режим "allow",
     * не "disallow"; см. SunflowerVpnService.establishTunnel). Когда
     * false (по умолчанию) или набор пуст — full-tunnel как раньше,
     * ничего не меняется. Список пакетов пуст по умолчанию (emptySet(),
     * не null) — так вызывающему коду не нужно обрабатывать null отдельно
     * от "выключено".
     */
    val perAppProxyEnabled: Flow<Boolean> = context.dataStore.data.map { it[Keys.PER_APP_PROXY_ENABLED] ?: false }
    val perAppProxyPackages: Flow<Set<String>> =
        context.dataStore.data.map { it[Keys.PER_APP_PROXY_PACKAGES] ?: emptySet() }

    /**
     * Пункт 6 чек-листа ("Inbounds"): локальный SOCKS5-прокси на
     * 127.0.0.1 (не 0.0.0.0 — см. XrayConfigBuilder.buildSocksInbound,
     * почему это осознанный выбор безопасности), чтобы другие
     * приложения/инструменты на ЭТОМ устройстве могли использовать Xray
     * как обычный SOCKS5-прокси, независимо от VPN-туннеля. По умолчанию
     * выключено. 10808 — распространённый порт по умолчанию для
     * локального SOCKS5 у похожих клиентов (v2rayN и подобные), не
     * привязан к конкретному стандарту, просто разумное значение по
     * умолчанию, которое пользователь может сменить.
     */
    val localProxyEnabled: Flow<Boolean> = context.dataStore.data.map { it[Keys.LOCAL_PROXY_ENABLED] ?: false }
    val localProxyPort: Flow<Int> = context.dataStore.data.map { it[Keys.LOCAL_PROXY_PORT] ?: DEFAULT_LOCAL_PROXY_PORT }

    /**
     * Пункт 3 чек-листа ("Маршрутизация"): список правил хранится как
     * собственный JSON (RoutingRule.listToJsonString/listFromJsonString),
     * НЕ как Xray-схема напрямую — это позволяет менять внутренний формат
     * хранения независимо от схемы Xray, не трогая уже сохранённые
     * пользовательские правила при обновлениях приложения. Реальная
     * Xray-схема строится отдельно, только на этапе connect()
     * (XrayConfigBuilder.buildRouting).
     */
    val routingRules: Flow<List<RoutingRule>> = context.dataStore.data.map {
        RoutingRule.listFromJsonString(it[Keys.ROUTING_RULES_JSON] ?: "")
    }
    val domainStrategy: Flow<String> =
        context.dataStore.data.map { it[Keys.DOMAIN_STRATEGY] ?: XrayConfigBuilder.DEFAULT_DOMAIN_STRATEGY }

    suspend fun setKillSwitch(enabled: Boolean) = context.dataStore.edit { it[Keys.KILL_SWITCH] = enabled }
    suspend fun setAllowLan(enabled: Boolean) = context.dataStore.edit { it[Keys.ALLOW_LAN] = enabled }
    suspend fun setAutoConnect(enabled: Boolean) = context.dataStore.edit { it[Keys.AUTO_CONNECT] = enabled }
    suspend fun setTheme(value: String) = context.dataStore.edit { it[Keys.THEME] = value }
    suspend fun setAutostartOnBoot(enabled: Boolean) = context.dataStore.edit { it[Keys.AUTOSTART_ON_BOOT] = enabled }
    suspend fun setUpdateInterval(value: String) = context.dataStore.edit { it[Keys.UPDATE_INTERVAL] = value }

    suspend fun setLastConnectedServerId(serverId: Long) =
        context.dataStore.edit { it[Keys.LAST_CONNECTED_SERVER_ID] = serverId }

    suspend fun setPerAppProxyEnabled(enabled: Boolean) =
        context.dataStore.edit { it[Keys.PER_APP_PROXY_ENABLED] = enabled }

    suspend fun setPerAppProxyPackages(packages: Set<String>) =
        context.dataStore.edit { it[Keys.PER_APP_PROXY_PACKAGES] = packages }

    suspend fun setLocalProxyEnabled(enabled: Boolean) =
        context.dataStore.edit { it[Keys.LOCAL_PROXY_ENABLED] = enabled }

    suspend fun setLocalProxyPort(port: Int) = context.dataStore.edit { it[Keys.LOCAL_PROXY_PORT] = port }

    suspend fun setRoutingRules(rules: List<RoutingRule>) =
        context.dataStore.edit { it[Keys.ROUTING_RULES_JSON] = RoutingRule.listToJsonString(rules) }

    suspend fun setDomainStrategy(value: String) = context.dataStore.edit { it[Keys.DOMAIN_STRATEGY] = value }

    /** Пункт 34: "Сбросить настройки" — очищает переключатели, deviceId намеренно сохраняется (это не "настройка"). */
    suspend fun resetSettings() {
        context.dataStore.edit { prefs ->
            val deviceId = prefs[Keys.DEVICE_ID]
            prefs.clear()
            deviceId?.let { prefs[Keys.DEVICE_ID] = it }
        }
    }

    /**
     * Стабильный случайный application-level device id для HWID-cookie
     * (пункт 4 промта). Генерируется один раз внутри одной DataStore-
     * транзакции и переиспользуется — НЕ IMEI/IMSI, НЕ меняется при
     * каждом запросе.
     */
    suspend fun getOrCreateDeviceId(): String {
        var result = ""
        context.dataStore.edit { prefs ->
            val existing = prefs[Keys.DEVICE_ID]
            result = existing ?: UUID.randomUUID().toString().also { prefs[Keys.DEVICE_ID] = it }
        }
        return result
    }

    companion object {
        const val DEFAULT_LOCAL_PROXY_PORT = 10808
    }
}
