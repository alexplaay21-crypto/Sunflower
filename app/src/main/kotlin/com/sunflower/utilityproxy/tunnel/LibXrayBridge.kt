package com.sunflower.utilityproxy.tunnel

import android.content.Context
import android.util.Log
import com.sunflower.utilityproxy.R
import dagger.hilt.android.qualifiers.ApplicationContext
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Обёртка над сгенерированным gomobile-биндингом libXray.
 *
 * ИСПРАВЛЕНО в этом проходе (проверено напрямую по исходнику XTLS/libXray,
 * файлы invoke.go и invoke_model.go, а не по пересказу — предыдущая версия
 * файла угадала протокол неверно в двух местах):
 *
 *   1. `apiVersion` — это КОНСТАНТА `LibXrayAPIVersion = 2` в invoke_model.go.
 *      Прошлая версия файла хардкодила 1 — это было неверно и привело бы
 *      к ответу `{"success":false,"error":"unsupported apiVersion"}` на
 *      КАЖДЫЙ вызов, даже с рабочим AAR.
 *   2. Имя метода запуска — `"runXray"` (константа `LibXrayMethodRunXray`).
 *      Метода `"runXrayFromJson"` в реальном API НЕТ — это было угадано по
 *      аналогии и никогда не проверялось по исходнику. См. также
 *      XrayTunnelEngine.kt, где был тот же неверный payload-ключ.
 *
 * Актуальный протокол (invoke.go, switch по request.Method):
 *
 *   запрос:  {"apiVersion":2,"method":"runXray","payload":{"xrayJson":"..."}}
 *   ответ:   {"success":true,"data":{},"error":""}
 *
 * Полный список method/payload (invoke_model.go, для справки):
 *   runXray        → payload {"xrayJson":"..."}          (RunXrayRequest)
 *   stopXray       → payload {} (без полей)
 *   getXrayState   → data {"running":bool}                (GetXrayStateResponse)
 *   xrayVersion    → data {"version":"..."}                (XrayVersionResponse)
 *   testXray       → payload {"xrayJson":"..."}
 *   getFreePorts, convertShareLinksToXrayJson,
 *   convertXrayJsonToShareLinks, generateAgeKeyPair,
 *   countGeoData, pingBatch — см. invoke_model.go, не используются
 *   в MVP-сценарии connect/disconnect и здесь не реализованы.
 *
 * НЕ ПОДТВЕРЖДЕНО (и не может быть подтверждено без реальной сборки AAR):
 * точное имя Kotlin/Java-класса и пакета, которые получатся после
 * `gomobile bind` для конкретно этого модуля (`package libXray`,
 * import-путь `github.com/xtls/libxray`). Как только AAR собран —
 * единственное, что нужно поправить, это тело callGeneratedBinding()
 * и registerDialerControllerBinding() ниже, по инструкции в них.
 *
 * ВАЖНО (см. также SunflowerVpnService.kt/XrayTunnelEngine.kt): помимо
 * Invoke(), для реальной работы TUN на Android обязательно нужен ВТОРОЙ,
 * отдельный от JSON-протокола вызов — `RegisterDialerController` из
 * android_wrapper.go (собирается только с build-тегом android). Без него
 * исходящее TCP/UDP-соединение самого Xray к VPN-серверу пойдёт через
 * тот же TUN (маршрут 0.0.0.0/0 в SunflowerVpnService.establishTunnel)
 * и зациклится само на себя — трафик не пойдёт никуда, даже если runXray
 * отработает без ошибки. `VpnService.protect(fd)` обязан быть подключён
 * как callback ДО первого runXray. Это отдельная функция, не часть
 * Invoke()-конверта, поэтому у неё свой метод биндинга ниже.
 */
