# Интеграция с keqdroid и сборочный стек vyspot

Инженерный справочник по результатам аудита исходного кода Lemonochka/keqdroid (v0.45.2+111, пакет com.keqdroid.keqdroid), всех 28 патчей ядер (Xray-core и mihomo) в tool/patches/, автономного UI-модуля packages/kequi и конфигурации сборочного стека.

## 1. Сетевые параметры TUN в keqdroid и правила для testtunN

Константы из файлов KeqdisVpnService.kt и CoreConfigText.kt в keqdroid и соответствующие им правила для testtunN в vyspot:

| Параметр keqdroid | Значение в коде keqdroid | Правило настройки testtunN в vyspot |
| :--- | :--- | :--- |
| IPv4-адрес TUN | 172.19.0.1/30 (addAddress 172.19.0.1, префикс 30) | Подсеть testtunN фиксирована как 192.0.2.1/30 (RFC 5737), пересечение с 172.19.0.0/30 исключено |
| Внутренний DNS TUN | 172.19.0.2 (TUN_DNS_ADDRESS) | Все клиентские запросы на порт 53 (UDP и TCP) перехватываются и уходят на 172.19.0.2:53 через vpnHandle |
| MTU интерфейса tun0 | 1400 (TUN_MTU = 1400, setMtu 1400) | testtunN поднимается с MTU = clamp(vpnMtu, 1280, 1500), по умолчанию 1400. AOSP Tethering раздаёт его клиентам в DHCP Option 26 и IPv6 RA |
| Тарификация сети | setMetered(false) на Android 10+ | Сокеты vyspot в App UID не ограничиваются системным Data Saver |
| IPv6-адрес и маршрут TUN | fdfe:dcba:9876::1/126 и маршрут ::/0 только при tunPassesIpv6 == true (CoreConfigText.kt, tunIpv6Of) | Условный Dual-Stack на testtunN (описан ниже) |

### Условный IPv6 на testtunN и защита от задержек Happy Eyeballs

В keqdroid стек IPv6 на tun0 включается динамически, только если активный профиль или конфиг пропускает IPv6 (tunPassesIpv6). Если tun0 поднят без маршрута ::/0, а vyspot безусловно назначит 2001:db8:1::1/64 на testtunN, AOSP Tethering разошлёт клиентам хотспота IPv6 Router Advertisement (SLAAC). Клиентские ОС начнут слать IPv6-пакеты первыми, а vyspot не сможет отправить их в IPv4-only tun0, что приведёт к лишним откатам Happy Eyeballs и потерям UDPv6.

Алгоритм UpstreamMonitor:

1. Прочитать LinkProperties активной сети TRANSPORT_VPN.
2. Проверить наличие дефолтного IPv6-маршрута ::/0 в linkProperties.routes.
3. Если маршрут ::/0 есть, поднять testtunN в режиме Dual-Stack (192.0.2.1/30 и 2001:db8:1::1/64, TCP MSS 1360 для IPv4 и 1340 для IPv6).
4. Если маршрута ::/0 нет, поднять testtunN строго как IPv4-only (192.0.2.1/30 без IPv6-префикса), чтобы клиенты сразу работали по IPv4 без попыток IPv6.
5. При смене LinkProperties (например, при переключении профиля в keqdroid между IPv4-only и Dual-Stack) пересобрать testtunN под актуальное семейство адресов.

## 2. OwnerGuard (keqdroid:outside-vpn), запрет SO_BINDTODEVICE и двухшаговый Self-Probe

### Как устроен OwnerGuard в keqdroid

На Android 10+ (SDK >= 29) в режиме TUN при включённом раздельном туннелировании (AppRoutingMode.onlySelected или AppRoutingMode.allExceptSelected, файл lib/core/owner_guard.dart) keqdroid запускает внутри KeqdisVpnService локальный сервер ConnectionOwnerServer.kt на абстрактном Unix-сокете KEQDROID_OWNER_SOCKET.

