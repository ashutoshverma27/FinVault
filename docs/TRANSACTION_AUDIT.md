# OwnWealth transaction identity and monthly spending audit

Android Room instrumentation, 22 December 2026. [Step-by-step Room traces and original test names](TRANSACTION_AUDIT_TRACES.csv) · [29 scenarios](../app/src/androidInstrumentedTest/kotlin/com/finvault/app/data/repository/TransactionAuditTest.kt) · [release/v2 test adapter](../app/src/androidInstrumentedTest/release-v2.patch)

| Baseline | New cases passed | New cases failed | Existing ownership cases |
|---|---:|---:|---|
| `oled-minimal` at `ed37c17` | 17 | 12 | Suite absent at this commit |
| `release/v2` at `d954b3f` | 18 | 11 | **22/22 PASS**, both standalone and in the final 51-test run |

The requested branch was checked out at `ed37c17`. It lacks the ownership commit, `nearbySamePayment`, `EventResolver` and the event tables. The second run used an isolated checkout of the ownership commit. The earlier `d3c53da` commit was outside both tested baselines. The audit changed only test material and documentation.

**Two failures affect money in opposite ways.** One ₹499 debit became ₹998 when the reference disappeared during Gmail processing, or when both parsed references survived but were four days apart. Two distinct ₹499 debits became ₹499 when an account or reference conflict was ignored. In each case the dashboard accurately summed the incorrect transaction rows.

## Lifecycle

```mermaid
flowchart TD
    S[Raw SMS body, sender, receive time] --> I[SmsIngestion.buildObservation]
    G[Gmail message ID] --> H[GmailSync.process and getMessage]
    H --> C[MIME decode, EmailText.clean and sender]
    C --> I
    I --> P[SmsParser.parse]
    P --> R{Parsed?}
    R -->|No| Stop[No transaction observation]
    R -->|Yes| O[Encrypted observation, captureStatement, insertIfNew]
    O --> D[(Room sms_observations)]
    D --> A[SMS autoPostSms or Gmail autoPostPendingSms]
    A --> M[SmsTransactionMapper.posting and account resolution]
    M --> B{Existing payment or partner?}
    B -->|Duplicate| L[markMerged links evidence]
    B -->|Own transfer| T[mergeWithPartner]
    B -->|New| W[recordInternal]
    T --> W
    W --> F[(financial_transactions)]
    W --> J[(journal_entries and journal_lines)]
    J --> K[AccountDao.getBalance]
    F --> Q[MonthlyOverviewDao.observeMonthlySummary]
    Q --> U[MonthlyFinanceViewModel.summary]
    D --> V[release/v2 RealityRepository.refresh]
    V --> E[FactExtractor and EventResolver.resolve]
    E --> X[(financial_events and event_evidence)]
    X --> Y[annotateLedger]
    L --> Y
    F --> Y
```

In `release/v2`, `GmailSync.process` checks `mailSeenDao` before fetch and marks successfully decoded messages seen. The recent-sync path runs `removeEmailDuplicates` after a nonempty insert batch. The event resolver runs separately after ledger posting. Its annotations cannot repair a missing or extra journal. B06 and B12 recorded two events but one financial transaction.

## Test results

`O` means `oled-minimal`, `V` means `release/v2`. Amounts are net December spend in rupees on fresh databases. Each row tests both baselines. A failure can concern evidence or balance even when spending is correct. The CSV uses paise. The `F` codes point to the first divergence below.

| Case | Scenario | O | V | Expected → observed spend and finding |
|---|---|---|---|---|
| A01 | UPI merchant debit with “Sent” | PASS | PASS | 499 → 499 |
| A02 | Debit card purchase | PASS | PASS | 499 → 499 |
| A03 | Credit card purchase | PASS | PASS | 499 → 499, liability +499 |
| A04 | ATM withdrawal | PASS | PASS | 0 → 0, bank −499, cash +499 |
| A05 | Purchase followed by refund | PASS | PASS | 0 → 0, category offset |
| A06 | Purchase followed by completed reversal | PASS | PASS | 0 → 0, category offset |
| A07 | Failed UPI payment | PASS | PASS | 0 → 0, no observation or journal |
| A08 | UPI transaction “is pending” | FAIL | FAIL | 0 → 499, F1 |
| A09 | Ordinary IMPS transfer between confirmed accounts | FAIL | PASS | 0 → 0, O lost the debit link, F2 |
| A10 | UPI/DR/reference merchant debit without a verb | FAIL | FAIL | 499 → 0, F3 |
| B01 | Bank SMS then email, matching RRN | PASS | PASS | 499 → 499 |
| B02 | Bank email then SMS, matching RRN | PASS | PASS | 499 → 499 |
| B03 | Replay same Gmail ID after both alerts | PASS | PASS | 499 → 499, O re-fetched and inserted zero, V skipped fetch |
| B04 | Replay same SMS after both alerts | PASS | PASS | 499 → 499 |
| B05 | Same amount, different full references, one minute apart | FAIL | FAIL | 998 → 499, F4 |
| B06 | Same reference, HDFC 1234 and Kotak 5678 debits | FAIL | FAIL | 998 → 499, Kotak balance stayed zero, F5 |
| B07 | Same reference, amounts 499 and 500 | PASS | PASS | 999 → 999 |
| B08 | Same reference, debit and generic credit on same account | PASS | PASS | 499 → 499, separate credit, bank net zero |
| B09 | Missing merchant in delayed email | PASS | PASS | 499 → 499, bank SMS retained |
| B10 | Two equal debits, both emails in reverse order | PASS | PASS | 998 → 998, two links per reference |
| B11 | Same raw reference in separate email row, five-hour delay | FAIL | FAIL | 499 → 998, F6 |
| B12 | Weak sender, different reference after 30 minutes | FAIL | FAIL | 998 → 499, O pending and V merged, F7 |
| B13 | Bank SMS then weak payment email | PASS | PASS | 499 → 499, bank source retained |
| B14 | Older weak payment email first, then bank SMS | FAIL | FAIL | 499 → 499, O unlinked and V wrong account, F8 |
| B15 | Two distinct full RRNs with equal last ten digits | FAIL | FAIL | 998 → 499, F9 |
| B16 | Matching parsed RRN, five-hour delay | PASS | PASS | 499 → 499 |
| B17 | Matching parsed RRN, four-day delay | FAIL | FAIL | 499 → 998, F10 |
| B18 | Identical normalized text across both channels | FAIL | FAIL | 499 → 499, one observation lost, F11 |
| B19 | Same raw reference labelled “UPI Transaction ID”, five-hour delay | FAIL | FAIL | 499 → 998, F12 |

