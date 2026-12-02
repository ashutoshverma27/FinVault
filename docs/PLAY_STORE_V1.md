# Play Store v1 checklist

## Build
1. Create an upload key once (keep the .jks and passwords safe; never commit them):
   `keytool -genkeypair -v -keystore finvault-upload.jks -keyalg RSA -keysize 2048 -validity 10000 -alias upload`
2. Create `keystore.properties` in the project root (git-ignored):
   ```
   storeFile=finvault-upload.jks
   storePassword=...
   keyAlias=upload
   keyPassword=...
   ```
3. `./gradlew :app:bundleRelease` → `app/build/outputs/bundle/release/app-release.aab`
4. Enable **Play App Signing** when creating the app (default).
5. Each new upload: bump `versionCode` in `app/build.gradle.kts`.

## Play Console — App content
- **Privacy policy**: host `docs/PRIVACY_POLICY.md` publicly (GitHub Pages / Google Sites) and paste the URL.
- **App access**: "All functionality is available without special access".
- **Ads**: No ads.
- **Content rating**: questionnaire → Utility / productivity; no objectionable content.
- **Target audience**: 18+.
- **Data safety**: no data collected or shared (all data is on-device; price requests carry no user identifiers);
  data encrypted in transit: yes (HTTPS); users can delete data: yes (in-app / clear storage).
- **Financial features**: select that the app provides **personal finance / budgeting / tracking** only
  (no loans, no payments, no investment trading or advice).
- **Government app / News / Health**: No.

## Store listing
- App name, short description (≤80), full description (≤4000) — don't claim SMS/email auto-tracking in v1.
- 512×512 icon, 1024×500 feature graphic, at least 2 phone screenshots.
- Category: Finance. Contact email.

## Testing requirement (new personal developer accounts)
- Closed testing track with **at least 12 testers opted in for 14 continuous days**, then apply for production access.
