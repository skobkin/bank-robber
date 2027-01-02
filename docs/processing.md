# Background processing

Background processing reads new recorded notifications with your [rules](rules.md) and prepares what it
can, so that you only have to check it. It is **off** after installation and after an upgrade.

It prepares, and you decide:

- A notification that the rules read completely, with nothing that raises a doubt, becomes one
  transaction in **Needs review**. One that is unclear becomes an item under **Waiting for your
  decision**, without a transaction.
- It never approves, edits, merges or relates transactions, never pairs two of them into a transfer, and
  never exports or sends anything.
- It works only on what was recorded after you turned it on. It does not change recorded notifications,
  their comments, or what is collected.

## Turn it on

Open **Background processing** on the dashboard, or from an institution's screen. An institution needs a
[linked app](finance.md#source-apps-and-collection) whose notifications are collected, and rules for it.

| Setting | What it does |
| --- | --- |
| **Default** | **Off** or **Prepare for review**, for every institution that does not say otherwise. Also for one that you add later. |
| Each institution | **Inherit the default**, **Off** or **Prepare for review**. "Now:" says what that comes to. |
| **Pause all** | Stops all institutions without changing their settings. |

An archived institution is off. One without a linked app prepares nothing.

**What counts as new** is the order in which notifications were recorded, not the time they show.
Recorded before you turned it on: never prepared. The same goes for linking an app to an institution
that is on, or restoring an archived one: only what is recorded from then on. While a change is being
made, the screen says **Starting** or **Off, checking the last notifications**. Turning something on is
refused while the notification history cannot be read; turning off and pausing still work.

Notifications of **a shared app**, linked to several institutions, are looked at if one of them is on.
What matters is which institution the rules match. If that one was off when the notification was
recorded, nothing is prepared, also if you turn it on later. If rules of two institutions recognize it,
you are asked.

### After Off or Pause all

Turning off or pausing changes nothing that exists already. Items that wait for your decision stay.
Notifications recorded while it was on and not decided yet are kept as **Waiting**. After you turn it on
again, new notifications are prepared by themselves, but the waiting ones continue only when you press
**Process pending now**, or **Try again** under **Problems**. That tries all problems and does what
**Process pending now** does as well. What was recorded while it was off or paused is not prepared.

The same is needed after you unlink an app and link it again, or archive and restore an institution.
**Process pending now** also ends what belongs to an app that is no longer linked: link the app or restore the
institution first if you want to keep it.

## What becomes of a notification

The screen of a notification says what became of it, under **Background processing**. Nothing is said for
one that processing did not look at.

| Outcome | Where you see it | Ways out |
| --- | --- | --- |
| Prepared | **Transactions**, **Needs review**, marked "Prepared from a notification" | Check it and **Approve**, **Ignore**, edit or delete it. A deleted one is not prepared again. |
| Waiting for your decision | **Transactions**, **Needs review**, above the transactions | See [Items to decide](#items-to-decide). |
| Not recognized | **Not recognized** on the processing screen | Open it to check it and save a transaction by hand, or delete the notification. A new or changed rule is **not** applied to it by itself. |
| Problem | **Problems** | Fix the cause (**Open the rule**, **Open the rules**), then **Try again**, which tries all of them and also does what **Process pending now** does. Or **Mark as handled**. |
| Waiting | **Waiting**, which says what it waits for | **Process pending now**, after turning on what it names, or **Leave for manual use**. |
| Recorded around a switch | **Recorded around a switch** | Open one and create, link or dismiss, or **Leave all for manual use**. |
| Nothing | Only on the notification | Ignored by a rule, a removed notification, a group summary, its institution was off, or its app was no longer linked when you pressed **Process pending now**. |

**Recorded around a switch** means that it is not certain whether processing was on when the
notification was recorded: a setting or link was just being changed, or the settings were reset.

Saving a transaction from a notification by hand, or linking it to one, settles it in every case.

The dashboard's **Transactions** button says how many items and transactions are to review. The
**Background processing** row there says the most pressing of: stopped, not readable, problems, paused,
starting, waiting, preparing, off.

## Items to decide

An item opens the check of the notification: why it waits, what your rules read **now**, and the
transactions it may belong to. Going back keeps the item, and so do **New rule for this app** and
**Edit rule**. A changed rule does not settle an item by itself.

| Why | When | Example |
| --- | --- | --- |
| Something is missing or unclear | The rules [ask for a check](rules.md#what-the-result-means), or the result could not be saved as it was read | A transfer from Demo Bank with no source account: "Still missing: From account" |
| **May update an earlier notification** | The same app posted again under the same notification key, by which Android tells notifications apart, with the same timestamp, and the earlier one was not removed in between, whatever changed in the text, unless the earlier one was ignored or not recognized | "Pay 250 ₽ at DEMO CAFE" posted again as "Pay 300 ₽ at DEMO CAFE" |
| **May be a transfer that is already recorded** | A transfer read completely, and another transfer, or a transaction without a type, within 10 minutes with at least one account that both know on the same side, no account that differs, and the same amount and currency on one side | The second bank reports the transfer 90 seconds after the first |

What you can do:

- **Create transaction with these values** (**Create separately** if something may be the same
  operation) opens the editor. The item is settled when you save, as a draft too.
- **Link as evidence**, or **Link to an existing one**, links the notifications to a transaction and
  changes none of its values.
- **Enter by hand**, or **Dismiss**, which closes the item without a transaction.

Updates of one notification make one item that lists them oldest first, with changed lines marked.
Linking and dismissing act on all open ones; if one was settled or another arrived since the item was shown,
nothing is done and the item is shown again. Creating acts on one, the newest unless you choose with
**Create from this one**, and the others stay.

If you save a new transaction from a notification that got a transaction in the meantime, the editor asks
first; see [finance.md](finance.md#notifications-as-evidence).

## When it runs

While the app's process runs, a new notification is handled at once. Android may stop that process at
any time. As a safety net the app keeps one background job, which starts it again no sooner than a minute
later. The job carries no data, is not periodic and asks for no permission.

| Situation | What happens |
| --- | --- |
| App closed or swiped away, listener connected | Prepared as usual. |
| Process killed | Goes on when Android starts the process again, for the listener or for the job. |
| Temporary key or disk error | Tried again, see below. |
| Force stop | Nothing until you open the app. |
| Restart of the phone | Goes on once Android connects the listener. |
| Restart with notification access revoked | What is stored waits until you open the app. |

How soon Android runs a job is up to Android and the phone's battery management. If the screen says
**Background retry is unavailable**, work goes on only while the app runs.

After a passing failure the app tries again after 5 and 30 seconds, then with the job or with later
notifications. A notification whose result could not be stored five times is listed under **Problems**,
usually not before a minute and often much later; while the storage or the key cannot be used at all,
nothing is counted. After eight runs without progress the job is not repeated. Work goes on with the next
recorded notification, or when you open the app or press **Process pending now**.

## Damaged settings, lost key, deleted history

- **Damaged settings.** The screen says **Processing is stopped**, and recording goes on. **Reset to
  Off** loses the default, the settings of each institution and Pause all; transactions, rules and
  notifications stay. What was already **Waiting** stays there and continues with **Process pending
  now** once its institution is on again. What processing had not looked at yet is listed under
  **Recorded around a switch**, possibly with notifications of institutions that were off. If the app
  cannot tell where that begins, it says **Some notifications may not have been processed**: **Look for
  them** lists them, possibly with ones from before you turned processing on, and **Ignore** drops the
  question. A reset is refused while the notification history cannot be read.
- **Lost key.** Processing stops with the rest of the finances. **Erase financial data** removes its
  settings and everything it noted, so it is off again.
- **Deleted notifications.** Items and lists lose them. Prepared transactions stay and say that the
  notification was deleted. A notification that is still on the screen and is posted again after the
  history was cleared is asked about, not prepared a second time.

## Data

Everything is in `finance.db`, encrypted with the key of the financial data:

- the settings, since when each institution's app is on, how far the history was read, and the
  notification keys and times of up to 200 notifications that it does not know to be removed, to
  recognize updates. These also stay when you clear the history. While a notification cannot be read,
  those removed meanwhile are kept too;
- for each handled notification, codes and IDs: the institutions that were on, the result, reasons and
  rules, which values came from a default, related notifications, the app and the created transaction.
  No text, amount or pattern;
- the IDs of the notifications that you saved or linked and that it has still to look at, and whether a
  change of the linked apps or of the archive could not be noted when it was made.

**Readable without the key:** how many notifications were handled, their random IDs, in which of six
states each is (waiting, recorded around a switch, to decide, not recognized, problem, done), how
often its record and the settings were saved, which saved notifications it has still to look at and
whether such a change is left to be made up for. Together with the
[links](finance.md#what-the-clear-columns-reveal) this shows which transactions were prepared from which
notification. Outside the database the app keeps one counter of failed job runs.

A record of a notification stays as long as its notification is recorded or a transaction is linked to
it. Turning processing off removes nothing. The [export](export.md) is unchanged.

## Known limits

- A notification recorded before you turned processing on, or while it was off or paused, is not known as
  an earlier version of a later one, unless you save or link it by hand after processing was first turned
  on. What you saved by hand before that is not known.
- A removal that was recorded while processing was off or paused does not end an open notification. So a
  later notification with the key and a timestamp of one that you saved by hand then is asked about, also
  after such a removal. An earlier one that still waits is not told of it if the removal stands between
  the two, whenever it was recorded.
  A later one is also asked about after a removal that was recorded while processing was on, if you save
  the notification by hand only after that removal.
- What you save or link by hand is looked at before anything else is prepared: while that is not possible,
  nothing is created.
  What processing has not recorded is first compared with all open notifications of the app. With 1,000
  open ones this took about 6 seconds on an emulator, during which nothing is prepared; saving and
  collecting go on.
- Of very many open notifications (more than 200), of very many updates of one, and after a reset, the
  app only remembers times. A later update is still asked about, but an earlier one that is still waiting
  does not learn of it.
- Either of these costs at most one extra transaction in **Needs review**. So does an earlier post that
  could not be read.
- If the stored list of notifications saved by hand is damaged, what cannot be read of it is given up, and
  an update of such a notification can become an extra transaction in **Needs review**.
- If a notification that you saved or linked by hand is deleted, or cannot be read any more, before
  processing has looked at it, its update is not recognized and can become an extra transaction in
  **Needs review**, beside the one saved by hand. This is most likely while processing is off or paused.
- Updates are recognized only by key and timestamp. The same purchase announced under another key, or
  with new timestamps, or by two apps, gives two transactions. Only transfers are compared with what is
  recorded already.
- The list of items can show two rows for one item if a notification that is still waiting is all that
  connects them.
- If processing is switched while the notification history cannot be read, notifications are listed under
  **Recorded around a switch** instead of being prepared.
- An amount hidden by the `.*` of a regular expression, and a fee in another field than the amount, stay
  unnoticed; see [the limits of rules](rules.md#known-limits).

## For developers

`processing/` holds the logic, `storage/SqliteProcessingRepository.kt` and `storage/DecisionCommit.kt`
the writes, `ui/finance/processing/` the screens.

1. **Walk** (`walked` in `ProcessingRecord.kt`): reads new events in insertion order, 16 at a time, and
   in one commit writes a row per event of an app that is on, the open notification keys and the cursor.
   Which institutions were on is fixed here.
2. **Evaluate** (`Processor`): the same evaluator as the check screen, without any lock.
3. **Commit** (`DecisionCommit`): under the finance lock, the first that applies. The row is unreadable
   or decided already; a change of the catalog still waits for its switch, so walk again first; a link
   exists; no institution is free to go; the inputs changed, so evaluate
   again; skipped, excluded, error or not recognized; the matched institution was off, uncertain or is
   not free; possible update; needs a check; possible counterpart; else the transaction, its link and
   the row's end are written in one commit. Directly before writing it asks whether the event still
   exists.

The lock order is finance, then events. The event store never calls finance. `JobGate` makes every
decision about the job, under its own lock. There is no WorkManager: one platform job does what is
needed without a new library or permission.

The JVM tests are in `app/src/test/kotlin/skobkin/bankrobber/processing/`. Device tests are the
`Processing*Test` and `ProcessorStoreTest` classes in `app/src/androidTest/kotlin/.../storage/`,
`ui/finance/processing/` beside them, and `ListenerEndToEndTest`.
