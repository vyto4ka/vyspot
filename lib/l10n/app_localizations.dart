import 'dart:async';

import 'package:flutter/foundation.dart';
import 'package:flutter/widgets.dart';
import 'package:flutter_localizations/flutter_localizations.dart';
import 'package:intl/intl.dart' as intl;

import 'app_localizations_en.dart';
import 'app_localizations_ru.dart';

// ignore_for_file: type=lint

/// Callers can lookup localized strings with an instance of AppLocalizations
/// returned by `AppLocalizations.of(context)`.
///
/// Applications need to include `AppLocalizations.delegate()` in their app's
/// `localizationDelegates` list, and the locales they support in the app's
/// `supportedLocales` list. For example:
///
/// ```dart
/// import 'l10n/app_localizations.dart';
///
/// return MaterialApp(
///   localizationsDelegates: AppLocalizations.localizationsDelegates,
///   supportedLocales: AppLocalizations.supportedLocales,
///   home: MyApplicationHome(),
/// );
/// ```
///
/// ## Update pubspec.yaml
///
/// Please make sure to update your pubspec.yaml to include the following
/// packages:
///
/// ```yaml
/// dependencies:
///   # Internationalization support.
///   flutter_localizations:
///     sdk: flutter
///   intl: any # Use the pinned version from flutter_localizations
///
///   # Rest of dependencies
/// ```
///
/// ## iOS Applications
///
/// iOS applications define key application metadata, including supported
/// locales, in an Info.plist file that is built into the application bundle.
/// To configure the locales supported by your app, you’ll need to edit this
/// file.
///
/// First, open your project’s ios/Runner.xcworkspace Xcode workspace file.
/// Then, in the Project Navigator, open the Info.plist file under the Runner
/// project’s Runner folder.
///
/// Next, select the Information Property List item, select Add Item from the
/// Editor menu, then select Localizations from the pop-up menu.
///
/// Select and expand the newly-created Localizations item then, for each
/// locale your application supports, add a new item and select the locale
/// you wish to add from the pop-up menu in the Value field. This list should
/// be consistent with the languages listed in the AppLocalizations.supportedLocales
/// property.
abstract class AppLocalizations {
  AppLocalizations(String locale)
    : localeName = intl.Intl.canonicalizedLocale(locale.toString());

  final String localeName;

  static AppLocalizations of(BuildContext context) {
    return Localizations.of<AppLocalizations>(context, AppLocalizations)!;
  }

  static const LocalizationsDelegate<AppLocalizations> delegate =
      _AppLocalizationsDelegate();

  /// A list of this localizations delegate along with the default localizations
  /// delegates.
  ///
  /// Returns a list of localizations delegates containing this delegate along with
  /// GlobalMaterialLocalizations.delegate, GlobalCupertinoLocalizations.delegate,
  /// and GlobalWidgetsLocalizations.delegate.
  ///
  /// Additional delegates can be added by appending to this list in
  /// MaterialApp. This list does not have to be used at all if a custom list
  /// of delegates is preferred or required.
  static const List<LocalizationsDelegate<dynamic>> localizationsDelegates =
      <LocalizationsDelegate<dynamic>>[
        delegate,
        GlobalMaterialLocalizations.delegate,
        GlobalCupertinoLocalizations.delegate,
        GlobalWidgetsLocalizations.delegate,
      ];

  /// A list of this localizations delegate's supported locales.
  static const List<Locale> supportedLocales = <Locale>[
    Locale('en'),
    Locale('ru'),
  ];

  /// No description provided for @appTitle.
  ///
  /// In ru, this message translates to:
  /// **'vyspot'**
  String get appTitle;

  /// No description provided for @navDashboard.
  ///
  /// In ru, this message translates to:
  /// **'Раздача'**
  String get navDashboard;

  /// No description provided for @navClients.
  ///
  /// In ru, this message translates to:
  /// **'Клиенты'**
  String get navClients;

  /// No description provided for @navSettings.
  ///
  /// In ru, this message translates to:
  /// **'Настройки'**
  String get navSettings;

  /// No description provided for @noticeSplitExcluded.
  ///
  /// In ru, this message translates to:
  /// **'vyspot исключён из сплит-туннеля keqdroid (правило outside-vpn). Добавьте vyspot в список проксируемых приложений или переключите апстрим в SOCKS5'**
  String get noticeSplitExcluded;

  /// No description provided for @actionOpenKeqdroid.
  ///
  /// In ru, this message translates to:
  /// **'Открыть keqdroid'**
  String get actionOpenKeqdroid;

