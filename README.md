# Bank Robber

An Android app (8.0 / API 26 and newer) that aims to record your financial transactions for you, using
the notifications of your banking and payment apps, and to pass them on to the finance manager you use.

**It does part of that.** Rules you write can read a notification, and if you turn it on, the app
prepares transactions from new notifications for you to review. Nothing is approved or passed on
without you:

| Part | State |
| --- | --- |
| Encrypted recording of notifications from apps you choose | works |
| Export of recorded notifications for offline analysis | works |
| Institutions, accounts, cards and currencies, maintained by hand | works |
| Transactions entered by hand and reviewed, including transfers between currencies | works |
| Rules you write that read a notification and fill in a transaction, when you ask | works |
| Transactions prepared for review from new notifications, off until you turn it on | works |
| Sending transactions to external systems, [Econumo](https://econumo.com) first | planned |

The app is useful for keeping transactions by hand or with rules, and for collecting real notification
samples to base the rules on.
Nothing leaves the phone unless you export it: the app requests no system permissions, not even
`INTERNET`.

Version 0.5.0 adds [background processing](docs/processing.md).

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
  deletes all data. Export your notifications before an update to be safe.
- **Keep `~/.android/debug.keystore`.** An APK signed with another key cannot update the installed app.
- **Upgrading to 0.5.0** needs no export first. The database of the financial data, `finance.db`, is
  upgraded the first time the dashboard is shown, also if you never turn processing on. The upgrade only
  adds tables, but **0.4.0 cannot open the database afterwards**. Processing is off after the upgrade.
- **To go back to an older version**, use `adb install -r -d` with its APK. Version 0.4.0 cannot open
  the financial data of 0.5.0, 0.3.0 cannot open that of 0.4.0 or later, and 0.2.0 cannot open that of
  0.3.0 or later: they say that the data cannot be read and offer "Erase financial data". **Do not erase it.** Installing the newer version
  again brings everything back. Recorded notifications work in the older versions as before. Version
  0.1.0 keeps the data and ignores the financial part. If processing was on, what was recorded while an
  older version was installed is prepared after you return to 0.5.0.

The application ID is `in.skobk.bankrobber`. "About" on the dashboard names the libraries in the app and
shows their licences.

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
access off and on again, or reboot. In the history you can comment on notifications, for example with what
the transaction really was, and delete them.

### Describe your finances

Under "Institutions and accounts", add an institution (a bank, wallet or anything else), then an account
with its currency, then the institution's notification apps. Cards, aliases and notes are optional. Of a
card number only the last four digits can be stored.

This catalog is independent of collection: linking an app does not start recording it. A linked app
moves its institution to the top when you pick an account for a transaction from its notification, and
rules of an institution work only for its linked apps. With background processing on, linking an app
also decides whether its new notifications are prepared. The catalog **cannot be exported yet**.
See [docs/finance.md](docs/finance.md) for its rules and storage.

### Record transactions

Add one under "Transactions" on the dashboard, or with "Create transaction" on a notification in the
history, which fills in the time and links the notification. Save it as a draft or send it to review,
and approve it once nothing is missing. Two transactions can be merged into a transfer, which cannot be
undone, or related as fee, refund or reversal. The list can be searched and filtered; with thousands
of transactions a search or a merge may take seconds on a phone, which was not measured on one.
**Transactions cannot be exported yet.**

### Read notifications with rules

Open a notification in the history, tap "Check with rules", then "New rule for this app". A rule says
which notifications it applies to and where the amount, shop and account are. After that, "Check with
rules" shows what it reads, and "Create transaction with these values" opens the editor.
See [docs/rules.md](docs/rules.md). **Rules cannot be exported.**

### Prepare transactions in the background

Open "Background processing" on the dashboard and choose "Prepare for review", as the default or for
single institutions. From then on a new notification that your rules read completely and without doubt
becomes a transaction in "Needs review"; an unclear one waits there for your decision. Older
notifications are not touched. See [docs/processing.md](docs/processing.md).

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
- Recording and background processing run when Android lets them: it connects the notification listener
  and runs the app's one background job. After a force stop nothing happens until you open the app. See
  [when it runs](docs/processing.md#when-it-runs).
- It does not work [from a work profile](https://developer.android.com/reference/android/service/notification/NotificationListenerService),
  nor on low-RAM devices with Android 10 or older.
- Every update of a notification is recorded as an event of its own. Removal events lack messages and
  some extras, because Android strips them.

## Data and security

- Recorded notifications with their comments, and the financial data (catalog, transactions and rules), are
  encrypted with AES-GCM in two separate databases, each with its own non-exportable Android Keystore
  key. Clearing or losing one does not affect the other: transactions stay when their notifications
  are deleted, without the source text.
- To sort, filter and link, some things are **not encrypted**: among others the time and review state
  of a transaction, the random IDs of its accounts, and which transactions rest on which notifications
  or belong together, and how many notifications were processed and in which state they are.
  [What that reveals](docs/finance.md#what-the-clear-columns-reveal).
- Until you save or leave the screen, also while the app is in the background, Android holds your input
  in plain text, so that it survives the end of the process: comments, the forms of the finances, the
  rule being edited and search texts, and with the transaction editor also the stored transaction
  behind it. The app does not write it to disk.
- **Also not encrypted**, but private to the app: the collection switch, the selected package names, and
  failure counters. They contain no notification content.
- Background processing adds no permission and no network access. It stays on the phone.
- Data is excluded from backup and device transfer. Exported notifications are the only copy you can keep.
- **If a key is lost, its data is unreadable for good.** The app reports it and never replaces a key
  while it still protects data; you decide when to erase the data and start over. Damaged records in
  the catalog make it and the transactions read-only; a damaged transaction affects only itself. A
  damaged rule [stops the checks](docs/rules.md#switched-off-broken-and-unreadable-rules) it could
  belong to until you delete it.
- If the financial storage cannot be written for good, the app offers no erase. The only way out is
  "Clear storage" in the Android settings, which deletes the recorded notifications too.
- This is a debug build: anyone with ADB access to the phone can read the app's data. Keep USB
  debugging off when you do not need it.
