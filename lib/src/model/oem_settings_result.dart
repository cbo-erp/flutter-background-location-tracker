import 'package:flutter/foundation.dart';

@immutable
class OemSettingsResult {
  final bool opened;
  final String manufacturer;
  final String? componentOpened;
  final bool usedFallback;
  final bool acknowledged;

  const OemSettingsResult({
    required this.opened,
    required this.manufacturer,
    required this.usedFallback,
    required this.acknowledged,
    this.componentOpened,
  });

  factory OemSettingsResult.unsupported({String manufacturer = 'unknown'}) =>
      OemSettingsResult(
        opened: false,
        manufacturer: manufacturer,
        usedFallback: false,
        acknowledged: false,
      );

  factory OemSettingsResult.fromMap(Map<Object?, Object?> map) =>
      OemSettingsResult(
        opened: map['opened'] == true,
        manufacturer: map['manufacturer'] as String? ?? 'unknown',
        componentOpened: map['component_opened'] as String?,
        usedFallback: map['used_fallback'] == true,
        acknowledged: map['acknowledged'] == true,
      );

  Map<String, dynamic> toMap() => <String, dynamic>{
        'opened': opened,
        'manufacturer': manufacturer,
        'component_opened': componentOpened,
        'used_fallback': usedFallback,
        'acknowledged': acknowledged,
      };

  @override
  bool operator ==(Object other) {
    if (identical(this, other)) return true;
    return other is OemSettingsResult &&
        other.opened == opened &&
        other.manufacturer == manufacturer &&
        other.componentOpened == componentOpened &&
        other.usedFallback == usedFallback &&
        other.acknowledged == acknowledged;
  }

  @override
  int get hashCode => Object.hash(
        opened,
        manufacturer,
        componentOpened,
        usedFallback,
        acknowledged,
      );
}
