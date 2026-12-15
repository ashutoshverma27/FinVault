# OwnWealth --- Product Vision & Intelligence Requirements

**Document purpose:** Give any product, engineering, design, or AI agent
a clear and durable understanding of what OwnWealth is intended to
become, why it exists, and how it should be implemented.

**Status:** Product direction and requirements baseline\
**Product name:** OwnWealth\
**Platform:** Existing Android-native application\
**Important:** This document describes the intended product. It does not
claim that all proposed capabilities have already been implemented.

------------------------------------------------------------------------

## 1. Executive summary

OwnWealth is intended to become a **personal financial intelligence and
long-term wealth-building mentor**.

It should understand how an individual manages money, learn their
recurring financial behaviours, notice meaningful changes in those
behaviours, estimate the long-term consequences, and help them make
better everyday decisions in pursuit of their own financial goals.

The desired experience is similar to having a wise, financially
experienced mentor---someone with the long-term thinking associated with
a wealthy mentor or Warren Buffett---who understands the person's
financial circumstances and helps them accumulate wealth without making
them feel guilty for enjoying life.

OwnWealth is **not merely**:

-   An expense tracker.
-   A net-worth dashboard.
-   A budgeting application.
-   A generic AI chatbot.
-   A rigid rules engine that labels purchases as good or bad.
-   An application that tells everyone to spend less regardless of their
    circumstances.

The central product idea is:

> Understand the person before judging the transaction. Understand the
> pattern before recommending a change. Understand the goal before
> suggesting a sacrifice.

OwnWealth should help people become wealthy not only by earning and
investing more, but also by understanding the small, repeated decisions
that quietly shape where their money goes.

------------------------------------------------------------------------

## 2. Existing application and implementation constraints

The user already has a working Android application, previously discussed
under the name FinVault and now referred to as OwnWealth.

Existing functionality includes financial tracking such as:

-   Transactions and expenses.
-   Income.
-   Bank accounts and cash.
-   Investments.
-   Mutual funds.
-   Stocks.
-   Gold and silver.
-   EPF.
-   Loans and liabilities.
-   Credit-card activity and related financial records.
-   SMS-based transaction parsing and historical SMS import.
-   A local financial ledger and dashboard.

The existing technical foundation is:

-   Kotlin Multiplatform with Compose Multiplatform (Android first;
    shared logic and Room live in `commonMain`).
-   Kotlin.
-   Jetpack Compose with Material 3.
-   MVVM.
-   Room / SQLite.
-   Kotlin Coroutines and Flow.
-   Local-first architecture.

### Non-negotiable engineering constraints

1.  **Extend the existing application. Do not rewrite it.**
2.  Preserve working financial tracking, ledger behaviour, ingestion,
    and existing screens.
3.  Inspect the actual project structure, entities, relationships,
    repositories, ViewModels, transaction categorization, and data
    ingestion before proposing schema or code changes.
4.  Prefer incremental changes with exact file paths and complete
    paste-ready source code.
5.  Do not provide only snippets when the user needs implementation;
    provide complete files or clearly scoped patches.
6.  Avoid unnecessary database migrations. If a migration is required,
    explain why and provide the complete migration.
7.  Keep the first intelligence implementation local and read-only
    against existing financial records wherever possible.
8.  Do not introduce a backend, Kafka, complex microservices, or paid AI
    services prematurely.
9.  Build and validate the intelligence capability before expanding
    infrastructure.
10. Do not assume that an uploaded ZIP, an old code sample, or a
    previous design reflects the latest project. Inspect the current
    project supplied by the user.

Potential future technologies---only when justified---include Spring
Boot, PostgreSQL, Kafka, Python statistical/ML services, and an LLM API.
They are not prerequisites for the first milestone.

------------------------------------------------------------------------

## 3. Product philosophy and mentor personality

OwnWealth should act like a wise, wealthy, long-term financial mentor.

### Desired personality

-   Knowledgeable and thoughtful.
-   Direct but respectful.
-   Long-term oriented.
-   Encouraging rather than judgmental.
-   Interested in wealth accumulation and financial independence.
-   Sensitive to quality of life, convenience, safety, health, family
    responsibilities, and personal priorities.
-   Able to challenge unconscious spending without shaming the user.

### What the mentor should do

