import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../data/database_helper.dart';
import '../l10n/app_strings.dart';
import '../theme/app_palette.dart';
import '../screens/answering_page.dart';
import '../screens/home_page.dart';
import '../screens/lists_page.dart';
import '../screens/more_page.dart';
import '../screens/schedule_page.dart';
import '../widgets/common/shield_phone_logo.dart';
import '../widgets/exit_confirm_dialog.dart';
import '../widgets/onboarding_guide.dart';
import '../widgets/profile_settings_sheet.dart';
import '../widgets/simulate_call_dialog.dart';
import '../widgets/support_project_dialog.dart';

/// Top-level sections kept in a swipeable order for the compact mobile shell.
enum AppSection { home, lists, schedule, answering, more }

/// Coordinates section navigation while keeping each screen's local state alive.
class CallGuardShell extends StatefulWidget {
  const CallGuardShell({
    required this.database,
    required this.protectionEnabled,
    required this.onProtectionChanged,
    required this.drivingMode,
    required this.onDrivingModeChanged,
    required this.statusIndicatorEnabled,
    required this.onStatusIndicatorChanged,
    required this.blockUnknown,
    required this.onBlockUnknownChanged,
    required this.blockNonContacts,
    required this.onBlockNonContactsChanged,
    required this.blockInternational,
    required this.onBlockInternationalChanged,
    required this.blockShortNumbers,
    required this.onBlockShortNumbersChanged,
    required this.automaticSilence,
    required this.manualSilenceEnabled,
    required this.onManualSilenceChanged,
    required this.manualMessengerMute,
    required this.onManualMessengerMuteChanged,
    required this.onAutomaticSilenceChanged,
    required this.dndSyncEnabled,
    required this.onDndSyncEnabledChanged,
    required this.allowOnlyWhitelist,
    required this.onAllowOnlyWhitelistChanged,
    required this.silenceStart,
    required this.onSilenceStartChanged,
    required this.silenceEnd,
    required this.onSilenceEndChanged,
    required this.silenceWeekdays,
    required this.onSilenceWeekdaysChanged,
    required this.answeringEnabled,
    required this.onAnsweringEnabledChanged,
    required this.answeringScenario,
    required this.onAnsweringScenarioChanged,
    required this.answeringLocalNotification,
    required this.onAnsweringLocalNotificationChanged,
    required this.answeringAutoRemind,
    required this.onAnsweringAutoRemindChanged,
    required this.answeringAutoRemindMinutes,
    required this.onAnsweringAutoRemindMinutesChanged,
    required this.answeringEmergencyRepeat,
    required this.onAnsweringEmergencyRepeatChanged,
    required this.openCallJournalRequest,
    required this.callHandledRequest,
    required this.themeMode,
    required this.language,
    required this.strings,
    required this.onThemeModeChanged,
    required this.onLanguageChanged,
    required this.confirmExitEnabled,
    required this.onConfirmExitChanged,
  });

  final DatabaseHelper database;
  final bool protectionEnabled;
  final ValueChanged<bool> onProtectionChanged;
  final bool drivingMode;
  final ValueChanged<bool> onDrivingModeChanged;
  final bool statusIndicatorEnabled;
  final ValueChanged<bool> onStatusIndicatorChanged;
  final bool blockUnknown;
  final ValueChanged<bool> onBlockUnknownChanged;
  final bool blockNonContacts;
  final ValueChanged<bool> onBlockNonContactsChanged;
  final bool blockInternational;
  final ValueChanged<bool> onBlockInternationalChanged;
  final bool blockShortNumbers;
  final ValueChanged<bool> onBlockShortNumbersChanged;
  final bool automaticSilence;
  final bool manualSilenceEnabled;
  final ValueChanged<bool> onManualSilenceChanged;
  final bool manualMessengerMute;
  final ValueChanged<bool> onManualMessengerMuteChanged;
  final ValueChanged<bool> onAutomaticSilenceChanged;
  final bool dndSyncEnabled;
  final ValueChanged<bool> onDndSyncEnabledChanged;
  final bool allowOnlyWhitelist;
  final ValueChanged<bool> onAllowOnlyWhitelistChanged;
  final TimeOfDay silenceStart;
  final ValueChanged<TimeOfDay> onSilenceStartChanged;
  final TimeOfDay silenceEnd;
  final ValueChanged<TimeOfDay> onSilenceEndChanged;
  final Set<int> silenceWeekdays;
  final ValueChanged<Set<int>> onSilenceWeekdaysChanged;
  final bool answeringEnabled;
  final ValueChanged<bool> onAnsweringEnabledChanged;
  final String answeringScenario;
  final ValueChanged<String> onAnsweringScenarioChanged;
  final bool answeringLocalNotification;
  final ValueChanged<bool> onAnsweringLocalNotificationChanged;
  final bool answeringAutoRemind;
  final ValueChanged<bool> onAnsweringAutoRemindChanged;
  final int answeringAutoRemindMinutes;
  final ValueChanged<int> onAnsweringAutoRemindMinutesChanged;
  final bool answeringEmergencyRepeat;
  final ValueChanged<bool> onAnsweringEmergencyRepeatChanged;
  final int openCallJournalRequest;
  final int callHandledRequest;
  final ThemeMode themeMode;
  final AppLanguage language;
  final AppStrings strings;
  final ValueChanged<ThemeMode> onThemeModeChanged;
  final ValueChanged<AppLanguage> onLanguageChanged;
  final bool confirmExitEnabled;
  final ValueChanged<bool> onConfirmExitChanged;

