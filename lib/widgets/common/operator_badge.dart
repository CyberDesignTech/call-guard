import 'package:flutter/material.dart';

class OperatorBadgeData {
  const OperatorBadgeData({
    required this.color,
    required this.foreground,
    required this.label,
    this.icon,
  });

  final Color color;
  final Color foreground;
  final String label;
  final IconData? icon;
}

class OperatorBadge extends StatelessWidget {
  const OperatorBadge({
    super.key,
    required this.name,
    this.size = 32,
  });

  final String name;
  final double size;

  static OperatorBadgeData resolve(String name) {
    final normalized = name.toLowerCase();
    if (_isLandline(normalized)) {
      return const OperatorBadgeData(
        color: Color(0xFF64748B),
        foreground: Colors.white,
        label: '',
        icon: Icons.phone_in_talk_rounded,
      );
    }
    if (normalized.contains('kyivstar')) {
      return const OperatorBadgeData(
        color: Color(0xFF00A0FF),
        foreground: Colors.white,
        label: '★',
      );
    }
    if (normalized.contains('vodafone')) {
      return const OperatorBadgeData(
        color: Color(0xFFE60000),
        foreground: Colors.white,
        label: 'V',
      );
    }
    if (normalized.contains('lifecell')) {
      return const OperatorBadgeData(
        color: Color(0xFFFFD500),
        foreground: Color(0xFF005BBB),
        label: 'L',
      );
    }
    if (normalized.contains('orange')) {
      return const OperatorBadgeData(
        color: Color(0xFFFF7900),
        foreground: Colors.white,
        label: 'O',
      );
    }
    if (normalized.contains('play')) {
      return const OperatorBadgeData(
        color: Color(0xFF4D1979),
        foreground: Colors.white,
        label: 'P',
      );
    }
    if (normalized.contains('telekom')) {
      return const OperatorBadgeData(
        color: Color(0xFFE20074),
        foreground: Colors.white,
        label: 'T',
      );
    }
    if (normalized.contains('movistar')) {
      return const OperatorBadgeData(
        color: Color(0xFF019DF4),
        foreground: Colors.white,
        label: 'M',
      );
    }
    if (normalized.contains('yoigo')) {
      return const OperatorBadgeData(
        color: Color(0xFF7B1FA2),
        foreground: Colors.white,
        label: 'Y',
      );
    }
    if (normalized.contains('sfr')) {
      return const OperatorBadgeData(
        color: Color(0xFFE2001A),
        foreground: Colors.white,
        label: 'S',
      );
    }
    if (normalized.contains('bouygues')) {
      return const OperatorBadgeData(
        color: Color(0xFF009DCC),
        foreground: Colors.white,
        label: 'B',
      );
    }
    if (normalized.contains('free')) {
      return const OperatorBadgeData(
        color: Color(0xFFCD1E25),
        foreground: Colors.white,
        label: 'F',
      );
    }
    if (normalized == 'ee' || normalized.startsWith('ee ')) {
      return const OperatorBadgeData(
        color: Color(0xFF007B85),
        foreground: Colors.white,
        label: 'EE',
      );
    }
    return const OperatorBadgeData(
      color: Color(0xFF4263EB),
      foreground: Colors.white,
      label: '',
      icon: Icons.cell_tower_rounded,
    );
  }

  static bool _isLandline(String value) =>
      value.contains('landline') ||
      value.contains('fijo') ||
      value.contains('fixe') ||
      value.contains('fixed') ||
      value.contains('stacjonarn') ||
      value.contains('festnetz') ||
      value.contains('фікс') ||
      value.contains('фикс') ||
      value.contains('ligne') ||
      value.contains('ukrtelecom') ||
      value.contains('ukrtelekom') ||
      value.contains('warsaw') ||
      value.contains('berlin') ||
      value.contains('london') ||
      value.contains('new york') ||
      value.contains('toronto') ||
      value.contains('madrid') ||
      value.contains('paris');

  @override
  Widget build(BuildContext context) {
    final data = resolve(name);
    return Container(
      width: size,
      height: size,
      alignment: Alignment.center,
      decoration: BoxDecoration(
        color: data.color,
        borderRadius: BorderRadius.circular(size * 0.28),
      ),
      child: data.icon == null
          ? Text(
              data.label,
              style: TextStyle(
                color: data.foreground,
                fontSize: size * (data.label.length > 1 ? 0.31 : 0.45),
                fontWeight: FontWeight.w900,
              ),
            )
          : Icon(data.icon, color: data.foreground, size: size * 0.58),
    );
  }
}

