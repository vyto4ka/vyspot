// ignore: unused_import
import 'package:intl/intl.dart' as intl;
import 'app_localizations.dart';

// ignore_for_file: type=lint

/// The translations for Russian (`ru`).
class AppLocalizationsRu extends AppLocalizations {
  AppLocalizationsRu([String locale = 'ru']) : super(locale);

  @override
  String get appTitle => 'vyspot';

  @override
  String get navDashboard => 'Раздача';

  @override
  String get navClients => 'Клиенты';

  @override
  String get navSettings => 'Настройки';

  @override
  String get noticeSplitExcluded =>
      'vyspot исключён из сплит-туннеля keqdroid (правило outside-vpn). Добавьте vyspot в список проксируемых приложений или переключите апстрим в SOCKS5';

  @override
  String get actionOpenKeqdroid => 'Открыть keqdroid';

  @override
  String get privilegeSetupTitle => 'Требуется доступ UID 2000';

  @override
  String get privilegeSetupBody =>
      'Для прозрачной маршрутизации без root подключите Shizuku или выполните однократное сопряжение Wireless ADB';

  @override
  String get privilegeSetupPairing =>
      'Ожидание 6-значного кода сопряжения в уведомлении';

  @override
  String get actionConnectShizuku => 'Подключить Shizuku';

  @override
  String get actionPairWirelessAdb =>
      'Спарить Wireless ADB (6-значный PIN в шторке)';

  @override
  String get actionOpenWirelessDebugging => 'Открыть отладку по Wi-Fi';

  @override
  String get actionSwitchFallback => 'Local Proxy Fallback';

  @override
  String get phaseIdle => 'Остановлено';

  @override
  String get phaseStarting => 'Запуск сетевого моста';

  @override
  String get phaseRunning => 'Раздача активна';

  @override
  String get phaseReconnecting => 'Переподключение апстрима';

  @override
  String get phaseStopping => 'Остановка';

  @override
  String get phaseError => 'Ошибка сессии';

  @override
  String get actionStart => 'Запустить раздачу';

  @override
  String get actionStop => 'Остановить раздачу';

  @override
  String get statusReadyTtl => 'Готов к запуску · TTL 64';

  @override
  String statusActiveInterface(String iface) {
    return '$iface · TTL 64';
  }

  @override
  String statusLocalProxyActive(String endpoint) {
    return 'Локальный прокси · $endpoint';
  }

  @override
  String get metricDownload => 'Приём';

  @override
  String get metricUpload => 'Отдача';

  @override
  String get metricClients => 'Клиенты';

  @override
  String get metricUptime => 'Время';

  @override
  String get sectionChannels => 'Каналы раздачи';

  @override
  String get channelWifi => 'Wi-Fi';

  @override
  String get channelUsb => 'USB';

  @override
  String get channelEthernet => 'Ethernet';

  @override
  String get sectionUpstream => 'Апстрим';

  @override
  String upstreamKeqdroidTun(int mtu, String dns) {
    return 'keqdroid · TUN · MTU $mtu · $dns';
  }

  @override
  String upstreamSystemVpn(int mtu, String dns) {
    return 'Системный VPN · MTU $mtu · $dns';
  }

  @override
  String get upstreamNoVpn => 'Системный VPN не активен';

  @override
  String upstreamKeqdroidSocks(String endpoint) {
    return 'keqdroid · SOCKS5 $endpoint';
  }

  @override
  String upstreamSocksOffline(String endpoint) {
    return 'SOCKS5 $endpoint · ожидание';
  }

  @override
  String upstreamFallbackSummary(int port) {
    return 'Local Proxy Fallback · порт $port';
  }

  @override
  String get stackDual => 'IPv4 + IPv6 Dual-Stack';

  @override
  String get stackIpv4Only => 'Только IPv4';

  @override
  String get privNone => 'UID 2000 не активен';

  @override
  String get privHelper => 'UID 2000 · Helper';

  @override
  String get privShizuku => 'UID 2000 · Shizuku';

  @override
  String get privAdb => 'UID 2000 · Wireless ADB';

  @override
  String get privRoot => 'UID 0 · Native Root';

  @override
  String get bridgeSummaryTitle => 'Параметры сетевого моста';

  @override
  String get bridgeInterface => 'Интерфейс';

  @override
  String get bridgeInterfaceNone => 'Не активен';

  @override
  String get bridgeMtu => 'MTU';

  @override
  String get bridgeIpFamily => 'Семейство IP';

  @override
  String get bridgeDns => 'DNS';

  @override
  String get bridgeTtl => 'Нормализация TTL';

  @override
  String get bridgeTtlValue => '64';

  @override
  String get bridgeActiveFlows => 'Активные потоки';

  @override
  String bridgeFlowsValue(int tcp, int udp) {
    return 'TCP $tcp · UDP $udp';
  }

  @override
  String get bridgeTrafficTotal => 'Трафик за сессию';

  @override
  String get fallbackCardTitle => 'Локальный прокси-сервер';

  @override
  String get fallbackEndpointLabel => 'Адрес прокси (SOCKS5 / HTTP)';

