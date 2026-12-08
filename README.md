# KSZ — KoteStrategyZ Mobile 0.7.0-ksz-alpha

**KSZ (KoteStrategyZ) — самостоятельный форк на базе ByeDPIAndroid.** Это не переименованная копия интерфейса: проект получает собственный дизайн, имя, значок, пакет Android и отдельное ядро политик.

## Происхождение и благодарности

За основу Android-транспорта взят [ByeDPIAndroid](https://github.com/dovecoteescapee/ByeDPIAndroid) (upstream tag `v1.2.0`, автор и сопровождающий — dovecoteescapee). В составе upstream используются ByeDPI и `hev-socks5-tunnel` как Git submodules.

KSZ сохраняет авторство и лицензии исходных компонентов. Это независимый проект; он не является официальным приложением ByeDPIAndroid и не связан с его авторами. Сведения об upstream, изменениях и лицензировании также записываются в `KOTESTRATEGYZ-ENGINE-NOTICE.txt` и `THIRD_PARTY_NOTICES.md` внутри сборки.

- Upstream Android-проект: GPL-3.0 — https://github.com/dovecoteescapee/ByeDPIAndroid
- Исходный код KoteStrategyZ: https://github.com/kote51/KoteStrategyZ-Mobile
- При распространении бинарных сборок нужно предоставлять соответствующий исходный код и соблюдать GPL-3.0 и лицензии вложенных зависимостей.

## Облик KSZ

- Тёмная navy-палитра с циановыми и янтарными акцентами.
- Собственный главный экран на русском языке: состояние, основное действие и локальный узел.
- Авторский значок с мордочкой кота.
- Короткое имя приложения KSZ, собственные уведомления и Android applicationId: `com.kotestrategyz.mobile`.
- Исходные идентификаторы элементов управления, необходимые сервисной логике, сохранены.

## Транспорт и принцип работы

Используется реальный локальный Android `VpnService` + ByeDPI SOCKS5 + `hev-socks5-tunnel`. Это не удалённый VPN: трафик обрабатывается на устройстве, дополнительным туннелем не шифруется и публичный IP не скрывает.

## Текущая стадия

Уже есть:
- upstream Android-транспорт, собираемый из закреплённого исходного кода;
- portable Kotlin-модуль `:core` с выбором стратегий, классификатором доменов, реестром привязки потоков, ограниченными парсерами DNS question / TLS ClientHello SNI и TTL-кэшем DNS-наблюдений IP → hostname → service;
- unit-тесты ядра и CI workflow;
- отдельный оригинальный UI и кото-иконка, накладываемые при сборке.

Пока не готово и не должно считаться работающим:
- сборка полного TCP-потока для SNI и подключение DNS/SNI-извлечения и TTL-кэша IP → hostname к живому TUN-потоку;
- независимые реальные транспортные экземпляры для YouTube / Discord / Telegram;
- безопасная изоляция нативного ByeDPI-состояния между профилями;
- полноценная обработка Telegram MTProto, Discord UDP/QUIC, DoH/DoT и ECH;
- проверка APK на реальных устройствах и разных прошивках.

Фактический минимум APK — Android 7.0 (API 24), поскольку официальный модуль AmneziaWG использует этот minSdk. Совместимость с конкретными прошивками и ABI всё равно требует отдельных проверок на устройствах.

## Сборка

GitHub Actions автоматически:
1. загружает закреплённый upstream tag и его submodules;
2. применяет собственный пакет, русские строки, тему, экран и значок KSZ;
3. добавляет portable Kotlin core;
4. собирает APK и архив соответствующего исходного кода.

Последняя успешная сборка должна быть подтверждена в разделе [GitHub Actions](https://github.com/kote51/KoteStrategyZ-Mobile/actions). Не считайте queued или in-progress workflow готовым APK.

## Обновление приложения

KSZ готовится к установке обновлений поверх предыдущей версии: для этого закреплён Android package ID, добавлена постоянная release-подпись через GitHub Actions Secrets и отдельная сборка GitHub Releases с контрольной суммой APK. Первый переход с прежней debug-Alpha на постоянную подпись может потребовать однократной переустановки; после него релизы с тем же ключом устанавливаются поверх и сохраняют данные. Инструкция по созданию ключа и настройке секретов: [docs/ANDROID_UPDATES.md](docs/ANDROID_UPDATES.md).

## Лицензия

Код KSZ и производные изменения распространяются с учётом GPL-3.0-обязательств upstream ByeDPIAndroid. Сохраняйте upstream LICENSE, авторские уведомления, исходники и лицензии submodules при сборке и распространении.

## Новый слой: инспекция TUN-пакетов

Добавлен тестируемый `IpPacketInspector`: он извлекает TCP/UDP payload и адреса/порты из корректных IPv4/IPv6 пакетов, учитывает стандартные IPv6 extension headers и отбрасывает фрагментированные/неполные пакеты, которые нельзя безопасно классифицировать без reassembly. Это подготовка к подключению DNS/SNI-классификации к TUN-адаптеру; сам инспектор пока не встроен в запущенный VPN data plane и не переключает стратегии трафика.


## Инкрементальная TCP/TLS-инспекция

Инспектор теперь отдаёт TCP sequence number и SYN/FIN/RST; ограниченный аккумулятор собирает последовательные сегменты и позволяет извлечь SNI, если ClientHello разделён на несколько TCP-пакетов. Поддерживаются последовательные сегменты и простые повторные перекрытия; пропуски сбрасывают поток. Полноценная TCP-реассемблировка, IP-фрагменты и подключение к нативному TUN-циклу ещё не реализованы.


## Изоляция нативных экземпляров — выбранная архитектура

Для ByeDPI выбрана модель opaque native context на каждый экземпляр: собственные параметры, desync-массивы, mempool, изменяемые fake-TLS-данные, listener и флаг остановки. Текущий глобальный `params` и `NOT_EXIT` нельзя безопасно разделять между тремя экземплярами. План JNI-жизненного цикла разделяет создание, запуск, остановку, ожидание завершения потока и освобождение памяти. Это архитектурное решение, не готовая реализация; см. [NATIVE_ENGINE_ISOLATION_DESIGN.md](docs/NATIVE_ENGINE_ISOLATION_DESIGN.md).


## Независимое состояние движков по сервисам

`ServiceEngineRegistry` и `PerServiceStrategyRuntime` предоставляют независимые слоты профилей, проверку кандидата, promotion и откат для каждого сервиса. Каталог классификации расширен на YouTube, Discord, Telegram, Instagram, TikTok, X/Twitter, Facebook/Messenger, WhatsApp, Twitch, Spotify и Roblox; `OTHER` зарезервирован под пользовательские правила. DNS-классификаторы используют границы доменных меток и не пытаются угадывать неизвестные или неоднозначные CDN-адреса.

**Важное ограничение:** это уже расширенный portable control plane и набор правил классификации, но пока не независимые живые JNI-движки. Текущий upstream ByeDPI использует глобальное нативное состояние; до реализации opaque native context на каждый сервис нельзя безопасно объявлять раздельную маршрутизацию работающей или включать автоматическое применение профиля в общий движок. Живой TUN/SOCKS-поток также ещё не подключён к классификатору. Подробности: [SERVICE_ENGINE_LIFECYCLE_MILESTONE.md](docs/SERVICE_ENGINE_LIFECYCLE_MILESTONE.md) и [NATIVE_ENGINE_ISOLATION_DESIGN.md](docs/NATIVE_ENGINE_ISOLATION_DESIGN.md).


## Автоматический выбор IPv4 / IPv6

В portable core добавлена тестируемая политика выбора IP-семейства:
- **Авто** — выбирает доступное семейство по результатам реальной проверки и задержке;
- **Автопереключение** — сохраняет текущее семейство, пока оно работает, и переключается при отказе;
- **Только IPv4 / Только IPv6** — принудительные режимы без незаметного fallback.

Android-адаптер выполняет DNS/TCP/TLS-проверки с привязкой к физической сети; экран «Сеть и диагностика» предоставляет режимы авто, авто-failover, IPv4 и IPv6. VPN-транспорт исключён из этих проверок. Автоматическое применение семейства разрешено только при одной однозначной валидированной физической сети; при одновременной активности Wi-Fi и мобильной сети приложение диагностирует их, но не угадывает underlying route VPN. Перезапуск локального движка и фактическое переключение ещё требуют проверки на реальном устройстве. Приложение не сможет использовать семейство адресов, которое не предоставляет оператор или текущая сеть. Подробности: [IP_FAMILY_POLICY_MILESTONE.md](docs/IP_FAMILY_POLICY_MILESTONE.md).


## Автовосстановление соединения

Добавлена тестируемая политика восстановления:
- экспоненциальная задержка между попытками переподключения с верхним пределом;
- ограничение числа повторов и переход в безопасный режим вместо бесконечного цикла;
- сброс счётчика ошибок только после устойчивого успешного соединения;
- явный срок, когда следующая попытка уже разрешена.

Это пока модель решений в portable core. Android VpnService, системные callbacks, реальные проверки доступности и UI ещё должны подключить эту политику. Подробности: [CONNECTION_RECOVERY_MILESTONE.md](docs/CONNECTION_RECOVERY_MILESTONE.md).


## Профили для разных типов сети

Добавлена тестируемая политика выбора локального профиля для Wi-Fi, мобильной сети, Ethernet и неизвестного типа сети. Для каждого типа можно задать отдельный идентификатор стратегии и режим IPv4/IPv6; отсутствующая настройка использует профиль по умолчанию. Политика требует переподключения только при смене активной сети или выбранного профиля. Это portable core, а не уже подключённая Android-настройка: наблюдение ConnectivityManager, локальное хранение и безопасный rebind VPN ещё предстоит интегрировать. Подробности: [NETWORK_PROFILE_POLICY_MILESTONE.md](docs/NETWORK_PROFILE_POLICY_MILESTONE.md).


## Независимая диагностика сервисов

Добавлена отдельная политика здоровья YouTube, Discord и Telegram: два последовательных отказа переводят конкретный сервис в DEGRADED, два успешных результата возвращают HEALTHY; устаревшие результаты игнорируются. Это защищает от одиночных ложных сбоев и не смешивает состояния сервисов. Пока это тестируемая модель: реальные service-specific проверки, реакции движков и экран статуса ещё не подключены. Подробности: [SERVICE_HEALTH_POLICY_MILESTONE.md](docs/SERVICE_HEALTH_POLICY_MILESTONE.md).


## Android network observation and IPv4/IPv6 probes

Added an Android API 24+ adapter that observes validated physical Wi-Fi / cellular /
Ethernet networks, excludes VPN transports, reports IPv4 / IPv6 availability,
and performs network-bound DNS + TCP + certificate-verified TLS probes.
The diagnostics screen exposes the results and IP-family modes. Automatic
route application is deliberately suppressed when more than one validated
physical network makes the VPN's underlying route ambiguous. HTTP probes still
test selected endpoints, not full app protocol behavior such as Telegram MTProto. See
[`ANDROID_NETWORK_ADAPTER_MILESTONE.md`](docs/ANDROID_NETWORK_ADAPTER_MILESTONE.md).


### End-to-end service checks

The Android adapter now includes a local-SOCKS5 probe for YouTube, Discord,
and Telegram. It tests a real hostname-based SOCKS5 CONNECT, verified TLS
handshake, and a small HTTP endpoint through the local ByeDPI engine, returning
the shared `ProbeResult` model for independent service-health tracking.
The VPN service now runs these probes after startup and every 60 seconds while active, feeding the independent service-health policy and logging each service separately. Automatic strategy rollback and UI display remain to be integrated.


## Интеграция технологий ByeByeDPI и Flowseal

В KSZ добавлен каталог проверенных сообществом параметров ByeByeDPI из
`romanvht/ByeByeDPI` (GPL-3.0). Это именно список стратегий как данных,
а не копия интерфейса или тестового сервиса. Парсер формирует отдельные
кандидаты для YouTube, Discord и Telegram и отбрасывает известные Linux-only
флаги MD5SIG / DROP-SACK. Каждый профиль всё равно должен пройти реальные
проверки на Android перед применением.

Из `Flowseal/zapret-discord-youtube` изучены service-specific подходы,
включая YouTube WS и Discord Voice. Windows nfqws/WinDivert и Lua runtime
не включаются: они не совместимы напрямую с Android VpnService и текущим
ByeDPI SOCKS transport. Из `Flowseal/tg-ws-proxy` изучен MTProto-over-WebSocket
подход; Python-код не встраивается в APK. Для Telegram нужен отдельный
нативный Android transport и корректная маршрутизация DC-потоков.

Подробности и авторство: [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

## Безопасный подбор стратегий

В portable core добавлен `SafeStrategyController`: тест кандидата выполняется
вне активного профиля; пока он тестируется, live-профиль не меняется. Кандидат
может быть принят только после двух успешных раундов проверки целевого сервиса
и всех сервисов, которые были здоровы при старте испытания. Неудачный кандидат
уходит на cooldown; после неудачной проверки уже применённого профиля контроллер
возвращает last-known-good. Android runner запускает кандидатов в отдельном процессе, а применение и проверка результата выполняются через живой VPN-сервис; детали и ограничения описаны в [SAFE_AUTO_STRATEGY_MILESTONE.md](docs/SAFE_AUTO_STRATEGY_MILESTONE.md).


## Автоматический подбор KSZ

При двух последовательных неудачных проверках отдельного сервиса KSZ запускает
до трёх кандидатов в отдельном Android-процессе. Рабочий туннель при этом не
меняется. Кандидат допускается к применению только после двух успешных раундов
проверки целевого сервиса и остальных сервисов, которые не были помечены как
DEGRADED. После применения все три сервиса повторно проверяются уже через
рабочий туннель; при сбое восстанавливаются прежние настройки и профиль.

У текущего ByeDPI один общий live-профиль: поэтому переключение, вызванное
одним сервисом, применяется ко всему туннелю. Проверки остальных сервисов
служат защитой от регрессии. Полностью независимые стратегии одновременно для
YouTube / Discord / Telegram потребуют отдельной нативной изоляции и маршрутизации.


См. также: [обзор исходных технологий и авторства](docs/STRATEGY_SOURCE_REVIEW.md),
[уведомления третьих сторон](THIRD_PARTY_NOTICES.md).


**Ограничение Telegram:** текущая HTTPS-проверка проверяет только Telegram Bot
API, а не MTProto-соединения Android-клиента. Поэтому KSZ не запускает
автоматический подбор стратегии по одному лишь Telegram-сбою. Для испытаний
профилей YouTube и Discord Telegram API остаётся обязательной защитной
проверкой. MTProto-проверка и отдельный WebSocket-транспорт — следующий этап.


## Telegram: MTProto handshake inspection

В portable core добавлен Android/JVM-совместимый инспектор начального
64-байтового obfuscated MTProto handshake. Он проверяет секрет, расшифровывает
заголовок AES-CTR, определяет тип транспорта, DC и media DC. Это первый
протокольный слой для будущего отдельного Telegram WebSocket relay.

**Это ещё не MTProto-прокси:** локальный listener, relay через TLS WebSocket,
перенаправление Telegram DC-потоков и пользовательское подключение прокси в
Telegram пока не готовы. См. [этап MTProto](docs/TELEGRAM_MTPROTO_INSPECTION_MILESTONE.md).
