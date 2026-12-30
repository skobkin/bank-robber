# Catalog and transactions

The financial data of the app: a catalog of institutions, accounts, cards and currencies, the
transactions entered against it, and the [notification rules](rules.md). The catalog and the rules are
maintained by hand. A rule can fill in a new transaction from a notification when you ask, and
[background processing](processing.md), if you turn it on, prepares transactions for review by itself.
Nothing is approved without you, and the collector works the same whether the data is empty, complete or
broken.

## Terms

| Term | Meaning |
| --- | --- |
| Source app | An Android package whose notifications can be collected. Identified by package name only. |
| Institution | A bank, wallet, exchange or anything else that holds accounts. May have no app at all. |
| Account | Money in one currency at one institution. |
| Card | A means of payment at one institution that *may* draw on any of the accounts linked to it. |
| Alias | Another text under which an account or card may appear, for example `*1234`. |
| Currency | A stored entry chosen from the bundled ISO 4217 list or made by hand. |

A source app is not an institution: one app can serve several institutions, and one institution can
have several apps. A card is not an account: a card can be linked to accounts in different currencies.

```
Currency ◄── Account ──► Institution ◄── Card
                ▲                          │
                └────── 0..n links ────────┘
Institution ── 0..n package names
```

## Rules

- Every entity has a random UUID made by the app. Names, codes, digits and package names are never
  used as identifiers, so they may repeat (currency codes excepted) and change freely.
- An account or card stays at the institution it was created in. A card only links to accounts of its
  own institution.