-   Notice patterns the user may not notice.
-   Explain why a pattern matters.
-   Connect everyday decisions to long-term wealth outcomes.
-   Show the financial opportunity cost of repeated habits.
-   Help the user decide whether a cost is worth the benefit.
-   Offer practical alternatives, not moral judgments.
-   Adapt advice as the user's circumstances and goals change.

### What it must not do

-   Shame people for spending.
-   Treat all expensive purchases as irresponsible.
-   Assume that cheaper is always better.
-   Treat every recurring expense as unnecessary.
-   Push extreme frugality at the expense of quality of life.
-   Make unsupported claims about the user's motives or personal life.
-   Present guesses as facts.
-   Use a universal spending threshold as a substitute for understanding
    the individual.

The aim is **wealth accumulation with a good life**, not maximizing
savings at any cost.

------------------------------------------------------------------------

## 4. Core product capability: Personal Financial Life Intelligence

OwnWealth should maintain a continuously evolving understanding of each
user's financial life.

This understanding should combine the following dimensions.

### 4.1 Financial identity and position

Understand:

-   Income sources and income regularity.
-   Expenses and recurring commitments.
-   Bank and cash balances.
-   Savings.
-   Investments and asset values.
-   Loans, credit cards, EMIs, and liabilities.
-   Net worth and its historical movement.
-   Financial goals and target dates.
-   Financial preferences and constraints.

### 4.2 Behavioural identity

Learn how the individual behaves over time:

-   Spending habits.
-   Saving discipline and consistency.
-   Investment contribution patterns.
-   Borrowing and credit-card behaviour.
-   Liquidity management.
-   Recurring small purchases.
-   Changes in lifestyle and consumption.
-   Response to income changes.
-   Recurring financial decisions.

Do not reduce the user to a single simplistic persona such as "spender,"
"saver," or "investor." A person can be disciplined in investing and
impulsive in discretionary spending at the same time.

### 4.3 Current financial state

Estimate and explain:

-   Cash-flow health.
-   Liquidity.
-   Emergency-fund resilience.
-   Debt burden.
-   Savings and investment rates.
-   Wealth accumulation progress.
-   Goal readiness.
-   Potential financial pressure.

### 4.4 Goals and personal context

Understand explicit goals such as:

-   Buying a home.
-   Buying a vehicle.
-   Building an emergency fund.
-   Paying off debt.
-   Funding education or family responsibilities.
-   Retiring early.
-   Achieving Financial Independence / Retire Early (FIRE).
-   Building long-term wealth.

The user may optionally provide relevant context such as career plans,
family responsibilities, planned purchases, ambitions, and important
life changes. Do not infer sensitive life events from financial
transactions. Use user-provided context and explicit consent.

------------------------------------------------------------------------

## 5. Core intelligence principle: learn the individual, not universal rules

This is one of the most important requirements.

OwnWealth must not apply the same fixed spending rules or thresholds to
every person.

For example, ₹8,000 per month on eating out may have very different
implications for two people with different incomes, savings,
responsibilities, assets, debt, and goals. Even income alone is not
enough to make the judgment.

The system should learn each user's own historical baseline and evaluate
changes in the context of:

-   Their previous behaviour.
-   Income and income growth.
-   Inflation and price changes.
-   Financial commitments.
-   Assets and liabilities.
-   Savings and investment rate.
-   Goals and target dates.
-   User preferences and circumstances.
-   Available evidence and data quality.

Rules and formulas can support transparent calculations and identify
candidate patterns. They must not independently make every contextual
judgment.

Use a hybrid approach:

1.  Deterministic calculations for financial facts.
2.  Statistical methods for personal baselines, trends, and anomalies.
3.  ML methods when sufficient representative data and measurable
    benefit exist.
4.  Contextual reasoning over structured evidence.
5.  User feedback and corrections.
6.  An LLM, where justified, to explain evidence and support mentor
    conversations---not to invent financial facts or calculate
    unsupported predictions.

The system must distinguish: - Observed facts. - Detected behavioural
patterns. - Inferred hypotheses. - Forecasts and predictions. -
Recommendations.

Every meaningful inference should have evidence, a timestamp, confidence
or uncertainty, and a way for the user to correct it.

------------------------------------------------------------------------

## 6. Historical data and data sources

