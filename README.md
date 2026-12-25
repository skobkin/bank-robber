# Bank Robber

An Android app (8.0 / API 26 and newer) that aims to record your financial transactions for you, using
the notifications of your banking and payment apps, and to pass them on to the finance manager you use.

**It does not do that yet.** The groundwork is there, the automation is not:

| Part | State |
| --- | --- |
| Encrypted recording of notifications from apps you choose | works |
| Export of recorded notifications for offline analysis | works |
| Institutions, accounts, cards and currencies, maintained by hand | works |
| Configurable rules that parse and classify notifications | planned |
| Transactions: automatic, reviewed or entered by hand, including transfers between currencies | planned |
| Sending transactions to external systems, [Econumo](https://econumo.com) first | planned |

Until the rules exist, the app is useful for collecting real notification samples to base them on.
Nothing leaves the phone unless you export it: the app requests no system permissions, not even
`INTERNET`.

## Build and install

You need JDK 17 or newer, the Android SDK with platform 37.2 and build-tools 36.0.0, and a
`local.properties` in the project root with `sdk.dir=/path/to/Android/Sdk`.

```sh
./gradlew assembleDebug       # build the APK
./gradlew testDebugUnitTest   # JVM unit tests
./gradlew lintDebug           # Android lint
adb install -r app/build/outputs/apk/debug/app-debug.apk   # install or update, keeps the data
```

- **Do not uninstall to update.** Uninstalling, or clearing the app's storage in the Android settings,
  deletes all data. Export your events before an update to be safe.
- **Keep `~/.android/debug.keystore`.** An APK signed with another key cannot update the installed app.
- **To go back to an older version**, use `adb install -r -d` with its APK. Version 0.1.0 keeps the data
  and ignores institutions and accounts.

The application ID is `in.skobk.bankrobber`.

### Device tests

```sh
ANDROID_SERIAL=emulator-5554 ./gradlew connectedDeviceTestAndroidTest
```

**Use an emulator or a spare device, not the phone you collect on.** Without `ANDROID_SERIAL` the tests
run on every connected device. They use a separate application ID, `in.skobk.bankrobber.devicetest`,
which Gradle uninstalls afterwards; the collecting app and its data are not touched.

## Use

### Collect notifications

1. **Grant notification access** with the button on the dashboard. If Android 13 or newer refuses with
   "Restricted setting", open Settings > Apps > Bank Robber, choose
   [Allow restricted settings](https://support.google.com/android/answer/12623953) in the three-dot
   menu and try again.
2. **Select the apps** to monitor. None is selected initially.
3. **Turn collection on** with the switch on the dashboard.

If the dashboard shows the listener as not connected although access is granted, turn notification
access off and on again, or reboot. In the history you can comment on events, for example with what the
transaction really was, and delete them.

### Describe your finances

Under "Institutions and accounts", add an institution (a bank, wallet or anything else), then an account
with its currency, then the institution's notification apps. Cards, aliases and notes are optional. Of a
card number only the last four digits can be stored.

This catalog is independent of collection: linking an app does not start recording it. Nothing is
matched against the catalog yet, and **it cannot be exported yet**. See
[docs/finance.md](docs/finance.md) for its rules and storage.

### Export

Choose the events, untick what you do not want in the file and pick a destination. **The file is
plaintext** and can contain financial data and one-time codes, so mind folders that sync to a cloud
and delete copies you no longer need. Records that cannot be decrypted are left out and counted. The
format is JSON Lines, described in [docs/export.md](docs/export.md).

## Limitations of notification access

- Android 15 and newer
  [hides the content of notifications in which it detects a one-time code](https://developer.android.com/about/versions/15/behavior-changes-all).
  The app does not try to get around it.
- Notifications are missed while the listener is disconnected, after a reboot until the first unlock,
  while storage is full, and if the process is killed in the moment of saving. An update kills it too.
  After a force stop, open the app again and check the dashboard.
- Some vendors' battery management stops background apps. If events go missing, set the app's battery
  usage to unrestricted.
- It does not work [from a work profile](https://developer.android.com/reference/android/service/notification/NotificationListenerService),
  nor on low-RAM devices with Android 10 or older.
- Every update of a notification is recorded as an event of its own. Removal events lack messages and
  some extras, because Android strips them.

## Data and security

- Events with their comments, and the financial catalog, are encrypted with AES-GCM in two separate
  databases, each with its own non-exportable Android Keystore key. Clearing or losing one does not
  affect the other.
- **Not encrypted**, but private to the app: the collection switch, the selected package names, and
  failure counters. They contain no notification content.
- Data is excluded from backup and device transfer. Exported events are the only copy you can keep.
- **If a key is lost, its data is unreadable for good.** The app reports it and never replaces a key
  while it still protects data; you decide when to erase the data and start over. Damaged records in
  the catalog make it read-only.
- This is a debug build: anyone with ADB access to the phone can read the app's data. Keep USB
  debugging off when you do not need it.
