## Описание изменений

Кратко опишите суть правок и причину изменений.

## Затронутые слои

- [ ] Flutter UI (`lib/` / `packages/kequi/`)
- [ ] Android-сервис / Kotlin (`android/app/`)
- [ ] Привилегированный хелпер (`android/helper/` → `helper.dex`)
- [ ] Rust dataplane (`rust/vyspot-dataplane/`)
- [ ] CI / скрипты сборки / документация

## Проверки

- [ ] `cargo fmt --check`, `cargo test`, `cargo clippy --all-targets -- -D warnings`
- [ ] `shellcheck tool/*.sh tool/release/*.sh` и `python3 -m unittest discover -s tool/release -v`
- [ ] `bash tool/build_helper_dex.sh` и `bash tool/build_rust_android.sh all`
- [ ] `dart format --output=none --set-exit-if-changed lib test packages/kequi/lib packages/kequi/test`
- [ ] `flutter analyze --no-fatal-infos`, `flutter test`, `flutter test packages/kequi`
- [ ] `./android/gradlew -p android :app:testDebugUnitTest`
- [ ] При заметных изменениях добавлена запись в `## [Unreleased]` файла `CHANGELOG.md`
