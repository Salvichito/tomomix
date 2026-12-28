# Tomomix Friends

The friends list: profiles without accounts, friend numbers, requests,
linked devices and recovery codes. It's a Cloudflare Worker with a D1
database, separate from the relay (`Server/relay`), which still carries the
pet connections. It knows nothing about pets, saves, Sync or Premium.

The apps will use `https://friends.tomomix-relay.workers.dev`.

| File | |
| --- | --- |
| `src/index.js` | Profiles, devices, requests, blocks, the web pages |
| `src/player.js` | Who's online: one object per player, holding their phones' sockets |
| `src/invites.js` | Invitations to connect |
| `src/reports.js` | The email about a new report |
| `src/review.js` | The private review page, a Worker of its own (`review.toml`) |
| `src/polite.js` | The nickname word filter. Other languages than English use the word lists "naughty-words" by LDNOOBW, CC BY 4.0; English uses "obscenity", MIT |

## Run it on the Mac

    npm install
    npm run dev        # http://127.0.0.1:8788
    npm test           # in another terminal
    npm run test:playing

The tests move the clock, so they only work against `npm run dev`.

## Put it online

The first time:

    npm install
    npx wrangler login
    npx wrangler d1 create tomomix-friends

That prints a `database_id`: put it in `wrangler.toml`. Then:

    npm run db
    npm run deploy
    openssl rand -hex 32 | tee ~/.tomomix/friends-recovery-key | npx wrangler secret put RECOVERY_KEY

After later changes, only `npm run db` (it does something only when
`migrations/` has a new file) and `npm run deploy`.

**Keep `RECOVERY_KEY` for good.** Recovery codes are worked out from it, so
if it changed, the apps would show players codes that don't work. It must
never be committed.

## Reports

Reports are kept either way. To hear about them and act on them:

1. **The page.** Put the same `database_id` in `review.toml` and run
   `npm run deploy:review`, then give it a password (any user name works
   with it). It refuses everyone until it has one:

       openssl rand -hex 16 | tee ~/.tomomix/friends-review-key | npx wrangler secret put REVIEW_KEY -c review.toml

2. **The email.** Make a free account at resend.com with the address that
   should get the emails (without a domain of your own, Resend only sends
   there) and create an API key. Then `npm run reports` asks for both and
   keeps them as secrets, because this repository is public.

Nothing is automatic: a report only shows up on the page, where you dismiss
it, reset the nickname (hidden until they pick another) or suspend.
Dismissed and handled reports go after 30 days, the history after 90.

`/delete` is the public page to delete a profile with its recovery code,
for people without the app. Google Play asks for that link.

## Switch it off

Set `FRIENDS_ON` to `0` (Cloudflare dashboard > the `friends` Worker >
Settings > Variables, or `wrangler.toml` and deploy). The server then
answers `off` to everything except deleting a profile. A later
deploy goes back to what `wrangler.toml` says.

## What it answers

Every call has `Authorization: Bearer <device id>.<token>`: 32 and 64
lowercase hex digits the phone makes itself, once, and keeps in its secure
storage. If an answer to one of the first three calls is lost, send it
again with the same pair.

| Call | Body | Does |
| --- | --- | --- |
| `POST /v1/profile` | `nickname, avatar, rules: true, platform, deviceName` | New profile |
| `POST /v1/recover` | `code, platform, deviceName`, maybe `preview: true` or `retire: <device>` | Bring a profile back |
| `POST /v1/pair/CODE` | `platform, deviceName` | Join as a linked device |
| `GET /v1/pair/CODE` | | Whose profile that is (nickname, avatar, friend count) |
| `GET /v1/me` | | Everything the Friends screen shows |
| `PATCH /v1/me` | any of `nickname, avatar, appearOffline, requestsOpen, disabled` | |
| `DELETE /v1/me` | | Delete the profile |
| `POST /v1/me/number` | | New friend number |
| `GET`, `POST /v1/me/recovery` | | Show the recovery code, or make a new one |
| `POST`, `DELETE /v1/pair` | | Make or cancel a pairing code |
| `PATCH`, `DELETE /v1/devices/ID` | `name` | Rename or remove a linked device |
| `POST /v1/requests` | `number` | Ask; `result` is `asked` or `friends` |
| `POST /v1/requests/ID/accept` | | |
| `DELETE /v1/requests/ID` | | Decline or cancel |
| `DELETE /v1/friends/ID` | | |
| `GET`, `POST /v1/blocks` | `id`, maybe `changeNumber: true` | |
| `DELETE /v1/blocks/ID` | | |
| `GET /v1/live` | | WebSocket: open while the app is |
| `POST /v1/invites` | `friend, model` | Invite to connect |
| `GET /v1/invites/ID` | | How it stands |
| `POST /v1/invites/ID/accept` | `model` | |
| `POST /v1/invites/ID/decline`, `/cant`, `/cancel` | | `cant`: no toy here connects with it |
| `POST /v1/invites/ID/room` | `code` | The sender's room on the relay |
| `POST /v1/reports` | `id, reason` | `nickname`, `harassment` or `other` |

On the socket the phone sends `ping` every 12 seconds and
`{"t":"play","model":"ps","busy":false}` when that changes, and
`{"t":"toys","models":["ps","4u"]}` with one model of each kind it can
connect (kept only while the socket is open; friends get it as `toys` in
`/v1/me`, and an app too old to say has none). It gets
`{"t":"news"}` (ask `/v1/me` again), `{"t":"invite","invite":{...}}`,
`{"t":"friend","id":"...","state":"online"}` (or `offline`: a friend came or left) and
`{"t":"passive"}` (another phone took over; say `play` again at the next
press). Without a ping for 30 seconds the player is offline. Close code 4001
means signed out or disabled, 4000 replaced by a newer socket.

An invitation's `state` is `open` (with `seconds` left), `accepted` (then
`code` once the room is open), `unavailable` (the sender's word for declined
or expired), `expired`, `declined`, `cancelled`, `cant` or `ended`.

`avatar` is `{color, eyes, nose, mouth}`: names of parts, lowercase. An app
that doesn't know a name draws its plain part.

Errors are `{"error": "<word>"}`: `signed_out` (removed device or deleted
profile), `off`, `slow_down`, `suspended`, `rename` (must pick a new
nickname), `disabled`, `nickname`, `avatar`, `rules`, `platform`, `number`,
`yourself`, `unavailable`, `already_friends`, `friends_full`,
`requests_full`, `blocks_full`, `devices_full`, `no_code`, `no_request`,
`cooldown` (with `seconds`), `one_at_a_time`, `no_invite`, `too_long`, `bad_request`, `not_found`, `try_again`, `trouble`.
`unavailable` never says why: an unknown number, a block, requests switched
off and a full list all look the same.
