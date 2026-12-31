# User Concerns — read before changing anything

Rules the owner has asked for. Any change to SMS / email detection, dedup or the
ledger must keep all of these true.

**Agents: every concern the user raises must be added here in the same task** — concise,
under the right section, with the enforcing code location. Update existing lines; don't duplicate.

## Counting each payment once
- Same UPI ref / RRN / UTR / UM no. / transaction ID + same amount = **one transaction**, whatever the
  type each alert was classified as (expense vs transfer, etc.). Full Kotak 32-character UPI/UM refs
  must extract from SMS and email (`Ref no.`, `Ref: UM no.`). An exact full reference still
  matches if the email is up to 14 days late; a truncated last-10 match stays within 3 days.
  Two full 12-digit IDs must match exactly. — `FinVaultRepository.sameReferenceAs`, `SameMovement.referencesMatch`,
  `SmsParser.extractReference`, `EmailText.refValue`
- Bank sends both **SMS and email** for one payment → **one transaction**. Emails can lag
  hours or days; a matching reference is enough even if one side doesn't name the account.
  Retain both observations linked to one balanced posting, with the strongest bank account evidence.
  Identical SMS and email text are kept as two observations. Reference rows split across email
  lines, labels like "UPI Transaction ID", and 32-character UPI/UM refs on their own line, must
  still yield the reference. A later bank alert absorbs an earlier pending copy of the same reference.
  — `SameMovement.matches`, `removeEmailDuplicates`, `EmailText.clean`, `SmsParser.extractReference`,
  `SmsIngestion.insertIfNew`, `FinVaultRepository.mergePendingSamePayment`, `TransactionAuditTest` B01–B19
- Payment-app / low-confidence alerts that repeat a recorded payment's reference, or that match a nearby bank debit of the same amount, are merged, not left in review (where they'd be added twice). Two bank alerts with different full references stay two payments.
- Never merge two real payments that merely look alike: same amount + same time but
  different reference or different balance-after (e.g. two ₹3,500 SIPs) stay **two**.
- A stray number, order total, or bare transaction ID in an SMS or email is **not** a transaction. A real alert names a completed debit / credit / UPI spend and an account, card, wallet or UPI reference. — `SmsParser.parse` / `amountLooksLikeThisPayment`
- One Pluxee / meal-card spend is **one** transaction. The Pluxee SMS and the Pluxee email merge even when they quote different IDs. — `SmsTransactionMapper.issuerKey`, `SameMovement.sameIssuerCopies`, `FinVaultRepository.sameIssuerCopyAs`

## Classifying correctly
- **Credit card bill payment is never income.** It's a TRANSFER bank → card (card-side
  "payment received/credited" SMS and bank-side debit SMS merge into one). Only refunds,
  cashback, rewards or waivers on a card are not bill payments. — `SmsParser.parse`
- Transfers between own accounts (same ref on debit + credit, own name as payee) are
  TRANSFERs — neither spending nor income. Payee is the beneficiary / beneficiary name,
  not the word "beneficiary" and not the greeting "Dear ASHUTOSH VERMA". Merchant capture
  stops before successful/successfully/completed. First name alone, ASHUTOSH KUMAR and
  RAHUL VERMA are not the owner. Review confirm uses the same own-name TRANSFER conversion
  as auto-post. A payment to Tapri Ch stays an expense. A debit and a credit with the
  same reference are one transfer even when both alerts land on the generic Bank account.
  If one bank already recorded a waiting self transfer, the other bank's credit or debit
  of the same amount completes that transfer even when the alert prints only the first name,
  such as Axis "From Ashutosh" after an HDFC debit to Ashutosh Verma.
  Opening an updated build remaps stored alerts, rescans SMS, and if Gmail is connected
  re-reads mail from the tracking start, including a Tapri Ch UPI email an older parser skipped.
  — `SmsParser.extractMerchant` / `cleanMerchant`, `MerchantKey.isOwnerName`,
  `FinVaultRepository.ownerTransfer` / `autoPostSms` / `recordFromSms` / `findPartner` / `transferShape` / `completeWaitingTransfer`,
  `GmailSync.syncRecent` / `syncLocked`, `MainActivity.onStart`, `SmsImportWorker.upgradeScanVersionIfNeeded`
