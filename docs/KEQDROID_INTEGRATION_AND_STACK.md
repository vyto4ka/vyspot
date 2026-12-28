# Интеграция с keqdroid и готовность сборочного стека vyspot

Инженерный справочник по результатам полного аудита исходного кода `Lemonochka/keqdroid` (`v0.45.2+111`, пакет `com.keqdroid.keqdroid`), всех 28 патчей ядер (`Xray-core` + `mihomo`) в `tool/patches/`, автономного UI-модуля `packages/kequi` и smoke-проверки сборочного стека на облачной машине.

---

## 1. Сетевые параметры TUN в keqdroid и правила для testtunN

Точные константы `KeqdisVpnService.kt` и `CoreConfigText.kt` в `keqdroid`:

| Параметр `keqdroid` | Фактическое значение в коде | Правило настройки `testtunN` в `vyspot` |
| :--- | :--- | :--- |
| IPv4 адрес TUN | `172.19.0.1/30` (`addAddress("172.19.0.1", 30)`) | Подсеть `testtunN` — строго `192.0.2.1/30` (`RFC 5737`), пересечение с `172.19.0.0/30` исключено |
| Внутренний DNS TUN | `172.19.0.2` (`TUN_DNS_ADDRESS`) | Перехват всех клиентских запросов `*:53` (UDP и TCP) и форвардинг на `172.19.0.2:53` через `vpnHandle` |
| MTU интерфейса `tun0` | `1400` (`TUN_MTU = 1400`, `setMtu(1400)`) | `testtunN` создаётся с `MTU = clamp(vpnMtu, 1280, 1500)` (`1400`), AOSP Tethering раздаёт его клиентам в `DHCP Option 26` и `IPv6 RA` |
| Тарификация сети | `setMetered(false)` (Android 10+) | Сокеты `vyspot` в `App UID` не режутся системным Data Saver |
| IPv6 адрес и маршрут TUN | `fdfe:dcba:9876::1/126` + маршрут `::/0` **только** при `tunPassesIpv6 == true` (`CoreConfigText.kt:tunIpv6Of`) | Условный Dual-Stack на `testtunN` (см. ниже) |

### Условный IPv6 на testtunN (защита от задержек Happy Eyeballs)

В `keqdroid` IPv6 на `tun0` включается динамически только если активный профиль или конфиг пропускает IPv6 (`tunPassesIpv6`). Если `tun0` поднят без маршрута `::/0`, а `vyspot` безусловно повесит `2001:db8:1::1/64` на `testtunN`, AOSP Tethering анонсирует клиентам хотспота IPv6 Router Advertisement (`SLAAC`). Клиентские ОС начнут слать IPv6-пакеты первыми, а `vyspot` не сможет отправить их в IPv4-only `tun0`, вызывая лишние откаты Happy Eyeballs или потери UDPv6.

Алгоритм `UpstreamMonitor`:
1. Прочитать `LinkProperties` активной сети `TRANSPORT_VPN`.
2. Проверить наличие дефолтного IPv6-маршрута `::/0` в `linkProperties.routes`.
3. Если маршрут `::/0` есть, поднимать `testtunN` в режиме Dual-Stack (`192.0.2.1/30` + `2001:db8:1::1/64`, `TCP MSS = 1360` для IPv4 и `1340` для IPv6).
4. Если маршрута `::/0` нет, поднимать `testtunN` строго как **IPv4-only** (`192.0.2.1/30`, без IPv6-префикса), чтобы клиенты мгновенно работали по IPv4 без попыток IPv6.
5. При смене `LinkProperties` (переключение профиля в `keqdroid` между IPv4-only и Dual-Stack) пересобирать `testtunN` под актуальное семейство адресов.

---

## 2. OwnerGuard (keqdroid:outside-vpn), запрет SO_BINDTODEVICE и двухшаговый Self-Probe

### Как устроен OwnerGuard в keqdroid

На Android 10+ (`SDK >= 29`) в режиме `TUN` при включённом раздельном туннелировании (`AppRoutingMode.onlySelected` или `AppRoutingMode.allExceptSelected`, файл `lib/core/owner_guard.dart`) `keqdroid` поднимает в `KeqdisVpnService` локальный сервер `ConnectionOwnerServer.kt` на абстрактном Unix-сокете (`KEQDROID_OWNER_SOCKET`).