  /// No description provided for @privilegeSetupTitle.
  ///
  /// In ru, this message translates to:
  /// **'Требуется доступ UID 2000'**
  String get privilegeSetupTitle;

  /// No description provided for @privilegeSetupBody.
  ///
  /// In ru, this message translates to:
  /// **'Для прозрачной маршрутизации без root подключите Shizuku или выполните однократное сопряжение Wireless ADB'**
  String get privilegeSetupBody;

  /// No description provided for @privilegeSetupPairing.
  ///
  /// In ru, this message translates to:
  /// **'Ожидание 6-значного кода сопряжения в уведомлении'**
  String get privilegeSetupPairing;

  /// No description provided for @actionConnectShizuku.
  ///
  /// In ru, this message translates to:
  /// **'Подключить Shizuku'**
  String get actionConnectShizuku;

  /// No description provided for @actionPairWirelessAdb.
  ///
  /// In ru, this message translates to:
  /// **'Спарить Wireless ADB (6-значный PIN в шторке)'**
  String get actionPairWirelessAdb;

  /// No description provided for @actionOpenWirelessDebugging.
  ///
  /// In ru, this message translates to:
  /// **'Открыть отладку по Wi-Fi'**
  String get actionOpenWirelessDebugging;

  /// No description provided for @actionSwitchFallback.
  ///
  /// In ru, this message translates to:
  /// **'Local Proxy Fallback'**
  String get actionSwitchFallback;

  /// No description provided for @phaseIdle.
  ///
  /// In ru, this message translates to:
  /// **'Остановлено'**
  String get phaseIdle;

  /// No description provided for @phaseStarting.
  ///
  /// In ru, this message translates to:
  /// **'Запуск сетевого моста'**
  String get phaseStarting;

  /// No description provided for @phaseRunning.
  ///
  /// In ru, this message translates to:
  /// **'Раздача активна'**
  String get phaseRunning;

  /// No description provided for @phaseReconnecting.
  ///
  /// In ru, this message translates to:
  /// **'Переподключение апстрима'**
  String get phaseReconnecting;

  /// No description provided for @phaseStopping.
  ///
  /// In ru, this message translates to:
  /// **'Остановка'**
  String get phaseStopping;

  /// No description provided for @phaseError.
  ///
  /// In ru, this message translates to:
  /// **'Ошибка сессии'**
  String get phaseError;

  /// No description provided for @actionStart.
  ///
  /// In ru, this message translates to:
  /// **'Запустить раздачу'**
  String get actionStart;

  /// No description provided for @actionStop.
  ///
  /// In ru, this message translates to:
  /// **'Остановить раздачу'**
  String get actionStop;

  /// No description provided for @statusReadyTtl.
  ///
  /// In ru, this message translates to:
  /// **'Готов к запуску · TTL 64'**
  String get statusReadyTtl;

  /// No description provided for @statusActiveInterface.
  ///
  /// In ru, this message translates to:
  /// **'{iface} · TTL 64'**
  String statusActiveInterface(String iface);

  /// No description provided for @statusLocalProxyActive.
  ///
  /// In ru, this message translates to:
  /// **'Локальный прокси · {endpoint}'**
  String statusLocalProxyActive(String endpoint);

  /// No description provided for @metricDownload.
  ///
  /// In ru, this message translates to:
  /// **'Приём'**
  String get metricDownload;

  /// No description provided for @metricUpload.
  ///
  /// In ru, this message translates to:
  /// **'Отдача'**
  String get metricUpload;

  /// No description provided for @metricClients.
  ///
  /// In ru, this message translates to:
  /// **'Клиенты'**
  String get metricClients;

  /// No description provided for @metricUptime.
  ///
  /// In ru, this message translates to:
  /// **'Время'**
  String get metricUptime;

  /// No description provided for @sectionChannels.
  ///
  /// In ru, this message translates to:
  /// **'Каналы раздачи'**
  String get sectionChannels;

  /// No description provided for @channelWifi.
  ///
  /// In ru, this message translates to:
  /// **'Wi-Fi'**
  String get channelWifi;

  /// No description provided for @channelUsb.
  ///
  /// In ru, this message translates to:
  /// **'USB'**
  String get channelUsb;

  /// No description provided for @channelEthernet.
  ///
  /// In ru, this message translates to:
  /// **'Ethernet'**
  String get channelEthernet;

