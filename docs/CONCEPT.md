# Концепт Android-приложения vyspot для прозрачной раздачи VPN без root

## 1. Суть продукта и связка с keqdroid

**vyspot** превращает Android-смартфон в прозрачный VPN-роутер (Wi-Fi точка доступа, USB-модем RNDIS/NCM, USB-C Ethernet) без root-прав. Основная цель приложения состоит в приёме трафика от клиентских устройств и передаче его дальше в [Lemonochka/keqdroid](https://github.com/Lemonochka/keqdroid) (`com.keqdroid.keqdroid`), работающий на этом же смартфоне на базе ядер Xray-core и mihomo. Одновременно сохраняется универсальная совместимость с любыми другими Android VPN-клиентами на базе `VpnService` (WireGuard, AmneziaVPN, sing-box, v2rayNG, OpenVPN).

Отличие от классических прокси-раздатчиков (`Every Proxy`, `NetShare`, штатный LAN-прокси):
- **Нулевая настройка на клиентах:** на ноутбуке, Smart TV, Apple TV, игровой консоли (PlayStation, Xbox, Nintendo Switch, Steam Deck), ТВ-приставке или втором смартфоне не нужно прописывать HTTP/SOCKS-прокси, ставить сертификаты или клиентские программы. Устройство просто подключается к штатному Wi-Fi хотспоту или по кабелю.
- **Полная поддержка протоколов L3/L4:** прозрачно работают TCP, UDP (QUIC/HTTP3, голосовые звонки, онлайн-игры, WebRTC), DNS и системные проверки доступности сети (`captive portal` / ICMP `ping`).
- **Нативная маршрутизация и правила keqdroid:** весь трафик подключённых устройств проходит через движок правил `keqdroid` (доменные списки, GeoIP/GeoSite, FakeDNS/FakeIP, цепочки прокси, блокировка рекламы и выбор выходного сервера), причём в самом `keqdroid` можно даже задать отдельное правило маршрутизации специально для пакета `com.vyto4ka.vyspot`.
- **Маскировка раздачи перед оператором связи:** пакеты клиентов терминируются в userspace-стеке на смартфоне и отправляются наружу через обычные сокеты от лица телефона со стандартным `TTL = 64` (`HLIM = 64`), поэтому сотовый оператор не фиксирует тетеринг по декременту TTL.

---

## 2. Интеграция с Lemonochka/keqdroid как основным апстримом

Анализ исходного кода актуального `keqdroid` (`0.45.2+111`, `KeqdisVpnService.kt`, `ConnectionOwnerServer.kt`, `CoreConfigText.kt`, `config_gen.dart`, `mihomo_config_gen.dart`, `fake_ip.dart` и 28 патчей ядер в `tool/patches/`) выявил шесть технических особенностей, под которые `vyspot` адаптируется напрямую.

### 2.1. Два сценария подачи трафика в keqdroid

| Сценарий | Режим в keqdroid | Как vyspot передаёт трафик | Когда использовать |
| :--- | :--- | :--- | :--- |
| **A. Через системный туннель (основной)** | Режим `VPN` (`TUNNEL_MODE_VPN`, интерфейс `tun0`) | Исходящие TCP/UDP/DNS сокеты привязываются к `networkHandle` сети `TRANSPORT_VPN` строго через NDK `android_setsocknetwork(vpnHandle, fd)` (без `SO_BINDTODEVICE`) | И сам смартфон, и подключённые к хотспоту устройства идут через `keqdroid`. Внутри `keqdroid` можно при желании направить приложение `vyspot` через отдельный сервер |
| **B. Только раздача, телефон без VPN** | Режим `Прокси` (`TUNNEL_MODE_PROXY`) + включённый `LAN прокси` (по умолчанию `127.0.0.1:1080`, `udp: true`) | Хотспот остаётся прозрачным (`testtunN`), а dataplane `vyspot` упаковывает TCP и UDP потоки клиентов в протокол SOCKS5 (`CONNECT` + `UDP ASSOCIATE`, RFC 1928/1929) и подаёт в локальный порт `keqdroid` | Владелец телефона хочет оставить приложения на самом смартфоне без VPN (прямой LTE/5G), но раздавать прозрачный VPN по Wi-Fi или USB на телевизор, консоль или ноутбук |

> [!NOTE]
> Внутренний петлевой порт `keqdroid` (`127.0.0.1:2080`, тег `socks-in`) защищён случайной сессионной парой логин/пароль (`Socks5Credentials`), которая генерируется заново при старте и не экспортируется наружу. Поэтому для сценария B используется именно инбаунд `socks-lan` (`LAN прокси`, порт `1080` по умолчанию), где включён `udp: true` и используется либо `noauth`, либо заданные пользователем учётные данные.

### 2.2. Учёт защиты `keqdroid:outside-vpn` (`OwnerGuard`) и строгий отказ от `SO_BINDTODEVICE`

В `keqdroid` на Android 10+ реализован механизм `OwnerGuard` (`ConnectionOwnerServer.kt`, `owner_guard.dart`, патчи `xray-owner-guard.patch` и `mihomo-uid-owner-guard.patch`). Когда в `keqdroid` включено раздельное туннелирование («Только выбранные» или «Все, кроме выбранных»), ядро перед завершением TCP-рукопожатия и при приёме UDP/DNS запрашивает у `ConnectivityManager.getConnectionOwnerUid()` владельца сокета:
- Если привязать сокет к `tun0` через `setsockopt(SOL_SOCKET, SO_BINDTODEVICE, "tun0")`, ядро Linux выставляет `sk_bound_dev_if != 0`, из-за чего системный поиск `INET_DIAG` с `idiag_if = 0` возвращает `INVALID_UID` **даже для разрешённых приложений**, и `OwnerGuard` сбрасывает соединение! Напротив, NDK-вызов **`android_setsocknetwork(vpnHandle, fd)`** ставит `fwmark` через `fwmarkd`, оставляя `sk_bound_dev_if == 0`, поэтому `keqdroid` корректно распознаёт пакет `"com.vyto4ka.vyspot"`, пропускает трафик и применяет к нему правила по приложениям.
- Если пакет `com.vyto4ka.vyspot` пользователь забыл включить в белый список `keqdroid` (или добавил в исключения), Android возвращает `INVALID_UID`, мост `keqdroid` помечает соединение как `keqdroid:outside-vpn`, после чего Xray и mihomo сбрасывают TCP пакетом `RST` ещё до рукопожатия.
- Поскольку в режиме «Только выбранные» `ConnectionOwnerServer.kt` делает исключение для системного DNS на `172.19.0.2:53`, самопроверка (`Tunnel Self-Probe`) в `vyspot` проверяет видимость дефолтного `TRANSPORT_VPN` для `App UID` и отсутствие мгновенного `TCP RST` на не-DNS порту, выводя точный баннер с кнопкой открытия `keqdroid`.

### 2.3. Согласование MTU (`TUN_MTU = 1400`) и синхронность IPv6

- **MTU:** `KeqdisVpnService` поднимает `tun0` с жёстким `MTU = 1400` (`172.19.0.1/30`). `vyspot` читает `LinkProperties.getMtu()` активного `TRANSPORT_VPN` (`1400`), выставляет этот же MTU на `testtunN` (системный `Tethering` автоматически раздаёт его клиентам по DHCP Option 26 и IPv6 RA), выполняет TCP MSS Clamping до `1360` (IPv4) / `1340` (IPv6) и генерирует `ICMP Packet Too Big` при превышении размера UDP-дейтаграмм с `DF=1`.
- **Синхронный IPv6:** `keqdroid` добавляет IPv6 (`fdfe:dcba:9876::1/126` и маршрут `::/0`) в `tun0` только тогда, когда в его настройках явно включён пропуск IPv6 через VPN. Если `tun0` работает только по IPv4, `vyspot` поднимает `testtunN` строго в **IPv4-only (`192.0.2.1/30`)**, избавляя клиентов хотспота от задержек Happy Eyeballs и холостых IPv6-запросов. Когда IPv6 в `keqdroid` включён, `testtunN` поднимается в Dual-Stack (`192.0.2.1/30` + `2001:db8:1::1/64`).

### 2.4. Прозрачный DNS, FakeDNS / FakeIP и UDP NAT

- `keqdroid` использует пулы FakeIP `198.18.0.0/15`, `2001:2::/48` и `fc00::/18` (с готовым фильтром исключений `kFakeIpFilter` для Nintendo, PlayStation, Xbox, STUN и Captive Portal) и перехватывает DNS на `172.19.0.2:53`.
- Dataplane `vyspot` перехватывает **любые** обращения клиентов на порт `53` (`*:53` UDP и TCP, используя отдельные короткоживущие DNS-сокеты) и направляет их в `172.19.0.2:53`, а также по умолчанию сбрасывает клиентский `DoT` (`порт 853`), чтобы клиенты не обходили доменные правила и FakeIP `keqdroid`.
- Для игр, звонков и QUIC таблица UDP NAT в `vyspot` работает в режиме Endpoint-Independent Mapping (`(client_ip, client_port) -> outbound UdpSocket`, рекомендуется держать включённым `UDP per exit` в настройках ядра `keqdroid`), с возможностью переключения в `Per-Destination` в настройках.

### 2.5. Прямая связка UX и энергосбережения

В манифесте `vyspot` объявляется точечная видимость `<queries><package android:name="com.keqdroid.keqdroid" /></queries>` без `QUERY_ALL_PACKAGES`. Все внутренние сервисы и провайдеры `keqdroid` не экспортированы, поэтому владелец активного VPN определяется через `VyspotShellHelper (UID 2000)`, запуск `keqdroid` выполняется стандартным launcher/leanback-интентом, а `Service Doctor` проверяет снятие ограничений батареи и OEM-автозапуск сразу для **обоих** приложений (`vyspot` и `keqdroid`).

---

## 3. Аудит форков Shizuku и двухконтурное получение привилегий UID 2000

Для работы `TestNetworkManager` и `TetheringManager.setPreferTestNetworks(true)` нужны права `MANAGE_TEST_NETWORKS` и `TETHER_PRIVILEGED` пользователя `shell` (`UID 2000`).

### 3.1. Что взято из актуальных форков Shizuku

| Проект | Лицензия | Главные находки, интегрированные в концепт vyspot |
| :--- | :--- | :--- |
| **[rushiranpise/Shizuku-Next](https://github.com/rushiranpise/Shizuku-Next)** | Apache-2.0 | **1. Холодный старт после ребута вообще без Wi-Fi сети (Android 11–16)** через временный `WifiManager.startLocalOnlyHotspot()` + импульсную запись `adb_wifi_enabled=1` с шагом `20 мс` (`ForcedWirelessDebugging`) и непрерывный поиск порта `WirelessPortHunt` с учётом `isStaApConcurrencySupported`.<br>**2. Режим «Скрывать режим разработчика»** (`development_settings_enabled=0` и `adb_wifi_enabled=0` после старта хелпера для банковских приложений).<br>**3. Управление Android 12+ Phantom Process Killer** (`settings_enable_monitor_phantom_procs`). |
| **[thedjchi/Shizuku](https://github.com/thedjchi/Shizuku)** | Apache-2.0 | Автоматическая самовыдача `WRITE_SECURE_SETTINGS` через `pm grant` при первом же старте `UID 2000` и **TCP-режим (`adb tcpip 5555`)** строго **до** спавна `app_process64` (так как `tcpip:` перезапускает `adbd` и убивает уже запущенных потомков) |
| **[thejaustin/ShizukuPlus](https://github.com/thejaustin/ShizukuPlus)** | Apache-2.0 | Паттерн встроенного **Service Doctor** (проверка Samsung Auto Blocker, разрешений локальной сети Android 16 `NEARBY_WIFI_DEVICES` / Android 17 `ACCESS_LOCAL_NETWORK`, батареи и Phantom Process Killer) |
| **[roro2239/Stellar](https://github.com/roro2239/Stellar)** и **[fahrez182/AxManager](https://github.com/fahrez182/AxManager)** | MPL-2.0 / Apache-2.0 | Встроенный слой бинарной совместимости с `Shizuku-API` (`ShizukuProvider`), благодаря чему `vyspot` работает с ними из коробки без отдельных SDK |
| **[GentleClash/Shizuku](https://github.com/GentleClash/Shizuku)** | Apache-2.0 | Запуск `helper.dex` чистым `CLASSPATH` через `app_process64` без загрузки `.so` из `/data/app` под `UID 2000`, чтобы не попадать под ограничения linker namespace на Android 16 и Samsung One UI 8.5+ |

### 3.2. Работа двух контуров и чистый манифест без `BIND_ACCESSIBILITY_SERVICE`

1. **Контур 1 — Внешние менеджеры (`Shizuku-API`):** если на телефоне уже запущен `Shizuku-Next`, `thedjchi/Shizuku`, `ShizukuPlus`, ванильный `Shizuku / Sui`, `Stellar` или `AxManager`, `vyspot` подключается к нему в 1 тап и **никогда не вызывает `adb tcpip`**, чтобы не уронить чужой работающий демон.
2. **Контур 2 — Встроенный автономный ADB (по умолчанию, без сторонних приложений и без ПК):**
   - **Однократное спаривание вручную через шторку (без `BIND_ACCESSIBILITY_SERVICE`):** по итогам ревью решено оставить манифест приложения полностью чистым от `AccessibilityService`, чтобы исключить блокировки `Restricted Settings` Android 13+, ложные срабатывания Google Play Protect, Samsung Auto Blocker и антифрод-систем банков. Пользователь один раз при установке вводит 6-значный код спаривания в поле `RemoteInput` уведомления `vyspot` прямо поверх настроек.
   - **Дальнейшие запуски в 0 действий:** при первом старте хелпер выдаёт `vyspot` право `WRITE_SECURE_SETTINGS`, удерживает локальный порт `127.0.0.1:5555` внутри аптайма, а после перезагрузки смартфона в дороге на LTE (Android 11–16) сам поднимает `UID 2000` через `LocalOnlyHotspot` + `ForcedWirelessDebugging`. На Android 17 (`API 37`), где `AdbWifiNetworkMonitor` блокирует старт `adbwifi` без реального Wi-Fi, приложение честно просит подключиться к любому Wi-Fi на 5 секунд один раз после ребута.

---

## 4. Поддерживаемые режимы работы

| Режим | Требования | Прозрачность для клиентов | Механизм маршрутизации |
| :--- | :--- | :--- | :--- |
| **1. Transparent TestNetwork (основной)** | Android 13–17 из коробки, либо Android 11–12L со свежим модулем Tethering APEX (`setPreferTestNetworks`). Права `UID 2000` (встроенный ADB или любой форк Shizuku) | **Полная** (штатный Wi-Fi Hotspot, USB RNDIS/NCM, USB-C Ethernet, `TTL = 64`, TCP + UDP + DNS + ICMP) | `TestNetworkManager` (`testtunN`) + `setPreferTestNetworks(true)` + Rust userspace стек (`smoltcp`) -> `keqdroid` (`TRANSPORT_VPN` или `SOCKS5 Upstream`) |
| **2. Native Root (опциональный)** | Root (`Magisk` / `KernelSU` / `KernelSU-Next` / `APatch`) | **Полная**, минимальная нагрузка на CPU и батарею | Прямые правила ядра `ip rule` на таблицу `tun0`, `iptables` (`FORWARD`, `MASQUERADE`, `TCPMSS`, `TTL --ttl-set 64`) и `DNAT :53 -> 172.19.0.2:53` |
| **3. Local Proxy Fallback (резервный)** | Android 8.0+ (`API 26+`), без ADB, без Shizuku и без root | **Частичная** (на клиенте указывается IP/порт прокси или `PAC`-ссылка) | Встроенный в Rust-крейт сервер `SOCKS5 (с UDP) + HTTP CONNECT + PAC` поверх обычного хотспота, привязывающий исходящие сокеты к `TRANSPORT_VPN` |

---

## 5. Архитектура процессов и защита от утечек (Kill Switch)

```mermaid
flowchart TD
    Clients["Клиенты (Ноутбук / Smart TV / Консоль / Телефон)"]
    Tether["Системный Android Tethering (Wi-Fi / USB / Ethernet, DHCP + NAT)"]
    TestTun["Виртуальный интерфейс testtunN (TRANSPORT_TEST, MTU = 1400)"]

    subgraph Priv["Привилегированный контур (UID 2000 / UID 0)"]
        Helper["VyspotShellHelper (app_process64 helper.dex)"]
    end

    subgraph AppProc["Процесс приложения vyspot (App UID)"]
        UI["Flutter UI (пакет kequi + Riverpod 3)"]
        FGS["VyspotForegroundService (Kotlin + AIDL/MethodChannel)"]
        RustDP["Rust Userspace Dataplane (smoltcp + tokio)"]
    end

    subgraph Target["Основная цель: Lemonochka/keqdroid"]
        KeqTun["Режим VPN: tun0 (172.19.0.1/30, DNS 172.19.0.2, MTU 1400)"]
        KeqSocks["Режим Прокси: SOCKS5 LAN (127.0.0.1:1080, TCP + UDP)"]
        KeqCores["Ядра Xray-core / mihomo (правила, GeoIP/GeoSite, FakeIP)"]
    end

    UI <-->|"MethodChannel / EventChannel"| FGS
    FGS <-->|"Binder IPC (AIDL + 256-bit токен)"| Helper
    Helper -->|"1. createTunInterface + setupTestNetwork(IConnectivityManager)"| TestTun
    Helper -->|"2. setPreferTestNetworks(true) + startTethering"| Tether
    Helper -->|"3. Передача dup(tunFd)"| FGS
    FGS -->|"tunFd + vpnHandle / socksConfig (JNI)"| RustDP

    Clients -->|"TCP / UDP / DNS / ICMP"| Tether
    Tether -->|"Upstream = testtunN"| TestTun
    TestTun <-->|"Сырые IP пакеты"| RustDP
    RustDP -->|"Вариант А: android_setsocknetwork(vpnHandle, fd)"| KeqTun
    RustDP -->|"Вариант Б: SOCKS5 CONNECT / UDP ASSOCIATE"| KeqSocks
    KeqTun --> KeqCores
    KeqSocks --> KeqCores
```

Пять рубежей защиты от утечки трафика в мобильную сеть:
1. **Принудительный рестарт заранее включённого хотспота:** сброс старого маршрута оператора перед поднятием `testtunN` и верификация фактического апстрима через `ITetheringEventCallback` и `LinkProperties`.
2. **Системный Binder-токен жизни (`IConnectivityManager`):** смерть или перезапуск `adbd` не уничтожает `testtunN`, пока `dup(tunFd)` удерживается в `VyspotForegroundService`.
3. **Атомарный `EgressGate` в Rust (`< 1 мс`):** блокировка любых новых и текущих пакетов в момент `onLost(TRANSPORT_VPN)` ещё до срабатывания IPC.
4. **Горячий `Re-pinning` при смене сервера в `keqdroid`:** обновление `vpnHandle` на лету в рамках окна `graceWindow` (`3 с` по умолчанию) без разрыва Wi-Fi точки доступа.
5. **Аварийный Kill Switch:** немедленный вызов `stopTethering()` и `teardownTestNetwork()` при падении `keqdroid` дольше `graceWindow` или при попытке ОС сменить апстрим с `testtunN` на физическую сеть.

---

## 6. Дизайн на базе модуля `packages/kequi` и утверждённый стек

- **UI и дизайн-система:** автономный пакет **`packages/kequi`** из `Lemonochka/keqdroid` на **Flutter + Riverpod 3**:
  - плавающая навигация `KequiLiquidBottomNav` (и `KequiNavRail` + `TvFocus` для планшетов и ТВ),
  - главная карточка с живой шейдерной волной `LiquidWave` (реагирующей на скорость трафика клиентов) и морф-кнопкой `ShapeMorphCycle`,
  - полоса метрик `StatStrip` с табличными цифрами, карточка статуса `keqdroid` на `AccentEdgeCard`, пружинные переключатели `ExpressiveConnectedButtons` и группы `ExpressiveGroup`,
  - все темы `keqdroid` (`Material You` с трёхуровневым фолбэком для Realme/OneUI, `AMOLED Pure Black`, пресеты `Ocean`, `Mint`, `Sakura`, `Milky Lavender` и др.), шрифты `Comfortaa`, `Montserrat`, `Rubik` и привязка UI-потока к быстрым ядрам CPU (`cpu_affinity.c`).
- **Системный слой и хелпер:** **Kotlin (JVM 17)** (`VyspotForegroundService` `specialUse`, `HotspotQuickTileService` + невидимый трамплин `QuickActionActivity`, `libadb-android` + модули холодного старта из `Shizuku-Next`, изолированный `helper.dex` под `d8`).
- **Userspace Dataplane:** **Rust (Edition 2024)** (`smoltcp` + `tokio` + `jni` + `libc`), обеспечивающий размер `~1.5 МБ` `.so`, расход `4–8 МБ` ОЗУ и отсутствие второго Go GC рядом с `keqdroid`.
- **Лицензия и выпуск:** **GNU AGPL-3.0**, раздельные APK под `arm64-v8a` и `armeabi-v7a`, прямая разработка в ветке `main` (`direct-main`).
