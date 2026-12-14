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
- [ ] Create the **Google Play Console** account for Liveform Studios (US$25 once,
      https://play.google.com/console/signup). One account for Liveform and Backgammon.
- [ ] Install Xcode (App Store) and Android Studio on the Mac.
- [ ] Create the Android upload keystore and keep it and its password safe (step 4 below).
- [ ] Make sure mail to hello@liveformstudios.com reaches you: it is the support and privacy contact.
- [ ] Pick the store name (see `store/STORE_LISTING.md`), take screenshots, fill in both listings, submit.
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

## Android — Google Play

1. Install **Android Studio** (https://developer.android.com/studio); let it install the SDK + JDK.
2. In this folder: `npm run sync`, then `npx cap open android` (or open the `android/` folder in Studio).
3. Let Gradle sync. Run ▶ on a connected phone (USB debugging on) or an emulator to check it.
4. Create your **upload keystore** once — keep it and its password forever, Play cannot recover it:
   *Build › Generate Signed Bundle / APK › Android App Bundle › Create new…* — or in a terminal:
   ```
   keytool -genkeypair -v -keystore backgammon-upload.jks -alias upload -keyalg RSA -keysize 2048 -validity 10000
   ```
   Store it **outside** the repo (or rely on `.gitignore`, which already ignores `*.jks` in `android/`).
5. *Build › Generate Signed Bundle* → choose the keystore → **release** → produces
   `android/app/release/app-release.aab`.
6. **Play Console** (https://play.google.com/console): *Create app* → name, Game, Free. Complete the
   *Dashboard* checklist: privacy policy URL (https://backgammon.liveformstudios.com/privacy), app access (no login), ads (no), content rating
   questionnaire (Board game, no violence → Everyone), target audience, **Data safety** (no data
   collected/shared), store listing text + graphics: 512×512 icon (`assets/icon.png` — Play wants it
   without rounded corners, which ours is), 1024×500 feature graphic (make one from the board), phone
   screenshots (at least 2, 16:9 or 9:16).
7. *Testing › Internal testing* → create release → upload the `.aab` → add your and Natasha's Google
   accounts as testers → you get an install link within minutes.
8. When happy: *Production › Create release* → upload the same `.aab` → roll out. First review typically
   1–3 days (new developer accounts may require 12+ testers for 14 days on a closed test first — Play
   introduced this for personal accounts in 2023; the console tells you if it applies).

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