  /// No description provided for @sectionUpstream.
  ///
  /// In ru, this message translates to:
  /// **'Апстрим'**
  String get sectionUpstream;

  /// No description provided for @upstreamKeqdroidTun.
  ///
  /// In ru, this message translates to:
  /// **'keqdroid · TUN · MTU {mtu} · {dns}'**
  String upstreamKeqdroidTun(int mtu, String dns);

  /// No description provided for @upstreamSystemVpn.
  ///
  /// In ru, this message translates to:
  /// **'Системный VPN · MTU {mtu} · {dns}'**
  String upstreamSystemVpn(int mtu, String dns);

  /// No description provided for @upstreamNoVpn.
  ///
  /// In ru, this message translates to:
  /// **'Системный VPN не активен'**
  String get upstreamNoVpn;

  /// No description provided for @upstreamKeqdroidSocks.
  ///
  /// In ru, this message translates to:
  /// **'keqdroid · SOCKS5 {endpoint}'**
  String upstreamKeqdroidSocks(String endpoint);

  /// No description provided for @upstreamSocksOffline.
  ///
  /// In ru, this message translates to:
  /// **'SOCKS5 {endpoint} · ожидание'**
  String upstreamSocksOffline(String endpoint);

  /// No description provided for @upstreamFallbackSummary.
  ///
  /// In ru, this message translates to:
  /// **'Local Proxy Fallback · порт {port}'**
  String upstreamFallbackSummary(int port);

  /// No description provided for @stackDual.
  ///
  /// In ru, this message translates to:
  /// **'IPv4 + IPv6 Dual-Stack'**
  String get stackDual;

  /// No description provided for @stackIpv4Only.
  ///
  /// In ru, this message translates to:
  /// **'Только IPv4'**
  String get stackIpv4Only;

  /// No description provided for @privNone.
  ///
  /// In ru, this message translates to:
  /// **'UID 2000 не активен'**
  String get privNone;

  /// No description provided for @privHelper.
  ///
  /// In ru, this message translates to:
  /// **'UID 2000 · Helper'**
  String get privHelper;

  /// No description provided for @privShizuku.
  ///
  /// In ru, this message translates to:
  /// **'UID 2000 · Shizuku'**
  String get privShizuku;

  /// No description provided for @privAdb.
  ///
  /// In ru, this message translates to:
  /// **'UID 2000 · Wireless ADB'**
  String get privAdb;

  /// No description provided for @privRoot.
  ///
  /// In ru, this message translates to:
  /// **'UID 0 · Native Root'**
  String get privRoot;

  /// No description provided for @bridgeSummaryTitle.
  ///
  /// In ru, this message translates to:
  /// **'Параметры сетевого моста'**
  String get bridgeSummaryTitle;

  /// No description provided for @bridgeInterface.
  ///
  /// In ru, this message translates to:
  /// **'Интерфейс'**
  String get bridgeInterface;

  /// No description provided for @bridgeInterfaceNone.
  ///
  /// In ru, this message translates to:
  /// **'Не активен'**
  String get bridgeInterfaceNone;

  /// No description provided for @bridgeMtu.
  ///
  /// In ru, this message translates to:
  /// **'MTU'**
  String get bridgeMtu;

  /// No description provided for @bridgeIpFamily.
  ///
  /// In ru, this message translates to:
  /// **'Семейство IP'**
  String get bridgeIpFamily;

  /// No description provided for @bridgeDns.
  ///
  /// In ru, this message translates to:
  /// **'DNS'**
  String get bridgeDns;

  /// No description provided for @bridgeTtl.
  ///
  /// In ru, this message translates to:
  /// **'Нормализация TTL'**
  String get bridgeTtl;

  /// No description provided for @bridgeTtlValue.
  ///
  /// In ru, this message translates to:
  /// **'64'**
  String get bridgeTtlValue;

  /// No description provided for @bridgeActiveFlows.
  ///
  /// In ru, this message translates to:
  /// **'Активные потоки'**
  String get bridgeActiveFlows;

  /// No description provided for @bridgeFlowsValue.
  ///
  /// In ru, this message translates to:
  /// **'TCP {tcp} · UDP {udp}'**
  String bridgeFlowsValue(int tcp, int udp);

  /// No description provided for @bridgeTrafficTotal.
  ///
  /// In ru, this message translates to:
  /// **'Трафик за сессию'**
  String get bridgeTrafficTotal;

  /// No description provided for @fallbackCardTitle.
  ///
  /// In ru, this message translates to:
  /// **'Локальный прокси-сервер'**
  String get fallbackCardTitle;

