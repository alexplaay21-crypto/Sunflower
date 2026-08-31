package com.sunflower.utilityproxy.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.glance.Button
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.ImageProvider
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.components.Scaffold
import androidx.glance.appwidget.components.TitleBar
import androidx.glance.appwidget.provideContent
import androidx.glance.layout.Column
import androidx.glance.layout.fillMaxWidth
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.sunflower.utilityproxy.R
import com.sunflower.utilityproxy.data.local.ServerDao
import com.sunflower.utilityproxy.tunnel.TunnelManager
import com.sunflower.utilityproxy.tunnel.TunnelState

/**
 * Пункт 43 промта: "виджет не должен отображать fake status". Никакого
 * ping/задержки здесь нет намеренно — "Тест всех" ни разу не подключён к
 * UI (см. ARCHITECTURE.md), реальных цифр неоткуда взять, а показать
 * что-то придуманное — ровно то, что запрещено этим же пунктом.
 *
 * Glance не подписывается на Flow сам — provideGlance() читает
 * TunnelManager.state.value один раз на момент рендера (снимок, не live-
 * подписка). Обновление на реальное изменение состояния триггерит
 * SunflowerApp, вызывая updateAll() при каждом новом значении
 * TunnelManager.state — см. его doc-комментарий.
 *
 * ИСПРАВЛЕНО (реальная ошибка сборки в GitHub Actions, не гипотетическая):
 * `Button` — из БАЗОВОГО пакета `androidx.glance` (не
 * `androidx.glance.appwidget.components`, как было раньше). Подтверждено
 * тремя независимыми источниками, включая официальный Android-codelab
 * (developer.android.com/develop/ui/compose/glance/create-app-widget,
 * developer.android.com/develop/ui/compose/glance/user-interaction) —
 * везде `import androidx.glance.Button`, никогда не
 * `androidx.glance.appwidget.components.Button`. Пакет `components`
 * (тот же, откуда Scaffold/TitleBar ниже) в установленной версии Glance
 * (1.1.1) Button не содержит — "высокоуровневые компоненты" вроде
 * `components.Button` появились в более поздних релизах Glance, чем
 * закреплённая здесь версия (см. release notes на developer.android.com/
 * jetpack/androidx/releases/glance, пункт "Higher level components").
 */
class SunflowerWidget(
    private val tunnelManager: TunnelManager,
    private val serverDao: ServerDao,
) : GlanceAppWidget() {

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val state = tunnelManager.state.value
        val serverName = (state as? TunnelState.Connected)?.let { serverDao.getById(it.serverId)?.name }
        val statusText = statusLabel(context, state)
        val actionText = actionLabel(context, state)

        provideContent {
            GlanceTheme {
                WidgetContent(statusText = statusText, serverName = serverName, actionText = actionText)
            }
        }
    }

    @Composable
    private fun WidgetContent(statusText: String, serverName: String?, actionText: String) {
        Scaffold(
            titleBar = {
                TitleBar(
                    startIcon = ImageProvider(R.mipmap.ic_launcher),
                    title = "Sunflower",
                )
            },
        ) {
            Column(modifier = GlanceModifier.fillMaxWidth()) {
                Text(
                    text = statusText,
                    style = TextStyle(fontWeight = FontWeight.Bold, color = GlanceTheme.colors.onSurface),
                )
                serverName?.let {
                    Text(text = it, style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant))
                }
                Button(
                    text = actionText,
                    onClick = actionRunCallback<WidgetToggleAction>(),
                )
            }
        }
    }
}

private fun statusLabel(context: Context, state: TunnelState): String = when (state) {
    is TunnelState.Connected -> context.getString(R.string.widget_status_connected)
    is TunnelState.Connecting -> context.getString(R.string.widget_status_connecting)
    is TunnelState.Disconnected -> context.getString(R.string.widget_status_disconnected)
    is TunnelState.Error -> context.getString(R.string.widget_status_error)
}

private fun actionLabel(context: Context, state: TunnelState): String = when (state) {
    is TunnelState.Connected -> context.getString(R.string.action_disconnect)
    else -> context.getString(R.string.action_connect)
}
