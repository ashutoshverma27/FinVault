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

## No review burden
- **The user must never have to review thousands of transactions.** Detected alerts post on their own into the ledger, a bank account or a card's dues. Review is only for the rare real ambiguity, never a queue of routine items. New features (reality layer, trust flags, corrections) must not add review work: they annotate silently, and any question to the user is optional and one-at-a-time. — `FinVaultRepository.autoPostPendingSms`, `RealityRepository` (no queue, no prompts)
- Uncertain alerts (weak parse, or from a payment app / merchant instead of the bank) first merge into the payment they repeat (same reference, or same amount and direction within 3 hours). If none exists they post on their own as auto-added, so a ten-year history scan leaves no review queue. Alerts under 6 hours old wait for the bank's own alert and post on the next pass. Only alerts the parser can't turn into a transaction at all stay for the user. — `FinVaultRepository.autoPostSms(includeWeak)`, `nearbySamePayment`, `WEAK_ALERT_GRACE`, `autoPostPendingSms` (second pass per year)

- **SMS and email are one history: any rescan scans both.** Tapping Sync on either source syncs SMS and Gmail; when the SMS scan version or the Gmail sync / parser version changes, both history scans restart once (neither source lags). Uncertain alerts from either source auto-post the same way. — `ScanCoordinator.syncAll` / `alignVersions`, `MainActivity.onStart`, `SmsScreen` Sync

## Classifying correctly
- **Credit card bill payment is never income.** It's a TRANSFER bank → card (card-side
  "payment received/credited" SMS and bank-side debit SMS merge into one). Only refunds,
  cashback, rewards or waivers on a card are not bill payments. — `SmsParser.parse`
- Transfers between any of the user's own accounts are TRANSFERs — neither spending nor income,
  regardless of whether the evidence comes from SMS, email, or both. When an alert names the owner
  as payer/payee, use the saved full name; otherwise pair opposite-side alerts using shared payment
  references or a close-timing match when references are absent, on identified own accounts. — `SmsParser.parse`, `MerchantKey.isOwnerName`,
  `FinVaultRepository.findPartner` / `ownerTransfer`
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
- **Home and the Cards tab always show the same card dues.** Both read `accountHealth`: the Home card tile
  shows Bill due, with "₹Y after bill" under it. Net worth counts bill due + spent after bill (the Cards
  header totals). The generic card (alerts that named no card) gets the same due calculation, and only
  proven cards are listed. — `HomeScreen.AccountsRow`, `FinVaultRepository.accountHealth`
- Parser changes affecting statements: bump `CURRENT_SCAN_VERSION` (SMS) and `SYNC_VERSION`
  (Gmail) so history is re-scanned.

## Safety / data
- Never store OTP / verification messages; ignore promos, reminders, failed txns.
- Database upgrades must preserve ledger and alert data across installed app versions; never resolve a version mismatch by clearing user data. — `FinVaultDatabase` migrations
- A fresh debug emulator gets clearly labeled sample transactions and a holding once, only when its ledger and review queue are empty; release builds and real data are untouched. — `EmulatorDemoData.seedIfEmpty`

## When you change detection rules
- Bump `SMS_MAPPING_VERSION` in `FinanceViewModel` so existing auto-added SMS are re-posted
  with the new rules. User-confirmed (POSTED) transactions are never rewritten.

## UI layout
- Amounts never wrap onto a second line. Big figures shrink to fit (`FitText` in `ui/Components.kt`),
  used for the Insights spent / income / invested / left figures and the Cards header totals.
  Row amounts stay on one line.
- Home "This month": one ring = income split into **Spent (coral) / Invested (purple) / Left (mint)**, centre shows
  "₹X left" ("−₹X over" in coral if more went out; "₹X out" with no income). Side legend: amount + % each, "of ₹income
  earned". Below: **every spend category** in one stacked bar with a wrapping legend (nothing cut off, no scrolling).
  Category colours never go in the ring (Housing = Invested purple). — `HomeScreen.ThisMonthCard`, `Components.MonthBreakdown`
- Inbox source rows: the button ("Go live" / "Sync" / "Connect") and the Live / Periodic pill sit on the
  title line, and the subtitle ("Scanning… N checked · M found") uses the full width below it. Buttons,
  pills and "Mark all checked" never wrap. — `SmsScreen.SourceRow`, `Pill`

- Cards tab colours: **Bill due in coral, Spent after bill in amber** (header totals, each card's amount and its
  "spent after bill" figure). Expanded card: "Set actual due" and "Bill day" buttons are equal width, one line.