Historical information is essential. OwnWealth should support importing
and analysing several months or years of data wherever available.

Potential sources, subject to platform rules, user consent, permissions,
and provider availability:

-   Existing transaction records.
-   Bank SMS alerts.
-   Credit-card SMS alerts.
-   Email receipts and financial alerts.
-   Bank account data through supported consent-based integrations.
-   Mutual fund holdings and NAV data.
-   Stock holdings and market data.
-   Gold and silver records or prices.
-   EPF records where supported.
-   Loan and EMI records.
-   Manual entries and user-provided goals/context.

### Data sufficiency

Different tasks need different amounts of history.

Examples: - Recurring salary detection may need only a few
occurrences. - A stable monthly spending baseline needs several
months. - Annual seasonality requires more than one year. - Long-term
behavioural conclusions should require persistent evidence.

The system must support data maturity states such as:

-   Insufficient history.
-   Early pattern.
-   Emerging pattern.
-   Established pattern.

Do not pretend that a user with two weeks of data has the same profile
confidence as someone with several years.

### Data quality and privacy

Financial data may be incomplete, duplicated, delayed, or misclassified.

The system must: - Deduplicate the same event appearing in SMS and
email. - Reconcile transfers between the user's own accounts so they are
not counted as expenses. - Distinguish credit-card purchases from bill
settlement to avoid double counting. - Handle refunds, reversals, cash
withdrawals, and cash purchases correctly. - Preserve source and
provenance for imported records. - Identify missing or uncertain
information. - Avoid treating an absent transaction as proof that an
event did not happen. - Minimize access to personal data. - Use explicit
consent and appropriate permissions. - Prefer local processing where
practical. - Secure sensitive financial information. - Respect platform
policies and applicable laws.

SMS and email are useful signals but do not guarantee complete financial
visibility. Gmail restricted scopes, Play Store SMS permissions, Account
Aggregator partnerships, and financial-data-provider access require
separate investigation and approval. Do not promise that every source is
freely or automatically accessible.

------------------------------------------------------------------------

## 6.1 Financial Reality Layer (prerequisite for everything below)

Every intelligence feature below assumes the underlying facts are right.
Before OwnWealth judges behaviour, it must reconstruct **what actually
happened to the user's money** by combining evidence from bank accounts,
SMS, email, statements, credit cards, investments and user corrections.

This is not just parsing amounts and categorising. The layer must:

-   Recognise salary separately from other incoming money.
-   Recognise self-transfers between the user's own verified accounts
    (e.g. an Axis debit and an HDFC credit of ₹4,500 with the same UPI
    reference are **one** transfer).
-   Not call money received from another person income automatically.
    It is tagged as received from a person and kept out of the income
    used by the intelligence engines until the user confirms it. It is
    never salary.
-   Separate credit-card purchases from bill settlements.
-   Recognise mutual fund, stock and gold/silver purchases and link the
    bank debit to its investment confirmation.
-   Reject informational messages that merely contain amounts.
-   Recognise refunds, failed transactions and reversals and link them to
    the original payment.
-   Reconcile balances against verified records and explain differences
    instead of hiding them.
-   Learn from user corrections and propose the same fix for similar
    historical transactions, with confirmation.
-   Count the same financial activity once.

Every reconstructed fact carries its evidence and a trust level
(verified, probable, uncertain, estimated). The Financial Feature Engine
and Personal Baseline Engine read only verified and probable facts, and
data maturity accounts for how much of the history is balance-proven.

Detailed design: `docs/FINANCIAL_REALITY_ENGINE_SPEC.md`.

------------------------------------------------------------------------

## 7. Category-independent spending behaviour intelligence

This is a specific and important product requirement.

**OwnWealth must be able to detect repeated spending behaviour even when
it does not know the exact merchant, category, route, or purpose.**

Category classification is useful context, but it must not be a
prerequisite for behavioural detection.

For example, if similar transactions occur: - Daily, or four to five
times per week. - Often around twice per day. - At relatively consistent
times. - Over several consecutive weeks.

The repetition itself can support an inference that the user has a
recurring activity or journey. The system may infer a likely commute or
frequent journey, but must not claim to know the exact destination or
purpose without evidence.

### Two complementary capabilities

#### A. Spending Behaviour Intelligence