Ядра `Xray-core` (`xray-owner-guard.patch`, `xray-process-route.patch`) и `mihomo` (`mihomo-uid-owner-guard.patch`, `mihomo-uid-owner-handshake.patch`) на каждый входящий пакет из `tun0` запрашивают у `ConnectionOwnerServer` владельца 4-кортежа через `ConnectivityManager.getConnectionOwnerUid(protocol, local, remote)`:
- Если приложение разрешено в VPN, сервер возвращает его `packageName` (для нас это `"com.vyto4ka.vyspot"`).
- Если приложение исключено из VPN, ядро Android скрывает его `UID` от `VpnService` и возвращает `Process.INVALID_UID` (`-1`). `ConnectionOwnerServer` помечает такой поток маркером `keqdroid:outside-vpn`.
- Потоки с маркером `keqdroid:outside-vpn` жёстко блокируются: TCP сбрасывается пакетом `RST` ещё до завершения рукопожатия (`RejectTCPBeforeHandshake`), обычные UDP и DNS отбрасываются (`dnsFromOutsideVPN`).

Полезное следствие: поскольку все исходящие сокеты `libvyspot_dataplane.so` открываются из `App UID`, процессор маршрутизации `keqdroid` видит их как пакет `"com.vyto4ka.vyspot"`. Пользователь может задать в `keqdroid` отдельное правило маршрутизации по приложению специально для `vyspot` (например, направить клиентов хотспота через отдельную зарубежную ноду, оставив сам телефон на другой).

### Строгий запрет SO_BINDTODEVICE

В `lib/core/owner_guard.dart` зафиксирована особенность сетевого стека ядра Linux в Android: системный вызов `ConnectivityManager.getConnectionOwnerUid` внутри `netd` опрашивает `inet_diag` с фильтром `idiag_if = 0`. Если приложение привязало сокет к интерфейсу через `setsockopt(fd, SOL_SOCKET, SO_BINDTODEVICE, "tun0")`, в структуре сокета ядра выставляется `sk->sk_bound_dev_if != 0`. Из-за этого `inet_diag` перестаёт находить сокет, возвращает `INVALID_UID`, и `OwnerGuard` блокирует трафик даже у приложения, которое официально добавлено в белый список VPN.

Инвариант `socket_protector.rs`:
- **Никогда** не вызывать `SO_BINDTODEVICE` на сокетах `vyspot`.
- Привязывать каждый исходящий TCP и UDP сокет исключительно через NDK API `android_setsocknetwork(vpn_net_handle, fd)` из `libandroid.so` (или `Network.bindSocket` в Kotlin). Этот метод проставляет `fwmark` через `/dev/socket/fwmarkd`, оставляя `sk_bound_dev_if == 0`, благодаря чему `getConnectionOwnerUid` всегда корректно видит `UID` пакета `com.vyto4ka.vyspot`.

### Ловушка 172.19.0.2:53 и обязательный двухшаговый Self-Probe

В `ConnectionOwnerServer.kt` (строки 145–151) и патче `mihomo-uid-owner-hijack-addresses.patch` сделано специальное исключение для системного резолвера Android (`AID_DNS = 1051`): когда включён режим `onlySelected` (`systemOutsideVpn == true`), запросы с `INVALID_UID` на внутренний адрес `172.19.0.2:53` **не блокируются** и получают валидный DNS-ответ (`WithAddressesOnly`), иначе системный `dnsmasq`/`netd` зависал бы на таймаутах.

Следствие для `vyspot`: если проверять доступность VPN только пробным DNS-запросом на `172.19.0.2:53`, проверка даст **ложноположительный успех** в ситуации, когда пользователь включил в `keqdroid` режим «Только выбранные приложения» и забыл отметить галочкой `vyspot`. При этом реальный клиентский TCP/UDP трафик сразу упрётся в `RejectTCPBeforeHandshake`.

