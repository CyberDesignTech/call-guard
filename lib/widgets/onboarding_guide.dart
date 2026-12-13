import 'package:flutter/material.dart';

import '../l10n/app_strings.dart';
import '../theme/app_palette.dart';
import 'common/icon_box.dart';

class _OnboardingStep {
  const _OnboardingStep(this.icon, this.color, this.titleKey, this.bodyKey);

  final IconData icon;
  final Color color;
  final String titleKey;
  final String bodyKey;
}

const _steps = <_OnboardingStep>[
  _OnboardingStep(
    Icons.lock_outline_rounded,
    AppPalette.green,
    'onboardingStep1Title',
    'onboardingStep1Body',
  ),
  _OnboardingStep(
    Icons.verified_user_outlined,
    AppPalette.blue,
    'onboardingStep2Title',
    'onboardingStep2Body',
  ),
  _OnboardingStep(
    Icons.public_rounded,
    AppPalette.amber,
    'onboardingStep3Title',
    'onboardingStep3Body',
  ),
  _OnboardingStep(
    Icons.directions_car_filled_outlined,
    AppPalette.blue,
    'onboardingStep4Title',
    'onboardingStep4Body',
  ),
];

/// Compact four-card guide shown as a full-screen dialog.
///
/// [show] completes with `true` when the user finished or skipped it, and
/// with `null` when it was left with the system Back button.
class OnboardingGuide extends StatefulWidget {
  const OnboardingGuide({super.key, required this.strings});

  final AppStrings strings;

  static Future<bool?> show(
    BuildContext context, {
    required AppStrings strings,
  }) {
    return showDialog<bool>(
      context: context,
      barrierDismissible: false,
      useSafeArea: false,
      builder: (_) => OnboardingGuide(strings: strings),
    );
  }

  @override
  State<OnboardingGuide> createState() => _OnboardingGuideState();
}

class _OnboardingGuideState extends State<OnboardingGuide> {
  final _controller = PageController();
  int _page = 0;

  bool get _isLast => _page == _steps.length - 1;

  @override
  void dispose() {
    _controller.dispose();
    super.dispose();
  }

  void _finish() => Navigator.of(context).pop(true);

  void _next() {
    if (_isLast) {
      _finish();
      return;
    }
    _controller.nextPage(
      duration: const Duration(milliseconds: 260),
      curve: Curves.easeInOutCubic,
    );
  }

  Widget _stepCard(int index) {
    final step = _steps[index];
    final strings = widget.strings;
    return Padding(
      key: Key('onboarding-step-$index'),
      padding: const EdgeInsets.symmetric(horizontal: 28),
      child: Column(
        mainAxisAlignment: MainAxisAlignment.center,
        children: [
          Container(
            width: 112,
            height: 112,
            decoration: BoxDecoration(
              color: AppPalette.accentSurface(step.color),
              shape: BoxShape.circle,
            ),
            child: Icon(
              step.icon,
              size: 52,
              color: AppPalette.accent(step.color),
            ),
          ),
          const SizedBox(height: 30),
          Text(
            strings.call(step.titleKey),
            textAlign: TextAlign.center,
            style: TextStyle(
              color: AppPalette.ink,
              fontSize: 21,
              fontWeight: FontWeight.w800,
            ),
          ),
          const SizedBox(height: 14),
          Text(
            strings.call(step.bodyKey),
            textAlign: TextAlign.center,
            style: TextStyle(
              color: AppPalette.muted,
              fontSize: 14,
              height: 1.45,
            ),
          ),
        ],
      ),
    );
  }

  Widget _dots() {
    return Row(
      mainAxisAlignment: MainAxisAlignment.center,
      children: [
        for (var i = 0; i < _steps.length; i++)
          AnimatedContainer(
            key: Key('onboarding-dot-$i'),
            duration: const Duration(milliseconds: 200),
            margin: const EdgeInsets.symmetric(horizontal: 4),
            width: i == _page ? 22 : 8,
            height: 8,
            decoration: BoxDecoration(
              color: i == _page
                  ? AppPalette.accent(AppPalette.blue)
                  : AppPalette.line,
              borderRadius: BorderRadius.circular(8),
            ),
          ),
      ],
    );
  }

  @override
  Widget build(BuildContext context) {
    final strings = widget.strings;
    return Scaffold(
      key: const Key('onboarding-guide'),
      backgroundColor: AppPalette.canvas,
      body: SafeArea(
        child: Column(
          children: [
            Align(
              alignment: Alignment.centerRight,
              child: Padding(
                padding: const EdgeInsets.fromLTRB(8, 6, 8, 0),
                // Removed (not just hidden) on the last card; the fixed height
                // keeps the layout from jumping.
                child: SizedBox(
                  height: 48,
                  child: _isLast
                      ? null
                      : TextButton(
                          key: const Key('onboarding-skip'),
                          onPressed: _finish,
                          child: Text(strings.call('onboardingSkip')),
                        ),
                ),
              ),
            ),
            Expanded(
              child: PageView.builder(
                controller: _controller,
                itemCount: _steps.length,
                onPageChanged: (index) => setState(() => _page = index),
                itemBuilder: (context, index) => _stepCard(index),
              ),
            ),
            _dots(),
            Padding(
              padding: const EdgeInsets.fromLTRB(24, 22, 24, 24),
              child: SizedBox(
                width: double.infinity,
                child: FilledButton(
                  key: const Key('onboarding-next'),
                  onPressed: _next,
                  child: Text(
                    strings.call(
                      _isLast ? 'onboardingStart' : 'onboardingNext',
                    ),
                  ),
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }
}

/// Settings-sheet entry that reopens the guide at any time.
class OnboardingMenuTile extends StatelessWidget {
  const OnboardingMenuTile({
    super.key,
    required this.strings,
    required this.onTap,
  });

  final AppStrings strings;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    return ListTile(
      key: const Key('onboarding-menu-tile'),
      contentPadding: EdgeInsets.zero,
      leading: IconBox(
        icon: Icons.tour_outlined,
        color: AppPalette.blue,
        background: AppPalette.bluePale,
        size: 39,
      ),
      title: Text(
        strings.call('onboardingMenuTitle'),
        style: const TextStyle(fontSize: 13, fontWeight: FontWeight.w700),
      ),
      trailing: const Icon(Icons.chevron_right_rounded),
      onTap: onTap,
    );
  }
}
