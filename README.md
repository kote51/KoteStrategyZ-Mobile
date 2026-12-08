# KoteStrategyZ Mobile — 0.4.0-engine-alpha

**Статус: первый этап с реальным Android DPI-движком; APK ещё не собран в этой среде.**

Вместо пустой VPN-оболочки сборка использует проверенную архитектуру ByeDPIAndroid:
локальный Android `VpnService` + ByeDPI SOCKS5 + `hev-socks5-tunnel`. Это не удалённый VPN:
трафик обрабатывается на телефоне, не отправляется на сторонний VPN-сервер,
не шифруется дополнительным туннелем и не скрывает ваш IP.

## Что уже предусмотрено в сборке 0.4.0

- Настоящий upstream Android-транспорт ByeDPI, а не имитация переключателями.
- Сборка нативных компонентов через Android NDK/CMake и upstream Gradle wrapper.
- Брендирование имени приложения и уведомления как KoteStrategyZ Mobile.
- Автоматическая сборка APK через GitHub Actions.
- Публикация APK, SHA-256 и архива соответствующего исходного кода с submodules.

## Совместимость Android

Целевой минимум проекта — Android 5.0 (API 21). Стратегическая логика вынесена в отдельный Android-независимый Kotlin-модуль `:core`. Для него добавлены Gradle-сборка, регрессионные тесты и отдельный GitHub Actions workflow.

Это пока **целевая политика, а не подтверждённая совместимость APK**: upstream ByeDPIAndroid и его native-зависимости должны пройти проверку minSdk, ABI и запуск на старых версиях. План и ограничения: [docs/ANDROID_COMPATIBILITY.md](docs/ANDROID_COMPATIBILITY.md).

## Что пока НЕ готово

- Раздельная классификация YouTube / Discord / Telegram.
- Независимый авто-подбор и откат стратегии для каждого сервиса.
- Гарантированная обработка Discord voice, UDP и QUIC.
- Проверка на Xiaomi / Android 16 и на сети пользователя.

То есть 0.4.0 — рабочая общая основа обхода DPI, но ещё не финальный KoteStrategyZ с независимыми профилями.

## Как получить APK на Windows

Для публикации проекта один раз нужны Git for Windows и GitHub CLI (`gh`), а также вход в GitHub через `gh auth login`. Затем распакуйте архив, откройте PowerShell в папке `KoteStrategyZ-Mobile` и выполните:

```powershell
Set-ExecutionPolicy -Scope Process Bypass
.\publish-to-github.ps1
```

Скрипт создаст приватный репозиторий `KoteStrategyZ-Mobile` и отправит туда проект. После этого откройте вкладку **Actions**, запустите **KoteStrategyZ Mobile — engine APK** через **Run workflow** и скачайте artifact `KoteStrategyZ-Mobile-0.4.0-engine-alpha`. Внутри будут APK, SHA-256 и соответствующий исходный код.

Workflow сам клонирует ByeDPIAndroid с Git submodules, патчит только имя/идентификатор приложения и собирает его. В этой среде исходящий доступ к GitHub и Android SDK отсутствуют, поэтому я не могу честно приложить уже собранный APK или сказать, что workflow был выполнен.

## Лицензия

Движок ByeDPIAndroid распространяется под GPL-3.0. В сборке сохраняются upstream LICENSE, submodules и исходный код; при распространении APK необходимо предоставлять соответствующий исходный код и соблюдать лицензии зависимостей.