  @override
  String get fallbackPacLabel => 'Автонастройка PAC URL';

  @override
  String get actionCopy => 'Копировать';

  @override
  String get copiedToClipboard => 'Скопировано в буфер обмена';

  @override
  String get clientsSectionTitle => 'Подключённые клиенты (ARP / NDP)';

  @override
  String get actionRefresh => 'Обновить';

  @override
  String get clientsEmptyTitle => 'Нет подключённых устройств';

  @override
  String get clientsEmptyBody =>
      'Подключите клиент к точке доступа Wi-Fi, по USB-кабелю или Ethernet';

  @override
  String get settingsUpstreamSection => 'Апстрим и защита';

  @override
  String get upstreamModeTitle => 'Режим апстрима';

  @override
  String get upstreamModeVpn => 'Системный VPN / keqdroid TUN';

  @override
  String get upstreamModeSocks5 => 'SOCKS5 прокси keqdroid';

  @override
  String get upstreamModeFallback => 'Локальный прокси без ADB';

  @override
  String get socks5ConfigTitle => 'Параметры SOCKS5 прокси';

  @override
  String get socks5HostLabel => 'Хост SOCKS5';

  @override
  String get socks5PortLabel => 'Порт SOCKS5';

  @override
  String get socks5UserLabel => 'Имя пользователя';

  @override
  String get socks5PassLabel => 'Пароль';

  @override
  String get socks5AuthNone => 'Без авторизации';

  @override
  String socks5AuthConfigured(String user) {
    return 'Логин: $user';
  }

  @override
  String get killSwitchTitle => 'Kill Switch';

  @override
  String get killSwitchSubtitle =>
      'Мгновенно закрывать шлюз EgressGate при потере VPN';

  @override
  String get graceWindowTitle => 'Окно переподключения';

  @override
  String graceWindowMsValue(int ms) {
    return '$ms мс';
  }

  @override
  String get mtuModeTitle => 'Режим MTU';

  @override
  String get mtuModeAuto => 'Авто из VPN';

  @override
  String get mtuModeManual => 'Ручной';

  @override
  String customMtuTitle(int mtu) {
    return 'Значение MTU ($mtu)';
  }

  @override
  String get allowIpv6Title => 'Разрешить IPv6 при наличии в VPN';

  @override
  String get allowIpv6Subtitle =>
      'Включать Dual-Stack на testtun только при наличии маршрута ::/0';

  @override
  String get fallbackPortTitle => 'Порт Local Proxy Fallback';

  @override
  String get settingsDnsNatSection => 'DNS и UDP NAT';

  @override
  String get customDnsTitle => 'Кастомный DNS';

  @override
  String customDnsAutoSubtitle(String dns) {
    return 'Авто из VPN ($dns)';
  }

  @override
  String get customDnsHint => 'Пусто — авто 172.19.0.2 из VPN';

  @override
  String get blockDotTitle => 'Блокировать клиентский DoT (:853)';

  @override
  String get blockDotSubtitle =>
      'Сохраняет маршрутизацию FakeIP и доменных правил keqdroid';

  @override
  String get udpNatModeTitle => 'Режим UDP NAT';

  @override
  String get udpNatEim => 'Endpoint-Independent (игры и звонки)';

  @override
  String get udpNatPerDst => 'Per-Destination (строгие IP-правила)';

  @override
  String get settingsPrivilegeSection => 'Привилегии и встроенный ADB';

  @override
  String get privilegeModeTitle => 'Источник привилегий';

  @override
  String get privilegeModeAuto => 'Auto';

  @override
  String get privilegeModeShizuku => 'Shizuku';

  @override
  String get privilegeModeAdb => 'ADB';

  @override
  String get privilegeModeRoot => 'Root';

  @override
  String get pairAdbTileTitle =>
      'Спарить Wireless ADB (ввод PIN в уведомлении)';

  @override
  String get pairAdbTileSubtitle =>
      'Поиск порта по NSD и ввод 6-значного кода через шторку';

  @override
  String get wirelessDebugTileTitle => 'Настройки отладки по Wi-Fi';

  @override
  String get wirelessDebugTileSubtitle =>
      'Открыть системное меню для получения кода сопряжения';

  @override
  String get probeTileTitle => 'Проверить совместимость (ProbeRunner)';

  @override
  String get probeNotRunSubtitle =>
      'Проверить доступность TestNetworkManager и setPreferTestNetworks';

  @override
  String probeSupportedSubtitle(String detail) {
    return 'Совместимо · $detail';
  }

  @override
  String probeUnsupportedSubtitle(String detail) {
    return 'Не подтверждено · $detail';
  }

  @override
  String get adbTcpPortTitle => 'Порт ADB TCP';

  @override
  String get coldStartTitle => 'Холодный старт без Wi-Fi (Android 11–16)';

  @override
  String get coldStartSubtitle =>
      'Временный LocalOnlyHotspot для запуска хелпера после ребута';

  @override
  String get stealthDevTitle => 'Stealth-скрытие меню разработчика для банков';

