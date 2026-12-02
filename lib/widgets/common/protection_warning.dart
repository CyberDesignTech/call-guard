import 'dart:async';

import 'package:flutter/material.dart';

import '../../theme/app_palette.dart';

class ProtectionWarning extends StatefulWidget {
  const ProtectionWarning({
    super.key,
    required this.message,
    this.containerKey,
  });

  final String message;
  final Key? containerKey;

  @override
  State<ProtectionWarning> createState() => ProtectionWarningState();
}

class ProtectionWarningState extends State<ProtectionWarning> {
  Timer? _highlightTimer;
  bool _highlighted = false;

  void highlight() {
    _highlightTimer?.cancel();
    setState(() => _highlighted = true);
    _highlightTimer = Timer(const Duration(milliseconds: 700), () {
      if (mounted) setState(() => _highlighted = false);
    });
  }

  @override
  void dispose() {
    _highlightTimer?.cancel();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final dark = AppPalette.isDark;
    final background = dark
        ? const Color(0xFF2B2111)
        : AppPalette.amberPale;
    final border = dark
        ? AppPalette.amber.withValues(alpha: 0.55)
        : AppPalette.amber.withValues(alpha: 0.35);
    final textColor = dark ? const Color(0xFFF8FAFC) : AppPalette.ink;
    final iconColor = dark
        ? const Color(0xFFFFC96E)
        : AppPalette.accent(AppPalette.amber);
    return AnimatedContainer(
      key: widget.containerKey,
      duration: const Duration(milliseconds: 220),
      curve: Curves.easeOut,
      margin: const EdgeInsets.only(bottom: 10),
      padding: const EdgeInsets.all(13),
      decoration: BoxDecoration(
        color: _highlighted
            ? Color.lerp(background, AppPalette.amber, dark ? 0.18 : 0.16)
            : background,
        borderRadius: BorderRadius.circular(16),
        border: Border.all(
          color: _highlighted ? AppPalette.amber : border,
          width: _highlighted ? 2 : 1,
        ),
      ),
      child: Row(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Icon(Icons.shield_outlined, size: 19, color: iconColor),
          const SizedBox(width: 10),
          Expanded(
            child: Text(
              widget.message,
              style: TextStyle(color: textColor, fontSize: 12),
            ),
          ),
        ],
      ),
    );
  }
}
