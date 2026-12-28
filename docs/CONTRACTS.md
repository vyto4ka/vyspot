# Межслойные контракты vyspot (v0.1.0)

Единая спецификация интерфейсов между 4 слоями (`Flutter UI` <-> `Android App UID` <-> `Helper DEX UID 2000` <-> `Rust Dataplane`). Все модули обязаны строго соблюдать имена полей, типы и коды транзакций ниже.

---

## 1. Контракт JNI: Android (`DataplaneJni.kt`) <-> Rust (`rust/vyspot-dataplane/src/lib.rs`)

Пакет и класс: `com.vyto4ka.vyspot.service.DataplaneJni` (`object DataplaneJni`).
Имя библиотеки: `vyspot_dataplane` (`libvyspot_dataplane.so`).

### Методы JNI

1. `external fun nativeStart(configJson: String): Long`
   - C-имя: `Java_com_vyto4ka_vyspot_service_DataplaneJni_nativeStart`
   - Принимает JSON объекта `DataplaneConfig`:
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
   - Значения `upstreamMode`: `"vpn"` | `"socks5"` | `"fallback_only"`.
   - Значения `udpNatMode`: `"eim"` (Endpoint-Independent по `(client_ip, client_port)`) | `"per_dst"` (4-кортеж `(client_ip, client_port, dst_ip, dst_port)`).
   - Если `upstreamMode != "fallback_only"`, `tunFd >= 0` — это уже сдублированный (`Os.dup`) файловый дескриптор `testtunN`, которым Rust владеет и закрывает при `nativeStop`. Если `upstreamMode == "fallback_only"`, `tunFd` равен `-1` (запускается только `fallback_server`).
   - Возвращает `Long` (`> 0` — непрозрачный указатель `Box::into_raw(engine) as jlong`, `0L` — ошибка запуска).

2. `external fun nativeUpdateUpstream(handle: Long, vpnNetHandle: Long, dnsTarget: String, gateOpen: Boolean): Boolean`
   - C-имя: `Java_com_vyto4ka_vyspot_service_DataplaneJni_nativeUpdateUpstream`
   - Атомарно обновляет `egress_gate` (`AtomicBool`), `vpn_net_handle` (`AtomicU64`) и `dns_target` (`RwLock<SocketAddr>`), а при смене `vpnNetHandle` сигнализирует активным сессиям переоткрыть сокеты.

3. `external fun nativeGetStatsJson(handle: Long): String`
   - C-имя: `Java_com_vyto4ka_vyspot_service_DataplaneJni_nativeGetStatsJson`
   - Возвращает JSON:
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

4. `external fun nativeStop(handle: Long)`
   - C-имя: `Java_com_vyto4ka_vyspot_service_DataplaneJni_nativeStop`
   - Останавливает задачи `tokio`, закрывает `tunFd` (если `>= 0`) и `fallback_server`, освобождает память `Box::from_raw`. Безопасен к `handle == 0L`.

---

## 2. Контракт Binder IPC: Android (`App UID`) <-> Helper DEX (`UID 2000` / `UID 0`)

- Точка входа `app_process`: `com.vyto4ka.vyspot.helper.VyspotShellMain`
- Аргументы CLI при спавне:
  `CLASSPATH=<path_to_helper.dex> setsid app_process /system/bin --nice-name=vyspot_helper com.vyto4ka.vyspot.helper.VyspotShellMain --uid <appUid> --token <hexToken> --pkg com.vyto4ka.vyspot`
- Регистрация `IBinder` в приложении:
  Хелпер передаёт свой `Binder` в закрытый `ContentProvider` приложения (`authority = "com.vyto4ka.vyspot.helper.binder"`, `android:exported="false"`, но `UID 2000` и `UID 0` имеют системный доступ или хелпер вызывает `IActivityManager.getContentProviderExternal("com.vyto4ka.vyspot.helper.binder", 0, tokenBinder, tag)` -> `call(AttributionSource / pkg, authority, "register_binder", sessionToken, Bundle().apply { putBinder("binder", helperBinder) })` с фоллбэком на `cmd activity` / broadcast с `Bundle.putBinder` при необходимости).
- Дескриптор интерфейса Binder: `"com.vyto4ka.vyspot.helper.IVyspotHelper"`.
- **Заголовок каждой транзакции (`data: Parcel`):**
  1. `data.writeInterfaceToken("com.vyto4ka.vyspot.helper.IVyspotHelper")`
  2. `data.writeString(sessionToken)`
  Хелпер в `onTransact` проверяет: `Binder.getCallingUid() == expectedAppUid` (или `0`/`2000`) И `ConstantTimeEquals(token, expectedToken)`. При несовпадении выбрасывает `SecurityException`.