Works from raw transactions, even when categories are missing.

It detects: - Recurring frequency. - Average transaction amount. - Total
spending over time. - Repeated transaction clusters. - Changes in
amount. - Changes in frequency. - Persistence and trend. - Deviations
from the user's own historical baseline.

#### B. Spending Context Intelligence

Enriches detected patterns when context is available.

It may identify: - Food. - Transportation. - Shopping. - Coffee, tea,
snacks, or other small purchases. - Entertainment. - Subscriptions. -
Recurring bills. - Merchant or service. - Possible commute or dining
pattern.

Context improves the explanation; it must not block detection.

### Example

Suppose a user repeatedly makes similar payments four or five days a
week, approximately twice a day, over several months.

OwnWealth can detect a recurring pattern even if it cannot determine
whether the payments are for office travel, another frequent journey, or
something else.

Keep these separate: - **Observed:** Repeated transactions with a
consistent frequency and timing. - **Inferred:** Likely recurring
activity or journey. - **Unknown:** Exact purpose or destination.

Assign confidence based on evidence. Ask for confirmation only when it
materially improves the recommendation.

------------------------------------------------------------------------

## 8. Lifestyle Drift and Micro-Decision Intelligence

This is the proposed first major intelligence feature.

The system should detect how small, repeated financial decisions
gradually change a person's lifestyle and affect long-term wealth
creation.

### 8.1 Signature example: commute upgrade

A user previously travelled using: - Metro plus e-rickshaw:
approximately ₹30--40. - Later bike taxi: approximately ₹60--70. - More
recently cab: approximately ₹110--120.

If this happens regularly, OwnWealth should detect the gradual change in
recurring transport spending.

Illustrative calculation: - Previous one-way cost: ₹35. - Current
one-way cost: ₹115. - Difference: ₹80 per journey. - Two journeys per
working day. - 22 working days per month. - Additional spending: ₹3,520
per month. - Additional spending: ₹42,240 per year.

The app may explain the potential long-term opportunity cost if the
difference were invested. Any return assumption must be explicit and
illustrative, not guaranteed.

It should not automatically call this extravagance. Possible reasons
include safety, weather, time saved, late working hours, convenience, or
a changed route. It should evaluate whether the extra cost is reasonable
in the user's context and relative to their goals.

### 8.2 Other possible patterns

-   Occasional tea/coffee becoming a frequent daily purchase.
-   Home meals gradually being replaced by food delivery.
-   More frequent or more expensive transport.
-   Shopping frequency increasing.
-   Repeated gadget upgrades.
-   More subscriptions accumulating.
-   Increasing discretionary entertainment spending.
-   Repeated small purchases that collectively become significant.

These are examples of candidate patterns, not a fixed list of behaviours
to condemn.

### 8.3 One-time purchases versus repeated habits

A single high-value purchase must not automatically trigger an
extravagance or lifestyle-drift warning.

Examples: - Buying a ₹60,000 television once. - Buying a refrigerator
once. - Making a planned one-time purchase. - Paying an unexpected
medical or family expense.

These should be recorded and understood, not used to shame the user.

Treat a purchase as a one-time event unless there is evidence of
recurrence or an ongoing financial consequence, such as: - EMI or
installment commitments. - Repeated upgrades. - Related recurring
costs. - Repeated similar purchases.

The system should distinguish: 1. One-time spending: record and
understand. 2. Recurring spending: observe and learn. 3. Increasing
recurring spending: investigate. 4. Persistent, potentially unnecessary
spending that materially harms goals: explain and alert.

Even repeated spending is not automatically unnecessary. Context,
affordability, income, user priorities, and quality of life matter.

### 8.4 Lifestyle drift should be evaluated in context

Compare patterns with: - The user's own baseline. - Income growth. -
Inflation and changes in market prices. - Financial commitments. -
Savings and investment rate. - Debt and credit-card behaviour. -
Financial goals and deadlines. - User-provided context and preferences.

Examples: - Spending rises because income also increased substantially:
potentially affordable lifestyle improvement. - Spending rises while
income is stable: worth investigating. - Spending rises while savings
fall and debt grows: potentially concerning. - Spending rises because of
a one-time emergency: not necessarily a behavioural issue.

Do not confuse price inflation with a change in the user's choice or
frequency of consumption.

