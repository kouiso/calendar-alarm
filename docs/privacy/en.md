# Privacy Policy

This is the privacy policy of Calendar Alarm ("the app"). [日本語版はこちら](index.md)

## 1. Information the app handles

The app handles the following information. All of it stays on your device.

- Calendar events on your device (including alarm reservations derived from events)
- App settings (ring style, volume, per-calendar preferences, and so on)
- Ringing history (records of alarms that rang, were stopped, or were missed)

## 2. Information sent off the device

The app sends only the following three kinds of information off your device:

1. The place name you enter in settings and the location text of events. These are sent for geocoding, and the returned coordinates are used to fetch the weather forecast (destination: Open-Meteo)
2. Only when you use Google sign-in on Android, the app queries the Google Calendar API for event types. The requested scope is read-only access to events
3. There is a feature that sends the body of shared or printed emails to OpenRouter, but **it is not used in the distributed version** (it only works in builds that include an AI key, and the distributed build contains no key)

## 3. Destinations and purposes

| Destination | Purpose |
|---|---|
| Open-Meteo | Geocoding and weather forecasts (to show the weather on the ringing screen) |
| Google (Google Calendar API) | Classifying event types (birthday, work location, out-of-office, etc.). Only when you link your account on Android |

The app has no server of its own. Nothing is sent anywhere other than the two destinations above.

## 4. What is not collected

The app does not collect any of the following:

- Advertising IDs
- Usage analytics
- Crash reports
- Location sensor values (such as GPS; only place names you type in are used)

No advertising, analytics, or crash-reporting SDKs are included. The app has no account system of its own.

## 5. Notifications from other apps (Android)

On Android, only when you grant "notification access", the app reads notifications from other apps and turns notifications that match your rules into alarms. Notification content is never sent off the device. Matching and scheduling happen entirely on the device.

## 6. Retention and deletion

- The app's information is stored on your device and is deleted when you uninstall the app
- On Android, settings and history may be included in the OS backup. You can delete backups in Google's settings (device Settings → Backup)

## 7. Miscellaneous

- The app is not directed at children
- Contact: [GitHub issues](https://github.com/kouiso/calendar-alarm/issues)
- Revised: 2026-12-13 (first version)
