# User Concerns — read before changing anything

Rules the owner has asked for. Any change to SMS / email detection, dedup or the
ledger must keep all of these true. Add new concerns here (one line each, newest last).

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

## Safety / data
- Never store OTP / verification messages; ignore promos, reminders, failed txns.

## When you change detection rules
- Bump `SMS_MAPPING_VERSION` in `FinanceViewModel` so existing auto-added SMS are re-posted
  with the new rules. User-confirmed (POSTED) transactions are never rewritten.
