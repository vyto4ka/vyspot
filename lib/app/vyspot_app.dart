import 'dart:async';

import 'package:dynamic_color/dynamic_color.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:kequi/kequi.dart';

import '../l10n/app_localizations.dart';
import '../providers/vyspot_providers.dart';
import '../screens/clients_tab.dart';
import '../screens/dashboard_tab.dart';
import '../screens/settings_tab.dart';
import '../widgets/notification_permission_dialog.dart';
import 'vyspot_theme.dart';

class VyspotApp extends ConsumerStatefulWidget {
  const VyspotApp({super.key});

  @override
  ConsumerState<VyspotApp> createState() => _VyspotAppState();
}

class _VyspotAppState extends ConsumerState<VyspotApp> {
  late final AppLifecycleListener _lifecycleListener;

  @override
  void initState() {
    super.initState();
    _lifecycleListener = AppLifecycleListener(
      onShow: () => ref.read(uiForegroundProvider.notifier).setForeground(true),
      onResume: () =>
          ref.read(uiForegroundProvider.notifier).setForeground(true),
      onHide: () =>
          ref.read(uiForegroundProvider.notifier).setForeground(false),
      onPause: () =>
          ref.read(uiForegroundProvider.notifier).setForeground(false),
      onDetach: () =>
          ref.read(uiForegroundProvider.notifier).setForeground(false),
    );
  }

  @override
  void dispose() {
    _lifecycleListener.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final settings = ref.watch(
      appSnapshotProvider.select((snapshot) => snapshot.settings),
    );
    final systemSeed = ref.watch(systemThemeSeedProvider);

    return DynamicColorBuilder(
      builder: (ColorScheme? lightDynamic, ColorScheme? darkDynamic) {
        final lightScheme = VyspotTheme.resolveColorScheme(
          brightness: Brightness.light,
          presetId: settings.themePreset,
          amoledBlack: settings.amoledBlack,
          dynamicScheme: lightDynamic,
          systemSeed: systemSeed,
        );
        final darkScheme = VyspotTheme.resolveColorScheme(
          brightness: Brightness.dark,
          presetId: settings.themePreset,
          amoledBlack: settings.amoledBlack,
          dynamicScheme: darkDynamic,
          systemSeed: systemSeed,
        );

        final lightTheme = VyspotTheme.buildThemeData(
          scheme: lightScheme,
          fontFamily: settings.fontFamily,
        );
        final darkTheme = VyspotTheme.buildThemeData(
          scheme: darkScheme,
          fontFamily: settings.fontFamily,
        );

        return MaterialApp(
          title: 'vyspot',
          debugShowCheckedModeBanner: false,
          theme: lightTheme,
          darkTheme: darkTheme,
          themeMode: ThemeMode.system,
          locale: VyspotTheme.resolveLocale(settings.localeCode),
          localizationsDelegates: AppLocalizations.localizationsDelegates,
          supportedLocales: AppLocalizations.supportedLocales,
          actions: <Type, Action<Intent>>{
            ...WidgetsApp.defaultActions,
            if (TvFocus.enabled)
              DirectionalFocusIntent: TvDirectionalFocusAction(),
          },
          home: const VyspotShell(),
        );
      },
    );
  }
}

class VyspotShell extends ConsumerStatefulWidget {
  const VyspotShell({super.key});

  @override
  ConsumerState<VyspotShell> createState() => _VyspotShellState();
}

class _VyspotShellState extends ConsumerState<VyspotShell> {
  int? _lastSyncedSurfaceArgb;
  bool _promptedThisForeground = false;
  bool _promptScheduled = false;

