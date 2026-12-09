# KSZ — KoteStrategyZ Mobile 0.7.1-ksz-alpha

**KoteStrategyZ Mobile (KSZ)** — Android-приложение на базе ByeDPIAndroid с собственным интерфейсом, сетевым control plane, диагностикой и дополнительным транспортом AmneziaWG / экспериментальным Telegram MTProto relay.

> **Статус проекта:** разработка и тестирование. Прохождение CI подтверждает сборку и автоматические проверки, но не заменяет проверку на реальном Android-устройстве. Не считайте YouTube, Discord или Telegram гарантированно работающими, пока не пройдены device-level тесты.

## Происхождение и лицензии

Android-транспорт основан на [ByeDPIAndroid](https://github.com/dovecoteescapee/ByeDPIAndroid), закреплённый upstream tag `v1.2.0`; используются его ByeDPI и `hev-socks5-tunnel` submodules. Для AmneziaWG используется официальный Android userspace backend [amnezia-vpn/amneziawg-android](https://github.com/amnezia-vpn/amneziawg-android), tag `v3.1.20260814`.

KSZ — независимый проект, не официальный клиент ByeDPIAndroid или Amnezia. Сохраняются upstream-авторство, лицензии и уведомления. При распространении бинарных сборок необходимо предоставлять соответствующий исходный код и соблюдать GPL-3.0 и лицензии вложенных компонентов. См. `THIRD_PARTY_NOTICES.md`, `LICENSES/` и файлы лицензий в артефакте.

## Что уже реализовано в коде

### Приложение и генерация

- Собственный пакет Android: `com.kotestrategyz.mobile`, имя KSZ, русскоязычный navy/cyan интерфейс и авторская иконка.
- Главный экран генерируется скриптом `scripts/prepare-engine.sh`; изменения шаблона применяются при каждой CI-сборке.
- Кнопки главного экрана подключены к реальным действиям:
  - **AmneziaWG** открывает экран импорта конфигурации и управления туннелем.
  - **Telegram · MTProto** при активном KSZ VPN открывает Telegram deep link для добавления локального прокси (либо предлагает поделиться ссылкой).
  - **Сеть и диагностика / Network Lab** открывает отдельный экран диагностики.
- Минимальный Android API: **24 (Android 7.0)**.
- Поддерживаемые ABI для раздельных APK: `armeabi-v7a`, `arm64-v8a`, `x86`, `x86_64`.

### ByeDPI и маршрутизация сервисов

- Используется локальный Android `VpnService`, ByeDPI SOCKS5 и `hev-socks5-tunnel`. Это локальная обработка трафика, а не удалённый VPN: сама по себе она не скрывает публичный IP и не шифрует весь трафик до удалённого сервера.
- YouTube, Discord и Telegram запускаются в отдельных Android-процессах ByeDPI на loopback-портах `18101`, `18102`, `18103`. Разделение процессов изолирует process-global native state upstream ByeDPI.
- В закреплённый `hev-socks5-tunnel` добавлена нативная TCP-диспетчеризация: DNS A/AAAA и CNAME-наблюдения с TTL связывают hostname/IP с сервисом, после чего уверенно классифицированные TCP-потоки могут направляться в соответствующий worker.
- Worker публикуется в таблицу маршрутов только после SOCKS handshake и service-specific probe. Если worker не готов или падает, новые потоки используют общий безопасный SOCKS-маршрут; доступный worker может быть проверен и восстановлен позднее.
- DNS-кэш ограничен по размеру и TTL и сбрасывается при изменении наблюдаемого fingerprint физической сети, IP-адресов или DNS resolver.
- Неизвестные, устаревшие и неоднозначные назначения не угадываются: они идут по общему маршруту.

**Ограничения маршрутизации:** текущая отдельная диспетчеризация относится к TCP. UDP/QUIC (включая Discord voice и HTTP/3), DoH/DoT, DNS-over-TCP, IP-literal и назначения, которые нельзя уверенно связать с hostname, не получают отдельный service worker и остаются на общем маршруте. ECH может скрывать SNI; полноценная IP-фрагментация и общая TCP-реассемблировка не заявляются как готовые функции.

### Проверки сервисов и выбор стратегий

- Portable Kotlin core содержит независимые слоты стратегий и health-state для YouTube, Discord и Telegram.
- Реализованы service-specific HTTPS/DC probes через локальный SOCKS, задержка/cooldown и hysteresis для переходов состояния.
- Кандидатная стратегия проверяется в отдельном процессе, не меняя активный профиль во время испытания. Для принятия требуются два успешных раунда; после live apply выполняется повторная проверка, а при сбое предусмотрен возврат к last-known-good.
- При отказе отдельного worker новые соединения переводятся на общий маршрут; после восстановления возможна повторная проверка и публикация worker.
- Каталог правил классификации также содержит Instagram, TikTok, X/Twitter, Facebook/Messenger, WhatsApp, Twitch, Spotify и Roblox. Наличие доменов в каталоге **не означает**, что для этих приложений уже настроены отдельные живые workers, стратегии или полноценные проверки.

### AmneziaWG

- В сборку включается официальный Android userspace backend AmneziaWG.
- Есть отдельный экран импорта `.conf`, запрос Android VPN permission, подключение/отключение и отображение состояния туннеля.
- AmneziaWG использует отдельный Android VPN tunnel; его нельзя одновременно запустить вместе с KSZ ByeDPI VPN через второй VPN slot.
- При активном AmneziaWG отдельный foreground service может держать локальный MTProto relay без второго VPN. Его исходящие сокеты намеренно не вызывают `VpnService.protect()`, поэтому Android направляет их через текущий AWG TUN.
- Автоматический резерв MTProto включается только если AWG-конфигурация содержит полный IPv4-маршрут (`0.0.0.0/0` или эквивалентную пару /1). Для split-tunnel профилей fallback не объявляется активным.
- Импорт и сборка backend реализованы; реальное подключение, маршрутизация Telegram через конкретный пользовательский конфиг и стабильность на устройстве ещё требуют device-level проверки.

### Telegram MTProto relay — экспериментальная функция

- Реализованы obfuscated2 init inspection, AES-CTR contexts, DC endpoint map, abridged/intermediate packet framing и WebSocket binary framing.
- Есть loopback listener на `127.0.0.1`, TLS WebSocket relay с hostname verification и TCP fallback; исходящие relay sockets защищаются от повторного попадания в TUN.
- Секрет создаётся локально и хранится с AES-GCM через Android Keystore; предусмотрена миграция старого plaintext preference.
- В режиме ByeDPI listener запускается вместе с KSZ VPN и выводит relay-сокеты из своего TUN. В режиме AmneziaWG listener работает в отдельном foreground service, а исходящие relay-сокеты остаются внутри AWG TUN.
- Кнопка Telegram доступна в обоих режимах, когда соответствующий локальный listener поднят. Telegram должен импортировать локальную proxy-ссылку; один только запуск listener не переключает Telegram на прокси автоматически.
- Добавлены listener/relay health checks, watchdog, проверка obfuscated2 handshake до Telegram DC и восстановление listener/session после сбоя. При обрыве активной сессии Telegram должен переподключиться.
- Автоматические тесты проверяют core и wiring/recovery. Протокольные проверки транспорта не доказывают авторизацию аккаунта, отправку сообщений, звонки или доставку медиа.

**Не завершено для MTProto:** нет полноценного экрана состояния/счётчика клиентов и отдельного переключателя relay; не пройдены реальные device-level тесты импорта прокси, входа, сообщений, медиа, reconnect и Wi-Fi/mobile handover на Xiaomi 15T / Android 16. Реализация relay минимальная, не полная копия tg-ws-proxy: нет worker pools, Cloudflare fronting, fake TLS camouflage и H2 fallback. Функция остаётся экспериментальной.

### Network Lab и IPv4/IPv6

- Экран диагностики проверяет подтверждённые физические Android-сети, исключая VPN transport.
- Есть DNS/TCP/TLS проверки для IPv4 и IPv6 по выбранным endpoint-ам, режимы AUTO, AUTO_FAILOVER, IPv4-only и IPv6-only.
- Результаты можно скопировать или сохранить в `.txt`.
- При неоднозначности underlying physical route (например, несколько одновременно подтверждённых физических сетей) автоматическое применение семейства адресов ограничивается, чтобы не угадывать маршрут.
- Это endpoint connectivity diagnostics, а не доказательство работы полного протокола конкретного приложения. Telegram в обычном Network Lab HTTPS-проверке не равен MTProto session test.

### Автовосстановление

- Для MTProto listener/relay реализован watchdog и восстановление listener/session.
- Для отдельных service workers предусмотрены проверки готовности, fail-to-shared fallback и повторная проверка после восстановления.
- Более общие portable recovery policies для сетей и профилей существуют, но не все сценарии автоматически применяются Android `VpnService`. Не следует считать полную автономную смену всех сетевых профилей завершённой без device tests.

## Что подтверждено автоматическими проверками

В workflow `.github/workflows/android-engine-apk.yml` выполняются:
- portable Kotlin core unit tests;
- native per-service route classifier test;
- generated Android service failover wiring test;
- MTProto listener and TUN route recovery wiring test;
- Android APK build;
- release keystore validation и release signing, если настроены GitHub Actions Secrets;
- раздельные ABI builds и проверка, что в каждом APK присутствуют native libraries только целевой ABI;
- staging APK/source bundle, size reports и SHA-256 checksums.

Последние успешные шаги нужно смотреть в [GitHub Actions](https://github.com/kote51/KoteStrategyZ-Mobile/actions). Статус `queued` или `in_progress` не является готовым релизом. Текущий workflow должен завершить все четыре ABI-сборки и загрузить артефакты, прежде чем можно утверждать, что набор APK готов.

## Что ещё не подтверждено на реальном устройстве

- Полный end-to-end результат YouTube / Discord / Telegram после новых изменений и независимых workers.
- Реальный импорт AmneziaWG-конфига, соединение и восстановление после смены сети.
- MTProto proxy import в Telegram, авторизация, сообщения, медиа и reconnect.
- Wi-Fi/mobile handover и поведение на разных Android-прошивках и ABI.
- Стабильность длительной работы, расход батареи и фоновые ограничения Android.

Известная исходная проверка на Xiaomi 15T / Android 16: на Wi-Fi YouTube и Discord работали, Telegram — нет; на мобильной сети МегаФон при включённом IPv6 в приложении YouTube работал, Discord и Telegram — нет. Это результаты прежнего baseline, а не подтверждение текущей ветки.

## Сборка и подпись

CI собирает universal APK и отдельные APK для четырёх ABI. Release keystore передаётся только через GitHub Actions Secrets; файл ключа и пароли не хранятся в репозитории. Один постоянный ключ должен использоваться для всех ABI и последующих обновлений. Если секреты подписи отсутствуют, workflow явно переключается на debug APK — такой файл нельзя выдавать за подписанный release.

Для обновления поверх установленной версии должны совпадать package ID и signing certificate. Первый переход с debug-версии на release-подпись может потребовать переустановки. Подробности: [docs/ANDROID_UPDATES.md](docs/ANDROID_UPDATES.md).

## Сборка локально

CI использует JDK 17, Android SDK/NDK и скрипт подготовки upstream. Для воспроизведения сборки используйте workflow и закреплённые версии в `.github/workflows/android-engine-apk.yml` и `scripts/prepare-engine.sh`. Не запускайте Gradle напрямую до подготовки upstream дерева и submodules.

## Репозиторий и статус разработки

- Исходный код: https://github.com/kote51/KoteStrategyZ-Mobile
- Рабочая ветка разработки: `fix/ksz-network-routing-foundation`
- Pull Request: https://github.com/kote51/KoteStrategyZ-Mobile/pull/2
- Основная ветка `main` остаётся базовой; изменения разработки проверяются через PR.

## Лицензия

Соблюдайте GPL-3.0 upstream ByeDPIAndroid и лицензии всех включённых зависимостей. При публикации бинарных файлов прикладывайте соответствующий исходный код, upstream notices и license files.
