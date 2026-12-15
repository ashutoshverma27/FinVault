# FinVault — Software Requirements Specification (SRS)

**Document version:** 1.0  
**Project:** FinVault  
**Application type:** Personal Finance & Net-Worth Management System  
**Platform:** Native Android  
**Primary database:** Local Room / SQLite  
**Backend:** Not required for initial release

---

## 1. Purpose

FinVault is a personal financial management application designed to consolidate an individual's entire financial life into one system.

The application must collect financial information directly from its original sources, maintain a unified financial ledger, track investments and liabilities, reconcile financial notifications, and calculate net worth.

The application must not behave like a conventional expense tracker that depends primarily on manual transaction entry.

Its objective is to provide a comprehensive, accurate and continuously updated picture of the user's financial position.

## 2. Core objectives

FinVault must support five primary capabilities:

1. **Net-worth management:** Maintain a unified view of all assets and liabilities.
2. **Investment tracking:** Fetch holdings and valuation information from original investment platforms.
3. **Expense and income tracking:** Capture transactions from SMS and email notifications.
4. **Financial reconciliation:** Identify duplicate notifications and connect them to the same financial event.
5. **Financial visualization:** Present the user's financial position, spending, investments and historical performance through a unified UI.

## 3. Asset and investment management

### 3.1 Supported investment sources

FinVault should integrate with the platforms where investments are actually held.

| Platform | Asset category | Required information |
|---|---|---|
| Zerodha | Stocks / ETFs | Instrument, quantity, average price, current price, market value |
| Groww | Mutual funds | Scheme, units, NAV, invested amount, current value |
| PhonePe | Gold / Silver | Metal type, quantity, purchase value, current value |

### 3.2 Data collection procedure

For every connected investment platform:

1. Establish an authenticated connection using an officially supported integration.
2. Fetch the user's holdings.
3. Normalize the data into FinVault's internal investment model.
4. Store the instrument or scheme identifier.
5. Store quantities, acquisition values and source information.
6. Fetch updated valuation information.
7. Calculate the current value of each holding.
8. Update the consolidated portfolio.
9. Record valuation history for historical performance analysis.

**Important:** FinVault must not assume that every platform exposes a public holdings API. Official APIs, supported account integrations and permitted exports should be evaluated individually. Screen scraping or collecting account passwords is not an acceptable substitute.

### 3.3 Investment information to display

Each holding should display:

- Investment name
- Asset category
- Platform/source
- Quantity or units
- Average purchase price
- Total invested amount
- Latest available market price or NAV
- Current market value
- Absolute gain/loss
- Percentage gain/loss
- Last successful update time

### 3.4 Price refresh procedure

- Refresh market valuations once daily.
- Refresh on user request.
- Avoid unnecessary repeated API requests.
- Preserve the last successful valuation if an update fails.
- Display the timestamp of the last successful refresh.
- Never replace a valid valuation with zero because a source is unavailable.

For assets that do not have a continuously available market price, use the latest supported valuation and clearly identify its date.

## 4. Financial transaction collection

FinVault must collect financial notifications from two primary channels.

### 4.1 SMS integration

The application should:

1. Request the required Android SMS permissions.
2. Scan existing accessible SMS history.
3. Detect newly received SMS notifications.
4. Identify potential financial messages.
5. Extract transaction details.
6. Store relevant observations for reconciliation.
7. Avoid storing unrelated messages unnecessarily.

Information to extract where available:

- Sender
- Transaction amount
- Transaction date and time
- Transaction type
- Bank or financial institution
- Account reference or masked account number
- UPI reference / UTR / transaction reference
- Merchant or beneficiary
- Available balance
- Original message reference

### 4.2 Gmail integration

The application should:

1. Authenticate using an officially supported Google OAuth flow.
2. Request read-only Gmail access.
3. Scan the mailbox history, not just emails matching predefined financial keywords.
4. Retrieve messages in pages.
5. Process messages sequentially with API rate limiting.
6. Identify financial messages using the parser.
7. Store relevant financial observations.
8. Save scan checkpoints.
9. Resume interrupted scans automatically.
10. Avoid repeatedly processing previously completed messages.

The default scan should cover regular mailbox messages, including Inbox and archived messages. Spam and Trash can remain excluded unless explicitly enabled.

Information to extract where available:

- Sender email address
- Sender name
- Subject
- Email date and time
- Transaction amount
- Transaction type
- Bank or financial institution
- Account reference
- UPI reference / UTR
- Merchant or beneficiary
- Available balance
- Email message ID
- Relevant transaction details

### 4.3 Source identification