  void _syncSurfaceIfNeeded(Color surface) {
    final argb = surface.toARGB32();
    if (_lastSyncedSurfaceArgb == argb) return;
    _lastSyncedSurfaceArgb = argb;
    final platform = ref.read(vyspotPlatformProvider);
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted) return;
      unawaited(platform.syncWindowSurface(argb));
    });
  }

  void _maybePromptNotifications({
    required bool hasNativeSnapshot,
    required bool notificationsGranted,
    required bool isForeground,
  }) {
    if (!isForeground) {
      _promptedThisForeground = false;
      return;
    }
    if (!hasNativeSnapshot || notificationsGranted) {
      return;
    }
    if (_promptedThisForeground || _promptScheduled) {
      return;
    }
    _promptScheduled = true;
    _promptedThisForeground = true;
    WidgetsBinding.instance.addPostFrameCallback((_) {
      _promptScheduled = false;
      if (!mounted) return;
      if (!ref.read(hasNativeSnapshotProvider)) return;
      if (!ref.read(uiForegroundProvider)) return;
      if (ref.read(appSnapshotProvider).doctor.notificationsGranted) return;
      unawaited(showNotificationPermissionDialog(context: context, ref: ref));
    });
  }

  @override
  Widget build(BuildContext context) {
    final l10n = AppLocalizations.of(context);
    final selectedTab = ref.watch(selectedTabProvider);
    final isForeground = ref.watch(uiForegroundProvider);
    final hasNativeSnapshot = ref.watch(hasNativeSnapshotProvider);
    final notificationsGranted = ref.watch(
      appSnapshotProvider.select((s) => s.doctor.notificationsGranted),
    );
    final sessionActive = ref.watch(
      appSnapshotProvider.select((s) => s.session.isActive),
    );
    final hasClients = ref.watch(
      appSnapshotProvider.select((s) => s.clients.isNotEmpty),
    );
    final scheme = Theme.of(context).colorScheme;

    ref.listen<bool>(uiForegroundProvider, (previous, next) {
      if (!next) {
        _promptedThisForeground = false;
      } else if (previous == false) {
        _maybePromptNotifications(
          hasNativeSnapshot: ref.read(hasNativeSnapshotProvider),
          notificationsGranted: ref
              .read(appSnapshotProvider)
              .doctor
              .notificationsGranted,
          isForeground: true,
        );
      }
    });

    _syncSurfaceIfNeeded(scheme.surface);
    _maybePromptNotifications(
      hasNativeSnapshot: hasNativeSnapshot,
      notificationsGranted: notificationsGranted,
      isForeground: isForeground,
    );

    final width = MediaQuery.sizeOf(context).width;
    final useRail = TvFocus.enabled || width >= WindowBreakpoints.expanded;
    LiquidToast.enabled = !useRail;

    final destinations = <KequiNavDestination>[
      KequiNavDestination(
        icon: Icons.wifi_tethering_rounded,
        label: l10n.navDashboard,
        badge: sessionActive,
      ),
      KequiNavDestination(
        icon: Icons.devices_rounded,
        label: l10n.navClients,
        badge: hasClients,
      ),
      KequiNavDestination(icon: Icons.tune_rounded, label: l10n.navSettings),
    ];

    final bottomClearance = useRail
        ? ExpressiveSpacing.extraLarge
        : FloatingBar.height +
              FloatingBar.bottomMargin +
              MediaQuery.paddingOf(context).bottom +
              ExpressiveSpacing.extraLarge;

    final tabStack = Stack(
      fit: StackFit.expand,
      children: <Widget>[
        KequiLazyLoader(
          active: selectedTab == 0,
          keepAlive: true,
          builder: (_) => DashboardTab(bottomClearance: bottomClearance),
        ),
        KequiLazyLoader(
          active: selectedTab == 1,
          keepAlive: true,
          builder: (_) => ClientsTab(bottomClearance: bottomClearance),
        ),
        KequiLazyLoader(
          active: selectedTab == 2,
          keepAlive: true,
          builder: (_) => SettingsTab(bottomClearance: bottomClearance),
        ),
      ],
    );

    void onSelectTab(int index) {
      FloatingBar.hidden.value = false;
      ref.read(selectedTabProvider.notifier).select(index);
    }

    final shell = useRail
        ? Scaffold(
            backgroundColor: scheme.surface,
            body: Row(
              children: <Widget>[
                LiquidToastSource(
                  child: KequiNavRail(
                    index: selectedTab,
                    destinations: destinations,
                    onTap: onSelectTab,
                  ),
                ),
                VerticalDivider(
                  width: 1,
                  thickness: 1,
                  color: scheme.outlineVariant.withValues(alpha: 0.4),
                ),
                Expanded(child: tabStack),
              ],
            ),
          )
        : Scaffold(
            backgroundColor: scheme.surface,
            extendBody: true,
            body: FloatingBarHideOnScroll(child: tabStack),
            bottomNavigationBar: KequiLiquidBottomNav(
              index: selectedTab,
              destinations: destinations,
              style: LiquidBarStyle.mainland,
              jumpTabIndex: null,
              noActionTabIndex: selectedTab,
              onTap: onSelectTab,
            ),
          );

    return TickerMode(
      enabled: isForeground,
      child: FloatingBarScope(
        style: useRail ? null : LiquidBarStyle.mainland,
        child: LiquidToastHost(child: shell),
      ),
    );
  }
}
