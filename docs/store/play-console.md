# FinVault: Play Console answers (v1.0.0)

Draft answers for every Play Console section, based on what the v1 build actually does. Replace `SUPPORT_EMAIL` and `DEVELOPER_NAME` before submitting.

Facts these answers rely on (checked in the code on 5 Dec 2026):
- No account, no sign-in, no ads, no analytics or crash-reporting SDK.
- Release permissions: `INTERNET`, `ACCESS_NETWORK_STATE`, `WAKE_LOCK`, `RECEIVE_BOOT_COMPLETED`, and `WRITE_EXTERNAL_STORAGE` (Android 9 and older only). No SMS, contacts, location, camera or microphone.
- SMS and Gmail import are switched off (`Features.AUTO_IMPORT = false`) and their permissions aren't in the manifest.
- Network calls only fetch public prices (AMFI, NSE, IBJA, gold-api, open.er-api, CoinGecko, Yahoo Finance), all over HTTPS.
- Android cloud backup and device-to-device transfer are blocked. Local backup is an encrypted file in Documents/FinVault.

---

## 1. Store listing (Grow → Store presence → Main store listing)

**App name** (30 max): `FinVault`
Alternative if the name is taken: `FinVault: Money & Net Worth` (27). Search Play for "FinVault" first; other finance apps may use the name.

**Short description** (80 max, this is 76):
> Track spends, card dues, funds and net worth. Your data stays on your phone.

**Full description** (4000 max):
> FinVault keeps all your money in one place: your bank and cash balances, credit card bills, monthly spending and investments, with a clear picture of your net worth.
>
> Private by design
> • No account and no sign-in
> • Your data is stored only on your phone
> • No ads, no tracking
> • Optional encrypted local backup that stays on your phone even if you uninstall the app
>
> Track spending
> • Add expenses, income, transfers and refunds in a few taps
> • See where your money went this month, by category and by account
> • A 6-month spending chart to spot trends
> • A monthly view of what you earned, spent, invested and have left
>
> Stay on top of credit cards
> • See each card's bill due and what you've spent since the last bill
> • Set the billing date and the actual due from your card app
> • Leave EMIs or already-paid spends out of the due
>
> All your investments
> • Mutual funds: search any fund by name (typos are fine) and pick your plan, or import your CAS PDF from CAMS, KFintech or MF Central
> • Indian stocks: search by NSE symbol or company name, or import a CDSL / NSDL CAS
> • Gold and silver at live Indian prices
> • Crypto and US stocks shown in rupees
> • Prices update automatically every day
>
> Net worth at a glance
> Bank and cash, plus investments, minus card dues: one number that shows where you stand.
>
> FinVault is a tracker. It doesn't move money, give investment advice or connect to your bank.

**App category:** Finance
**Tags:** Budget, Expense tracker, Personal finance, Investment tracker (choose what Play offers)
**Contact email:** `SUPPORT_EMAIL` (required, shown publicly)
**Website:** optional
**Privacy policy URL:** where `docs/store/privacy-policy.html` is hosted (see section 9)

**Graphics** (in `docs/store/`):
| Asset | File | Size |
|---|---|---|
| App icon | `icon-512.png` | 512×512 |
| Feature graphic | `feature-graphic.png` | 1024×500 |
| Phone screenshots (2–8) | `screenshots/1-home.png` … `7-fund-search.png` | 1200×2400 (2:1) |

## 2. App content → Privacy policy
Paste the hosted URL of `privacy-policy.html`.

## 3. App content → Ads
**Does your app contain ads?** No.

## 4. App content → App access
**All functionality is available without any access restrictions.** (No login or special access.)

## 5. App content → Content rating (IARC questionnaire)
- Email: `SUPPORT_EMAIL`
- Category: **All Other App Types** (utility/productivity; finance trackers go here)
- Violence, sexuality, language, controlled substances, gambling: **No** to all
- Does the app let users interact or exchange content? **No**
- Does the app share the user's current location with other users? **No**
- Does the app allow users to buy digital goods? **No**
- Is the app a web browser or search engine? **No**
Expected rating: **Everyone / 3+ / PEGI 3**.

## 6. App content → Target audience and content
- Target age groups: **18 and over** only.
- Appeals to children: **No**.

## 7. App content → Data safety
**Does your app collect or share any of the required user data types?** → **No**

Why "No" holds:
- Everything the user enters stays on the device. Google's definition counts data as collected only when it is transmitted off the device.
- AMFI, NSE and metal price downloads send no user data.
- CoinGecko and Yahoo get only the coin names / tickers needed to look up a price, with no amounts and no identifiers, and nothing is stored. This is ephemeral processing to provide the feature, which the Data safety guidance says doesn't have to be declared as collected.

> ⚠️ Your call: if you'd rather be extra cautious, declare **Financial info → Other financial info**: collected, **not** shared, **processed ephemerally**, **required** (needed for crypto / US stock prices), purpose **App functionality**. Both answers are defensible. "No data collected" looks better on the listing.

If you answer **No**, Play still asks:
- **Is all user data encrypted in transit?** Yes (HTTPS only).
- **Do you provide a way for users to request that their data is deleted?** Data is never collected, so there's nothing to request. Users can delete everything on the phone (uninstall or Clear storage).

## 8. App content → Financial features
FinVault offers **none** of the regulated features (no loans, payments, banking, trading, insurance or crypto exchange/wallet).
- Select: **"My app doesn't provide any financial features"**, or, if the form lists it, **"Personal finance / budgeting / expense tracking"** and **"Investment portfolio tracking (no trading)"**.
- No licence documents are needed for tracking-only apps.
- If asked about crypto: **price tracking only**, no buying, selling or storing.

## 9. Other declarations
- **Government apps:** No
- **Health apps:** No (none of the health features)
- **News apps:** No
- **COVID-19 contact tracing / status:** No
- **Advertising ID:** the app doesn't use it. Answer **No**. (Targeting API 33+ means Play asks; no ads or analytics SDK reads it.)
- **Permissions declarations:** none needed. No SMS, call log, all-files or background-location permissions.

## 10. Release (Production or Closed testing → Create release)
- Upload an **AAB** built with your upload key: `sh ./gradlew :app:bundleRelease` (needs `keystore.properties`).
- Play App Signing: accept (Google keeps the app signing key; you keep the upload key).
- **Release name:** `1.0.0 (1)`
- **Release notes:**
  > First release of FinVault.
  > • Track expenses, income, transfers and refunds
  > • Credit card bill due and spends after the bill
  > • Mutual funds, stocks, gold, silver, crypto and US stocks with daily prices
  > • CAS PDF import
  > • Private: no account, data stays on your phone, encrypted local backup
- Countries: **India** to start (prices and CAS formats are India-specific).

Note: new personal developer accounts must run a **closed test with at least 12 testers for 14 days** before production access is granted.

## Hosting the privacy policy (needs a public URL)
Options, pick one:
1. **GitHub Pages:** put `privacy-policy.html` in a public repo or the `docs/` folder and turn on Pages. The FinVault repo (`ashutoshverma27/FinVault`) would need to be public, or use a separate public repo just for the policy.
2. **Google Sites:** paste the text into a free site.
3. Any static host you own.
