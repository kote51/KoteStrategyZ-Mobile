# KoteStrategyZ Mobile (KSZ)

**KSZ** — экспериментальное Android-приложение для локальной DPI-обработки трафика на базе ByeDPIAndroid, управления сетевыми профилями и диагностики. Дополнительно в проект включены AmneziaWG и экспериментальный локальный Telegram MTProto relay.

> **Статус: alpha / активная разработка.** Успешная сборка и автоматические тесты подтверждают отдельные части кода, но не гарантируют работу YouTube, Discord или Telegram на конкретном операторе и устройстве. Для этого нужны реальные end-to-end испытания.

## Что представляет собой приложение

KSZ использует Android `VpnService` для локальной обработки трафика. Сам по себе режим ByeDPI **не является удалённым VPN**: он не скрывает публичный IP-адрес и не шифрует весь трафик до удалённого сервера.

- Application ID: `com.kotestrategyz.mobile`.
- Минимальная версия: Android 7.0 / API 24.
- Ветка текущей разработки: `fix/ksz-network-routing-foundation`.
- Интерфейс: русский язык, тёмная navy/cyan тема.
- Поддерживаемые ABI сборки: `armeabi-v7a`, `arm64-v8a`, `x86`, `x86_64`.

## Реализовано в коде

### 1. ByeDPI и маршрутизация

- Используются ByeDPI SOCKS5 и `hev-socks5-tunnel` из закреплённого upstream ByeDPIAndroid.
- Для YouTube, Discord и Telegram предусмотрены отдельные экземпляры ByeDPI workers с раздельным native state.
- Нативный TCP-диспетчер использует DNS-наблюдения (A/AAAA/CNAME и TTL), чтобы сопоставлять назначения с сервисами.
- Worker допускается к маршрутизации после проверки готовности; при недоступности отдельного worker новые соединения могут перейти на общий SOCKS-маршрут.
- Неизвестные и неоднозначные назначения не классифицируются наугад.
- В portable Kotlin core есть отдельные состояния сервисов, проверки кандидатов стратегий, cooldown/hysteresis и механизм возврата к last-known-good при неудачном применении.

**Ограничения:** нативная диспетчеризация к отдельным worker SOCKS-портам пока реализована только для TCP. В переносимом классификаторе добавлено распознавание QUIC Initial (QUIC v1/v2) и привязка UDP/QUIC назначения к сервису по свежей однозначной DNS A/AAAA записи; `ServiceEngineRouteTable` умеет выбрать соответствующий service endpoint для такой классификации. Однако текущий нативный UDP data plane использует одну общую SOCKS5 UDP association и ещё не переключает отдельные UDP/QUIC потоки на эти endpoint. Поэтому фактический UDP/QUIC трафик пока остаётся на общем маршруте. QUIC SNI не извлекается: Initial payload зашифрован и для этого нужна отдельная реализация QUIC Initial decryption. DoH/DoT, DNS-over-TCP, IP-literal и назначения без надёжной DNS-привязки также остаются на общем маршруте. Наличие домена в каталоге классификации не означает, что для приложения уже есть отдельная проверенная стратегия или полноценный worker.

### 2. AmneziaWG

- В сборку включён Android userspace backend AmneziaWG.
- Экран AmneziaWG поддерживает импорт `.conf`, запрос системного VPN-разрешения, подключение и отключение туннеля, повторное подключение сохранённой конфигурации и отображение состояния.
- KSZ ByeDPI и AmneziaWG используют один системный VPN slot Android и не могут работать как два независимых активных TUN одновременно. Перед запуском AmneziaWG локальный режим KSZ останавливается.
- В коде предусмотрен отдельный foreground service для MTProto relay при активном AmneziaWG. Перед соединением relay пытается привязать сокет к Android VPN Network; если туннель или сеть не найдены, операция завершается с диагностическим событием.
- В текущей реализации выбирается первая найденная VPN-сеть с INTERNET capability. Отдельная проверка идентичности этой сети именно как сети AmneziaWG ещё не реализована; сценарии с несколькими VPN-сетями требуют дополнительной проверки.

Наличие backend и экрана импорта не является доказательством, что любой пользовательский конфиг подключится или маршрутизирует Telegram: это зависит от AllowedIPs, маршрутов и доступности peer.

### 3. Telegram MTProto relay — экспериментально

