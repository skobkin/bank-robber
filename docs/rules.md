# Notification rules

A rule reads an operation (a purchase, an income, a transfer) from the notifications of one app of one
institution. You write it from a notification you have, and the app shows what it reads.

Unless you turn on [background processing](processing.md), a rule never works by itself: nothing is
saved until you tap **Check with rules** on a notification, then **Create transaction with these
values**, and then save the transaction. With processing on, new notifications are also read in the
background and can become transactions that need review. Recorded notifications are never changed. Your
comment on a notification is never read by a rule.

## Before you start

- Add the institution and its accounts under **Institutions and accounts**. Every currency that the
  notification writes, as a code such as `AMD` or a sign such as `₽`, has to be one of your currencies;
  add it under **Currencies** if no account has it.
- Have at least one recorded notification of the app.

Rules are listed under **Rules** on the dashboard, and under **Show rules** on an institution's screen.
There you can switch a rule on or off, **Edit**, **Duplicate** (the copy starts switched off) or
**Delete** it.

## Write a rule from a notification

1. Open the notification in **History**, tap **Check with rules**, then **New rule for this app**.
2. **Where it comes from**: choose the **Institution** and the **App**. If the app is not linked to the
   institution, the rule is not used; **Link the app** links it.
3. **Try it on a notification**: the notification is already chosen. Tap a line and **Use this line**
   to copy it into the rule.
4. **The rule**: give it a **Name**.
5. **When it applies**: add at least one condition.
6. **What it is**: choose the **Type of operation** and, if it is always the same, the account. If the
   app reports several cards or accounts, read `{card}` or `{account}`, or add a condition for the card.
7. **What to read**: replace each part that changes by a placeholder. Select the part and tap, for
   example, **Amount**. Some buttons are behind **More placeholders**.
8. **Currency signs**: if the amount has a sign or word such as `₽` that is not listed yet, tap
   **Add a sign** and choose what it means.
9. Tap **Show result** to see what is read, then **Save**.

A new rule starts with the number format and currency signs of the rule for the same institution and
app that was saved last.

### Example: a card purchase

The notification, with the title `Kaspi Gold`:

```
Покупка: 9 120 AMD (12 084,72 ₸)
EXAMPLE MARKET
Доступно: 99 999,99 ₸
```

| Part of the editor | What to set |
| --- | --- |
| **When it applies** | Condition 1: **Look in** Title, **is exactly**, `Kaspi Gold`. Condition 2: **Look in** Message, **contains these words**, `Покупка:`. |
| **What it is** | **Type of operation** Expense, **Account** Kaspi Gold. |
| **What to read**, Pattern 1, Wording 1 | `Покупка: {original} ({booked})`. Under **Only for this wording**: **Only if the amount is in** KZT, **Settlement** Pending. |
| Wording 2 (**Add another wording**) | `Покупка: {booked}`, **Only if the amount is in** KZT. |
| Wording 3 | `Покупка: {original}` |
| Pattern 2 (**Add a pattern**) | Two lines in one wording: `Покупка: {any}`, then `{merchant}`. |
| **Lines to skip** | `Доступно:` |
| **Currency signs** | `₸` **Means** KZT; `$` **Means** USD. |

Result: an expense from Kaspi Gold, **Amount** 12 084,72 KZT, **Amount in the other currency** 9 120 AMD,
pending, **Shop or person** EXAMPLE MARKET.

The first wording that fits is used, so `Покупка: 1 200,00 ₸` is read by the second. A purchase that
shows only `9 120 AMD` is read by the third: the amount booked on the account is then missing, and the
result asks for review.

Pattern 2 takes the whole first line with `{any}`. Another amount there asks for review: with
`Покупка: 1 200,00 ₸, комиссия 30 ₸` the rule reads 1 200 and says that another amount stands beside it.

### Example: a transfer between your accounts

The notification: `Перевод между счетами на Black 10 000 RUB`

| Part of the editor | What to set |
| --- | --- |
| **When it applies** | **Look in** Message, **starts with**, `Перевод между счетами`. |
| **What it is** | **Type of operation** Transfer. Tick **For a transfer: same amount on both sides, if both accounts have its currency**. |
| **What to read** | `Перевод между счетами на {toAccount} {received}` |
| **If the notification does not say** | **Add a default account**: **From account** Savings, **Only when money goes to** Black. |

