# Releasing to the App Store and Google Play

Backgammon is published by **Liveform Studios**, on the same Apple Developer and Google Play Console
accounts as Liveform. The web app is wrapped with [Capacitor](https://capacitorjs.com) — the same HTML/JS
runs inside a native shell with the app icon, splash screen and store presence. Everything that can be
prepared without the store accounts has been done and is committed:

| Done | Where |
|---|---|
| Capacitor project (`npm install` already run) | `package.json`, `capacitor.config.json`, `build-www.js` |
| iOS Xcode project | `ios/App/` — bundle id `com.liveformstudios.backgammon`, iOS 15+, scene life cycle (iOS 27 requires it), Bluetooth + camera + local-network usage strings, light status bar |
| Nearby over Bluetooth (our own plugin) | `ios/App/App/NearbyPlugin.swift`, `android/.../NearbyPlugin.java`, `js/nearby.js`; test double `js/blesim.js` (open the site with `?blesim` in two tabs) |
| Android Studio project | `android/` — `applicationId` and namespace `com.liveformstudios.backgammon`, Bluetooth (Nearby devices), CAMERA / VIBRATE permissions, all launcher & splash densities |
| App icon (1024) + splash, generated for every size | `assets/`, `ios/App/App/Assets.xcassets`, `android/app/src/main/res` |
| Native-aware app (no service worker in the shell, invite links point to the web URL, no fullscreen toggle) | `js/app.js` (`IS_NATIVE`) |
| Web version (Cloudflare Worker, Liveform Studios account) | https://backgammon.liveformstudios.com — `wrangler.jsonc`, `npm run deploy` |
| Privacy policy (hosted) | https://backgammon.liveformstudios.com/privacy |
| Store text, keywords, screenshot list | `store/STORE_LISTING.md` |

The app id is **`com.liveformstudios.backgammon`** on both stores. It cannot be changed after the first
upload, so do not change it.

## What only Noah can do

- [ ] Enrol **Liveform Studios** in the Apple Developer Program (US$99/year,
      https://developer.apple.com/programs/enroll/). One account for Liveform and Backgammon. Enrolling as an
      organisation needs a D-U-N-S number; as an individual the seller name is your own name.
- [ ] Google Play: a **personal** Play Console account now and an **organisation** one for Liveform Studios
      once the D-U-N-S number arrives (US$25 each, once). Steps in "Android — Google Play" below.
- [ ] Create the Android upload key and `android/keystore.properties` (step B below).
- [x] hello@liveformstudios.com forwards to Noah (Cloudflare Email Routing, set up 15 Dec 2026).
- [ ] Request a free **D-U-N-S number** for Liveform Studios (needed by both organisation accounts).
- [ ] Find **12 testers** with Android phones for the 14-day closed test on the personal account.
- [ ] Fill in the listings (name chosen: **Backgammon: Offline & Friends**; text and graphics are ready), submit.
- [ ] Turn off GitHub Pages for the old address (https://noahbambi1.github.io/backgammon/) when you are
      happy with the new one (repo *Settings › Pages*). Installed web copies from the old address keep
      working offline but no longer update.

## Every release

```bash
node bump.js            # bump the web version (cache busting for the web build)
npm run sync            # copies the web app into www/ and into both native projects
```
For the website: `npm run deploy` (builds `dist/` and deploys with the `personal` wrangler profile).
Then bump the native version numbers: `android/app/build.gradle` → `versionCode` (+1 every upload) and
`versionName`; iOS → in Xcode, target *App* › General › *Version* and *Build*.

## iOS — App Store

1. On the Mac: install Xcode from the App Store, then `sudo gem install cocoapods` (or `brew install cocoapods`).
2. Clone the repo, `npm install`, `npm run sync`, then `npx cap open ios`.
3. In Xcode: select the *App* target › **Signing & Capabilities** → tick *Automatically manage signing*
   and pick the Liveform Studios team (appears once you're enrolled in the Developer Program). The bundle
   identifier is already `com.liveformstudios.backgammon`; leave it.
4. Plug in an iPhone and press ▶ (the Simulator has no Bluetooth, so Nearby needs real phones). Test:
   bot game, online room with another phone, and **Nearby over Bluetooth** — see "Testing Nearby" below.
5. **App Store Connect** (https://appstoreconnect.apple.com): *My Apps › + › New App* — platform iOS,
   name (see `store/STORE_LISTING.md` — "Backgammon" alone will be taken), primary language, bundle id
   (register it under *Certificates, IDs & Profiles* if Xcode hasn't already), SKU e.g. `backgammon-1`.
6. Back in Xcode: set the run destination to *Any iOS Device (arm64)* → **Product › Archive** →
   in the Organizer press **Distribute App › App Store Connect › Upload**. First upload takes ~10 min to process.
7. In App Store Connect fill in the listing: description, keywords, subtitle, support URL
   (https://backgammon.liveformstudios.com), privacy policy URL (https://backgammon.liveformstudios.com/privacy), category Games/Board,
   age rating questionnaire (all "None" → 4+), **App Privacy → Data Not Collected**.
   Export compliance: the app uses only standard encryption (HTTPS/WSS and AES for player messages),
   which is exempt — `ITSAppUsesNonExemptEncryption` is already `false` in Info.plist.
8. **Screenshots** are mandatory: 6.9" iPhone (1320×2868) and 6.5" (1284×2778 or 1242×2688); iPad
   13" (2064×2752) only if you keep iPad enabled. Take them in the Simulator (⌘S saves a PNG at the right
   size). Suggested shots are listed in `store/STORE_LISTING.md`.
9. Optional but recommended: **TestFlight** tab → add yourself and Natasha as internal testers; you get
   the build on your phones within minutes, before review.
10. *Add for Review* → *Submit*. Review usually takes 1–3 days.

Review notes worth adding (the *Notes* field for the reviewer): "Online play uses public MQTT
relay servers; to test, open the app on two devices, Create Room on one and Join with the code on the
other. Nearby mode plays two phones against each other over Bluetooth with no internet: on one device
open Nearby and tap Host a table, on the other open Nearby and tap that table."

Guideline risks to know about: Apple's 4.2 ("minimum functionality") sometimes flags simple web
wrappers — this app has offline play, a real AI opponent, camera-based pairing and native permissions,
which is normally enough. If they ask, point to those features.

## Android — Google Play (first launch)

Plan (Noah, 15 Dec 2026): **two Play accounts**. A *personal* one now, to get testing going, and an
*organisation* one for Liveform Studios for the long term. When the D-U-N-S number arrives, the app moves
to the organisation account with Google's app transfer (same app id, players keep it, ratings and
installs move too: https://support.google.com/googleplay/android-developer/answer/6230247). A personal
account must run a **closed test with at least 12 testers for 14 days** before it can apply for public
release; an organisation account does not.

Already done in the repo: targets Android 16 (API 36, required for new apps since Aug 2026), version
1.0.0 (versionCode 1), release signing read from `android/keystore.properties`, edge-to-edge handled,
store graphics in `store/play/`, all text in `store/STORE_LISTING.md`.

### A. Accounts (Noah; each US$25 once)
1. **Personal:** https://play.google.com/console/signup → *Yourself*. Identity check with ID, plus a
   phone and an Android device to verify. Developer name shown in Play: e.g. "Liveform Studios" is fine
   on a personal account (Play also shows your legal name in the app's *About the developer*).
2. **Organisation:** request a free D-U-N-S number for Liveform Studios first
   (https://www.dnb.com/duns/get-a-duns.html, days to weeks), then sign up again → *An organisation*.
   Apple needs the same D-U-N-S for an organisation developer account, so request it once for both.

**Status, 15 Dec 2026:** the personal account exists (developer name "Liveform Studios", South Africa). *Create
app* was unlocked on 16 Dec 2026, and the app now exists in Play Console. Steps D1 to D4 are done:
version 1.0.0 (versionCode 1) is on internal testing with one tester, Noah's own account. Join link:
https://play.google.com/apps/internaltest/4699624726057047977. Noah chose no AI label for the store pictures.
Still to do: the two-phone Bluetooth test, then closed testing with 12 testers (D5). Nothing has been sent for
review. The source is now 1.0.1 (versionCode 2) and has not been uploaded.

**Trader status: declared as a trader, 15 Dec 2026** (Noah's choice), so all countries are open. The public
developer profile shows the legal name, address, phone number and hello@liveformstudios.com. Each app also
needs its own trader status, and a Terms of Service link where applicable, on Play Console's *App content* page:
use https://backgammon.liveformstudios.com/terms. Update the terms before adding ads or purchases.

### B. Upload key (Noah; once, ever)
Run in your own Terminal. It asks for a password: pick one, store it in your password manager. If the key
or password is lost, Play support can reset the upload key, but it takes days.
```bash
mkdir -p ~/keys && keytool -genkeypair -v -keystore ~/keys/backgammon-upload.jks -alias upload -keyalg RSA -keysize 2048 -validity 10000
```
The key was made on 15 Dec 2026 and lives at `~/keys/backgammon-upload.jks`. Then run this in your own Terminal. It
asks for the password, checks it, and writes `android/keystore.properties` (git-ignored, readable only by you):
```bash
~/Development/backgammon/android/setup-signing.sh
```
Back the `.jks` file up somewhere safe (not in git).

### C. Build the bundle (anyone with the key file on this Mac)
```bash
cd ~/Development/backgammon && npm run sync && cd android && ./gradlew bundleRelease
```
Result: `android/app/build/outputs/bundle/release/app-release.aab`.

### D. Play Console (Noah)
1. *Create app* → name **Backgammon: Offline & Friends**, default language English (UK or US), **Game**,
   **Free**. Accept the declarations (yours to accept).
2. *Set up your app* checklist:
   - Privacy policy: https://backgammon.liveformstudios.com/privacy
   - Sign in details (was "App access"): **Yes**, with notes for the reviewers: no login, and how to join a
     room from a second device (Google counts QR codes and second-device steps).
   - Ads: **No ads**.
   - Content rating: questionnaire → category Game, all answers No (no violence, gambling with real
     money: No; the dice are not gambling) → expect **Everyone / PEGI 3**.
   - Target audience: **13 and over**. Under-13 needs a signed statement of compliance with children's
     privacy laws, and online play exposes names and IP addresses to relays we don't control.
   - Data safety: **No data collected, no data shared**. Encryption in transit: yes. Account deletion:
     not applicable (no accounts).
   - Government app: No. Financial features: None. Health: No. News: No.
3. *Store listing*: name, short description and full description from `store/STORE_LISTING.md`;
   icon `store/play/icon-512.png`; feature graphic `store/play/feature-graphic-1024x500.png`; phone
   screenshots `store/play/phone-*.png`; category **Board**; tags Abstract strategy, Board, Dice; contact e-mail
   hello@liveformstudios.com; website https://backgammon.liveformstudios.com.
4. *Testing › Internal testing* → create release → upload the `.aab` (let Google manage the app signing
   key, the default) → add your own Google account → install from the link on your Android phone and run
   the Nearby test below with a second phone.
5. *Testing › Closed testing* → create a track, upload the same `.aab`, add **at least 12 testers**
   (Google accounts in an e-mail list or Google Group) who opt in from the link and keep the app for
   **14 days**. Ask them to actually play: Google asks how testing went when you apply.
6. After 14 days: *Dashboard › Apply for production* → answer the questions → when approved,
   *Production › Create release* → same `.aab` (or a newer one) → roll out. Review usually 1–7 days.
7. When the organisation account exists: Play Console *Transfer apps* form
   (https://play.google.com/console/developers/app-transfer) to move Backgammon across. Both accounts
   must be fully verified first.

## Making money (Noah's plan, 15 Dec 2026)

1. **Launch free, no ads.** The Data safety form says "no data collected", and the privacy policy matches.
2. **At about 100 downloads, add ads plus a one-time "Remove ads" purchase.** That update needs:
   - an AdMob account (Noah's; terms are his to accept) and a consent prompt for the EU/UK (Google's UMP);
   - Play Billing for the purchase, plus a Google payments merchant profile with Noah's bank details
     (Noah enters those; the same applies to Apple's Paid Apps agreement);
   - a rewritten privacy policy and Data safety form, because ads collect device identifiers;
   - ads never shown during a Nearby game, and never more than one between games.

## Known risk: online play uses free public relays

Online rooms go through three free public MQTT brokers (EMQX, HiveMQ, Eclipse; `js/config.js`). The app
uses all three at once, so one going down costs nothing, but if all three changed their terms or went away,
online play would stop. Fine for the pilot. Later option, only with Noah's yes: our own small relay on the
Liveform Studios Cloudflare account. Nearby (Bluetooth) and the other modes do not depend on any server.

## Testing Nearby (Bluetooth) before a release

Needs two real phones: Simulator and emulators without a shared virtual radio cannot do Bluetooth.
Install the build on both (iPhone + Android is the most important pair), then on each:
1. Flight mode on, Bluetooth on, Wi-Fi off.
2. Phone A: Nearby › Host a table (allow Bluetooth / Nearby devices when asked). Phone B: Nearby, the
   table appears within a second or two, tap it. The game starts on both.
3. Play a few moves. Walk apart until the "reconnecting" banner shows, come back: the game carries on.
   Lock one phone for a few seconds and unlock it: same. Both phones keep their screens on during a game.
4. Swap roles (B hosts) and repeat once.

## No Mac?

- **Codemagic** (https://codemagic.io, free tier) or **Ionic Appflow** build and upload iOS apps from
  the repo in the cloud; you still need the Apple Developer membership, and you upload your signing
  certificate/keys to them.
- **Rent a Mac** for a day (MacinCloud, MacStadium) — cheapest way to do the Xcode steps yourself.
- A friend's Mac works fine: everything is in git; they only need Xcode and your Apple ID logged in.

## Local checks before any upload

```bash
npm test                # rules + AI tests
node build-www.js       # www/ must contain index.html, js/, css/, vendor/, icons/
```
Play the web build at https://backgammon.liveformstudios.com — the native shell runs the identical code.
