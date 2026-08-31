# app/libs/

Сюда кладётся `libxray.aar` — файл, полученный со скачанного артефакта
после запуска `.github/workflows/build-libxray-aar.yml` (Actions →
"Build libXray AAR (experimental)" → запустить вручную → скачать один
из двух артефактов:

- `libxray-aar` — только `libXray.aar` (и `libXray-sources.jar`) из
  апстрима, имя файла с заглавной X, как их называет сам
  `XTLS/libXray` — переименовать в `libxray.aar` (lowercase) и
  положить сюда;
- `sunflower-app-with-libxray-aar` — удобный вариант: снимок каталога
  `app/` с уже переименованным и положенным `app/libs/libxray.aar`,
  можно скачать и заменить локальный `app/` целиком.

`app/build.gradle.kts` сам подхватит файл, если он здесь появится
(`if (libXrayAar.exists())`) — никаких правок Gradle руками не нужно.
Если файла нет — сборка работает как обычно, просто без реального
Xray-бэкенда (см. `LibXrayBridge.kt`).

Сам `.aar`/`.jar` в git не коммитить (см. `.gitignore` —
`app/libs/*.aar` и `app/libs/*.jar` исключены), только этот README
остаётся в репозитории как маркер папки.

## После того как AAR появился здесь

Файла достаточно, чтобы `gradle assembleDebug` его подхватил, но
`LibXrayBridge.kt` всё ещё бросает исключение вместо реального вызова —
это ОТДЕЛЬНЫЙ шаг (сознательно, чтобы не заявлять "VPN работает" раньше
времени, см. `ARCHITECTURE.md`). Чтобы активировать:

1. Открыть проект в Android Studio, дать Gradle sync подхватить AAR —
   в панели External Libraries появится сгенерированный gomobile-пакет.
   Начать печатать `import libxray.` (или `import LibXray.`) в
   `LibXrayBridge.kt` и посмотреть, что реально предлагает автодополнение
   — точный package/класс/имена методов подтверждаются ТОЛЬКО так, не
   угадыванием.
2. Заменить `throw IllegalStateException(...)` в
   `LibXrayBridge.callGeneratedBinding()` на реальный вызов
   `LibXray.invoke(requestJson)` (или как класс называется по факту).
3. Аналогично заменить `throw` в
   `LibXrayBridge.registerDialerControllerBinding()` на реальный вызов
   `LibXray.registerDialerController(...)` с анонимной реализацией
   интерфейса `DialerController` — БЕЗ этого шага исходящий трафик
   Xray зациклится сам на себя даже при рабочем `runXray`, см.
   doc-комментарий `LibXrayBridge.kt`.
4. Живым запуском на устройстве проверить полный цикл
   connect → TUN поднялся → Xray стартовал → реальный трафик пошёл →
   disconnect корректно остановил Xray. Автоматических проверок этого
   шага в CI нет и не может быть без второго устройства/реального VPN-
   сервера — см. `.github/workflows/build-libxray-aar.yml`.
