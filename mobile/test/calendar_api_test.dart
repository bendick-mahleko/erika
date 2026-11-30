import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:mara/data/api/auth_api.dart';
import 'package:mara/data/api/calendar_api.dart';

/// MARA Release 1.1: the technician's calendar feed URL, opened as a webcal:// subscription.
void main() {
  test('renews the feed with the access token and turns the URL into webcal', () async {
    final api = CalendarFeedApi(
      MockClient((request) async {
        expect(request.method, 'PUT');
        expect(request.url.path, '/api/v1/mobile/calendar-feed');
        expect(request.headers['Authorization'], 'Bearer token');
        return http.Response('{"url":"https://erika.example/api/v1/public/calendar/abc"}', 200);
      }),
      'https://erika.example',
    );
    final url = await api.renew('token');
    expect(webcalUrl(url), 'webcal://erika.example/api/v1/public/calendar/abc');
  });

  test('a failure is an ApiProblem', () async {
    final api = CalendarFeedApi(
      MockClient((_) async => http.Response('{}', 403)),
      'https://erika.example',
    );
    expect(() => api.renew('token'), throwsA(isA<ApiProblem>()));
  });
}