- A card link means "this card may use this account". The app does not deduce an account from a
  currency or from a card. Only a [notification rule](rules.md#accounts-and-cards) deduces one from a
  card, if exactly one linked account fits the currency of the amount.
- Aliases are kept exactly as typed. Only pasted line breaks become spaces, or are dropped at the
  ends of the field, because it has one line. Blank aliases and exact duplicates within one entity
  are rejected. The same alias on two entities is allowed, and nothing resolves that ambiguity.
- Accounts with the same institution name, name and currency, and cards with the same institution
  name, name and digits, are shown with an alias or a first line of notes the others do not have, or
  else with the beginning of their ID. Nothing is stored for this.
- Of a card number only the last four digits can be stored, as text, so `0042` stays `0042`. There is
  no field for the full number, expiry date, PIN or CVV.
- An institution and a card need only a name, an account a name and a currency, and a currency a code,
  a name and a precision. Everything else is optional.
- Texts and lists have generous limits, because Android could not read back a record that is too
  large.

### Currencies

The national currencies of ISO 4217 ship with the app as templates, without fund codes, metals and the
like. Using one copies it into the catalog with its own UUID, so a later version of the list never
changes stored data. Custom currencies need no network.

- Codes are compared after trimming and upper-casing with the root locale, and are stored in that
  form. They have 1 to 20 characters and are unique in the catalog. Whitespace, invisible and
  private-use characters, and non-spacing or enclosing marks are refused, because two codes could
  look the same with them. So `É` is allowed as one character, but not as an `E` with a separate accent.
- A custom currency cannot take a code from the bundled list; the list entry has to be used. If a
  later list adds a code that is already stored, the stored currency stays as it is. The code of a
  currency on the list cannot be edited, only its name, symbol and precision.
- The display precision (0 to 30 digits) is a default for showing amounts. It never limits or rounds
  an amount.

### Money

`Money` is an exact `BigDecimal` with a currency ID, and never a binary floating-point number.

- Trailing zeros carry no meaning: `10.0` and `10.00` are equal and both are written as `10`.
- Amounts are serialized as plain decimal strings without an exponent, with up to 40 integer and 30
  fractional digits. Anything else is rejected, not rounded.
- Adding, subtracting or comparing amounts in different currencies is an error. Nothing converts.

### Archiving and deleting

Archived entities stay stored and are shown only on request. Archiving an institution hides its
accounts and cards without touching their own state, so restoring it brings back what was there
before. Meanwhile accounts and cards cannot be added, archived or restored in it, but everything in it
can still be edited or deleted. A card keeps its links to an archived account. New links cannot be
made to an account that is archived itself or through its institution.

| Delete | Allowed |
| --- | --- |
| Institution | When it has no accounts and no cards, archived ones included. Its app links go with it. |
| Account | When no card is linked to it and no transaction uses it. |
| Card | When no transaction uses it. Its account links go with it. |
| Currency | When no account or transaction uses it. |

A refused deletion says what blocks it. Nothing is deleted as a side effect except the links named
above, and the confirmation mentions those. Notification rules never block a deletion: the confirmation
says how many refer to the entry, and they are then marked as broken.

What transactions use also keeps its meaning: the currency of a used account and the code of a used
currency cannot change. Names, symbols, precision and archiving stay free. Transactions that cannot be
read count as well.

## Source apps and collection

Linking an app to an institution and collecting its notifications are independent. Linking does not
turn collection on, and removing either leaves the other and all recorded events alone. An
institution shows when a linked app is not selected or the collection switch is off.

Linking or unlinking an app, and archiving or restoring an institution, also switch
[background processing](processing.md#turn-it-on) on or off for that app, if the institution is set to
prepare.

## Transactions

A transaction is one movement of money. It can start empty or from a notification, be completed
later and be corrected at any time. Nothing about it needs a network.

| Term | Meaning |
| --- | --- |
| Type | Expense, income or transfer between two own accounts. May still be unknown. |
| Side | An account, a card, an amount and its currency. A transfer has two sides, *from* and *to*; the others have one, which pays an expense or receives an income. |
| Original amount | What was paid in the merchant's terms, apart from the amount booked on the account. |
| Review state | How far the transaction has been checked. |
| Settlement | Unknown, pending or settled: what the bank has done with the money. |
| Evidence | A link to a recorded notification that the transaction rests on. |
| Relation | A link between two transactions. |
| Classification | Category, payee, budget tag and labels, taken from a list outside the app. |

Besides these a transaction has a time, a merchant text, a description, notes and the classifications.
Everything is optional until approval.

Some rules hold for every stored transaction, drafts included: amounts are above zero; a side with an
account has the currency of that account; the two sides of a transfer use different accounts; only a
transfer has a second side, and it has no classifications. A merchant text is limited to 200
characters, a description to 500, notes to 10,000, labels to 50.

Choosing something anew has rules of its own. An archived account or card cannot be newly chosen, and
a card goes only with an account it is linked to; the editor offers to add that link to the catalog,
after asking. What a transaction already has stays valid, whatever has become of it in the catalog since,
also when it moves to the other side.

### Review states

| State | Meaning | Possible |
| --- | --- | --- |
| Draft | Being entered. | Save it as a draft again, send it to review, approve, ignore. |
| Needs review | Waits for a check. | Approve, ignore. |
| Approved | Complete and checked. | Return to review, ignore. |
| Ignored | Kept, but set aside. | Restore, which leads to *needs review*. |

Every transaction can be edited, linked, related, given another settlement and deleted, whatever its
state. The screens never make a draft of a transaction that left that state, and an ignored transaction
cannot be approved or merged.

Approval needs a type, a time, and for every side an account, an amount and a currency. An original
amount, if there is one, needs both amount and currency. A transfer between accounts in one currency
needs equal amounts, and a category must fit the type. Archived accounts and cards are accepted.

An approval covers the type, time, accounts, cards, amounts and original amount. Saving a change of
one of them asks to approve again or to send the transaction back to review. Texts, classifications
and the settlement can change and leave the approval, as long as that does not open a new gap.

The settlement is independent of the review state and no rule depends on it.

A transaction that [background processing](processing.md) prepares starts in *needs review*. The list
marks it "Prepared from a notification", and its own screen names the app and time of that notification
and the values that the rule's default filled in. A merged transaction keeps the notifications of both.
This is read from the link and from what processing noted, so unlinking the notification removes it.
The transaction itself is an ordinary one.

### Amounts

Amounts are exact decimals in the form described under [Money](#money). Reading one takes only the
text: the currency, its display precision and the language of the phone play no part.

- A dot or a comma separates decimals. Only spaces group thousands, in groups of three, so `1,234.56`
  is refused. Signs and zero are refused too: the type says which way the money went.
- Typed input is always read that way, and the editor shows what it understood where that differs from
  the text.
- Text that arrived at once, such as a paste, can be ambiguous: in `1.234` and `1,234` the separator
  could group thousands. The editor then asks which of the two amounts is meant.
- While that question is open, or the text is not an amount, everything that uses the amounts waits:
  saving, approving, changing the type, choosing an account or currency, copying an amount. The field
  can always be cleared or retyped.
- A stored amount is not read again. An untouched field keeps it digit for digit.

### Accounts in another currency

A side takes the currency of its account. If the side holds another currency already, the editor asks
what to do, and cancelling changes nothing.

- Without an amount, it offers to use the currency of the account instead.
- With an amount, and no original amount or an equal one, the amount can move to the original amount
  or be cleared.
- With a different original amount, a partly filled one included, it can replace that original amount,
  or be dropped to keep it. An original amount is never overwritten without this choice.

### Time

A time is stored as the instant, the offset from UTC and, if known, the time zone. The day of a
transaction is the day by that offset, so it does not move when the phone travels. A new transaction
starts with the current time and zone. One made from a notification starts with the time the
notification was posted, or captured if it has none, never a time from its text. Only a
[rule](rules.md) takes other values from the text. The time can be changed, within the recorded zone,
or cleared.

Lists are newest first: by day, then instant. Transactions without a time come first, as a group of their
own, and a date filter leaves them out.

### Transfers

A transfer has two sides with an amount each. In one currency the amounts must be equal for approval.
In different currencies both are entered as the banks booked them: no rate is stored or computed. It
has one time and one settlement.

An expense or income becomes a transfer by changing its type, which keeps what is filled in as the
paying side of an expense or the receiving side of an income, or by merging it with its counterpart.
Changing a type shows beforehand what it would remove, such as the classifications.

### Merging

Merging makes one transfer of an expense and an income, for example when both banks reported the same
movement. The preview shows both, and where they disagree on time, settlement, original amount,
merchant text or description, one value has to be chosen. Nothing is preselected.

The transaction the merge was started from keeps its ID. It gets the notifications and related operations
of both, the notes of both, and a record of the IDs merged into it, earlier merges included. It goes to
review or, on request, is approved if nothing is missing.

**A merge cannot be undone.** The other transaction is deleted, and so are the classifications of
both, the values that were not chosen and the former review states.

It is refused if both use the same account, if the two are related to each other, if they have
different relations to one third transaction, or if their notes together are too long. It is also
refused, with nothing written, when either transaction, its evidence or its relations changed after
the preview.

### Relations

A relation says that one transaction is a *fee* for, a *refund* of or a *reversal* of another, or just
that the two are *related*. The first three have a direction, from the fee, refund or reversal to the
original; *related* has none. Two transactions have at most one relation, and replacing it asks first.
A relation changes no amount and no review state.

### Classifications

A classification is a reference to an item of an external list, which the app only reads. **This
version has no such list**, so there is nothing to choose from; the storage and screens for it are in
place.

- A reference stores the source, the kind, the owner, the item's ID, and the name and, for a category,
  the direction it had when chosen. The item is recognized by everything but the name and direction,
  never by name alone.
- The current name is shown where the list has the item. An item that is archived, gone, from another
  source or cannot be checked right now stays in the transaction and is marked. Items with the same name
  are told apart by the owner's ID.
- Approval compares the type with the stored direction, not with the list's current one. Choosing the
  item a transaction has already keeps the stored reference.
- After a change of the source, references of both can stand in one transaction.
- A source has to keep each of these texts within 200 characters.

### Notifications as evidence

A transaction can rest on any number of notifications, and a notification can support several
transactions. A link holds only the ID under which the notification is recorded: its text stays there,
and is shown from there.

Deleting a transaction removes its links to notifications and to related operations. The
notifications and the other transactions stay. Deleting a notification, or all of them, leaves the
transactions and their links: the transaction then says that the notification was deleted. The
confirmation says how many transactions are linked to the notification or, for all of them, how many
have linked transactions at most, if that is known.

Unlinking, from the transaction or from the notification, removes only the link. From the transaction
it also works for a notification that was deleted or cannot be read.

A new transaction is not saved from a notification that has a transaction you were not shown, for example
one prepared while you were typing. The editor keeps your input and asks: **Open the saved one**,
**Save as another** or cancel. If the links change again meanwhile, it asks again.

Unlinking or deleting does not make background processing prepare a notification again.

## Storage

Catalog, transactions and notification rules are stored in `finance.db` in the no-backup directory
and encrypted with their own Keystore key, `finance-v1`. They share neither file nor key with the
events, so clearing the history cannot affect them and resetting them cannot affect the history. The
database opens when the dashboard or a screen of the finances, of the transactions or of a single
notification first needs it; looking at the dashboard does not create it. A process started
only for the listener or for the background job only looks, without the key, whether processing was ever
set up, and opens the database only if it was.

| Table | In the clear | Encrypted |
| --- | --- | --- |
| `institutions` | `id` | the whole institution, with its linked package names |
| `currencies` | `id` | the whole currency |
| `accounts` | `id`, `institution_id`, `currency_id` | the whole account |
| `cards` | `id`, `institution_id` | the whole card |
| `card_accounts` | `card_id`, `account_id`, `institution_id` | |
| `transactions` | `id`, `revision`, `review`, `day`, `occurred_at`, the IDs of the accounts, currencies and cards of both sides, `original_currency_id` | the whole transaction |
| `transaction_events` | `transaction_id`, `event_id` | |
| `transaction_relations` | `from_id`, `to_id`, `kind` | |
| `rules` | `id`, `institution_id`, `revision` | the whole rule, with its name, app, patterns and whether it is on |
| `processing` | one row, `revision` | the settings of background processing, since when each app is on, how far the history was read, open notification keys |
| `event_decisions` | `event_id`, `state`, `revision` | codes and IDs about one handled notification, see [data](processing.md#data) |

- **Binding.** Payloads use AES-GCM with the entity type and ID as associated data, so a payload moved
  to another row or table does not decrypt. The payload repeats the references, and of a transaction
  the review state and time too; a row whose clear columns disagree with it counts as unreadable.
  The rows of `card_accounts` are not authenticated by themselves, but the payload of a card repeats
  its links, and a card whose rows differ is unreadable. The rows of `transaction_events` and
  `transaction_relations` and the revision are not authenticated, and neither is the `state` of a
  decision.
- **Integrity.** Foreign keys are switched on at every open and all of them restrict. Links between
  cards and accounts carry the institution, which makes a link across institutions impossible in the
  database as well. A transaction refers to its account together with its currency, so the database
  itself refuses to change the currency of a used account. Loading the catalog also counts cards that
  are named by links but not stored, as unreadable records.
- **Changes.** `FinanceRepository.update` runs one change at a time against the last committed
  catalog and writes only the affected rows, in one transaction. The new state is published after the
  commit. A form changes only the details it shows: saving the name of an institution does not undo an
  app link or an archiving done elsewhere. A card form applies only the account links ticked or
  cleared in it. Changes of transactions are made under the same lock, against the committed catalog,
  each as a whole or not at all.
- **Unreadable records.** If any record of the catalog cannot be read, the whole catalog becomes
  read-only, the transactions with it, and says how many records are missing. Nothing is deleted or
  overwritten. Records that refer to an unreadable one are left out and counted too. A record with a
  field this version does not know is unreadable as well, so that an older version cannot drop it.
  Readable records are not checked against the rules for input again: they are authenticated, and a
  rule made stricter later must not lock existing data.
- **Lists.** Transactions are read in pages. Review state, account and dates are filtered on the clear
  columns; type, settlement and text after decryption, so there is no plaintext index. A search and
  the merge picker over thousands of transactions may therefore take seconds on a phone; this was not
  measured on one. Reaching the end of a list looks through all rows once for damaged ones.
- **Damaged transactions.** A transaction that cannot be read affects only itself. It is listed as
  such, kept, and cannot be edited, merged or deleted. One whose stored day, time or ID is damaged
  is listed last, under an unknown date, and never hides another. The accounts, cards and currencies
  named in its clear columns stay protected. A search by type, settlement or text cannot look into
  it and says so. A relation that cannot be read is kept and not shown: the transaction says how
  many there are, and it cannot be merged while there is one. If only its kind is damaged, relating
  the two again replaces it; if an ID is, that may fail, and so may deleting either of the two.
- **Stale edits.** Every saved change of a transaction raises its revision, and a change applies only
  to the revision it was made from. Otherwise nothing is saved, and the editor offers to discard the
  input or to move it onto the newer version, field by field. Where both changed a field in different
  ways, one value has to be chosen; if the parts would not fit together, type, sides and
  classifications are chosen as one. Linking and relating add to sets and need no revision.
- **Failed commits.** After a failed commit everything is read again. A change of a transaction that
  turns out to be on the disk counts as saved.
- **Saved state.** So that it survives the end of the process, the app hands unsaved input to Android's
  saved state: that of the catalog forms, that of the transaction editor with the stored transaction it
  started from, that of the rule editor (the rule with its words, and the ID of the sample), and search
  texts. Android holds it in plain text until it is saved or the screen is
  left, also while the app is in the background. The app does not write it to disk.
- **Rules.** A rule refers to the catalog by IDs without foreign keys, so it never keeps anything
  from being deleted. It is saved only while its institution exists, at most 100 for one app of an
  institution, and at most 32 KB, which is not asked again when reading. A rule that cannot be
  decrypted, is not of the known form or names another institution than its row is unreadable: it is
  kept, affects neither the catalog nor the transactions, and can only be deleted by hand. It counts
  against the institution its row names, or against every one if the row cannot tell. Deleting a rule
  is permanent and leaves notifications and transactions as they are. A damaged
  index of the rules can make all of them unavailable, or leave single ones that still count but cannot
  be changed or deleted; there is no repair.
- **Processing records.** A decision stays while its notification is recorded or a transaction links
  it. Unreadable settings stop processing and leave the financial data as it is; see
  [damaged settings](processing.md#damaged-settings-lost-key-deleted-history).
- **Lost key.** A key is only ever created or replaced while no table holds an encrypted record,
  transactions, rules and processing records included; opening decrypts a transaction and the rules
  to see that the key works. A save then creates a missing key, and replaces once a key that cannot
  be looked up or used. If records exist and the key is missing or does not work, the app reports it
  and offers to try again or, after a confirmation, to erase the financial data, rules included, and
  start over. Erasing leaves the events alone.
- **Database that cannot be opened.** A corrupt or unusable file is reported like one that cannot
  be read, and can be erased after a confirmation. A full disk, an I/O error, a read-only file or a
  lock is reported as storage that cannot be written, which offers no erase. If it stays that way, the
  only way out is "Clear storage" in the Android settings, which deletes the recorded notifications
  too.
- **Versions.** Version 2 adds the tables for transactions, their links to events and the relations
  between them, version 3 the table for rules, version 4 the two tables of background processing and
  version 5 two small ones beside them; none rewrites an existing row. An older version of the app cannot
  open the file.
  Building the new index of version 2 reads all accounts, so a version 1 file with a physically
  damaged page there cannot be upgraded: it stays unchanged, and only 0.2.0 can read it.

Transactions are treated differently from catalog records here: a stored transaction is only readable
while it passes the rules for transactions unchanged. Without a migration those rules and limits may
therefore only be loosened.

### What the clear columns reveal

Someone who has the file but not the key learns how many catalog entries there are and which random
IDs belong together, how many rules each institution has and how often each was saved, and about the
transactions:

- how many there are, when each took place (for one without a time, when it was made), how often each
  was saved and how far the review has come;
- which accounts, cards and currencies are used, how often and together with which others;
- some meaning, although the type is encrypted: two accounts mean a transfer, an original currency
  suggests a foreign purchase, and a relation says outright that one transaction is a fee, refund or
  reversal of another, which also hints at its direction;
- which transactions rest on notifications, and on which of the recorded ones, by their IDs;
- once background processing was used, how many notifications it handled, their IDs, which of them
  wait, are to be decided, were not recognized, failed or are done, and how often each record was saved.

Not revealed are amounts, names, currency codes, card digits, packages, texts, settlement and
classifications. The size of a payload hints at how much it holds.

### For later phases

The catalog is small, so it is held in memory as a whole. Transactions are read row by row and must
not become part of `FinanceCatalog` or of its load-and-compare update. Reading a list again after a
change takes time in proportion to the loaded rows. IDs of external services never take the place of
the UUIDs. To pass transactions on, the revision tells what changed, and a merged transaction names
what it absorbed; a deleted transaction leaves no trace, so deleting one that was passed on will
need a record of its own. A decision that names a transaction it created keeps that ID after a merge or
a deletion, so it does not say that the transaction still exists. Classification lists come in through
`LookupSource` only.