- Есть локальный MTProto listener на `127.0.0.1`.
- Реализованы обработка obfuscated2 handshake, AES-CTR контекст, DC route catalog, abridged/intermediate framing и WebSocket binary framing.
- Реализованы WebSocket TLS relay с проверкой hostname и TCP fallback.
- Для MTProto DIRECT через проверенную физическую Android Network перебираются IPv4 и IPv6 WSS-кандидаты с чередованием семейств; DNS, bindSocket и проверка исходного адреса остаются привязаны к одной сети. IPv6 пока намеренно не включается для AWG relay, где проверка VPN source ещё IPv4-only. Успех маршрута подтверждается не TLS/HTTP 101, а MTProto `resPQ` с совпадающим nonce.
- В режиме ByeDPI исходящие relay-сокеты выводятся из собственного TUN, чтобы избежать петли.
- Для режима AmneziaWG relay пытается привязать исходящие сокеты к VPN Network; при ошибке не должен молча переходить на обычный маршрут.
- Секрет прокси создаётся локально и хранится через Android Keystore.
- Listener запускается автоматически в соответствующем режиме; Telegram не переключается на него сам — пользователь должен импортировать локальную proxy-ссылку в Telegram.
- Есть проверки listener/relay, watchdog и восстановление после части отказов.

**Что пока не готово / не доказано:** нет полноценной панели состояния relay и счётчика клиентов, нет отдельного переключателя relay. Не завершены реальные проверки импорта прокси, авторизации Telegram, сообщений, медиа, reconnect и перехода Wi-Fi ↔ мобильная сеть. Автоматические тесты handshake/recovery не доказывают работу аккаунта, звонков или доставки медиа. Реализация экспериментальная и не является полной копией tg-ws-proxy.

**Навигация MTProto:** отдельной кнопки Telegram/MTProto на главном экране нет. Управление связкой находится только внутри раздела AmneziaWG: сначала пользователь открывает AmneziaWG, подключает туннель, затем использует действие Telegram · MTProto на этом же экране. Оно открывает/передаёт локальную proxy-ссылку в Telegram, если relay запущен. Это не включает прокси в Telegram автоматически.

### 4. Network Lab и журнал событий

- Диагностика проверяет физические Android-сети, стараясь исключать VPN transport.
- Есть DNS/TCP/TLS проверки IPv4 и IPv6 и режимы AUTO, AUTO_FAILOVER, IPv4-only и IPv6-only.
- Результаты диагностики можно скопировать или сохранить в `.txt`.
- Есть просмотр истории событий приложения и копирование журнала.
- Журнал использует фиксированные имена событий и разрешённые поля; конфигурации, ключи и пароли не должны записываться в него.

Network Lab проверяет сетевую доступность выбранных endpoint-ов. Это не полноценный тест протокола Telegram и не гарантия, что конкретное приложение работает.

### 5. Восстановление и диагностика ошибок

- Для отдельных workers предусмотрены проверки готовности и переход на общий маршрут при отказе.
- Для MTProto listener/relay предусмотрены watchdog и восстановление listener/session после ряда сбоев.
- Ошибки запуска native engine записываются с этапом и кодом причины, без записи секретных аргументов стратегии.
- Полная автономная смена всех профилей и восстановление во всех сетевых сценариях пока не подтверждены на устройствах.

## Автоматические проверки и сборка

Workflow [android-engine-apk.yml](.github/workflows/android-engine-apk.yml) выполняет portable Kotlin core tests, нативный тест классификатора маршрутов, проверки wiring/failover и MTProto recovery, затем собирает APK.

- Основной APK собирается как universal APK.
- Дополнительно собираются отдельные APK для `armeabi-v7a`, `arm64-v8a`, `x86` и `x86_64`.
- Если release secrets настроены, CI использует release-подпись; если нет — собирает debug APK. Debug APK нельзя считать постоянной release-подписью.
- Workflow подготавливает SHA-256 checksums и архив соответствующего исходного кода с лицензиями.
- Артефакты появляются только после завершения workflow и шага Upload artifact. Статус `queued` или `in_progress` не означает, что APK уже доступен.

