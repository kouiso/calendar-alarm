# Privacy Policy

This is the privacy policy of Calendar Alarm ("the app"). [日本語版はこちら](index.md)

## 1. Information the app handles

The app handles the following information. All of it stays on your device.

- Calendar events on your device (including alarm reservations derived from events)
- App settings (ring style, volume, per-calendar preferences, and so on)
- Ringing history (records of alarms that rang, were stopped, or were missed)

## 2. Information sent off the device

The app sends only the following three kinds of information off your device:

1. Only when you use Google sign-in on Android, the app queries the Google Calendar API for event types. The requested scope is read-only access to events
2. There is a feature that sends the body of shared or printed emails to OpenRouter, but **it is not used in the distributed version** (it only works in builds that include an AI key, and the distributed build contains no key)
3. On Android, when the app crashes or catches an internal error, a report (the error and where it happened, the app state at that moment, device manufacturer and model, OS and app versions) is sent to Google Firebase Crashlytics. To count how many installations are affected, an ID created for each installation (it does not identify you or your device) and app start information (session start and network type) are sent as well. Event contents, names, and email addresses are not sent. The iOS version sends no such reports

## 3. Destinations and purposes

| Destination | Purpose |
|---|---|
| Google (Google Calendar API) | Classifying event types (birthday, work location, out-of-office, etc.). Only when you link your account on Android |
| Google (Firebase Crashlytics) | Finding and fixing bugs. Android only |

The app has no server of its own. Nothing is sent anywhere other than the destinations in the table above.

## 4. What is not collected

The app does not collect any of the following:

- Advertising IDs
- Usage analytics
- Location sensor values (such as GPS)

No advertising or analytics SDKs are included (crash reports are sent on Android only, as described in item 3 of section 2). The app has no account system of its own.

## 5. How Google user data is handled (Google sign-in on Android)

- From the Google Calendar API, the app receives only the event identifier (iCalUID) and the event type (eventType). It does not receive event titles, times, locations, or attendees
- This information is used only to decide whether an event should ring, and it stays on your device. It is not sent off the device, shared with third parties, or used for advertising
- The email address of the linked Google account is used only on the device to tell which account an event belongs to
- The app's use and transfer to any other app of information received from Google APIs will adhere to the [Google API Services User Data Policy](https://developers.google.com/terms/api-services-user-data-policy), including the Limited Use requirements
- You can revoke access in your Google Account settings (third-party access). Uninstalling the app also deletes the information stored on the device

## 6. Notifications from other apps (Android)

On Android, only when you grant "notification access", the app reads notifications from other apps and turns notifications that match your rules into alarms. Notification content is never sent off the device. Matching and scheduling happen entirely on the device.

## 7. Retention and deletion

- The app's information is stored on your device and is deleted when you uninstall the app
- On Android, settings and history may be included in the OS backup. You can delete backups in Google's settings (device Settings → Backup)

## 8. Miscellaneous

- The app is not directed at children
- Contact: [GitHub issues](https://github.com/kouiso/calendar-alarm/issues)
- Revised: 2026-12-31 (added the installation ID and app start information sent with crash reports), 2026-12-13 (first version)
