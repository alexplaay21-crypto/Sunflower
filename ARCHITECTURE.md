# Архитектура — Sunflower Utility Proxy

## Модуль

Один Gradle-модуль `:app`, разделение по пакетам (`ui`, `domain`, `data`,
`tunnel`, `network`, `parsing`). Мульти-модульность даёт выигрыш на
большой команде/кэшах CI; для соло-разработки с телефона она только
усложнит и без того нетривиальный GitHub Actions. Разбить на модули
можно позже, если сборка станет медленной.

## Слои

- **UI** — Compose + Compose Navigation (добавится вместе с первым
  вторым экраном), дизайн-система Liquid Glass отдельным пакетом
  `ui/theme`. Сейчас в `ui/theme` — переходная тёмная палитра, не
  финальный Liquid Glass (см. PART 37-40 промта).
- **ViewModel** — Main/Servers/Subscriptions/Settings, состояние через
  `StateFlow<UiState>`. `MainViewModel` уже есть и работает end-to-end.
- **Domain** — тонкие use-case'ы (ImportSubscription, UpdateSubscription,
  TestServer, ConnectTunnel), чтобы бизнес-логика не жила в ViewModel и
  была тестируемой. Появятся вместе с первым реальным источником данных.
- **Data** — Repository поверх:
  - **Room** — `Subscription (1) → (N) Server`: это реляционные данные
    (фильтры, избранное, атомарная замена серверов при обновлении
    подписки). Версия 2.8.0 подтверждена, зависимость пока не подключена.
  - **DataStore (Preferences)** — скаляры: тема, killSwitch, allowLan,
    автоподключение и т.п.
  - **Android Keystore** — секреты, в первую очередь под `age.secretKey`,
    если эта фича вообще будет реализуема (см. «Неподтверждено» ниже).
- **Network** — OkHttp, `SubscriptionRemoteDataSource` (GET, опциональный
  `Cookie: hwid=`, `allowInsecure` только на конкретный запрос).
- **Tunnel** — `SunflowerVpnService : VpnService` + интерфейс
  `TunnelEngine` + `XrayTunnelEngine` (реализация поверх libXray) +
  `TunnelManager` как единственный источник истины о состоянии
  (`StateFlow<TunnelState>`). **Обязан быть строгим синглтоном** — см.
  находку про libXray ниже.
- **Background** — WorkManager (2.10.4) для автообновления подписок,
  `BootCompletedReceiver` под флагом настройки.
- **Widget** — Glance (Compose-based, не классический RemoteViews).
- **DI** — Hilt 2.59.2 + KSP 2.3.11 (не kapt — с AGP 9 kapt несовместим
  со встроенным Kotlin, см. ниже).

## Ключевая находка: AGP 9 меняет сборку Kotlin-проектов

Начиная с AGP 9.0 поддержка Kotlin **встроена в AGP** и включена по
умолчанию — плагин `org.jetbrains.kotlin.android` для Android-приложения
больше не применяется вообще. Это не мелочь: любой туториал или ответ
другой модели, обученной до этого изменения, покажет старую (уже
несовместимую) схему `plugins { id("org.jetbrains.kotlin.android") }`.
Источник: https://developer.android.com/build/migrate-to-built-in-kotlin

Что из этого следует для наших файлов:
- В `app/build.gradle.kts` **нет** строки про `kotlin-android` — Kotlin
  компилируется сам по себе через AGP.
- Compose compiler plugin (`org.jetbrains.kotlin.plugin.compose`) — это
  **отдельный** плагин, built-in Kotlin его не заменяет, поэтому он
  по-прежнему явно подключён.
- Для аннотаций (Hilt) используется KSP, а не kapt: kapt несовместим со
  встроенным Kotlin, официальная рекомендация — миграция на KSP.
- Явный блок `kotlin { compilerOptions { ... } }` не нужен, пока не
  требуется что-то нестандартное — jvmTarget по умолчанию берётся из
  `android.compileOptions.targetCompatibility`.

## TUN: подтверждено по исходнику tun-инбаунда (не по пересказу через libXray)

Предыдущая версия этого файла ошибочно предполагала, что fd пишется в
JSON-конфиг как `env.xray.tun.fd`. Проверка именно
`github.com/XTLS/Xray-core/blob/main/proxy/tun/README.md` и
`xtls.github.io/en/config/inbounds/tun.html` (официальные источники,
не пересказ) показала другое:

1. **`inbounds` обязан содержать объект с `"protocol": "tun"`.** Это
   настоящий, задокументированный inbound Xray-core, не выдумка.
2. **Сам TUN fd передаётся НЕ через JSON**, а как настоящая переменная
   окружения процесса — `XRAY_TUN_FD` (или её алиас `xray.tun.fd`, оба
   варианта равнозначны). Источник — дословно: *"Set the environment
   variable xray.tun.fd (or XRAY_TUN_FD) to the fd number before
   starting Xray. This can be done from Kotlin/Java..."*. На Android это
   делается через `android.system.Os.setenv(...)` — стандартный,
   стабильный с API 21 Android API, тонкая обёртка над POSIX `setenv(3)`;
   т.к. Go-библиотека грузится в тот же процесс приложения, окружение ей
   видно. Реализовано в `XrayTunnelEngine.start()`, прямо перед вызовом
   `runXray`.