- Cards tab card row: name (up to 2 lines, "Card" dropped from "Bank Card ••1234") and bill line on the left,
  Bill due amount on the right; "spent after bill · next bill" on its own full-width line below — the name
  never wraps word by word or loses its last digits. — `CardsScreen`

## Accounts and cards: count only real ones
- **Never count an account that isn't proven yours.** An account made from alerts is POSSIBLE until one of
  these proves it: a card bill, a balance ("Avl Bal") or available limit printed for that number, or 3+
  alerts from the bank's own sender. Payment-app mentions alone never do. Possible accounts are left out of
  account lists, the Cards tab and net worth, and are shown under "Possible accounts" (Mine / Not mine).
  The user's answer is final. — `FinVaultRepository.refreshAccountOwnership`, `AccountEntity.ownership`,
  `visibleMoneyAccounts`
- **The other party's number is not the user's account.** "Transferred / sent / paid to A/c XX", the
  beneficiary, the payee of a debit and the payer of a credit are counterparties. "Your a/c XX" is always
  the user's. — `SmsParser.ownAccountMatch`
- A new account number is only created from the bank's own alert. Payment-app / unknown senders and debit
  card numbers go to that bank's one known account, and a debit card is remembered as an alias of it.
  — `resolveAccountIdentity`
- "Not mine" moves the account's transactions into that bank's one account (or generic Bank / Card), and
  future alerts with that number go there. Accounts left with no transactions and no bill are deleted on
  re-map. — `setAccountMine`, `removeEmptyAccounts`

## Portfolio
- Mutual funds go under the **MF** tab. ETFs, even with an "INF" ISIN in a demat (CDSL / NSDL) CAS, are
  **Stocks**; an ETF fund-of-funds is still an MF. ETFs imported earlier are moved to Stocks.
  — `CasParser.isEtf`, `PortfolioRepository.moveEtfsToStocks`, `PortfolioScreen`

- v1 is manual-first: users can **add mutual funds and stocks by hand** (MF tab "Add fund": search AMFI by name +
  units; Stocks tab "Add stock": search NSE by symbol/name + shares), valued at the latest NAV / close and refreshed with
  other prices. Adding one already held adds units. CAS import keeps manual holdings (replaces only earlier imports; a
  CAS row for the same ISIN overwrites it). Manual MF/stocks can be tapped to remove. — `PortfolioRepository.addManualHolding`,
  `HoldingDao.deleteImported`, `PortfolioScreen.ManualHoldingDialog`
- Fund / stock search suggests from the **full AMFI list (every fund) / NSE list** as you type and forgives typos,
  spacing and short forms ("motiwal midcap", "hdfc smallcap", "ppfas", "icici bluechip"). Each AMFI row is its own
  suggestion (never merge Direct/Regular or Growth/IDCW — their NAVs differ a lot); when AMFI's name omits the plan, show
  "Growth/IDCW · likely Direct/Regular" (IDCW rows have a reinvest ISIN; Direct = higher NAV of the two). A fund's plans
  stay together in the list; the chosen label is kept in the holding name on price refresh. — `FuzzySearch`,
  `PortfolioRepository.searchFunds/fundVariant`, `AmfiNav.parseSchemes`

## Housekeeping
- Balance adjustments ("Set balance" / "Match bank") are bookkeeping only. They never appear in Activity,
  Recent, Insights lists or any transaction list, and are never income or spending.
  — `TransactionDao.observeTransactionItems` (`type != 'ADJUSTMENT'`)

## Release v1 (Play Store, branch `release/v1`)
- App icon is the **net-worth ring**: bank / stocks / funds / gold segments in the app's colours around a white
  keyhole, on the night background `#0A0F14` (no generic vault/shield). Store copy is full-bleed.
  — `drawable/ic_launcher_foreground.xml`, `values/ic_launcher_colors.xml`, `docs/store/icon.svg`, `icon-512.png`
- v1 ships **without SMS, Gmail and notification-listener access**: manifest has only `INTERNET`
  (`FOREGROUND_SERVICE` removed). Everything else is gated by `Features.AUTO_IMPORT = false`
  (Inbox tab hidden, SMS/Gmail sync never scheduled). `main` keeps all features for v2.