  @override
  State<CallGuardShell> createState() => CallGuardShellState();
}

class CallGuardShellState extends State<CallGuardShell> {
  AppSection _section = AppSection.home;
  late final PageController _pageController;
  bool _exitDialogOpen = false;

  @override
  void initState() {
    super.initState();
    if (widget.openCallJournalRequest > 0) _section = AppSection.more;
    _pageController = PageController(initialPage: _section.index);
  }

  @override
  void didUpdateWidget(covariant CallGuardShell oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.openCallJournalRequest != widget.openCallJournalRequest) {
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted) _selectSection(AppSection.more);
      });
    }
  }

  @override
  void dispose() {
    _pageController.dispose();
    super.dispose();
  }

  /// Selects a section and chooses animation versus a direct jump for long hops.
  void _selectSection(AppSection section) {
    if (_section != section) {
      setState(() => _section = section);
    }
    if (_pageController.hasClients) {
      final currentPage = _pageController.page?.round();
      if (currentPage == section.index) return;
      if (currentPage != null && (currentPage - section.index).abs() > 1) {
        _pageController.jumpToPage(section.index);
      } else {
        _pageController.animateToPage(
          section.index,
          duration: const Duration(milliseconds: 280),
          curve: Curves.easeInOutCubic,
        );
      }
    }
  }

  void _showSystemActionError() {
    ScaffoldMessenger.of(context)
      ..hideCurrentSnackBar()
      ..showSnackBar(
        SnackBar(content: Text(widget.strings.call('systemActionFailed'))),
      );
  }

  void _showCountriesUnavailable() {
    ScaffoldMessenger.of(context)
      ..hideCurrentSnackBar()
      ..showSnackBar(
        SnackBar(content: Text(widget.strings.call('countriesUnavailable'))),
      );
  }

  Map<String, String> get _testSettingsOverrides => {
    'protection_enabled': widget.protectionEnabled.toString(),
    'driving_mode': widget.drivingMode.toString(),
    'block_hidden': widget.blockUnknown.toString(),
    'block_non_contacts': widget.blockNonContacts.toString(),
    'block_international': widget.blockInternational.toString(),
    DatabaseHelper.settingBlockShortNumbers: widget.blockShortNumbers
        .toString(),
    'automatic_silence': widget.automaticSilence.toString(),
    'manual_silence_enabled': widget.manualSilenceEnabled.toString(),
    'manual_silence': widget.manualSilenceEnabled.toString(),
    'silence_manual': widget.manualSilenceEnabled.toString(),
    'allow_only_whitelist': widget.allowOnlyWhitelist.toString(),
    'silence_start_minute':
        (widget.silenceStart.hour * 60 + widget.silenceStart.minute).toString(),
    'silence_end_minute':
        (widget.silenceEnd.hour * 60 + widget.silenceEnd.minute).toString(),
    'silence_weekdays': (widget.silenceWeekdays.toList()..sort()).join(','),
    'answering_enabled': widget.answeringEnabled.toString(),
    'answering_emergency_repeat': widget.answeringEmergencyRepeat.toString(),
  };

  void _openTestDialog() {
    showDialog<void>(
      context: context,
      builder: (_) => SimulateCallDialog(
        strings: widget.strings,
        database: widget.database,
        settingsOverrides: _testSettingsOverrides,
      ),
    );
  }

  void _openSupportDialog() {
    showAboutAppDialog(context, widget.strings);
  }

  void _openProfileMenu() {
    showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      showDragHandle: true,
      builder: (context) => ProfileSettingsSheet(
        language: widget.language,
        themeMode: widget.themeMode,
        strings: widget.strings,
        onLanguageChanged: widget.onLanguageChanged,
        onThemeModeChanged: widget.onThemeModeChanged,
        confirmExitEnabled: widget.confirmExitEnabled,
        onConfirmExitChanged: widget.onConfirmExitChanged,
        onShowOnboarding: () {
          if (!mounted) return;
          OnboardingGuide.show(this.context, strings: widget.strings);
        },
      ),
    );
  }

  /// Back on the root screen: ask first (when enabled), then close the activity.
  /// Dialogs and sheets are separate routes, so they handle Back themselves.
  Future<void> _handleRootBack(bool didPop) async {
    if (didPop || _exitDialogOpen) return;
    _exitDialogOpen = true;
    try {
      final leave = await ExitConfirmDialog.show(
        context,
        strings: widget.strings,
      );
      if (leave == true) await SystemNavigator.pop();
    } finally {
      _exitDialogOpen = false;
    }
  }

  @override
  Widget build(BuildContext context) {
    return PopScope<Object?>(
      canPop: !widget.confirmExitEnabled,
      onPopInvokedWithResult: (didPop, result) => _handleRootBack(didPop),
      child: _buildScaffold(context),
    );
  }

  Widget _buildScaffold(BuildContext context) {
    return Scaffold(
      appBar: AppBar(
        titleSpacing: 18,
        title: Row(
          children: [
            const ShieldPhoneLogo(size: 42),
            const SizedBox(width: 11),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                mainAxisSize: MainAxisSize.min,
                children: [
                  Text(
                    'CALL GATE',
                    style: TextStyle(
                      color: AppPalette.ink,
                      fontSize: 15,
                      fontWeight: FontWeight.w800,
                      letterSpacing: 1.1,
                    ),
                  ),
                  Text(
                    widget.strings.call('appSlogan'),
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                      color: AppPalette.muted,
                      fontSize: 9,
                      fontWeight: FontWeight.w700,
                      letterSpacing: 0.1,
                    ),
                  ),
                ],
              ),
            ),
          ],
        ),
        actions: [
          IconButton(
            tooltip: widget.strings.call('profileButton'),
            onPressed: _openProfileMenu,
            icon: CircleAvatar(
              radius: 16,
              backgroundColor: AppPalette.bluePale,
              child: Icon(
                Icons.settings_rounded,
                color: AppPalette.accent(AppPalette.blue),
                size: 19,
              ),
            ),
          ),
          const SizedBox(width: 5),
        ],
      ),
      body: PageView(
        controller: _pageController,
        onPageChanged: (index) {
          final section = AppSection.values[index];
          if (_section != section) setState(() => _section = section);
        },
        children: [
          HomePage(
            database: widget.database,
            isActive: _section == AppSection.home,
            strings: widget.strings,
            protectionEnabled: widget.protectionEnabled,
            onProtectionChanged: widget.onProtectionChanged,
            drivingMode: widget.drivingMode,
            onDrivingModeChanged: widget.onDrivingModeChanged,
            blockUnknown: widget.blockUnknown,
            onBlockUnknownChanged: widget.onBlockUnknownChanged,
            blockNonContacts: widget.blockNonContacts,
            onBlockNonContactsChanged: widget.onBlockNonContactsChanged,
            blockInternational: widget.blockInternational,
            onBlockInternationalChanged: widget.onBlockInternationalChanged,
            blockShortNumbers: widget.blockShortNumbers,
            onBlockShortNumbersChanged: widget.onBlockShortNumbersChanged,
            manualSilenceEnabled: widget.manualSilenceEnabled,
            onManualSilenceChanged: widget.onManualSilenceChanged,
            manualMessengerMute: widget.manualMessengerMute,
            onManualMessengerMuteChanged: widget.onManualMessengerMuteChanged,
            onTest: _openTestDialog,
            onSupport: _openSupportDialog,
          ),
          ListsPage(
            database: widget.database,
            onCountriesUnavailable: _showCountriesUnavailable,
            strings: widget.strings,
            isActive: _section == AppSection.lists,
            callHandledRequest: widget.callHandledRequest,
            protectionEnabled: widget.protectionEnabled,
            onEdgeSwipe: (direction) => _selectSection(
              AppSection.values[AppSection.lists.index + direction],
            ),
          ),
          SchedulePage(
            strings: widget.strings,
            protectionEnabled: widget.protectionEnabled,
            automaticSilence: widget.automaticSilence,
            onAutomaticSilenceChanged: widget.onAutomaticSilenceChanged,
            dndSyncEnabled: widget.dndSyncEnabled,
            onDndSyncEnabledChanged: widget.onDndSyncEnabledChanged,
            allowOnlyWhitelist: widget.allowOnlyWhitelist,
            onAllowOnlyWhitelistChanged: widget.onAllowOnlyWhitelistChanged,
            startTime: widget.silenceStart,
            onStartTimeChanged: widget.onSilenceStartChanged,
            endTime: widget.silenceEnd,
            onEndTimeChanged: widget.onSilenceEndChanged,
            selectedDays: widget.silenceWeekdays,
            onSelectedDaysChanged: widget.onSilenceWeekdaysChanged,
          ),
          AnsweringModePage(
            strings: widget.strings,
            protectionEnabled: widget.protectionEnabled,
            enabled: widget.answeringEnabled,
            onEnabledChanged: widget.onAnsweringEnabledChanged,
            scenario: widget.answeringScenario,
            onScenarioChanged: widget.onAnsweringScenarioChanged,
            localNotification: widget.answeringLocalNotification,
            onLocalNotificationChanged:
                widget.onAnsweringLocalNotificationChanged,
            autoRemind: widget.answeringAutoRemind,
            onAutoRemindChanged: widget.onAnsweringAutoRemindChanged,
            autoRemindMinutes: widget.answeringAutoRemindMinutes,
            onAutoRemindMinutesChanged:
                widget.onAnsweringAutoRemindMinutesChanged,
            emergencyRepeat: widget.answeringEmergencyRepeat,
            onEmergencyRepeatChanged: widget.onAnsweringEmergencyRepeatChanged,
          ),
          MorePage(
            database: widget.database,
            onSystemActionError: _showSystemActionError,
            strings: widget.strings,
            isActive: _section == AppSection.more,
            journalOpenRequest: widget.openCallJournalRequest,
            callHandledRequest: widget.callHandledRequest,
            statusIndicatorEnabled: widget.statusIndicatorEnabled,
            onStatusIndicatorChanged: widget.onStatusIndicatorChanged,
          ),
        ],
      ),
      bottomNavigationBar: NavigationBar(
        height: 70,
        selectedIndex: _section.index,
        onDestinationSelected: (index) =>
            _selectSection(AppSection.values[index]),
        destinations: [
          NavigationDestination(
            icon: Icon(Icons.shield_outlined),
            selectedIcon: Icon(Icons.shield_rounded),
            label: widget.strings.homeNav,
            tooltip: widget.strings.homeTitle,
          ),
          NavigationDestination(
            icon: Icon(Icons.filter_alt_outlined),
            selectedIcon: Icon(Icons.filter_alt_rounded),
            label: widget.strings.listsNav,
            tooltip: widget.strings.listsScreenTitle,
          ),
          NavigationDestination(
            icon: Icon(Icons.calendar_month_outlined),
            selectedIcon: Icon(Icons.event_available_rounded),
            label: widget.strings.scheduleNav,
            tooltip: widget.strings.scheduleTitle,
          ),
          NavigationDestination(
            icon: Icon(Icons.record_voice_over_outlined),
            selectedIcon: Icon(Icons.record_voice_over_rounded),
            label: widget.strings.answerNav,
            tooltip: widget.strings.answerTitle,
          ),
          NavigationDestination(
            icon: Icon(Icons.more_horiz_rounded),
            selectedIcon: Icon(Icons.more_horiz_rounded),
            label: widget.strings.moreNav,
            tooltip: widget.strings.moreTitle,
          ),
        ],
      ),
    );
  }
}
