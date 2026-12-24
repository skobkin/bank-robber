# Bank Robber

A small Android app (Android 8.0 / API 26 and newer) that records the notifications of apps you
choose, encrypted on the phone, and exports them as JSON Lines (JSONL). It is meant for collecting
real banking notification samples. You can also describe your institutions, accounts and cards in it,
which later versions will need to make sense of those notifications. It does not parse, classify,
deduplicate or upload anything, and it requests no system permissions (no `INTERNET`).

## Build

You need:

- JDK 17 or newer to run Gradle (verified with JDK 27)
- Android SDK with platform 37.2 and build-tools 36.0.0
- `local.properties` in the project root pointing at the SDK: `sdk.dir=/path/to/Android/Sdk`

```sh
./gradlew assembleDebug       # build the APK
./gradlew testDebugUnitTest   # JVM unit tests
./gradlew lintDebug           # Android lint
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

### Device tests

**Use an emulator or a spare device, not the phone you collect on.**

```sh
./gradlew connectedDeviceTestAndroidTest
```

The tests run against a separate `deviceTest` build with the application ID
`in.skobk.bankrobber.devicetest`, which Gradle uninstalls when the run ends. The separate ID keeps
that uninstall, and the tests' data, away from the collecting app (`in.skobk.bankrobber`): its
events, key, settings and notification access stay. It does not isolate anything else on the device.
The command runs on every connected device; set `ANDROID_SERIAL` to choose one.

## Install

Enable USB debugging on the phone, connect it, then:

```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

**Updating from 0.1.0** with this command keeps all events, comments and settings. Nothing has to be
exported or cleared first, although an export beforehand is a sensible precaution. The export format
is unchanged. Do not uninstall the old version: that deletes its data. To go back, install the APK of
0.1.0 with `adb install -r -d`; without `-d` an older version is refused. That keeps the data as well,
and 0.1.0 ignores the catalog.

Application ID: `in.skobk.bankrobber`. Launcher activity: `skobkin.bankrobber.MainActivity`.
Notification listener: `skobkin.bankrobber.capture.NotificationCollectorService`.

## Set up collection

1. **Grant notification access.** Use the button on the dashboard, or find "Notification access" /
   "Device & app notifications" in the system settings (the name varies), and enable Bank Robber.
   On Android 13 and newer, a sideloaded app may be refused with a "Restricted setting" message. In
   that case open Settings > Apps > Bank Robber, tap the "More" (three dots) menu, choose
   [Allow restricted settings](https://support.google.com/android/answer/12623953), and grant access
   again.
2. **Select apps.** Open the app selection screen and tick the apps to monitor. You can search by
   name or package, or add a package name by hand. Nothing is selected initially.
3. **Turn collection on** with the switch on the dashboard. It is off initially.

The dashboard shows access, listener connection, the switch and the last recorded event separately.
If access is granted but the listener stays not connected, turn notification access off and on again;
reboot the phone as a last resort. Only the system can bind the listener, so the app cannot reliably
force it.

Only notifications delivered while all three are in place are recorded. The history screen lists
them; you can add a comment to an event (for example what the transaction really was), delete single
events, or clear everything.

## Export

On the export screen choose all events, events of chosen apps, or the current history filter. Review
the list, untick anything you do not want in the file, confirm the warning and pick a destination in
the system file picker. Records that cannot be decrypted are kept in storage but not exported; the
app shows how many there are.

**The exported file is plaintext** and can contain financial information, personal data and one-time
codes. Choose the destination with care (a folder synced to a cloud service will upload it) and
delete copies you no longer need. The app never shares or uploads the file itself.

## Institutions, accounts and cards

"Institutions and accounts" on the dashboard leads to a catalog that you maintain by hand. Collection
does not depend on it, and nothing in it changes what is collected or exported.

A basic setup takes three steps:

1. **Add an institution.** Only a name is needed. It can be a bank, wallet, exchange or anything else.
2. **Add an account** to it: a name and a currency from the built-in ISO 4217 list. For another one,
   such as `BTC` or `USDT`, choose to add a custom currency there.
3. **Choose its notification apps**, if it has any.

Everything else is optional:

- **Cards** can be linked to any accounts of the same institution, also in different currencies. A
  link says that the card may use the account, not that it did. Of the number, only the last four
  digits can be stored.
- **Aliases** are other texts under which an account or card appears in notifications, for example
  `*1234`. They are kept exactly as typed. Nothing is matched against them yet.
- **Notes** are for you.

These are different things: a *source app* is where notifications come from, an *institution* is whom
you deal with, an *account* holds one currency there, a *card* pays from accounts, and an *alias* is
only another text for an account or card. One app can belong to several institutions and the other way
round.

Linking an app does not start collecting its notifications, and unlinking does not stop it. That is
still decided by the app selection and the switch on the dashboard; an institution shows when a linked
app is not being collected.

Institutions, accounts and cards can be archived, which hides them until you show or restore them.
Something that is still in use cannot be deleted: the app names what has to go first. The complete
rules, the storage and the reasons are in [docs/finance.md](docs/finance.md).

**There is no export of this catalog yet.** It exists only on the phone.

## JSONL schema (version 1)

UTF-8 without BOM, one JSON object per line, each line ending in `\n`. Events are ordered by
`capturedAt`, and by recording order when that is equal. Every field below is present in every
object; a missing value is `null`, which differs from an empty string `""`. Text is exported as
Android exposed it.

`U+0085`, `U+2028` and `U+2029` are written as `\uXXXX` escapes so that line splitters such as
Python's `str.splitlines()` keep each record on one line. An unpaired surrogate (for example half of
a truncated emoji) is escaped the same way; some strict JSON parsers reject it, and `jq` stops at
that line.