Смотри [GitHub Actions](https://github.com/kote51/KoteStrategyZ-Mobile/actions).

### Совместимость

Минимальный API 24 означает, что приложение рассчитано на Android 7.0 и новее. Но это не гарантирует совместимость с каждым устройством: имеют значение ABI процессора, доступность системных VPN API, прошивка и ограничения фоновой работы. Успешная CI-сборка не заменяет тест на реальном телефоне.

## Что ещё необходимо проверить на устройствах

- Установку и запуск на разных ABI и версиях Android.
- Реальную работу YouTube, Discord и Telegram отдельно на Wi-Fi и мобильной сети.
- Импорт и подключение AmneziaWG, handshake peer и корректность маршрутов AllowedIPs.
- MTProto: импорт ссылки в Telegram, авторизацию, сообщения, медиа, reconnect и смену сети.
- Длительную работу, восстановление после потери сети и ограничения фоновой работы производителя.

Известный прежний baseline на Xiaomi 15T / Android 16: по Wi-Fi пользователь сообщал о работе YouTube и Discord при неработающем Telegram; на мобильной сети МегаФон при включённом IPv6 в приложении работал YouTube, Discord и Telegram не работали. Это результаты прежнего теста, а не подтверждение текущей версии.

## Сборка и постоянная подпись

Для подписанных релизов используется workflow [android-release.yml](.github/workflows/android-release.yml), запускаемый тегом вида `v0.7.1`. Он требует постоянный keystore через GitHub Actions Secrets:

- `KSZ_SIGNING_KEYSTORE_BASE64`
- `KSZ_STORE_PASSWORD`
- `KSZ_KEY_ALIAS`
- `KSZ_KEY_PASSWORD`

Keystore и пароли нельзя хранить в репозитории или отправлять в чат. Для обновления установленного приложения должны совпадать Application ID и сертификат подписи, а новый `versionCode` должен быть выше. Инструкция: [docs/ANDROID_UPDATES.md](docs/ANDROID_UPDATES.md).

## Сторонние проекты и дополнительные интеграции

KSZ также рассматривает сторонние разработки сообщества как **необязательные дополнения**: источники данных, форматы конфигураций, стратегии DPI и технические reference-реализации. Сам факт упоминания не означает, что код или данные уже включены в приложение.

Проекты, которые рассматриваются:
- [romanvht/ByeByeDPI](https://github.com/romanvht/ByeByeDPI) — идеи по движку ByeDPI и стратегиям.
- [Flowseal/zapret-discord-youtube](https://github.com/Flowseal/zapret-discord-youtube) — стратегии DPI и сервисные профили.
- [V3nilla/IPSets-For-Bypass-in-Russia](https://github.com/V3nilla/IPSets-For-Bypass-in-Russia) — IP-наборы; классифицируются отдельно как blocklist или иной тип данных, а не автоматически как список прямого обхода.
- [igareck/vpn-configs-for-russia](https://github.com/igareck/vpn-configs-for-russia) — VPN-конфигурации; не считаются сырыми whitelist-данными.
- [kort0881/vpn-vless-config](https://github.com/kort0881/vpn-vless-config) — VLESS-конфигурации; не импортируются как обычные CIDR/domain feeds.
- [lib4u/amnezia-tunneling-ru](https://github.com/lib4u/amnezia-tunneling-ru) — потенциальный источник Amnezia-совместимых domain/IP данных.
- [iamkuper/amnezia-discord-config](https://github.com/iamkuper/amnezia-discord-config) — reference для сервисной маршрутизации Discord.

Перед интеграцией каждого компонента KSZ проверяет лицензию конкретных файлов и зависимостей, авторство, происхождение данных, формат, безопасность и работоспособность. Авторство и обязательные license notices сохраняются. Серверные адреса, ключи, подписки и чужие VPN-профили не копируются и не публикуются автоматически. Community feeds остаются выключенными для изменения маршрутов до отдельной проверки и явного согласия пользователя.

## Upstream и лицензии

- ByeDPIAndroid: [dovecoteescapee/ByeDPIAndroid](https://github.com/dovecoteescapee/ByeDPIAndroid), tag `v1.2.0`.
- AmneziaWG Android backend: [amnezia-vpn/amneziawg-android](https://github.com/amnezia-vpn/amneziawg-android), tag `v3.1.20260814`.
- KSZ — самостоятельный проект, не официальный клиент ByeDPIAndroid или Amnezia.
- Проект распространяется с учётом GPL-3.0 и лицензий включённых компонентов. См. [LICENSE](LICENSE), [LICENSES](LICENSES/) и [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

## Ссылки

- Репозиторий: https://github.com/kote51/KoteStrategyZ-Mobile
- Рабочая ветка: `fix/ksz-network-routing-foundation`
- Pull Request: https://github.com/kote51/KoteStrategyZ-Mobile/pull/2
- Канал автора: https://t.me/kote51mur
