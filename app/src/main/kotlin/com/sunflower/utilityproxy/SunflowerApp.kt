package com.sunflower.utilityproxy

import android.app.Application
import androidx.glance.appwidget.updateAll
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.sunflower.utilityproxy.data.local.ServerDao
import com.sunflower.utilityproxy.tunnel.TunnelManager
import com.sunflower.utilityproxy.widget.SunflowerWidget
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Точка входа Hilt. Также поставляет HiltWorkerFactory для WorkManager,
 * чтобы SubscriptionUpdateWorker мог получать зависимости через @Inject.
 *
 * НЕ ПРОВЕРЕНО живой сборкой: форма Configuration.Provider (val-свойство
 * ниже, а не getWorkManagerConfiguration()) соответствует недавним версиям
 * WorkManager, но конкретно для 2.10.4 не сверялась построчно с исходником —
 * если сборка упадёт на этом файле, это первое место для проверки.
 *
 * Здесь же — единственное место, которое реально обновляет виджет: Glance
 * не подписывается на Flow сам (провайдит контент один раз на запрос), а
 * TunnelManager.state — обычный StateFlow. appScope живёт всё время жизни
 * процесса приложения, поэтому подписка тут корректна и не требует
 * отдельной привязки к жизненному циклу конкретного экрана. SunflowerApp
 * сам — Hilt-компонент (@HiltAndroidApp), поэтому ServerDao и TunnelManager
 * инжектятся сюда напрямую, без EntryPoints — тот механизм нужен только
 * там, где Hilt классом не управляет (WidgetToggleAction).
 *
 * ИСПРАВЛЕНО (реальная ошибка сборки в GitHub Actions, не гипотетическая):
 * `updateAll(context)` — официальная extension-функция из
 * `androidx.glance.appwidget` (developer.android.com/develop/ui/compose/
 * glance/glance-app-widget, пример `MyAppWidget().updateAll(context)`), а
 * не метод класса `GlanceAppWidget`. Без явного `import
 * androidx.glance.appwidget.updateAll` Kotlin даёт "Unresolved reference"
 * — сама функция существует и работает, просто не была импортирована.
 */
@HiltAndroidApp
class SunflowerApp : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var tunnelManager: TunnelManager

    @Inject
    lateinit var serverDao: ServerDao

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onCreate() {
        super.onCreate()
        appScope.launch {
            tunnelManager.state.collect {
                SunflowerWidget(tunnelManager, serverDao).updateAll(this@SunflowerApp)
            }
        }
    }
}
