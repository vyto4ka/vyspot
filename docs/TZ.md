# Техническое задание на разработку Android-приложения vyspot

## 1. Общие сведения

### 1.1. Наименование, стек и лицензия
- **Название продукта:** `vyspot`
- **Application ID:** `com.vyto4ka.vyspot`
- **Назначение:** прозрачная раздача трафика через штатную точку доступа Wi-Fi, USB-модем (RNDIS/NCM) и USB-C Ethernet на Android без root-прав с маршрутизацией всего клиентского трафика (TCP, UDP, DNS, ICMP) в клиент [Lemonochka/keqdroid](https://github.com/Lemonochka/keqdroid) (`com.keqdroid.keqdroid`) или любой иной системный `VpnService` и нормализацией исходящего `TTL = 64` (`HLIM = 64`).
- **Утверждённый стек:** `Flutter (packages/kequi + Riverpod 3)` + `Kotlin (ForegroundService + Built-in ADB + helper.dex UID 2000)` + `Rust (smoltcp + tokio + JNI)`.
- **Лицензия:** `GNU AGPL-3.0`.
- **Модель ведения репозитория:** `direct-main` (вся разработка непосредственно в ветке `main`).

### 1.2. Целевые платформы и артефакты сборки
- **ОС:** Android 8.0 – Android 17 (`minSdk = 26`, `targetSdk = 36`, с runtime-поддержкой `API 37`).
  - Прозрачный безрутовый режим (`TestNetwork`): Android 13–17 (`API 33+`) из коробки, Android 11–12L (`API 30–32`) при наличии `setPreferTestNetworks` в установленном модуле `com.android.tethering` APEX.
  - Режим `Native Root`: Android 8.0+ (`API 26+`) при наличии `Magisk` / `KernelSU` / `APatch`.
  - Режим `Local Proxy Fallback`: Android 8.0+ (`API 26+`) без ADB и без root.
- **Форм-факторы:** смартфоны, планшеты, головные устройства авто на Android, Android TV / ТВ-приставки (`LEANBACK_LAUNCHER` + `TvFocus`).
- **Релизные APK (раздельно по ABI, без чужих `.so` внутри):**
  - `vyspot-<version>-android.apk` (`arm64-v8a`)
  - `vyspot-<version>-armeabi-v7a-android.apk` (`armeabi-v7a`)

---

## 2. Структура монорепозитория

```text
vyspot/
├── LICENSE                          # GNU AGPL-3.0
├── pubspec.yaml
├── docs/
│   ├── CONCEPT.md                   # Полный продуктовый и архитектурный концепт
│   ├── TZ.md                        # Настоящее техническое задание
│   └── KEQDROID_INTEGRATION_AND_STACK.md # Инженерный справочник стыковки с keqdroid и проверки стека
├── assets/
│   ├── fonts/                       # Comfortaa, Montserrat, Rubik (Variable TTF + OFL-лицензии)
│   └── icons/                       # Адаптивные иконки приложения, плитки и уведомлений
├── packages/
│   └── kequi/                       # Автономный UI-модуль из Lemonochka/keqdroid (M3E + 6 GLSL шейдеров)
├── lib/                             # Слой UI и состояния (Flutter / Dart)
│   ├── main.dart                    # Загрузка шейдеров kequi, локализации и ProviderScope
│   ├── app/                         # Темизация (kThemePresets, Material You, AMOLED), навигация, TvFocus
│   ├── l10n/                        # Локализации app_ru.arb, app_en.arb
│   ├── models/                      # Иммутабельные модели сессии, апстрима, клиентов, настроек, Doctor
│   ├── platform/                    # Типизированный мост MethodChannel / EventChannel
│   ├── providers/                   # Riverpod 3 Notifiers (без кодогенерации)
│   ├── screens/                     # Онбординг, вкладки «Раздача», «Клиенты и сеть», «Настройки»
│   └── utils/                       # Форматирование скоростей, аптайма, QR-код Wi-Fi точки
├── android/
│   ├── app/                         # Основной Android-модуль (App UID)
│   │   └── src/main/
│   │       ├── cpp/cpu_affinity.c   # Увод UI-потока Flutter с медленных ядер big.LITTLE (из keqdroid)
│   │       └── kotlin/com/vyto4ka/vyspot/
│   │           ├── MainActivity.kt              # Хост Flutter, синхронизация фона окна и системного акцента
│   │           ├── service/
│   │           │   ├── VyspotForegroundService.kt # Сервис сессии (specialUse), удержание dup(tunFd)
│   │           │   ├── SessionStateMachine.kt     # Конечный автомат раздачи, Watchdog и Kill Switch
│   │           │   ├── UpstreamMonitor.kt         # Детект keqdroid (TUN и SOCKS5), MTU/IPv6 и Self-Probe
│   │           │   └── DataplaneJni.kt            # JNI-обёртка над libvyspot_dataplane.so
│   │           ├── privilege/
│   │           │   ├── PrivilegeCoordinator.kt    # Каскад: живой Helper -> Shizuku-API -> Root -> Built-in ADB
│   │           │   ├── ShizukuBridge.kt           # Работа со всеми форками через Shizuku-API
│   │           │   ├── BuiltinAdbStarter.kt       # libadb-android, SPAKE2+, tcpip строго до спавна helper.dex
│   │           │   ├── ForcedWirelessAdb.kt       # Холодный старт без Wi-Fi (LocalOnlyHotspot + 20ms burst, API 30-36)
│   │           │   ├── AdbPairingNotification.kt  # Однократный ввод 6-значного PIN через RemoteInput в шторке
│   │           │   ├── StealthDevOptions.kt       # Скрытие режима разработчика после старта для банков
│   │           │   └── HelperBinderProvider.kt    # Закрытый ContentProvider приёма IBinder с проверкой токена
│   │           ├── doctor/
│   │           │   ├── ServiceDoctor.kt           # Проверка батареи vyspot/keqdroid, Phantom Killer и прав
│   │           │   └── OemAutostart.kt            # Экраны автозапуска Xiaomi/ColorOS/Vivo/Huawei/ASUS
│   │           └── quick/
│   │               ├── HotspotQuickTileService.kt # Плитка в шторке быстрых настроек
│   │               ├── QuickActionActivity.kt     # Невидимый трамплин (taskAffinity="") для старта из шторки
│   │               ├── BootReceiver.kt            # Опциональный автопрогрев после ребута
│   │               └── AutomationReceiver.kt      # Защищённый токеном BroadcastReceiver (Tasker / MacroDroid)
│   └── helper/                      # Изолированный модуль под UID 2000 / 0 (компилируется через d8 в helper.dex)
│       └── src/main/kotlin/com/vyto4ka/vyspot/helper/
│           ├── VyspotShellMain.kt           # main() для app_process64, проверка UID и сессионного токена
│           ├── ProbeRunner.kt               # Рефлексивная проверка TestNetworkManager и setPreferTestNetworks
│           ├── TestNetworkController.kt     # createTunInterface + setupTestNetwork(IConnectivityManager)
│           ├── TetheringController.kt       # setPreferTestNetworks, start/stop Wi-Fi/USB/ETH, проверка upstream
│           ├── NeighborTableReader.kt       # Парсинг подключённых клиентов из ip neigh (ARP/NDP)
│           └── RootRoutingController.kt     # Режим Native Root (ip rule + iptables TTL=64 + MSS + DNAT :53)
├── rust/
│   └── vyspot-dataplane/            # Нативный стек обработки пакетов (libvyspot_dataplane.so)
│       ├── Cargo.toml
│       └── src/
│           ├── lib.rs               # JNI-точки входа
│           ├── engine.rs            # Реактор tokio, управление сессией и атомарным EgressGate
│           ├── tun_device.rs        # Обёртка AsyncFd над testtunN для smoltcp (Medium::Ip, any_ip=true)
│           ├── tcp_relay.rs         # Терминация TCP, MSS Clamping, двусторонний splice с backpressure
│           ├── udp_nat.rs           # UDP NAT (Endpoint-Independent и Per-Destination режимы, LRU, таймауты)
│           ├── dns_hijack.rs        # Перехват *:53 (UDP/TCP) на отдельные сокеты, блок клиентского DoT :853
│           ├── icmp_handler.rs      # Локальные ответы на Echo Request и генерация Packet Too Big (MTU)
│           ├── egress_android.rs    # dlsym("android_setsocknetwork") — строго без SO_BINDTODEVICE
│           ├── socks5_upstream.rs   # Клиент SOCKS5 (CONNECT + UDP ASSOCIATE) для режима keqdroid Proxy
│           ├── fallback_server.rs   # Сервер SOCKS5 + HTTP CONNECT + PAC для режима Local Proxy Fallback
│           └── stats.rs             # Lock-free атомарные счётчики трафика и соединений
└── tool/
    ├── build_rust_android.sh        # Сборка cargo-ndk из директории rust/vyspot-dataplane под 2 ABI
    └── build_helper_dex.sh          # Сборка чистого helper.dex через javac + d8
```

---

## 3. Функциональные требования

### 3.1. Модуль стыковки с Lemonochka/keqdroid (`UpstreamMonitor`)

1. **FR-KEQ-01 (Видимость и идентификация пакета):**
   - В `AndroidManifest.xml` объявляется только `<queries><package android:name="com.keqdroid.keqdroid" /></queries>` (без `QUERY_ALL_PACKAGES` и без `BIND_ACCESSIBILITY_SERVICE`).
   - Статус установки `keqdroid`, его версия, наличие `PowerManager.isIgnoringBatteryOptimizations("com.keqdroid.keqdroid")` и интент запуска (`getLaunchIntentForPackage` / `getLeanbackLaunchIntentForPackage`) определяются через `PackageManager`.
   - Факт владения активным `TRANSPORT_VPN` пакетом `com.keqdroid.keqdroid` уточняется через `VyspotShellHelper (UID 2000)` (`NetworkCapabilities` / `dumpsys connectivity`) и по сетевой сигнатуре `172.19.0.1/30` + DNS `172.19.0.2`.

2. **FR-KEQ-02 (Режим Upstream A — Системный туннель `TRANSPORT_VPN`):**
   - Из `LinkProperties` активного `TRANSPORT_VPN` извлекаются:
     - `vpnHandle = network.networkHandle`,
     - `vpnMtu = linkProperties.mtu` (дефолт `1400`, совпадающий с `KeqdisVpnService.TUN_MTU`),
     - `vpnDns = linkProperties.dnsServers` (для `keqdroid` это `[172.19.0.2]`),
     - `vpnHasIpv6 = linkProperties.routes.any { it.isDefaultRoute && it.destination.address is Inet6Address }`.
   - **Синхронизация IPv6 на `testtunN`:** если `vpnHasIpv6 == false` (штатное поведение `keqdroid` при выключенном IPv6 в туннеле), `testtunN` создаётся только с IPv4-адресом `192.0.2.1/30` без IPv6-префикса. Если `vpnHasIpv6 == true`, `testtunN` создаётся с `192.0.2.1/30` и `2001:db8:1::1/64`.

3. **FR-KEQ-03 (Привязка сокетов и `Self-Probe` против `keqdroid:outside-vpn`):**
   - Все исходящие сокеты в режиме A привязываются к `vpnHandle` исключительно через NDK `android_setsocknetwork(vpnHandle, fd)` (`fwmark`), чтобы `ConnectivityManager.getConnectionOwnerUid()` внутри `keqdroid` определял владельца как `"com.vyto4ka.vyspot"` (пропуская трафик через `OwnerGuard` и позволяя создавать в `keqdroid` пер-апп маршруты для `vyspot`). Использование `SO_BINDTODEVICE` на `tun0` запрещено.
   - Поскольку в режиме сплит-туннелирования «Только выбранные» `ConnectionOwnerServer.kt` в `keqdroid` пропускает безымянные запросы на `172.19.0.2:53`, алгоритм `Self-Probe` обязан:
     1) проверить из `App UID`, что текущая `cm.activeNetwork` имеет `TRANSPORT_VPN` (при исключении из сплит-туннеля система скрывает дефолтный VPN от `App UID`),
     2) выполнить быструю проверку DNS `172.19.0.2:53` и отсутствие мгновенного локального `TCP RST` (`< 15 мс`, признак `RejectTCPBeforeHandshake` от правила `outside-vpn`) на контрольном не-53 порту.
   - При обнаружении исключения `vyspot` из сплит-туннеля `keqdroid` старт блокируется с кодом `ERR_KEQDROID_SPLIT_EXCLUDED`, подробным баннером `ExpressiveNotice` и кнопкой «Открыть keqdroid».