3. **Routing:** tun-inbound — низкоуровневый пакетный ридер, пакеты идут
   через встроенный userspace network stack Xray-core и дальше через
   обычную систему routing, как с любым другим инбаундом
   (core-tutorial.argsment.com/xray/tun: *"packets are decoded by a
   minimal in-process network stack and dispatched to outbounds"*). При
   одном outbound и без явного блока `"routing"` весь трафик по умолчанию
   идёт на единственный outbound — доп. правила не нужны для MVP с одним
   сервером.
4. `gateway`/`dns`/`autoSystemRoutingTable` в settings tun-инбаунда — это
   для Linux/Windows/macOS, где Xray сам поднимает интерфейс. На Android
   адресацию и маршруты уже делает `VpnService.Builder`
   (`SunflowerVpnService.establishTunnel`), поэтому в JSON их нет.

### Итоговый рабочий конфиг (пример для VLESS+Reality)

Ровно то, что генерирует `XrayConfigBuilder.build()`. Все четыре
протокола (vless/vmess/trojan/shadowsocks) используют плоскую форму
`settings` — проверено по официальной странице каждого протокола
отдельно (см. doc-комментарий в файле), а не по аналогии друг с другом:

```json
{
  "log": { "loglevel": "warning" },
  "inbounds": [
    {
      "tag": "tun-in",
      "port": 0,
      "protocol": "tun",
      "settings": { "name": "sunflower-tun", "mtu": 1500 }
    }
  ],
  "outbounds": [
    {
      "protocol": "vless",
      "settings": {
        "address": "example.com",
        "port": 443,
        "id": "UUID",
        "encryption": "none",
        "flow": "xtls-rprx-vision"
      },
      "streamSettings": {
        "network": "tcp",
        "security": "reality",
        "realitySettings": {
          "show": false,
          "fingerprint": "chrome",
          "serverName": "example.com",
          "publicKey": "PUBLIC_KEY",
          "shortId": "SHORT_ID"
        }
      }
    }
  ]
}
```

А переменная окружения `XRAY_TUN_FD` ставится отдельно, кодом, до
вызова `runXray` — она не часть этого JSON.

### КРИТИЧНО: protect(fd) / DialerController — было упущено, теперь исправлено

При full-tunnel маршруте (`addRoute("0.0.0.0", 0)` в
`SunflowerVpnService.establishTunnel`) исходящее TCP/UDP-соединение
самого Xray к настоящему VPN-серверу физически попадает под тот же
маршрут и уходит обратно в TUN — классическое зацикливание VPN-трафика
на себя. `Xray-core`/`libXray` не решают это автоматически: приложение
обязано зарегистрировать `VpnService.protect(fd)` как
`DialerController` ДО первого запуска Xray. Источник —
`android_wrapper.go` (build-тег `android`) в `XTLS/libXray`:

```go
func RegisterDialerController(controller DialerController) {
    c.RegisterDialerController(func(fd uintptr) bool {
        return controller.ProtectFd(int(fd))
    })
}
```

и `controller/dialer_android.go`, который оборачивает это в
`xinternet.RegisterDialerController` — используется Xray-core перед
каждым исходящим `Dial`. Это ОТДЕЛЬНАЯ от `Invoke()` JSON-точка входа
(не завёрнута в apiVersion/method/payload), поэтому в
`LibXrayBridge.kt` для неё отдельный метод —
`registerDialerController(protect)` / `registerDialerControllerBinding(...)`.

**До этого прохода такой регистрации в проекте не было вообще** —
ни в `LibXrayBridge`, ни в `XrayTunnelEngine`, ни в `SunflowerVpnService`.
Это означало бы, что даже полностью собранный AAR и верно вызванный
`runXray` не дали бы реального трафика: пакеты крутились бы между TUN и
самим Xray бесконечно. Исправлено:

- `LibXrayBridge.registerDialerController(protect: (Int) -> Boolean)` —
  новый метод, зеркалит структуру `callGeneratedBinding` (честно
  бросает исключение, пока AAR не подключён).
- `TunnelEngine.start()` теперь принимает `protect` третьим параметром
  и `XrayTunnelEngine.start()` вызывает
  `bridge.registerDialerController(protect)` ДО `bridge.invoke("runXray", ...)`.
- `TunnelManager.connect()` прокидывает `protect` дальше.
- `SunflowerVpnService.onStartCommand()` передаёт `::protect`
  (собственный метод `VpnService`).

Это ЕЩЁ НЕ живой E2E-тест — сама передача callback'а логически
правильна и структурно на месте, но реального прохождения пакета через
protect() до появления AAR проверить нельзя (см. таблицу статусов ниже).

### Что из этого всё ещё не проверено

- Сам `.aar` не собран (см. build-libxray-aar.yml) — без него всё
  вышеописанное нельзя проверить живым запуском.
- `android.system.Os.setenv` — стандартный Android API, но именно эта
  связка (Os.setenv → видимость в загруженной через JNI Go-библиотеке)
  не проверена живым тестом, только логически обоснована.
- `registerDialerController`/`protect(fd)` — структурно подключено
  (см. раздел выше), но само поведение `xinternet.RegisterDialerController`
  внутри Xray-core (что он реально вызывается перед КАЖДЫМ Dial, а не
  только некоторыми) проверено чтением исходника `controller/dialer_android.go`,
  а не живым тестом с перехватом трафика.
- Точное имя сгенерированного gomobile Kotlin/Java класса и интерфейса
  `DialerController` (метод может называться `protectFd` или иначе —
  gomobile конвенции лоуеркейсят по-разному в зависимости от версии) —
  принципиально нельзя узнать без реальной сборки AAR, см.
  `LibXrayBridge.kt` и инструкцию активации в `app/libs/README.md`.
- Trojan/VMess outbound (см. выше) — теперь тоже проверены по
  официальным страницам (не по устоявшемуся паттерну, как раньше).

## Fragment / Noise: подтверждено И теперь подключено (пункт 8 чек-листа)

Проверил `xtls.github.io/en/config/outbounds/freedom.html` и исходник
(`infra/conf`, `FreedomConfig` в pkg.go.dev) — `fragment`/`noises`
оказались полями **отдельного `"freedom"`-outbound**, а не свойством
самого VLESS/Trojan/VMess outbound:

```json
{
  "protocol": "freedom",
  "settings": {
    "fragment": { "packets": "tlshello", "length": "100-200", "interval": "10-20" },
    "noises": [ { "type": "base64", "packet": "...", "delay": "10-16" } ]
  }
}
```

dialerProxy-связка ПОДКЛЮЧЕНА: `XrayConfigBuilder.build()` при
`ServerEntity.fragmentEnabled == true` добавляет второй outbound с тегом
`fragment-out` и `settings.fragment`, а основной outbound получает
`streamSettings.sockopt.dialerProxy = "fragment-out"` — так, чтобы
исходящее TCP-соединение основного протокола реально проходило через
фрагментацию. Работает для всех 4 протоколов, включая Shadowsocks
(у него по умолчанию вообще нет `streamSettings` — для него он теперь
создаётся минимальным, только ради `sockopt`, когда `fragmentEnabled`).
Покрыто unit-тестами (`XrayConfigBuilderTest`, JVM/Robolectric, без
реального Xray) — но это НЕ живой тест: он проверяет форму JSON, а не
что Xray-core реально фрагментирует пакеты на этом конфиге. `Noise`
(`noises[]`) НЕ реализован — только `fragment`, это меньшее из двух
подтверждённых полей `FreedomConfig`, `noises` осталась заготовкой на
будущее.

**Всё ещё нет:** тумблера "Использовать фрагментирование" в UI
настроек сервера — поле `fragmentEnabled` в БД есть и код его
обрабатывает, но включить его сейчас можно только напрямую в БД, не из
приложения. Это отдельная, небольшая, но пока не сделанная задача.

## Реальные ошибки компиляции из GitHub Actions (v0.21) — исправлены

Пользователь прислал реальный лог ошибок сборки. Все три исправлены
после проверки через веб-поиск (не угадыванием):

1. **`SunflowerWidget(...).updateAll(this@SunflowerApp)` —
   `Unresolved reference 'updateAll'`.** `updateAll(context)` — это
   ОФИЦИАЛЬНАЯ extension-функция из `androidx.glance.appwidget`
   (подтверждено developer.android.com), а не метод класса. Не хватало
   `import androidx.glance.appwidget.updateAll` — добавлено, вызов не
   переписывался.
2. **`import androidx.glance.appwidget.components.Button` —
   `Unresolved reference 'Button'`.** Подтверждено тремя независимыми
   источниками (включая официальный codelab): базовый `Button` в Glance
   живёт в `androidx.glance.Button`, пакет `.components` (откуда
   реально берутся `Scaffold`/`TitleBar`) в версии 1.1.1 его не
   содержит — появился в более поздних релизах Glance. Импорт исправлен.
3. **`Icons.Filled.StarBorder` — `Unresolved reference 'StarBorder'`.**
   Подтверждено: этой иконки действительно нет в `material-icons-core`.
   Добавлена `material-icons-extended` (без явной версии — подхватывается
   из уже подключённого `compose-bom`, как и `core`).

Заодно найдена и исправлена собственная ошибка при добавлении
комментария в `libs.versions.toml`: `//` вместо `#` (TOML использует
`#` для комментариев) — сломало бы парсинг всего version catalog.
Проверено настоящим TOML-парсером (`tomllib`) после исправления.

После этого проведён полный аудит кода виджета (единственного места,
которое реально ни разу не компилировалось до этого момента) построчно
против официальной документации — `android:exported`, meta-data
provider, `@AndroidEntryPoint`+`@Inject`, `EntryPointAccessors`,
сигнатура `onAction()` — всё оказалось уже правильным.

## Kill Switch / Allow LAN (пункт 2 чек-листа) — были заглушками, теперь enforced

До этого прохода `SettingsRepository.killSwitch`/`allowLan` были ровно тем
самым "красивым переключателем, который не работает" (пункт 85 промта
прямо предостерегает от этого) — DataStore хранил значение, UI его
показывал, но `SunflowerVpnService` нигде их не читал.

- **Allow LAN**: вместо `addRoute("0.0.0.0", 0)` — 45 более узких
  маршрутов, покрывающих весь IPv4 КРОМЕ RFC1918 (10/8, 172.16/12,
  192.168/16), link-local (169.254/16) и loopback (127/8). Список
  посчитан программно (`ipaddress.address_exclude()` в Python, не
  подобран по памяти) и сверен построчно с кодом в `SunflowerVpnService`
  перед вставкой — см. комментарий у `ALLOW_LAN_ROUTES`.
- **Kill Switch**: если `TunnelManager.connect()` заканчивается
  `TunnelState.Error` (в частности — потому что libXray ещё не
  подключён к AAR, это будет происходить постоянно до появления
  реального `.aar`), при `killSwitch=true` TUN-интерфейс НЕ закрывается
  и сервис НЕ останавливается — трафик продолжает уходить в TUN, откуда
  никуда не читается, то есть реально блокируется, а не тихо идёт в
  обход через обычный интернет. При `killSwitch=false` — старое
  поведение (закрыть TUN, остановить сервис, дать трафику идти напрямую).
- **Честно ограничено**: это app-level килл-свитч — работает, только
  пока жив сам процесс/сервис. В Settings добавлена кнопка-ссылка на
  системные `Settings.ACTION_VPN_SETTINGS` (Always-on VPN + "Block
  connections without VPN") — единственный способ получить гарантию на
  уровне ОС, а его может включить только сам пользователь, приложение
  не может сделать это программно.
- **Не проверено живьём**: сам факт того, что Xray-соединение
  действительно попадает в "Error", а не зависает в "Connecting"
  навечно при обрыве связи — логически должно работать (TunnelManager
  уже обрабатывает Failure от bridge.invoke), но живого теста обрыва
  сети во время активного соединения не было (и не может быть, пока нет
  рабочего AAR).

## Маршрутизация (пункт 3 чек-листа) — реализовано

Схема `routing`/`rules` подтверждена по исходнику
(`infra/conf/router.go` + `common/geodata/rule_parser.go`,
XTLS/Xray-core) — не угадана по аналогии.

- `RoutingRule` (новый файл) — `matchType` (DOMAIN/IP) + `match` (сырая
  строка по схеме Xray: `domain:`/`full:`/`regexp:`/`keyword:`/`dotless:`
  для доменов, CIDR/IP для IP) + `action` (PROXY/DIRECT/BLOCK). Хранится
  в DataStore как СОБСТВЕННЫЙ JSON-формат (`listToJsonString`/
  `listFromJsonString`), не как Xray-схема напрямую — так внутренний
  формат хранения можно менять, не трогая уже сохранённые пользователем
  правила. Реальная Xray-схема строится отдельно, только на этапе
  `connect()` (`XrayConfigBuilder.buildRouting`).
- `geosite:`/`geoip:` НЕ поддерживаются как рекомендуемый вариант —
  требуют внешних `geosite.dat`/`geoip.dat`, которых нигде в проекте нет
  и негде взять без отдельного механизма загрузки/обновления. Честно
  задокументировано в коде, не скрыто.
- `XrayConfigBuilder.build()` — два новых необязательных параметра
  (`routingRules`, `domainStrategy`), source-совместимо: `build(server)`
  без изменений работает как раньше. `direct`/`block` outbounds
  добавляются в итоговый JSON ТОЛЬКО когда правила реально на них
  ссылаются — не добавляем неиспользуемые outbound'ы "на всякий случай".
  `buildOutboundsOnlyForPing()` (пинг) не затронут вообще — у pingBatch
  своя, не связанная с routing-секцией Xray, логика выбора outbound'а.
- `RoutingRulesScreen`/`RoutingRulesViewModel` — список правил (порядок
  значим для Xray, первое совпадение побеждает — есть move up/down, не
  drag-n-drop), форма добавления, выбор `domainStrategy`.
- Три вызывающих места (`ServersViewModel`, `BootCompletedReceiver`,
  `WidgetToggleAction`) обновлены синхронно с пунктом 6 (localProxyPort)
  — `ServersViewModel` объединяет оба снимка настроек в один
  `BuildOptions` через `combine()` четырёх Flow.
- Покрыто unit-тестами (`XrayConfigBuilderTest`) — форма JSON
  routing-секции, порядок правил, direct/block outbounds появляются
  только когда нужны, domainStrategy передаётся насквозь, round-trip
  сериализации `RoutingRule`, устойчивость `listFromJsonString` к
  повреждённым/пустым/невалидным данным (не крашится).

**Не проверено живьём** — как и всё остальное на пути `connect()`, ждёт
AAR.

## Локальный SOCKS5-прокси / Inbounds (пункт 6 чек-листа) — реализовано

Раньше единственным inbound'ом был `tun` (сам VPN-туннель). Теперь
второй, независимый inbound — локальный SOCKS5-прокси на 127.0.0.1, для
приложений/инструментов на этом же устройстве, которым нужен обычный
SOCKS5 (не VPN per se). Схема подтверждена по исходнику
`infra/conf/socks.go`/`infra/conf/xray.go` (XTLS/Xray-core), не угадана
по аналогии с другими JSON-схемами.

- `SettingsRepository.localProxyEnabled`/`localProxyPort` (DataStore) —
  по умолчанию выключено, порт по умолчанию 10808 (распространённое
  значение у похожих клиентов, не привязан к стандарту).
- `XrayConfigBuilder.build(server, localProxyPort: Int? = null)` —
  новый необязательный параметр, source-совместимый: все существующие
  вызовы `build(server)` без изменений продолжают работать (default
  `null` = поведение как раньше, только tun-inbound).
- **`listen: "127.0.0.1"`, НЕ `"0.0.0.0"`** — осознанное решение
  безопасности, задокументировано прямо в коде: прокси доступен только
  самому устройству, не LAN. Расширение до LAN-доступа сознательно НЕ
  реализовано — это отдельный вопрос (прокси без аутентификации,
  доступный по сети), не просто смена одной строки.
- `SettingsScreen` — отдельная секция "Local proxy" (не внутри "VPN
  Settings" — прокси не требует активного VPN-подключения, это
  концептуально другая настройка). Валидация порта (1024-65535) — ДО
  записи в DataStore, а не после.
- Три вызывающих места (`ServersViewModel`, `BootCompletedReceiver`,
  `WidgetToggleAction`) обновлены читать настройку и передавать порт.
  `ServersViewModel.buildConfigFor()` — не suspend (вызывается из onClick
  в Compose), поэтому читает последний известный снимок настройки через
  `StateFlow.value`, а не `.first()` напрямую — тот же паттерн, что уже
  использует `TunnelManager.canRunBulkPingTest()`.
- Покрыто unit-тестами (`XrayConfigBuilderTest`) — форма JSON второго
  inbound'а, порядок (`tun` всегда первый), listen/port/auth поля.

**Не проверено живьём** — как и всё остальное на пути `connect()`, ждёт
AAR. Живой тест "подключиться внешним SOCKS5-клиентом к 127.0.0.1:10808
и получить трафик через прокси" не проводился ни разу.

## Прокси для выбранных приложений (пункт 4 чек-листа) — реализовано

Раньше не было вообще ничего — ни поля в настройках, ни экрана. Теперь:

- `SettingsRepository.perAppProxyEnabled`/`perAppProxyPackages` (DataStore,
  `stringSetPreferencesKey`) — по умолчанию выключено/пусто, full-tunnel
  как раньше.
- `SunflowerVpnService.establishTunnel()` вызывает
  `Builder.addAllowedApplication(pkg)` для каждого выбранного пакета —
  ALLOW-LIST режим (не exclude-list): проще и предсказуемее для типичного
  сценария "проксировать только эти 2-3 приложения". Если пакет с
  момента выбора удалён — `PackageManager.NameNotFoundException`
  перехватывается и пропускается, не роняя весь тоннель.
- `AppSelectionScreen`/`AppSelectionViewModel` — список ТОЛЬКО
  launchable-приложений (`getLaunchIntentForPackage() != null`), не всех
  установленных пакетов (незачем показывать фоновые системные сервисы).
- **Важная деталь Android 11+:** `PackageManager.getInstalledApplications()`
  без `<queries>` в манифесте тихо вернул бы отфильтрованный список — без
  ошибки, просто неполный. Добавлен `<queries><intent action=MAIN>>`
  (подтверждено официально: developer.android.com/training/
  package-visibility) — делает видимыми именно launchable-приложения,
  без запроса `QUERY_ALL_PACKAGES` (ограниченное, чувствительное для
  Google Play разрешение, не нужное для этого сценария).
- Если фича включена, но список выбранных пуст — VPN всё равно
  маршрутизирует все приложения (Android: ноль вызовов
  `addAllowedApplication` = full-tunnel по умолчанию). Это осознанное
  поведение (лучше явный full-tunnel, чем тоннель, через который в итоге
  не идёт вообще ничего), задокументировано и в UI (текст-предупреждение
  в `AppSelectionScreen` меняется на error-цвет в этом состоянии).

**Не реализовано:** иконки приложений в списке (только имя + package
name) — сознательно, чтобы не тащить Drawable→Bitmap конвертацию ради
некритичного визуального улучшения. Режим "все, кроме выбранных"
(`addDisallowedApplication`) тоже не реализован — только "только
выбранные" (`addAllowedApplication`), как более частый сценарий для
VPN-приложения. Не проверено живым запуском — как и весь остальной путь
через `SunflowerVpnService`, ждёт AAR.

## Ping / "Тест всех" (пункты 5, 13 чек-листа) — реализовано

Раньше `LibXrayBridge.invoke("pingBatch", ...)` был описан в протоколе,
но ни разу не вызывался из кода — ни ViewModel, ни UI. Теперь:

- `XrayPingService` (новый файл, `tunnel/`) вызывает `pingBatch` по
  протоколу, сверенному дословно с `invoke_model.go`/`xray/ping_batch.go`
  в этой сессии: payload `{"configs":[{"xrayJson","outboundTag"}],
  "timeout","url"}`, ответ `{"results":[{"success","delay","error"}]}`,
  результаты по ИНДЕКСУ, не по id/тегу. Учитывает жёсткий лимит апстрима
  `maxPingBatchConfigs = 5` — бьёт список серверов на чанки по 5.
- Использует `XrayConfigBuilder.buildOutboundsOnlyForPing()` — тот же
  путь построения outbound'ов (включая fragment/dialerProxy, если
  включён), что и `connect()`, чтобы пинг не проверял "облегчённую"
  версию конфига, отличную от той, что реально используется при
  подключении.
- `ServersViewModel.pingServer()` / `pingAllServers()` — точечный пинг
  одного сервера и массовый; `pingAllServers()` уважает
  `TunnelManager.canRunBulkPingTest()` (не даёт стартовать тест поверх
  активного подключения — общее Xray-состояние процесса, см. ниже).
  Результат пишется в `ServerEntity.lastPingMs` через `ServerDao.updateLastPing`.
- `ServersScreen` — кнопка "Тест всех" в топ-баре (задизейблена во время
  подключения/самого коннекта или пока сам тест уже идёт) и точечная
  кнопка пинга на каждой строке сервера с индикатором загрузки и
  отображением последнего результата (`мс` / "Недоступен" /
  "Не проверялся").
- **Важная деталь:** неуспешный пинг пишет сентинел `-1`, а не `null` —
  `null` в `lastPingMs` зарезервирован строго за "ещё ни разу не
  проверялся" (значение по умолчанию в `ServerEntity`). Если бы оба
  случая писали `null`, UI не мог бы отличить "не проверяли" от
  "проверили, недоступен" после первой же неудачи.

**Не проверено живьём** (как и всё, что зависит от AAR): сам вызов
`bridge.invoke("pingBatch", ...)` сейчас гарантированно возвращает
`LibXrayResult.Failure` (см. `LibXrayBridge.callGeneratedBinding`), так
что вся цепочка отработает как "все сервера недоступны" — это ожидаемо
и корректно (честная ошибка, не тихая заглушка с фальшивыми цифрами),
но живого измерения задержки до реального сервера в проекте пока не
было ни разу.

## Что подтвердилось по libXray

Первая проверка (по README и списку Go-функций) привела к неверному
предположению, что каждый метод — отдельная функция вроде
`LibXray.runXray(config)`. Полная документация пакета
(pkg.go.dev/github.com/xtls/libxray, invoke.go / invoke_model.go)
показала другую картину. **В этом проходе обнаружено и исправлено, что
предыдущая переработка `LibXrayBridge`/`XrayTunnelEngine` под этот
протокол сама содержала три реальные ошибки** (см. ниже, помечено
ИСПРАВЛЕНО) — они были бы отказом или зацикливанием трафика даже с
полностью рабочим AAR:

- Единственная точка входа для управляющих операций — `Invoke(requestJSON string) string`,
  завёрнутая в JSON-конверт:
  `{"apiVersion":2,"method":"runXray","payload":{...}}` →
  `{"success":true,"data":{},"error":""}`.
  **ИСПРАВЛЕНО:** `apiVersion` — это константа `LibXrayAPIVersion = 2`
  в `invoke_model.go`, а не `1`, как было в коде раньше (`1` дал бы
  `"unsupported apiVersion"` на любой вызов).
- Реальные `method` и форма `payload` для каждого — из `invoke_model.go`:
  `runXray` → `{"xrayJson":"..."}`, `stopXray` → без payload,
  `getXrayState` → `{"running":bool}`, `xrayVersion` → `{"version":"..."}`,
  `pingBatch`/`convertShareLinksToXrayJson`/`getFreePorts` —
  аналогично по своим Request-типам.
  **ИСПРАВЛЕНО:** метода `runXrayFromJson` в реальном API НЕТ — это
  было угадано неверно; правильно `runXray`. Ключ payload — `xrayJson`,
  а не `configJSON`, как было раньше.
- **SetTunFd в API нет и не было** — TUN-дескриптор передаётся НЕ
  отдельным вызовом Invoke() и НЕ полем JSON-конфига, а как настоящая
  переменная окружения процесса `XRAY_TUN_FD`/`xray.tun.fd`, которую
  приложение обязано выставить ДО вызова `runXray` (см. раздел "TUN"
  выше — это подтверждено по `proxy/tun/README.md`, официальному
  источнику именно tun-инбаунда, а не по пересказу через libXray).
  **ИСПРАВЛЕНО:** более ранняя версия этого файла ошибочно писала, что
  fd передаётся полем `env.xray.tun.fd` внутри самого Xray JSON-конфига
  — это противоречило и официальному источнику, и фактическому коду
  (`XrayTunnelEngine` уже тогда использовал `Os.setenv`, а не JSON-поле).
  Формулировка в документе исправлена, чтобы не противоречить ни
  источнику, ни коду.
- **КРИТИЧНО, отдельно от Invoke(): `RegisterDialerController`
  (`android_wrapper.go`, build-тег android)** — обязателен для
  реального трафика на Android, иначе исходящее соединение Xray
  зацикливается само на себя при full-tunnel маршруте. Подробности и
  что именно исправлено — см. отдельный раздел выше ("КРИТИЧНО:
  protect(fd) / DialerController").
- Последний релиз — v26.3.27 (Go-модуль зафиксирован на Xray-core
  v26.7.28 через pseudo-version), под Android собирается в AAR через
  `python3 build/main.py android`, минимальный API — 21.
- **Важно для TunnelManager:** Xray-core держит DNS-клиент и
  outbound-менеджер в общем для процесса состоянии. Запуск ещё одного
  инстанса через `pingBatch`/`testXray`, пока `runXray` уже активен,
  может испортить это состояние — libXray не изолирует параллельные
  инстансы. `TunnelManager` поэтому сделан
  строгим синглтоном с `Mutex` вокруг connect/disconnect, а
  `canRunBulkPingTest()` явно блокирует «Тест всех» при активном туннеле.
- Для Android есть встроенная помощь: `SetDNS`/`ResetDNS` (не зациклить
  DNS-трафик обратно в tun) и `ProcessFinder` — интерфейс для per-app
  routing (пункт 27 промта), который приложение реализует и регистрирует
  через `LibXray.registerProcessFinder(finder, Build.VERSION.SDK_INT)`.
- **Находка, упрощающая парсеры:** есть готовая
  `convertShareLinksToXrayJson`. Собственные парсеры (Vless/Vmess/
  Trojan/Shadowsocks) всё равно нужны — они кладут в БД структурированные
  поля (host/port/uuid и т.д.) для UI и редактирования, а не просто
  Xray JSON — но при генерации конфига для реального подключения стоит
  свериться, не проще ли часть случаев отдать libXray.

### Что ещё не сделано в Tunnel-слое

`LibXrayBridge`, `TunnelEngine`, `XrayTunnelEngine`, `TunnelManager`
реализуют протокол выше (включая `registerDialerController`), но
`LibXrayBridge` намеренно бросает понятное исключение вместо реального
вызова в ОБОИХ местах (`callGeneratedBinding` и
`registerDialerControllerBinding`) — потому что **сам AAR ещё не
собран и не подключён к проекту**. Сборка требует отдельного шага в
CI: Go + gomobile + Android NDK, клонирование `xtls/libxray`,
`python3 build/main.py android`, публикация полученного `.aar` туда,
откуда его увидит `app/build.gradle.kts` — теперь это реально делает
`.github/workflows/build-libxray-aar.yml` (переписан в этом проходе по
официальному CI самого `XTLS/libXray`, с проверкой ABI/native-библиотек
внутри AAR, а не просто "gomobile bind вернул 0"). `SunflowerVpnService`
уже написан и вызывается из реального UI, но фактическое подключение к
серверу упирается в ту же границу — `LibXrayBridge`.

## Исправленная ошибка: age-расшифровка подписок ВСЁ-ТАКИ есть в libXray

Более ранняя версия этого документа утверждала, что "в экспортируемом
API libXray функции расшифровки age нет" — это было неверно, найдено
при повторной проверке по прямому запросу в чате. Дословно по
исходнику (`share/age.go`, `invoke_model.go`, `invoke.go` в
`XTLS/libXray`):

- Метод `convertShareLinksToXrayJson` (уже описанный в LibXrayBridge.kt)
  принимает НЕОБЯЗАТЕЛЬНОЕ поле `age` в payload:
  `{"text":"...","age":{"secretKey":"AGE-SECRET-KEY-1..."}}`.
- Если `text` начинается с age-armor-заголовка
  (`-----BEGIN AGE ENCRYPTED FILE-----`), libXray сам расшифровывает
  его переданным `secretKey` (`share.ConvertShareLinksToXrayJsonWithAge`)
  ПЕРЕД тем, как парсить ссылки — если заголовка нет, просто парсит как
  обычно, никакого специального режима включать вручную не нужно.
- Отдельный метод `generateAgeKeyPair` (payload `{"keyType":"x25519"|"hybrid"}`,
  ответ `{"secretKey":"...","publicKey":"..."}`) генерирует пару ключей
  age прямо внутри libXray — сторонняя Kotlin/JVM-библиотека age НЕ
  нужна, вопреки более раннему выводу в этом документе.

**Статус реализации не изменился** — это исправление ДОКУМЕНТАЦИИ и
понимания протокола, а не самой фичи. Всё ещё нужно: (1) UI для
ввода/хранения `age.secretKey` (Android Keystore, как и было
запланировано изначально), (2) заменить прямой вызов
`SubscriptionRepository`/`SubscriptionDecoder` на использование
`convertShareLinksToXrayJson` через `LibXrayBridge` для зашифрованных
подписок, вместо локального парсинга, (3) как и всё остальное на
`LibXrayBridge` — не заработает раньше появления реального AAR.
Проверка `if (encrypted) return Failure(...)` в
`SubscriptionRepository.importFromUrl` оставлена как честный отказ до
реализации, но комментарий над ней исправлен, чтобы не повторять ту же
ошибку.

## Неподтверждено — не реализуется вслепую

- Точная JSON-схема fragment/mux/noise под закреплённую версию Xray-core
  — сверяется с официальной config-документацией отдельно, не по памяти.
- Реальное покрытие протоколов у `convertShareLinksToXrayJson`.
- Wear OS / Android TV — вне базовой архитектуры, отдельные опциональные
  модули, если до них дойдёт очередь.
- Core Dagger Hilt зафиксирован на 2.59.2 (подтверждено через GitHub
  Releases, помечен там как Latest); KSP 2.3.11 подтверждён через Maven
  Central. Остальные версии в `libs.versions.toml` (core-ktx, lifecycle,
  activity-compose) взяты из актуальной ленты релизов AndroidX, но не
  перепроверялись так же тщательно — если сборка ругнётся на
  несовместимость, это первое место для проверки.

## Статус по слоям (актуально на этот zip)

| Слой | Статус |
|---|---|
| Gradle/CI (AGP9, Hilt, Compose) | Готово, должно собираться |
| Data (Room: Subscription/Server) | Готово |
| Settings (DataStore) | killSwitch/allowLan/autoConnect/theme/deviceId/autostartOnBoot/updateInterval — хранение готово; killSwitch/allowLan теперь ещё и enforced в SunflowerVpnService (см. отдельный раздел ниже), раньше были только тумблерами без эффекта |
| Settings UI | Настройки VPN + Автозапуск + интервал автообновления + Прокси по приложениям + Локальный SOCKS-прокси (Inbounds) + Маршрутизация — готово; "Настройки туннеля" (fragment-параметры length/interval/mux) — нет отдельного экрана |
| Logs / Reset / About | Готово: in-memory логи с редактированием чувствительных данных, сброс с подтверждением по каждому действию, статичный About |
| Parsing (Vless/Vmess/Trojan/SS) | Готово для основных/актуальных форматов каждого протокола |
| Subscriptions (импорт по URL, список, обновление) | Готово; JSON-вкладка и QR-сканер теперь тоже есть (см. ниже) |
| Auto-update (WorkManager) | Готово целиком: Worker + реальное планирование (enqueueUniquePeriodicWork), ставится/снимается при смене интервала в Settings |
| Избранное на серверах | Готово (звезда + сортировка по ней в списке) |
| Deep links (vless/vmess/trojan/ss) | Готово: subscription-URL уходит в Add Subscription с предзаполненным полем, серверные ссылки — прямой импорт как Local |
| Foreground-уведомление VPN-сервиса | Готово, включая тип: `systemExempted` подтверждён официальной документацией Android 14 как раз для VPN-приложений — больше не открытый вопрос |
| Tunnel-протокол (LibXrayBridge/TunnelEngine/TunnelManager) | Код исправлен по прямой сверке с исходником libXray (apiVersion=2, метод runXray, ключ xrayJson) + добавлен обязательный registerDialerController/protect(fd), которого не было вообще. **Критический баг найден и исправлен**: bridge.invoke() бросает IllegalStateException безусловно (нет AAR), но stop()/isRunning()/version()/pingBatch раньше вызывали его БЕЗ try/catch — любое нажатие Disconnect или Ping крашило приложение. Обёрнуто везде. Не может реально подключиться — ждёт AAR |
| XrayConfigBuilder (outbound из ServerEntity) | Готово: все 4 протокола (vless/vmess/trojan/shadowsocks) сверены с официальными страницами по отдельности; VMess без alterId — актуальная документация его не содержит |
| Fragment/Noise | fragment + dialerProxy подключены и покрыты unit-тестами (форма JSON), noises[] — нет. Тумблера в UI ещё нет |
| Ping / «Тест всех» | Готово: XrayPingService + ServersViewModel + UI (кнопка в топ-баре и на каждой строке сервера), протокол сверен с invoke_model.go/ping_batch.go дословно. Не проверено живым пингом — bridge гарантированно вернёт Failure до появления AAR |
| libXray AAR | CI-джоб (build-libxray-aar.yml) переписан по официальному upstream build.yml (правильная версия NDK, без лишней ручной установки gomobile), добавлена проверка .so по ABI (arm64-v8a/x86_64) и наличия classes.jar внутри AAR. Ref не закреплён на конкретный commit — сеть недоступна в этой сессии, см. комментарий в workflow. Живым запуском не проверено ни разу |
| SunflowerVpnService | Готово: Builder, TUN fd через переменную окружения, foreground-уведомление, вызывается из реального UI |
| Экран «Серверы» + VpnService.prepare() | Готово — стартовый экран, кнопка «Подключиться» реально работает до границы LibXrayBridge |
| Widget | Готово: Glance, реальный TunnelState, честный fallback на открытие приложения при подключении |
| Автозапуск на загрузке (BootCompletedReceiver) | Готово по-настоящему: реально запускает VpnService с последним сервером, не только логирует |
| Wear OS / Android TV | Не начато |
| QR-сканер / вкладка JSON | Готово: 3 вкладки (Subscription/Link/JSON) в AddSubscriptionScreen. QR — Google Play Services code-scanner (play-services-code-scanner:16.1.0, БЕЗ CAMERA permission), JSON — rawOutboundJson проносится насквозь без обратного парсинга (см. ServerEntity/XrayConfigBuilder). Версии/API подтверждены веб-поиском по официальным источникам 30.08.2026, не угаданы |
| age-шифрование подписок | Протокол ЕСТЬ в libXray (convertShareLinksToXrayJson + age.secretKey payload, generateAgeKeyPair) — ошибочно считалось невозможным, исправлено в документации. Сама интеграция (UI, Keystore, замена локального парсинга) не реализована, и не заработает раньше AAR |
| Юнит-тесты (tunnel/XrayConfigBuilder) | Готово: XrayConfigBuilderTest — форма JSON (tag/dialerProxy/ping-конфиг), НЕ живой прогон через Xray. Repository/ViewModel/Widget — ещё нет |
| Accessibility (пункт 18 чек-листа) | Аудит всех экранов проведён. Исправлено: 3 Row+Switch без объединённой toggle-семантики (Kill Switch/Allow LAN/Auto connect в SettingsScreen, allowInsecure/sendHwidCookie в AddSubscriptionScreen — только Switch был кликабелен, а не вся строка); двойное озвучивание вкладок нижней навигации (иконка+label читались дважды); индеterminate-спиннеры без contentDescription (Тест всех/Ping/сохранение подписки — TalkBack их не видел вообще); текст ошибки импорта без liveRegion (не объявлялся автоматически). НЕ проверено живым TalkBack/accessibility-scanner — только по коду/семантике Compose |
| Release-сборка / подпись | Готово: signingConfig из env-переменных, ProGuard/R8 включён, 2 workflow (генерация keystore + release build) — не проверены живым запуском |
| Дизайн: нижний таб-бар, GlassCard, иконки | Готово, применено на ВСЕХ экранах (Settings/Logs/Reset/About догнаны в v0.10) |
| Светлая/тёмная/системная тема | Готово по-настоящему: пикер в Settings + реальное переключение в MainActivity (раньше настройка существовала, но не использовалась нигде) |
| Юнит-тесты (парсеры + decoder) | Готово: 19 тестов, JUnit4+Robolectric, base64-фикстуры проверены через Python перед вставкой |
| Локализация UI (values/values-ru strings.xml) | Готово: 139 строк, полный паритет en/ru (проверено программно). UI-текст экранов + ВСЕ сообщения об ошибках data/parsing/tunnel-слоя (пункт 17 чек-листа) — SubscriptionDecoder, SubscriptionRepository, все 4 URI-парсера, LibXrayBridge, TunnelManager, XrayTunnelEngine, XrayPingService, SunflowerVpnService (включая системное уведомление), BootCompletedReceiver, DeepLinkViewModel. Сознательно НЕ локализовано: XrayConfigBuilder (object без DI, сообщение не доходит до UI) и внутренние Log.e-диагностики в LibXrayBridge (документировано как разработческие, не для конечного пользователя) |

## Защита release APK (R8/ProGuard)

### Изменённые файлы
- `app/build.gradle.kts` — `isDebuggable = false` явно (был дефолт AGP,
  теперь прописан), добавлен блок `packaging.resources.excludes` под
  типовые META-INF-конфликты.
- `app/proguard-rules.pro` — переписан: keep для Worker-классов
  (WorkManager резолвит по имени класса в рантайме), `-assumenosideeffects`
  для `Log.v`/`Log.d` (в коде их и так не было — правило на будущее),
  подробно расписано, что уже покрывается автоматически (Hilt/Room —
  KSP-кодген, не рефлексия; org.json — прямые вызовы, не reflection-
  сериализация) и что специально НЕ добавлено (JNI-keep под libXray —
  до того, как появится реальное имя класса из AAR).

### Что уже было готово до этого прохода
`isMinifyEnabled`/`isShrinkResources` включены с версии v0.8. Мэппинг-файл
(`mapping.txt`) в APK и так никогда не попадает — это отдельный output
рядом с APK, а не часть архива; исходники `.kt` в APK попасть не могут
в принципе — APK содержит скомпилированный DEX, не source (это не
настраивается, так устроена сборка).

### Реальная проверка на секреты (не по описанию — прогнал grep по всему
дереву исходников прямо в песочнице)
Хардкод password/secret/token/key, тестовые/staging/localhost URL,
случайно закоммиченные `.jks`/`.keystore`/`.pem`/`google-services.json` —
0 совпадений по всем пяти проверкам. Единственный "похожий" на секрет
литерал — `10.10.10.1`, это IP-адрес TUN-интерфейса, не URL и не пароль.

### Что НЕ проверено (требует живой сборки — как и всё остальное в этом
проекте, ни я, ни ты без CI это не подтвердим)
1. `assembleRelease` реально проходит.
2. APK ставится на устройство.
3. VPN/TUN поднимается (структурно да — establish() не зависит от R8;
   реального туннелирования всё равно не будет без AAR, см. выше).