- Users add **bank accounts and credit cards manually** (bank + last 4 digits, optional balance / due /
  billing day). IDs follow the SMS scheme `bank_<bank>_<last4>` / `card_<bank>_<last4>` so v2 alerts land
  on the same accounts. — `FinVaultRepository.addManualAccount`, `ui/AddAccountDialog.kt`
- Users can **delete** any bank account / card, including the built-in "Bank account" / "Credit card" (not Cash):
  confirm dialog, then its transactions and card bills are removed; an added account is removed too, a built-in
  one stays (hidden while empty) for future use. — `FinVaultRepository.deleteUserAccount`,
  "Delete card" in `CardsScreen`, "Delete account" in `SetBalanceDialog`
- A due the user enters counts even when the card has no billing day yet. — `CardDueCalculator.noBill`,
  `noBillingDay_manualDueIsTheBill`
- No email transactions in v1 (Gmail sync and the mail notification listener are off).
- Wealth tab (v1): no bank "Match" / mismatch line (it compares with SMS balances). Header shows MF / Stocks /
  Gold & silver (+ US stocks / Crypto) as dot rows, not a paragraph. Import CAS and Update prices are equal-width,
  same height; while prices update the button shows a spinner + "Updating…" (import: "Importing…").
  — `PortfolioScreen`, `PortfolioViewModel.refreshing`

## Multiplatform (Android + iOS)
- One codebase: Kotlin Multiplatform + Compose Multiplatform. All screens, logic, DB (Room KMP) and price fetching live in
  `app/src/commonMain`; only SMS / Gmail / workers and small platform bits are per platform (`androidMain`, `iosMain`).
  Same features and UI on both; SMS reading is Android-only (iOS has no API). — `App.kt`, `platform/Platform.kt`
- Fund/stock search results looked like a plain paragraph with no separation. Results are now grouped per fund in cards (name once), one row per plan with coloured Direct/Regular and Growth/IDCW tags and NAV/date on the right. — `ui/PortfolioScreen.kt` (`SearchGroup`, `SearchRow`, `planTags`)
- Release readiness: finance data must never leave the phone through Android backup or device-to-device transfer (Android 12+ ignores allowBackup for D2D). — `androidMain/AndroidManifest.xml` (`dataExtractionRules`, `fullBackupContent`), `androidMain/res/xml/data_extraction_rules.xml`
- Data must survive uninstall, WhatsApp-style, local only (nothing online, no Google backup). Encrypted backup (password, AES-GCM) written to Documents/FinVault on every app exit (≥30 min apart, newest 3 kept); file stays after uninstall. No permanent icon: a one-time "Restore local backup?" card on an empty install and a one-time "Keep a local backup" setup card once there is data ("Later" = 7 days). — `commonMain/.../backup/LocalBackup.kt`, `ui/BackupCards.kt`, `androidMain/.../backup/LocalBackupStore.kt`, `LocalBackupWorker.kt`, `MainActivity.onStop`
- Add/edit transaction: Save was at the very bottom and needed scrolling. Save is now pinned under the form (above the keyboard), and Category / account chips are single swipeable rows that open on the selected chip, so the form fits on one screen. — `ui/TransactionSheet.kt` (`TransactionForm` pinned footer, `ChipGroup` LazyRow)
- Card balance "Save does nothing": the Home/Wealth tile wrote a ledger adjustment the card due ignores; it now sets the card due. The Cards "Actual due" dialog accepted no 0 / empty value silently; it now accepts 0, prefills the current due and shows an error. — `App.kt` (`SetBalanceDialog` onSave), `ui/CardsScreen.kt` (`settingDue` dialog)
- Text cut off on larger fonts ("Investe", "Import CAS P"): ring legend labels always show in full and the amount shrinks; CAS / Update prices labels shrink to fit. — `ui/Components.kt` (`LegendLine`), `ui/PortfolioScreen.kt`
- 6-month chart jumped when a month was tapped: the window stays on the last 6 months while the picked month is inside it (no reload, other bars keep values), bars/colours animate, and cards above resize smoothly. — `ui/InsightsScreen.kt` (`trendWindowEnd`, `TrendCard`), `MonthlyFinanceViewModel.spendingTrend`
- Unpolished app text (e.g. "Due updated · only new spends are added from now"): messages, hints and errors rewritten as plain sentences — no "·"-joined clauses, no ledger jargon (asset/liability/journal), one "Couldn't …" style, correct singular/plural. Copy changes are checked with the user first. — `App.kt`, `ui/*`, `data/repository/FinVaultRepository.kt`, `androidMain/.../MainActivity.kt`, `ui/SmsScreen.kt`
  - Reviewed by the user (FinVault.numbers, 2026-12-05): 25 rewrites kept, 53 reverted to the original wording (incl. all "Could not" → "Couldn't"), 3 use the user's own wording (backup card text, SMS privacy line, ledger error).

