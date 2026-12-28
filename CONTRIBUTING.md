# Вклад в проект vyspot

Ниже собраны правила архитектуры, требования к окружению и обязательные проверки перед отправкой изменений в vyspot.

## Архитектурные слои

Проект разделён на четыре изолированных слоя:

1. UI (lib/ и packages/kequi/): Flutter 3.50+ и Riverpod 3 без кодогенерации, автономный UI-модуль packages/kequi, локализация в файлах .arb (ru, en).
2. Системный сервис (android/app/): Kotlin (JVM 17), VyspotForegroundService, встроенный клиент Wireless ADB, Shizuku-API, UpstreamMonitor, ServiceDoctor и нативный cpu_affinity.c.
3. Привилегированный хелпер (android/helper/, собирается в assets/helper/helper.dex): чистая Java 17 с упаковкой через R8 (с откатом на d8), исполняемая в UID 2000 или UID 0.
4. Пакетный движок (rust/vyspot-dataplane/, собирается в libvyspot_dataplane.so): Rust (smoltcp, tokio, jni), исполняемый в App UID.

## Неприкосновенные инварианты

- Без SO_BINDTODEVICE. Привязка исходящих сокетов к VPN выполняется только через NDK-функцию android_setsocknetwork(vpnHandle, fd) на базе fwmark, чтобы сохранять корректную работу OwnerGuard в keqdroid.
- Без BIND_ACCESSIBILITY_SERVICE и QUERY_ALL_PACKAGES. Приложение не запрашивает эти разрешения в манифесте.
- Без нативных .so внутри UID 2000. Код helper.dex не вызывает System.loadLibrary из /data/app (совместимость с linker namespace Android 16 и One UI 8.5+) и на каждой Binder-транзакции проверяет Binder.getCallingUid() вместе с 256-битным сессионным токеном.
- Сборка cargo-ndk запускается из каталога rust/vyspot-dataplane. Для кросс-сборки используйте скрипт tool/build_rust_android.sh.
- Секреты подписи не попадают в репозиторий. Никогда не коммитьте android/key.properties, файлы .jks, .keystore или .env (ориентируйтесь на шаблон [android/key.properties.example](android/key.properties.example)).

## Требования к окружению

- Flutter 3.50.0 (Dart 3.11+)
- JDK 21
- Android SDK: API 36 (android-36), Build-Tools 35.0.0, NDK r28c (28.2.13676358) и CMake 3.22.1
- Rust stable с компонентами clippy, rustfmt, таргетами aarch64-linux-android и armv7-linux-androideabi, а также cargo-ndk
- shellcheck и python3 для проверки скриптов и утилит релиза

## Обязательные проверки перед отправкой

```bash
# Rust dataplane
cargo fmt --manifest-path rust/vyspot-dataplane/Cargo.toml --check
cargo test --manifest-path rust/vyspot-dataplane/Cargo.toml
cargo clippy --manifest-path rust/vyspot-dataplane/Cargo.toml --all-targets -- -D warnings

# Скрипты и утилиты релиза
shellcheck tool/*.sh tool/release/*.sh
python3 -m unittest discover -s tool/release -v

# Привилегированный helper.dex и кросс-сборка Rust
bash tool/build_helper_dex.sh
bash tool/build_rust_android.sh all

# Flutter и kequi
flutter pub get
dart format --output=none --set-exit-if-changed lib test packages/kequi/lib packages/kequi/test
flutter analyze --no-fatal-infos
flutter test
flutter test packages/kequi

# Android JVM unit-тесты
flutter build apk --debug --config-only
./android/gradlew -p android :app:testDebugUnitTest
```

## Оформление изменений

- Заметные пользовательские изменения добавляйте в секцию Unreleased файла [CHANGELOG.md](CHANGELOG.md).
- Не меняйте поле version в pubspec.yaml вручную в обычных правках. Версии и ченджлоги fastlane обновляются перед релизом скриптом tool/release/prepare_release.sh.
- Подробнее об устройстве интерфейсов и интеграции с keqdroid читайте в [docs/CONTRACTS.md](docs/CONTRACTS.md) и [docs/KEQDROID_INTEGRATION_AND_STACK.md](docs/KEQDROID_INTEGRATION_AND_STACK.md).

## Лицензия

Отправляя вклад в репозиторий, вы соглашаетесь на его распространение под лицензией проекта [GNU AGPL-3.0](LICENSE).