@Singleton
class LibXrayBridge @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    fun invoke(method: String, payload: JSONObject): LibXrayResult {
        val request = JSONObject().apply {
            put("apiVersion", API_VERSION)
            put("method", method)
            put("payload", payload)
        }
        val raw = callGeneratedBinding(request.toString())
        return parseResponse(raw)
    }

    /**
     * Регистрирует protect-callback (обычно `VpnService.protect(fd)`) как
     * `DialerController` для исходящих соединений Xray — иначе см.
     * предупреждение о зацикливании трафика в doc-комментарии класса выше.
     * Должен быть вызван ДО каждого запуска runXray (само по себе
     * повторное вызов безопасно — RegisterDialerController в libXray
     * просто перезаписывает глобальный callback процесса, это не
     * накопительная регистрация).
     */
    fun registerDialerController(protect: (fd: Int) -> Boolean) {
        registerDialerControllerBinding(protect)
    }

    private fun callGeneratedBinding(requestJson: String): String {
        // АКТИВАЦИЯ ПОСЛЕ ПОЯВЛЕНИЯ AAR — ровно 3 шага, конкретно, не "как-нибудь":
        //
        // 1. Положить libxray.aar в app/libs/ (build-libxray-aar.yml → скачать
        //    артефакт; app/build.gradle.kts подхватит файл сам, см. libXrayAar).
        // 2. В IDE (Android Studio) открыть эту библиотеку в панели External
        //    Libraries/зависимостей и посмотреть РЕАЛЬНОЕ имя пакета — он
        //    покажет автодополнением, если начать печатать "LibXray" после
        //    добавления import. Имя КЛАССА и МЕТОДА уже подтверждены README
        //    (github.com/XTLS/Xray-core/blob/main/proxy/tun/README.md,
        //    пример использования): `LibXray.invoke(...)`. Единственное, что
        //    гарантированно неизвестно заранее — точный package (зависит от
        //    того, как именно собран этот конкретный AAR через gomobile bind).
        // 3. Заменить throw ниже на:
        //
        //      import libxray.LibXray   // или другой package — см. шаг 2
        //      ...
        //      return LibXray.invoke(requestJson)
        //
        //    (`libxray.LibXray` — наиболее вероятный package по конвенции
        //    gomobile bind: последний сегмент Go import-пути github.com/xtls/
        //    libxray становится именем Kotlin/Java-пакета. Это обоснованное
        //    предположение по конвенции, а не подтверждённый факт — если
        //    сборка не найдёт класс по этому пути, IDE/ошибка компиляции сразу
        //    покажет реальный, это не тихая проблема.)
        //
        // Подробная техническая причина — только в лог (для разработчика,
        // не переводится намеренно: это диагностика по коду проекта, а не
        // текст, который читает конечный пользователь). Пользователю же
        // возвращается короткое ЛОКАЛИЗОВАННОЕ сообщение через само
        // исключение — раньше сюда шёл длинный русскоязычный абзац
        // НАПРЯМУЮ в TunnelState.Error, то есть в UI, независимо от языка
        // системы. Это и есть баг из пункта 17 чек-листа, а не только
        // "красиво было бы перевести".
        Log.e(
            TAG,
            "libXray AAR ещё не подключён к проекту (нужна сборка через Go/gomobile в CI, " +
                "см. ARCHITECTURE.md и app/libs/README.md). JSON-протокол Invoke() уже " +
                "реализован и готов к работе, как только появится сам байндинг — " +
                "см. 3-шаговую инструкцию активации в комментарии выше.",
        )
        throw IllegalStateException(context.getString(R.string.error_libxray_not_linked))
    }

    private fun registerDialerControllerBinding(protect: (fd: Int) -> Boolean) {
        // АКТИВАЦИЯ ПОСЛЕ ПОЯВЛЕНИЯ AAR — аналогично callGeneratedBinding(),
        // но это ОТДЕЛЬНАЯ Go-функция (android_wrapper.go), не часть Invoke():
        //
        //   RegisterDialerController(controller DialerController)
        //   interface DialerController { ProtectFd(fd int) bool }
        //
        // gomobile bind превращает Go-интерфейс с одним методом в Kotlin/Java
        // интерфейс с тем же методом (обычно `protectFd(fd: Int): Boolean`,
        // gomobile лоуеркейсит имя метода по конвенции camelCase). Заменить
        // throw ниже на что-то вида:
        //
        //      import libxray.LibXray
        //      LibXray.registerDialerController(object : LibXray.DialerController {
        //          override fun protectFd(fd: Int): Boolean = protect(fd)
        //      })
        //
        // Точное имя интерфейса/метода — см. шаг 2 в callGeneratedBinding()
        // (панель External Libraries после появления AAR).
        Log.e(TAG, "libXray AAR ещё не подключён — DialerController нельзя зарегистрировать.")
        throw IllegalStateException(context.getString(R.string.error_libxray_not_linked))
    }

    private fun parseResponse(raw: String): LibXrayResult {
        val json = JSONObject(raw)
        return if (json.optBoolean("success", false)) {
            LibXrayResult.Success(json.optJSONObject("data") ?: JSONObject())
        } else {
            LibXrayResult.Failure(json.optString("error", context.getString(R.string.error_unknown_libxray)))
        }
    }

    private companion object {
        private const val TAG = "LibXrayBridge"
        // LibXrayAPIVersion, invoke_model.go, XTLS/libXray.
        const val API_VERSION = 2
    }
}

sealed class LibXrayResult {
    data class Success(val data: JSONObject) : LibXrayResult()
    data class Failure(val error: String) : LibXrayResult()
}