Правильный двухшаговый `Self-Probe` в `UpstreamMonitor` перед открытием `EgressGate`:
1. **Проверка видимости VPN из App UID:** вызвать `cm.activeNetwork` и `cm.getNetworkCapabilities(cm.activeNetwork)` внутри процесса `vyspot`. Если у `UID 2000` (в `dumpsys connectivity`) сеть `TRANSPORT_VPN` активна, а у `cm.activeNetwork` нашего `App UID` флага `TRANSPORT_VPN` нет (Android скрывает чужой `disallowAllowed` VPN от исключённого UID или не маршрутизирует его по умолчанию), `vyspot` гарантированно исключён из VPN.
2. **TCP-проба вне порта 53:** если `TRANSPORT_VPN` виден, открыть из `App UID` неблокирующий TCP-сокет, привязанный через `vpnNetwork.bindSocket(socket)`, на не-DNS порт (например, `connect()` к `1.1.1.1:443` с коротким дедлайном `800 мс`). Если `OwnerGuard` блокирует наш UID, `RejectTCPBeforeHandshake` мгновенно (`< 15 мс`, локально из `tun0`) вернёт `ECONNREFUSED` (`TCP RST`). При мгновенном локальном `RST` `EgressGate` остаётся закрытым, а UI показывает баннер с кнопкой перехода в настройки раздельного туннелирования `keqdroid`.

---

## 3. FakeDNS / FakeIP, перехват DNS, ICMP и особенности UDP NAT (udp-per-exit)

### Пулы FakeIP и фильтрация доменов

По файлам `lib/core/fake_ip.dart` и `CoreConfigText.kt` в `keqdroid` используются следующие пулы виртуальных адресов:
- **IPv4 FakeIP:** `198.18.0.0/15` (`198.18.0.0/16` в `Xray` и `198.18.0.1/16` в `mihomo`).
- **IPv6 FakeIP:** `2001:2::/48` (RFC 5180 benchmarking block в `mihomo`) и `fc00::/18` (в `Xray`).
- Встроенный список `kFakeIpFilter` в `keqdroid` уже исключает из подмены игровые консоли (`*.nintendo.net`, `*.playstation.net`, `xbox.*`), STUN-серверы (`stun.*.*`), NTP (`time.*`, `ntp.*`), Windows NCSI (`*.msftconnecttest.com`), Android/Apple Captive Portal и `.lan`/`.local`.
- Подсети `testtunN` (`192.0.2.1/30` и `2001:db8:1::1/64`) не пересекаются ни с одним из этих пулов. Все пакеты клиентов на `198.18.0.0/15`, `2001:2::/48` и `fc00::/18` прозрачно принимаются `smoltcp` (`any_ip = true`) и уходят в сокеты, привязанные к `vpnHandle`, где ядро `keqdroid` восстанавливает исходный домен из таблицы FakeIP.

### Выделенные сокеты для DNS и блокировка DoT (:853)

1. `dns_interceptor.rs` перехватывает любые пакеты клиентов на порт `53` (UDP и TCP) независимо от целевого IP (`8.8.8.8:53`, `1.1.1.1:53`, `192.168.43.1:53`) и направляет их на `vpnDns` (`172.19.0.2:53`).
2. Для перехваченных DNS-запросов **обязательно открываются отдельные короткоживущие UDP/TCP сокеты**, а не общий клиентский сокет из таблицы `udp_nat.rs` (объединение потоков сломает сопоставление в привязке `udp-per-exit`, см. ниже).
3. Клиентские запросы `DNS-over-TLS` (`TCP/UDP :853`) по умолчанию сбрасываются (`TCP RST` / дроп), чтобы браузеры и Android-клиенты хотспота откатывались на стандартный порт `53` и получали корректные `FakeIP` от `keqdroid` (опция отключаема в настройках `vyspot`).

### Взаимодействие UDP NAT с патчами udp-per-exit в keqdroid

В `keqdroid` наложены патчи `xray-android-udp-per-exit.patch` и `mihomo-udp-per-exit.patch` (настройка `UDP per exit` / `udpPerExit`):
- Когда в `keqdroid` `UDP per exit` **выключен**, апстрим-ядро использует классический Full-Cone NAT по ключу источника `(src_ip, src_port)`. Первый пакет с одного локального UDP-порта выбирает выходной прокси (`DIRECT` или `PROXY`), и все последующие пакеты с этого же локального порта к другим внешним IP принудительно идут через тот же первый выход.
- Когда `UDP per exit` **включён** (`keqdroid` сам включает его автоматически для региональных пресетов RU/CN/IR), таблица NAT в `Xray`/`mihomo` индексируется парой `(source, outboundTag)`, позволяя одному клиентскому сокету одновременно общаться с локальными/прямыми и проксируемыми адресами без утечки IP.