  @override
  String get stealthDevSubtitle =>
      'Сбрасывать флаги отладки сразу после старта хелпера';

  @override
  String get settingsDoctorSection => 'Service Doctor';

  @override
  String get doctorVyspotBattery => 'Батарея vyspot без ограничений';

  @override
  String get doctorKeqdroidBattery => 'Батарея keqdroid';

  @override
  String get doctorPhantomKiller => 'Phantom Process Killer';

  @override
  String get doctorOemAutostart => 'OEM автозапуск';

  @override
  String get doctorOk => 'В норме';

  @override
  String get doctorNeedsAttention => 'Требуется настройка';

  @override
  String get doctorKeqdroidMissing => 'keqdroid не установлен';

  @override
  String get actionFix => 'Исправить';

  @override
  String get settingsAppearanceSection => 'Оформление и диагностика';

  @override
  String get themePresetTitle => 'Цветовой пресет';

  @override
  String get themeDynamic => 'Системный Material You';

  @override
  String get themeOcean => 'Океан';

  @override
  String get themeEmerald => 'Изумруд';

  @override
  String get themeAmber => 'Янтарь';

  @override
  String get themeGraphite => 'Графит';

  @override
  String get amoledBlackTitle => 'AMOLED Pure Black';

  @override
  String get amoledBlackSubtitle =>
      'Чистый чёрный фон #000000 в тёмной теме для OLED-экранов';

  @override
  String get fontFamilyTitle => 'Шрифт';

  @override
  String get fontSystem => 'Системный';

  @override
  String get languageTitle => 'Язык интерфейса';

  @override
  String get languageSystem => 'Системный';

  @override
  String get languageRussian => 'Русский';

  @override
  String get languageEnglish => 'English';

  @override
  String get diagnosticLogTitle => 'Журнал диагностики';

  @override
  String diagnosticLogSubtitle(int count) {
    return 'Записей в буфере: $count';
  }

  @override
  String get logsEmpty => 'Журнал диагностики пуст';

  @override
  String get actionClear => 'Очистить';

  @override
  String get actionSave => 'Сохранить';

  @override
  String get actionCancel => 'Отмена';

  @override
  String get actionClose => 'Закрыть';

  @override
  String get notifDialogTitle => 'Разрешите уведомления';

  @override
  String get notifDialogBody =>
      'Уведомления нужны для стабильной работы vyspot в фоне и быстрого управления раздачей.';

  @override
  String get notifDialogBulletAdb =>
      'Ввод 6-значного PIN-кода сопряжения Wireless ADB прямо в шторке уведомлений';

  @override
  String get notifDialogBulletService =>
      'Постоянный статус активной раздачи и кнопка быстрой остановки';

  @override
  String get notifDialogReasonAdb =>
      'Для сопряжения Wireless ADB нужно разрешение на уведомления — иначе не придёт окно ввода 6-значного кода в шторке.';

  @override
  String get notifDialogReasonSession =>
      'Для отображения статуса активной раздачи и защиты фонового сервиса разрешите уведомления.';

  @override
  String get notifDialogDismissedHint =>
      'Уведомления всё ещё отключены — без них не придёт окно ввода кода и статус раздачи. Нажмите «Позже», чтобы отложить.';

  @override
  String get notifDialogDeniedHint =>
      'Разрешение не выдано. Нажмите «Запросить снова», чтобы включить уведомления.';

  @override
  String get notifDialogPermanentlyDeniedHint =>
      'Системный запрос уведомлений заблокирован. Откройте настройки приложения и включите уведомления для vyspot.';

  @override
  String get notifDialogAllow => 'Разрешить';

  @override
  String get notifDialogRetry => 'Запросить снова';

  @override
  String get notifDialogOpenSettings => 'Открыть настройки';

  @override
  String get notifDialogLater => 'Позже';

  @override
  String get noticeNotificationsDisabled =>
      'Уведомления отключены — без них не придёт ввод 6-значного PIN Wireless ADB и статус активной раздачи';

  @override
  String get actionAllowNotifications => 'Разрешить';

  @override
  String get doctorNotifications => 'Уведомления';

  @override
  String get actionConnectRoot => 'Подключить Root (su)';

  @override
  String get requestRootTileTitle => 'Запросить / подключить Root (su)';

  @override
  String get requestRootTileSubtitle =>
      'Запросить su через Magisk, KernelSU или APatch (работает даже при скрытом su)';

  @override
  String get rootRequestingLabel => 'Запрос прав Root (su)…';

  @override
  String get rootStatusGranted => 'Root-доступ активен (UID 0)';

  @override
  String get rootStatusAvailable =>
      'Найден бинарник su — нажмите для запроса прав';

  @override
  String get rootGrantedShort => 'Root-доступ (UID 0) получен';

  @override
  String rootGrantedToast(String detail) {
    return 'Root подключён: $detail';
  }

  @override
  String get rootDeniedShort => 'Root-доступ не получен';

  @override
  String rootDeniedToast(String detail) {
    return 'Root недоступен: $detail';
  }
}
