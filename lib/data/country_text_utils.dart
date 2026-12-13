import '../models/country_models.dart';

/// Why a typed prefix list was rejected by [parsePrefixList].
enum PrefixParseError { empty, invalid, duplicate }

/// Result of [parsePrefixList]: either normalized national prefixes or an error.
class PrefixParseResult {
  const PrefixParseResult.ok(this.prefixes) : error = null;
  const PrefixParseResult.error(this.error) : prefixes = const <String>[];

  final List<String> prefixes;
  final PrefixParseError? error;

  bool get isValid => error == null;
}

final _allowedPrefixChars = RegExp(r'^[+\d\s().\-]+$');

/// Normalizes one typed prefix to its national digits.
///
/// Spaces, brackets, dashes, a leading `+`/`00` and the calling code of the
/// chosen country are removed: for Ukraine (`+380`) both `+380 73` and
/// `38073` become `73`. Returns `null` for empty or non-numeric input.
String? normalizePrefix(String raw, String dialCode) {
  final trimmed = raw.trim();
  if (trimmed.isEmpty || !_allowedPrefixChars.hasMatch(trimmed)) return null;
  var digits = trimmed.replaceAll(RegExp(r'\D'), '');
  if (trimmed.startsWith('+') == false && digits.startsWith('00')) {
    digits = digits.substring(2);
  }
  final dialDigits = dialCode.replaceAll(RegExp(r'\D'), '');
  if (dialDigits.isNotEmpty && digits.startsWith(dialDigits)) {
    digits = digits.substring(dialDigits.length);
  }
  return digits.isEmpty ? null : digits;
}

/// Parses a comma/semicolon separated list into unique national prefixes.
PrefixParseResult parsePrefixList(String raw, String dialCode) {
  final parts = raw
      .split(RegExp(r'[,;]'))
      .map((part) => part.trim())
      .where((part) => part.isNotEmpty)
      .toList();
  if (parts.isEmpty)
    return const PrefixParseResult.error(PrefixParseError.empty);
  final result = <String>[];
  for (final part in parts) {
    final prefix = normalizePrefix(part, dialCode);
    if (prefix == null) {
      return const PrefixParseResult.error(PrefixParseError.invalid);
    }
    if (result.contains(prefix)) {
      return const PrefixParseResult.error(PrefixParseError.duplicate);
    }
    result.add(prefix);
  }
  return PrefixParseResult.ok(result);
}

/// Strongest explicit (non-neutral) rule per national prefix of one country.
///
/// A neutral operator never contributes, so an individual `block`/`allow`
/// rule for `73` is visible on the `lifecell` chip `73`. Equal prefixes use
/// the engine order `block > allow`.
Map<String, RuleState> groupPrefixRules(Iterable<OperatorEntry> operators) {
  final result = <String, RuleState>{};
  for (final operator in operators) {
    if (operator.action == RuleState.neutral) continue;
    for (final raw in operator.prefixes) {
      final prefix = raw.replaceAll(RegExp(r'\D'), '');
      if (prefix.isEmpty) continue;
      final current = result[prefix];
      if (current == null ||
          (current != RuleState.blocked &&
              operator.action == RuleState.blocked)) {
        result[prefix] = operator.action;
      }
    }
  }
  return result;
}

const _ukrainianAlphabet = 'абвгґдеєжзиіїйклмнопрстуфхцчшщьюя';

const _latinFolding = <String, String>{
  'à': 'a',
  'á': 'a',
  'â': 'a',
  'ã': 'a',
  'ä': 'a',
  'å': 'a',
  'ā': 'a',
  'ă': 'a',
  'ą': 'a',
  'æ': 'ae',
  'ç': 'c',
  'ć': 'c',
  'č': 'c',
  'ĉ': 'c',
  'ď': 'd',
  'đ': 'd',
  'ð': 'd',
  'è': 'e',
  'é': 'e',
  'ê': 'e',
  'ë': 'e',
  'ē': 'e',
  'ė': 'e',
  'ę': 'e',
  'ě': 'e',
  'ğ': 'g',
  'ģ': 'g',
  'ì': 'i',
  'í': 'i',
  'î': 'i',
  'ï': 'i',
  'ī': 'i',
  'į': 'i',
  'ı': 'i',
  'ķ': 'k',
  'ł': 'l',
  'ļ': 'l',
  'ľ': 'l',
  'ñ': 'n',
  'ń': 'n',
  'ň': 'n',
  'ņ': 'n',
  'ò': 'o',
  'ó': 'o',
  'ô': 'o',
  'õ': 'o',
  'ö': 'o',
  'ø': 'o',
  'ō': 'o',
  'ő': 'o',
  'œ': 'oe',
  'ŕ': 'r',
  'ř': 'r',
  'ś': 's',
  'š': 's',
  'ş': 's',
  'ș': 's',
  'ß': 'ss',
  'ť': 't',
  'ţ': 't',
  'ț': 't',
  'þ': 'th',
  'ù': 'u',
  'ú': 'u',
  'û': 'u',
  'ü': 'u',
  'ū': 'u',
  'ů': 'u',
  'ű': 'u',
  'ų': 'u',
  'ý': 'y',
  'ÿ': 'y',
  'ź': 'z',
  'ż': 'z',
  'ž': 'z',
};

/// Builds a sort key so that names order alphabetically for [languageCode].
///
/// Ukrainian follows the Ukrainian alphabet (`г ґ д`, `е є ж`, `и і ї й`);
/// Latin languages fold diacritics (`Ł→L`, `Ś→S`, `Ü→U`, `É→E`, `Ñ→N`).
String collationKey(String name, String languageCode) {
  final lower = name.toLowerCase();
  final buffer = StringBuffer();
  if (languageCode == 'uk') {
    for (final rune in lower.runes) {
      final char = String.fromCharCode(rune);
      final index = _ukrainianAlphabet.indexOf(char);
      if (index >= 0) {
        // Cyrillic Supplement block keeps the custom order above Latin/ASCII.
        buffer.writeCharCode(0x0500 + index);
      } else {
        buffer.write(_latinFolding[char] ?? char);
      }
    }
    return buffer.toString();
  }
  for (final rune in lower.runes) {
    final char = String.fromCharCode(rune);
    buffer.write(_latinFolding[char] ?? char);
  }
  return buffer.toString();
}

/// Language-aware, deterministic comparison of two display names.
int compareLocalizedNames(String a, String b, String languageCode) {
  final byKey = collationKey(
    a,
    languageCode,
  ).compareTo(collationKey(b, languageCode));
  if (byKey != 0) return byKey;
  return a.toLowerCase().compareTo(b.toLowerCase());
}
