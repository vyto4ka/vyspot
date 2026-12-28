# Вклад в проект vyspot

Спасибо за интерес к разработке `vyspot`. Ниже собраны ключевые правила архитектуры и обязательные проверки перед отправкой изменений.

## Архитектурные слои

Проект состоит из четырёх изолированных слоёв:

1. **UI (`lib/` и `packages/kequi/`):** Flutter 3.50+ / Riverpod 3 (без кодогенерации), автономный UI-модуль `packages/kequi`, локализация `.arb` (`ru`, `en`).
2. **Системный сервис (`android/app/`):** Kotlin (JVM 17), `VyspotForegroundService`, встроенный клиент Wireless ADB, `Shizuku-API`, `UpstreamMonitor`, `ServiceDoctor`, `cpu_affinity.c`.
3. **Привилегированный хелпер (`android/helper/` → `assets/helper/helper.dex`):** чистая Java 17, исполняемая в `UID 2000` / `UID 0`.
4. **Пакетный движок (`rust/vyspot-dataplane/` → `libvyspot_dataplane.so`):** Rust (`smoltcp`, `tokio`, `jni`), исполняемый в `App UID`.

## Неприкосновенные инварианты

- **Без `SO_BINDTODEVICE`:** привязка исходящих сокетов к VPN выполняется строго через NDK `android_setsocknetwork(vpnHandle, fd)` (`fwmark`), чтобы сохранять корректный `OwnerGuard` в `keqdroid`.
- **Без `BIND_ACCESSIBILITY_SERVICE` и `QUERY_ALL_PACKAGES`:** приложение не запрашивает эти разрешения в манифесте.
- **Без `.so` внутри `UID 2000`:** `helper.dex` не вызывает `System.loadLibrary` из `/data/app` (совместимость с linker namespace Android 16 / One UI 8.5+) и проверяет `Binder.getCallingUid()` + 256-битный сессионный токен.
- **Сборка `cargo-ndk`:** выполняется из каталога `rust/vyspot-dataplane` (используйте `bash tool/build_rust_android.sh`).
- **Секреты подписи:** никогда не добавляйте в репозиторий `android/key.properties`, `*.jks`, `*.keystore` или `.env` (см. [android/key.properties.example](android/key.properties.example)).

## Требования к окружению

- Flutter `3.50.0` (Dart `3.11+`)
- JDK `21`
- Android SDK: `platforms;android-36`, `build-tools;35.0.0`, `ndk;28.2.13676358`, `cmake;3.22.1`
- Rust `stable` с компонентами `clippy`, `rustfmt` и таргетами `aarch64-linux-android`, `armv7-linux-androideabi`, плюс `cargo-ndk`
- `shellcheck` и `python3` (для проверки скриптов и утилит релиза)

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

- Заметные пользовательские изменения добавляйте в секцию `## [Unreleased]` файла [CHANGELOG.md](CHANGELOG.md).
- Не меняйте `version:` в `pubspec.yaml` вручную в обычных PR — версии и `fastlane`-ченджлоги обновляются перед релизом через `tool/release/prepare_release.sh`.
- Подробнее об устройстве подсистем см. в каталоге [docs/](docs/).

## Лицензия

Отправляя вклад в репозиторий, вы соглашаетесь на его распространение под лицензией проекта — [GNU AGPL-3.0](LICENSE).