4. Xray/JNI работает — не проверить, пока AAR не подключён физически.
5. Подключение/маршрутизация — то же самое.
6. R8 реально обфусцировал код — нужен mapping.txt/декомпиляция готового
   APK, которых у меня нет.
7. Отсутствие секретов в готовом APK — по исходникам проверил (см. выше);
   по итоговому бинарнику — нет доступа его собрать.

Размер APK до/после тоже не могу — у меня нет собранного APK ни в одной,
ни в другой версии, только исходники.

## Почему не все 12 разделов Settings

Раздел «Настройки туннеля» (fragment/mux/noise/inbounds) требует
генерировать реальный Xray JSON-конфиг с полями, чью точную схему для
закреплённой версии Xray-core (v26.7.28) я не сверял с официальной
config-документацией построчно — показывать переключатели, которые не
подключены ни к чему реальному, прямо запрещено пунктом 85 промта
("лучше меньше функций, но чтобы они реально работали"). Как только
конфиг-генератор будет сверен и написан, этот раздел добавится тем же
образом, что и «Настройки VPN» сейчас — по одному реально работающему
полю за раз, не по 15 сразу.

## Порядок работы дальше

1. Прогнать `build-libxray-aar.yml` живым запуском; поправить
   NDK_VERSION/env, если упадёт.
2. Подключить полученный `.aar` в `app/build.gradle.kts` и
   раскомментировать реальный вызов в `LibXrayBridge`.
3. Живым тестом проверить связку `Os.setenv("XRAY_TUN_FD", ...)` →
   видимость в загруженной через JNI Go-библиотеке — единственное, что
   осталось логическим выводом, а не подтверждённым фактом, в цепочке
   TUN → routing → outbound.
4. Сверить реальную Xray-core config-схему для fragment/mux/routing и
   только тогда добавлять оставшиеся разделы Settings.
