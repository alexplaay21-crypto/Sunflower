package com.sunflower.utilityproxy.widget

import android.content.Context
import android.content.Intent
import android.net.VpnService
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import com.sunflower.utilityproxy.MainActivity
import com.sunflower.utilityproxy.data.SettingsRepository
import com.sunflower.utilityproxy.data.local.ServerDao
import com.sunflower.utilityproxy.tunnel.SunflowerVpnService
import com.sunflower.utilityproxy.tunnel.TunnelManager
import com.sunflower.utilityproxy.tunnel.TunnelState
import com.sunflower.utilityproxy.tunnel.XrayConfigBuilder
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.first

/**
 * ActionCallback инстанцируется механизмом Glance напрямую (через no-arg
 * конструктор), не через Hilt — обычный @Inject сюда не дотягивается.
 * EntryPointAccessors.fromApplication(context, ...) — стандартный способ
 * дотянуться до Hilt-графа из класса, которым Hilt не управляет напрямую.
 *
 * Пункт 43 промта: "по нажатию — подключение/отключение выбранного
 * сервера". Разделено на два честных случая:
 *  - Отключение — всегда безопасно напрямую (не требует VpnService.prepare()).
 *  - Подключение — напрямую ТОЛЬКО если (a) есть последний использованный
 *    сервер и (b) VPN-согласие уже когда-то дано (VpnService.prepare()
 *    вернул null). Показать системный диалог согласия из виджета
 *    невозможно — нет Activity. Если условия не выполнены — открываем
 *    приложение, а не пытаемся угадать или подключиться без согласия.
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface WidgetActionEntryPoint {
    fun tunnelManager(): TunnelManager
    fun settingsRepository(): SettingsRepository
    fun serverDao(): ServerDao
}

class WidgetToggleAction : ActionCallback {

    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val entryPoint = EntryPointAccessors.fromApplication(context.applicationContext, WidgetActionEntryPoint::class.java)
        val tunnelManager = entryPoint.tunnelManager()

        val currentState = tunnelManager.state.value
        if (currentState is TunnelState.Connected || currentState is TunnelState.Connecting) {
            context.stopService(Intent(context, SunflowerVpnService::class.java))
            return
        }

        if (tryDirectConnect(context, entryPoint)) return

        // Не к чему подключиться напрямую (нет последнего сервера, нет
        // согласия на VPN, или конфиг не собрался) — открываем приложение,
        // а не гадаем и не показываем несуществующий системный диалог.
        context.startActivity(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    private suspend fun tryDirectConnect(context: Context, entryPoint: WidgetActionEntryPoint): Boolean {
        if (VpnService.prepare(context) != null) return false // нужен consent, которого тут не показать

        val serverId = entryPoint.settingsRepository().lastConnectedServerId.first() ?: return false
        val server = entryPoint.serverDao().getById(serverId) ?: return false
        val localProxyEnabled = entryPoint.settingsRepository().localProxyEnabled.first()
        val localProxyPort = if (localProxyEnabled) entryPoint.settingsRepository().localProxyPort.first() else null
        val routingRules = entryPoint.settingsRepository().routingRules.first()
        val domainStrategy = entryPoint.settingsRepository().domainStrategy.first()
        val configJson = try {
            XrayConfigBuilder.build(server, localProxyPort, routingRules, domainStrategy)
        } catch (e: IllegalArgumentException) {
            return false
        }

        val serviceIntent = Intent(context, SunflowerVpnService::class.java).apply {
            putExtra(SunflowerVpnService.EXTRA_SERVER_ID, server.id)
            putExtra(SunflowerVpnService.EXTRA_XRAY_CONFIG_JSON, configJson)
        }
        context.startForegroundService(serviceIntent)
        return true
    }
}