Ядра Xray-core (патчи xray-owner-guard.patch и xray-process-route.patch) и mihomo (патчи mihomo-uid-owner-guard.patch и mihomo-uid-owner-handshake.patch) на каждый входящий пакет из tun0 запрашивают у ConnectionOwnerServer владельца четвёрки адресов через ConnectivityManager.getConnectionOwnerUid(protocol, local, remote):

- Если приложение допущено в VPN, сервер возвращает его packageName (для vyspot это com.vyto4ka.vyspot).
- Если приложение исключено из VPN, ядро Android скрывает его UID от VpnService и возвращает Process.INVALID_UID (-1). ConnectionOwnerServer помечает такой поток маркером keqdroid:outside-vpn.
- Потоки с маркером keqdroid:outside-vpn жёстко блокируются: TCP сбрасывается пакетом RST до завершения рукопожатия (RejectTCPBeforeHandshake), а обычные UDP и DNS отбрасываются (dnsFromOutsideVPN).

Поскольку все исходящие сокеты libvyspot_dataplane.so открываются из App UID, маршрутизатор keqdroid видит их как пакет com.vyto4ka.vyspot. Пользователь может задать в keqdroid отдельное правило маршрутизации для vyspot и направить клиентов хотспота через отдельную ноду, оставив сам телефон на другой.

### Строгий запрет SO_BINDTODEVICE

В lib/core/owner_guard.dart зафиксирована особенность сетевого стека Linux в Android: системный вызов ConnectivityManager.getConnectionOwnerUid внутри netd опрашивает inet_diag с фильтром idiag_if = 0. Если приложение привязывает сокет к интерфейсу вызовом setsockopt(fd, SOL_SOCKET, SO_BINDTODEVICE, "tun0"), в структуре сокета ядра выставляется sk->sk_bound_dev_if != 0. После этого inet_diag перестаёт находить сокет, возвращает INVALID_UID, и OwnerGuard блокирует трафик даже для приложения из белого списка VPN.

Инвариант модуля egress_android.rs:

- Никогда не вызывать SO_BINDTODEVICE на сокетах vyspot.
- Привязывать каждый исходящий TCP- и UDP-сокет только через NDK API android_setsocknetwork(vpn_net_handle, fd) из libandroid.so (или Network.bindSocket в Kotlin). Этот вызов проставляет fwmark через /dev/socket/fwmarkd и оставляет sk_bound_dev_if равным 0, поэтому getConnectionOwnerUid всегда корректно определяет UID пакета com.vyto4ka.vyspot.

### Ловушка 172.19.0.2:53 и обязательный двухшаговый Self-Probe

В ConnectionOwnerServer.kt (строки 145-151) и патче mihomo-uid-owner-hijack-addresses.patch сделано исключение для системного резолвера Android (AID_DNS = 1051): в режиме onlySelected (systemOutsideVpn == true) запросы с INVALID_UID на внутренний адрес 172.19.0.2:53 не блокируются и получают валидный DNS-ответ (WithAddressesOnly), чтобы системные dnsmasq и netd не зависали на таймаутах.

Из-за этого проверка доступности VPN одним лишь DNS-запросом на 172.19.0.2:53 даст ложный успех, когда пользователь включил в keqdroid режим «Только выбранные приложения» и забыл отметить vyspot. Реальный клиентский TCP- и UDP-трафик при этом сразу упрётся в RejectTCPBeforeHandshake.

Двухшаговый Self-Probe в UpstreamMonitor перед открытием EgressGate работает так:

1. Проверка видимости VPN из App UID. Приложение вызывает cm.activeNetwork и cm.getNetworkCapabilities(cm.activeNetwork) из своего процесса. Если UID 2000 через dumpsys connectivity видит активную сеть TRANSPORT_VPN, а у cm.activeNetwork нашего App UID флага TRANSPORT_VPN нет (Android скрывает чужой VPN от исключённого UID или не маршрутизирует его по умолчанию), vyspot гарантированно исключён из VPN.
2. TCP-проба вне порта 53. Если TRANSPORT_VPN виден, приложение открывает из App UID неблокирующий TCP-сокет, привязывает его через vpnNetwork.bindSocket(socket) и вызывает connect() на 1.1.1.1:443 с таймаутом 800 мс. Если OwnerGuard блокирует наш UID, RejectTCPBeforeHandshake локально из tun0 за время меньше 15 мс возвращает ECONNREFUSED (TCP RST). При таком мгновенном локальном RST EgressGate остаётся закрытым, а UI показывает баннер с переходом в настройки раздельного туннелирования keqdroid.

## 3. FakeDNS / FakeIP, перехват DNS, ICMP и особенности UDP NAT (udp-per-exit)

### Пулы FakeIP и фильтрация доменов

По файлам lib/core/fake_ip.dart и CoreConfigText.kt в keqdroid используются такие пулы виртуальных адресов:

- IPv4 FakeIP: 198.18.0.0/15 (198.18.0.0/16 в Xray и 198.18.0.1/16 в mihomo).
- IPv6 FakeIP: 2001:2::/48 (блок RFC 5180 в mihomo) и fc00::/18 (в Xray).
- Встроенный список kFakeIpFilter в keqdroid исключает из подмены игровые консоли (*.nintendo.net, *.playstation.net, xbox.*), STUN-серверы (stun.*.*), NTP (time.*, ntp.*), Windows NCSI (*.msftconnecttest.com), Android/Apple Captive Portal, а также зоны .lan и .local.

Подсети testtunN (192.0.2.1/30 и 2001:db8:1::1/64) не пересекаются с этими пулами. Пакеты клиентов на 198.18.0.0/15, 2001:2::/48 и fc00::/18 принимаются smoltcp (any_ip = true) и уходят в сокеты, привязанные к vpnHandle, где ядро keqdroid восстанавливает исходный домен из таблицы FakeIP.

### Выделенные сокеты для DNS и блокировка DoT (порт 853)

1. Модуль dns_hijack.rs перехватывает любые пакеты клиентов на порт 53 (UDP и TCP) независимо от целевого IP (8.8.8.8:53, 1.1.1.1:53, 192.168.43.1:53) и перенаправляет их на vpnDns (172.19.0.2:53).
2. Для перехваченных DNS-запросов всегда открываются отдельные короткоживущие UDP- или TCP-сокеты, а не общий клиентский сокет из таблицы udp_nat.rs. Объединение потоков сломало бы сопоставление в привязке udp-per-exit.
3. Клиентские запросы DNS-over-TLS на TCP/UDP порт 853 по умолчанию сбрасываются (TCP RST или дроп), чтобы браузеры и Android-клиенты хотспота откатывались на порт 53 и получали FakeIP от keqdroid. Эту блокировку можно отключить в настройках vyspot.

### Взаимодействие UDP NAT с патчами udp-per-exit в keqdroid

В keqdroid применены патчи xray-android-udp-per-exit.patch и mihomo-udp-per-exit.patch (настройка UDP per exit / udpPerExit):

- Когда UDP per exit выключен, ядро использует классический Full-Cone NAT по ключу источника (src_ip, src_port). Первый пакет с локального UDP-порта выбирает выход (DIRECT или PROXY), и все последующие пакеты с того же порта к другим внешним IP принудительно идут через тот же выход.
- Когда UDP per exit включён (keqdroid включает его автоматически для региональных пресетов RU, CN и IR), таблица NAT в Xray и mihomo индексируется парой (source, outboundTag). Один клиентский сокет может одновременно работать с прямыми и проксируемыми адресами без утечки IP.

Реализация в модуле udp_nat.rs:

1. DNS на порту 53 вынесен на изолированные сокеты и никогда не занимает клиентский порт в таблице udp_nat.
2. Режим по умолчанию в vyspot это Endpoint-Independent (Full-Cone по паре client_ip и client_port). Он сохраняет единый порт для WebRTC, STUN, голосовых звонков и P2P-игр. При использовании смешанных правил DIRECT и PROXY рекомендуется включить UDP per exit в настройках keqdroid.
3. В расширенных настройках vyspot есть переключатель режима UDP NAT: Endpoint-Independent (игры и звонки) и Per-Destination (строгая маршрутизация по IP, ключ по четвёрке client_ip, client_port, dst_ip, dst_port на случай выключенного UDP per exit).

### Локальная обработка ICMP Echo

Сырые ICMP-сокеты (SOCK_DGRAM с IPPROTO_ICMP) в Android поверх tun0 ограничены и не пробрасывают произвольные идентификаторы эхо-запросов без искажений. В keqdroid (mihomo и Xray) виртуальный TUN тоже отвечает на пинги синтетически. Поэтому модуль icmp_handler.rs в vyspot выполняет две задачи:

- Отвечает на клиентские ICMP Echo Request и ICMPv6 Echo Request синтетическим Echo Reply прямо из smoltcp (после проверки, что EgressGate открыт и апстрим доступен), благодаря чему клиентские ОС без задержек проходят сетевые проверки.
- Генерирует ICMP Fragmentation Needed (Type 3, Code 4, MTU 1400) и ICMPv6 Packet Too Big (Type 2, MTU 1400) для корректной работы Path MTU Discovery.

## 4. Границы IPC с keqdroid и Сценарий Б (SOCKS5 LAN прокси 127.0.0.1:1080)

### Экспортируемые компоненты и детекция активного keqdroid

Аудит AndroidManifest.xml и MainActivity.kt в keqdroid подтвердил изоляцию внутренних компонентов:

- KeqdisVpnService, VpnStatusProvider и WidgetActionActivity имеют атрибут android:exported="false".
- Broadcast com.keqdroid.keqdroid.VPN_STATUS_CHANGED регистрируется с флагом ContextCompat.RECEIVER_NOT_EXPORTED, а команды LaunchAction (connect, disconnect, toggle) принимаются только из собственного UID приложения (плитки Quick Settings и виджеты самого keqdroid).
- Внешним приложениям доступны MainActivity (MAIN/LAUNCHER и LEANBACK_LAUNCHER на Android TV) и интент android.intent.action.VIEW для импорта подписок.

Правила интеграции vyspot с keqdroid:

1. В AndroidManifest.xml объявлен точечный блок видимости пакетов без широкого разрешения QUERY_ALL_PACKAGES:

```xml
<queries>
    <package android:name="com.keqdroid.keqdroid" />
</queries>
```

2. Установка и версия keqdroid определяются через PackageManager.getPackageInfo для пакета com.keqdroid.keqdroid. Переход в приложение выполняется через getLaunchIntentForPackage с запасным вариантом CATEGORY_LEANBACK_LAUNCHER для ТВ-приставок.
3. Чтобы отличать активный TUN-режим keqdroid от стороннего VPN (WireGuard, Amnezia, Nekobox), хелпер в UID 2000 запрашивает владельца активной сети TRANSPORT_VPN через системный IConnectivityManager или dumpsys connectivity, так как в App UID поле VpnInfo.ownerUid скрыто на современных версиях Android.

### Порты локального прокси в keqdroid (1080 против 2080)

По файлам lib/core/local_port_plan.dart, lib/core/local_vpn_proxy.dart и lib/core/lan_sharing.dart в keqdroid есть два отдельных SOCKS5-входа:

1. Внутренний порт 127.0.0.1:2080 (socks-in / mixed) всегда защищён случайной сессионной парой логина и пароля (Socks5Credentials.generate генерирует 12 байт через Random.secure в hex при каждом старте ядра). Подключиться к порту 2080 снаружи нельзя.
2. Порт LAN прокси (socks-lan, по умолчанию 1080) включается переключателем «LAN прокси» (allowLan) в настройках keqdroid. Он слушает 0.0.0.0:1080 (доступен и по 127.0.0.1:1080), поддерживает TCP CONNECT и UDP ASSOCIATE (параметр udp: true в config_gen.dart и mihomo_config_gen.dart), по умолчанию работает без пароля либо с заданными пользователем lanProxyUsername и lanProxyPassword. Если порт 1080 занят на момент старта, LocalPortResolver в keqdroid сдвигает его в диапазон 1081..1104.

Для Сценария Б (сам телефон ходит напрямую без VPN, а весь трафик клиентов точки доступа идёт через keqdroid в режиме Прокси с включённым LAN прокси) модуль socks5_upstream.rs по умолчанию подключается к 127.0.0.1:1080, поддерживает ручной ввод порта и учётных данных, а также быстрый автосканер диапазона 127.0.0.1:1080..1085. Исходящие сокеты к 127.0.0.1 работают напрямую через loopback: TCP-потоки упаковываются в SOCKS5 CONNECT, а клиентские UDP и DNS в SOCKS5 UDP ASSOCIATE.

## 5. Пакет packages/kequi и четыре Android-оптимизации UI из keqdroid

### Автономный пакет packages/kequi

В каталоге packages/kequi расположен отвязанный от бизнес-логики UI-модуль без зависимостей от lib/ самого keqdroid. В его pubspec.yaml указаны только flutter, dynamic_color, material_color_utilities, androidx_graphics_shapes и video_player, а также 6 скомпилированных .frag-шейдеров. Вместе с пакетом в assets/fonts/ перенесены вариативные шрифты Comfortaa, Montserrat и Rubik с файлами лицензий OFL.

### Четыре нативные доработки из keqdroid, перенесённые в vyspot

При анализе MainActivity.kt, cpu_affinity.c, OemAutostart.kt и lib/app.dart в keqdroid были выделены четыре практических исправления багов Android-прошивок, которые реализованы в vyspot:

1. Увод UI-потока с энергоэффективных ядер (cpu_affinity.c). На процессорах big.LITTLE (Snapdragon, Dimensity, Tensor) планировщик Android периодически закрепляет поток Flutter UI/Raster на слабых ядрах Cortex-A55, из-за чего 120 Гц шейдеры LiquidWave и графики StatStrip начинают дергаться. Нативная функция NativeHelper.avoidEfficiencyCores() читает cpuinfo_max_freq и вызывает sched_setaffinity для текущего потока на ядра быстрее минимального кластера в MainActivity.onResume() и повторно через 1000 мс.
2. Синхронизация цвета подложки окна до первого кадра (фикс HyperOS и Xiaomi). Сохранение surfaceArgb выбранной темы в SharedPreferences и вызов window.setBackgroundDrawable(ColorDrawable(surface)) в MainActivity.onCreate() до инициализации движка Flutter убирают белую полосу под жестовым баром навигации на Xiaomi HyperOS.
3. Трёхуровневый фоллбэк Material You и AMOLED Black. На прошивках Realme UI, ColorOS и части Samsung One UI ресурс system_accent1_500 часто отсутствует или отдаёт стандартный голубой AOSP. В MainActivity.kt работает каскад из трёх источников: android.R.color.system_accent1_500, затем JSON из Settings.Secure (ключ theme_customization_overlay_packages) и наконец WallpaperManager.getWallpaperColors(FLAG_SYSTEM). Поверх схемы применяется applyAmoledBlack для чистого #000000 на OLED-экранах.
4. Карта OEM Autostart (OemAutostart.kt) и пауза шейдеров в фоне. Таблица системных интентов автозапуска и настроек батареи для Xiaomi/HyperOS, Honor, Huawei, OPPO/Realme/OnePlus, Vivo, Samsung и Asus встроена в Service Doctor. Тикеры LiquidWave и ShapeMorphCycle останавливаются при сворачивании окна через AppLifecycleListener и TickerMode(enabled: false).