Every financial observation must retain its original source.

Supported source types:

- SMS
- Gmail
- Manual entry
- Investment platform
- Future integrations

The source must never be discarded after reconciliation.

## 5. Financial event reconciliation

This is one of the most important components of FinVault.

### 5.1 Fundamental principle

**One financial event can have multiple notifications. Multiple notifications must not become multiple financial transactions.**

For example:

A bank sends an SMS for a ₹2,000 debit and also sends an email for the same debit.

FinVault must create:

- One SMS observation
- One email observation
- One canonical financial event
- One ledger transaction

Both observations must be linked to the same event.

### 5.2 Reconciliation procedure

When a new SMS or email is received:

1. Extract the transaction details.
2. Identify the source.
3. Search for an existing matching financial event.
4. Compare transaction reference numbers where available.
5. Compare amount, date, account, merchant and transaction type.
6. Calculate a matching confidence.
7. Link the observation to an existing event if the match is sufficiently reliable.
8. Create a new event if no matching event exists.
9. Send ambiguous cases for manual review.

### 5.3 Matching priority

Use the following matching priority:

1. Exact bank transaction reference / UTR.
2. Exact source transaction identifier.
3. Same account, amount and transaction type with a close timestamp.
4. Same amount, merchant and account within a reasonable time window.
5. Similar notification content with supporting evidence.

Amount and timestamp alone must not be treated as conclusive proof of a duplicate.

### 5.4 Reconciliation outcomes

Each observation should have one of these statuses:

- NEW
- MATCHED
- NEEDS_REVIEW
- DUPLICATE
- IGNORED
- POSTED

A matched observation should retain its own source record while pointing to the canonical financial event.

> **Implementation status (2026-12-15):** the canonical event layer described in §5 and §13 is not yet built. A ledger transaction currently doubles as the event and holds a single observation link. The plan to complete it is in `docs/FINANCIAL_REALITY_ENGINE_SPEC.md`.

## 6. Transaction classification

FinVault must differentiate between actual expenses, income, transfers and investments.

### 6.1 Supported transaction categories

| Category | Example |
|---|---|
| Income | Salary, interest, refund |
| Expense | Shopping, groceries, food |
| Self-transfer | Axis Bank to HDFC Bank |
| UPI transfer | Payment to another person |
| Credit card purchase | Shopping using a credit card |
| Credit card settlement | Paying the credit card bill |
| Investment | Mutual fund purchase |
| Investment withdrawal | Mutual fund redemption |
| Loan disbursement | Receiving a loan |
| EMI | Monthly loan repayment |
| Refund | Merchant refund |
| Reversal | Failed or reversed transaction |

### 6.2 Self-transfer handling

When money moves between two accounts owned by the user:

- Record the source account debit.
- Record the destination account credit.
- Classify the event as a transfer.
- Do not count it as income.
- Do not count it as an expense.
- Do not inflate or reduce net worth.

### 6.3 Credit card handling

Credit card purchases and credit card bill payments must be treated as separate events.

**Purchase example:**

A ₹3,000 purchase on a credit card:

- Expense increases by ₹3,000.
- Credit card liability increases by ₹3,000.

**Bill payment example:**

A ₹3,000 payment from a bank account towards the credit card:

- Bank balance decreases by ₹3,000.
- Credit card liability decreases by ₹3,000.
- No additional expense is recorded.

This prevents double counting.

### 6.4 Investment handling

Buying an investment is not an ordinary consumption expense.

For example, purchasing ₹10,000 of mutual fund units:

- Bank balance decreases by ₹10,000.
- Investment asset increases by ₹10,000.
- Net worth does not decrease merely because the money moved into an investment.

Investment fees, taxes and other actual charges should be recorded separately as expenses where identifiable.

### 6.5 Refunds and reversals

Refunds must be linked to the original transaction whenever possible.

A refund should reduce the original expense or be represented through a properly linked reversal entry.

A refund must not automatically be treated as salary or ordinary income.

## 7. Unified financial ledger

FinVault must maintain a canonical financial ledger.

### 7.1 Accounting principles

- Use double-entry accounting.
- Store monetary values in integer paise.
- Every posted journal entry must balance.
- Posted financial records must not be silently overwritten.
- Corrections must use reversal or adjustment entries.
- Maintain a record of the original observation and its source.

### 7.2 Main account types

- Bank accounts
- Cash
- Credit card liabilities
- Loan liabilities
- Investment assets
- Gold and silver assets
- Income accounts
- Expense accounts
- Opening balance / equity accounts

### 7.3 Ledger integrity

For every posted transaction:

**Total debit = Total credit**