4. **FR-KEQ-04 (Режим Upstream B — Локальный `SOCKS5` инбаунд `keqdroid`):**
   - Подключение к инбаунду `socks-lan` (`LAN прокси` в `keqdroid`, по умолчанию `127.0.0.1:1080`, настраиваемый порт на случай сдвига `LocalPortResolver`, опциональные `username`/`password`).
   - Проверка `SOCKS5 CONNECT` и `UDP ASSOCIATE` при старте. Позволяет раздавать прозрачный VPN через `testtunN` внешним клиентам в то время, когда на самом телефоне `keqdroid` работает в режиме `Прокси` без `VpnService`.

5. **FR-KEQ-05 (Горячее переподключение `Hot Re-pinning`):**
   - При `onLost(TRANSPORT_VPN)` атомарный `EgressGate` в Rust закрывается за `< 1 мс`, сессия переходит в `ReconnectingUpstream` на время `graceWindowMs` (по умолчанию `3000 мс`, настраивается `0..10000 мс`).
   - При подъёме нового `vpnHandle` (смена сервера в `keqdroid`) выполняется `Self-Probe`, обновляется `vpnHandle`, сбрасываются старые сокеты и открывается `EgressGate` без выключения Wi-Fi/USB точки доступа. По истечении `graceWindowMs` срабатывает Kill Switch.