  /// No description provided for @fallbackEndpointLabel.
  ///
  /// In ru, this message translates to:
  /// **'Адрес прокси (SOCKS5 / HTTP)'**
  String get fallbackEndpointLabel;

  /// No description provided for @fallbackPacLabel.
  ///
  /// In ru, this message translates to:
  /// **'Автонастройка PAC URL'**
  String get fallbackPacLabel;

  /// No description provided for @actionCopy.
  ///
  /// In ru, this message translates to:
  /// **'Копировать'**
  String get actionCopy;

  /// No description provided for @copiedToClipboard.
  ///
  /// In ru, this message translates to:
  /// **'Скопировано в буфер обмена'**
  String get copiedToClipboard;

  /// No description provided for @clientsSectionTitle.
  ///
  /// In ru, this message translates to:
  /// **'Подключённые клиенты (ARP / NDP)'**
  String get clientsSectionTitle;

  /// No description provided for @actionRefresh.
  ///
  /// In ru, this message translates to:
  /// **'Обновить'**
  String get actionRefresh;

  /// No description provided for @clientsEmptyTitle.
  ///
  /// In ru, this message translates to:
  /// **'Нет подключённых устройств'**
  String get clientsEmptyTitle;

  /// No description provided for @clientsEmptyBody.
  ///
  /// In ru, this message translates to:
  /// **'Подключите клиент к точке доступа Wi-Fi, по USB-кабелю или Ethernet'**
  String get clientsEmptyBody;

  /// No description provided for @settingsUpstreamSection.
  ///
  /// In ru, this message translates to:
  /// **'Апстрим и защита'**
  String get settingsUpstreamSection;

  /// No description provided for @upstreamModeTitle.
  ///
  /// In ru, this message translates to:
  /// **'Режим апстрима'**
  String get upstreamModeTitle;

  /// No description provided for @upstreamModeVpn.
  ///
  /// In ru, this message translates to:
  /// **'Системный VPN / keqdroid TUN'**
  String get upstreamModeVpn;

  /// No description provided for @upstreamModeSocks5.
  ///
  /// In ru, this message translates to:
  /// **'SOCKS5 прокси keqdroid'**
  String get upstreamModeSocks5;

  /// No description provided for @upstreamModeFallback.
  ///
  /// In ru, this message translates to:
  /// **'Локальный прокси без ADB'**
  String get upstreamModeFallback;

  /// No description provided for @socks5ConfigTitle.
  ///
  /// In ru, this message translates to:
  /// **'Параметры SOCKS5 прокси'**
  String get socks5ConfigTitle;

  /// No description provided for @socks5HostLabel.
  ///
  /// In ru, this message translates to:
  /// **'Хост SOCKS5'**
  String get socks5HostLabel;

  /// No description provided for @socks5PortLabel.
  ///
  /// In ru, this message translates to:
  /// **'Порт SOCKS5'**
  String get socks5PortLabel;

  /// No description provided for @socks5UserLabel.
  ///
  /// In ru, this message translates to:
  /// **'Имя пользователя'**
  String get socks5UserLabel;

  /// No description provided for @socks5PassLabel.
  ///
  /// In ru, this message translates to:
  /// **'Пароль'**
  String get socks5PassLabel;

  /// No description provided for @socks5AuthNone.
  ///
  /// In ru, this message translates to:
  /// **'Без авторизации'**
  String get socks5AuthNone;

  /// No description provided for @socks5AuthConfigured.
  ///
  /// In ru, this message translates to:
  /// **'Логин: {user}'**
  String socks5AuthConfigured(String user);

  /// No description provided for @killSwitchTitle.
  ///
  /// In ru, this message translates to:
  /// **'Kill Switch'**
  String get killSwitchTitle;

  /// No description provided for @killSwitchSubtitle.
  ///
  /// In ru, this message translates to:
  /// **'Мгновенно закрывать шлюз EgressGate при потере VPN'**
  String get killSwitchSubtitle;

  /// No description provided for @graceWindowTitle.
  ///
  /// In ru, this message translates to:
  /// **'Окно переподключения'**
  String get graceWindowTitle;

  /// No description provided for @graceWindowMsValue.
  ///
  /// In ru, this message translates to:
  /// **'{ms} мс'**
  String graceWindowMsValue(int ms);

  /// No description provided for @mtuModeTitle.
  ///
  /// In ru, this message translates to:
  /// **'Режим MTU'**
  String get mtuModeTitle;

