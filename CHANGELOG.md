# История изменений

Все заметные изменения проекта `vyspot` фиксируются в этом файле.

## [Unreleased]

### 🐛 Исправлено
- **Запуск на Android 14–17 arm64 (ARM64 pointer tagging / TBI / MTE, OPPO Find X9 Ultra / ColorOS 17):** передача сырого указателя `Box::into_raw` в JNI заменена на потокобезопасный реестр монотонных положительных дескрипторов `EngineRegistry` в Rust (`libvyspot_dataplane.so`), а проверки дескрипторов в `DataplaneJni` и `SessionStateMachine` защищены от отрицательных значений и `double-close`.
- **Вызов `TetheringManager.startTethering` / `stopTethering` на Android 16–17:** рефлексивный поиск перегрузок в `helper.dex` переведён с поиска по числу аргументов на строгую проверку типов параметров (`TetheringRequest`, `Executor`, `Callback` с резервным откатом на `int`-перегрузку), что устраняет `IllegalArgumentException` при разном порядке методов ART.
- **UDP DNS `:53` после переподключения (hot re-pinning):** в `DnsHijacker` добавлен `borrow_and_update()` для `epoch_rx`, устраняющий мгновенную отмену последующих UDP DNS-запросов после смены ноды VPN или цикла `EgressGate`.
- **Запрос Root-прав (Magisk, KernelSU / KernelSU-Next / SukiSU, APatch, SuperSU):** добавлен модуль `RootShell` с 30-секундным таймаутом подтверждения диалога Magisk, каскадом флагов (`--mount-master` -> `-mm` -> `-c` -> `0 sh -c`) без спама повторными диалогами при отказе, копированием `helper.dex` из `cacheDir` без `stdin`-гонки, поддержкой скрытого `su` в KernelSU/APatch, каскадным fallback на Wireless ADB в режиме `auto` и кнопкой «Подключить Root (su)» на Главной и в Настройках.
- **Полная ширина фоновых блоков в настройках:** в `ExpressiveGroup` (`packages/kequi`) и карточках `SettingsTab` включён `CrossAxisAlignment.stretch`, исправляющий суженные подложки у «Окна переподключения», «Цветового пресета» и «Шрифта» (особенно заметные в теме AMOLED Pure Black).

### ✨ Новое
- **Запрос разрешения на уведомления (`POST_NOTIFICATIONS`):** добавлен диалог запроса уведомлений при старте, при случайном закрытии, при возврате в приложение (`onResume`) и перед сопряжением Wireless ADB / запуском сессии, а также баннер на Главной и строка «Уведомления» в `Service Doctor`.
- **Фирменная иконка и splash-экран:** адаптивная + `monochrome` (Material You) иконка в плоском геометрическом стиле и фирменной палитре, объединённой с `vysh` и `vyttery`.
- **Сжатие APK и `helper.dex`:** сборка `helper.dex` переведена на `R8` (`-19.9%` размера), включён `R8 fullMode` и `--obfuscate --split-debug-info`, добавлен пайплайн постобработки `tool/shrink_apk.sh` (deflate level 9, `zipalign -f -p 4`, `apksigner verify` и проверка валидности пути иконки через `aapt2 dump badging`).
- **Обновлённый CI, rolling `nightly` и CLI-релизы:** единый composite action, скользящий pre-release `nightly` на каждый коммит с кодом в `main`, отдельные циферные релизы `vX.Y.Z` из `CHANGELOG.md` (`tool/release/make_notes.py`, `prepare_release.sh`, `publish_release.sh`), метаданные `fastlane/` и расширенный набор unit- и widget-тестов.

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

[Unreleased]: https://github.com/vyto4ka/vyspot/compare/v0.0.3...HEAD
[0.0.3]: https://github.com/vyto4ka/vyspot/compare/v0.0.2...v0.0.3
[0.0.2]: https://github.com/vyto4ka/vyspot/compare/v0.0.1...v0.0.2
[0.0.1]: https://github.com/vyto4ka/vyspot/releases/tag/v0.0.1
