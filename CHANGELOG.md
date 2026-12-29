# История изменений

Все заметные изменения проекта `vyspot` фиксируются в этом файле.

## [Unreleased]

<!-- Добавляйте сюда изменения для следующего релиза -->

## [0.1.0] - 2026-12-29
> Первая стабильная рабочая версия: прозрачная раздача VPN на Android 12–17, фирменная иконка, Root, сжатие APK и обновлённый интерфейс

### Исправлено
- **Запуск на Android 14–17 arm64 (ARM64 pointer tagging / TBI / MTE, OPPO Find X9 Ultra / ColorOS 17):** передача сырого указателя из Rust в JNI заменена на потокобезопасный реестр монотонных положительных дескрипторов `EngineRegistry`, а проверки дескрипторов в `DataplaneJni` и `SessionStateMachine` защищены от отрицательных значений и повторного закрытия.
- **Переключение upstream тетеринга на `testtunN` (Android 12–17 / ColorOS 17):** контекст `helper.dex` перебазирован на `com.android.shell` (`mAttributionSource` / `mOpPackageName`) для всех системных сервисов, добавлена строгая регистрация keep-alive `requestNetwork(TRANSPORT_TEST)` до `setupTestNetwork`, DNS-конфигурация `LinkProperties`, сброс устаревшего `setPreferTestNetworks` (`false -> true`), принудительный перезапуск уже активной точки доступа, резервный запуск и остановка SoftAP через `WifiManager` и обязательная проверка `Current upstream interface(s)` по `dumpsys tethering` с откатом при утечке на мобильную сеть.
- **Выбор перегрузок `TetheringManager.startTethering` / `stopTethering` на Android 16–17:** рефлексивный поиск методов в `helper.dex` переведён на строгую проверку типов параметров, что устраняет `IllegalArgumentException` при разном порядке методов в ART.
- **UDP DNS `:53` после переподключения (hot re-pinning):** в `DnsHijacker` добавлен `borrow_and_update()` для `epoch_rx`, устраняющий отмену последующих UDP DNS-запросов после смены узла VPN или срабатывания `EgressGate`.
- **Запрос Root-прав (Magisk, KernelSU / KernelSU-Next / SukiSU, APatch, SuperSU):** добавлен модуль `RootShell` с 30-секундным ожиданием диалога Magisk, каскадом флагов без спама повторными запросами при отказе, безопасным копированием `helper.dex` через `cacheDir`, поддержкой скрытого `su` и автоматическим откатом на Wireless ADB в режиме `auto`.
- **Вёрстка экрана настроек и клиентов:** в `ExpressiveGroup` (`packages/kequi`) и карточках `SettingsTab` включён `CrossAxisAlignment.stretch` (исправлены суженные подложки в AMOLED Pure Black), а в списке клиентов символы стрелок заменены на векторные иконки.

### Новое
- **Запрос разрешения на уведомления (`POST_NOTIFICATIONS`):** добавлен диалог запроса при старте, повторный показ при случайном закрытии или возврате в приложение, проверка перед сопряжением Wireless ADB и запуском раздачи, баннер на Главной и строка в Service Doctor.
- **Фирменная иконка и splash-экран:** адаптивная и монохромная (Material You) иконка в плоском геометрическом стиле в общей палитре с `vysh` и `vyttery`.
- **Сжатие APK и `helper.dex`:** сборка `helper.dex` переведена на R8, включён R8 fullMode и разделение отладочной информации, добавлен пайплайн `tool/shrink_apk.sh` с проверкой `aapt2 dump badging` и 16 КБ выравнивания ELF.
- **CI, rolling `nightly`, CLI-релизы и документация:** скользящий pre-release `nightly`, версионные релизы `vX.Y.Z` из `CHANGELOG.md`, метаданные `fastlane/`, обновлённый `README.md` со скриншотами и расширенный набор тестов.

## [0.0.3] - 2026-12-28
> Удержание состояния ошибки старта, диагностика Rust JNI и копирование отчёта

