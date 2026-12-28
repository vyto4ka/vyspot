import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:kequi/kequi.dart';

import '../l10n/app_localizations.dart';
import '../providers/vyspot_providers.dart';

enum NotificationDialogOutcome { granted, deferred }

enum _NotificationDialogAction { granted, defer }

Future<NotificationDialogOutcome> showNotificationPermissionDialog({
  required BuildContext context,
  required WidgetRef ref,
  String? contextReason,
}) async {
  if (!context.mounted) {
    return NotificationDialogOutcome.deferred;
  }
  if (ref.read(appSnapshotProvider).doctor.notificationsGranted) {
    return NotificationDialogOutcome.granted;
  }
  if (ref.read(notificationDialogOpenProvider)) {
    return NotificationDialogOutcome.deferred;
  }

  final dialogOpenNotifier = ref.read(notificationDialogOpenProvider.notifier);
  dialogOpenNotifier.setOpen(true);

  var showDismissedHint = false;
  var deniedOnce = false;
  var permanentlyDenied = false;

  try {
    while (context.mounted) {
      if (ref.read(appSnapshotProvider).doctor.notificationsGranted) {
        return NotificationDialogOutcome.granted;
      }

      final action = await showDialog<_NotificationDialogAction>(
        context: context,
        barrierDismissible: true,
        builder: (_) => _NotificationPermissionDialog(
          contextReason: contextReason,
          showDismissedHint: showDismissedHint,
          initialDeniedOnce: deniedOnce,
          initialPermanentlyDenied: permanentlyDenied,
          onStateChanged: ({required bool denied, required bool permDenied}) {
            deniedOnce = denied;
            permanentlyDenied = permDenied;
          },
        ),
      );

      if (!context.mounted) {
        return NotificationDialogOutcome.deferred;
      }
      if (ref.read(appSnapshotProvider).doctor.notificationsGranted ||
          action == _NotificationDialogAction.granted) {
        return NotificationDialogOutcome.granted;
      }
      if (action == _NotificationDialogAction.defer) {
        return NotificationDialogOutcome.deferred;
      }

      // Accidental dismissal (tap on scrim barrier or system Back button):
      // re-open on the next microtask with a clear explanatory hint.
      showDismissedHint = true;
      await Future<void>.microtask(() {});
    }
    return NotificationDialogOutcome.deferred;
  } finally {
    try {
      dialogOpenNotifier.setOpen(false);
    } on Object {
      // Provider container may already be disposed during teardown.
    }
  }
}

Future<bool> ensureNotificationPermission({
  required BuildContext context,
  required WidgetRef ref,
  String? contextReason,
}) async {
  if (ref.read(appSnapshotProvider).doctor.notificationsGranted) {
    return true;
  }
  final outcome = await showNotificationPermissionDialog(
    context: context,
    ref: ref,
    contextReason: contextReason,
  );
  if (outcome == NotificationDialogOutcome.granted) {
    return true;
  }
  if (!context.mounted) {
    return false;
  }
  return ref.read(appSnapshotProvider).doctor.notificationsGranted;
}

class _NotificationPermissionDialog extends ConsumerStatefulWidget {
  const _NotificationPermissionDialog({
    required this.showDismissedHint,
    required this.initialDeniedOnce,
    required this.initialPermanentlyDenied,
    required this.onStateChanged,
    this.contextReason,
  });

  final String? contextReason;
  final bool showDismissedHint;
  final bool initialDeniedOnce;
  final bool initialPermanentlyDenied;
  final void Function({required bool denied, required bool permDenied})
  onStateChanged;

  @override
  ConsumerState<_NotificationPermissionDialog> createState() =>
      _NotificationPermissionDialogState();
}

