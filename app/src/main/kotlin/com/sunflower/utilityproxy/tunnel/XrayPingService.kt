package com.sunflower.utilityproxy.tunnel

import android.content.Context
import com.sunflower.utilityproxy.R
import com.sunflower.utilityproxy.data.local.ServerEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Реализует пункты 5 ("Ping") и 13 ("Тест всех") из чек-листа — раньше
 * не было ни одной строчки кода, вызывающей pingBatch, хотя сам протокол
 * (LibXrayBridge.invoke("pingBatch", ...)) уже был описан.
 *
 * ПОДТВЕРЖДЕНО дословно по исходнику (invoke_model.go + xray/ping_batch.go,
 * XTLS/libXray):
 *  - payload: `{"configs":[{"xrayJson":"...","outboundTag":"..."},...],"timeout":ms,"url":"..."}`
 *  - ответ:   `{"results":[{"success":bool,"delay":ms,"error":"..."}]}`,
 *    results ИДЁТ В ТОМ ЖЕ ПОРЯДКЕ, что и входной массив configs — по индексу,
 *    не по тегу/id (в PingBatchResult нет поля-идентификатора конфига).
 *  - `xrayJson` каждого элемента — это `{"outbounds":[...]}`, БЕЗ "log"/
 *    "inbounds" (см. XrayConfigBuilder.buildOutboundsOnlyForPing).
 *  - `maxPingBatchConfigs = 5` — ЖЁСТКИЙ лимит на один вызов Invoke(); при
 *    большем числе серверов нужно бить на чанки по 5, иначе весь батч
 *    вернёт ошибку валидации, а не частичный результат.
 */