### 🐛 Исправлено
- **Удержание состояния ошибки запуска:** устранено стирание `PHASE_ERROR` за один кадр и мигание уведомления Foreground Service — `MainActivity` запускает `VyspotForegroundService` только после успешного `startSession` и не вызывает `launchStop` при ошибке старта.
- **Безопасная обработка дескриптора при ошибке в Rust dataplane:** при отказе регистрации `AsyncFd::register` владение файловым дескриптором возвращается без риска `double-close`.

### ✨ Новое
- **Диагностика запуска Rust JNI и 7 этапов старта:** добавлены JNI-метод `nativeGetLastStartError`, подробная диагностика `fcntl` / `fstat` / `readlink` / `AsyncFd::register`, сохранение ошибки `System.loadLibrary` и пошаговое логирование всех этапов запуска с выводом точной причины отказа на экран.
- **Копирование диагностического отчёта в один тап:** буфер логов расширен до 500 строк (с миллисекундами и `logcat`), а в карточку ошибки и экран журнала добавлена кнопка копирования полного отчёта.

## [0.0.2] - 2026-12-28
> Исправление спаривания Wireless ADB (Conscrypt SPAKE2+) и загрузки `helper.dex`

### 🐛 Исправлено
- **Спаривание встроенного Wireless ADB:** добавлен `org.conscrypt:conscrypt-android:2.5.3` с правилами R8 и обновлён `libadb-android` до `3.1.1` для корректного экспорта ключевого материала TLS 1.3 без обращения к заблокированным Hidden API.
- **Передача и запуск `helper.dex`:** доставка DEX через `AdbStream` переведена на потоковый ASCII Base64 со строкой-сентинелом и подтверждением спавна без зависимости от `half-close` и PTY; исправлен синтаксис POSIX `sh` при фоновом запуске `setsid app_process` во всех режимах привилегий.

### 🛠 Улучшено
- **Обнаружение порта спаривания NSD:** добавлено живое отслеживание смены порта беспроводной отладки по NSD и фильтрация локальных сетевых интерфейсов устройства.

## [0.0.1] - 2026-12-28
> Первая тестовая сборка прозрачной безрутовой раздачи VPN на Android

### ✨ Новое
- **Userspace-движок `libvyspot_dataplane.so` (Rust):** пакетная обработка поверх `smoltcp` и `tokio` с привязкой исходящих сокетов через NDK `android_setsocknetwork` (без `SO_BINDTODEVICE`), `TCP MSS Clamping`, `UDP NAT`, перехватом DNS `*:53` на резолвер `keqdroid` (`172.19.0.2:53` / `FakeIP`), блокировкой клиентского `DoT :853`, локальными ответами `ICMP`, режимом `SOCKS5 Upstream` (`127.0.0.1:1080`) и резервным `Local Proxy Fallback`.
- **Привилегированный модуль `helper.dex` (`UID 2000`):** изолированный control-plane на чистой Java 17 без загрузки `.so` внутри `UID 2000` для управления `TestNetworkManager`, `setPreferTestNetworks`, штатным `TetheringManager` и таблицей соседей ARP/NDP.
- **Android-сервис и источники привилегий:** `VyspotForegroundService`, двухшаговый `Self-Probe` для защиты от блокировки `keqdroid:outside-vpn`, атомарный Kill Switch `EgressGate`, поддержка внешнего `Shizuku` (`Shizuku-API`), встроенного `Wireless ADB` без `BIND_ACCESSIBILITY_SERVICE` и `Root`.
- **Интерфейс Flutter + `packages/kequi`:** Material 3 Expressive, Material You / AMOLED Black, локализация RU / EN, управление режимами и мониторинг сессии, а также автоматическая сборка APK в GitHub Actions.

[Unreleased]: https://github.com/vyto4ka/vyspot/compare/v0.1.0...HEAD
[0.1.0]: https://github.com/vyto4ka/vyspot/compare/v0.0.3...v0.1.0
[0.0.3]: https://github.com/vyto4ka/vyspot/compare/v0.0.2...v0.0.3
[0.0.2]: https://github.com/vyto4ka/vyspot/compare/v0.0.1...v0.0.2
[0.0.1]: https://github.com/vyto4ka/vyspot/releases/tag/v0.0.1
