<p align="center">
  <img src="docs/images/icon.png" alt="vyspot icon" width="120" />
</p>

<h1 align="center">vyspot</h1>

<p align="center">
  Прозрачная раздача VPN без root-прав на Android через штатную точку доступа Wi-Fi, USB-модем (RNDIS / NCM) и USB-C Ethernet с маршрутизацией трафика в <a href="https://github.com/Lemonochka/keqdroid">Lemonochka/keqdroid</a> или любой системный <code>VpnService</code> и нормализацией <code>TTL = 64</code> (<code>HLIM = 64</code>).
</p>

<p align="center">
  <a href="https://github.com/vyto4ka/vyspot/actions/workflows/ci.yml"><img src="https://github.com/vyto4ka/vyspot/actions/workflows/ci.yml/badge.svg" alt="CI" /></a>
  <a href="https://github.com/vyto4ka/vyspot/releases/latest"><img src="https://img.shields.io/github/v/release/vyto4ka/vyspot?label=release" alt="Latest Release" /></a>
  <a href="https://github.com/vyto4ka/vyspot/releases/tag/nightly"><img src="https://img.shields.io/badge/nightly-pre--release-orange" alt="Nightly" /></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-AGPL--3.0-blue" alt="AGPL-3.0" /></a>
</p>

## Скачать

Готовые сборки публикуются в разделе **[Релизы (Releases)](https://github.com/vyto4ka/vyspot/releases)** в двух каналах:

- **Стабильные релизы (`vX.Y.Z`)** — **[Latest Release](https://github.com/vyto4ka/vyspot/releases/latest)**: выпускаются вручную по мере накопления изменений с подробным описанием из [CHANGELOG.md](CHANGELOG.md).
- **Ночные сборки (`nightly`)** — **[Nightly Pre-Release](https://github.com/vyto4ka/vyspot/releases/tag/nightly)**: обновляемая rolling-сборка на каждый кодовый коммит в ветку `main` со списком коммитов с последнего стабильного релиза (помечена как `pre-release` и не перекрывает `Latest Release`).

Состав файлов в каждом релизе:

- `vyspot-<version>-arm64-v8a.apk` — для большинства современных 64-битных Android-устройств (рекомендуется);
- `vyspot-<version>-armeabi-v7a.apk` — для старых и бюджетных устройств с 32-битным Android;
- `SHA256SUMS.txt` — контрольные суммы файлов релиза.

> Предварительные сборки `0.0.x` (и `nightly`) без настроенного релизного keystore подписываются стандартным debug-ключом Android SDK — при переходе на боевую подпись потребуется переустановка поверх тестовой версии.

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

Требования: Flutter `3.50+`, JDK `21`, Android SDK (`platforms;android-36`, `build-tools;35.0.0`, `ndk;28.2.13676358`, `cmake;3.22.1`), Rust `stable` с таргетами `aarch64-linux-android` и `armv7-linux-androideabi`, `cargo-ndk`.

```bash
# 1. Тесты и кросс-сборка Rust Dataplane
cargo fmt --manifest-path rust/vyspot-dataplane/Cargo.toml --check
cargo test --manifest-path rust/vyspot-dataplane/Cargo.toml
cargo clippy --manifest-path rust/vyspot-dataplane/Cargo.toml --all-targets -- -D warnings
bash tool/build_rust_android.sh all

# 2. Тесты и сборка привилегированного helper.dex
bash tool/build_helper_dex.sh

# 3. Проверка и тесты Flutter + kequi
flutter pub get
dart format --output=none --set-exit-if-changed lib test packages/kequi/lib packages/kequi/test
flutter analyze --no-fatal-infos
flutter test
flutter test packages/kequi

# 4. Unit-тесты Android-слоя и сборка сжатых APK по архитектурам
./android/gradlew -p android :app:testDebugUnitTest
bash tool/shrink_apk.sh arm64-v8a dist/vyspot-arm64-v8a.apk
bash tool/shrink_apk.sh armeabi-v7a dist/vyspot-armeabi-v7a.apk
```

Для релизной подписи скопируйте [android/key.properties.example](android/key.properties.example) в `android/key.properties`. При его отсутствии сборка `--release` автоматически использует стандартный локальный `debug`-ключ Android SDK, чтобы готовые APK сразу устанавливались на устройство.

## Выпуск релиза из CLI

Стабильные релизы (`vX.Y.Z`) отделены от rolling-сборок `nightly` и запускаются одной командой после подготовки коммита:

```bash
# 1. Обновить pubspec.yaml, перенести [Unreleased] в CHANGELOG.md и создать fastlane-ченджлоги
bash tool/release/prepare_release.sh 0.0.4

# 2. Проверить/дополнить описания (включая en-US) и закоммитить подготовку в main
git add pubspec.yaml CHANGELOG.md fastlane/metadata/android/ru-RU/changelogs/ fastlane/metadata/android/en-US/changelogs/
git commit -m "Подготовка релиза v0.0.4"
git push origin main

# 3. Проверить готовность и запустить сборку релиза (создаст и отправит аннотированный тег v0.0.4)
bash tool/release/publish_release.sh --dry-run
bash tool/release/publish_release.sh
```

Флаги `publish_release.sh`: `--dry-run` (только проверки без изменений), `--push-main` (предварительно запушить локальный `main`), `--dispatch` (запуск `release.yml` через `gh workflow run`), `--prerelease` (пометить релиз как pre-release).

## Документация и сообщество

- [История изменений (CHANGELOG.md)](CHANGELOG.md)
- [Руководство контрибьютора (CONTRIBUTING.md)](CONTRIBUTING.md)
- [Политика безопасности (SECURITY.md)](SECURITY.md)

## Лицензия

Проект распространяется на условиях [GNU Affero General Public License v3.0](LICENSE) (`AGPL-3.0`). Шрифты `Comfortaa`, `Montserrat` и `Rubik` поставляются по лицензии SIL Open Font License 1.1 (`assets/fonts/*-OFL.txt`).