Result: a transfer from Savings to Black, 10 000 RUB sent and received. Savings is shown as "default, as
the notification does not say", the sent amount as "copied from the received amount".

Without the default account the source account and the amount sent are missing, and the result asks for
review.

## When it applies

All conditions under **All of these are true** must hold, and none under **None of these are true**.

- **Look in**: Title (also the expanded title), Message (text, expanded text and lines), Small text or
  Channel.
- **The text**: **contains these words**, **starts with**, **is exactly**, **has any text**, **is empty**,
  and with **Advanced: regular expressions** also **matches a regular expression**.
- **Add alternative words**: one of them is enough.
- Capitals do not matter, unless you tick **Capital and small letters matter** (shown with the advanced
  switch). Only `SS` for `ß` and `ԵՎ` for `և` count as other letters. Words are found inside longer words
  too: `on` is in `BONUS`.
- A space at the start or end counts for **contains these words**, and one at the end for **starts with**.
  `declined ` does not match `… declined.` The start and end of a text and a line break count as such a
  space. Words on two lines are not found as one phrase.
- Conditions see the whole text, also lines that are skipped for reading.

### What a rule does

You choose it under **The rule**, **What it does**.

- **Recognizes an operation**: the usual rule.
- **Excludes notifications**: only conditions. A notification it matches is ignored, for example one
  that contains `Скидка`. It works for the rules of its own institution. If a rule of another institution
  that shares the app recognizes the notification, the result asks for review.
- **Adds details to an operation**: for a notification that another rule of the institution recognized,
  it sets a description or reads a shop or description. It can look at the **Shop that was found**, so
  that, for example, `EXAMPLE MARKET` gets the description `Groceries`. It cannot set the type, accounts
  or amounts. Its effect shows only **Together with your other rules**.

Payee, category, budget tag and labels need a list of classifications, and this version has none to
choose from.

## Wordings and placeholders

A wording is the text of the notification with placeholders where something changes.

| Placeholder | Button | Takes |
| --- | --- | --- |
| `{booked}` | Amount (in a transfer: Amount sent) | What is booked on the account, with its currency. |
| `{received}` | Amount received | What arrives, in a transfer. |
| `{original}` | Amount in the other currency | The amount in the merchant's currency. |
| `{account}`, `{toAccount}` | Account (in a transfer: From account), To account | The name of an account. |
| `{card}`, `{toCard}` | Card, To card | The name or mask of a card. |
| `{merchant}` | Shop or person | Text. |
| `{description}` | Description | Text. |
| `{date}`, `{time}` | Date, Time | `22.12`, `22.12.2026`, `12:30`, `12:30:15`. |
| `{any}` | Anything | Text that is not used. |

- Capitals do not matter, apart from `ı` and `I`, `i` and `İ`, `ß` and `SS`, and `և` and `ԵՎ`, which count as
  different letters. One space fits several. At the end of a wording, a space behind a placeholder does not
  count, and one behind a word or mark also fits the end of the line. A line break fits only a line break.
- A wording may start and end in the middle of a line. A text placeholder at the end of a wording takes
  the rest of the line. Elsewhere it ends at the first place where what follows it in the wording fits, but
  `{any}` does not end inside a number: `Balance {any}.` takes all of `Balance 900.50 ₽.`
- Between two of `{merchant}`, `{description}` and `{any}`, write a word or sign of the text. With only a
  space there, nothing says where the first one ends, and the shop or description asks for review.
- No placeholder crosses a line break. Each can be used once in a wording.
- To mean a brace itself, write `{{` or `}}`.
- `{date}` and `{time}` only say where digits belong: `{date} {time} {booked}` reads 250 from
  `22.12.26 12:30 250 ₽`. The transaction gets the time of the notification, not the one in the text.
  If `{date}` finds an amount instead, such as the `5.10 ₽` of `Fee 5.10 ₽`, the result asks for review.
- **Lines to skip**: lines that start with these words are not read.

Each **Pattern** is read on its own. Its wordings are alternatives: at each place the first that fits is
used, and **Move up** and **Move down** set their order. One whose shop or description would be only a mark
or a part of the amount, or would begin with the mark behind the amount, gives way to a later one: on
`Pay 100 ₽, OZON`, `Pay {booked} {merchant}` gives way to `Pay {booked}, {merchant}`, and on
`Pay 100 ₽ - OZON` to `Pay {booked} - {merchant}`. **Only for this wording** can say the type and
the settlement, and **Only if the amount is in** a currency. That last one needs `{booked}` in the
wording; without it the wording never fits.