---

### 3.2. Модуль привилегий и встроенного Wireless ADB (`PrivilegeCoordinator`)

1. **FR-PRIV-01 (Приоритеты и защита внешнего Shizuku):**
   - Порядок выбора: (1) уже живой `VyspotShellHelper` Binder -> (2) активный внешний сервер `Shizuku-API` (`Shizuku-Next`, `thedjchi/Shizuku`, `ShizukuPlus`, `Shizuku`, `Sui`, `Stellar`, `AxManager`) -> (3) `Native Root` (если выбран пользователем) -> (4) встроенный Wireless ADB.
   - При `Shizuku.pingBinder() == true` категорически запрещено отправлять `adb tcpip` или переключать `adb_wifi_enabled`.

2. **FR-PRIV-02 (Ручное однократное спаривание через уведомление):**
   - Генерация RSA-2048 ключей ADB, поиск порта спаривания `_adb-tls-pairing._tcp` по `NsdManager` (с запросом `NEARBY_WIFI_DEVICES` на API 33–36 и `ACCESS_LOCAL_NETWORK` на API 37+).
   - Показ уведомления с полем ввода `RemoteInput` для однократного ручного ввода 6-значного кода сопряжения (SPAKE2+ + TLS 1.3) без `BIND_ACCESSIBILITY_SERVICE`.