@Singleton
class XrayPingService @Inject constructor(
    private val bridge: LibXrayBridge,
    @ApplicationContext private val context: Context,
) {
    /**
     * @return Map<serverId, delayMs> — `-1` означает неуспешный пинг
     * (таймаут/ошибка/AAR ещё не подключён), а НЕ то же самое, что
     * "никогда не проверялся" (это отдельное состояние — отсутствие
     * записи в Room, ServerEntity.lastPingMs == null по умолчанию, сюда
     * не относится). Разделение специально: если бы неудачный пинг тоже
     * писал null, UI не смог бы отличить "ещё не проверяли" от "проверили,
     * недоступен" — оба выглядели бы как "не проверялся" после первой же
     * неудачной попытки, что вводит в заблуждение.
     */
    suspend fun pingBatch(
        servers: List<ServerEntity>,
        timeoutMs: Int = DEFAULT_TIMEOUT_MS,
        targetUrl: String = DEFAULT_TARGET_URL,
    ): Map<Long, Long> = withContext(Dispatchers.IO) {
        if (servers.isEmpty()) return@withContext emptyMap()

        val result = LinkedHashMap<Long, Long>()
        for (chunk in servers.chunked(MAX_BATCH_SIZE)) {
            result.putAll(pingChunk(chunk, timeoutMs, targetUrl))
        }
        result
    }

    /** Удобный однократный пинг одного сервера — переиспользует тот же батч-путь с чанком из одного элемента. */
    suspend fun pingOne(server: ServerEntity, timeoutMs: Int = DEFAULT_TIMEOUT_MS, targetUrl: String = DEFAULT_TARGET_URL): Long =
        pingBatch(listOf(server), timeoutMs, targetUrl)[server.id] ?: FAILED_PING_MS

    private fun pingChunk(chunk: List<ServerEntity>, timeoutMs: Int, targetUrl: String): Map<Long, Long> {
        val configs = JSONArray()
        // servers, реально попавшие в configs, в том же порядке — нужно
        // для сопоставления с results ПО ИНДЕКСУ (PingBatchResult не несёт
        // id/тег конфига, см. doc-комментарий класса выше).
        val buildableServers = mutableListOf<ServerEntity>()
        val brokenResults = mutableMapOf<Long, Long>()

        chunk.forEach { server ->
            try {
                configs.put(
                    JSONObject()
                        .put("xrayJson", XrayConfigBuilder.buildOutboundsOnlyForPing(server))
                        .put("outboundTag", XrayConfigBuilder.PING_OUTBOUND_TAG),
                )
                buildableServers.add(server)
            } catch (e: IllegalArgumentException) {
                // ИСПРАВЛЕНО: до появления rawOutboundJson (пункт 10)
                // buildOutboundsOnlyForPing() не мог бросить для валидных
                // данных из БД (они уже прошли валидацию парсера при
                // импорте) — эта ветка была теоретической. С JSON-импортом
                // сервер с повреждённым/отредактированным вручную
                // rawOutboundJson реально может дойти до сюда, и без этого
                // try/catch один такой сервер уронил бы пинг ВСЕГО чанка
                // (в том числе исправных серверов рядом с ним), а не только
                // свой собственный результат.
                brokenResults[server.id] = FAILED_PING_MS
            }
        }
        if (buildableServers.isEmpty()) return brokenResults

        val payload = JSONObject()
            .put("configs", configs)
            .put("timeout", timeoutMs)
            .put("url", targetUrl)

        val response = try {
            bridge.invoke("pingBatch", payload)
        } catch (e: IllegalStateException) {
            // ИСПРАВЛЕНО: bridge.invoke() (через callGeneratedBinding) сейчас
            // безусловно БРОСАЕТ IllegalStateException, пока AAR не подключён
            // — это НЕ LibXrayResult.Failure, обычный when ниже эту ветку
            // никогда бы не поймал. Без этого try/catch любое нажатие "Тест
            // всех"/"Ping" крашило бы приложение. Тот же класс бага, что уже
            // был найден в XrayTunnelEngine.stop()/isRunning()/version().
            LibXrayResult.Failure(e.message ?: context.getString(R.string.error_libxray_unavailable))
        }
        return brokenResults + pingResponseToMap(response, buildableServers)
    }

    private fun pingResponseToMap(response: LibXrayResult, chunk: List<ServerEntity>): Map<Long, Long> {
        return when (response) {
            is LibXrayResult.Failure -> {
                // libXray ещё не подключён (AAR) или вся пачка отклонена
                // валидацией (например, >5 конфигов, что при MAX_BATCH_SIZE=5
                // произойти не должно) — по каждому серверу в этом чанке
                // честно возвращаем FAILED_PING_MS, а не бросаем исключение
                // наверх: одна неудачная пачка не должна прерывать остальные
                // чанки "Теста всех".
                chunk.associate { it.id to FAILED_PING_MS }
            }
            is LibXrayResult.Success -> {
                val results = response.data.optJSONArray("results") ?: JSONArray()
                chunk.mapIndexed { index, server ->
                    val item = results.optJSONObject(index)
                    val delay = if (item != null && item.optBoolean("success", false)) {
                        item.optLong("delay", FAILED_PING_MS).takeIf { it >= 0 } ?: FAILED_PING_MS
                    } else {
                        FAILED_PING_MS
                    }
                    server.id to delay
                }.toMap()
            }
        }
    }

    private companion object {
        // Жёсткий лимит апстрима (xray/ping_batch.go, XTLS/libXray) — не наш выбор.
        const val MAX_BATCH_SIZE = 5
        const val DEFAULT_TIMEOUT_MS = 5000
        // generate_204 — стандартный лёгкий эндпоинт для connectivity-check
        // (тот же принцип, что использует сам Android для captive portal
        // detection), не привязан к конкретному прокси-провайдеру.
        const val DEFAULT_TARGET_URL = "https://www.gstatic.com/generate_204"
        // Сентинел неуспешного пинга — см. doc-комментарий pingBatch() выше
        // про то, почему это НЕ null.
        const val FAILED_PING_MS = -1L
    }
}
