# Tomomix relay (internet play)

A tiny Cloudflare Worker that lets two phones (iPhone or Android) connect
their Tamas over the internet. The inviter gets a 6-letter code and a link;
the friend taps the link or types the code. The relay only hands each
phone's messages to the other and keeps nothing. See `src/index.js`.

The apps expect it at `https://relay.tomomix.workers.dev` (worker `relay`
on the Cloudflare account subdomain `tomomix`). If the account ends up
with another subdomain, change that address in:

- `TamaEmu/Core/OnlineLinkSession.swift` (`defaultRelay`)
- `TamaEmu/TamaEmu.entitlements` (`applinks:` entry)
- `Android/app/src/main/java/com/fluorescente/tomomix/core/OnlineLink.kt` (`DEFAULT_RELAY`)
- `Android/app/src/main/AndroidManifest.xml` (the `https` intent filter host)

## Run it on the Mac

    npm install
    npm run dev        # http://127.0.0.1:8787
    npm test           # in another terminal

Point a debug build at it by opening this link on the device:

- iOS Simulator: `xcrun simctl openurl booted "tomomix://devrelay?url=http://127.0.0.1:8787"`
- Android emulator: `adb reverse tcp:8787 tcp:8787`, then
  `adb shell am start -a android.intent.action.VIEW -d "'tomomix://devrelay?url=http://127.0.0.1:8787'" com.fluorescente.tomomix`

`tomomix://devrelay?url=` (empty) goes back to the real relay. Release
builds ignore these links.

## Put it online

    npx wrangler login     # once, opens Cloudflare in the browser
    npm run deploy

## Links that open the app directly

- iPhone: served automatically (`APPLE_APP_ID` in `wrangler.toml`).
- Android: put the app-signing certificate SHA-256 fingerprints in
  `ANDROID_CERT_SHA256` (comma-separated: Play Console > Test and release >
  App integrity > App signing key, plus the upload key), then deploy again.
  Until then, Android opens the link's web page, whose "Open Tomomix"
  button opens the app.

## Cost

Free plan: 100,000 requests a day. A playing pair sends about 60 messages
a second each while the Tamas talk (nothing while idle), and Cloudflare
counts 20 WebSocket messages as one request, so roughly a hundred or more
short connections a day fit. Past that, Workers Paid is $5 a month.