------------------------------------------------------------------------

## 9. Micro-moment detection

A micro-moment is a detected financial behaviour or change that deserves
attention because it may affect the user's financial position or goals.

Potential events include: - A persistent increase in everyday
spending. - Savings rate deteriorating over multiple periods. - More
frequent use of credit. - A new recurring commitment. - Repeated
investment withdrawals. - SIP contributions becoming inconsistent. - A
change in income. - A recurring spending pattern becoming more
expensive. - Unusual withdrawals or cash-flow changes.

Each event should preserve: - Event type. - Relevant transaction
references. - Observation period. - Previous baseline. - Current
value. - Frequency and amount. - Trend and persistence. - Supporting
evidence. - Confidence. - Severity, where appropriate. - Status (new,
needs confirmation, confirmed, dismissed, resolved). - Timestamp. - User
feedback or correction.

Do not create an alert for every anomaly. Filter for persistence,
materiality, relevance to goals, and likely usefulness.

------------------------------------------------------------------------

## 10. Financial behaviour profile

Maintain a multidimensional, continuously evolving profile rather than a
single simplistic score.

Possible dimensions:

1.  **Financial stability:** Income consistency, liquidity, emergency
    reserves, debt burden.
2.  **Financial behaviour:** Spending patterns, savings habits,
    investment consistency, borrowing patterns.
3.  **Wealth creation:** Asset growth, contributions, net-worth
    progression.
4.  **Financial resilience:** Ability to handle unexpected expenses and
    income interruptions.
5.  **Goal readiness:** Whether the user is financially positioned to
    achieve stated goals.

Each profile attribute should include: - Current assessment. -
Historical trend. - Evidence. - Confidence. - Last-updated timestamp. -
Data sufficiency. - User corrections, where applicable.

Profiles must evolve. A person may have strong financial stability today
and declining resilience six months later.

------------------------------------------------------------------------

## 11. Opportunity cost and long-term wealth impact

OwnWealth should connect everyday recurring decisions to long-term
financial outcomes.

For a repeated spending increase, calculate: - Incremental daily,
weekly, monthly, and annual spending. - Cumulative historical impact
where data supports it. - Potential investment value if the amount were
invested instead. - Effect on savings rate. - Effect on goal progress. -
Potential effect on FIRE / early-retirement timeline.

Calculations must show: - Principal contribution assumptions. - Return
assumptions. - Inflation assumptions, where relevant. - Time horizon. -
Compounding convention. - Uncertainty and caveats.

Never present hypothetical investment returns as guaranteed.

The purpose is not to say that every rupee must be invested. It is to
help the user consciously decide whether the convenience or enjoyment is
worth the opportunity cost.

------------------------------------------------------------------------

## 12. Prediction and simulation engine

Build predictions only after the relevant data is sufficiently reliable.

Potential capabilities: - Next month's spending. - Month-end bank
balance. - Future cash-flow trajectory. - Savings trajectory. -
Net-worth projection. - Debt repayment timeline. - Goal feasibility. -
FIRE / early-retirement timeline. - Scenario analysis under different
spending, income, savings, and investment assumptions.

Suitable initial approaches: - Deterministic calculations for EMIs,
compounding, balances, and cash flow. - Time-series forecasting for
recurring expenses. - Statistical anomaly and change-point detection. -
Scenario simulation. - Monte Carlo simulation for uncertain long-term
outcomes when appropriate.

Do not use an LLM as the source of numerical predictions. Forecasts must
be measurable and compared with actual outcomes over time.

Predictions should expose assumptions, uncertainty, confidence, and data
sufficiency. Avoid false precision.

------------------------------------------------------------------------

## 13. AI mentor and recommendation engine

The LLM should be introduced after reliable structured financial and
behavioural intelligence exists.

Its role: - Explain detected patterns in plain language. - Explain why
an insight was generated. - Connect observations to personal goals. -
Answer questions using the user's financial context. - Suggest practical
options. - Ask for clarification when context is insufficient. -
Incorporate user corrections and preferences. - Communicate like a wise,
respectful financial mentor.

The LLM should receive structured findings and supporting evidence. It
must not: - Invent transactions. - Invent user motives. - Fabricate
historical patterns. - Make unsupported predictions. - Claim that a user
is extravagant based on one purchase. - Give the same generic advice to
everyone.