- **Формат ответа (`reply: Parcel`):**
  1. `reply.writeNoException()`
  2. Далее полезная нагрузка по коду транзакции:

| Код | Константа | Доп. поля `data` | Поля `reply` после `writeNoException()` |
| :--- | :--- | :--- | :--- |
| `1` | `CODE_PING` | нет | `reply.writeInt(Process.myUid())`, `reply.writeInt(1)` (protocolVersion) |
| `2` | `CODE_PROBE` | нет | `reply.writeString(probeJson)` (`{"supported":true,"hasTestNetwork":true,"hasPreferTestNetworks":true,"sdkInt":35,"uid":2000,"detail":"ok"}`) |
| `3` | `CODE_SETUP_TEST_TUN` | `writeInt(mtu)`, `writeInt(if (ipv6) 1 else 0)` | `reply.writeInt(1)` (1=ok, 0=err), если 1: `reply.writeString(ifaceName)`, `pfd.writeToParcel(reply, Parcelable.PARCELABLE_WRITE_RETURN_VALUE)`; если 0: `reply.writeString(errorMsg)` |
| `4` | `CODE_TEARDOWN_TEST_TUN` | нет | `reply.writeInt(1)`, `reply.writeString("ok")` |
| `5` | `CODE_SET_PREFER_TEST` | `writeInt(if (prefer) 1 else 0)` | `reply.writeInt(1 or 0)`, `reply.writeString(msg)` |
| `6` | `CODE_START_TETHERING` | `writeInt(type)` (`0`=WIFI, `1`=USB, `5`=ETHERNET) | `reply.writeInt(1 or 0)`, `reply.writeString(msg)` |
| `7` | `CODE_STOP_TETHERING` | `writeInt(type)` (`-1` = stop all active) | `reply.writeInt(1 or 0)`, `reply.writeString(msg)` |
| `8` | `CODE_READ_NEIGHBORS` | нет | `reply.writeString(clientsJsonArray)` (`[{"ip":"192.168.43.52","mac":"aa:bb:cc:dd:ee:ff","iface":"wlan1","state":"REACHABLE"}]`) |
| `9` | `CODE_GET_VPN_OWNER` | нет | `reply.writeString(ownerPackageOrEmpty)` (например `"com.keqdroid.keqdroid"` или `""`) |
| `10` | `CODE_GRANT_PERMISSIONS` | нет | `reply.writeInt(1 or 0)`, `reply.writeString(msg)` (выполняет `pm grant com.vyto4ka.vyspot android.permission.WRITE_SECURE_SETTINGS`) |

---

## 3. Контракт Flutter Platform Channels: `lib/platform/` <-> `MainActivity.kt`

- `MethodChannel`: `"com.vyto4ka.vyspot/methods"`
- `EventChannel`: `"com.vyto4ka.vyspot/events"` (стримит `String` — JSON-строку объекта `AppSnapshot`)

### Методы `MethodChannel`

- `getInitialSnapshot()` -> `String` (JSON `AppSnapshot`)
- `startSession(Map<String, dynamic> settings)` -> `Map<String, dynamic>` (`{"ok": true}` или `{"ok": false, "errorCode": "...", "message": "..."}`)
- `stopSession()` -> `bool`
- `saveSettings(Map<String, dynamic> settings)` -> `bool`
- `runProbe()` -> `String` (JSON `AppSnapshot`)
- `requestShizukuPermission()` -> `bool`
- `startWirelessAdbPairing()` -> `bool` (запускает NSD поиск и показывает уведомление с `RemoteInput` для 6-значного PIN)
- `openWirelessDebuggingSettings()` -> `bool`
- `openKeqdroid()` -> `bool`
- `requestIgnoreBatteryOptimizations()` -> `bool`
- `openOemAutostart()` -> `bool`
- `clearLogs()` -> `bool`
- `setUiVisible(bool visible)` -> `void` (включает/выключает 1 Гц пуш телеметрии при сворачивании приложения)
- `getSystemThemeSeed()` -> `int?` (ARGB32 seed цвет Material You с 3-уровневым фоллбэком)
- `syncWindowSurface(int argb)` -> `void` (кэширует цвет фона окна для HyperOS)

### JSON-схема `AppSnapshot` и `VyspotSettings`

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
    "[12:00:00] vyspot initialized"
  ]
}
```
Значения `session.phase`: `"idle"` | `"starting"` | `"running"` | `"reconnecting"` | `"stopping"` | `"error"`.
Значения `privilege.activeSource`: `"none"` | `"helper"` | `"shizuku"` | `"adb"` | `"root"`.