- Refunds / reversals reduce spending in the original category; not income.
- Count completed UPI and card purchases once in monthly spending. Daily UPI/DR and UPI/CR alerts count even without a verb. A normal UPI spend such as chai must be tracked even when the alert says "UPI payment … successful" next to the account or UPI ref. Banks now email small UPI/card debits (often ₹500 or less) instead of SMS: "has been debited", "online payment of INR … from Account XX", and "transaction of Rs … has been processed" must parse and post. A completed bank UPI fund-transfer email that lists Payee Name, Amount, Channel UPI, Transaction ID/RRN, Success, and Debit Account Number `*5589` must be tracked as that spend, including numbered or HTML-table copies whose subject does not say UPI, such as the 31-12-2026 Tapri Ch Rs. 15.00 email with RRN 128073344991. Payment-app alerts (PhonePe / GPay / Paytm) that name the amount are added, then merged with the bank debit. Pluxee meal-wallet spends are expenses from the Pluxee wallet, not credit-card spends. Daily spends stay tracked even when the same SMS also prints the next SIP / EMI due date, a reminder footer, or "OTP is not required", and when the debit also prints a fee or GST. A completed debit email is kept even if the subject says reminder. If the plain part is only "view this email in HTML", the HTML debit is used. Exclude pending/failed alerts, ATM cash movements and verified own transfers. — `SmsParser.parse` / `isIncompleteAlert` / `completedPaymentPattern` / `amountLooksLikeThisPayment` / `extractMerchant` / `maskedAccountPattern`, `EmailText.clean`, `GmailSync.process`, `SmsIngestion.storeIncoming`, `FinVaultRepository.autoPostSms`, `MonthlyOverviewDao.observeMonthlySummary`, `TransactionAuditTest` A01–A10
- One gold investment is one ledger row, counted as Invested. Bank debit, PhonePe / gold-app SMS and email merge even when they quote different IDs, including copies that arrive later the same day. Two Kotak gold alerts with the same 32-character UPI/UM ref and amount are one payment. Two real daily gold debits on different days, with different balances, or with different full references stay two. Grams credited to a gold locker are not income. — `SmsParser.investmentPattern` / `isGoldInvestment` / `extractReference`, `SameMovement.companionAlerts` / `investmentCopies` / `referencesMatch`, `FinVaultRepository.sameReferenceAs` / `companionPaymentAs` / `promoteToInvestmentIfNeeded`
- Due / pending SMS or email is not a transaction: gold SIP due, mandate due, UPI Autopay "is scheduled", "will/shall be deducted", "to be deducted", "upcoming debit", "maintain balance" pre-debit notices, card / loan / gold due reminders. A completed debit is kept even if it also names the next due date or a reminder footer. Opening the current build remaps auto-posted history: a scheduled notice already posted beside the completed debit is dropped, and two alerts with the same reference stay one ledger row. User-confirmed POSTED rows stay, except a confirmed alert the parser now rejects. — `SmsParser.parse` / `isIncompleteAlert`, `FinVaultRepository.remapAutoPostedSms`, `SmsRules.reclassifyPending`, `FinVaultRepository.sameReferenceAs`

## Credit card dues
- A card due the user enters (Add card, "Amount due · tap to update") also sets the card's liability balance via an ADJUSTMENT (never spending), so Liabilities / net worth include it and paying that bill brings the card to 0, not below. — `FinVaultRepository.setCardDue`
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
- Never store OTP / verification messages; ignore promos, reminders, failed txns. Due and pending alerts are ignored the same way. — `SmsParser.parse` / `isIncompleteAlert`
- Debug builds: switching git branches must never crash or wipe the on-device DB; fresh emulator DBs get sample data. — `androidMain/.../data/local/DebugSchemaReconciler.kt`, `DebugSeedData.kt`, called from `platform/Platform.android.kt` (`databaseBuilder`)

## When you change detection rules
- Bump `SMS_MAPPING_VERSION` in `FinanceViewModel` so existing auto-added SMS are re-posted
  with the new rules. User-confirmed (POSTED) transactions are never rewritten.

## UI layout
- Amounts never wrap onto a second line. Big figures shrink to fit (`FitText` in `ui/Components.kt`),
  used for the Insights spent / income / invested / left figures, Cards header totals and EPF projections (rounded to whole rupees, no split decimals). — `ui/EpfLoans.kt`
- EPF hint list ("Get the passbook PDF...") sits at the bottom of the section below all EPF cards (matching Loans section). — `ui/EpfLoans.kt` (`EpfSection`)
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
- Visual craft & consistency: True Black & Ivory OLED palette (`#000000` canvas, `#111113` cards with subtle
  `outlineVariant` hairline borders, `#FAFAFA` monochrome primary UI controls), `FvInsetDivider` between
  grouped rows, and tabular lining numerals (`TextStyle.tabular()`) on amounts/percentages. No decorative
  gradients (`NetWorthCard` is flat), no AI-slop sparkle glyphs (`AutoAwesome` removed), and quiet
  monochrome `IconBadge` containers with outlined icons so color stays reserved for charts, deltas, and
  dues (Bank & cash = Blue, Investments = Purple, EPF = Mint, Card dues = Coral, Spent after bill /
  Loans = Amber). — `ui/Theme.kt`, `ui/Components.kt`, `ui/HomeScreen.kt`, `ui/PortfolioScreen.kt`,
  `ui/EpfLoans.kt`
