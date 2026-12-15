# Financial Reality Engine — Engineering Specification

**Status:** R1–R3 and R5–R8 implemented in shadow / read-model form; R4 implemented as ledger annotation only (see §9). 2026-12-15.
**Parent documents:** `OwnWealth_Product_Vision_and_Intelligence_Requirements.md` (§6.1), `FinVault-SRS.md` (§5, §13), `USER_CONCERNS.md`.
**Scope:** how OwnWealth reconstructs what actually happened to a user's money, and how that feeds the Financial Feature Engine, Personal Baseline Engine and everything after them. This is not a second vision document.

## 1. Purpose and principle

Intelligence is only as good as the facts under it. The Reality layer turns raw evidence (SMS, email, card statements, CAS, user entries and corrections) into **financial events** whose meaning (salary, self-transfer, card bill payment, investment, refund…) is explicit, whose evidence is traceable, and whose **trust** is stated. Downstream engines read verified flows, never raw guesses.

Principle (SRS §5.1): one financial activity may produce many notifications; it must produce **one event** and be counted **once**.

## 2. Current state (audited 2026-12-15)

Kotlin Multiplatform, Room KMP schema v15, double-entry ledger (`financial_transactions`, `journal_entries`, `journal_lines`). SMS and email share `sms_observations` (email sender is `EMAIL:<domain>`).

Works today: OTP/promo/failed/future-due rejection, refund and reversal detection, card bill vs purchase, reference extraction (`SmsParser.extractReference` / `referencesOverlap`), SMS+email dedup, self-transfer pairing, ownership proof for accounts, recurring-salary inference, merchant rules, card-due maths, CAS/manual holdings.

Gaps and root causes:

1. No canonical event: the ledger transaction is also the evidence holder (`sourceObservationId` is unique, 1:1). Merging deletes and recreates transactions (`mergeWithPartner`).
2. Parsed evidence (reference, balance-after, account hint, merchant) is not stored; `evidenceOf` re-parses the decrypted body with whatever parser version is current.
3. Matching is greedy and arrival-order dependent (`autoPostSms`), with windows scattered across `SameMovement`, the repository and the card logic. Repairs have been done by `SMS_MAPPING_VERSION` bumps plus a destructive repost (`resetAutoPostedSms`).
4. Classification is first-match on one message (`SmsParser.parseBankAlert`); later layers patch it with separate heuristics.
5. `isOwnAsset` is an id-prefix test; the matcher does not consult `AccountEntity.ownership`.
6. `financial_transactions.canonicalKey / relatedTransactionId / matchConfidence / matchReason / lifecycleStatus / needsReviewFlag` exist (migration 7→8 area) but are unused outside debug seed data.
7. "Estimated salary" is written as real `INCOME` into the bank account, metadata packed into `note`.
8. Reconciliation (`accountHealth`, `matchReported`) checks only the latest balance and plugs differences with a hidden `ADJUSTMENT`.
9. Investments: bank debit → generic `account_investments`; holdings from CAS/manual are unlinked; `NetWorthCard` swaps cost for market value wholesale.
10. Person-to-person credits become Other income with no nature; corrections are stored as merchant-keyed rules only.
11. `IntelligenceEngine.monthFlows` and `SpendEvent` read every `INCOME` / `EXPENSE` row regardless of trust.

## 3. Layers

```
sms_observations ──parse once──► observation_facts
observation_facts ──EventResolver (batch, pure)──► financial_events + event_evidence
financial_events ──projection (canonicalKey)──► financial_transactions + journal   (existing)
financial_events + checkpoints ──Verifier──► reconciliation_findings
financial_events ──► VerifiedFlows ──► FinancialFeatureEngine ──► PersonalBaselineEngine ──► …
```

All new logic is pure Kotlin in `commonMain/.../reality/`, with Room tables added by one additive migration (DB v15 → v16). Existing tables are not altered.

### 3.1 `observation_facts`

One row per observation, immutable per `parserVersion`.

| Field | Notes |
|---|---|
| `observationId` (PK, FK) | `sms_observations.id` |
| `parserVersion` | refreshed when the parser changes; no repost |
| `disposition` | EVENT, INFORMATIONAL, FAILED, OTP, NOT_FINANCIAL |
| `direction` | DEBIT, CREDIT, UNKNOWN |
| `amountMinor`, `currency` | |
| `rail` | UPI, IMPS, NEFT, RTGS, CARD, ATM, ECS/NACH, WALLET, OTHER |
| `bankKey`, `accountHint`, `accountIsDebitCard` | |
| `otherAccountHints` | JSON list |
| `referenceIds` | JSON list of every normalised id (UTR, RRN, order, payment ids) |
| `balanceAfterMinor` | bank accounts only |
| `counterpartyKey`, `counterpartyKind` | ORGANISATION, PERSON, MERCHANT, BANK, BROKER, UNKNOWN |
| `natureHint` | SALARY, INTEREST, REFUND, INVESTMENT, EMI, … from the parser |
| `transactionDate`, `isEmail` | |

