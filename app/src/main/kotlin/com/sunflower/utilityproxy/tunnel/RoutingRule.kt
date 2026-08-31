package com.sunflower.utilityproxy.tunnel

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Пункт 3 чек-листа ("Маршрутизация"). `match` — сырое значение по схеме
 * Xray (`infra/conf/router.go` + `common/geodata/rule_parser.go`,
 * XTLS/Xray-core, сверено по исходнику, не угадано):
 *  - для DOMAIN — можно использовать префиксы `domain:`/`full:`/
 *    `regexp:`/`keyword:`/`dotless:` (без префикса — substring-совпадение
 *    по умолчанию, `geodata.Domain_Substr`);
 *  - для IP — CIDR (`1.2.3.0/24`) или одиночный IP.
 *
 * `geosite:`/`geoip:` НАМЕРЕННО не поддерживаются как рекомендуемый
 * вариант (хотя технически, если пользователь наберёт такую строку сам,
 * приложение её не отклонит на этом уровне) — они требуют внешних
 * `geosite.dat`/`geoip.dat` файлов, которых нигде в проекте нет и негде
 * взять без отдельного механизма загрузки/обновления. Использование
 * `geosite:`/`geoip:` без этих файлов either не пройдёт валидацию самого
 * Xray при `runXray`, либо (в лучшем случае) ничего не заматчит — честно
 * не заявляем это как рабочую функциональность.
 */
data class RoutingRule(
    val matchType: MatchType,
    val match: String,
    val action: Action,
) {
    enum class MatchType { DOMAIN, IP }

    enum class Action(val outboundTag: String) {
        // PROXY ссылается на ТОТ ЖЕ тег, что и основной outbound сервера
        // (XrayConfigBuilder.PING_OUTBOUND_TAG = "proxy") — не отдельная
        // строка "на удачу", единственный источник истины для этого тега.
        PROXY(XrayConfigBuilder.PING_OUTBOUND_TAG),
        DIRECT(XrayConfigBuilder.DIRECT_OUTBOUND_TAG),
        BLOCK(XrayConfigBuilder.BLOCK_OUTBOUND_TAG),
    }

    /** Один объект `rules[]` в `routing`-секции Xray-конфига — см. doc-комментарий класса про схему полей. */
    fun toRoutingRuleJson(): JSONObject = JSONObject().apply {
        put(if (matchType == MatchType.DOMAIN) "domain" else "ip", JSONArray().put(match))
        put("outboundTag", action.outboundTag)
    }

    companion object {
        /** Собственный формат хранения (НЕ Xray-схема) — для DataStore, обратимый round-trip. */
        fun listToJsonString(rules: List<RoutingRule>): String {
            val array = JSONArray()
            rules.forEach { rule ->
                array.put(
                    JSONObject()
                        .put("matchType", rule.matchType.name)
                        .put("match", rule.match)
                        .put("action", rule.action.name),
                )
            }
            return array.toString()
        }

        /** Повреждённые/нераспознанные записи молча пропускаются, а не роняют весь список — одна битая запись не должна ломать остальные валидные правила. */
        fun listFromJsonString(json: String): List<RoutingRule> {
            if (json.isBlank()) return emptyList()
            return try {
                val array = JSONArray(json)
                (0 until array.length()).mapNotNull { i ->
                    val obj = array.optJSONObject(i) ?: return@mapNotNull null
                    val matchType = runCatching { MatchType.valueOf(obj.optString("matchType")) }.getOrNull()
                        ?: return@mapNotNull null
                    val action = runCatching { Action.valueOf(obj.optString("action")) }.getOrNull()
                        ?: return@mapNotNull null
                    val match = obj.optString("match").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    RoutingRule(matchType, match, action)
                }
            } catch (e: JSONException) {
                emptyList()
            }
        }
    }
}