  /// No description provided for @mtuModeAuto.
  ///
  /// In ru, this message translates to:
  /// **'Авто из VPN'**
  String get mtuModeAuto;

  /// No description provided for @mtuModeManual.
  ///
  /// In ru, this message translates to:
  /// **'Ручной'**
  String get mtuModeManual;

  /// No description provided for @customMtuTitle.
  ///
  /// In ru, this message translates to:
  /// **'Значение MTU ({mtu})'**
  String customMtuTitle(int mtu);

  /// No description provided for @allowIpv6Title.
  ///
  /// In ru, this message translates to:
  /// **'Разрешить IPv6 при наличии в VPN'**
  String get allowIpv6Title;

  /// No description provided for @allowIpv6Subtitle.
  ///
  /// In ru, this message translates to:
  /// **'Включать Dual-Stack на testtun только при наличии маршрута ::/0'**
  String get allowIpv6Subtitle;

  /// No description provided for @fallbackPortTitle.
  ///
  /// In ru, this message translates to:
  /// **'Порт Local Proxy Fallback'**
  String get fallbackPortTitle;

  /// No description provided for @settingsDnsNatSection.
  ///
  /// In ru, this message translates to:
  /// **'DNS и UDP NAT'**
  String get settingsDnsNatSection;

  /// No description provided for @customDnsTitle.
  ///
  /// In ru, this message translates to:
  /// **'Кастомный DNS'**
  String get customDnsTitle;

  /// No description provided for @customDnsAutoSubtitle.
  ///
  /// In ru, this message translates to:
  /// **'Авто из VPN ({dns})'**
  String customDnsAutoSubtitle(String dns);

  /// No description provided for @customDnsHint.
  ///
  /// In ru, this message translates to:
  /// **'Пусто — авто 172.19.0.2 из VPN'**
  String get customDnsHint;

  /// No description provided for @blockDotTitle.
  ///
  /// In ru, this message translates to:
  /// **'Блокировать клиентский DoT (:853)'**
  String get blockDotTitle;

  /// No description provided for @blockDotSubtitle.
  ///
  /// In ru, this message translates to:
  /// **'Сохраняет маршрутизацию FakeIP и доменных правил keqdroid'**
  String get blockDotSubtitle;

  /// No description provided for @udpNatModeTitle.
  ///
  /// In ru, this message translates to:
  /// **'Режим UDP NAT'**
  String get udpNatModeTitle;

  /// No description provided for @udpNatEim.
  ///
  /// In ru, this message translates to:
  /// **'Endpoint-Independent (игры и звонки)'**
  String get udpNatEim;

  /// No description provided for @udpNatPerDst.
  ///
  /// In ru, this message translates to:
  /// **'Per-Destination (строгие IP-правила)'**
  String get udpNatPerDst;

  /// No description provided for @settingsPrivilegeSection.
  ///
  /// In ru, this message translates to:
  /// **'Привилегии и встроенный ADB'**
  String get settingsPrivilegeSection;

  /// No description provided for @privilegeModeTitle.
  ///
  /// In ru, this message translates to:
  /// **'Источник привилегий'**
  String get privilegeModeTitle;

  /// No description provided for @privilegeModeAuto.
  ///
  /// In ru, this message translates to:
  /// **'Auto'**
  String get privilegeModeAuto;

  /// No description provided for @privilegeModeShizuku.
  ///
  /// In ru, this message translates to:
  /// **'Shizuku'**
  String get privilegeModeShizuku;

  /// No description provided for @privilegeModeAdb.
  ///
  /// In ru, this message translates to:
  /// **'ADB'**
  String get privilegeModeAdb;

  /// No description provided for @privilegeModeRoot.
  ///
  /// In ru, this message translates to:
  /// **'Root'**
  String get privilegeModeRoot;

  /// No description provided for @pairAdbTileTitle.
  ///
  /// In ru, this message translates to:
  /// **'Спарить Wireless ADB (ввод PIN в уведомлении)'**
  String get pairAdbTileTitle;

  /// No description provided for @pairAdbTileSubtitle.
  ///
  /// In ru, this message translates to:
  /// **'Поиск порта по NSD и ввод 6-значного кода через шторку'**
  String get pairAdbTileSubtitle;

  /// No description provided for @wirelessDebugTileTitle.
  ///
  /// In ru, this message translates to:
  /// **'Настройки отладки по Wi-Fi'**
  String get wirelessDebugTileTitle;