The order of rules has no effect. Two rules may say different things about one notification; then the
result asks for review. All amounts have to come from one rule.

## Amounts

The whole number at the found place is read, never a part of it. A number with an invisible character directly
between two of its digits, such as a zero width space, is not used: the result asks for review.

An amount with its currency that no wording of the rule covers, before or behind the match or on another
line of the same field, asks for review: it may be a fee or a second operation. A number without a currency
or a word for thousands there is not looked at, and a fee in the title is not seen by a rule that reads the
message.

An amount that an `{any}` takes asks for review if the same `{any}` also takes an amount that is read, and
the two are on one line. This goes for every `{any}`: of the same rule or another one, and also of a wording
that was not used, unless a used wording of that rule holds the other amount. The amount that was read stays
filled in; the other one is not added, subtracted or made a fee. If the bank booked it on its own, enter it
by hand. The text shown as found can be shorter than what stands there, such as `30` of `30 р.`.

A number directly behind a shop, a description or `{any}` also asks for review if it can begin at two
places, as in `24 250`, or if a number that is no date or time follows its currency, as in
`COFFEE 1234 RUB 540.50`, also where `{any}` takes that number. So does one behind a card or account that you
have not added. A line break parts the text from the amount.

**Number format**:

| Choice | `1,234` is | Also reads |
| --- | --- | --- |
| **Ask when a number is unclear** | 1234 or 1.234: you are asked | `1 234,50` |
| **Like 1,234.56** | 1234 | `12,500.00` |
| **Like 1.234,56** | 1.234 | `12.500,00` |

With **Ask**, `12,500.00` is not accepted.

- **Currency signs** say what a sign or word such as `₸` or `$` means. Capitals count here: add `РУБ` beside
  `руб` if the bank writes both. Codes of your currencies, such as `USD`, are known already. One with a digit
  in it, such as `X5`, is not: add it as a sign too.
- An amount without a currency asks for review, unless **Currency when none is written** is set. That
  is never used for the amount in the other currency. An amount never takes its currency from an account.
- A `+` or `−` before the amount asks for review, unless **A + or − before the amount decides between
  expense and income** is ticked. Even then a dash with spaces on both sides behind other text, as in
  `Salary - 100 ₽`, asks for review, as it may be no minus. Write it in the wording, `Salary - {booked}`, and
  it is not taken for one. In a rule for transfers the tick does not help: write the sign in the wording there
  too, `Move -{booked}`.

**Currency when none is written** and the + or − tick are inside **Number format**; open it to see them.

## Accounts and cards

`{account}` and `{card}` are looked up by name and other names (aliases) within the institution. Capitals
do not matter, and one space fits several. A card mask such as `*0007` also finds the card with those last
four digits. If two cards fit, neither is chosen.

A card with no account named leads to its linked account, if exactly one fits the currency of the amount.
A card that draws on a ruble and a dram account gives the dram account for `1 000 AMD`, and none for
`1 000`.

**If the notification does not say** gives an account only when the type is known and the notification
names neither an account nor a card for that side. An account in another currency than the amount is not
used. If two different accounts apply, neither is used, also if only one has the currency of the amount: make a
rule for each currency.

## What the result means

| Result | Meaning | Can a transaction be filled in? |
| --- | --- | --- |
| Everything needed was read (**ready to use**) | Nothing is open. Still check what was read. | Yes |
| An operation is recognized, but something has to be checked (**needs a check**) | A value is missing, unclear or said twice. Each point says why. | Yes, unclear values stay empty |
| This notification is ignored (**ignored**) | A rule that excludes matched. | No |
| No rule recognizes this notification (**not recognized**) | No conditions of an operation rule are met, or the rule is not used, for example because it is off or its app is not linked. The result lists why. | No |
| **not read** | The record of a removed notification, or the summary of a group. | No |
| This notification cannot be checked (**cannot be checked**) | See below. | No |

"Cannot be checked" has one of these reasons: some financial records cannot be read; a rule that may be for
this app cannot be read; a rule of the app that is on has mistakes; the app has more than 100 rules for one
institution; a text of the notification is too long; a wording fits too many places; checking takes too long;
or what was read does not make a valid transaction.

