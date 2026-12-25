# Export format

The files written by the export screen: JSON Lines (JSONL), schema version 1. They are plaintext.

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

`messages` and `historicMessages` are always `null` in `REMOVED` events, and some keys are missing from
their `extras`, because Android strips images and other `Parcelable` extras from the notification it
hands over on removal. This does not mean the app sent no messages; look at the earlier `POSTED` event.

Example line (invented data):

```json
{"schemaVersion":1,"id":"3f0c6a52-8d7e-4b8a-9d2c-1a2b3c4d5e6f","type":"POSTED","capturedAt":1798021800007,"capturedAtIso":"2026-12-23T11:30:00.007+01:00","timezoneId":"Europe/Belgrade","utcOffsetSeconds":3600,"packageName":"com.example.bank","appLabel":"Example Bank","key":"0|com.example.bank|7|null|10123","notificationId":7,"tag":null,"groupKey":"0|com.example.bank|7|null|10123","group":null,"isGroupSummary":false,"channelId":"payments","flags":16,"category":"status","postTime":1798021800000,"postTimeIso":"2026-12-23T11:30:00.000+01:00","notificationWhen":1798021799000,"notificationWhenIso":"2026-12-23T11:29:59.000+01:00","removalReason":null,"template":"android.app.Notification$BigTextStyle","text":{"title":"Card *0000","titleBig":null,"text":"-10.00 EUR","bigText":"-10.00 EUR at Example Shop\nBalance: 90.00 EUR","subText":null,"summaryText":null,"infoText":null,"textLines":null,"tickerText":null,"conversationTitle":null,"messages":null,"historicMessages":null},"extras":[{"name":"android.appInfo","type":"android.content.pm.ApplicationInfo"},{"name":"android.bigText","type":"java.lang.String"},{"name":"android.reduced.images","type":"java.lang.Boolean"},{"name":"android.template","type":"java.lang.String"},{"name":"android.text","type":"java.lang.String"},{"name":"android.title","type":"java.lang.String"}],"comment":"Groceries, paid by card"}
```