  /// No description provided for @wirelessDebugTileSubtitle.
  ///
  /// In ru, this message translates to:
  /// **'Открыть системное меню для получения кода сопряжения'**
  String get wirelessDebugTileSubtitle;

  /// No description provided for @probeTileTitle.
  ///
  /// In ru, this message translates to:
  /// **'Проверить совместимость (ProbeRunner)'**
  String get probeTileTitle;

  /// No description provided for @probeNotRunSubtitle.
  ///
  /// In ru, this message translates to:
  /// **'Проверить доступность TestNetworkManager и setPreferTestNetworks'**
  String get probeNotRunSubtitle;

  /// No description provided for @probeSupportedSubtitle.
  ///
  /// In ru, this message translates to:
  /// **'Совместимо · {detail}'**
  String probeSupportedSubtitle(String detail);

  /// No description provided for @probeUnsupportedSubtitle.
  ///
  /// In ru, this message translates to:
  /// **'Не подтверждено · {detail}'**
  String probeUnsupportedSubtitle(String detail);

  /// No description provided for @adbTcpPortTitle.
  ///
  /// In ru, this message translates to:
  /// **'Порт ADB TCP'**
  String get adbTcpPortTitle;

  /// No description provided for @coldStartTitle.
  ///
  /// In ru, this message translates to:
  /// **'Холодный старт без Wi-Fi (Android 11–16)'**
  String get coldStartTitle;

  /// No description provided for @coldStartSubtitle.
  ///
  /// In ru, this message translates to:
  /// **'Временный LocalOnlyHotspot для запуска хелпера после ребута'**
  String get coldStartSubtitle;

  /// No description provided for @stealthDevTitle.
  ///
  /// In ru, this message translates to:
  /// **'Stealth-скрытие меню разработчика для банков'**
  String get stealthDevTitle;

  /// No description provided for @stealthDevSubtitle.
  ///
  /// In ru, this message translates to:
  /// **'Сбрасывать флаги отладки сразу после старта хелпера'**
  String get stealthDevSubtitle;

  /// No description provided for @settingsDoctorSection.
  ///
  /// In ru, this message translates to:
  /// **'Service Doctor'**
  String get settingsDoctorSection;

  /// No description provided for @doctorVyspotBattery.
  ///
  /// In ru, this message translates to:
  /// **'Батарея vyspot без ограничений'**
  String get doctorVyspotBattery;

  /// No description provided for @doctorKeqdroidBattery.
  ///
  /// In ru, this message translates to:
  /// **'Батарея keqdroid'**
  String get doctorKeqdroidBattery;

  /// No description provided for @doctorPhantomKiller.
  ///
  /// In ru, this message translates to:
  /// **'Phantom Process Killer'**
  String get doctorPhantomKiller;

  /// No description provided for @doctorOemAutostart.
  ///
  /// In ru, this message translates to:
  /// **'OEM автозапуск'**
  String get doctorOemAutostart;

  /// No description provided for @doctorOk.
  ///
  /// In ru, this message translates to:
  /// **'В норме'**
  String get doctorOk;

  /// No description provided for @doctorNeedsAttention.
  ///
  /// In ru, this message translates to:
  /// **'Требуется настройка'**
  String get doctorNeedsAttention;

  /// No description provided for @doctorKeqdroidMissing.
  ///
  /// In ru, this message translates to:
  /// **'keqdroid не установлен'**
  String get doctorKeqdroidMissing;

  /// No description provided for @actionFix.
  ///
  /// In ru, this message translates to:
  /// **'Исправить'**
  String get actionFix;

  /// No description provided for @settingsAppearanceSection.
  ///
  /// In ru, this message translates to:
  /// **'Оформление и диагностика'**
  String get settingsAppearanceSection;

  /// No description provided for @themePresetTitle.
  ///
  /// In ru, this message translates to:
  /// **'Цветовой пресет'**
  String get themePresetTitle;

  /// No description provided for @themeDynamic.
  ///
  /// In ru, this message translates to:
  /// **'Системный Material You'**
  String get themeDynamic;

  /// No description provided for @themeOcean.
  ///
  /// In ru, this message translates to:
  /// **'Океан'**
  String get themeOcean;

  /// No description provided for @themeEmerald.
  ///
  /// In ru, this message translates to:
  /// **'Изумруд'**
  String get themeEmerald;

  /// No description provided for @themeAmber.
  ///
  /// In ru, this message translates to:
  /// **'Янтарь'**
  String get themeAmber;

