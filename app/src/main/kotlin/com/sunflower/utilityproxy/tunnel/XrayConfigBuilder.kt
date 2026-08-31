package com.sunflower.utilityproxy.tunnel

import com.sunflower.utilityproxy.data.local.ServerEntity
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Строит Xray-конфиг под конкретный ServerEntity.
 *
 * ПОДТВЕРЖДЕНО поиском по официальной документации в этой сессии —
 * ВСЕ ЧЕТЫРЕ протокола используют плоскую форму settings (не vnext/users
 * и не servers[]), проверено по каждой странице outbound-протокола
 * отдельно, с датами обновления:
 *  - vless: settings.{address,port,id,encryption,flow}
 *    (xtls.github.io/en/config/outbounds/vless.html, обновлено 2 недели назад).
 *    ВАЖНО: форма с vnext[]/users[] тоже валидна — по source references
 *    core-tutorial.argsment.com (infra/conf/vless.go:251-259), упрощённая
 *    форма рерайтится во vnext внутри парсера конфига. Здесь взята
 *    плоская форма как каноническая по официальной странице.
 *  - vmess: settings.{address,port,id,security}. AlterId в актуальной
 *    документации (xtls.github.io/en/config/outbounds/vmess.html,
 *    обновлено ~месяц назад) как отдельное settings-поле НЕ фигурирует —
 *    ParsedServer/ServerEntity.alterId по-прежнему парсится и хранится
 *    (вдруг понадобится для отображения/отладки), но в outbound JSON не
 *    передаётся.
 *  - trojan: settings.{address,port,password}
 *    (xtls.github.io/en/config/outbounds/trojan.html, обновлено неделю назад).
 *    Более ранняя версия этого файла ошибочно использовала settings.servers[] —
 *    исправлено после проверки именно этой страницы, а не по аналогии с VLESS.
 *  - shadowsocks (классический): settings.{address,port,method,password}
 *    (xtls.github.io/en/config/outbounds/shadowsocks.html).
 *  - streamSettings.{network,security,tlsSettings,realitySettings,wsSettings}
 *    (XTLS/Xray-examples REALITY.ENG.md, samnet.dev Trojan+WS пример).
 *
 * ПОДТВЕРЖДЕНО (проверено отдельно, по исходнику именно tun-инбаунда —
 * github.com/XTLS/Xray-core/blob/main/proxy/tun/README.md и
 * xtls.github.io/en/config/inbounds/tun.html, а не по пересказу через
 * libXray):
 *  - Xray-core действительно имеет нативный inbound protocol="tun".
 *  - На Android/iOS сам fd передаётся НЕ через JSON-конфиг, а как
 *    настоящая переменная окружения процесса XRAY_TUN_FD (или её алиас
 *    xray.tun.fd) — это делает XrayTunnelEngine через android.system.Os
 *    прямо перед вызовом runXray, см. его doc-комментарий.
 *    JSON здесь содержит только сам inbound-объект, без поля fd.
 *  - "tun" — низкоуровневый пакетный ридер: пакеты идут через встроенный
 *    userspace network stack и дальше через обычный Xray routing, как с
 *    любым другим инбаундом. При одном outbound и без явных routing-правил
 *    весь трафик по умолчанию идёт на единственный outbound — этого
 *    достаточно для MVP с одним сервером, без routing-блока.
 *  - gateway/dns/autoSystemRoutingTable в settings tun-инбаунда — для
 *    Linux/Windows/macOS, где Xray сам поднимает интерфейс; на Android
 *    адресацию и маршруты уже делает VpnService.Builder
 *    (SunflowerVpnService.establishTunnel), поэтому здесь не нужны.
 *
 * Fragment/Noise (пункт 8 из чек-листа "не сделано"; связка dialerProxy
 * ПОДТВЕРЖДЕНА и теперь ПОДКЛЮЧЕНА — было "схема подтверждена, но не
 * подключена"): проверено по infra/conf/freedom.go и
 * infra/conf/transport_sockopt.go в Xray-core:
 *  - Fragment/Noise — это НЕ поле самого VLESS/Trojan/VMess outbound, а
 *    отдельный `"freedom"` outbound со своим `settings.fragment`.
 *  - Основной outbound "приклеивается" к нему через
 *    `streamSettings.sockopt.dialerProxy` = tag фрагмент-outbound'а —
 *    именно так Xray направляет исходящее TCP-соединение основного
 *    протокола сквозь fragment-обработку перед отправкой в сеть.
 *  - `fragment.packets`/`length`/`interval` — строки; `length`/`interval`
 *    в форме `"min-max"` (Int32Range.UnmarshalJSON, infra/conf/common.go) —
 *    не JSON-числа и не объекты с min/max, именно строка с дефисом.
 *  - `packets: "tlshello"` — официально документированное значение
 *    (не общий диапазон пакетов, а конкретно первый TLS ClientHello),
 *    самый распространённый режим фрагментации именно для обхода DPI по
 *    SNI — разумное значение по умолчанию для тумблера в настройках
 *    сервера. Конкретные length/interval не хардкодятся под "единственно
 *    верные" — это типичные диапазоны из документации/README самого
 *    Xray-core, пользователь при необходимости сможет их переопределить
 *    отдельно (тумблер "on/off" — первый шаг, точная настройка вынесена
 *    как отдельная будущая работа, см. ARCHITECTURE.md).
 */
object XrayConfigBuilder {

    // Теги нужны для двух вещей: (1) dialerProxy должен по имени сослаться
    // на fragment-outbound, (2) pingBatch (LibXrayBridge/XrayPingService)
    // должен явно указать outboundTag — как только outbounds становится
    // больше одного (основной + fragment), полагаться на "первый по
    // умолчанию" уже нельзя (см. preparePingOutbounds в xray/ping_batch.go).
    private const val MAIN_OUTBOUND_TAG = "proxy"
    private const val FRAGMENT_OUTBOUND_TAG = "fragment-out"
    // не private — RoutingRule.Action ссылается на эти же константы, чтобы
    // тег в routing-правиле и тег builded outbound'а не могли разъехаться
    // (единственный источник истины на оба значения), тот же стиль, что и
    // у PING_OUTBOUND_TAG ниже.
    const val DIRECT_OUTBOUND_TAG = "direct"
    const val BLOCK_OUTBOUND_TAG = "block"
    // "AsIs" — подтверждено по infra/conf/router.go (getDomainStrategy(),
    // XTLS/Xray-core) как значение по умолчанию при отсутствующем/пустом
    // domainStrategy — используем то же самое явно, а не полагаемся на
    // то, что Xray сам это домыслит.
    const val DEFAULT_DOMAIN_STRATEGY = "AsIs"

    fun build(
        server: ServerEntity,
        localProxyPort: Int? = null,
        routingRules: List<RoutingRule> = emptyList(),
        domainStrategy: String = DEFAULT_DOMAIN_STRATEGY,
    ): String {
        val inbounds = JSONArray().put(buildTunInbound())
        // Пункт 6 чек-листа ("Inbounds"): второй inbound — локальный
        // SOCKS5-прокси, независимый от VPN-туннеля. null/отсутствует
        // (по умолчанию) — поведение не меняется, только tun-inbound,
        // как раньше; существующие вызовы build(server) без второго
        // аргумента продолжают работать без изменений (source-совместимо).
        if (localProxyPort != null) {
            inbounds.put(buildSocksInbound(localProxyPort))
        }

        val outbounds = buildOutbounds(server)
        // Пункт 3 чек-листа ("Маршрутизация"): direct/block outbounds
        // добавляются в основной connect-конфиг ТОЛЬКО когда реально есть
        // хотя бы одно правило, которое на них ссылается — не добавляем
        // неиспользуемые outbound'ы просто "на всякий случай". В
        // buildOutboundsOnlyForPing() (пинг) НЕ добавляются вообще — у
        // pingBatch своя, не связанная с routing-секцией Xray, логика
        // выбора outbound'а через outboundTag в самом payload'е запроса.
        if (routingRules.isNotEmpty()) {
            outbounds.put(buildDirectOutbound())
            outbounds.put(buildBlockOutbound())
        }

        val config = JSONObject().apply {
            put("log", JSONObject().put("loglevel", "warning"))
            put("inbounds", inbounds)
            put("outbounds", outbounds)
            if (routingRules.isNotEmpty()) {
                put("routing", buildRouting(routingRules, domainStrategy))
            }
        }
        return config.toString()
    }

    /**
     * Конфиг БЕЗ inbound'ов — для XrayPingService/LibXray pingBatch, у
     * которого свой формат payload: `{"outbounds":[...]}` без "log"/"inbounds"
     * (см. pingOutboundConfig в xray/ping_batch.go, XTLS/libXray). Использует
     * тот же buildOutbounds(), что и build(), чтобы fragment/dialerProxy
     * тестировались тем же способом, каким реально подключаются при коннекте
     * — иначе пинг мог бы "успешно" проходить мимо фрагментации, которую
     * реально использует connect().
     */
    fun buildOutboundsOnlyForPing(server: ServerEntity): String =
        JSONObject().put("outbounds", buildOutbounds(server)).toString()

    /** Тег основного outbound'а — нужен снаружи (XrayPingService) для PingBatchItemRequest.outboundTag. */
    const val PING_OUTBOUND_TAG = MAIN_OUTBOUND_TAG

    private fun buildOutbounds(server: ServerEntity): JSONArray {
        val outbounds = JSONArray().put(buildOutbound(server))
        if (server.fragmentEnabled) {
            outbounds.put(buildFragmentOutbound())
        }
        return outbounds
    }

    /**
     * Отдельный freedom-outbound с fragment — цель для dialerProxy основного
     * outbound'а (sockopt.dialerProxy добавляется в buildOutbound() выше,
     * не в buildStreamSettings — см. комментарий там, почему: у SS вообще
     * нет streamSettings по умолчанию). Сам по себе трафик через него не
     * ходит по routing-правилам, только как "прокладка" для исходящего
     * TCP-соединения основного протокола.
     */
    private fun buildFragmentOutbound(): JSONObject {
        val fragment = JSONObject()
            .put("packets", "tlshello")
            .put("length", "100-200")
            .put("interval", "10-20")
        return JSONObject().apply {
            put("tag", FRAGMENT_OUTBOUND_TAG)
            put("protocol", "freedom")
            put("settings", JSONObject().put("fragment", fragment))
        }
    }

    /**
     * Пункт 3 чек-листа ("Маршрутизация"): "direct" — обычный freedom
     * outbound БЕЗ fragment/settings, просто прямое соединение мимо
     * прокси-сервера. Не путать с buildFragmentOutbound() выше — тот тоже
     * "freedom", но с конкретной целью (прокладка для dialerProxy), этот —
     * самостоятельная цель маршрутизации (`RoutingRule.Action.DIRECT`).
     */
    private fun buildDirectOutbound(): JSONObject = JSONObject()
        .put("tag", DIRECT_OUTBOUND_TAG)
        .put("protocol", "freedom")
        .put("settings", JSONObject())

    /**
     * Пункт 3 чек-листа: "block" — blackhole outbound. Схема подтверждена
     * по infra/conf/blackhole.go (XTLS/Xray-core): `response` — опциональное
     * поле (null/отсутствует = тихо закрыть соединение, тип "none" по
     * умолчанию), явно не указываем — минимальная рабочая форма.
     */
    private fun buildBlockOutbound(): JSONObject = JSONObject()
        .put("tag", BLOCK_OUTBOUND_TAG)
        .put("protocol", "blackhole")
        .put("settings", JSONObject())

    /**
     * Пункт 3: top-level `routing` секция. Схема подтверждена по
     * infra/conf/router.go (RouterConfig, XTLS/Xray-core) —
     * `domainStrategy` + `rules[]`, каждое правило — `RoutingRule.
     * toRoutingRuleJson()` (domain-или-ip список + outboundTag). Порядок
     * правил в массиве ЗНАЧИМ для Xray (первое совпадение побеждает) —
     * сохраняем порядок списка как есть, не сортируем и не группируем.
     */
    private fun buildRouting(rules: List<RoutingRule>, domainStrategy: String): JSONObject {
        val rulesArray = JSONArray()
        rules.forEach { rulesArray.put(it.toRoutingRuleJson()) }
        return JSONObject()
            .put("domainStrategy", domainStrategy)
            .put("rules", rulesArray)
    }

    /**
     * port:0 указан намеренно — так выглядит официальный пример в
     * proxy/tun/README.md, хотя сам инбаунд его игнорирует (не слушает
     * порт). name — произвольный тег интерфейса для логов Xray, не имя
     * реального Android-устройства (тем управляет VpnService.Builder).
     */
    private fun buildTunInbound(): JSONObject = JSONObject().apply {
        put("tag", "tun-in")
        put("port", 0)
        put("protocol", "tun")
        put("settings", JSONObject().put("name", "sunflower-tun").put("mtu", 1500))
    }

    /**
     * Пункт 6 чек-листа ("Inbounds"): локальный SOCKS5-прокси. Схема
     * подтверждена по исходнику `infra/conf/socks.go` (SocksServerConfig,
     * XTLS/Xray-core) — поля `auth`/`udp`/`ip`/`userLevel`, top-level
     * `listen`/`port`/`protocol`/`settings`/`tag` — по `InboundDetourConfig`
     * (`infra/conf/xray.go`), тот же top-level паттерн, что уже
     * используется у buildTunInbound() выше.
     *
     * `listen: "127.0.0.1"` — НАМЕРЕННО, не "0.0.0.0": локальный прокси
     * слушает только сам Android-девайс (loopback), не доступен другим
     * устройствам в LAN. Расширение до LAN-доступа (например, для ПК в
     * той же Wi-Fi сети) — сознательно НЕ реализовано в этом проходе: это
     * отдельный вопрос безопасности (прокси без аутентификации, доступный
     * по сети), а не просто смена одной строки.
     *
     * `auth: "noauth"` — без логина/пароля, приемлемо именно потому что
     * слушает только loopback (другое приложение с локальным доступом к
     * loopback-порту устройства и так имеет полный доступ к сети
     * пользователя, аутентификация здесь не добавляет реальной защиты).
     */
    private fun buildSocksInbound(port: Int): JSONObject = JSONObject().apply {
        put("tag", "socks-in")
        put("listen", "127.0.0.1")
        put("port", port)
        put("protocol", "socks")
        put("settings", JSONObject().put("auth", "noauth").put("udp", true))
    }

    private fun buildOutbound(server: ServerEntity): JSONObject = when {
        // Пункт 10 чек-листа: JSON-импорт проносится насквозь без изменений
        // (см. doc-комментарий у ServerEntity.rawOutboundJson — почему не
        // обратный парсинг в структурированные поля). Проверяется ПЕРВЫМ,
        // до protocol-switch — у JSON-импортированных серверов protocol
        // заполнен best-effort только для отображения в списке, не как
        // признак того, какой билдер вызывать.
        server.rawOutboundJson != null -> try {
            JSONObject(server.rawOutboundJson)
        } catch (e: JSONException) {
            // Оба существующих места, вызывающих build() (ServersScreen,
            // BootCompletedReceiver), ловят только IllegalArgumentException
            // — это уже существующий, документированный контракт функции.
            // JSONObject() кидает JSONException, а не IllegalArgumentException
            // — без этого перевода повреждённый вручную вставленный JSON
            // (пункт 10, единственное место, откуда rawOutboundJson вообще
            // может содержать невалидные данные — SubscriptionRepository
            // валидирует при импорте, но JSON мог быть отредактирован в БД
            // или это защитный дубль-контроль) уронил бы приложение
            // необработанным исключением вместо штатной ошибки подключения.
            throw IllegalArgumentException("Invalid raw outbound JSON: ${e.message}")
        }
        server.protocol == "vless" -> buildVless(server)
        server.protocol == "vmess" -> buildVmess(server)
        server.protocol == "trojan" -> buildTrojan(server)
        server.protocol == "ss" -> buildShadowsocks(server)
        // XrayConfigBuilder — object без DI (никакого @Inject constructor,
        // Context недоступен без Hilt EntryPoint-обхода). Это исключение —
        // программная ошибка (нераспознанный протокол в записи БД, крайне
        // маловероятно на практике), не пользовательский UI-текст: сейчас
        // единственный потребитель — Log.e() в ServersScreen/
        // BootCompletedReceiver, то есть только logcat/AppLogger. Оставляю
        // литералом на английском (не через strings.xml) — разработческая
        // диагностика важнее, чем формальная локализация невидимого
        // пользователю сообщения ценой обхода архитектуры object'а.
        else -> throw IllegalArgumentException("Unknown protocol: ${server.protocol}")
    }.apply {
        // Тег на ЛЮБОМ протоколе — нужен и для dialerProxy (fragment
        // указывает "куда" через sockopt, а на нашего тега извне никто
        // не ссылается), и для pingBatch.outboundTag (см. PING_OUTBOUND_TAG).
        put("tag", MAIN_OUTBOUND_TAG)
        if (server.fragmentEnabled) {
            // Классический Shadowsocks не строит streamSettings вообще
            // (buildShadowsocks намеренно без TLS-обёртки) — sockopt.dialerProxy
            // живёт именно в streamSettings, поэтому для SS с включённым
            // fragment создаём минимальный streamSettings только ради sockopt,
            // не трогая security/network (их там просто нет и не нужно).
            val stream = optJSONObject("streamSettings") ?: JSONObject().also { put("streamSettings", it) }
            val sockopt = stream.optJSONObject("sockopt") ?: JSONObject().also { stream.put("sockopt", it) }
            sockopt.put("dialerProxy", FRAGMENT_OUTBOUND_TAG)
        }
    }

    private fun buildVless(server: ServerEntity): JSONObject {
        val settings = JSONObject()
            .put("address", server.host)
            .put("port", server.port)
            .put("id", server.uuid)
            .put("encryption", "none")
        server.flow?.let { settings.put("flow", it) }
        return JSONObject().apply {
            put("protocol", "vless")
            put("settings", settings)
            put("streamSettings", buildStreamSettings(server))
        }
    }

    private fun buildVmess(server: ServerEntity): JSONObject {
        val settings = JSONObject()
            .put("address", server.host)
            .put("port", server.port)
            .put("id", server.uuid)
            .put("security", "auto")
        return JSONObject().apply {
            put("protocol", "vmess")
            put("settings", settings)
            put("streamSettings", buildStreamSettings(server))
        }
    }

    private fun buildTrojan(server: ServerEntity): JSONObject {
        val settings = JSONObject()
            .put("address", server.host)
            .put("port", server.port)
            .put("password", server.password)
        return JSONObject().apply {
            put("protocol", "trojan")
            put("settings", settings)
            put("streamSettings", buildStreamSettings(server, defaultSecurity = "tls"))
        }
    }

    private fun buildShadowsocks(server: ServerEntity): JSONObject {
        val settings = JSONObject()
            .put("address", server.host)
            .put("port", server.port)
            .put("method", server.method)
            .put("password", server.password)
        return JSONObject().apply {
            put("protocol", "shadowsocks")
            put("settings", settings)
            // Классический Shadowsocks обычно без streamSettings TLS поверх
            // себя — шифрование уже на уровне самого протокола.
        }
    }

    private fun buildStreamSettings(server: ServerEntity, defaultSecurity: String? = null): JSONObject {
        val network = server.network?.takeIf { it.isNotBlank() } ?: "tcp"
        val security = server.security?.takeIf { it.isNotBlank() } ?: defaultSecurity ?: "none"

        val stream = JSONObject().put("network", network).put("security", security)

        if (security == "tls") {
            stream.put(
                "tlsSettings",
                JSONObject().apply {
                    server.sni?.let { put("serverName", it) }
                    server.fingerprint?.let { put("fingerprint", it) }
                },
            )
        }
        if (security == "reality") {
            stream.put(
                "realitySettings",
                JSONObject().apply {
                    put("show", false)
                    server.fingerprint?.let { put("fingerprint", it) }
                    server.sni?.let { put("serverName", it) }
                    server.publicKey?.let { put("publicKey", it) }
                    server.shortId?.let { put("shortId", it) }
                },
            )
        }
        if (network == "ws") {
            stream.put(
                "wsSettings",
                JSONObject().apply {
                    server.path?.let { put("path", it) }
                    server.headerHost?.let { put("headers", JSONObject().put("Host", it)) }
                },
            )
        }
        return stream
    }
}
