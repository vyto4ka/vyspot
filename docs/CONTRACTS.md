# Межслойные контракты vyspot

Спецификация интерфейсов между четырьмя слоями приложения: Flutter UI, Android App UID, Helper DEX (UID 2000 / UID 0) и Rust Dataplane. Все модули обязаны соблюдать приведённые имена полей, типы и коды транзакций.

## 1. Контракт JNI между Android (DataplaneJni.kt) и Rust (rust/vyspot-dataplane/src/lib.rs)

Пакет и класс на стороне Android: com.vyto4ka.vyspot.service.DataplaneJni (синглтон object DataplaneJni).
Имя нативной библиотеки: vyspot_dataplane (libvyspot_dataplane.so).

### Сигнатуры методов JNI

```kotlin
// Java_com_vyto4ka_vyspot_service_DataplaneJni_nativeStart
external fun nativeStart(configJson: String): Long

// Java_com_vyto4ka_vyspot_service_DataplaneJni_nativeGetLastStartError
external fun nativeGetLastStartError(): String

// Java_com_vyto4ka_vyspot_service_DataplaneJni_nativeUpdateUpstream
external fun nativeUpdateUpstream(
    handle: Long,
    vpnNetHandle: Long,
    dnsTarget: String,
    gateOpen: Boolean,
): Boolean

// Java_com_vyto4ka_vyspot_service_DataplaneJni_nativeGetStatsJson
external fun nativeGetStatsJson(handle: Long): String

// Java_com_vyto4ka_vyspot_service_DataplaneJni_nativeStop
external fun nativeStop(handle: Long)
```

### Поведение методов и JSON-схемы

1. nativeStart принимает JSON объекта DataplaneConfig:

```json
{
  "tunFd": 42,
  "mtu": 1400,
  "ipv6Enabled": false,
  "upstreamMode": "vpn",
  "vpnNetHandle": 432902426637,
  "dnsTarget": "172.19.0.2:53",
  "blockDot853": true,
  "udpNatMode": "eim",
  "egressGateOpen": true,
  "socks5Addr": "127.0.0.1:1080",
  "socks5User": "",
  "socks5Pass": "",
  "fallbackEnabled": false,
  "fallbackListenAddr": "0.0.0.0:10800"
}
```

Допустимые значения upstreamMode: vpn, socks5 или fallback_only.
Допустимые значения udpNatMode: eim (Endpoint-Independent по паре client_ip и client_port) или per_dst (по четвёрке client_ip, client_port, dst_ip, dst_port).

Когда upstreamMode отличается от fallback_only, поле tunFd содержит неотрицательный файловый дескриптор testtunN, предварительно сдублированный через Os.dup. После успешного старта Rust владеет этим дескриптором и закрывает его при nativeStop. В режиме fallback_only передаётся tunFd равный -1, и запускается только fallback_server.

Вместо сырого указателя на память nativeStart возвращает положительный целочисленный дескриптор Long (> 0), зарегистрированный в потокобезопасном реестре EngineRegistry (таблица HashMap<i64, Arc<DataplaneEngine>> с монотонно растущим счётчиком дескрипторов). При ошибке запуска метод возвращает 0L.

2. nativeGetLastStartError возвращает текстовое описание последней ошибки запуска, включая паники Rust, перехваченные через catch_unwind. На стороне Kotlin метод DataplaneJni.startWithDetail автоматически запрашивает эту строку, если nativeStart вернул 0L.

3. nativeUpdateUpstream атомарно обновляет egress_gate (AtomicBool), vpn_net_handle (AtomicU64) и dns_target (RwLock<SocketAddr>). Если изменился vpnNetHandle, движок сигнализирует активным сессиям переоткрыть исходящие сокеты. При неизвестном или уже освобождённом дескрипторе метод безопасно возвращает false.

4. nativeGetStatsJson возвращает текущую телеметрию движка в формате JSON:

```json
{
  "rxBytes": 0,
  "txBytes": 0,
  "activeTcp": 0,
  "activeUdp": 0,
  "droppedGatePackets": 0,
  "fallbackRunning": false,
  "lastError": ""
}
```

Если передан недействительный дескриптор, возвращается нулевая статистика с пустым полем lastError.

5. nativeStop удаляет дескриптор из реестра EngineRegistry, останавливает задачи tokio, закрывает tunFd (если он неотрицательный) и fallback_server, после чего освобождает экземпляр Arc<DataplaneEngine>. Повторный вызов и передача значения handle <= 0L безопасны.

## 2. Контракт Binder IPC между Android (App UID) и Helper DEX (UID 2000 / UID 0)

Привилегированный хелпер написан на чистой Java 17 без загрузки нативных .so-библиотек внутри UID 2000. Скрипт tool/build_helper_dex.sh компилирует исходники через javac --release 17, прогоняет юнит-тесты на JVM хоста, а затем сжимает и упаковывает байткод в assets/helper/helper.dex при помощи R8 (конфигурация android/helper/proguard.pro сохраняет точку входа VyspotShellMain.main и метод Binder.onTransact) с минимальным уровнем API 26. Если d8.jar или proguard.pro отсутствуют, скрипт откатывается на прямой вызов d8 с тем же min-api 26.