- **Add EPF and home loan tracking (keep "Wealth" tab).** EPF: passbook PDF import or manual balances + monthly; employee + employer (+ est. interest) count in net worth, EPS shown but not counted. Loans: liability account per loan; EMI auto-posted on its date, interest as spend, principal reduces the loan.
  Code: `ui/EpfLoans.kt`, `finance/EpfMath.kt`, `finance/LoanMath.kt`, `finance/EpfPassbookParser.kt`, `data/repository/LoanEpfRepository.kt`, migration 8→9 in `data/local/FinVaultDatabase.kt`, tabs in `ui/PortfolioScreen.kt`, net worth in `ui/HomeScreen.kt` (`NetWorthCard`).

## Mentor / lifestyle intelligence (OwnWealth vision)
- **Never judge a one-time purchase.** Only repeated payments (≥6 payments over ≥4 weeks, ≥60% of weeks) form a habit, so a ₹60,000 TV or a one-off emergency can't trigger drift. — `SpendingBehaviourAnalyzer.findHabits`, `LifestyleDriftTest` (b, f)
- **Detection must not need a category or merchant**; unnamed payments group by amount band + time of day, and a habit that changes merchant (metro → bike → cab) is joined by timing. — `SpendingBehaviourAnalyzer.clusterKey`
- **No fixed ₹ thresholds to judge spending.** Verdicts compare against the user's own income, surplus and goals; price rise is adjusted for before calling a cost "up". — `LifestyleDriftDetector.assess`, `IntelligenceConfig`
- Goals, FIRE number, forecast and every projection show their assumptions; hypothetical returns are never presented as guaranteed. Work in `commonMain` so iOS gets it too. — `WealthMath`, `MentorInsightEngine`, `ui/MentorScreen.kt`, migration 9→10

## Email + SMS: one payment, salary, Trash
- **SMS and Gmail initial imports use the same ten-year window (3,650 days)**, including resumed and incremental SMS scans; scan-version bumps restart within that limit. Existing ledger history is preserved. — `ImportHistoryWindow`, `SmsImportWorker.readOlderPage` / `readNewerPage`, `GmailSync.FIRST_SYNC_DAYS` / `SYNC_VERSION`
- **An SMS and an email with the same id are one transaction**, whichever id type each quotes: UPI ref / UTR / RRN, order id, payment id, invoice / booking / receipt / auth code. Every id in a message is collected; one shared id (same amount + account) merges them, however late the second arrives. After each Gmail run duplicates are removed. — `SmsParser.extractReference` / `referencesOverlap`, `SameMovement.matches`, `FinVaultRepository.removeEmailDuplicates`, `GmailSync.syncRecent`
- **Employer identity may be inside a bank email's reference details, not its sender** (e.g. HDFC `NEFT Cr-IFSC-TAVANT TECHNOLOGIES INDIA PRIVATE L-Ashutosh Verma-UTR`). Extract that payer and classify company income as Salary even if the original category was Other income. Use confirmed company credits to fill only one/two enclosed missing months from the latest prior actual salary, clearly labeled; never infer for a person or beyond observed credits. — `SmsParser.merchantPatterns` / `parseBankAlert`, `SalaryDetector.salaryCredits` / `missingMonthlyCredits`, `FinVaultRepository.detectRecurringSalary`
- **The user's full name is entered by the user** (no hard-coded name): asked once on first use and always editable from the person icon at the top right (dot while unset). Payments to / from that name are TRANSFERs, not spending / income, across any combination of SMS and email alerts; saving it re-checks auto-added alerts. Stored on the phone only. — `OwnerNameDialog`, `FinVaultRepository.setOwnerName` / `ownerName()`, `App.kt` (`editingName`), `MerchantKey.isOwnerName`
- Bank name variants include surname-first, truncated names, and first/last initials (e.g. “A VERMA”); SMS/email matching treats sender-derived IDs for the same bank and masked account as one account. — `MerchantKey.isOwnerName`, `SameMovement.sameAccount`, `FinVaultRepository.findPartner`
- **A monthly credit from an organisation is salary even if no message says so** (payer like "… Technologies Pvt Ltd", 2+ credits 24-40 days apart, similar amounts; not banks, interest, refunds, brokers, rent or individuals). The payer name is read from bank reference details or "NEFT/IMPS … from NAME". Done on the phone from payer and pattern; no internet lookup. Only credits still in "Other income" move, preserving other user-selected categories. — `SalaryDetector`, `FinVaultRepository.detectRecurringSalary`, `SmsParser.merchantPatterns`
- **Email is never re-downloaded.** Each mail read is remembered (`mail_seen`, with the parser version) and skipped on later syncs, so only new mail is fetched; the search skips Promotions / Social and needs a money word; a resumed or restarted scan costs only the list call. A full re-read happens only when `SYNC_VERSION` / `PARSER_VERSION` is bumped for a parser change. A Trash catch-up runs once, alone. — `GmailSync.process`, `MailSeenDao`, migration 10→11
- **Gmail search covers Inbox, archive and Trash** (not Spam). The API needs `includeSpamTrash=true` for Trash; the initial scan covers 3,650 days, and bumping `SYNC_VERSION` / `PARSER_VERSION` re-checks the available history once. — `GmailSync.listPage`, `SYNC_VERSION`, `PARSER_VERSION`

