package com.sunflower.utilityproxy.tunnel

import android.content.Context
import android.system.ErrnoException
import android.system.Os
import android.util.Log
import com.sunflower.utilityproxy.R
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * ПОДТВЕРЖДЕНО по официальному источнику — github.com/XTLS/Xray-core,
 * proxy/tun/README.md (не пересказ через libXray, а сам инбаунд):
 *
 *   "Android uses the VpnService API which provides a TUN file descriptor
 *   to the application. ... Set the environment variable xray.tun.fd
 *   (or XRAY_TUN_FD) to the fd number before starting Xray. This can be
 *   done from Kotlin/Java or by exposing a Go function via gomobile
 *   bindings."
 *
 * Это НАСТОЯЩАЯ переменная окружения процесса (оба варианта имени —
 * алиасы одного и того же), а НЕ поле JSON-конфига — более ранняя версия
 * этого файла ошибочно писала fd в JSON как env.xray.tun.fd на основе
 * менее точного пересказа через документацию libXray. android.system.Os —
 * стандартный, давно стабильный Android API (с API 21), тонкая обёртка
 * над POSIX setenv(3); т.к. нативная Go-библиотека грузится в тот же
 * процесс приложения (не отдельный процесс), общее для процесса окружение
 * ей видно.
 *
 * Xray-инбаунд "tun" сам не парсит TCP/IP — пакеты проходят через
 * встроенный userspace network stack и дальше через ОБЫЧНЫЙ Xray routing,
 * так же, как с любым другим инбаундом (core-tutorial.argsment.com/xray/tun).
 * При одном-единственном outbound и без явных routing-правил весь трафик
 * идёт на него по умолчанию — второй outbound/явные правила не нужны для
 * MVP с одним сервером.
 *
 * ИСПРАВЛЕНО в этом проходе: метод и payload-ключ ниже раньше были
 * `"runXrayFromJson"` / `"configJSON"` — оба угаданы неверно, реальные
 * значения по invoke_model.go — `"runXray"` / `"xrayJson"` (см.
 * LibXrayBridge.kt, там же полная сверка apiVersion).
 *
 * КРИТИЧНО: перед запуском обязательно регистрируется `protect`-callback
 * через `bridge.registerDialerController(...)` — без него исходящий сокет
 * Xray к настоящему VPN-серверу попадёт под тот же full-tunnel маршрут
 * 0.0.0.0/0 (см. SunflowerVpnService.establishTunnel) и Xray зациклит сам
 * себя: пакеты физически уйдут в TUN, а не наружу. Раньше в этом файле
 * такой регистрации не было вовсе — трафик не пошёл бы даже с рабочим AAR.
 */
@Singleton
class XrayTunnelEngine @Inject constructor(
    private val bridge: LibXrayBridge,
    @ApplicationContext private val context: Context,
) : TunnelEngine {

    override suspend fun start(
        tunFd: Int,
        xrayConfigJson: String,
        protect: (fd: Int) -> Boolean,
    ): LibXrayResult = withContext(Dispatchers.IO) {
        try {
            Os.setenv("XRAY_TUN_FD", tunFd.toString(), true)
        } catch (e: ErrnoException) {
            Log.e(TAG, context.getString(R.string.log_tun_fd_env_failed, e.message))
            return@withContext LibXrayResult.Failure(context.getString(R.string.error_tun_fd_env_failed, e.message))
        }
        try {
            bridge.registerDialerController(protect)
        } catch (e: IllegalStateException) {
            // AAR ещё не подключён (см. LibXrayBridge) — падаем тем же путём,
            // что и раньше падал сам invoke(), чтобы вызывающая сторона
            // получила единообразную ошибку, а не краш.
            Log.e(TAG, context.getString(R.string.log_dialer_controller_register_failed, e.message))
            return@withContext LibXrayResult.Failure(e.message ?: context.getString(R.string.error_libxray_unavailable))
        }
        val payload = JSONObject().put("xrayJson", xrayConfigJson)
        try {
            bridge.invoke("runXray", payload)
        } catch (e: IllegalStateException) {
            // Сейчас недостижимо (registerDialerController выше уже бросает
            // первым и перехватывается раньше), но оставлено защитным —
            // как только AAR появится, а registerDialerController начнёт
            // отрабатывать успешно, именно этот invoke() станет первым
            // местом, где реально может прилететь ошибка байндинга.
            Log.e(TAG, context.getString(R.string.log_run_xray_unavailable, e.message))
            LibXrayResult.Failure(e.message ?: context.getString(R.string.error_libxray_unavailable))
        }
    }

    override suspend fun stop(): LibXrayResult = withContext(Dispatchers.IO) {
        // Тот же паттерн, что и в start(): callGeneratedBinding() (внутри
        // bridge.invoke) безусловно бросает IllegalStateException, пока AAR
        // не подключён. Раньше здесь не было try/catch — это значит, что
        // ЛЮБОЕ нажатие "Disconnect" прямо сейчас крашило бы приложение
        // необработанным исключением вместо того, чтобы штатно показать
        // TunnelState.Error. Найдено и исправлено при сверке этого файла.
        try {
            bridge.invoke("stopXray", JSONObject())
        } catch (e: IllegalStateException) {
            Log.e(TAG, context.getString(R.string.log_stop_xray_unavailable, e.message))
            LibXrayResult.Failure(e.message ?: context.getString(R.string.error_libxray_unavailable))
        }
    }

    override suspend fun isRunning(): Boolean = withContext(Dispatchers.IO) {
        // См. комментарий у stop() — тот же класс бага: без try/catch любой
        // вызов (например, из будущего экрана "Статистика") крашил бы
        // приложение вместо того, чтобы вернуть false.
        try {
            when (val result = bridge.invoke("getXrayState", JSONObject())) {
                is LibXrayResult.Success -> result.data.optBoolean("running", false)
                is LibXrayResult.Failure -> false
            }
        } catch (e: IllegalStateException) {
            false
        }
    }

    override suspend fun version(): String? = withContext(Dispatchers.IO) {
        // См. комментарий у stop().
        try {
            when (val result = bridge.invoke("xrayVersion", JSONObject())) {
                is LibXrayResult.Success -> result.data.optString("version").ifBlank { null }
                is LibXrayResult.Failure -> null
            }
        } catch (e: IllegalStateException) {
            null
        }
    }

    private companion object {
        const val TAG = "XrayTunnelEngine"
    }
}
