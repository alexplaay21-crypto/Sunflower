package com.sunflower.utilityproxy.data

import android.content.Context
import com.sunflower.utilityproxy.R
import com.sunflower.utilityproxy.data.local.ServerDao
import com.sunflower.utilityproxy.data.local.ServerEntity
import com.sunflower.utilityproxy.data.local.SubscriptionDao
import com.sunflower.utilityproxy.data.local.SubscriptionEntity
import com.sunflower.utilityproxy.parsing.ParseResult
import com.sunflower.utilityproxy.parsing.ServerUriParser
import com.sunflower.utilityproxy.parsing.SubscriptionDecoder
import com.sunflower.utilityproxy.parsing.toEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.flow.Flow
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONException
import org.json.JSONObject

@Singleton
class SubscriptionRepository @Inject constructor(
    private val subscriptionDao: SubscriptionDao,
    private val serverDao: ServerDao,
    private val decoder: SubscriptionDecoder,
    private val parsers: Set<@JvmSuppressWildcards ServerUriParser>,
    private val okHttpClient: OkHttpClient,
    @ApplicationContext private val context: Context,
) {
    private companion object {
        const val TAG = "SubscriptionRepository"
    }

    // Строится лениво и используется ТОЛЬКО когда конкретная подписка явно
    // включила allowInsecure — обычный okHttpClient остаётся со строгой
    // проверкой TLS по умолчанию (пункт 49 промта).
    private val insecureClient: OkHttpClient by lazy { buildInsecureClient() }

    fun observeSubscriptions(): Flow<List<SubscriptionEntity>> = subscriptionDao.observeAll()

    fun observeServers(subscriptionId: Long): Flow<List<ServerEntity>> =
        serverDao.observeBySubscription(subscriptionId)

    /**
     * Пайплайн из пункта 6 промта: URL -> GET -> decode -> parse -> servers -> save.
     *
     * ИСПРАВЛЕНО (была ошибка в этом комментарии и в проверке ниже):
     * age-расшифровка подписок В ДЕЙСТВИТЕЛЬНОСТИ ЕСТЬ в API libXray —
     * метод `convertShareLinksToXrayJson` принимает необязательное поле
     * `age: {"secretKey": "..."}` в payload и сам расшифровывает
     * age-armor текст (`share.ConvertShareLinksToXrayJsonWithAge` в
     * invoke.go) перед парсингом. Есть и `generateAgeKeyPair` для
     * генерации пары ключей. Более ранняя версия этого комментария
     * (и проверка `if (encrypted) return Failure(...)` ниже) утверждала
     * обратное — это было неверно, найдено при повторной сверке с
     * исходником `share/age.go`/`invoke_model.go`. Сама интеграция
     * (передать secretKey из Android Keystore в payload, вызвать
     * `convertShareLinksToXrayJson` вместо локального `SubscriptionDecoder`
     * для зашифрованных подписок, добавить UI для ввода/хранения ключа)
     * ещё НЕ реализована — только протокол теперь задокументирован верно.
     * До реализации проверка ниже намеренно остаётся прежней (честный
     * отказ вместо тихой заглушки), но с исправленным текстом сообщения.
     */
    suspend fun importFromUrl(
        name: String,
        url: String,
        allowInsecure: Boolean,
        sendHwidCookie: Boolean,
        hwid: String?,
        encrypted: Boolean,
    ): ParseResult<Long> {
        if (encrypted) {
            return ParseResult.Failure(context.getString(R.string.error_subscription_encrypted_unsupported))
        }

        val body = try {
            fetchSubscription(url, allowInsecure, sendHwidCookie, hwid)
        } catch (e: IOException) {
            return ParseResult.Failure(context.getString(R.string.error_subscription_fetch_failed, e.message))
        }

        val parsedServers = when (val decoded = decoder.decode(body)) {
            is ParseResult.Success -> decoded.value
            is ParseResult.Failure -> return decoded
        }
        if (parsedServers.isEmpty()) {
            return ParseResult.Failure(context.getString(R.string.error_subscription_no_servers_found))
        }

        val now = System.currentTimeMillis()
        val subscriptionId = subscriptionDao.upsert(
            SubscriptionEntity(
                name = name.ifBlank { url },
                url = url,
                createdAt = now,
                updatedAt = now,
                allowInsecure = allowInsecure,
                sendHwidCookie = sendHwidCookie,
                encrypted = encrypted,
            ),
        )

        serverDao.replaceForSubscription(subscriptionId, parsedServers.map { it.toEntity(subscriptionId) })
        return ParseResult.Success(subscriptionId)
    }

    /**
     * Обновление подписки: pull -> parse -> validate -> atomic replace.
     * При ошибке старые серверы НЕ трогаем (пункты 13/46/47 промта) — только
     * пишем lastUpdateError, чтобы показать его в UI.
     */
    suspend fun refresh(subscription: SubscriptionEntity): ParseResult<Unit> {
        val body = try {
            fetchSubscription(subscription.url, subscription.allowInsecure, subscription.sendHwidCookie, hwid = null)
        } catch (e: IOException) {
            markUpdateError(subscription, context.getString(R.string.error_subscription_refresh_failed_detail, e.message))
            return ParseResult.Failure(context.getString(R.string.error_subscription_refresh_failed))
        }

        val parsedServers = when (val decoded = decoder.decode(body)) {
            is ParseResult.Success -> decoded.value
            is ParseResult.Failure -> {
                markUpdateError(subscription, decoded.reason)
                return decoded
            }
        }
        if (parsedServers.isEmpty()) {
            markUpdateError(subscription, context.getString(R.string.error_subscription_refresh_zero_servers_detail))
            return ParseResult.Failure(context.getString(R.string.error_subscription_refresh_zero_servers))
        }

        val entities = parsedServers.map { it.toEntity(subscription.id, readOnly = subscription.hideServerSettings) }
        serverDao.replaceForSubscription(subscription.id, entities)
        subscriptionDao.update(subscription.copy(updatedAt = System.currentTimeMillis(), lastUpdateError = null))
        return ParseResult.Success(Unit)
    }

    suspend fun delete(subscription: SubscriptionEntity) = subscriptionDao.delete(subscription)

    /**
     * Пункты 35/36 промта: deep link вида vless://... — отдельный
     * сервер, а не подписка (никакого HTTP-запроса, никакой
     * SubscriptionImporter-логики). Сохраняется как Local
     * (subscriptionId = null).
     */
    suspend fun importSingleServerUri(uri: String): ParseResult<Long> {
        val scheme = uri.substringBefore("://", missingDelimiterValue = "")
        val parser = parsers.associateBy { it.scheme }[scheme]
            ?: return ParseResult.Failure(context.getString(R.string.error_uri_unsupported_format))
        return when (val parsed = parser.parse(uri)) {
            is ParseResult.Success -> {
                val id = serverDao.insertAll(listOf(parsed.value.toEntity(subscriptionId = null))).first()
                ParseResult.Success(id)
            }
            is ParseResult.Failure -> parsed
        }
    }

    /**
     * Пункт 10 чек-листа ("JSON-вкладка"): вставленный пользователем сырой
     * Xray outbound JSON проносится насквозь без изменений (см.
     * doc-комментарий ServerEntity.rawOutboundJson — почему не обратный
     * парсинг в структурированные поля). Здесь — только: (1) проверка, что
     * это вообще валидный JSON-объект, (2) best-effort извлечение
     * protocol/host/port ИСКЛЮЧИТЕЛЬНО для отображения в списке серверов
     * (server_summary), не для реального подключения — при подключении
     * XrayConfigBuilder использует сохранённый JSON целиком, эти три поля
     * не читает вообще, когда rawOutboundJson задан.
     */
    suspend fun importRawOutboundJson(name: String, json: String): ParseResult<Long> {
        val trimmed = json.trim()
        if (trimmed.isEmpty()) {
            return ParseResult.Failure(context.getString(R.string.error_json_empty))
        }
        val parsed = try {
            JSONObject(trimmed)
        } catch (e: JSONException) {
            return ParseResult.Failure(context.getString(R.string.error_json_invalid, e.message))
        }

        val protocol = parsed.optString("protocol").ifBlank { "custom" }
        val (host, port) = findAddressAndPort(parsed)
        val displayName = name.ifBlank { protocol }

        val entity = ServerEntity(
            subscriptionId = null,
            name = displayName,
            protocol = protocol,
            host = host ?: "?",
            port = port ?: 0,
            rawUri = trimmed,
            rawOutboundJson = parsed.toString(),
        )
        val id = serverDao.insertAll(listOf(entity)).first()
        return ParseResult.Success(id)
    }

    /**
     * Best-effort поиск host/port в произвольном Xray outbound JSON —
     * разные протоколы вкладывают их по-разному: vless/vmess держат их в
     * `settings.vnext[].address`/`port`, trojan/shadowsocks — в
     * `settings.servers[].address`/`port`. Вместо жёсткого знания схемы
     * каждого протокола (что и есть тот самый обратный парсинг, которого
     * мы сознательно избегаем — см. doc ServerEntity.rawOutboundJson),
     * рекурсивно ищем первую попавшуюся пару ключей "address"+"port" на
     * одном уровне вложенности. Не гарантированно точно для экзотических
     * конфигов (например, multi-server balancer) — это ЗАЯВЛЕННОЕ
     * ограничение отображения, не функциональности подключения.
     */
    private fun findAddressAndPort(json: JSONObject): Pair<String?, Int?> {
        val address = json.optString("address").ifBlank { null }
        val port = json.optInt("port", -1).takeIf { it > 0 }
        if (address != null && port != null) return address to port

        for (key in json.keys()) {
            val value = json.opt(key)
            val found: Pair<String?, Int?>? = when (value) {
                is JSONObject -> findAddressAndPort(value).takeIf { it.first != null }
                is org.json.JSONArray -> {
                    (0 until value.length())
                        .mapNotNull { value.optJSONObject(it) }
                        .map { findAddressAndPort(it) }
                        .firstOrNull { it.first != null }
                }
                else -> null
            }
            if (found != null) return found
        }
        return null to null
    }

    suspend fun deleteAllSubscriptions() = subscriptionDao.deleteAll()

    suspend fun deleteAllServers() = serverDao.deleteAll()

    suspend fun setFavorite(serverId: Long, isFavorite: Boolean) = serverDao.setFavorite(serverId, isFavorite)

    private suspend fun markUpdateError(subscription: SubscriptionEntity, reason: String) {
        AppLogger.log(TAG, context.getString(R.string.log_subscription_update_failed, subscription.name, reason))
        subscriptionDao.update(subscription.copy(lastUpdateError = reason))
    }

    private fun fetchSubscription(url: String, allowInsecure: Boolean, sendHwidCookie: Boolean, hwid: String?): String {
        val client = if (allowInsecure) insecureClient else okHttpClient
        val requestBuilder = Request.Builder().url(url)
        if (sendHwidCookie && hwid != null) {
            requestBuilder.addHeader("Cookie", "hwid=$hwid")
        }
        client.newCall(requestBuilder.build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException(context.getString(R.string.error_http_status, response.code))
            return response.body?.string() ?: throw IOException(context.getString(R.string.error_empty_response))
        }
    }

    private fun buildInsecureClient(): OkHttpClient {
        val trustAllCerts = arrayOf<TrustManager>(
            object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) = Unit
                override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) = Unit
                override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
            },
        )
        val sslContext = SSLContext.getInstance("TLS").apply { init(null, trustAllCerts, SecureRandom()) }
        return okHttpClient.newBuilder()
            .sslSocketFactory(sslContext.socketFactory, trustAllCerts[0] as X509TrustManager)
            .hostnameVerifier { _, _ -> true }
            .build()
    }
}