Реализация в `udp_nat.rs` (`vyspot`):
1. DNS (`*:53`) всегда вынесен на изолированные сокеты и никогда не занимает клиентский порт `udp_nat`.
2. Режим по умолчанию в `vyspot` — **Endpoint-Independent (`Full-Cone` по `(client_ip, client_port)`)**: сохраняет единый порт для WebRTC, STUN, голосовых чатов и P2P-игр. В диагностике UI добавляется рекомендация включить `UDP per exit` в настройках `keqdroid`, если на нём используются сложные правила маршрутизации `DIRECT + PROXY`.
3. В продвинутых настройках `vyspot` добавляется переключатель **Режим UDP NAT**: `Endpoint-Independent (игры и звонки)` / `Per-Destination (строгая маршрутизация по IP)` (ключ `(client_ip, client_port, dst_ip, dst_port)` на случай использования сплит-правил по IP при выключенном `UDP per exit`).

### Локальная обработка ICMP Echo

Сырые `ICMP` (`SOCK_DGRAM` + `IPPROTO_ICMP`) сокеты Android поверх `tun0` ограничены и не пробрасывают произвольные идентификаторы эхо-запросов без искажений. В `keqdroid` (`mihomo`/`Xray`) виртуальный TUN также отвечает на пинги синтетически. Поэтому `icmp_handler.rs` в `vyspot`:
- Отвечает на клиентские `ICMP Echo Request` и `ICMPv6 Echo Request` синтетическим `Echo Reply` прямо из `smoltcp` (после проверки, что `EgressGate` открыт и апстрим жив), обеспечивая мгновенное прохождение сетевых проверок ОС клиентов.
- Генерирует корректные `ICMP Fragmentation Needed (Type 3, Code 4, MTU = 1400)` и `ICMPv6 Packet Too Big (Type 2, MTU = 1400)` для работы Path MTU Discovery.

---

## 4. Границы IPC с keqdroid и Сценарий Б (SOCKS5 LAN прокси 127.0.0.1:1080)

### Экспортируемые компоненты и детекция активного keqdroid

Аудит `android/app/src/main/AndroidManifest.xml` и `MainActivity.kt` в `keqdroid` показал строгую изоляцию:
- `KeqdisVpnService`, `VpnStatusProvider`, `WidgetActionActivity` имеют `android:exported="false"`.
- Broadcast `com.keqdroid.keqdroid.VPN_STATUS_CHANGED` регистрируется с флагом `ContextCompat.RECEIVER_NOT_EXPORTED`, а команды `LaunchAction` (`connect`, `disconnect`, `toggle`) принимаются только изнутри собственного UID приложения (плитки Quick Settings и виджеты самого `keqdroid`).
- Внешнему приложению доступны `MainActivity` (`MAIN/LAUNCHER` и `LEANBACK_LAUNCHER` на Android TV) и `android.intent.action.VIEW` для импорта подписок.

Правила интеграции `vyspot` с `keqdroid`:
1. В `AndroidManifest.xml` нашего приложения объявляется точечный блок `<queries><package android:name="com.keqdroid.keqdroid" /></queries>` (без широкого `QUERY_ALL_PACKAGES`).
2. Установка и версия `keqdroid` определяются через `PackageManager.getPackageInfo("com.keqdroid.keqdroid", 0)`. Быстрый переход в `keqdroid` выполняется через `getLaunchIntentForPackage` (с фоллбэком на `CATEGORY_LEANBACK_LAUNCHER` для ТВ-приставок).
3. Чтобы точно отличить активный TUN-режим `keqdroid` от стороннего VPN (WireGuard, Amnezia, Nekobox), `VyspotShellHelper (UID 2000)` запрашивает владельца активной сети `TRANSPORT_VPN` через системный `IConnectivityManager` / `dumpsys connectivity` (в `App UID` поле `VpnInfo.ownerUid` скрыто на современных версиях Android).

### Порты локального прокси в keqdroid (1080 против 2080)

