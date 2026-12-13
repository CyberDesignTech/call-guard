import 'package:flutter_test/flutter_test.dart';

import 'package:call_guard/data/country_text_utils.dart';
import 'package:call_guard/models/country_models.dart';

void main() {
  group('prefix normalization', () {
    test('strips +, country code, spaces, brackets and dashes', () {
      expect(normalizePrefix('+380 73', '+380'), '73');
      expect(normalizePrefix('38073', '+380'), '73');
      expect(normalizePrefix('(073)', '+380'), '073');
      expect(normalizePrefix('+380-73', '+380'), '73');
      expect(normalizePrefix('0038073', '+380'), '73');
      expect(normalizePrefix('73', '+380'), '73');
    });

    test('rejects empty and non numeric values', () {
      expect(normalizePrefix('', '+380'), isNull);
      expect(normalizePrefix('abc', '+380'), isNull);
      expect(normalizePrefix('7a3', '+380'), isNull);
      expect(normalizePrefix('+380', '+380'), isNull);
    });

    test('list parser reports empty, invalid and duplicate input', () {
      expect(parsePrefixList('63, +380 73; 38093', '+380').prefixes, [
        '63',
        '73',
        '93',
      ]);
      expect(parsePrefixList('  , ', '+380').error, PrefixParseError.empty);
      expect(parsePrefixList('63, x1', '+380').error, PrefixParseError.invalid);
      expect(
        parsePrefixList('73, +380 73', '+380').error,
        PrefixParseError.duplicate,
      );
    });
  });

  group('localized alphabetical order', () {
    List<String> sorted(List<String> names, String language) =>
        ([...names]..sort((a, b) => compareLocalizedNames(a, b, language)));

    test('Ukrainian follows the Ukrainian alphabet', () {
      expect(
        sorted([
          'Японія',
          'Ірландія',
          'Їх',
          'Італія',
          'Єгипет',
          'Естонія',
          'Грузія',
          'Ґана',
          'Данія',
          'Іспанія',
        ], 'uk'),
        [
          'Грузія',
          'Ґана',
          'Данія',
          'Естонія',
          'Єгипет',
          'Ірландія',
          'Іспанія',
          'Італія',
          'Їх',
          'Японія',
        ],
      );
    });

    test('Polish folds Ł and Ś next to L and S', () {
      expect(
        sorted([
          'Zambia',
          'Szwecja',
          'Łotwa',
          'Litwa',
          'Słowacja',
          'Śląsk',
        ], 'pl'),
        ['Litwa', 'Łotwa', 'Śląsk', 'Słowacja', 'Szwecja', 'Zambia'],
      );
    });

    test('German, French and Spanish fold Ü, É and Ñ', () {
      expect(sorted(['Vietnam', 'Ungarn', 'Übersee', 'Uruguay'], 'de'), [
        'Übersee',
        'Ungarn',
        'Uruguay',
        'Vietnam',
      ]);
      expect(
        sorted(['Fidji', 'Égypte', 'Estonie', 'Équateur', 'Espagne'], 'fr'),
        ['Égypte', 'Équateur', 'Espagne', 'Estonie', 'Fidji'],
      );
      expect(
        sorted([
          'Níger',
          'Nueva Zelanda',
          'Nicaragua',
          'Ñuñoa',
          'Noruega',
        ], 'es'),
        ['Nicaragua', 'Níger', 'Noruega', 'Nueva Zelanda', 'Ñuñoa'],
      );
    });
  });

  test('prefix rules are grouped per normalized prefix, neutral ignored', () {
    final rules = groupPrefixRules([
      OperatorEntry(name: 'lifecell', prefixes: ['63', '73', '93']),
      OperatorEntry(
        name: 'Custom',
        prefixes: ['73'],
        action: RuleState.blocked,
      ),
      OperatorEntry(
        name: 'Allow',
        prefixes: ['93', '73'],
        action: RuleState.allowed,
      ),
    ]);
    expect(rules, {'73': RuleState.blocked, '93': RuleState.allowed});
  });
}