B08 tests preservation of opposite directions. The credit has no reversal or refund wording. Its final business meaning needs evidence. B12 treats a distinct completed payment as reportable, including historical weak alerts. O deliberately queues uncertain items, so its B12 result is a policy gap. B17 tests the requested single-payment outcome beyond the existing three-day rule. The duplicated rows are observed, and the appropriate maximum age remains a product decision.

## Reproduced failures and production owners

Paths below are relative to `app/src/commonMain/kotlin/com/finvault/app/` for shared code and `app/src/androidMain/kotlin/com/finvault/app/` for Android. Repository methods refer to `data/repository/FinVaultRepository.kt`. Line pairs are O / V.

| ID | Earliest divergence and downstream result |
|---|---|
| F1 | `sms/SmsParser.kt` `parse` line 374 / `parseBankAlert` line 398. `requestOrFuturePattern` handles “pending payment” but misses “transaction … is pending”. The parser emits EXPENSE, which posts and adds 499. |
| F2 | O `mergeWithPartner` line 734 uses `updateStatus("MERGED")` for the replaced debit. The surviving transfer has a credit source and no link back from the debit. One balanced transfer and both balances are correct. |
| F3 | `sms/SmsParser.kt` `parse` line 371 / `parseBankAlert` line 395. The verb gate rejects `UPI/DR/432112345678/ZOMATO` before reference extraction. `SmsIngestion.buildObservation` returns null. |
| F4 | `alreadyRecordedAs` calls `data/repository/SameMovement.kt` `matches` before the conflict check at 523 / 588. O allows conflicts for 15 minutes. V treats cross-channel conflicts as unknown. V `reality/EventResolver.kt` `duplicateCandidate` line 97 independently selected `CHANNEL_CLOSE`. Both parsed RRNs survived. |
| F5 | `alreadyRecordedAs` lines 527 / 592 has a same-type and same-reference fallback that omits the concrete account check after `sameReferenceAs` rejects the pair. V `EventResolver.duplicateCandidate` correctly separated the accounts. |
| F6 | Android `email/EmailText.kt` `clean` lines 52–55 keeps money hits and adjacent lines. The label and value after the merchant and payment mode are lost. `email/GmailSync.kt` `getMessage` hands the shortened text to `process`. The saved email has a null reference. At five hours `SameMovement.matches` exceeds its three-hour fallback. Both `recordInternal` calls post and V cleanup leaves both rows. B16 controls for delay. |
| F7 | O `autoPostSms` lines 101–105 leaves the weak source in `NEEDS_REVIEW`. V `autoPostPendingSms` line 932 retries older weak alerts and `nearbySamePayment` line 166 accepts the first same-amount, compatible-type transaction within three hours without comparing account or reference. V records `MERGED` despite two distinct events. |
| F8 | O `autoPostSms` only checks the arriving item. The earlier weak email stays pending when the bank SMS posts. V `autoPostSms` and `sameReferenceAs` lines 110 and 620 accept the generic bank posting and mark the stronger SMS merged. The payment stays on `account_primary_bank` at −499 and HDFC stays at zero. V event evidence selects the bank SMS as primary. `RealityRepository.annotateLedger` cannot move the journal. |
| F9 | O `referencesMatch` line 344 and `SameMovement.references` line 53, V `sms/SmsParser.kt` `referencesOverlap` line 881 accept equal ten-digit suffixes on two full 12-digit IDs. `432112345678` and `992112345678` collide. V recorded `REFERENCE`. |
| F10 | `sameReferenceAs` lines 555 / 620 and `alreadyRecordedAs` lines 468 / 533 bound candidate search to three days. `removeEmailDuplicates` uses the same bound. V `reality/EventResolver.kt` `groupAlerts` line 126 and `duplicateCandidate` line 88 likewise exclude day four. Both stored references equal `432112345678`. Two transactions and two journals remain. |
| F11 | Android `sms/SmsInboxImporter.kt` `SmsIngestion.insertIfNew` lines 72–81 compares normalized decrypted bodies in a 30-minute window across senders. Gmail fetched and parsed one message but inserted zero. Matching loses evidence before ledger resolution. |
| F12 | `sms/SmsParser.kt` `referencePatterns` line 178 and `extractReference` lines 800 / 869. The generic `upi` alternative consumes “Transaction” as a candidate token, which fails the digit filter. The scanner has passed the nested label. The saved email has a null reference, so the same fallback as F6 applies. |

