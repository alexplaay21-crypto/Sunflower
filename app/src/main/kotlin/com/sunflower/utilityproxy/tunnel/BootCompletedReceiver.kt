package com.sunflower.utilityproxy.tunnel

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.sunflower.utilityproxy.R
import com.sunflower.utilityproxy.data.AppLogger
import com.sunflower.utilityproxy.data.SettingsRepository
import com.sunflower.utilityproxy.data.local.ServerDao
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Пункт 30/31 промта: автозапуск при загрузке — ТОЛЬКО если пользователь
 * явно включил флаг (autostartOnBoot) И есть сохранённый "последний
 * использованный сервер" (SettingsRepository.lastConnectedServerId,
 * пишется из SunflowerVpnService при реальном успешном подключении).
 * Без него — не с кем автозапускаться, пункт 31 прямо запрещает
 * запускать соединение без сохранённого выбранного сервера.
 *
 * startForegroundService(), не startService(): с API 26 обычный
 * startService() из фонового контекста (а BroadcastReceiver на
 * BOOT_COMPLETED — ровно такой) заблокирован системой. Consent на VPN
 * (VpnService.prepare) спрашивать здесь не у кого — Activity нет — но
 * он и не нужен: система помнит согласие между перезагрузками, пока
 * пользователь не отозвал его вручную в настройках; establishTunnel()
 * в SunflowerVpnService уже корректно обрабатывает null от establish(),
 * если согласия внезапно нет.
 *
 * goAsync() — сигнал системе "у ресивера ещё есть асинхронная работа",
 * иначе процесс может быть убит сразу после выхода из onReceive(),
 * не дождавшись результата корутины (DataStore/Room — асинхронные).
 */
@AndroidEntryPoint
class BootCompletedReceiver : BroadcastReceiver() {

    @Inject
    lateinit var settingsRepository: SettingsRepository

    @Inject
    lateinit var serverDao: ServerDao

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                autostart(context)
            } finally {
                pendingResult.finish()
            }
        }
    }

    private suspend fun autostart(context: Context) {
        if (!settingsRepository.autostartOnBoot.first()) {
            Log.i(TAG, context.getString(R.string.log_boot_autostart_disabled))
            return
        }

        val serverId = settingsRepository.lastConnectedServerId.first()
        if (serverId == null) {
            AppLogger.log(TAG, context.getString(R.string.log_boot_no_last_server))
            return
        }

        val server = serverDao.getById(serverId)
        if (server == null) {
            AppLogger.log(TAG, context.getString(R.string.log_boot_server_deleted, serverId))
            return
        }

        val localProxyEnabled = settingsRepository.localProxyEnabled.first()
        val localProxyPort = if (localProxyEnabled) settingsRepository.localProxyPort.first() else null
        val routingRules = settingsRepository.routingRules.first()
        val domainStrategy = settingsRepository.domainStrategy.first()
        val configJson = try {
            XrayConfigBuilder.build(server, localProxyPort, routingRules, domainStrategy)
        } catch (e: IllegalArgumentException) {
            AppLogger.log(TAG, context.getString(R.string.log_boot_config_build_failed, server.name, e.message))
            return
        }

        val serviceIntent = Intent(context, SunflowerVpnService::class.java).apply {
            putExtra(SunflowerVpnService.EXTRA_SERVER_ID, server.id)
            putExtra(SunflowerVpnService.EXTRA_XRAY_CONFIG_JSON, configJson)
        }
        context.startForegroundService(serviceIntent)
        AppLogger.log(TAG, context.getString(R.string.log_boot_connecting, server.name))
    }

    private companion object {
        const val TAG = "BootCompletedReceiver"
    }
}
