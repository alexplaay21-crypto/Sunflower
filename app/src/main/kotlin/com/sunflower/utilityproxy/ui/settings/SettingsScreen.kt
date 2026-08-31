package com.sunflower.utilityproxy.ui.settings

import android.content.Intent
import android.provider.Settings as AndroidSettings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sunflower.utilityproxy.R
import com.sunflower.utilityproxy.ui.components.GlassCard

@Composable
private fun updateIntervalLabels() = mapOf(
    "never" to stringResource(R.string.interval_never),
    "6h" to stringResource(R.string.interval_6h),
    "12h" to stringResource(R.string.interval_12h),
    "daily" to stringResource(R.string.interval_daily),
)

@Composable
private fun themeLabels() = mapOf(
    "system" to stringResource(R.string.theme_system),
    "light" to stringResource(R.string.theme_light),
    "dark" to stringResource(R.string.theme_dark),
)

/**
 * Реально работает: Kill Switch / Allow LAN (оба enforced в
 * SunflowerVpnService — см. его doc-комментарий, раньше были только
 * DataStore-тумблерами без единой строчки кода, которая их читала бы) /
 * Auto connect / Автозапуск / тема / интервал автообновления подписок
 * (все — DataStore через SettingsRepository). Разделы "Настройки
 * туннеля", "Маршрутизация", "Inbounds", "Прокси для выбранных
 * приложений" сюда намеренно не добавлены — они требуют либо
 * непроверенной ещё Xray config-схемы (routing/mux — см.
 * ARCHITECTURE.md), либо экрана выбора приложений, которого пока нет.
 * Показывать переключатели, которые ничего не генерируют, — ровно то,
 * что промт просит не делать (пункт 85).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onOpenLogs: () -> Unit,
    onOpenReset: () -> Unit,
    onOpenAbout: () -> Unit,
    onOpenPerAppProxy: () -> Unit,
    onOpenRoutingRules: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var intervalMenuExpanded by remember { mutableStateOf(false) }
    var themeMenuExpanded by remember { mutableStateOf(false) }

    val updateIntervalLabels = updateIntervalLabels()
    val themeLabels = themeLabels()

    Scaffold(topBar = { TopAppBar(title = { Text(stringResource(R.string.nav_settings)) }) }) { padding ->
        LazyColumn(
            modifier = Modifier.padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                SettingsSection(title = stringResource(R.string.section_vpn_settings)) {
                    SettingsSwitchRow(stringResource(R.string.label_kill_switch), state.killSwitch, viewModel::setKillSwitch)
                    Text(
                        stringResource(R.string.kill_switch_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                    SettingsSwitchRow(stringResource(R.string.label_allow_lan), state.allowLan, viewModel::setAllowLan)
                    SettingsSwitchRow(
                        stringResource(R.string.label_auto_connect),
                        state.autoConnect,
                        viewModel::setAutoConnect,
                    )
                    // Пункт 2 чек-листа: app-level kill switch (см.
                    // SunflowerVpnService) защищает, только пока сам процесс
                    // жив. Системный "Always-on VPN + Block connections
                    // without VPN" надёжнее, но включить его может только
                    // сам пользователь через системные настройки — приложение
                    // не может сделать это программно. ACTION_VPN_SETTINGS —
                    // официальная, документированная intent-константа
                    // (android.provider.Settings.ACTION_VPN_SETTINGS).
                    val context = LocalContext.current
                    TextButton(
                        onClick = { context.startActivity(Intent(AndroidSettings.ACTION_VPN_SETTINGS)) },
                    ) { Text(stringResource(R.string.action_open_system_vpn_settings)) }
                    // Пункт 4 чек-листа: переход на отдельный экран выбора
                    // приложений — список установленных приложений может
                    // быть длинным, отдельный полноэкранный список удобнее,
                    // чем встраивать его прямо в Settings.
                    TextButton(onClick = onOpenPerAppProxy) {
                        Text(stringResource(R.string.title_per_app_proxy))
                    }
                }
            }

            item {
                // Пункт 6 чек-листа ("Inbounds"): отдельная секция, не внутри
                // "VPN Settings" — локальный прокси НЕ требует активного
                // VPN-подключения (второй inbound Xray, независимый от TUN),
                // концептуально другая настройка, не про сам туннель.
                SettingsSection(title = stringResource(R.string.section_local_proxy)) {
                    SettingsSwitchRow(
                        stringResource(R.string.label_local_proxy_enabled),
                        state.localProxyEnabled,
                        viewModel::setLocalProxyEnabled,
                    )
                    Text(
                        stringResource(R.string.hint_local_proxy),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                    if (state.localProxyEnabled) {
                        var portText by remember(state.localProxyPort) { mutableStateOf(state.localProxyPort.toString()) }
                        val portValue = portText.toIntOrNull()
                        val portIsValid = portValue != null && portValue in 1024..65535
                        OutlinedTextField(
                            value = portText,
                            onValueChange = { input ->
                                // Только цифры — иначе toIntOrNull() выше
                                // отфильтрует уже после ввода, что даёт
                                // мгновенную ошибку на каждый нецифровой
                                // символ вместо аккуратного молчаливого
                                // игнорирования.
                                if (input.length <= 5 && input.all { it.isDigit() }) portText = input
                            },
                            label = { Text(stringResource(R.string.label_local_proxy_port)) },
                            isError = portText.isNotEmpty() && !portIsValid,
                            supportingText = {
                                if (portText.isNotEmpty() && !portIsValid) {
                                    Text(stringResource(R.string.error_port_range))
                                }
                            },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        TextButton(
                            onClick = { portValue?.let(viewModel::setLocalProxyPort) },
                            enabled = portIsValid && portValue != state.localProxyPort,
                        ) { Text(stringResource(R.string.action_save)) }
                    }
                }
            }
            item {
                // Пункт 3 чек-листа ("Маршрутизация") — отдельная секция,
                // не список inline: правил может быть много, отдельный
                // полноэкранный список удобнее (тот же довод, что и у
                // Per-app proxy выше).
                SettingsSection(title = stringResource(R.string.section_routing)) {
                    Text(
                        stringResource(R.string.hint_routing_settings_summary),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                    TextButton(onClick = onOpenRoutingRules) {
                        Text(stringResource(R.string.title_routing))
                    }
                }
            }
            item {
                SettingsSection(title = stringResource(R.string.section_autostart)) {
                    SettingsSwitchRow(
                        stringResource(R.string.label_autostart_on_boot),
                        state.autostartOnBoot,
                        viewModel::setAutostartOnBoot,
                    )
                }
            }
            item {
                SettingsSection(title = stringResource(R.string.section_appearance)) {
                    SettingsDropdownRow(
                        label = stringResource(R.string.label_theme),
                        selectedLabel = themeLabels[state.theme] ?: state.theme,
                        options = themeLabels,
                        expanded = themeMenuExpanded,
                        onExpandedChange = { themeMenuExpanded = it },
                        onSelect = viewModel::setTheme,
                    )
                }
            }
            item {
                SettingsSection(title = stringResource(R.string.section_subscriptions)) {
                    SettingsDropdownRow(
                        label = stringResource(R.string.label_auto_update),
                        selectedLabel = updateIntervalLabels[state.updateInterval] ?: state.updateInterval,
                        options = updateIntervalLabels,
                        expanded = intervalMenuExpanded,
                        onExpandedChange = { intervalMenuExpanded = it },
                        onSelect = viewModel::setUpdateInterval,
                    )
                }
            }
            item {
                SettingsSection(title = null) {
                    TextButton(onClick = onOpenLogs) { Text(stringResource(R.string.nav_logs)) }
                    TextButton(onClick = onOpenReset) { Text(stringResource(R.string.nav_reset)) }
                    TextButton(onClick = onOpenAbout) { Text(stringResource(R.string.nav_about)) }
                }
            }
        }
    }
}

@Composable
private fun SettingsSection(title: String?, content: @Composable () -> Unit) {
    GlassCard(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            title?.let {
                Text(it, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 8.dp))
            }
            content()
        }
    }
}

@Composable
private fun SettingsSwitchRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    // Пункт 18 чек-листа (accessibility): раньше кликабельным был только
    // сам Switch (маленькая touch target, ~40dp, ниже рекомендованных
    // Android 48dp), а TalkBack озвучивал текст-label и Switch как ДВА
    // отдельных фокус-стопа без связи между ними ("VPN Settings, Kill
    // Switch" отдельно, потом "Switch, off" отдельно — не очевидно, что
    // это один переключатель). Modifier.toggleable() на всей Row:
    // (1) делает кликабельной всю строку, не только Switch,
    // (2) объединяет семантику label+Switch в один узел с role=Switch —
    // TalkBack теперь озвучит "Kill Switch, switch, off" одним фокусом.
    // Switch получает onCheckedChange = null, чтобы не было двойного
    // обработчика клика (Row уже обрабатывает toggle через toggleable).
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, onValueChange = onCheckedChange, role = Role.Switch)
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge)
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun SettingsDropdownRow(
    label: String,
    selectedLabel: String,
    options: Map<String, String>,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSelect: (String) -> Unit,
) {
    val context = LocalContext.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge)
        Box {
            // Пункт 18 (accessibility): без явного contentDescription
            // TalkBack озвучил бы только "Every 6 hours, button" — без
            // контекста, к какой настройке это относится (сама Row не
            // объединяет семантику, в отличие от SettingsSwitchRow выше,
            // потому что здесь под кнопкой ещё и DropdownMenu, который
            // не должен потеряться при merge). Явное описание вида
            // "Update interval: Every 6 hours" даёт контекст в одном
            // фокус-стопе.
            TextButton(
                onClick = { onExpandedChange(true) },
                modifier = Modifier.semantics {
                    contentDescription = context.getString(R.string.cd_setting_value_format, label, selectedLabel)
                },
            ) { Text(selectedLabel) }
            DropdownMenu(expanded = expanded, onDismissRequest = { onExpandedChange(false) }) {
                options.forEach { (value, optionLabel) ->
                    DropdownMenuItem(
                        text = { Text(optionLabel) },
                        onClick = {
                            onSelect(value)
                            onExpandedChange(false)
                        },
                    )
                }
            }
        }
    }
}