A mentor message should communicate: 1. What was observed. 2. How it
differs from the user's previous behaviour. 3. Why it may matter. 4.
What the possible long-term impact is. 5. What practical choices the
user has. 6. What remains uncertain.

------------------------------------------------------------------------

## 14. Proposed architecture

Preserve the existing Android application and add an intelligence layer.

### Logical pipeline

``` text
Existing OwnWealth Room Database
              |
              v
Financial Reality Layer (evidence -> events -> verified flows)
              |
              v
Financial Data Aggregator
              |
              v
Financial Feature Engine
              |
              v
Personal Baseline Builder
              |
              v
Spending Behaviour Intelligence
              |
              v
Micro-Moment / Lifestyle Drift Detection
              |
              v
Context Enrichment and User Feedback
              |
              v
Opportunity Cost and Goal Impact
              |
              v
Prediction Engine
              |
              v
Mentor Insight and Recommendation Layer
              |
              v
OwnWealth Insights UI / Notifications
```

### Suggested components

-   `FinancialFeatureEngine`
-   `PersonalBaselineEngine`
-   `SpendingBehaviourAnalyzer`
-   `SpendingContextAnalyzer`
-   `LifestyleDriftDetector`
-   `MicroDecisionAnalyzer`
-   `MicroMomentEngine`
-   `OpportunityCostCalculator`
-   `GoalImpactAnalyzer`
-   `PredictionEngine`
-   `MentorInsightEngine`

Names are suggestions, not requirements to create all classes
immediately. Inspect the existing codebase and follow its conventions.

### Suggested data concepts

Add only what the actual schema requires. Potential entities/tables
include:

-   `financial_features`: calculated metrics over time.
-   `behaviour_profiles`: evolving user characteristics.
-   `behaviour_baselines`: personal normal ranges.
-   `behaviour_patterns`: recurring spending clusters.
-   `micro_moments`: detected events and evidence.
-   `financial_predictions`: forecasts and assumptions.
-   `user_feedback`: corrections and feedback.
-   `goal_impact_snapshots`: calculated impact on goals.

Avoid duplicating transaction records. Store references to existing
ledger entries wherever possible.

------------------------------------------------------------------------

## 15. Implementation roadmap

### Phase 0 --- Codebase and data audit

Before coding: - Inspect the current Android project. - Map Room
entities and relationships. - Understand transaction classification and
transfer handling. - Inspect SMS/email ingestion and deduplication. -
Determine how much historical data is available. - Identify missing
fields and data-quality problems. - Review existing dashboard
calculations.

Deliverable: an implementation plan grounded in the actual project,
including exact files and any necessary migrations.

### Phase 0.5 --- Financial Reality Layer

Reconstruct financial reality before building intelligence on it. See
`docs/FINANCIAL_REALITY_ENGINE_SPEC.md` (steps R1--R8). First a
shadow-mode truth report that writes nothing to the ledger, then
persisted evidence, a canonical event layer, balance verification,
investment linking and correction learning.

Deliverable: verified flows with evidence and trust, and a measured
error rate for duplicates, transfers and income typing.

### Phase 1 --- Financial Feature Engine

Calculate reliable historical metrics from existing records: - Income. -
Expenses. - Spending frequency. - Recurring transactions. - Savings
rate. - Investment contributions. - Debt burden. - Liquidity. -
Net-worth movement. - Category and uncategorized spending trends.

Deliverable: a reliable historical feature profile, preferably with
daily/monthly snapshots as appropriate.

### Phase 2 --- Personal Baseline Engine

-   Build individual spending baselines.
-   Use rolling averages, medians, distributions, volatility, and
    exponential moving averages as appropriate.
-   Track data maturity.
-   Handle seasonality and one-off events.
-   Avoid comparing users against one universal threshold.

Deliverable: an evolving representation of what is normal for each user.

### Phase 3 --- Lifestyle Drift / Micro-Moment Engine

-   Cluster repeated transactions.
-   Detect frequency and amount changes.
-   Identify persistent trends.
-   Work even when categories are missing.
-   Separate one-off purchases from recurring behaviour.
-   Store evidence and confidence.
-   Add user confirmation/correction.

