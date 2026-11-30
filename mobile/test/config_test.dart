import 'package:flutter_test/flutter_test.dart';
import 'package:mara/app/config.dart';

/// MASVS-NETWORK-1 (MARA Stage 11): release builds refuse a server address without HTTPS.
void main() {
  test('a release build needs https, a debug build may use the emulator host', () {
    expect(
      () => AppConfig.checkReleaseSettings(release: true, url: 'http://10.0.2.2:8080'),
      throwsStateError,
    );
    AppConfig.checkReleaseSettings(release: true, url: 'https://erika.example');
    AppConfig.checkReleaseSettings(release: false, url: 'http://10.0.2.2:8080');
  });
}