With background processing on, the result of a new notification leads to this:

| Result | Processing |
| --- | --- |
| **ready to use** | A transaction in *Needs review*, unless it may update an earlier notification or be a transfer that is already recorded |
| **needs a check** | An item to decide |
| **ignored**, **not read** | Nothing |
| **not recognized** | Listed under **Not recognized** |
| **cannot be checked** | Listed under **Problems** |

Each notification is decided once, with the rules saved when it is processed. A rule that you add or correct later
is not applied to what was already decided, also not to unrecognized ones. Problems are tried again only
with **Try again** or **Process pending now**. An item to decide shows what your rules read now, and
waits until you act. See [processing.md](processing.md#what-becomes-of-a-notification).

Fields are compared with each other: if the text and the expanded text give different amounts, the
result asks for review. Two amounts at two places of one field count as two operations.

A field that is only the beginning of another one, perhaps with `…`, adds nothing, unless it gives another
amount at the same place: `Pay RUB 10` beside `Pay RUB 100` asks for review. A number that an ellipsis
follows with only spaces or marks between is taken as cut off and says nothing.

## Create the transaction

**Create transaction with these values** (**Add another** if the notification already has one) checks
again. If anything changed since the result was shown, you see the new result and have to tap again. The
transaction editor then opens with the values, the time of the notification and a link to it.

Every update of a notification is recorded on its own, and the check shows only transactions linked to
this one. Before you save, look for a transaction made from an earlier version.

What could not be settled is listed under **Please check**. **Approve** needs every point ticked, or the
value changed; a point about the other side of a transfer also goes away with that side. **Save draft** and
**Save for review** ask once, because the points are not stored. An unclear number such as `1,234` is asked
about before anything can be saved. **Enter by hand** opens the editor with only the time and the link.

## Compare with history

**Compare with history** in the rule editor runs all recorded notifications of the app twice, at once:
with your saved rules (**Now**) and with the rule in the editor in place of its saved version (**With
this rule**). It lists what would be newly recognized, no longer recognized, newly ignored, read
differently, or could no longer be checked, and under **Other changes** what would no longer be ignored or
could be checked again, but is still not recognized. It saves nothing and creates no transactions. A
switched-off rule is compared as if it were on. If the history cannot be read completely, the screen says so.
When a result no longer holds, tap **Compare again**.

## Advice

"Asks for review" means that the result needs a check; you decide what is saved.

| Advice | Example |
| --- | --- |
| Use more than one short word before the amount. | `на {booked}` also fits `на 5 этаже` in `Кафе на 5 этаже. Оплата на 250 ₽`. Write `Оплата на {booked}`. |
| Name what follows the shop. | On `Pay 100 ₽ at Coffee House. Balance 3 000 ₽` write `Pay {booked} at {merchant}. Balance {any}`. |
| Add `{merchant}` if a shop follows the amount. | `Pay {booked}` on `Pay 250 ₽ TOP SHOP` asks for review. `Pay {booked} {merchant}` does not. |
| Choose the number format if the bank writes `12,500.00`. | Otherwise the amount asks for review. |
| Keep the stars of a card inside the placeholder. | On `Pay 100 ₽. Card *0007` write `Card {card}`, not `Card *{card}`. |
| Name or skip a balance. | On `Topped up by 500 ₽. Balance 900 ₽` write `Topped up by {booked}. Balance {any}`. A balance on a line of its own can also go under **Lines to skip**. |
| Skip a second line that looks like a purchase. | With the wording `{booked}`, `Pay 100 ₽ at Coffee House` followed by the line `MIR *0007 · 12 340 ₽` asks for review. Add `MIR` to **Lines to skip**. |

## Known limits

### Ready to use, although a person would read it differently

| Case | Example |
| --- | --- |
| A regular expression that runs over other text without a named group reads one of two operations. It has no `{any}`, so another amount that its `.*` takes is not noticed. | On `Pay 100 ₽ at One. Pay 200 ₽ at Two`, `.*Pay (?P<booked>\d+ ₽)` reads 200, and `Pay (?P<booked>\d+ ₽) at .+` reads 100. |
| What `{any}` takes is not searched for a second operation, unless it also takes the amount that is read, or stands directly before an amount. | `{booked}. Pay {any}` on `100 ₽. Pay 200 ₽` reads 100. `Topped up by {booked}. Balance {any}` on `Topped up by 500 ₽. Balance 900 ₽. Fee 30 ₽` reads 500 and does not see the fee. Before a word that leads to the amount it is not searched either: `{any}. Итого {booked}` on `540,50 USD в COFFEE. Итого 900 ₽` reads 900. |
| An amount that the app does not take for money is not noticed under an `{any}` that takes the amount. | `Покупка: {booked}` with `{any}` and `{merchant}` on the next line reads 250 from `Покупка: 250 ₽, fee 30 коп.`, `250 ₽, 30 (₽)` and `250 ₽, 30 zł`. |
| The `{any}` that runs over another amount is not noticed if the amount was read from another field, also if this one repeats it. | `Pay {booked}` for the title and `{any}` for the message, with the title `Pay 250 ₽` and the message `250 ₽, fee 30 ₽`, reads 250. |
| The invisible mark (U+FE0F) can split a number unnoticed if a sign such as `=` or `(` follows it. | `{booked} {any}` on `12<mark>=34 ₽` or `12<mark>(34 ₽` reads 34. |
| A skipped line is not searched either. | With `Balance` under **Lines to skip**, `Topped up by {booked}` on `Topped up by 500 ₽`, then the line `Balance 900 ₽. Fee 30 ₽`, reads 500. |
| With an assumed currency, a second amount without a currency is not seen. | `Перевод {booked}` on `Перевод 1 000. Комиссия 30` reads 1000. |
| A number without cents in a shop or description behind the amount is not looked at. | `{any} {booked} {merchant}` on `Карта 1234 RUB 540 SHOP` reads 1234. |
| A small amount with cents behind the currency can pass for a date. | `{merchant} {booked}` on `SHOP 24 ₽ 5.10` reads 24, and so does `{merchant} {booked} {any}` on `SHOP 24 RUB 5.10 14:05`. |
| An amount like a day and month passes for the `{date}` of a wording if a currency code and a name follow it. | `{date} {merchant} {booked}` on `5.10 RUB OZON. Balance 9 000 ₽` reads 9000 and the shop `RUB OZON. Balance`. |
| A date passes for the amount if the currency and a whole amount follow it. | `{booked} {merchant}` on `22.12 RUB 250 OZON` reads 22.12. Write `{date} {booked} {merchant}`. |
| A number behind a colon or comma, or in brackets, after the currency is not looked at. | `{merchant} {booked} {any}` on `COFFEE 1234 RUB: 540.50` reads 1234; `{merchant} {booked}` on `SHOP 24 RUB (250)` reads 24. |
| A wording that begins with the amount takes the digits of a shop before it. | `{booked}` on `SHOP 24 250 ₽` reads 24250, also as a wording before `{merchant} {booked}`. Begin the wording with the words that the bank writes before the amount. |
| An amount with its currency in front takes the digits of a shop directly behind it. | `Pay {booked}` and `Pay {booked} {merchant}` on `Pay RUB 540 220 VOLT` read 540220. |
| A shop ends at the first place where what follows it in the wording fits. | `Pay {booked} at {merchant}.` on `Pay 250 ₽ at OZON.RU.` reads the shop `OZON`. If more text follows, write it too: `Pay {booked} at {merchant}. Balance {any}` reads `OZON.RU` from `Pay 250 ₽ at OZON.RU. Balance 90 ₽`. |
| A card or account that you have not added passes for one whose name it begins with, if a shop, a description or `{any}` stands directly behind it. | With a card `Visa` but none called `Visa Platinum`, `Pay {booked} {card} {merchant}` on `Pay 250 ₽ Visa Platinum OZON` reads the card `Visa` and the shop `Platinum OZON`. Add that card, or write the word or sign that follows the name: `{card}, {merchant}` asks for review on `Visa Platinum, OZON`. |
| A shop or description that the notification cuts off is taken as it stands. | `Pay {booked} at {merchant}` on `Pay 100 ₽ at Coffee Hou…` reads the shop `Coffee Hou…`. |
| Thousands written apart from a sign in front, or in slang, are not understood. | `₽5 k`, `₽2 лям`, `₽2 lakh` are read as 5 or 2. |
| An amount without a currency beside the one that is read is not seen. | `Pay {booked}` reads 100 from `Pay 100 ₽ x 3`, `Pay 100 ₽ 50`, `Pay 100 руб 50к`, `Pay 100 ₽ One, 200 Two`, `Pay 100 ₽ at One. Then 200` and `Pay 100 ₽. Pay: 200`. |
| A second amount is not seen if its currency is written in a way that the app does not know. | `Pay {booked}` on `Pay 100 ₽, fee 30 zł` reads 100. Codes such as `USD`, signs such as `$` and common words such as `руб`, `dollars` or `драм` are known. Add others under **Currency signs**. |
| A second amount is not seen if a comma, colon, bracket or word stands between its number and its currency. | `Pay {booked}` on `Pay 100 ₽. Fee 30 (RUB)` reads 100, and with RUB assumed `Сумма, руб.: {booked}` on `Сумма, руб.: 1000. Комиссия, руб.: 30` reads 1000. |
| A second currency behind a comma or dash, or in brackets with other words or small letters, is not seen. | `100 $, CAD`, `100 $ - CAD`, `100 $ (в CAD)`, `100 $ (cad)` are dollars. |
| A code that is not in your currencies, in front of a shop, is not seen. | `100 $ CAD SHOP` is dollars. |
| With an assumed currency, another one is not seen if a word stands between it and the number, or if it is on another line. | With RUB assumed, `250 (в USD)`, `25, валюта: USD`, `100, в долларах` and `В долларах США: 100` are rubles. |
| With an assumed currency, one that is neither in your currencies nor known to the app is not seen either if a mark or bracket stands between it and the number, or if the wording itself writes it. | With RUB assumed, `Pay {booked}` on `Pay 100 (USDT)` and `Pay 100, zł`, and `Amount (USDT): {booked}` on `Amount (USDT): 100` read rubles. `Pay 100 USDT` asks for review. Add USDT under **Currencies**, and `zł` under **Currency signs**. |
| With an assumed currency, a code before the amount that is neither in your currencies nor an ISO code is seen only directly behind a word or sign of the wording. | With RUB assumed, `{booked}` on `USDT 540.50`, `{any} {booked}` on `Pay USDT 540.50` and `{merchant} {booked}` on `SHOP USDT 540.50` read rubles, the last with the shop `SHOP USDT`. `Pay {booked}` on `Pay USDT 540.50` asks for review. |
| A day that no month has passes as a date. | `31.02.26` |
| An account chosen in the rule, or a default one, is used although the text names another card in words that no wording reads. | A wording `Card {card}.` does not read `С карты *9999`. |
| Conditions compare letters exactly. | `отклонен` does not match `отклонён`, or a word with a Latin `o` in it. |

### Asks for review, although the text is clear

| Case | Example |
| --- | --- |
| One `{any}` takes the amount that is read and a balance on its line. | `Покупка: {booked}` as one pattern and, as another, `{any}` with `{merchant}` on the next line, on `Покупка: 250 ₽. Баланс 5 000 ₽` with a shop below. In the second pattern write what stands before the balance: `Баланс {any}`. |
| The invisible mark that makes an emoji (U+FE0F) stands between the amount and other digits, with only spaces, separators and one currency between. It is so also with a keycap. | `{booked} at {merchant}` on `Pay 12<mark>34 ₽ at Cafe` and `Pay 12<mark>:34 ₽ at Cafe`, and `Room 1<mark>, {booked}` on `Room 1<mark>, 250 ₽`. |
| A shop under an `{any}` that takes the amount has a word like a currency beside a number. | `Покупка: {booked}` with `{any}` and `{merchant}` on the next line, on `Покупка: 250 ₽ SHOP 24 TOP` or `250 ₽ BAR 5 ALL` with a shop below. |
| A masked card with a currency code stands under an `{any}` that takes the amount. | `Покупка: {booked}` with `{any}` and `{merchant}` on the next line, on `Покупка: 250 ₽, карта *1234 RUB` with a shop below. |
| A currency sign with the invisible mark (U+FE0F) stands between the amount and a time. | `{booked} {any}` on `250 ₽<mark> 14:05`. |
| A shop directly behind the amount looks like money. | `100 ₽ МИЛЛИОН РОЗ`, `100 ₽ 5 КОПЕЕК` |
| A shop name has a currency code or word beside a number. | `at SHOP 24 TOP`, `at Кафе Сом 24`, `at Кафе 5 Сом`, `at SHOP TOP 200` |
| A shop starts with a currency code in brackets. | `250 ₽ (TOP) SHOP` |
| A shop stands directly before a number whose part behind a space could be an amount by itself, unlike the `000` of `SHOP 24 000 ₽`. | `MARKET 1 250 ₽` with `{merchant} {booked}`. If the bank writes words between them, put those into the wording: `{merchant} на {booked}` reads `MARKET на 1 250 ₽`. Otherwise enter the amount by hand. The same goes for `{any}`: `{any} {booked}` on `Оплата: 1 250 ₽`; write the word instead: `Оплата: {booked}`. |
| A shop that ends in a digit stands directly before the amount. | `Tele2 500 ₽` with `{merchant} {booked}`, as it could be 2500 ₽. Words between them help here too. |
| A wording that ends in digits stands directly before the amount. | `SHOP 24 {booked}` on `SHOP 24 250 ₽`, as it could be 24250 ₽. |
| A date stands directly behind an amount with its currency in front. | `Pay {booked}` on `Pay RUB 1500 22.12.2026`. `Pay {booked} {date}` reads it. |
| A currency, or a shop that begins like one, stands directly beside a date without a year, as this could be an amount. | `{date} {merchant} {booked}` on `Account RUB 22.12 OZON 900 ₽` and `22.12 $ STORE 900 ₽`. `22.12 EURO SPAR 900 ₽` is read, and so is `Account RUB 22.12.2026 OZON 900 ₽`. |
| A shop stands directly before two amounts side by side. | `OZON 10 USD 900 RUB` with `{merchant} {original} {booked}`. With a mark or word behind the shop, as in `OZON: 10 USD 900 RUB`, both are read. |
| Only a space stands between the numbers of two amounts side by side. | `Pay {original} {booked}` on `Pay $12.30 540.50 ₽` and `Pay $10 900 ₽`, as it could be one number. `$12.30 ₽540.50`, `12.30 $ 540.50 ₽` and, with `Pay {original}, {booked}`, `$12.30, 540.50 ₽` are read. |
| A shop, or a card or account that you have not added, stands directly before the amount and a number follows the currency. | `SHOP 250 ₽ 1234`, `SHOP 250 ₽ 22 дек` and `SHOP 250 RUB 22.12` with `{merchant} {booked}`. `{merchant} {booked} {date}` reads the last. `{any}` behind the amount does not help. |
| A wording without words of its own fits a second time, on a word and a number behind the amount. | `{merchant} {booked}` on `OZON 250 ₽ Card 1234` and `{account} {booked}` on `Black 250 ₽ SHOP 24`. Name what follows: `{merchant} {booked} {any}`, `{account} {booked} {merchant}`. |
| A placeholder for a card or account stands beside the amount, and the notification names none. | `Оплата {card} {booked}` on `Оплата 1 250 ₽`, as `1` could be a card. The wording `Оплата {booked}` below it does not help: make a rule for each kind of text, and tell them apart by a condition. |
| A card or account whose name has several words stands directly before a shop, a description or `{any}`. | `Pay {booked} {card} {merchant}` on `Pay 250 ₽ Visa Gold OZON`. With a mark or word behind the name, as in `{card}, {merchant}`, it is read. In a rule for one card alone write `Pay {booked} Visa Gold {merchant}` and choose the card in the rule. |
| A card or account stands directly behind a shop of several words. | `Покупка {booked} {merchant} {card}` on `Покупка 250 ₽ COFFEE HOUSE *0007`; `OZON *0007` is read. In a rule for one card alone write `{merchant} *{any}` and choose the card in the rule. |
| A description takes an amount that another field gives as well. | `Покупка {booked}` for the title `Покупка 540 ₽`, and `{description}` for the message `540 ₽ в OZON`. Write `{any} в {description}` for the message. |
| An account number stands beside a currency. | `Списание {booked}` on `Списание 250 ₽. Счёт *0007 RUB`. Name it: `Списание {booked}. Счёт {any}`. |
| With an assumed currency, a word or code beside the number looks like a currency. | `100, TOP SHOP`, `100. ALL done`, `100 · TOP SHOP` with `Pay {booked}`. `Pay {booked}, {merchant}` reads the shop `TOP SHOP`. |
| With an assumed currency, the expanded text goes on behind the amount with another word than the text. | `Покупка {booked} в {merchant}` on `Покупка 250 в OZON` with the expanded text `Покупка 250 с карты *1234 в OZON`, as an unknown word there could be a currency. Add the wording `Покупка {booked} с {any} в {merchant}`. |
| The word before the amount occurs again before a number. | `for {booked}` on `Bought for 100 ₽, gift for 2` |
| Minor units are written separately, also zero ones. | `1 000 руб 00 коп` |

A currency word shared by several countries counts as one of them: `доллар` and `dollar` as USD, `рубль`
as RUB, `сум` as UZS, `сом` and `som` as KGS, `лира` as TRY, `дирхам` as AED. If you mean another, add the
word under **Currency signs**.
These words never give an amount its currency; for that, too, add the word under **Currency signs**.
For example, with CAD assumed, `Amount in dollars: 100` asks for review until `dollars` means CAD.

## Regular expressions

Switch on **Advanced: regular expressions**, under **When it applies**. A condition can then use a
regular expression, and each wording gets the tick **This is a regular expression**. The syntax is [RE2](https://github.com/google/re2/wiki/Syntax).

- Name what is read: `(?P<booked>…)`. The names are those of the placeholders. A regular expression in
  **What to read** needs at least one.
- `\p{L}` is any letter, also Cyrillic. `\w` is only a Latin letter without an accent, a digit or `_`, and
  `\d` only an ASCII digit. All kinds of spaces are made plain before the search. `\s` is also a line break:
  write a plain space to stay on the line.
- There is no lookahead, lookbehind or backreference, no `++`, and no repetition above 1000.
- `^` is the start of the whole field. Put `(?m)` in front to mean the start of any line.
- Capitals do not matter in **What to read**.
- Name every part that can hold text, or end the expression where the operation ends.

Example: `\p{L}+ (?P<booked>[0-9 ,]+ ₽) в (?P<merchant>.+)` reads 1200 RUB and `ПЕКАРНЯ` from
`Оплата 1 200 ₽ в ПЕКАРНЯ`, with `₽` under **Currency signs**.

## Switched off, broken and unreadable rules

- A **switched-off** rule is not used. The editor shows it as if it were on.
- A rule is also not used if its app is not linked to the institution, or the institution is archived or
  deleted. The list of rules says so.
- A rule that names an account, card or currency that was **deleted or archived** still recognizes its
  operation, but the result asks for review. Rules never prevent a deletion; the question before it says
  how many rules will be marked as broken.
- A rule that **cannot be read** is listed as such and can only be deleted. Until then, notifications of
  all apps linked to its institution cannot be checked. If its institution cannot be told, no
  notification at all can be checked. Nothing is deleted automatically.
- With background processing on, notifications that cannot be checked for one of these reasons become
  [problems](processing.md#what-becomes-of-a-notification).
- If the rules cannot be read at all, **Retry** or restart the phone.
- If some financial records cannot be read, every check ends with "cannot be checked".

Rules are stored encrypted with the financial data; see [finance.md](finance.md#storage). Erasing the
financial data removes them. They cannot be exported.

## Limits

Nothing is cut to fit: too much is refused when saving, or the notification cannot be checked.

| What | Limit |
| --- | --- |
| Rules for one app of one institution, switched-off ones included | 100 |
| Conditions of one rule, both kinds together | 20 |
| Patterns in a rule; wordings in a pattern | 10; 10 |
| Alternative words of a condition, lines to skip, currency signs, default accounts | 20 each |
| Characters of such a word, line or sign | 200 |
| Characters of a wording or regular expression | 500 |
| Compiled size of a wording or regular expression | 2,000 instructions |
| Characters of the name; of the description | 200; 500 |
| Labels | 50 |
| Whole rule as stored | 32 KB |
| Characters of one field of a notification | 10,000 |
| Matches of one wording in one field | 50 |
| Work for one notification (instructions times characters) | 100 million |
| Characters of a shop or person read; of a description read | 200; 500, else the value asks for review |

## For developers

The evaluator is `finance/rules/`, pure Kotlin that reads no clock, locale or storage; `Rule.kt` is the
stored format. `SafePattern.kt` alone uses RE2/J. Storage is `storage/SqliteRuleRepository.kt`, the
screens are `ui/finance/rules/`, and the handoff to the transaction editor is
`ui/finance/transactions/Handoff.kt`. The examples of this document are run by
`DocumentedExamplesTest`.
