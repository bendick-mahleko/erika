import 'dart:convert';

import 'package:http/http.dart' as http;

import '../../app/version.dart';
import 'auth_api.dart';

/// The technician's calendar feed (api/mobile.yaml `PUT /mobile/calendar-feed`, MARA Release 1.1).
abstract interface class CalendarFeedTransport {
  /// A new feed URL; the old one stops working.
  Future<String> renew(String accessToken);
}

class CalendarFeedApi implements CalendarFeedTransport {
  CalendarFeedApi(this._client, this._baseUrl);

  final http.Client _client;
  final String _baseUrl;

  @override
  Future<String> renew(String accessToken) async {
    final http.Response response;
    try {
      response = await _client.put(
        Uri.parse('$_baseUrl/api/v1/mobile/calendar-feed'),
        headers: {
          'Accept': 'application/json',
          'X-App-Version': appVersion,
          'Authorization': 'Bearer $accessToken',
        },
      );
    } on Object {
      throw const ApiProblem(0, 'NETWORK');
    }
    if (response.statusCode != 200) {
      throw ApiProblem(response.statusCode, 'HTTP_${response.statusCode}');
    }
    return (jsonDecode(response.body) as Map<String, dynamic>)['url'] as String;
  }
}

/// Calendar apps subscribe to `webcal://` links; the feed itself is served over HTTPS.
String webcalUrl(String url) => url.replaceFirst(RegExp('^https?://'), 'webcal://');
