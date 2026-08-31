package com.sunflower.utilityproxy.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Все protocol-специфичные поля держим опциональными в одной таблице —
 * параметров у каждого протокола немного, а зоопарк из четырёх сабклассов
 * усложнил бы Room-связи без реальной выгоды. Источник полей — ParsedServer
 * в parsing/ (что распознал конкретный парсер, то здесь и оказывается).
 */
@Entity(
    tableName = "servers",
    foreignKeys = [
        ForeignKey(
            entity = SubscriptionEntity::class,
            parentColumns = ["id"],
            childColumns = ["subscriptionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("subscriptionId")],
)
data class ServerEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val subscriptionId: Long?, // null = добавлен вручную (Local, не Subscription)
    val name: String,
    val protocol: String, // "vless" | "vmess" | "trojan" | "ss"
    val host: String,
    val port: Int,
    val uuid: String? = null,
    val password: String? = null,
    val method: String? = null,
    val alterId: Int? = null,
    val security: String? = null,
    val network: String? = null,
    val sni: String? = null,
    val fingerprint: String? = null,
    val publicKey: String? = null,
    val shortId: String? = null,
    val flow: String? = null,
    val path: String? = null,
    val headerHost: String? = null,
    val rawUri: String, // для JSON-импорта (пункт 10) сюда кладётся сам вставленный JSON-текст, не URI — поле переиспользовано как "исходный текст импорта", см. rawOutboundJson ниже
    val isFavorite: Boolean = false,
    val isReadOnly: Boolean = false, // true, если subscription.hideServerSettings
    val lastPingMs: Long? = null, // null = ещё не проверялся; см. TunnelManager.canRunBulkPingTest
    val fragmentEnabled: Boolean = false, // см. XrayConfigBuilder — freedom-outbound с fragment + sockopt.dialerProxy
    /**
     * Пункт 10 чек-листа ("JSON-вкладка"): когда не null, XrayConfigBuilder
     * использует этот JSON КАК ЕСТЬ вместо сборки outbound'а из
     * protocol-специфичных полей выше (uuid/password/security/...).
     * Осознанное архитектурное решение: обратный парсинг произвольного
     * Xray outbound JSON (с любыми exotic stream-настройками, которых нет
     * в структурированной форме) в наши структурированные поля — с
     * потерями и хрупко для многих реальных конфигов (разные протоколы
     * по-разному вкладывают host/port: vless/vmess — vnext[].address,
     * trojan/ss — servers[].address). Вместо этого просто проносим JSON
     * насквозь без изменений — единственное, что XrayConfigBuilder всё
     * равно добавляет поверх — tag и sockopt.dialerProxy (fragment), они
     * не зависят от протокола. protocol/host/port выше при JSON-импорте
     * заполняются best-effort (для отображения в списке серверов), но НЕ
     * используются при реальном подключении, если rawOutboundJson задан.
     */
    val rawOutboundJson: String? = null,
)