## 6. Конфигурация контура UID 2000

Приложение не использует BIND_ACCESSIBILITY_SERVICE и QUERY_ALL_PACKAGES в AndroidManifest.xml, поэтому Google Play Protect не выдаёт предупреждений о контроле экрана.

Первичное сопряжение встроенного Wireless ADB (libadb-android) выполняется один раз за время установки: пользователь вводит 6 цифр кода прямо в поле RemoteInput уведомления vyspot поверх системного экрана настроек.

После сопряжения хелпер выдаёт приложению разрешение WRITE_SECURE_SETTINGS (через pm grant), переводит демон adbd на tcpip:5555 строго до запуска app_process64 (через setsid, чистый helper.dex без вызовов System.loadLibrary), по желанию скрывает меню «Для разработчиков» (development_settings_enabled=0) и на Android 11-16 (API 30-36) умеет поднимать фоновый процесс UID 2000 после перезагрузки без подключения к Wi-Fi через LocalOnlyHotspot и короткий импульс 20 мс.

Если на устройстве уже запущен Shizuku, Shizuku-Next, thedjchi/Shizuku, ShizukuPlus, Stellar, AxManager или Sui (Shizuku.pingBinder() возвращает true), vyspot подключается через штатный Shizuku-API и никогда не отправляет команду adb tcpip.

## 7. Сборочный стек и технические нюансы

Проверенные версии инструментов и результаты smoke-сборки:

| Компонент стека | Версия | Результат проверки |
| :--- | :--- | :--- |
| Flutter и Dart | Flutter 3.50.0, Dart 3.14.0 | flutter analyze с флагом --no-fatal-infos даёт 0 ошибок и предупреждений, flutter test packages/kequi проходит 8 из 8 тестов (включая компиляцию всех 6 GLSL-шейдеров) |
| JDK и Android SDK | OpenJDK 21, platforms android-36, build-tools 35.0.0 | Компиляция javac --release 17 и упаковка через R8 с правилами android/helper/proguard.pro (или d8 --min-api 26 в резервном режиме) собирают рабочий helper.dex для app_process64 |
| Android NDK и CMake | NDK r28c (28.2.13676358, выравнивание 16 KB), CMake 3.22.1 | Нативная линковка с libandroid.so (android_setsocknetwork) для API 26+ проходит без ошибок |
| Rust и cargo-ndk | rustc 1.100.0, cargo-ndk 4.1.2, таргеты aarch64-linux-android и armv7-linux-androideabi | Кросс-сборка крейта со связкой smoltcp 0.12, tokio 1.55, jni 0.21 и libc 0.2 собирает оба .so (arm64-v8a и armeabi-v7a) |

### Технические нюансы сборки

1. Рабочая директория cargo ndk. Инструмент cargo-ndk 4.1.2 запускает cargo metadata в текущем рабочем каталоге даже при передаче флага manifest-path. В Gradle-задачах и скриптах нужно запускать cargo ndk строго из каталога rust/vyspot-dataplane (это автоматизировано в скрипте tool/build_rust_android.sh).
2. Анализатор Flutter 3.50.0 на packages/kequi. Пакет kequi написан под Flutter 3.44.4 и на Flutter 3.50.0 выводит info-подсказки о будущем переносе Material в package:material_ui. Запуск с флагом --no-fatal-infos отсекает информационные подсказки и оставляет реальные ошибки и предупреждения.
3. Выравнивание 16 KB Page Size (Android 15/16+). NDK r28c (28.2.13676358) автоматически выравнивает ELF-сегменты библиотек libvyspot_dataplane.so и libcpu_affinity.so по границе 16 KB, обеспечивая запуск на устройствах с ядром 16K pages (Pixel 9/10 и Android 16+).