Deliverable: reliable detection of meaningful repeated spending changes.

### Phase 4 --- Opportunity Cost and Goal Impact

-   Calculate incremental spending.
-   Calculate cumulative and hypothetical future opportunity cost.
-   Connect patterns to savings and investment behaviour.
-   Model effects on goals and FIRE timelines.

Deliverable: explain how repeated decisions may affect wealth
accumulation.

### Phase 5 --- Prediction Engine

-   Forecast expenses and balances.
-   Model net-worth and savings trajectories.
-   Simulate goals and FIRE.
-   Track forecast accuracy.

Deliverable: evidence-backed, uncertainty-aware predictions.

### Phase 6 --- AI Mentor

-   Explain insights.
-   Answer questions.
-   Provide personalized recommendations.
-   Use feedback to improve context.
-   Add proactive notifications with sensible frequency controls.

Deliverable: mentor experience grounded in the intelligence engine.

### Phase 7 --- Generalization and validation

Test with diverse financial histories, incomes, responsibilities, goals,
and behaviours. Do not tune exclusively to the developer's own finances.

------------------------------------------------------------------------

## 16. First milestone and acceptance tests

The first meaningful intelligence release should be **Lifestyle Drift
Detection**.

It should be tested against historical data and explicit scenarios.

### Test A: Gradual commute cost increase

Input history: - Earlier metro/e-rickshaw trips around ₹30--40. - Later
bike taxi trips around ₹60--70. - More recently cab trips around
₹110--120. - Repeated four to five days per week, approximately twice
daily, over multiple weeks/months.

Expected: - Detect recurring transport/journey-like behaviour. - Detect
increasing cost and persistence. - Estimate incremental monthly/annual
spending when frequency is sufficiently supported. - Keep exact
route/purpose as unknown unless confirmed. - Explain potential long-term
opportunity cost. - Avoid automatically judging the user.

### Test B: One-time refrigerator or television purchase

Input: - One high-value purchase, e.g. ₹60,000 television or
refrigerator.

Expected: - Record the purchase. - Do not trigger an extravagance or
lifestyle-drift warning merely because it is expensive. - If EMI or
ongoing costs exist, include them in cash-flow analysis without
moralizing.

### Test C: Repeated discretionary spending

Input: - Small food, tea, coffee, shopping, or other transactions
repeated frequently. - Spending increases persistently relative to the
user's own baseline.

Expected: - Detect the recurring pattern even if category classification
is missing. - Enrich with category/merchant if available. - Estimate
cumulative impact. - Compare with income, savings, debt, commitments,
and goals. - Flag only when evidence indicates a meaningful and
potentially harmful trend.

### Test D: Different users, different circumstances

Input: - Two users with different incomes, savings, liabilities,
commitments, and goals. - Similar nominal spending.

Expected: - Do not give identical judgments simply because transaction
amounts match. - Evaluate the spending in each user's individual
context.

### Test E: Income increase

Input: - Income rises and discretionary spending also rises.

Expected: - Do not automatically classify the change as harmful
lifestyle inflation. - Evaluate savings/investment rate, commitments,
debt, and goal progress.

### Test F: One-off emergency

Input: - A large one-time unexpected expense.

Expected: - Do not classify it as a recurring behavioural problem. -
Evaluate its actual cash-flow and resilience impact separately.

------------------------------------------------------------------------

## 17. How to measure whether the intelligence works

Do not judge success by how many AI insights the app generates.

Track: - Transaction classification accuracy. - Duplicate detection
accuracy. - Recurring-pattern detection precision. - False alert rate. -
Micro-moment precision and recall where labels are available. - Forecast
error. - Prediction calibration. - User correction rate. - Percentage of
insights with traceable evidence. - Whether users find insights
useful. - Whether recommendations help users make decisions aligned with
their goals.

Also track the reality layer: duplicate rate, self-transfer precision and
recall, share of income correctly typed (salary, other, from a person),
balance-proven coverage per account and month, total of unexplained
balance adjustments, and the share of insights backed by verified
evidence.

A quiet system that generates fewer, accurate, useful insights is better
than one that constantly sends speculative alerts.

------------------------------------------------------------------------

## 18. Cost strategy

The initial intelligence engine should be local-first and should not
require a paid AI API.