No raw message text is stored here; bodies stay encrypted in `sms_observations` (`SmsBodyCrypto`).

### 3.2 `financial_events` and `event_evidence`

`financial_events`: `id`, `kind`, `amountMinor`, `occurredAt`, `fromAccountId`, `toAccountId`, `counterpartyKey`, `nature`, `trust`, `confidence` (0–100), `reasonCode`, `userOverride` (nullable JSON), `resolverVersion`, `updatedAt`.

`id` is deterministic: `ev_` + hash of the anchor alert's observation id (the earliest alert of the event, or of its debit side). It is stable across re-resolution and when later alerts join the event. Corrections are keyed by observation id, so they survive even if an event id changes.

`event_evidence`: `eventId`, `observationId`, `role`, `matchRule`, `score`. Roles: PRIMARY, CONFIRMING, DEBIT_SIDE, CREDIT_SIDE, BALANCE_PROOF, BANK_CONFIRMATION, INVESTMENT_CONFIRMATION.

**Kinds** (money-flow meaning; spend *category* stays separate): EXPENSE, CARD_PURCHASE, INCOME_SALARY, INCOME_OTHER, RECEIPT_FROM_PERSON, SELF_TRANSFER, CARD_BILL_PAYMENT, INVESTMENT_PURCHASE, INVESTMENT_REDEMPTION, REFUND, REVERSAL, ATM_WITHDRAWAL, EMI, LOAN_DISBURSEMENT, INTEREST, FEE.

Informational, failed and OTP messages create **no** event.

### 3.3 Trust

| Trust | Meaning |
|---|---|
| VERIFIED | two independent evidence rows (e.g. both sides of a self-transfer, SMS+email), or balance-proven, or user-confirmed |
| PROBABLE | one evidence row from the account holder's own bank with a clean parse |
| UNCERTAIN | weak parse, unknown sender, or unresolved counterpart; held for review |
| ESTIMATED | inferred without a message (e.g. a missing salary month); never in balances or verified income |

### 3.4 `EventResolver`

`resolve(facts, accounts, rules, corrections, config) -> List<Event>`; pure and deterministic. Replaying the same facts in any order yields identical events.

Steps: (1) drop non-event dispositions; (2) block candidates by amount and a window; (3) score pairs; (4) assign greedily by descending score with one-to-one constraints; (5) classify each group; (6) apply user overrides last (they always win).

All thresholds live in one `ResolverConfig` (replacing the 30 min / 3 h / 15 min / 3-day constants in `SameMovement` and `FinVaultRepository`).

Rules:

- **Self-transfer:** opposite directions, same amount, a shared reference (any id overlap) **or** a tight window with no conflicting references, and both accounts `isOwned`. A POSSIBLE or unknown account never completes a self-transfer; the pair goes to review.
- **Same payment, two channels:** same side, shared reference → one event, two evidence rows. Different references or different balance-after → two events (as `USER_CONCERNS`).
- **Card:** card purchase is EXPENSE/CARD_PURCHASE; bank debit + card "payment received" for the same amount → one CARD_BILL_PAYMENT. Cashback, rewards and waivers are not bill payments.
- **Refund / failed / reversal:** a reversal links to the original debit via `relatedTransactionId` by reference, then merchant+amount, then amount within the lookback window. A plain decline moves no money and creates no event.
- **Income nature:** organisation payer recurring monthly (existing `SalaryDetector` rules) → INCOME_SALARY. Payer is a person → RECEIPT_FROM_PERSON. Everything else → INCOME_OTHER. Interest and dividends → INTEREST.
- **Investment:** a debit to a known broker/AMC/gold provider or an SIP mandate → INVESTMENT_PURCHASE. A later confirmation (email/SMS) or a CAS delta is linked as INVESTMENT_CONFIRMATION. Redemptions credit back as INVESTMENT_REDEMPTION.
- **Informational:** messages that only quote an amount (due reminders, limits, offers, balance-only) create no event.

### 3.5 Ledger projection

The ledger remains the accounting store. For each event the projector writes or updates one `financial_transactions` row with `canonicalKey = event.id`, and uses the existing columns for trust data (`matchConfidence`, `matchReason`, `lifecycleStatus`, `needsReviewFlag`, `relatedTransactionId`). Transaction ids are never regenerated; user-POSTED rows are never rewritten.