The system must reject an unbalanced journal entry.

## 8. Net-worth calculation

Net worth must be calculated using the consolidated financial position.

**Net Worth = Total Assets − Total Liabilities**

### Assets

- Bank balances
- Cash
- Stocks
- Mutual funds
- Gold
- Silver
- Other investments
- Other owned assets, when supported

### Liabilities

- Credit card outstanding
- Personal loans
- Home loans
- Vehicle loans
- Other outstanding liabilities

The dashboard must not count a transfer between two owned accounts as a change in net worth.

Investment valuation updates must change asset values without creating artificial income or expenses.

## 9. Application dashboard and UI

The dashboard should provide a consolidated view of the user's finances.

### 9.1 Main dashboard

Display:

- Total net worth
- Total assets
- Total liabilities
- Monthly income
- Monthly expenses
- Monthly savings
- Investment portfolio value
- Recent transactions
- Pending SMS/email reviews
- Last successful synchronization time

### 9.2 Investment dashboard

Provide separate sections for:

- Stocks
- Mutual funds
- Gold
- Silver
- Other investments

Each section should show individual holdings, invested amount, current value and gains/losses.

### 9.3 Expense dashboard

Display:

- Monthly expense total
- Category-wise expenses
- Account-wise transactions
- Monthly income versus expenses
- Credit card spending
- Transfers
- Investment contributions
- Historical spending trends

### 9.4 Transaction details

Every transaction should allow the user to inspect:

- Amount
- Date
- Category
- Account
- Transaction type
- Reconciliation status
- Original SMS/email evidence, when retained
- Linked observations
- Manual corrections and audit history

## 10. Background synchronization

Synchronization should run independently of the main UI.

### Required jobs

**SMS synchronization**
- Detect incoming notifications.
- Import existing history.
- Resume incomplete scans.

**Gmail synchronization**
- Fetch mailbox pages.
- Process messages within quota limits.
- Save checkpoints.
- Resume incomplete scans.

**Investment synchronization**
- Fetch holdings and valuations.
- Update daily prices.
- Preserve previous successful data on failure.

**Reconciliation**
- Match new observations.
- Detect duplicates.
- Create review items.

### Reliability requirements

- Use WorkManager for persistent background work.
- Support retries with exponential backoff.
- Prevent overlapping duplicate jobs.
- Maintain checkpoints.
- Expose progress and error status.
- Record last successful synchronization time.

A completed scan must mean all available pages have been processed, not merely that one batch has finished.

## 11. Security and privacy

FinVault contains highly sensitive personal financial information.

The following rules are mandatory:

1. Never request or store bank passwords.
2. Never store UPI PINs, CVVs or card PINs.
3. Use official OAuth flows wherever available.
4. Request minimum necessary permissions.
5. Use Gmail read-only scope.
6. Encrypt sensitive stored notification content using Android Keystore-backed encryption.
7. Keep the local database inside app-private storage.
8. Do not send financial records to an external server in the local-only version.
9. Do not include financial message bodies in application logs.
10. Provide a secure disconnect and data deletion procedure.
11. Handle lost encryption keys without silently corrupting records.
12. Keep OAuth tokens protected and avoid exposing them in logs or UI.

App-private storage alone must not be considered encryption.

## 12. Error handling and data quality

FinVault must handle the following situations:

| Scenario | Expected behaviour |
|---|---|
| Gmail quota exceeded | Pause and retry later |
| Internet unavailable | Preserve existing data and retry |
| Investment API unavailable | Keep last valid valuation |
| Duplicate SMS/email | Link to existing event |
| Missing transaction amount | Send for review |
| Ambiguous transfer | Request user confirmation |
| Unrecognized notification | Do not automatically post |
| Incorrect transaction classification | Allow correction with audit history |
| Interrupted historical scan | Resume from checkpoint |
| Expired authorization | Request reconnection |

The system must distinguish between missing data, failed synchronization and a genuine zero balance.

## 13. Data model and architecture

The system should separate data collection, financial interpretation and accounting.

Recommended logical components:

1. **Source Connectors**
   - SMS connector
   - Gmail connector
   - Zerodha connector
   - Groww connector
   - PhonePe connector

2. **Observation Layer**
   - SMS observations
   - Email observations
   - Investment source snapshots

3. **Parsing and Classification**
   - Financial message parser
   - Transaction classifier
   - Account identification
   - Investment data normalization

4. **Reconciliation Engine**
   - Duplicate detection
   - Cross-source matching
   - Confidence calculation
   - Manual review

5. **Financial Ledger**
   - Accounts
   - Transactions
   - Journal entries
   - Journal lines
   - Reversals