class _NotificationPermissionDialogState
    extends ConsumerState<_NotificationPermissionDialog> {
  bool _requesting = false;
  bool _popped = false;
  late bool _deniedOnce = widget.initialDeniedOnce;
  late bool _permanentlyDenied = widget.initialPermanentlyDenied;

  void _popOnce(_NotificationDialogAction action) {
    if (_popped || !mounted) return;
    _popped = true;
    Navigator.of(context).pop(action);
  }

  Future<void> _onPrimaryPressed() async {
    if (_requesting) return;
    final notifier = ref.read(appSnapshotProvider.notifier);

    if (_permanentlyDenied) {
      unawaited(notifier.openNotificationSettings());
      return;
    }

    setState(() => _requesting = true);
    final result = await notifier.requestNotificationPermission();
    if (!mounted) return;

    if (result.granted) {
      _popOnce(_NotificationDialogAction.granted);
      return;
    }

    setState(() {
      _requesting = false;
      _deniedOnce = true;
      _permanentlyDenied = result.permanentlyDenied;
    });
    widget.onStateChanged(denied: _deniedOnce, permDenied: _permanentlyDenied);
  }

  @override
  Widget build(BuildContext context) {
    final l10n = AppLocalizations.of(context);
    final theme = Theme.of(context);
    final scheme = theme.colorScheme;

    ref.listen<bool>(
      appSnapshotProvider.select((s) => s.doctor.notificationsGranted),
      (previous, granted) {
        if (granted) {
          _popOnce(_NotificationDialogAction.granted);
        }
      },
    );

    final String? hintText;
    if (_permanentlyDenied) {
      hintText = l10n.notifDialogPermanentlyDeniedHint;
    } else if (_deniedOnce) {
      hintText = l10n.notifDialogDeniedHint;
    } else if (widget.showDismissedHint) {
      hintText = l10n.notifDialogDismissedHint;
    } else {
      hintText = null;
    }

    final primaryLabel = _permanentlyDenied
        ? l10n.notifDialogOpenSettings
        : (_deniedOnce ? l10n.notifDialogRetry : l10n.notifDialogAllow);

    return AlertDialog(
      icon: Center(
        child: ExpressiveIconBadge(
          icon: _permanentlyDenied
              ? Icons.notifications_off_outlined
              : Icons.notifications_active_outlined,
          accent:
              (_permanentlyDenied || _deniedOnce || widget.showDismissedHint)
              ? ExpressiveAccent.tertiary
              : ExpressiveAccent.primary,
          size: 48,
          iconSize: 24,
        ),
      ),
      title: Text(l10n.notifDialogTitle, textAlign: TextAlign.center),
      content: SingleChildScrollView(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: <Widget>[
            Text(
              widget.contextReason ?? l10n.notifDialogBody,
              style: theme.textTheme.bodyMedium?.copyWith(
                color: scheme.onSurfaceVariant,
                height: 1.35,
              ),
            ),
            const SizedBox(height: ExpressiveSpacing.medium),
            _DialogBulletRow(
              icon: Icons.pin_outlined,
              text: l10n.notifDialogBulletAdb,
            ),
            const SizedBox(height: ExpressiveSpacing.small),
            _DialogBulletRow(
              icon: Icons.wifi_tethering_rounded,
              text: l10n.notifDialogBulletService,
            ),
            if (hintText != null) ...<Widget>[
              const SizedBox(height: ExpressiveSpacing.medium),
              ExpressiveNotice(
                color: AppTheme.orange(context),
                outlined: true,
                icon: Icons.info_outline_rounded,
                text: hintText,
              ),
            ],
          ],
        ),
      ),
      actions: <Widget>[
        TextButton(
          onPressed: _requesting
              ? null
              : () => _popOnce(_NotificationDialogAction.defer),
          child: Text(l10n.notifDialogLater),
        ),
        FilledButton(
          onPressed: _requesting ? null : _onPrimaryPressed,
          child: _requesting
              ? Row(
                  mainAxisSize: MainAxisSize.min,
                  children: <Widget>[
                    SizedBox.square(
                      dimension: 14,
                      child: CircularProgressIndicator(
                        strokeWidth: 2,
                        color: scheme.onPrimary,
                      ),
                    ),
                    const SizedBox(width: ExpressiveSpacing.small),
                    Text(primaryLabel),
                  ],
                )
              : Text(primaryLabel),
        ),
      ],
    );
  }
}

class _DialogBulletRow extends StatelessWidget {
  const _DialogBulletRow({required this.icon, required this.text});

  final IconData icon;
  final String text;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final scheme = theme.colorScheme;

    return Row(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: <Widget>[
        Icon(icon, size: ExpressiveIconSize.inline, color: scheme.primary),
        const SizedBox(width: ExpressiveSpacing.small),
        Expanded(
          child: Text(
            text,
            style: theme.textTheme.bodySmall?.copyWith(
              color: scheme.onSurface,
              height: 1.35,
            ),
          ),
        ),
      ],
    );
  }
}