Точка входа для app_process: com.vyto4ka.vyspot.helper.VyspotShellMain.

Команда запуска хелпера:

```bash
CLASSPATH=<path_to_helper.dex> setsid app_process /system/bin \
  --nice-name=vyspot_helper \
  com.vyto4ka.vyspot.helper.VyspotShellMain \
  --uid <appUid> --token <hexToken> --pkg com.vyto4ka.vyspot
```

### Регистрация IBinder и проверка доступа

После старта хелпер передаёт свой Binder в закрытый ContentProvider приложения с authority com.vyto4ka.vyspot.helper.binder (android:exported="false"). Из контекста UID 2000 или UID 0 хелпер получает провайдер через IActivityManager.getContentProviderExternal и вызывает метод call с операцией register_binder, сессионным токеном и объектом Bundle, содержащим ключ binder. В качестве резервного канала поддерживается отправка broadcast com.vyto4ka.vyspot.action.REGISTER_HELPER_BINDER с тем же Bundle.

Дескриптор интерфейса Binder: com.vyto4ka.vyspot.helper.IVyspotHelper.

Каждая входящая транзакция в Parcel data начинается с двух полей:

```java
data.writeInterfaceToken("com.vyto4ka.vyspot.helper.IVyspotHelper");
data.writeString(sessionToken);
```

В методе onTransact хелпер проверяет два условия: Binder.getCallingUid() совпадает с expectedAppUid (либо равен 0 или 2000), и переданный токен проходит сравнение за постоянное время (constantTimeEquals) с ожидаемым 256-битным сессионным токеном. При любом несовпадении выбрасывается SecurityException.

Каждый ответ в Parcel reply начинается с вызова reply.writeNoException(), за которым идут поля конкретной транзакции.

### Таблица кодов транзакций

| Код | Константа | Доп. поля в data | Поля в reply после writeNoException() |
| :--- | :--- | :--- | :--- |
| 1 | CODE_PING | нет | int Process.myUid(), int 1 (protocolVersion) |
| 2 | CODE_PROBE | нет | String probeJson (supported, hasTestNetwork, hasPreferTestNetworks, sdkInt, uid, detail) |
| 3 | CODE_SETUP_TEST_TUN | int mtu, int ipv6 (1 или 0) | int ok (1 или 0). При 1: String ifaceName и ParcelFileDescriptor с флагом PARCELABLE_WRITE_RETURN_VALUE. При 0: String errorMsg |
| 4 | CODE_TEARDOWN_TEST_TUN | нет | int ok (1 или 0), String msg ("ok" или текст ошибки) |
| 5 | CODE_SET_PREFER_TEST | int prefer (1 или 0) | int ok (1 или 0), String msg |
| 6 | CODE_START_TETHERING | int type (0 для Wi-Fi, 1 для USB, 5 для Ethernet) | int ok (1 или 0), String msg |
| 7 | CODE_STOP_TETHERING | int type (-1 останавливает все активные каналы) | int ok (1 или 0), String msg |
| 8 | CODE_READ_NEIGHBORS | нет | String clientsJsonArray (массив объектов с полями ip, mac, iface, state) |
| 9 | CODE_GET_VPN_OWNER | нет | String ownerPackage (например com.keqdroid.keqdroid или пустая строка) |
| 10 | CODE_GRANT_PERMISSIONS | нет | int ok (1 или 0), String msg (выполняет pm grant для WRITE_SECURE_SETTINGS) |

Примеры JSON-полезной нагрузки для CODE_PROBE и CODE_READ_NEIGHBORS:

```json
{"supported":true,"hasTestNetwork":true,"hasPreferTestNetworks":true,"sdkInt":35,"uid":2000,"detail":"ok"}
```

```json
[{"ip":"192.168.43.52","mac":"aa:bb:cc:dd:ee:ff","iface":"wlan1","state":"REACHABLE"}]
```

## 3. Контракт Flutter Platform Channels между lib/platform/ и MainActivity.kt

Канал вызовов (MethodChannel): com.vyto4ka.vyspot/methods.
Канал событий (EventChannel): com.vyto4ka.vyspot/events. Передаёт JSON-строку объекта AppSnapshot при изменениях состояния и раз в секунду при активной сессии, пока окно приложения открыто.

### Методы MethodChannel