По файлам `lib/core/local_port_plan.dart`, `lib/core/local_vpn_proxy.dart` и `lib/core/lan_sharing.dart` в `keqdroid` существуют два разных SOCKS5-входа:
1. **Внутренний порт `127.0.0.1:2080` (`socks-in` / `mixed`):** всегда закрыт случайной сессионной парой логин/пароль (`Socks5Credentials.generate()` — 12 байт `Random.secure()` в hex при каждом старте ядра). Подключаться к `2080` извне невозможно.
2. **Порт `LAN прокси` (`socks-lan`, по умолчанию порт `1080`):** включается переключателем «LAN прокси» (`allowLan`) в настройках `keqdroid`, слушает `0.0.0.0:1080` (доступен и по `127.0.0.1:1080`), поддерживает **TCP `CONNECT` и UDP `UDP ASSOCIATE`** (`udp: true` и в `config_gen.dart`, и в `mihomo_config_gen.dart`), по умолчанию работает без пароля либо с заданными пользователем `lanProxyUsername` / `lanProxyPassword`. Если порт `1080` был занят в момент старта, `LocalPortResolver` в `keqdroid` сдвигает его в диапазоне `1081..1104`.

Поэтому для **Сценария Б** («сам телефон ходит напрямую без VPN, а весь трафик клиентов точки доступа заворачивается в `keqdroid` в режиме Прокси + включённый LAN прокси»):
- Модуль `socks5_upstream.rs` в `vyspot` по умолчанию подключается к `127.0.0.1:1080` (с поддержкой ручного ввода порта/пароля и быстрым автосканером `127.0.0.1:1080..1085` при первом включении режима `SOCKS5 Upstream`).
- Все исходящие сокеты к `127.0.0.1:<port>` работают напрямую через loopback,TCP-потоки упаковываются в `SOCKS5 CONNECT`, а клиентский UDP и DNS — в `SOCKS5 UDP ASSOCIATE`.

---

## 5. Перенос packages/kequi и 4 Android-оптимизации UI из keqdroid

### Готовность пакета packages/kequi

В `packages/kequi` находится полностью отвязанный от бизнес-логики пакет (`0` зависимостей от `lib/` самого `keqdroid`, только `flutter`, `dynamic_color`, `material_color_utilities`, `androidx_graphics_shapes` и `video_player` в `pubspec.yaml`, плюс 6 скомпилированных `.frag`-шейдеров). Вместе с пакетом в `vyspot` перенесены вариативные шрифты `Comfortaa`, `Montserrat`, `Rubik` и их лицензии `*-OFL.txt` в `assets/fonts/`.

### Четыре нативные доработки из keqdroid, обязательные к переносу в vyspot

При изучении `MainActivity.kt`, `cpu_affinity.c`, `OemAutostart.kt` и `lib/app.dart` в `keqdroid` обнаружены важные практические фиксы реальных багов прошивок, которые мы перенесём в `vyspot` на старте:

1. **Сброс CPU Affinity (`cpu_affinity.c`):** на чипах big.LITTLE (Snapdragon, Dimensity, Tensor) планировщик Android периодически зажимает объединённый UI/Raster-поток Flutter только на слабых энергоэффективных ядрах Cortex-A55, из-за чего 120 Гц шейдеры `LiquidWave` и графики `StatStrip` начинают микрофризить. Крошечная JNI-функция `resetAffinity()` (`sched_setaffinity` на все доступные ядра в `MainActivity.onResume()` и повторно через `1000 мс`) полностью убирает просадки FPS.
2. **Синхронизация цвета подложки окна до первого кадра (фикс HyperOS / Xiaomi):** сохранение `surfaceArgb` выбранной темы в `SharedPreferences` и вызов `window.setBackgroundDrawable(ColorDrawable(surface))` в `MainActivity.onCreate()` до инициализации движка Flutter устраняют белую полосу под жестовым баром навигации на Xiaomi HyperOS.
3. **Трёхуровневый фоллбэк Material You + AMOLED Black:** на прошивках Realme UI, ColorOS и части Samsung One UI стандартный `system_accent1_500` часто отсутствует или отдаёт дефолтный голубой AOSP. В `MainActivity.kt` из `keqdroid` реализован надёжный каскад: `android.R.color.system_accent1_500` -> JSON `Settings.Secure("theme_customization_overlay_packages")` -> `WallpaperManager.getWallpaperColors(FLAG_SYSTEM)`, плюс функция `applyAmoledBlack(scheme)` для чистого `#000000` на OLED-экранах.
4. **Карта OEM Autostart (`OemAutostart.kt`) и сон шейдеров в фоне:** готовая таблица скрытых системных интентов автозапуска и контроллеров батареи для Xiaomi/HyperOS, Honor, Huawei, OPPO/Realme/OnePlus, Vivo, Samsung и Asus встраивается прямо в `Service Doctor`. Все тикеры `LiquidWave` и `ShapeMorphCycle` жестко засыпают при сворачивании окна (`AppLifecycleListener` -> `TickerMode(enabled: false)`).

