# Financial catalog

Institutions, accounts, cards and currencies, and how they relate to the apps whose notifications are
collected. The catalog is maintained by hand. Nothing in the app fills it from notifications yet, and
the collector works the same whether it is empty, complete or broken.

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
  currency or from a card.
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
above, and the confirmation mentions those.

What transactions use also keeps its meaning: the currency of a used account and the code of a used
currency cannot change. Names, symbols, precision and archiving stay free. Transactions that cannot be
read count as well.

## Source apps and collection

Linking an app to an institution and collecting its notifications are independent. Linking does not
turn collection on, and removing either leaves the other and all recorded events alone. An
institution shows when a linked app is not selected or the collection switch is off.

## Storage

The catalog is stored in `finance.db` in the no-backup directory and encrypted with its own Keystore
key, `finance-v1`. It shares neither file nor key with the events, so clearing the history cannot
affect it and resetting it cannot affect the history. The database opens when a finance screen first
needs it; a process started only for the listener never touches it.

| Table | In the clear | Encrypted |
| --- | --- | --- |
| `institutions` | `id` | the whole institution, with its linked package names |
| `currencies` | `id` | the whole currency |
| `accounts` | `id`, `institution_id`, `currency_id` | the whole account |
| `cards` | `id`, `institution_id` | the whole card |
| `card_accounts` | `card_id`, `account_id`, `institution_id` | |

Someone who can read the file without the key learns how many entities there are and which random IDs
belong together, but no name, code, digit or package.

- **Binding.** Payloads use AES-GCM with the entity type and ID as associated data, so a payload moved
  to another row or table does not decrypt. The payload repeats the references, and a row whose clear
  columns disagree with it counts as unreadable.
- **Integrity.** Foreign keys are switched on at every open and all of them restrict. Links carry the
  institution, which makes a link across institutions impossible in the database as well. Loading
  also counts cards that are named by links but not stored, as unreadable records.
- **Changes.** `FinanceRepository.update` runs one change at a time against the last committed
  catalog and writes only the affected rows, in one transaction. The new state is published after the
  commit. A form changes only the details it shows: saving the name of an institution does not undo an
  app link or an archiving done elsewhere. A card form applies only the account links ticked or
  cleared in it.
- **Unreadable records.** If any record cannot be read, the whole catalog becomes read-only and says
  how many records are missing. Nothing is deleted or overwritten. Records that refer to an
  unreadable one are left out and counted too. A record with a field this version does not know is
  unreadable as well, so that an older version cannot drop it. Readable records are not checked
  against the rules for input again: they are authenticated, and a rule made stricter later must not
  lock existing data.
- **Lost key.** A key is only ever created or replaced while no table holds an encrypted record. A save then
  creates a missing key, and replaces once a key that cannot be looked up or used. If records exist
  and the key is missing or does not work, the app reports it and offers to try again or, after a
  confirmation, to erase the financial data and start over. Erasing leaves the events alone.
- **Database that cannot be opened.** A corrupt or unusable file is reported like one that cannot
  be read, and can be erased after a confirmation. A full disk, an I/O error, a read-only file or a
  lock is reported as storage that cannot be written, which offers no erase.
- **Versions.** Version 2 adds the tables for transactions, their links to events and the relations
  between them, and rewrites no existing row. An older version of the app cannot open the file.
  Building the new index reads all accounts, so a file with a physically damaged page there cannot be
  upgraded: it stays unchanged, and only 0.2.0 can read it.

A stored transaction is only readable while it passes the rules for transactions unchanged. Without a
migration those rules and limits may therefore only be loosened.

### For later phases

The catalog is small, so it is held in memory as a whole. Transactions are not, and must not become
part of `FinanceCatalog` or of its load-and-compare update. They belong in tables of their own in this
database, read and written row by row with foreign keys to accounts and cards; the relation to events
can be many-to-many. IDs of external services belong in separate mappings, never in place of the UUIDs.