6. **Portfolio Engine**
   - Holdings
   - Prices and NAV
   - Valuation history
   - Investment performance

7. **Presentation Layer**
   - Net-worth dashboard
   - Investment dashboard
   - Expense dashboard
   - Transaction history
   - Review centre

### Recommended technology

- Kotlin
- Jetpack Compose
- MVVM / Clean Architecture
- Room / SQLite
- Kotlin Coroutines and Flow
- WorkManager
- Android Keystore
- Official provider APIs and OAuth integrations

The initial version should remain local-first. A future Spring Boot and PostgreSQL backend may be introduced if multi-device synchronization or additional integrations become necessary.

## 14. Development and implementation sequence

The implementation should follow these stages.

### Phase 1 — Financial foundation

- Account management
- Transaction management
- Double-entry ledger
- Expense and income classification
- Self-transfer handling
- Credit card accounting
- Basic net-worth calculation

### Phase 2 — SMS integration

- Existing SMS history scan
- Automatic incoming SMS detection
- Financial message parser
- SMS observation storage
- Review and approval workflow
- Duplicate prevention

### Phase 3 — Gmail integration

- Google OAuth
- Gmail read-only access
- Full mailbox history scan
- Pagination and checkpoints
- Rate limiting
- Financial email parser
- Email observation storage

### Phase 4 — Cross-source reconciliation

- SMS/email matching
- Duplicate detection
- Transaction reference matching
- Canonical financial events
- Confidence-based review workflow

### Phase 5 — Investment integrations

- Zerodha holdings
- Groww mutual funds
- PhonePe gold and silver
- Source authentication
- Holdings normalization
- Price and NAV refresh
- Historical valuation

Each integration must be validated against the provider's actual API and access restrictions before implementation.

### Phase 6 — Advanced financial dashboard

- Total net worth
- Asset allocation
- Investment performance
- Monthly expenses
- Cash flow
- Credit card outstanding
- Historical net-worth charts

### Phase 7 — Reliability and security

- Encryption
- Background job recovery
- Reconciliation testing
- Ledger integrity testing
- Data export and backup
- Error handling
- Privacy review

## 15. Acceptance criteria

FinVault should not be considered complete until the following conditions are satisfied.

### Transaction management

- [ ] An SMS-only transaction is captured.
- [ ] An email-only transaction is captured.
- [ ] A transaction received through both channels is counted once.
- [ ] Self-transfers do not inflate income or expenses.
- [ ] Credit card purchases and settlements are not double-counted.
- [ ] Investments are not treated as ordinary expenses.
- [ ] Refunds and reversals are handled correctly.
- [ ] Uncertain classifications can be reviewed manually.

### Investment management

- [ ] Individual stock holdings are displayed.
- [ ] Individual mutual fund holdings are displayed.
- [ ] Gold and silver holdings are displayed.
- [ ] Current valuations are updated from supported sources.
- [ ] Previous valuations remain available.
- [ ] Failed updates do not overwrite valid values.

### Net worth

- [ ] Assets and liabilities are consolidated.
- [ ] Total net worth is calculated correctly.
- [ ] Credit card liabilities are included.
- [ ] Investment valuation changes are reflected.
- [ ] Transfers between owned accounts do not change net worth.

### Reliability and security

- [ ] Historical SMS scanning resumes after interruption.
- [ ] Gmail scanning resumes from saved checkpoints.
- [ ] All mailbox pages are processed before reporting completion.
- [ ] Duplicate observations do not create duplicate ledger entries.
- [ ] Sensitive stored data is encrypted.
- [ ] Every posted ledger entry balances.
- [ ] Source information and audit history are retained.

## 16. Product principles

The following principles govern all future FinVault development:

1. **Source-first:** Fetch data from original financial platforms wherever supported.
2. **One event, one transaction:** Multiple notifications must not create duplicate financial records.
3. **Complete financial picture:** Assets, liabilities, income, expenses and investments belong in one system.
4. **Review uncertain data:** Never silently convert uncertain observations into confirmed transactions.
5. **Accounting correctness:** Transfers and investment movements must not distort income, expenses or net worth.
6. **Privacy first:** Financial information remains under the user's control.
7. **Historical accuracy:** Preserve financial and valuation history.
8. **Incremental implementation:** Every phase must be tested before the next is introduced.

---

## Final product definition

FinVault is a private, source-connected financial command centre that consolidates investments, bank accounts, expenses, credit, liabilities and net worth into one accurate financial view, using automated data collection, intelligent reconciliation and a unified accounting ledger.