  /// No description provided for @themeGraphite.
  ///
  /// In ru, this message translates to:
  /// **'Графит'**
  String get themeGraphite;

  /// No description provided for @amoledBlackTitle.
  ///
  /// In ru, this message translates to:
  /// **'AMOLED Pure Black'**
  String get amoledBlackTitle;

  /// No description provided for @amoledBlackSubtitle.
  ///
  /// In ru, this message translates to:
  /// **'Чистый чёрный фон #000000 в тёмной теме для OLED-экранов'**
  String get amoledBlackSubtitle;

  /// No description provided for @fontFamilyTitle.
  ///
  /// In ru, this message translates to:
  /// **'Шрифт'**
  String get fontFamilyTitle;

  /// No description provided for @fontSystem.
  ///
  /// In ru, this message translates to:
  /// **'Системный'**
  String get fontSystem;

  /// No description provided for @languageTitle.
  ///
  /// In ru, this message translates to:
  /// **'Язык интерфейса'**
  String get languageTitle;

  /// No description provided for @languageSystem.
  ///
  /// In ru, this message translates to:
  /// **'Системный'**
  String get languageSystem;

  /// No description provided for @languageRussian.
  ///
  /// In ru, this message translates to:
  /// **'Русский'**
  String get languageRussian;

  /// No description provided for @languageEnglish.
  ///
  /// In ru, this message translates to:
  /// **'English'**
  String get languageEnglish;

  /// No description provided for @diagnosticLogTitle.
  ///
  /// In ru, this message translates to:
  /// **'Журнал диагностики'**
  String get diagnosticLogTitle;

  /// No description provided for @diagnosticLogSubtitle.
  ///
  /// In ru, this message translates to:
  /// **'Записей в буфере: {count}'**
  String diagnosticLogSubtitle(int count);

  /// No description provided for @logsEmpty.
  ///
  /// In ru, this message translates to:
  /// **'Журнал диагностики пуст'**
  String get logsEmpty;

  /// No description provided for @actionClear.
  ///
  /// In ru, this message translates to:
  /// **'Очистить'**
  String get actionClear;

  /// No description provided for @actionSave.
  ///
  /// In ru, this message translates to:
  /// **'Сохранить'**
  String get actionSave;

  /// No description provided for @actionCancel.
  ///
  /// In ru, this message translates to:
  /// **'Отмена'**
  String get actionCancel;

  /// No description provided for @actionClose.
  ///
  /// In ru, this message translates to:
  /// **'Закрыть'**
  String get actionClose;

  /// No description provided for @notifDialogTitle.
  ///
  /// In ru, this message translates to:
  /// **'Разрешите уведомления'**
  String get notifDialogTitle;

  /// No description provided for @notifDialogBody.
  ///
  /// In ru, this message translates to:
  /// **'Уведомления нужны для стабильной работы vyspot в фоне и быстрого управления раздачей.'**
  String get notifDialogBody;

  /// No description provided for @notifDialogBulletAdb.
  ///
  /// In ru, this message translates to:
  /// **'Ввод 6-значного PIN-кода сопряжения Wireless ADB прямо в шторке уведомлений'**
  String get notifDialogBulletAdb;

  /// No description provided for @notifDialogBulletService.
  ///
  /// In ru, this message translates to:
  /// **'Постоянный статус активной раздачи и кнопка быстрой остановки'**
  String get notifDialogBulletService;

  /// No description provided for @notifDialogReasonAdb.
  ///
  /// In ru, this message translates to:
  /// **'Для сопряжения Wireless ADB нужно разрешение на уведомления — иначе не придёт окно ввода 6-значного кода в шторке.'**
  String get notifDialogReasonAdb;

  /// No description provided for @notifDialogReasonSession.
  ///
  /// In ru, this message translates to:
  /// **'Для отображения статуса активной раздачи и защиты фонового сервиса разрешите уведомления.'**
  String get notifDialogReasonSession;

  /// No description provided for @notifDialogDismissedHint.
  ///
  /// In ru, this message translates to:
  /// **'Уведомления всё ещё отключены — без них не придёт окно ввода кода и статус раздачи. Нажмите «Позже», чтобы отложить.'**
  String get notifDialogDismissedHint;

  /// No description provided for @notifDialogDeniedHint.
  ///
  /// In ru, this message translates to:
  /// **'Разрешение не выдано. Нажмите «Запросить снова», чтобы включить уведомления.'**
  String get notifDialogDeniedHint;

