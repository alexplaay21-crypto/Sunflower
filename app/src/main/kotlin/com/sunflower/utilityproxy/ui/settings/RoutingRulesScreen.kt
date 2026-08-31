package com.sunflower.utilityproxy.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sunflower.utilityproxy.R
import com.sunflower.utilityproxy.tunnel.RoutingRule
import com.sunflower.utilityproxy.ui.components.GlassCard

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoutingRulesScreen(onBack: () -> Unit, viewModel: RoutingRulesViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var strategyExpanded by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.title_routing)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.cd_back))
                    }
                },
            )
        },
    ) { padding ->
        Column(modifier = Modifier.padding(padding).fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(stringResource(R.string.hint_routing), style = MaterialTheme.typography.bodySmall)
            }

            LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp), modifier = Modifier.weight(1f, fill = false)) {
                item {
                    LabeledDropdown(
                        label = stringResource(R.string.label_domain_strategy),
                        selectedLabel = state.domainStrategy,
                        options = DOMAIN_STRATEGY_OPTIONS,
                        expanded = strategyExpanded,
                        onExpandedChange = { strategyExpanded = it },
                        onSelect = viewModel::setDomainStrategy,
                    )
                }

                if (state.rules.isEmpty()) {
                    item {
                        Text(
                            stringResource(R.string.routing_rules_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 16.dp),
                        )
                    }
                }

                items(state.rules.size) { index ->
                    RuleRow(
                        rule = state.rules[index],
                        canMoveUp = index > 0,
                        canMoveDown = index < state.rules.size - 1,
                        onMoveUp = { viewModel.moveRule(index, -1) },
                        onMoveDown = { viewModel.moveRule(index, 1) },
                        onDelete = { viewModel.removeRule(index) },
                    )
                }

                item {
                    AddRuleForm(onAdd = viewModel::addRule)
                }
            }
        }
    }
}

@Composable
private fun RuleRow(
    rule: RoutingRule,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDelete: () -> Unit,
) {
    GlassCard(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Text("${rule.matchType} · ${rule.match}", style = MaterialTheme.typography.bodyMedium)
                Text(
                    stringResource(R.string.routing_rule_action_label, rule.action.name),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row {
                TextButton(onClick = onMoveUp, enabled = canMoveUp) { Text("↑") }
                TextButton(onClick = onMoveDown, enabled = canMoveDown) { Text("↓") }
                TextButton(onClick = onDelete) { Text(stringResource(R.string.action_delete)) }
            }
        }
    }
}

@Composable
private fun AddRuleForm(onAdd: (RoutingRule) -> Unit) {
    var matchTypeExpanded by remember { mutableStateOf(false) }
    var actionExpanded by remember { mutableStateOf(false) }
    var matchType by remember { mutableStateOf(RoutingRule.MatchType.DOMAIN) }
    var action by remember { mutableStateOf(RoutingRule.Action.DIRECT) }
    var match by remember { mutableStateOf("") }

    GlassCard(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(stringResource(R.string.title_add_routing_rule), style = MaterialTheme.typography.titleSmall)

            LabeledDropdown(
                label = stringResource(R.string.label_match_type),
                selectedLabel = matchType.name,
                options = RoutingRule.MatchType.entries.associate { it.name to it.name },
                expanded = matchTypeExpanded,
                onExpandedChange = { matchTypeExpanded = it },
                onSelect = { matchType = RoutingRule.MatchType.valueOf(it) },
            )

            OutlinedTextField(
                value = match,
                onValueChange = { match = it },
                label = {
                    Text(
                        stringResource(
                            if (matchType == RoutingRule.MatchType.DOMAIN) R.string.hint_match_domain else R.string.hint_match_ip,
                        ),
                    )
                },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )

            LabeledDropdown(
                label = stringResource(R.string.label_action),
                selectedLabel = action.name,
                options = RoutingRule.Action.entries.associate { it.name to it.name },
                expanded = actionExpanded,
                onExpandedChange = { actionExpanded = it },
                onSelect = { action = RoutingRule.Action.valueOf(it) },
            )

            TextButton(
                onClick = {
                    if (match.isNotBlank()) {
                        onAdd(RoutingRule(matchType, match.trim(), action))
                        match = ""
                    }
                },
                enabled = match.isNotBlank(),
            ) { Text(stringResource(R.string.action_add_rule)) }
        }
    }
}

/** Локальная копия паттерна SettingsDropdownRow (SettingsScreen.kt, private там) — тот же accessibility-подход (пункт 18): явный contentDescription "label: value" в одном фокус-стопе. */
@Composable
private fun LabeledDropdown(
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

private val DOMAIN_STRATEGY_OPTIONS = mapOf(
    "AsIs" to "AsIs",
    "IPIfNonMatch" to "IPIfNonMatch",
    "IPOnDemand" to "IPOnDemand",
)
