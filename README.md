<div align="center">

<img src="docs/images/icon.png" width="96" alt="vyspot">

# vyspot

**Прозрачная раздача VPN на Android через Wi-Fi, USB и Ethernet без root-прав**

[![Release](https://img.shields.io/github/v/release/vyto4ka/vyspot?label=release&color=1F7A5C)](../../releases/latest)
[![Nightly](https://img.shields.io/github/v/release/vyto4ka/vyspot?include_prereleases&label=nightly&color=FC7109)](../../releases/tag/nightly)
![Android](https://img.shields.io/badge/Android-8.0%2B-14523B)
[![License: AGPL-3.0](https://img.shields.io/badge/license-AGPL--3.0-386A20)](LICENSE)

[Скачать](../../releases/latest) · [Ночные сборки](../../releases/tag/nightly) · [Возможности](#возможности) · [Установка](#установка) · [Сборка](#сборка-из-исходников) · [Документация](#документация) · [История изменений](CHANGELOG.md)

</div>

<p align="center">
  <img src="docs/images/dashboard-active.png" width="260" alt="Главный экран vyspot во время активной раздачи VPN">&nbsp;&nbsp;
  <img src="docs/images/clients-active.png" width="260" alt="Список подключённых клиентов и параметры сетевого моста">&nbsp;&nbsp;
  <img src="docs/images/settings-amoled.png" width="260" alt="Настройки vyspot в теме AMOLED Pure Black">
  <br>
  <sub>Главный экран (активная раздача) · Клиенты и параметры моста · Настройки (AMOLED Black)</sub>
</p>

Стандартная раздача интернета в Android отправляет трафик подключённых устройств по отдельной таблице маршрутизации напрямую в мобильный интерфейс, обходя активный VPN и уменьшая TTL пакетов на единицу. vyspot поднимает изолированный системный интерфейс TestNetwork через привилегии UID 2000 (Shizuku, встроенный Wireless ADB или Root) и переводит штатный TetheringManager на него.

Устройства, подключённые по Wi-Fi, USB или Ethernet, получают обычные адреса по DHCP и SLAAC без настройки прокси и установки клиентов. Весь их трафик обрабатывается встроенным userspace-стеком на Rust внутри процесса приложения, уходит в системный VPN (включая [keqdroid](https://github.com/Lemonochka/keqdroid)) с нормализованным TTL 64 и HLIM 64, перехватывает DNS на внутренний резолвер и корректно работает с правилами раздельного туннелирования.

## Возможности

### Режимы раздачи
- Прозрачный мост в системный VPN или keqdroid TUN. Проверяет, не исключён ли сам vyspot из раздельного туннелирования, с помощью двухшаговой проверки Self-Probe, мгновенно перекрывает трафик через EgressGate при обрыве VPN и переподключает сокеты при смене узла.
- Раздача через SOCKS5 прокси keqdroid (127.0.0.1:1080). Сам смартфон при этом выходит в сеть напрямую без VPN, а весь трафик подключённых к точке доступа устройств прозрачно идёт через прокси keqdroid (TCP CONNECT и UDP ASSOCIATE).
- Резервный локальный прокси (SOCKS5, HTTP CONNECT и автоконфигурация /proxy.pac на одном порту) для старых прошивок без TestNetwork или работы без привилегий UID 2000.
- Работа по штатной точке доступа Wi-Fi, USB-модему (RNDIS / NCM) и USB-C Ethernet, нормализация TTL 64 и HLIM 64, перехват DNS 53 с поддержкой FakeIP и блокировка клиентского DNS-over-TLS на порту 853.

### Источники привилегий
- Внешний Shizuku, Shizuku-Next, ShizukuPlus, Stellar, AxManager или Sui. Подключение в один тап без перезапуска adbd.
- Встроенный Wireless ADB. Однократный ручной ввод 6-значного кода сопряжения прямо в уведомлении шторки без служб специальных возможностей и лишних разрешений, с холодным стартом после перезагрузки без Wi-Fi на Android 11–16 и скрытием меню разработчика для банковских приложений.
- Root-доступ для Magisk, KernelSU, KernelSU-Next, SukiSU, APatch и SuperSU с интерактивным запросом прав и поддержкой глобального пространства монтирования.

### Интерфейс и диагностика
- Material 3 Expressive, динамические цвета Material You, цветовые пресеты, чистый чёрный режим AMOLED Pure Black, выбор шрифта, русский и английский языки.
- Мониторинг активных TCP/UDP-потоков, скоростей, таблицы клиентов ARP/NDP и проверка разрешений, уведомлений и ограничений батареи в Service Doctor.
- Встроенный журнал запуска и копирование полного диагностического отчёта без секретов в одно нажатие.

## Установка

Стабильные версии публикуются на странице [релизов](../../releases/latest), а свежие сборки с каждого коммита в main автоматически обновляются в предварительном выпуске [nightly](../../releases/tag/nightly).

Скачайте файл под архитектуру устройства и установите APK:
- arm64-v8a для большинства современных 64-битных смартфонов Android;
- armeabi-v7a для старых и бюджетных 32-битных устройств.

Контрольные суммы лежат рядом в SHA256SUMS.txt. Прозрачный режим TestNetwork требует Android 13–17 (либо Android 11–12L при наличии API setPreferTestNetworks); резервный прокси работает начиная с Android 8.0.

Предварительные сборки 0.0.x пока подписываются стандартным debug-ключом Android SDK. После перехода на постоянный релизный ключ потребуется переустановка поверх тестовой версии.

Установка или обновление подключённого по USB смартфона из терминала:

```bash
gh release download nightly -R vyto4ka/vyspot -p '*arm64-v8a.apk' -D /tmp
adb install -r /tmp/vyspot-nightly-arm64-v8a.apk
```

## Сборка из исходников

Для сборки понадобятся Flutter 3.50+, JDK 21, Android SDK 36 (build-tools 35.0.0, NDK 28.2.13676358, CMake 3.22.1), Rust stable с таргетами aarch64-linux-android и armv7-linux-androideabi, а также cargo-ndk.

Проверки и сборка сжатых APK по архитектурам:

```bash
cargo test --manifest-path rust/vyspot-dataplane/Cargo.toml
cargo clippy --manifest-path rust/vyspot-dataplane/Cargo.toml --all-targets -- -D warnings
bash tool/build_rust_android.sh all
bash tool/build_helper_dex.sh

flutter pub get
flutter analyze --no-fatal-infos
flutter test
flutter test packages/kequi
./android/gradlew -p android :app:testDebugUnitTest

bash tool/shrink_apk.sh arm64-v8a dist/vyspot-arm64-v8a.apk
bash tool/shrink_apk.sh armeabi-v7a dist/vyspot-armeabi-v7a.apk
```

При отсутствии файла android/key.properties сборка автоматически подписывает APK стандартным debug-ключом Android SDK. Пример настройки боевого ключа лежит в [android/key.properties.example](android/key.properties.example).

Подготовка и выпуск стабильного релиза из CLI (после коммита подготовленных изменений в main):

```bash
bash tool/release/prepare_release.sh 0.0.4
# проверьте pubspec.yaml, CHANGELOG.md и fastlane, закоммитьте и отправьте в main
bash tool/release/publish_release.sh
```

## Документация

- [docs/CONTRACTS.md](docs/CONTRACTS.md): контракты обмена между Flutter, Android-сервисом, привилегированным модулем helper.dex и движком Rust.
- [docs/KEQDROID_INTEGRATION_AND_STACK.md](docs/KEQDROID_INTEGRATION_AND_STACK.md): стыковка с keqdroid, ограничения Android 11–17 и технические решения стека.
- [CHANGELOG.md](CHANGELOG.md): история изменений по версиям.
- [CONTRIBUTING.md](CONTRIBUTING.md): структура проекта, правила разработки и проверки.
- [SECURITY.md](SECURITY.md): модель безопасности и порядок сообщения об уязвимостях.

Основные компоненты: [Flutter](https://flutter.dev) · [Riverpod](https://riverpod.dev) · [smoltcp](https://github.com/smoltcp-rs/smoltcp) · [Tokio](https://tokio.rs) · [Shizuku-API](https://github.com/RikkaApps/Shizuku-API) · [libadb-android](https://github.com/MuntashirAkon/libadb-android) · [Conscrypt](https://conscrypt.org).

## Лицензия

vyspot распространяется как свободное программное обеспечение на условиях лицензии [GNU Affero General Public License v3.0](LICENSE) (AGPL-3.0). Шрифты Comfortaa, Montserrat и Rubik в каталоге assets/fonts поставляются по лицензии SIL Open Font License 1.1.