| Field | Type | Meaning |
| --- | --- | --- |
| `schemaVersion` | int | `1` |
| `id` | string | UUID of this event |
| `type` | string | `POSTED` or `REMOVED` |
| `capturedAt` | int | When the app received the callback, epoch ms |
| `capturedAtIso` | string? | The same in ISO 8601 with milliseconds and the capture-time UTC offset |
| `timezoneId` | string | Device time zone at capture |
| `utcOffsetSeconds` | int | UTC offset at capture |
| `packageName` | string | Source app |
| `appLabel` | string? | Source app name; `null` when its metadata is not visible to Bank Robber, for example an app installed only in a work profile |
| `key` | string | `StatusBarNotification` key; repeats across updates of one notification |
| `notificationId` | int | Notification ID |
| `tag` | string? | Notification tag |
| `groupKey` | string? | `StatusBarNotification.getGroupKey()` |
| `group` | string? | `Notification.getGroup()` |
| `isGroupSummary` | bool | Whether it is a group summary |
| `channelId` | string? | Notification channel ID |
| `flags` | int | `Notification.flags` bit mask |
| `category` | string? | Notification category |
| `postTime` | int | `StatusBarNotification.getPostTime()`, epoch ms |
| `postTimeIso` | string? | ISO 8601 form of `postTime`, with the capture-time offset |
| `notificationWhen` | int | `Notification.when`, epoch ms. If the source app sets no time, Android uses the moment the notification was created, so a value close to `postTime` may not come from the app. `0` only if the app set that |
| `notificationWhenIso` | string? | ISO 8601 form with the capture-time offset, `null` when `notificationWhen` is `0` |
| `removalReason` | object? | `{code, name}`; `name` is the `REASON_*` constant without the prefix, or `UNKNOWN`. `null` for posted events |
| `template` | string? | Notification style class (`android.template`) |
| `text` | object | See below |
| `extras` | array | `{name, type}` for every key in the notification extras. Values are not included; see below for `unreadable` |
| `comment` | string? | Your comment; `null` if there is none or it cannot be decrypted |

An ISO field is also `null` if it cannot be formatted: a year outside 0000-9999, or a UTC offset
beyond 18 hours. The numeric fields are exported unchanged.

An entry in `extras` with type `unreadable` is a value that could not be read. The entry
`{"name":"","type":"unreadable"}` means the extras could not be read as a whole, so `null` text fields
in that event do not show that the source sent nothing; on Android 12L and older some entries may
still be listed next to it.

Fields of `text`:

| Field | Type | Source |
| --- | --- | --- |
| `title`, `titleBig` | string? | `EXTRA_TITLE`, `EXTRA_TITLE_BIG` |
| `text`, `bigText` | string? | `EXTRA_TEXT`, `EXTRA_BIG_TEXT` |
| `subText`, `summaryText`, `infoText` | string? | `EXTRA_SUB_TEXT`, `EXTRA_SUMMARY_TEXT`, `EXTRA_INFO_TEXT` |
| `textLines` | array of string? | `EXTRA_TEXT_LINES`, in order |
| `tickerText` | string? | `Notification.tickerText` |
| `conversationTitle` | string? | `EXTRA_CONVERSATION_TITLE` |
| `messages`, `historicMessages` | array? | MessagingStyle messages in order: `{text, timestamp, sender}`, `timestamp` in epoch ms |

Example line (invented data):