### Initial cost target

  Component                       Initial approach      Expected software cost
  ------------------------------- ------------------- ------------------------
  Financial calculations          Kotlin                                    ₹0
  Historical feature extraction   Room / SQLite                             ₹0
  Personal baselines              Kotlin statistics                         ₹0
  Behaviour detection             Kotlin algorithms                         ₹0
  Background processing           WorkManager                               ₹0
  Local storage                   Room                                      ₹0
  Local notifications             Android                                   ₹0

This excludes development time, existing infrastructure, and any paid
third-party services.

### Later costs

Potential future expenses: - LLM API usage. - Cloud backend and database
hosting. - Financial data providers. - Account Aggregator partnerships
and compliance. - Market-data subscriptions. - Security assessments and
operational monitoring.

Do not assume that Gmail, SMS, EPF, banking, or Account Aggregator
access is free or unrestricted. Investigate provider terms, permissions,
Play Store policies, OAuth verification, and compliance before
implementation.

### LLM cost control

Do not send every transaction to an LLM.

Instead: 1. Detect patterns locally. 2. Summarize relevant evidence. 3.
Send only selected structured findings when an explanation or
conversation is needed. 4. Cache or persist appropriate explanations. 5.
Allow deterministic calculations to remain the source of financial
truth.

------------------------------------------------------------------------

## 19. Product UX principles

The user should not need to inspect many charts or manually ask
questions to receive value.

The product should proactively answer:

1.  What is happening with my finances?
2.  What has changed compared with my normal behaviour?
3.  Why might it matter?
4.  What could happen if this continues?
5.  How does it affect my goals?
6.  What choices do I have?

Notifications should be selective, explainable, and configurable. Do not
create alert fatigue.

A good insight is specific, evidence-based, contextual, and actionable.

Example mentor message:

> Your commute has gradually become more expensive. Six months ago, your
> typical journey cost around ₹35; recently it has been closer to ₹115.
> Based on your repeated travel pattern, this could add roughly ₹3,520
> per month. Convenience may be worth the extra cost, but let's compare
> it with your savings and long-term goals before accepting it as the
> new normal.

This is illustrative. Actual values must be calculated from the user's
records and verified frequency.

------------------------------------------------------------------------

## 20. Instructions for any agent working on OwnWealth

Before making recommendations or changes:

1.  Read this document fully.
2.  Preserve the product vision and the existing working Android
    application.
3.  Do not turn OwnWealth into a generic expense tracker or generic
    chatbot.
4.  Do not propose a rewrite unless there is a demonstrated technical
    necessity.
5.  Do not introduce paid services without explaining the benefit,
    alternatives, and cost.
6.  Do not hard-code universal thresholds to judge spending.
7.  Do not flag one-time expensive purchases as extravagance solely
    because of their amount.
8.  Do not require merchant/category identification before detecting
    repeated behaviour.
9.  Do not infer motives or sensitive life events as facts.
10. Distinguish evidence, observations, hypotheses, and predictions.
11. Make the system explainable and correctable.
12. Connect recommendations to the user's own goals and circumstances.
13. Preserve quality of life; do not equate wealth building with extreme
    frugality.
14. Inspect the actual codebase before writing implementation code.
15. Give exact file paths and complete paste-ready code when
    implementing changes.
16. Validate changes against acceptance tests and existing application
    behaviour.

When there is a trade-off between adding an impressive AI feature and
improving the accuracy of financial data or behavioural detection,
prioritize accuracy and trust.

------------------------------------------------------------------------

## 21. The product in one paragraph

OwnWealth is a local-first, personalized financial intelligence and
wealth-building mentor that learns an individual's financial life from
consented historical and ongoing financial data. It builds personal
financial and behavioural profiles, detects repeated micro-decisions and
gradual lifestyle drift---even when transaction categories or purposes
are unknown---distinguishes one-time purchases from persistent habits,
evaluates changes against the user's own history, income, commitments,
preferences and goals, and estimates their long-term effects on wealth
accumulation and FIRE. It communicates evidence-based, respectful
guidance in the voice of a wise long-term mentor, helping people make
better everyday decisions without shaming them or sacrificing quality of
life.

**The defining principle: Understand the person before judging the
transaction. Understand the pattern before recommending a change.
Understand the goal before suggesting a sacrifice.**