- Clean navigation & safe actions: `TopAppBar` titles match tab names (`Wealth`), `InsightsModeTabs` sits
  inside Insights/Activity instead of crowding the app bar, Home `AccountsRow` uses full-width rows with
  `+ Add` in the header so card dues never truncate, `CardsScreen` tucks `"Delete card"` at the bottom of
  expanded cards, and `PortfolioScreen` uses 4 visible top pills (`Invest`, `EPF`, `Loans`, `Banks`) plus
  `HoldingDetailSheet` on tap instead of jumping straight to delete. — `App.kt`, `ui/HomeScreen.kt`,
  `ui/CardsScreen.kt`, `ui/PortfolioScreen.kt`, `ui/ActivityScreen.kt`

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

## Forward-only intelligence
- Build the independent finance features locally. Review imported statements against existing entries before posting, preserve original match counts, and derive credit, tax, policy, cash-flow and fund insights from dated evidence. — `reports/`, `ui/ReportsScreen.kt`, `FinanceViewModel`, `data/local/FinVaultDatabase.kt` (11→12)
- FinVault / OwnWealth v3 should feel like magic through accurate, proactive connections across enabled sources. Show the figures behind each finding, flag balance discrepancies, compare like periods and label estimates. — `ui/MoneyInsights.kt`, `ui/InsightDeck.kt`, `ui/InsightsScreen.kt`, `finance/LoanMath.kt`
- Net worth subtracts outstanding loans and current card dues. Compare locally observed days only, using the same investment valuation basis. The Home card and insight copy never show a negative net worth; the figure stops at ₹0. — `data/local/WealthSnapshot.kt`, `FinanceViewModel.wealthChange`, `ui/HomeScreen.kt` (`NetWorthCard`), `ui/MoneyInsights.kt`
- Tracking starts at a date the user picks once after install. That prompt is not shown again. Until the date is saved, SMS and mail are not imported. An upgrade that already stored a start date keeps tracking without asking again. — `finance/Activation.kt` (`setOnce`, `needsChoice`, `isChosen`), `ui/TrackingStartDialog.kt`, `App.kt`
- Baselines use only full calendar months tracked after activation: the 6-month "Avg" needs ≥1 full month, else "Not enough data yet"; "% vs last month" needs last month fully tracked, else "Comparison from <Mon>". Months before activation show no bar; card shows "Tracking since <date>". — `ui/InsightsScreen.kt` (`SummaryCard`, `TrendCard`)
- Entries dated before activation update balances and Activity but never baselines. — same
- Never invent patterns: when data is insufficient, say so instead of showing a number.
- Forward-only = user sets opening balances / card dues manually once, then SMS, Gmail and notifications keep everything updated. SMS and mail **before the chosen tracking start are never read or imported**: every inbox query and Gmail search is bounded to that date. Live SMS (`RECEIVE_SMS`) and notifications are ignored until the start date is saved. — `SmsImportWorker.query`, `GmailSync.trackingStartSeconds`, `SmsIngestion.storeIncoming`, `Features.AUTO_IMPORT = true`, manifest SMS permissions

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
- Wealth tab (v1): Assets & Liabilities overview card shows Assets (Bank & cash + Investments + EPF) and Liabilities (Card dues + Loans) separately in bold metrics without calculating/showing negative Net Worth. 'Updated: [date]' text sits at the bottom below the action buttons. Category breakdown (MF, Stocks, Gold, EPF, Bank) uses clean structured rows with color dots. — `ui/PortfolioScreen.kt` (`WealthOverviewCard`), `App.kt`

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
- Loan cards show an illustrative payoff tip sub-card below the card when paying 10% extra with the EMI; EPF cards show estimated year-end values for 2035, 2040 and 2050 in a dedicated projection sub-card below the card. — `ui/EpfLoans.kt`, `finance/EpfMath.kt`
- **Forward-only incremental MF + EPF tracking.** The first CAS or passbook is the opening snapshot, dated at the statement cutoff. After that, only posted transactions are added: RTA/AMC allotment SMS or email, CAS rows dated after the opening, passbook rows, and EPFO contribution SMS. A bank SIP debit never adds units; it shows as "Awaiting allotment". Failed SIPs add nothing. Every entry has a dedupe key, so re-imports and repeated syncs change nothing. A later CAS or passbook confirms SMS entries instead of adding them again, and flags a MISMATCH if its closing differs. EPF in net worth is the confirmed balance only. There's no fixed monthly addition, and interest is shown dim as an estimate until it's credited. Existing EPF balances became the opening in migration 9→10. — `invest/PositionEngine.kt`, `invest/InvestmentTrackingRepository.kt`, `invest/AllotmentParser.kt`, `finance/EpfoSmsParser.kt`, `CasParser.parseStatement`, `EpfPassbookParser` entries, `FinVaultRepository.captureStatement` hook, `ui/EpfLoans.kt`, `HoldingDetailSheet`; tests `IncrementalTrackingTest` (10 acceptance cases)