---

## 6. Финальная конфигурация контура UID 2000

С учётом принятого решения по отказу от `BIND_ACCESSIBILITY_SERVICE`:
- Манифест `vyspot` **не содержит** `BIND_ACCESSIBILITY_SERVICE` и `QUERY_ALL_PACKAGES` — Google Play Protect не выдаёт предупреждений об «опасном контроле экрана».
- Первичное спаривание встроенного Wireless ADB (`libadb-android`) выполняется один раз за всё время жизни установки: пользователь вводит 6 цифр кода прямо в поле `RemoteInput` шторки уведомления `vyspot` поверх экрана настроек.
- Сразу после спаривания хелпер выдаёт приложению `WRITE_SECURE_SETTINGS` (`pm grant com.vyto4ka.vyspot android.permission.WRITE_SECURE_SETTINGS`), переключает демон на `tcpip:5555` **строго до** запуска `app_process64` (`setsid`, чистый `helper.dex` без `System.loadLibrary`), по желанию скрывает меню «Для разработчиков» (`development_settings_enabled=0`) и на Android 11–16 (`API 30–36`) поднимает фоновый `UID 2000` после ребута даже в чистом поле без Wi-Fi через `LocalOnlyHotspot` + `20 мс` burst.
- Если у пользователя уже запущен `Shizuku`, `Shizuku-Next`, `thedjchi/Shizuku`, `ShizukuPlus`, `Stellar`, `AxManager` или `Sui` (`Shizuku.pingBinder() == true`), `vyspot` подключается через штатный `Shizuku-API` и **никогда** не шлёт `adb tcpip`.

---

## 7. Проверка готовности сборочного стека

Все инструменты проверены реальными компиляциями и тестами:

| Компонент стека | Версия | Результат smoke-проверки |
| :--- | :--- | :--- |
| Flutter / Dart | `Flutter 3.50.0` / `Dart 3.14.0` | `flutter analyze --no-fatal-infos` -> `0 errors/warnings`; `flutter test packages/kequi` -> **`8/8 All tests passed!`** (включая компиляцию всех 6 GLSL-шейдеров) |
| JDK + Android SDK | `OpenJDK 21`, `platforms;android-36`, `build-tools;35.0.0` | Компиляция `javac --release 17` с `android-36/android.jar` + упаковка `d8 --min-api 26` -> валидный `helper.dex` для `app_process64` |
| Android NDK + CMake | `ndk;28.2.13676358` (`r28c`, 16 KB page size ready), `cmake;3.22.1` | Нативная линковка с `libandroid.so` (`android_setsocknetwork`) для `API 26+` прошла без ошибок |
| Rust + `cargo-ndk` | `rustc 1.100.0`, `cargo-ndk 4.1.2`, таргеты `aarch64-linux-android` и `armv7-linux-androideabi` | Кросс-сборка крейта со связкой `smoltcp 0.12` + `tokio 1.55` + `jni 0.21` + `libc 0.2` через `cargo ndk -t arm64-v8a -t armeabi-v7a build --release` -> готовы оба `.so` (`arm64-v8a` и `armeabi-v7a`) |

### Технические нюансы сборки, зафиксированные при проверке

1. **Рабочая директория `cargo ndk`:** `cargo-ndk 4.1.2` вызывает `cargo metadata` в текущем `Cwd` даже при передаче `--manifest-path`. В Gradle-задачах и скриптах сборки запускать `cargo ndk` нужно строго с `workingDir = file("../../rust/vyspot-dataplane")`.
2. **Анализатор Flutter 3.50.0 на `packages/kequi`:** пакет `kequi` написан под `Flutter 3.44.4`, а на `Flutter 3.50.0` выдаёт `info`-уведомления о будущем переезде Material в `package:material_ui`. Запуск `flutter analyze --no-fatal-infos` отсекает информационные подсказки и строго ловит реальные `error` и `warning`.
3. **Готовность к 16 KB Page Size (Android 15/16+):** `NDK r28c` (`28.2.13676358`) из коробки выравнивает ELF-сегменты `libvyspot_dataplane.so` и `libcpu_affinity.so` по границе `16 KB`, что гарантирует запуск на новых устройствах с ядром `16K pages` (Pixel 9/10 и Android 16+).