  /// No description provided for @notifDialogPermanentlyDeniedHint.
  ///
  /// In ru, this message translates to:
  /// **'Системный запрос уведомлений заблокирован. Откройте настройки приложения и включите уведомления для vyspot.'**
  String get notifDialogPermanentlyDeniedHint;

  /// No description provided for @notifDialogAllow.
  ///
  /// In ru, this message translates to:
  /// **'Разрешить'**
  String get notifDialogAllow;

  /// No description provided for @notifDialogRetry.
  ///
  /// In ru, this message translates to:
  /// **'Запросить снова'**
  String get notifDialogRetry;

  /// No description provided for @notifDialogOpenSettings.
  ///
  /// In ru, this message translates to:
  /// **'Открыть настройки'**
  String get notifDialogOpenSettings;

  /// No description provided for @notifDialogLater.
  ///
  /// In ru, this message translates to:
  /// **'Позже'**
  String get notifDialogLater;

  /// No description provided for @noticeNotificationsDisabled.
  ///
  /// In ru, this message translates to:
  /// **'Уведомления отключены — без них не придёт ввод 6-значного PIN Wireless ADB и статус активной раздачи'**
  String get noticeNotificationsDisabled;

  /// No description provided for @actionAllowNotifications.
  ///
  /// In ru, this message translates to:
  /// **'Разрешить'**
  String get actionAllowNotifications;

  /// No description provided for @doctorNotifications.
  ///
  /// In ru, this message translates to:
  /// **'Уведомления'**
  String get doctorNotifications;

  /// No description provided for @actionConnectRoot.
  ///
  /// In ru, this message translates to:
  /// **'Подключить Root (su)'**
  String get actionConnectRoot;

  /// No description provided for @requestRootTileTitle.
  ///
  /// In ru, this message translates to:
  /// **'Запросить / подключить Root (su)'**
  String get requestRootTileTitle;

  /// No description provided for @requestRootTileSubtitle.
  ///
  /// In ru, this message translates to:
  /// **'Запросить su через Magisk, KernelSU или APatch (работает даже при скрытом su)'**
  String get requestRootTileSubtitle;

  /// No description provided for @rootRequestingLabel.
  ///
  /// In ru, this message translates to:
  /// **'Запрос прав Root (su)…'**
  String get rootRequestingLabel;

  /// No description provided for @rootStatusGranted.
  ///
  /// In ru, this message translates to:
  /// **'Root-доступ активен (UID 0)'**
  String get rootStatusGranted;

  /// No description provided for @rootStatusAvailable.
  ///
  /// In ru, this message translates to:
  /// **'Найден бинарник su — нажмите для запроса прав'**
  String get rootStatusAvailable;

  /// No description provided for @rootGrantedShort.
  ///
  /// In ru, this message translates to:
  /// **'Root-доступ (UID 0) получен'**
  String get rootGrantedShort;

  /// No description provided for @rootGrantedToast.
  ///
  /// In ru, this message translates to:
  /// **'Root подключён: {detail}'**
  String rootGrantedToast(String detail);

  /// No description provided for @rootDeniedShort.
  ///
  /// In ru, this message translates to:
  /// **'Root-доступ не получен'**
  String get rootDeniedShort;

  /// No description provided for @rootDeniedToast.
  ///
  /// In ru, this message translates to:
  /// **'Root недоступен: {detail}'**
  String rootDeniedToast(String detail);
}

class _AppLocalizationsDelegate
    extends LocalizationsDelegate<AppLocalizations> {
  const _AppLocalizationsDelegate();

  @override
  Future<AppLocalizations> load(Locale locale) {
    return SynchronousFuture<AppLocalizations>(lookupAppLocalizations(locale));
  }

  @override
  bool isSupported(Locale locale) =>
      <String>['en', 'ru'].contains(locale.languageCode);

  @override
  bool shouldReload(_AppLocalizationsDelegate old) => false;
}

AppLocalizations lookupAppLocalizations(Locale locale) {
  // Lookup logic when only language code is specified.
  switch (locale.languageCode) {
    case 'en':
      return AppLocalizationsEn();
    case 'ru':
      return AppLocalizationsRu();
  }

  throw FlutterError(
    'AppLocalizations.delegate failed to load unsupported locale "$locale". This is likely '
    'an issue with the localizations generation tool. Please file an issue '
    'on GitHub with a reproducible sample app and the gen-l10n configuration '
    'that was used.',
  );
}