For all completed posting cases, `recordInternal` creates the ledger rows. `data/local/FinancialDao.kt` `AccountDao.getBalance` uses journal lines. `data/local/MonthlyOverviewDao.kt` `observeMonthlySummary` lines 34–70 sums EXPENSE minus REFUND by month. `MonthlyFinanceViewModel.summary` uses this query. No independent arithmetic error surfaced. Sequential replays passed. The unique indexes in `data/local/FinancialEntities.kt` protect one transaction per source observation and one journal per transaction. Two separate observations can still create two balanced journals.

## Unverified risks and coverage limits

- The test payment reuses the HDFC/Zomato SMS example from `SmsParserTest` with a fixed December date. The paired Gmail MIME payload carries the same account, amount and reference. These are controlled fixtures. An original redacted SMS/email pair from the reported incident was unavailable, so attribution to a particular real payment remains open.
- Overlapping live SMS and sync workers, process death between insert and post, and late bank evidence in the six-hour weak-alert grace interval were outside this run. Concurrent idempotency remains unverified. B14 deliberately uses historical timestamps.
- The Gmail boundary supplies the message ID and a fixture HTTPS response inside a dedicated instrumentation process. `GmailSync.process` is invoked reflectively, followed by the actual recent-sync repository calls. SMS uses the public stages of `storeIncoming` with a fresh in-memory Room database. Android SMS delivery, permissions, Gmail auth/listing, WorkManager scheduling, activation filters and Compose rendering are outside this test. Month bounds are calendar-month boundaries in the device zone. The monthly assertion reads the production dashboard DAO directly.

## Minimal proposed fixes for a later phase

1. Keep reference fields and split values during email cleaning. Recognize explicit UPI transaction IDs and DR/CR paths before generic tokens. Reject pending status before posting. Retain the failed-reversal exception.
2. Scope content replay suppression to the same source. Match full network references exactly, distinguish secondary merchant IDs, and allow truncated forms only with clear evidence. Require compatible accounts, amount and direction before all fallbacks, including weak matches, cleanup and event grouping. Preserve existing verified ownership checks for opposite sides.
3. Resolve a strong bank match and link all evidence in the same Room write transaction. Promote an older weak automatic posting to its verified bank account with balanced lines. Preserve confirmed edits. Link the replaced transfer observation to the surviving transfer. Recheck earlier pending matches on bank arrival.
4. Agree on the long-delay rule. For an exact full reference plus the same specific account, direction and amount, consider an extended lookup with collision checks. Keep loose matching time-bounded. Re-run the failing cases and all ownership tests before any historical repair.

## Reproduction

Use an emulator and separate instrumentation process. The HTTPS fixture is scoped to the instrumentation process lifetime. `audit.init.gradle` supplies AndroidX test dependencies, runner and an isolated app ID for O. The offline Gradle connected-test runner lacked a UTP dependency, so the run used assembled APKs and AndroidJUnitRunner directly.

```sh
sh gradlew -I app/src/androidInstrumentedTest/audit.init.gradle :app:assembleDebug :app:assembleDebugAndroidTest --offline
adb -s emulator-5554 install -r -t app/build/outputs/apk/debug/app-debug.apk
adb -s emulator-5554 install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s emulator-5554 shell am instrument -w -r com.finvault.app.oledaudit.test/androidx.test.runner.AndroidJUnitRunner
adb -s emulator-5554 logcat -d -s RoomAudit:I '*:S'
```

For V, create a detached checkout at `d954b3f`. Copy `TransactionAuditTest.kt` to the same relative path there and apply `release-v2.patch` with `git apply`. The adapter supplies the Gmail progress callback, calls the V cleanup stage and asserts event evidence and canonical keys after `RealityRepository.refresh`. Use the checkout's existing test dependencies and runner. For the separate `roomaudit` package used in the run, keep the `applicationIdSuffix` override in an external init script, setting it to `.roomaudit`, and omit the dependency and runner overrides. Use the corresponding package name in the instrumentation command. The unchanged ownership class is `com.finvault.app.data.repository.AutoPostRoomIntegrationTest`.
