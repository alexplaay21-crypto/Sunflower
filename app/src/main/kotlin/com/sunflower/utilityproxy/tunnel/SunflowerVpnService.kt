package com.sunflower.utilityproxy.tunnel

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.sunflower.utilityproxy.MainActivity
import com.sunflower.utilityproxy.R
import com.sunflower.utilityproxy.data.SettingsRepository
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * VpnService поверх TunnelManager. Поднимает TUN через стандартный
 * VpnService.Builder и передаёт fd + Xray-конфиг (уже содержащий inbound
 * protocol="tun", см. XrayConfigBuilder) в TunnelManager.connect().
 *
 * Сам fd передаётся В Xray НЕ через JSON, а как реальная переменная
 * окружения процесса XRAY_TUN_FD — это делает XrayTunnelEngine прямо
 * перед вызовом runXray (см. его doc-комментарий и
 * github.com/XTLS/Xray-core/blob/main/proxy/tun/README.md).
 *
 * Сервис также передаёт TunnelManager.connect() свой собственный
 * `protect(fd)` (метод самого VpnService) — TunnelEngine регистрирует
 * его в libXray как DialerController ДО запуска Xray. Без этого шага
 * исходящее соединение Xray к серверу само попало бы под маршрут
 * 0.0.0.0/0 ниже и зациклилось.
 *
 * Работает как foreground-сервис с постоянным уведомлением — без этого
 * Android агрессивно убивает долгоживущие VPN-сервисы в фоне. Канал
 * IMPORTANCE_LOW — без звука, чтобы не раздражать статусом "подключено".
 *
 * foregroundServiceType="systemExempted" — подтверждено официальной
 * документацией Android 14 (developer.android.com/about/versions/14/
 * changes/fgs-types-required, обновлено 2026-03-03): VPN-приложения
 * (настроенные через Settings > Network & Internet > VPN) прямо названы
 * одним из критериев для этого типа. Раньше это было открытым вопросом
 * в ARCHITECTURE.md — теперь закрыто по первоисточнику, не по аналогии.
 *
 * ВАЖНО: даже при полностью верном коде ниже, реального туннелирования
 * трафика не будет, пока LibXrayBridge не подключён к настоящему AAR
 * (см. build-libxray-aar.yml) — establish() поднимет TUN-интерфейс, но
 * TunnelManager.connect() получит Failure.
 *
 * НЕ РЕАЛИЗОВАНО: per-app routing (пункт 4 чек-листа) — Builder ниже
 * всё ещё не умеет ограничивать VPN конкретными приложениями (нужен
 * экран выбора приложений, которого пока нет).
 *
 * РЕАЛИЗОВАНО в этом проходе (allowLan/killSwitch раньше были только
 * DataStore-тумблерами без единой строчки кода, которая их читала бы —
 * ровно "красивый переключатель, который не работает"):
 *  - allowLan: вместо единственного маршрута `0.0.0.0/0` — 45
 *    CIDR-блоков, покрывающих весь IPv4 КРОМЕ RFC1918 (10/8, 172.16/12,
 *    192.168/16), link-local (169.254/16) и loopback (127/8). Список
 *    посчитан программно через Python `ipaddress.address_exclude()`
 *    (математически точное дополнение множества, не список "по памяти"
 *    — см. комментарий у ALLOW_LAN_ROUTES ниже). При allowLan=false
 *    поведение не меняется — по-прежнему единственный `0.0.0.0/0`.
 *  - killSwitch: если после establishTunnel() Xray не смог подключиться
 *    (TunnelManager.connect() пришёл к TunnelState.Error) — при
 *    killSwitch=true TUN-интерфейс НЕ закрывается и сервис НЕ
 *    останавливается: интерфейс с полным `0.0.0.0/0` (или без-LAN
 *    списком, если allowLan тоже включён) продолжает существовать, но
 *    ничего не читает написанные в него пакеты — то есть реально
 *    блокирует трафик, а не тихо откатывается на обычный интернет без
 *    защиты. При killSwitch=false (или его отсутствии) — прежнее
 *    поведение: TUN закрывается, сервис останавливается, трафик идёт
 *    напрямую.
 *  - ЧЕСТНАЯ ОГОВОРКА: это app-level килл-свитч (эффективен, только
 *    пока сам процесс/сервис жив). Официальный, системный, куда более
 *    надёжный механизм — Android "Always-on VPN" + "Block connections
 *    without VPN" (Settings > Network & Internet > VPN), который
 *    полностью на уровне ОС не пускает трафик, даже если сам процесс
 *    приложения убит. Приложение НЕ может включить этот системный режим
 *    само — только направить пользователя в системные настройки (см.
 *    SettingsScreen — кнопка-ссылка на `Settings.ACTION_VPN_SETTINGS`).
 */