```json
{"schemaVersion":1,"id":"3f0c6a52-8d7e-4b8a-9d2c-1a2b3c4d5e6f","type":"POSTED","capturedAt":1798021800007,"capturedAtIso":"2026-12-23T11:30:00.007+01:00","timezoneId":"Europe/Belgrade","utcOffsetSeconds":3600,"packageName":"com.example.bank","appLabel":"Example Bank","key":"0|com.example.bank|7|null|10123","notificationId":7,"tag":null,"groupKey":"0|com.example.bank|7|null|10123","group":null,"isGroupSummary":false,"channelId":"payments","flags":16,"category":"status","postTime":1798021800000,"postTimeIso":"2026-12-23T11:30:00.000+01:00","notificationWhen":1798021799000,"notificationWhenIso":"2026-12-23T11:29:59.000+01:00","removalReason":null,"template":"android.app.Notification$BigTextStyle","text":{"title":"Card *0000","titleBig":null,"text":"-10.00 EUR","bigText":"-10.00 EUR at Example Shop\nBalance: 90.00 EUR","subText":null,"summaryText":null,"infoText":null,"textLines":null,"tickerText":null,"conversationTitle":null,"messages":null,"historicMessages":null},"extras":[{"name":"android.title","type":"java.lang.String"},{"name":"android.text","type":"java.lang.String"}],"comment":"Groceries, paid by card"}
```

## Known platform restrictions

- **Redacted content.** Android 15 and newer
  [hides the content of notifications in which it detects a one-time code](https://developer.android.com/about/versions/15/behavior-changes-all)
  from ordinary notification listeners such as this app. You get what the system delivers; the app
  does not try to get around it.
- **After a reboot**, nothing is collected until the phone has been unlocked once
  ([Direct Boot](https://developer.android.com/privacy-and-security/direct-boot)).
- **Gaps are not filled.** Notifications posted while the listener is disconnected are missed; the
  app does not read the notifications already on screen when it reconnects.
- **Killed while writing.** An event is saved within moments of its callback. If the process is killed
  in between (also by `adb install -r`), that event is lost without a trace.
- **Full storage.** Events that arrive while there is no free space are lost. The dashboard counts
  them, but if the app or the phone restarts before there is space again, that count is lost too.
- **Force stop** puts the app in the stopped state; open it again and check the dashboard. If the
  listener stays not connected, toggle notification access or reboot (see Set up collection).
- **Battery management** on some vendors' phones can stop background apps. If events go missing,
  exempt the app from battery optimisation (set its battery usage to unrestricted) and check the
  dashboard from time to time. If the listener shows as not connected, toggle notification access or
  reboot.
- **Work profile and low-RAM devices.** Android
  [ignores listeners installed in a work profile](https://developer.android.com/reference/android/service/notification/NotificationListenerService),
  a device administrator may hide work-profile notifications, and low-RAM devices on Android 10 and
  older cannot grant notification access.
- **Removal events** carry a "light" copy of the notification. Android strips images and other
  `Parcelable` extras from it, so `text.messages` and `text.historicMessages` are always `null` on
  `REMOVED` events and the stripped keys are missing from `extras`. This does not mean the app sent no
  messages; look at the earlier `POSTED` event.
- **Repeated events** are expected. Apps often update one notification several times, and every
  callback is recorded separately.

## Storage and encryption

- Events are stored in `events.db` in the app's no-backup directory. Each captured event and each
  comment is encrypted with AES-GCM using a non-exportable Android Keystore key.
- A comment that cannot be decrypted is shown and exported as `null`; its event is kept.
- Institutions, accounts, cards and currencies are stored in `finance.db` with a Keystore key of their
  own, separate from the events. "Clear all" in the history does not touch them, and a failure of one
  storage does not affect the other. Names, notes, aliases, digits, currencies and linked apps are
  encrypted. Without the key it is still visible how many entries there are and which random IDs belong
  together.
- `settings.json` (the collection switch and the list of selected package names) and `issues.json`
  (failure counters with timestamps and exception class names) are **not encrypted**. They are
  in app-private storage and contain no notification content.
- The app's data is excluded from backup and device-to-device transfer. It cannot be moved to
  another phone except by exporting.
- Encryption protects the stored files, not a running app. This is a debug build, so someone with
  ADB access to your phone can act as the app and read its data. Keep USB debugging off when you do
  not need it.

## Uninstalling and lost keys

Export anything you want to keep first.

- **Uninstalling or clearing the app's data** permanently deletes all events, comments and settings, and
  the catalog of institutions and accounts, which cannot be exported.
  Device tests uninstall only `in.skobk.bankrobber.devicetest`, not the collecting app.
- **Losing the Keystore key** makes the stored events unreadable for good. The app reports this,
  stops recording and does not create a new key over old data. "Clear all" deletes the old records
  and lets collection start again. The catalog has its own key: if that is lost or cannot be used, or
  the catalog cannot be opened or read, the app offers to try again or to erase the financial data,
  which leaves the events alone.
- **Damaged records in the catalog** make it read-only. The app says how many records it cannot read
  and changes nothing. The only ways on are to try again or to erase the financial data.
- **Changing the debug signing key** (another computer, or a deleted `~/.android/debug.keystore`)
  makes `adb install -r` fail on the signature mismatch. Installing then requires uninstalling,
  which deletes the data. Keep that keystore if you want to update in place.
