package com.sunflower.utilityproxy.ui.servers

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sunflower.utilityproxy.R
import com.sunflower.utilityproxy.data.local.ServerEntity
import com.sunflower.utilityproxy.tunnel.SunflowerVpnService
import com.sunflower.utilityproxy.tunnel.TunnelState
import com.sunflower.utilityproxy.ui.components.GlassCard
import com.sunflower.utilityproxy.ui.theme.ShapePill
import com.sunflower.utilityproxy.ui.theme.SunflowerGold

private const val TAG = "ServersScreen"

/**
 * Первый экран, откуда реально можно нажать "Подключиться": проверяет
 * VpnService.prepare() (системный диалог согласия), при необходимости
 * запрашивает его через ActivityResult, затем стартует SunflowerVpnService.
 *
 * Реального туннелирования трафика всё ещё не будет (LibXrayBridge пока
 * бросает исключение, пока не подключён настоящий .aar — см.
 * ARCHITECTURE.md), но весь путь ДО этой точки теперь реален и нажимаем,
 * а не просто написан в файлах.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServersScreen(
    onOpenSubscriptions: () -> Unit,
    viewModel: ServersViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val tunnelState by viewModel.tunnelState.collectAsStateWithLifecycle()
    val pingingServerIds by viewModel.pingingServerIds.collectAsStateWithLifecycle()
    val isBulkPingRunning by viewModel.isBulkPingRunning.collectAsStateWithLifecycle()
    var pendingServer by remember { mutableStateOf<ServerEntity?>(null) }

    val vpnConsentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val server = pendingServer
        pendingServer = null
        if (result.resultCode == Activity.RESULT_OK && server != null) {
            startTunnel(context, server, viewModel)
        }
    }

    // "Тест всех" запрещён во время подключения/самого коннекта — то же
    // условие, что TunnelManager.canRunBulkPingTest() проверяет на своей
    // стороне (см. doc-комментарий там); дублируется тут, чтобы задизейблить
    // саму кнопку, а не просто молча игнорировать нажатие.
    val canRunBulkPing = tunnelState !is TunnelState.Connected && tunnelState !is TunnelState.Connecting

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.nav_servers)) },
                actions = {
                    if (isBulkPingRunning) {
                        // Пункт 18 (accessibility): без contentDescription
                        // индеterminate-спиннер невидим для TalkBack — нет
                        // никакого сигнала, что "Тест всех" выполняется.
                        CircularProgressIndicator(
                            modifier = Modifier
                                .padding(horizontal = 16.dp)
                                .size(20.dp)
                                .semantics { contentDescription = context.getString(R.string.cd_testing_in_progress) },
                        )
                    } else {
                        IconButton(
                            onClick = { viewModel.pingAllServers() },
                            enabled = canRunBulkPing && servers.isNotEmpty(),
                        ) {
                            Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.ping_test_all))
                        }
                    }
                    TextButton(onClick = onOpenSubscriptions) { Text(stringResource(R.string.nav_subscriptions)) }
                },
            )
        },
    ) { padding ->
        if (servers.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.servers_empty))
                    TextButton(onClick = onOpenSubscriptions) { Text(stringResource(R.string.action_add_subscription)) }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(servers, key = { it.id }) { server ->
                    val isThisConnected = (tunnelState as? TunnelState.Connected)?.serverId == server.id
                    val isBusy = tunnelState is TunnelState.Connecting
                    ServerRow(
                        server = server,
                        isConnected = isThisConnected,
                        isBusy = isBusy,
                        isPinging = server.id in pingingServerIds,
                        onToggleFavorite = { viewModel.toggleFavorite(server) },
                        onPing = { viewModel.pingServer(server) },
                        onConnect = {
                            val consentIntent = VpnService.prepare(context)
                            if (consentIntent != null) {
                                pendingServer = server
                                vpnConsentLauncher.launch(consentIntent)
                            } else {
                                startTunnel(context, server, viewModel)
                            }
                        },
                        onDisconnect = { context.stopService(Intent(context, SunflowerVpnService::class.java)) },
                    )
                }
            }
        }
    }
}

private fun startTunnel(context: Context, server: ServerEntity, viewModel: ServersViewModel) {
    val configJson = try {
        viewModel.buildConfigFor(server)
    } catch (e: IllegalArgumentException) {
        Log.e(TAG, context.getString(R.string.log_config_build_failed, server.name, e.message))
        return
    }
    val intent = Intent(context, SunflowerVpnService::class.java).apply {
        putExtra(SunflowerVpnService.EXTRA_SERVER_ID, server.id)
        putExtra(SunflowerVpnService.EXTRA_XRAY_CONFIG_JSON, configJson)
    }
    context.startService(intent)
}

@Composable
private fun ServerRow(
    server: ServerEntity,
    isConnected: Boolean,
    isBusy: Boolean,
    isPinging: Boolean,
    onToggleFavorite: () -> Unit,
    onPing: () -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
) {
    val context = LocalContext.current
    GlassCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onToggleFavorite) {
                    Icon(
                        if (server.isFavorite) Icons.Filled.Star else Icons.Filled.StarBorder,
                        contentDescription = stringResource(
                            if (server.isFavorite) R.string.favorite_remove else R.string.favorite_add,
                        ),
                        tint = if (server.isFavorite) SunflowerGold else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Column {
                    Text(server.name, style = MaterialTheme.typography.titleMedium)
                    Text(
                        stringResource(R.string.server_summary, server.protocol, server.host, server.port),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                // Пункт 5 промта: точечный "Ping" на строке сервера. lastPingMs
                // персистится в Room (ServerDao.updateLastPing) — переживает
                // пересоздание экрана/процесса, не просто in-memory состояние.
                if (isPinging) {
                    // Пункт 18 (accessibility): см. аналогичный комментарий
                    // у спиннера "Тест всех" выше.
                    CircularProgressIndicator(
                        modifier = Modifier
                            .padding(end = 8.dp)
                            .size(16.dp)
                            .semantics { contentDescription = context.getString(R.string.cd_testing_in_progress) },
                    )
                } else {
                    IconButton(onClick = onPing, enabled = !isBusy) {
                        Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.ping_test_server))
                    }
                    Text(
                        text = when (val ms = server.lastPingMs) {
                            null -> stringResource(R.string.ping_result_never)
                            -1L -> stringResource(R.string.ping_result_failed)
                            else -> stringResource(R.string.ping_result_ms, ms.toInt())
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(end = 8.dp),
                    )
                }
                // AnimatedContent вместо резкой замены Button<->TextButton —
                // пункт 71 промта: анимации для "server selection"/подключения.
                AnimatedContent(targetState = isConnected, label = "connectButton") { connected ->
                    if (connected) {
                        TextButton(onClick = onDisconnect) { Text(stringResource(R.string.action_disconnect)) }
                    } else {
                        Button(onClick = onConnect, enabled = !isBusy, shape = ShapePill) {
                            Text(stringResource(if (isBusy) R.string.action_connecting else R.string.action_connect))
                        }
                    }
                }
            }
        }
    }
}
