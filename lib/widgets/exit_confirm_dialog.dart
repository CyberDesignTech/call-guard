import 'package:flutter/material.dart';

import '../l10n/app_strings.dart';

/// "Exit CallGate?" confirmation shown for the system Back button on the
/// root screen. Completes with `true` only when the user chooses to leave.
class ExitConfirmDialog extends StatelessWidget {
  const ExitConfirmDialog({super.key, required this.strings});

  final AppStrings strings;

  static Future<bool?> show(
    BuildContext context, {
    required AppStrings strings,
  }) {
    return showDialog<bool>(
      context: context,
      builder: (_) => ExitConfirmDialog(strings: strings),
    );
  }

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    return AlertDialog(
      key: const Key('exit-confirm-dialog'),
      icon: Icon(Icons.shield_outlined, color: colors.primary, size: 32),
      title: Text(strings.call('exitDialogTitle'), textAlign: TextAlign.center),
      content: Text(strings.call('exitDialogBody')),
      actions: [
        TextButton(
          key: const Key('exit-dialog-stay'),
          onPressed: () => Navigator.of(context).pop(false),
          child: Text(strings.call('exitDialogStay')),
        ),
        FilledButton(
          key: const Key('exit-dialog-leave'),
          onPressed: () => Navigator.of(context).pop(true),
          child: Text(strings.call('exitDialogLeave')),
        ),
      ],
    );
  }
}