3. **FR-PRIV-03 (Запуск `helper.dex` и открытие TCP-порта до спавна):**
   - При включённой опции удержания локального порта (`5555` по умолчанию) команда `tcpip:5555` отправляется **строго до** запуска `app_process64`.
   - `helper.dex` запускается через `setsid` и чистый `CLASSPATH` без `System.loadLibrary` внутри `UID 2000`.
   - При первом выходе на связь хелпер выдаёт `pm grant com.vyto4ka.vyspot android.permission.WRITE_SECURE_SETTINGS`.

4. **FR-PRIV-04 (Холодный старт после ребута без Wi-Fi на Android 11–16):**
   - На API 30–36 при отсутствии Wi-Fi и наличии `WRITE_SECURE_SETTINGS` поднимается временный `WifiManager.startLocalOnlyHotspot()` (с проверкой `isStaApConcurrencySupported`, чтобы не рвать активную попытку подключения к домашнему Wi-Fi), запускается `WirelessPortHunt` и импульсная запись `adb_wifi_enabled = 1` с интервалом `20 мс` (burst 80 проходов). После старта `helper.dex` временный `LocalOnlyHotspot` немедленно закрывается. На API 37+ опция скрыта из-за `AdbWifiNetworkMonitor`.

5. **FR-PRIV-05 (Stealth-скрытие режима разработчика):**
   - Опциональный сброс `adb_wifi_enabled = 0` и `development_settings_enabled = 0` сразу после старта `VyspotShellHelper` для совместимости с банковскими приложениями.