## Financial reality (accuracy contract; design and status in `docs/FINANCIAL_REALITY_ENGINE_SPEC.md`)
- OwnWealth must reconstruct what happened to the money from SMS, email, statements, cards, investments and corrections, not just parse amounts. Intelligence must not trust unverified rows.
- Salary is separate from other money in. Money received from a person stays Other income in the ledger, is tagged "received from a person", and is kept out of the intelligence income figures until the user confirms. It is never Salary.
- A debit and a credit of the same amount with the same reference between two **verified own** accounts (e.g. Axis ₹4,500 and HDFC ₹4,500) are one self-transfer, whichever arrives first. A possible or NOT_MINE account never completes one; automatic posting checks resolved aliases against `AccountEntity.isOwned` in `FinVaultRepository` before pairing.
- Card purchases and card bill payments are separate; a bill payment is never spend or income.
- A bank debit for a mutual fund, stock or gold purchase is linked to its investment confirmation; net worth must not switch between cost and market value silently.
- Informational messages that contain amounts create no transaction. Refunds, failed payments and reversals link to the original payment.
- Balances are verified against bank-reported figures; differences are explained (duplicate, missing, estimate), not plugged. Estimates never count as money received.
- Corrections generalise to similar historical transactions only as a proposal the user confirms. User corrections always outrank heuristics and survive re-processing.
- The same financial activity is counted once.
- Enforced so far (shadow, the ledger is not changed): `reality/EventResolver` (self-transfer needs both accounts owned; one event per payment; person receipt vs salary vs redemption), `reality/BalanceVerifier` + `RealityRepository.verifyBalances` (gaps explained, not plugged), `intelligence/FinancialFeatureEngine` (estimates, unconfirmed person receipts and investment/loan money back are kept out of intelligence income; poor balance coverage caps data maturity). The truth report is in the `finvault_reality` store (`truth_report`) and logcat.
- Reality layer never changes amounts, accounts or postings in the ledger, and never deletes user data; its tables are derived and rebuildable. Parser changes refresh `observation_facts` (`FactExtractor.PARSER_VERSION`), they do not repost.

## Release v2 (branch `release/v2`, cut from `release/v1`)
- v2 turns **SMS, Gmail and notification-listener detection back on**: `Features.AUTO_IMPORT = true` (Inbox tab, SMS/Gmail sync),
  and the manifest has `READ_SMS`, `RECEIVE_SMS`, foreground-service data sync, `POST_NOTIFICATIONS`, `IncomingSmsReceiver` and
  `MailNotificationListener`. Manual accounts/cards from v1 still work and use the same IDs. Play Console data-safety and
  SMS-permission declarations must be updated before shipping. — `Features.kt`, `androidMain/AndroidManifest.xml`
- SMS/email must not be re-processed again and again, and insights must fill newest year first (current year, then last year, …): one auto-post pass at a time, years descending (`FinVaultRepository.autoPostPendingSms`); the destructive remap reset runs once and re-posting resumes after an interruption (`FinanceViewModel` init, `KEY_SMS_REMAP_RESET`).
- Email read with an older parser must be re-read once when the parser changes, so new rules apply to old mail (`GmailSync.PARSER_VERSION`; bump it whenever `SmsParser`/`EmailText` change). Stored email alerts get the new posting rules through the mapping remap.