Person-to-person receipts keep ledger category Other income (user decision, 2026-12-15). They are tagged RECEIPT_FROM_PERSON and excluded from the intelligence income figures until the user confirms an income or reimbursement classification. They are never Salary.

### 3.6 Verification (reconciliation)

- `balance_checkpoints`: `accountId`, `at`, `balanceMinor`, `source` (ALERT, STATEMENT, USER, CAS), `observationId?`.
- For each pair of consecutive checkpoints on an account: expected delta = sum of events between them; actual delta = balance difference. A non-zero gap becomes a `reconciliation_findings` row with a suspected cause: DUPLICATE (gap equals one event's amount), MISSING_EVENT, WRONG_DIRECTION, ESTIMATE_IN_LEDGER, UNKNOWN.
- Events inside a zero-gap window are marked balance-proven (VERIFIED).
- `matchReported` first records the finding, then (if the user accepts) posts the adjustment. Adjustments stay hidden from lists but appear in Data quality.
- Cards keep `CardDueCalculator`; statement totals become checkpoints.
- Investments: ledger cost vs CAS units × NAV; unlinked purchases and unlinked holdings are listed.

### 3.7 Corrections and learning

`user_corrections`: `id`, `eventId`, `field`, `before`, `after`, `features` (JSON), `createdAt`. A correction sets `financial_events.userOverride` and always outranks the resolver.

`merchant_rules` is extended (not replaced) with scoped features: counterparty key, sender template, amount band, reference prefix. "Find similar" queries historical events by feature and returns a **proposal**; nothing changes until the user confirms. Existing rules (CATEGORY, SELF, OWNER, ACCOUNT_ALIAS, NOT_DUE*) keep working; NOT_DUE moves from transaction id to event id.

## 4. Integration with intelligence

`VerifiedFlow(eventId, kind, nature, amountMinor, occurredAt, accountId, categoryId?, trust)` is the single read model.

- **FinancialFeatureEngine:** pure functions over `VerifiedFlow`. Monthly income by nature, spend (card purchases in; bill payments, transfers, investments out), invested (cost), card dues, savings rate, each with a trust breakdown. Replaces the raw filter in `IntelligenceEngine.monthFlows`.
- **PersonalBaselineEngine:** VERIFIED and PROBABLE only; ESTIMATED and UNCERTAIN excluded or reported separately. Baselines carry `resolverVersion` and recompute when it changes.
- **SpendingBehaviourAnalyzer / LifestyleDriftDetector:** `SpendEvent.id` = event id. Detection logic and `LifestyleDriftTest` expectations unchanged.
- **DataMaturity:** months of history **and** reality coverage (share of months where balances are proven). Low coverage caps maturity.
- **Predictions / Mentor:** month-end liquid uses reconciled balances; the mentor states uncertainty and never presents ESTIMATED rows as fact.

## 5. Acceptance scenarios (golden tests)

1. Axis ₹4,500 debit + HDFC ₹4,500 credit, same UPI ref, both accounts owned → one SELF_TRANSFER, same result in either arrival order.
2. Same pair but HDFC is POSSIBLE → not a transfer; held for review.
3. SMS + email for one debit → one event, two evidence rows.
4. Two ₹3,500 SIPs, different references or balance-after → two events.
5. Credit card purchase, then bill payment (bank debit + card receipt) → one expense, one CARD_BILL_PAYMENT.
6. Debit to Groww + confirmation → INVESTMENT_PURCHASE linked to the confirmation.
7. Failed payment + reversal → no net effect, reversal linked.
8. Informational message containing an amount → no event.
9. Monthly organisation credit → INCOME_SALARY; credit from a person → RECEIPT_FROM_PERSON.
10. Refund → REFUND linked to the original expense, not income.
11. Replay in shuffled order → identical events and ids.
12. Estimated salary month → ESTIMATED, absent from balances and verified income.
13. A correction on one event → proposal listing similar historical events; no change until confirmed.
14. Balance chain with one missing debit → finding MISSING_EVENT with the right amount.

## 6. Roadmap

| Step | Deliverable | Ledger |
|---|---|---|
| R0 | This spec and documentation updates | none |
| R1 | DB v16 (new tables only); backfill `observation_facts`; `evidenceOf` reads it | unchanged |
| R2 | `EventResolver` + golden tests + **truth report** (shadow) | unchanged |
| R3 | Balance-chain verification, read-only Data quality view | unchanged |
| R4 | Flagged cutover of projection; `canonicalKey` backfill; retire destructive reset | event-driven |
| R5 | Nature taxonomy (salary vs person); estimates out of the ledger | estimates removed |
| R6 | Investment confirmation parsers and linking; net worth shows cost, market value and unlinked | linked |
| R7 | Corrections log, similar-transaction proposals | user-confirmed |
| R8 | FinancialFeatureEngine over VerifiedFlows; baseline weighting; maturity with coverage | intelligence uses verified facts |

R2 decides whether R4 is worth its risk. If the truth report shows few errors, R4 can wait.

**Truth report (R2) contents:** ledger transactions mapping to more than one event; events with more than one transaction; unpaired transfers; person receipts counted as income; estimates in the ledger; counts per kind and trust; balance-proven coverage per account. It is generated on-device from derived facts, never from raw text.

## 7. Metrics (extends vision §17)

Duplicate rate, self-transfer precision/recall, share of income correctly typed (salary vs other vs person), balance-proven coverage per account and month, unexplained adjustment total, correction rate, share of insights with VERIFIED evidence.

## 8. Constraints and risks

- Additive migrations only; never clear user data; user-POSTED transactions are never rewritten.
- Keep every rule in `USER_CONCERNS.md`; update it when behaviour changes.
- Backfill over ten years of mail and SMS must be incremental (coroutine / WorkManager) and resumable.
- The resolver must replace the old heuristics at R4, not sit beside them as a sixth.
- Bump `SMS_MAPPING_VERSION` / `PARSER_VERSION` / `SYNC_VERSION` only as `USER_CONCERNS.md` requires; with `observation_facts`, parser changes should refresh facts instead.
- To verify in R1: `NOT_DUE` rules keyed by regenerated transaction ids may already be orphaned by earlier remaps.

## 9. Implementation status (2026-12-15)

| Step | Status | Where |
|---|---|---|
| R1 evidence | Done. DB v16 (new tables only, migration SQL checked against Room's generated schema). Facts are backfilled in batches; `evidenceOf` reads them (falls back to re-parsing). | `data/local/RealityEntities.kt`, `FinVaultDatabase.kt` (MIGRATION_15_16), `reality/FactExtractor.kt`, `RealityRepository.backfillFacts`, `FinVaultRepository.evidenceOf` |
| R2 resolver + truth report | Done, shadow. Runs after the existing pipeline at app start; writes only the new tables. Report is printed to logcat and stored in the `finvault_reality` store (`truth_report`). **No screen shows it yet.** | `reality/EventResolver.kt`, `reality/TruthReport.kt`, `RealityRepository.refresh`, `FinanceViewModel` init |
| R3 balance verification | Done, read-only. Bank balance chains from alerts are checked against events and against the ledger; gaps are classified. | `reality/BalanceVerifier.kt`, `RealityRepository.verifyBalances` |
| R4 projection | **Partly.** The ledger is annotated (`canonicalKey`, `matchConfidence`, `matchReason`, `needsReviewFlag`, `relatedTransactionId`) for transactions that map to exactly one event. Amounts, accounts, postings and alert statuses are never changed. **Not done:** event-driven posting that replaces `autoPostSms`, and retiring `resetAutoPostedSms`. That would change every user's ledger and should only follow a review of the truth report on real data. | `RealityRepository.annotateLedger` |
| R5 nature | Done as a read model. Person receipts are RECEIPT_FROM_PERSON, recurring organisation credits SALARY, broker credits INVESTMENT_REDEMPTION. Estimated salary is **still in the ledger** (removing it would change balances) but is excluded from intelligence income. | `EventResolver.buildSingle`, `intelligence/FinancialFeatureEngine.kt` |
| R6 investments | **Partly.** Purchases are linked to holdings by name tokens only when exactly one holding fits. `ConfirmationParser` reads broker/AMC purchase confirmations, but confirmations are not ingested (the SMS/email parser rejects them), so bank-debit ↔ confirmation links are not produced yet. `NetWorthCard` still switches from cost to market value; changing it needs a UI decision. | `reality/InvestmentLinker.kt` |
| R7 corrections | Done without UI. Category changes and own-transfer conversions are logged; `similarTo` proposes similar history; `applyToSimilar` applies only what is passed in; `confirmReceiptAsIncome` overrides a person receipt. | `RealityRepository`, `reality/SimilarFinder.kt` |
| R8 intelligence | Done. `IntelligenceEngine.analyse` reads `FinancialFeatureEngine.verifiedTransactions`; maturity is capped by balance coverage; the report carries `realityCoverage` and `excludedIncome`. | `intelligence/IntelligenceEngine.kt`, `IntelligenceViewModel.kt` |

Tests: `app/src/androidUnitTest/.../reality/RealityEngineTest.kt` (21 scenarios from §5 and more).

Known limits: the resolver sees account ids as the alert mapper produced them (plus saved aliases), not the identity the posting step may later assign; alerts without a bank-printed balance can't be balance-proven; the person/organisation guess for a payer is a name heuristic and can be wrong, which is why a person receipt is only held back from intelligence income until the user confirms it.