| Метод | Аргументы и возврат | Назначение |
| :--- | :--- | :--- |
| getInitialSnapshot | без аргументов -> String | Возвращает актуальный JSON AppSnapshot при старте UI |
| startSession | Map настроек -> Map | Запускает сессию раздачи. Возвращает ok: true или ok: false с полями errorCode и message |
| stopSession | без аргументов -> bool | Останавливает активную сессию и фоновый сервис |
| saveSettings | Map настроек -> bool | Сохраняет VyspotSettings в SharedPreferences и рассылает снимок |
| runProbe | без аргументов -> String | Выполняет полную проверку окружения и возвращает JSON AppSnapshot |
| requestShizukuPermission | без аргументов -> bool | Запрашивает разрешение Shizuku и при наличии прав запускает хелпер |
| requestRootPermission | без аргументов -> Map | Проверяет доступ к su и пробует запустить хелпер от UID 0. Возвращает поля ok (bool) и detail (String) |
| requestNotificationPermission | без аргументов -> Map | Запрашивает POST_NOTIFICATIONS на Android 13+. Возвращает поля granted (bool) и permanentlyDenied (bool) |
| openNotificationSettings | без аргументов -> bool | Открывает системный экран настроек уведомлений приложения |
| startWirelessAdbPairing | без аргументов -> bool | Запускает NSD-поиск сервиса сопряжения и показывает уведомление с RemoteInput для 6-значного кода |
| openWirelessDebuggingSettings | без аргументов -> bool | Открывает системный экран «Отладка по Wi-Fi» |
| openKeqdroid | без аргументов -> bool | Запускает установленный keqdroid (с поддержкой Leanback Launcher) |
| requestIgnoreBatteryOptimizations | без аргументов -> bool | Открывает системный запрос на исключение из оптимизации батареи |
| openOemAutostart | без аргументов -> bool | Открывает экран автозапуска и энергосбережения прошивки OEM |
| clearLogs | без аргументов -> bool | Очищает кольцевой буфер логов |
| setUiVisible | bool visible -> void | Включает или приостанавливает рассылку телеметрии с частотой 1 Гц при сворачивании окна |
| getSystemThemeSeed | без аргументов -> int? | Возвращает ARGB32 seed-цвет Material You по трёхуровневому каскаду |
| syncWindowSurface | int argb -> void | Сохраняет цвет фона окна в SharedPreferences и обновляет подложку (исправление полосы под баром в HyperOS) |

### JSON-схема AppSnapshot и VyspotSettings

```json
{
  "session": {
    "phase": "idle",
    "ifaceName": "",
    "activeChannels": [],
    "mtu": 1400,
    "ipv6Active": false,
    "dnsTarget": "172.19.0.2:53",
    "rxBytes": 0,
    "txBytes": 0,
    "rxBps": 0,
    "txBps": 0,
    "activeTcp": 0,
    "activeUdp": 0,
    "uptimeSec": 0,
    "fallbackEndpoint": "",
    "errorCode": "",
    "errorMessage": ""
  },
  "upstream": {
    "keqdroidInstalled": false,
    "keqdroidVersion": "",
    "vpnActive": false,
    "vpnOwnerPackage": "",
    "isKeqdroidTun": false,
    "vpnMtu": 1400,
    "vpnHasIpv6": false,
    "vpnDns": "172.19.0.2",
    "splitExcludedWarning": false,
    "socks5Reachable": false
  },
  "privilege": {
    "activeSource": "none",
    "helperAlive": false,
    "helperUid": -1,
    "shizukuRunning": false,
    "shizukuGranted": false,
    "adbPaired": false,
    "pairingInProgress": false,
    "writeSecureGranted": false,
    "rootAvailable": false,
    "rootGranted": false,
    "rootDetail": "",
    "probeSupported": false,
    "probeDetail": ""
  },
  "doctor": {
    "vyspotBatteryUnrestricted": false,
    "keqdroidBatteryUnrestricted": false,
    "notificationsGranted": true,
    "phantomKillerDisabled": true,
    "oemAutostartAvailable": false,
    "oemManufacturer": ""
  },
  "clients": [
    {
      "ip": "192.168.43.52",
      "mac": "aa:bb:cc:dd:ee:ff",
      "iface": "wlan1",
      "state": "REACHABLE"
    }
  ],
  "settings": {
    "channels": ["wifi"],
    "upstreamMode": "vpn",
    "socks5Host": "127.0.0.1",
    "socks5Port": 1080,
    "socks5User": "",
    "socks5Pass": "",
    "killSwitch": true,
    "graceWindowMs": 3000,
    "mtuMode": "auto",
    "customMtu": 1400,
    "allowIpv6": true,
    "customDns": "",
    "blockDot853": true,
    "udpNatMode": "eim",
    "privilegeMode": "auto",
    "adbTcpPort": 5555,
    "coldStartNoWifi": true,
    "stealthDevOptions": false,
    "fallbackPort": 10800,
    "themePreset": "dynamic",
    "amoledBlack": false,
    "fontFamily": "Rubik",
    "localeCode": "system"
  },
  "logs": [
    "[12:00:00.000] vyspot initialized"
  ]
}
```

Допустимые значения session.phase: idle, starting, running, reconnecting, stopping, error.
Допустимые значения privilege.activeSource: none, helper, shizuku, adb, root.
Поля privilege.rootGranted и privilege.rootDetail отражают, получил ли процесс права суперпользователя (включая активный хелпер с UID 0 или сохранённое подтверждение) и причину сбоя при отказе или ошибке запуска su.
