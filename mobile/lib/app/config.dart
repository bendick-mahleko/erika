/// Build-time configuration, set with `--dart-define`.
///
/// `MARA_API_BASE_URL`: the ERIKA server. The default reaches a server on the
/// developer's machine from the Android emulator (10.0.2.2 is the host).
/// iOS simulator: `--dart-define=MARA_API_BASE_URL=http://localhost:8080`.
///
/// `MARA_SENTRY_DSN`: GlitchTip project for crash reports (MARA Stage 9); empty switches them off.
/// `MARA_ENVIRONMENT`: `development`, `field-test` or `production`, shown in GlitchTip.
class AppConfig {
  AppConfig._();

  static const sentryDsn = String.fromEnvironment('MARA_SENTRY_DSN');

  /// The ERIKA web app (legal texts such as the employee information sheet); the API's address by
  /// default, as in production where both share a domain. `MARA_WEB_BASE_URL` overrides it.
  static const webBaseUrl = String.fromEnvironment('MARA_WEB_BASE_URL', defaultValue: apiBaseUrl);

  static const environment = String.fromEnvironment(
    'MARA_ENVIRONMENT',
    defaultValue: 'development',
  );

  static const apiBaseUrl = String.fromEnvironment(
    'MARA_API_BASE_URL',
    defaultValue: 'http://10.0.2.2:8080',
  );

  /// MASVS-NETWORK-1 (MARA Stage 11): a release build talks to the server over HTTPS only. The
  /// platforms already refuse cleartext in release (Android: cleartext only in the debug manifest;
  /// iOS: ATS allows plain HTTP to local addresses only), so this catches a wrong build setting
  /// before anything is sent.
  static void checkReleaseSettings({required bool release, String url = apiBaseUrl}) {
    if (release && !url.startsWith('https://')) {
      throw StateError('MARA_API_BASE_URL must use https:// in a release build');
    }
  }
}
