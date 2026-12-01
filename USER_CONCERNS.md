# User Concerns — read before changing anything

Rules the owner has asked for. Any change to SMS / email detection, dedup or the
ledger must keep all of these true.

**Agents: every concern the user raises must be added here in the same task** — concise,
under the right section, with the enforcing code location. Update existing lines; don't duplicate.

## Counting each payment once
- Same UPI ref / RRN / UTR / transaction ID + same amount = **one transaction**, whatever the
  type each alert was classified as (expense vs transfer, etc.) and however late the second
  alert arrives (within 3 days). — `FinVaultRepository.sameReferenceAs`
- Bank sends both **SMS and email** for one payment → **one transaction**. Emails can lag
  hours; a matching reference is enough even if one side doesn't name the account.
  — `SameMovement.matches`, `removeEmailDuplicates`
- Payment-app / low-confidence alerts that repeat a recorded payment's reference are merged,
  not left in review (where they'd be added twice).
- Never merge two real payments that merely look alike: same amount + same time but
  different reference or different balance-after (e.g. two ₹3,500 SIPs) stay **two**.

## Classifying correctly
- **Credit card bill payment is never income.** It's a TRANSFER bank → card (card-side
  "payment received/credited" SMS and bank-side debit SMS merge into one). Only refunds,
  cashback, rewards or waivers on a card are not bill payments. — `SmsParser.parse`
- Transfers between own accounts (same ref on debit + credit, own name as payee) are
  TRANSFERs — neither spending nor income.
- Refunds / reversals reduce spending in the original category; not income.

## Credit card dues
- Cards bill **monthly**. Due = current bill (unpaid part) + spends since the last billing date —
  never spends since an old statement or old payment. With no info, look back at most one month.
- **User must never have to enter billing / due dates.** Detect them from statement and due-reminder
  SMS / emails (printed statement date > alert date; reminder → due − 20 days). Manual date is
  only an optional override. — `SmsParser.parseStatement`, `captureStatement`, `accountHealth`
- Almost every card sends a bill / due SMS or email — **these must be detected**. Handle: total vs
  minimum due (never take min as total), amounts without ₹, dates like "05th Dec 2026", "Dec 05,
  2026", "05/12" (no year), bills without a card number (→ that bank's only card).
  — `SmsParser.parseStatement` / `dateNear`, `captureStatement`
- Cards tab shows **Bill due** (unpaid part of the current bill, with due date) and **Spent after
  bill** (goes on the next bill) **separately** — never only a combined total. Overpaying the bill
  reduces "spent after bill". — `AccountHealth.billDueMinor` / `unbilledMinor`, `CardsScreen`
- Due maths lives in one pure, unit-tested place. Charges up to the end of the bill date (or the printed
  period end) are on the bill; later ones are "spent after bill". Payments after the bill date pay the bill
  first. Refunds reduce spent after bill. Status is PAID / MIN_PAID / UNPAID / OVERDUE.
  — `CardDueCalculator`, `CardDueCalculatorTest`
- **One bill per card per billing cycle.** The SMS, the email and the reminders of one bill merge into a
  single row. A real statement's total beats a reminder's. — `captureStatement` (merge)
- Bills are checked on **every** message, including ones that are also a payment ("payment received … total
  due"). An alert that is also a transaction only counts as a bill if it says "statement generated" or has
  a due date. Banks named only in the body (not the sender) count too, but personal numbers never do.
  — `SmsImportWorker.ingest`, `GmailSync.process`, `SmsIngestion.storeIncoming`, `captureStatement`
- Bill emails: sentences with total / minimum due, due date, period or limits are never dropped as noise.
  — `EmailText.billFact`
- A billing day the user sets (MANUAL) is never overwritten by detection. Otherwise it is learned from the
  latest bill, and the bill → due gap from the median of recent bills. — `CardEntity`, `learnCardFacts`
- Credit limit comes from bills, available limit from card spend alerts ("Avl Lmt"); an older alert never
  overwrites a newer limit. — `SmsParser.parseAvailableLimit`, `CardDao.updateAvailable`
- Parser changes affecting statements: bump `CURRENT_SCAN_VERSION` (SMS) and `SYNC_VERSION`
  (Gmail) so history is re-scanned.

## Safety / data
- Never store OTP / verification messages; ignore promos, reminders, failed txns.

## When you change detection rules
- Bump `SMS_MAPPING_VERSION` in `FinanceViewModel` so existing auto-added SMS are re-posted
  with the new rules. User-confirmed (POSTED) transactions are never rewritten.