@AndroidEntryPoint
class SunflowerVpnService : VpnService() {

    @Inject
    lateinit var tunnelManager: TunnelManager

    @Inject
    lateinit var settingsRepository: SettingsRepository

    private var tunInterface: ParcelFileDescriptor? = null
    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(Dispatchers.Default + serviceJob)

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val serverId = intent?.getLongExtra(EXTRA_SERVER_ID, -1L) ?: -1L
        val configJson = intent?.getStringExtra(EXTRA_XRAY_CONFIG_JSON)

        if (serverId == -1L || configJson.isNullOrBlank()) {
            Log.e(TAG, getString(R.string.log_vpn_missing_start_extras))
            stopSelf()
            return START_NOT_STICKY
        }

        // ServiceCompat.startForeground с явным типом — "best practice" по
        // документации Android 14 (см. манифест: без явного типа в вызове
        // используется дефолт из манифеста, но androidx-core 1.12+ рекомендует
        // указывать явно).
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED,
        )

        serviceScope.launch {
            val allowLan = settingsRepository.allowLan.first()
            val killSwitch = settingsRepository.killSwitch.first()
            val perAppEnabled = settingsRepository.perAppProxyEnabled.first()
            val perAppPackages = if (perAppEnabled) settingsRepository.perAppProxyPackages.first() else emptySet()

            val fd = establishTunnel(allowLan, perAppPackages)
            if (fd == null) {
                Log.e(TAG, getString(R.string.log_vpn_tun_establish_failed))
                stopSelf()
                return@launch
            }
            // protect(fd) — обязателен: без него исходящий сокет Xray к
            // реальному серверу попадёт под тот же full-tunnel маршрут
            // 0.0.0.0/0 (см. establishTunnel ниже) и Xray зациклится сам на
            // себя. См. LibXrayBridge.registerDialerController().
            tunnelManager.connect(serverId, fd.fd, configJson, ::protect)
            when (val state = tunnelManager.state.value) {
                is TunnelState.Connected -> {
                    // Пишем "последний сервер" только при реальном успехе, не
                    // при каждой попытке — иначе widget/автозапуск потом
                    // попробуют переподключиться к серверу, который не сработал.
                    settingsRepository.setLastConnectedServerId(serverId)
                }
                is TunnelState.Error -> {
                    if (killSwitch) {
                        // Kill switch: НЕ закрываем TUN и НЕ останавливаем
                        // сервис — интерфейс остаётся поднят и блокирует
                        // трафик (см. doc-комментарий класса). Обновляем
                        // уведомление, чтобы пользователь понимал, что
                        // происходит, а не решил, что просто "тихо тормозит".
                        ServiceCompat.startForeground(
                            this@SunflowerVpnService,
                            NOTIFICATION_ID,
                            buildNotification(blocked = true),
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED,
                        )
                        Log.w(TAG, getString(R.string.log_vpn_kill_switch_blocking, state.message))
                    } else {
                        Log.e(TAG, getString(R.string.log_vpn_kill_switch_off_tearing_down, state.message))
                        tunInterface?.close()
                        tunInterface = null
                        stopSelf()
                    }
                }
                else -> Unit
            }
        }

        return START_STICKY
    }

    /**
     * @param allowLan false (по умолчанию) — единственный маршрут 0.0.0.0/0,
     * как раньше. true — 45 более узких маршрутов вместо одного, покрывающих
     * весь IPv4 КРОМЕ приватных диапазонов (см. ALLOW_LAN_ROUTES и
     * doc-комментарий класса) — так локальная сеть остаётся напрямую
     * доступной, не уходя в туннель.
     * @param allowedPackages Пункт 4 чек-листа ("Прокси для выбранных
     * приложений"). Пусто (по умолчанию) — full-tunnel, все приложения
     * идут через VPN, как раньше. Непусто — ТОЛЬКО перечисленные пакеты
     * маршрутизируются через VPN (`Builder.addAllowedApplication`,
     * allow-list режим, не exclude-list — так проще и предсказуемее для
     * типичного сценария "проксировать только эти 2-3 приложения", а не
     * "всё, кроме..."). Если пакет с момента выбора был удалён —
     * `addAllowedApplication` бросает `PackageManager.NameNotFoundException`;
     * ловим и пропускаем такую запись, а не роняем установление тоннеля
     * целиком из-за одного устаревшего пакета в списке.
     */
    private fun establishTunnel(allowLan: Boolean, allowedPackages: Set<String>): ParcelFileDescriptor? {
        tunInterface?.close()
        val builder = Builder()
            .setSession("Sunflower")
            .addAddress(TUN_ADDRESS, TUN_PREFIX_LENGTH)
            .addDnsServer(DEFAULT_DNS)
            .setMtu(TUN_MTU)
        if (allowLan) {
            ALLOW_LAN_ROUTES.forEach { (address, prefix) -> builder.addRoute(address, prefix) }
        } else {
            builder.addRoute("0.0.0.0", 0)
        }
        allowedPackages.forEach { packageName ->
            try {
                builder.addAllowedApplication(packageName)
            } catch (e: PackageManager.NameNotFoundException) {
                Log.w(TAG, getString(R.string.log_vpn_app_not_found, packageName))
            }
        }
        tunInterface = builder.establish()
        return tunInterface
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(CHANNEL_ID, "Sunflower VPN", NotificationManager.IMPORTANCE_LOW).apply {
            // "Sunflower VPN"/"Sunflower" ниже — имя приложения/канала,
            // как и у большинства Android-приложений, не переводится
            // (бренд остаётся неизменным во всех локалях). Переводится
            // только описательный статус-текст.
            description = getString(R.string.notification_channel_description)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(blocked: Boolean = false): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Sunflower")
            .setContentText(
                if (blocked) getString(R.string.notification_kill_switch_blocked) else getString(R.string.notification_vpn_active),
            )
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        serviceScope.launch { tunnelManager.disconnect() }
        tunInterface?.close()
        tunInterface = null
        serviceJob.cancel()
        super.onDestroy()
    }

    override fun onRevoke() {
        onDestroy()
        super.onRevoke()
    }

    companion object {
        private const val TAG = "SunflowerVpnService"
        private const val CHANNEL_ID = "sunflower_vpn_status"
        private const val NOTIFICATION_ID = 1
        const val EXTRA_SERVER_ID = "extra_server_id"
        const val EXTRA_XRAY_CONFIG_JSON = "extra_xray_config_json"
        private const val TUN_ADDRESS = "10.10.10.1"
        private const val TUN_PREFIX_LENGTH = 24
        private const val DEFAULT_DNS = "1.1.1.1"
        private const val TUN_MTU = 1500

        /**
         * "Allow LAN" (пункт 2 чек-листа): 0.0.0.0/0 МИНУС RFC1918
         * (10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16) МИНУС link-local
         * (169.254.0.0/16) МИНУС loopback (127.0.0.0/8).
         *
         * Список посчитан программно (Python `ipaddress.address_exclude()`),
         * а не подобран по памяти/аналогии — свернутое (`collapse_addresses`)
         * математически точное дополнение множества, гарантированно без
         * пропусков и пересечений. Пересчитать при необходимости:
         * ```python
         * import ipaddress
         * nets = [ipaddress.ip_network('0.0.0.0/0')]
         * for ex in ['10.0.0.0/8','172.16.0.0/12','192.168.0.0/16','169.254.0.0/16','127.0.0.0/8']:
         *     nets = [m for n in nets for m in n.address_exclude(ipaddress.ip_network(ex))]
         * for n in ipaddress.collapse_addresses(nets): print(n)
         * ```
         */
        private val ALLOW_LAN_ROUTES: List<Pair<String, Int>> = listOf(
            "0.0.0.0" to 5,
            "8.0.0.0" to 7,
            "11.0.0.0" to 8,
            "12.0.0.0" to 6,
            "16.0.0.0" to 4,
            "32.0.0.0" to 3,
            "64.0.0.0" to 3,
            "96.0.0.0" to 4,
            "112.0.0.0" to 5,
            "120.0.0.0" to 6,
            "124.0.0.0" to 7,
            "126.0.0.0" to 8,
            "128.0.0.0" to 3,
            "160.0.0.0" to 5,
            "168.0.0.0" to 8,
            "169.0.0.0" to 9,
            "169.128.0.0" to 10,
            "169.192.0.0" to 11,
            "169.224.0.0" to 12,
            "169.240.0.0" to 13,
            "169.248.0.0" to 14,
            "169.252.0.0" to 15,
            "169.255.0.0" to 16,
            "170.0.0.0" to 7,
            "172.0.0.0" to 12,
            "172.32.0.0" to 11,
            "172.64.0.0" to 10,
            "172.128.0.0" to 9,
            "173.0.0.0" to 8,
            "174.0.0.0" to 7,
            "176.0.0.0" to 4,
            "192.0.0.0" to 9,
            "192.128.0.0" to 11,
            "192.160.0.0" to 13,
            "192.169.0.0" to 16,
            "192.170.0.0" to 15,
            "192.172.0.0" to 14,
            "192.176.0.0" to 12,
            "192.192.0.0" to 10,
            "193.0.0.0" to 8,
            "194.0.0.0" to 7,
            "196.0.0.0" to 6,
            "200.0.0.0" to 5,
            "208.0.0.0" to 4,
            "224.0.0.0" to 3,
        )
    }
}