---

### 3.3. Контракт `VyspotShellHelper` (`UID 2000`) и безопасность IPC

- Одноразовый 256-битный токен сессии при старте `VyspotShellMain`, приём Binder через закрытый (`exported="false"`) `HelperBinderProvider`, проверка `Binder.getCallingUid() == appUid` в каждом методе `IVyspotHelper.aidl`, отсутствие произвольного `exec(String)`.
- Передача системного `ServiceManager.getService("connectivity")` в `setupTestNetwork(iface, binder)` для живучести `testtunN` при рестарте `adbd`.
- Поддержка перегрузок `createTunInterface(LinkAddress[])` / `Collection<LinkAddress>` и `setupTestNetwork` на API 30–37.
- Гарантированный откат `setPreferTestNetworks(false)` и `teardownTestNetwork` при любой штатной или аварийной остановке.

---

### 3.4. Спецификация Rust Userspace Dataplane (`libvyspot_dataplane.so`)

- **Интерфейс `testtunN`:** IPv4 `192.0.2.1/30`, IPv6 `2001:db8:1::1/64` (только при `vpnHasIpv6 == true`), виртуальные DNS `192.0.2.2` / `2001:db8:1::2`, `MTU = clamp(vpnMtu, 1280, 1500)` (`1400` под `keqdroid`).
- **TCP (`smoltcp` `Medium::Ip`, `any_ip = true`):** пакетное чтение до 64 пакетов за итерацию `AsyncFd`, MSS Clamping в `SYN`/`SYN-ACK` до `MTU - 40` (`1360`) и `MTU - 60` (`1340`), буферы `64 КБ RX / 64 КБ TX` с контролем TCP Window backpressure, таймауты `15 с` SYN / `300 с` Idle.
- **UDP NAT:** таблица до `4096` сессий с LRU, режим по умолчанию Endpoint-Independent `(client_ip, client_port)` + опциональный режим `Per-Destination` 4-tuple, таймауты `90 с` (активный диалог) и `12 с` (односторонний запрос), генерация `ICMP Packet Too Big` при превышении MTU с `DF=1`.
- **DNS и DoT:** перехват `*:53` (UDP и TCP) на изолированные от общего UDP NAT сокеты с форвардингом на `172.19.0.2:53` (сохраняет доменные правила и `FakeDNS/FakeIP` `keqdroid`), сброс клиентских попыток `DoT` на порт `853` (включён по умолчанию).
- **ICMP / ICMPv6:** локальный ответ на `Echo Request` внутри `icmp_handler.rs` без открытия сырых ICMP-сокетов в `tun0`.
- **Дополнительные модули в том же крейте:** `socks5_upstream.rs` (`CONNECT` + `UDP ASSOCIATE`) и `fallback_server.rs` (`SOCKS5 + HTTP CONNECT + PAC`).

---

## 4. Пользовательский интерфейс на базе `packages/kequi`

1. **Платформенные оптимизации UI (перенос из `keqdroid`):**
   - `cpu_affinity.c` (`avoidEfficiencyCores()` в `onResume` и повтор через `1 с`) для плавных 120 Гц `LiquidWave` на big.LITTLE чипах.
   - Кэширование `window.setBackgroundDrawable` под цвет `scheme.surface` до первого кадра (фикс белой полосы под жестами на HyperOS).
   - Трёхуровневый нативный фолбэк системного акцента Material You (`system_accent1_500` -> `theme_customization_overlay_packages` -> `WallpaperManager`) для Realme / ColorOS / One UI + режим `AMOLED Pure Black`.
   - Полная остановка тикеров `LiquidWave`, `ShapeMorphCycle` и секундного опроса телеметрии при сворачивании окна (`AppLifecycleListener` + `onScreen`).

