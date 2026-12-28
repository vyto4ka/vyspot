# vyspot

Прозрачная раздача VPN без root-прав на Android через штатную точку доступа Wi-Fi, USB-модем (RNDIS / NCM) и USB-C Ethernet с маршрутизацией трафика в [Lemonochka/keqdroid](https://github.com/Lemonochka/keqdroid) или любой системный `VpnService` и нормализацией `TTL = 64` (`HLIM = 64`).

## Скачать

Готовые APK публикуются в разделе **[Релизы (Releases)](https://github.com/vyto4ka/vyspot/releases)** (последняя сборка — **[Latest Release](https://github.com/vyto4ka/vyspot/releases/latest)**):

- `vyspot-<version>-arm64-v8a.apk` — для большинства современных 64-битных Android-устройств;
- `vyspot-<version>-armeabi-v7a.apk` — для старых и бюджетных устройств с 32-битным Android;
- `SHA256SUMS.txt` — контрольные суммы файлов релиза.

> Предварительные сборки `0.0.x` пока подписываются стандартным debug-ключом Android SDK без релизного keystore (при переходе на боевую подпись потребуется переустановка поверх тестовой версии).

## Как это работает

Стандартный Android Tethering отправляет транзитный трафик подключённых устройств по отдельной таблице маршрутизации напрямую в мобильный интерфейс (`rmnet_data`), минуя активный `VpnService` и уменьшая `TTL` клиентских пакетов на единицу.

`vyspot` поднимает изолированный системный `TestNetwork` (`testtunN`) через привилегии `UID 2000` (ADB / Shizuku) и переключает штатный `TetheringManager` на него вызовом `setPreferTestNetworks(true)`:

1. Подключённые по Wi-Fi, USB или Ethernet устройства получают обычные настройки по DHCP / SLAAC без установки прокси или клиентских программ.
2. Ядро Android заворачивает транзитный трафик клиентов в `testtunN` (`MTU 1400` под `keqdroid`).
3. Высокопроизводительный userspace-стек `libvyspot_dataplane.so` (Rust, `smoltcp` + `tokio`), работающий в пространстве `App UID`, терминирует TCP (с `MSS Clamping`) и UDP NAT, перехватывает DNS `*:53` на внутренний резолвер `keqdroid` (`172.19.0.2:53` с сохранением `FakeDNS / FakeIP`), блокирует клиентский `DoT (:853)` и привязывает исходящие сокеты к сети VPN через NDK `android_setsocknetwork(vpnHandle, fd)`.
4. Весь исходящий трафик уходит с телефона от лица процесса `com.vyto4ka.vyspot` с нормализованным `TTL = 64` (`HLIM = 64`), корректно проходит `OwnerGuard` в `keqdroid` и поддерживает отдельные правила маршрутизации для раздачи.

## Основные режимы работы

- **Системный VPN / keqdroid TUN:** основной прозрачный режим. Включает двухшаговый `Self-Probe` для защиты от блокировки `keqdroid:outside-vpn` при раздельном туннелировании, атомарный `EgressGate` Kill Switch (`< 1 мс`) и горячее переподключение при смене ноды (`Hot Re-pinning`).
- **SOCKS5 прокси keqdroid (`127.0.0.1:1080`):** сценарий, при котором сам смартфон ходит в сеть напрямую без VPN, а весь трафик клиентов хотспота прозрачно заворачивается через `testtunN` в порт `LAN прокси` (`CONNECT` + `UDP ASSOCIATE`) запущенного `keqdroid`.
- **Local Proxy Fallback:** резервный локальный сервер `SOCKS5 + HTTP CONNECT + /proxy.pac` на одном порту для устройств на старых версиях Android без `setPreferTestNetworks` или без доступа к `UID 2000`.

## Источники привилегий UID 2000

- **Внешний Shizuku (`Shizuku-API`):** запуск в один тап при установленном `Shizuku`, `Shizuku-Next`, `ShizukuPlus`, `Stellar`, `AxManager` или `Sui` (без перезапуска `adbd`).
- **Встроенный Wireless ADB:** автономная работа без сторонних менеджеров. Требует однократного ручного ввода 6-значного кода сопряжения прямо в уведомлении шторки (приложение не использует `BIND_ACCESSIBILITY_SERVICE` и `QUERY_ALL_PACKAGES`), поддерживает холодный старт после перезагрузки без подключения к Wi-Fi на Android 11–16 и скрытие пункта «Для разработчиков» для банковских приложений.
- **Root (`su`):** прямой запуск `helper.dex` на рутованных устройствах.

## Стек и структура проекта

- `lib/` и `packages/kequi/` — интерфейс на Flutter 3.50+ / Riverpod 3 и автономном UI-модуле `kequi` (Material 3 Expressive, GLSL-шейдеры, Material You, AMOLED Black, локализация RU / EN).
- `android/app/` — Kotlin `VyspotForegroundService`, `UpstreamMonitor`, `PrivilegeCoordinator`, встроенный клиент `libadb-android`, `ServiceDoctor`, `HotspotQuickTileService` и нативный `cpu_affinity.c`.
- `android/helper/` — изолированный модуль управления `TestNetworkManager` и `TetheringManager` на чистой Java 17, компилируемый через `d8` в `assets/helper/helper.dex` без загрузки `.so` внутри `UID 2000`.
- `rust/vyspot-dataplane/` — пакетный движок `libvyspot_dataplane.so` на Rust (`smoltcp`, `tokio`, `socket2`, `jni`).
- `docs/` — подробная документация: [CONCEPT.md](docs/CONCEPT.md), [TZ.md](docs/TZ.md), [KEQDROID_INTEGRATION_AND_STACK.md](docs/KEQDROID_INTEGRATION_AND_STACK.md), [CONTRACTS.md](docs/CONTRACTS.md).

## Локальная сборка и тесты

Требования: Flutter `3.47+`, JDK `21`, Android SDK (`platforms;android-36`, `build-tools;35.0.0`, `ndk;28.2.13676358`, `cmake;3.22.1`), Rust `stable` с таргетами `aarch64-linux-android` и `armv7-linux-androideabi`, `cargo-ndk`.

```bash
# 1. Тесты и кросс-сборка Rust Dataplane
cargo test --manifest-path rust/vyspot-dataplane/Cargo.toml
cargo clippy --manifest-path rust/vyspot-dataplane/Cargo.toml --all-targets -- -D warnings
bash tool/build_rust_android.sh all

# 2. Тесты и сборка привилегированного helper.dex
bash tool/build_helper_dex.sh

# 3. Проверка и тесты Flutter + kequi
flutter pub get
flutter analyze --no-fatal-infos
flutter test
flutter test packages/kequi

# 4. Unit-тесты Android-слоя и сборка раздельных APK по архитектурам
./android/gradlew -p android :app:testDebugUnitTest
flutter build apk --release --target-platform android-arm64
flutter build apk --release --target-platform android-arm
```

При отсутствии `android/key.properties` сборка `--release` автоматически использует стандартный локальный `debug`-ключ Android SDK, чтобы готовые APK сразу устанавливались на устройство.

## Лицензия

Проект распространяется на условиях [GNU Affero General Public License v3.0](LICENSE) (`AGPL-3.0`). Шрифты `Comfortaa`, `Montserrat` и `Rubik` поставляются по лицензии SIL Open Font License 1.1 (`assets/fonts/*-OFL.txt`).