2. **Экраны приложения:**
   - **Мастер первого запуска:** `ProbeRunner` совместимости -> подключение `Shizuku` в 1 тап или ввод 6 цифр Wireless ADB в уведомлении -> быстрый чеклист батареи для `vyspot` и `keqdroid`.
   - **Вкладка 1 «Раздача»:** карточка с шейдерной волной `LiquidWave` и морф-кнопкой `ShapeMorphCycle`, полоса `StatStrip` (`↓`, `↑`, `Клиенты`, `Время`), карточка апстрима `AccentEdgeCard` (`keqdroid · TUN · MTU 1400` или `keqdroid · SOCKS5` + кнопка «Открыть keqdroid»), переключатели каналов `Wi-Fi` / `USB` / `Ethernet` на `ExpressiveConnectedButtons`, баннеры `ExpressiveNotice`.
   - **Вкладка 2 «Клиенты и сеть»:** живая таблица подключённых устройств `ARP / NDP` (IP, MAC, hostname, интерфейс), QR-код системного Wi-Fi хотспота, сводка параметров моста (`testtun0`, `MTU`, `DNS`, `TTL = 64`, активные сессии).
   - **Вкладка 3 «Настройки»:** выбор апстрима и Kill Switch, DNS и блок DoT 853, режим UDP NAT, настройки ADB (порт `5555`, холодный старт без Wi-Fi, Stealth-режим для банков), экран `Service Doctor`, автоматизация (`TileService`, автостарт по кабелю, защищённые токеном интенты Tasker/MacroDroid), внешний вид (`kequi` темы, шрифты `Comfortaa`/`Montserrat`/`Rubik`, масштаб `70–140%`, язык RU/EN) и журнал диагностики с экспортом.

---

## 5. Этапы разработки и критерии приёмки

1. **Этап 1 (Каркас, `kequi`, `ProbeRunner` и `helper.dex`):** инициализация монорепозитория, перенос `packages/kequi` и шрифтов, сборка `helper.dex` (`d8`) и пустого Rust JNI моста (`cargo-ndk`), `PrivilegeCoordinator` (`Shizuku-API` + `adb shell`), создание `testtunN`, переключение штатного тетеринга `Wi-Fi / USB / Ethernet` и чистый откат при остановке.
2. **Этап 2 (Rust Dataplane и полная связка с `keqdroid`):** реализация `smoltcp` + `tokio` + `android_setsocknetwork`, `MSS Clamping`, `UDP NAT`, `*:53 -> 172.19.0.2:53`, блока `:853`, `SOCKS5 Upstream`, `UpstreamMonitor`, `Self-Probe` против `outside-vpn`, `Hot Re-pinning` и `EgressGate` Kill Switch.
3. **Этап 3 (Встроенный Wireless ADB и холодный старт без Wi-Fi):** интеграция `libadb-android`, уведомление ввода 6-значного кода `RemoteInput`, открытие `tcpip` до спавна `helper.dex`, самовыдача `WRITE_SECURE_SETTINGS`, `ForcedWirelessAdb` (`LocalOnlyHotspot` + `20 мс` burst на API 30–36) и Stealth-режим.
4. **Этап 4 (Полный UI на `kequi`, `Service Doctor` и автоматизация):** сборка всех вкладок, мастера онбординга, экрана `Service Doctor`, плитки `HotspotQuickTileService` + `QuickActionActivity`, интентов Tasker и журнала логов.
5. **Этап 5 (Резервные режимы и релизная упаковка):** `Local Proxy Fallback` (`SOCKS5 + HTTP + PAC`), `Native Root` (`ip rule` + `iptables`) и сборка раздельных релизных APK `arm64-v8a` / `armeabi-v7a`.
