// Tomomix Friends: profiles without accounts, friend numbers, requests,
// linked devices, recovery, who's online (player.js), invitations
// (invites.js) and reports. The pet connections themselves stay on the relay
// (Server/relay); nothing here knows about pets, saves or Premium.
//
// Every request from a set-up phone carries
//   Authorization: Bearer <device id>.<device token>
// Both are made by the phone, so an answer lost on the way can be asked for
// again. Only a hash of the token is kept.
//
// Answers are JSON. Errors are {"error": "<word>"}; the words are the
// contract with the apps.
import { cleanNickname } from "./names.js";
import { invites } from "./invites.js";
import { mailReports } from "./reports.js";
import { tellFriends } from "./player.js";
export { Player } from "./player.js";

const MAX_FRIENDS = 100;
const MAX_PENDING = 20;
const MAX_DEVICES = 5;
const MAX_BLOCKS = 500;
const REQUEST_DAYS = 30;
const PAIR_MINUTES = 10;
const HOUR = 3600000;
const DAY = 24 * HOUR;
const LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ"; // no I or O, as the other codes
const RECOVERY_LETTERS = "ABCDEFGHJKMNPQRSTVWXYZ0123456789"; // 32 of them

class Refusal extends Error {
  constructor(status, word, more) {
    super(word);
    this.status = status;
    this.body = { error: word, ...more };
  }
}
const refuse = (status, word, more) => { throw new Refusal(status, word, more); };

export default {
  async fetch(request, env, ctx) {
    const url = new URL(request.url);
    try {
      if (!url.pathname.startsWith("/v1/")) return await page(url.pathname, request, env, ctx);
      const body = await answer(request, url, env, ctx);
      if (body instanceof Response) return body;
      return Response.json(body, { headers: { "Cache-Control": "no-store" } });
    } catch (error) {
      if (error instanceof Refusal) return Response.json(error.body, { status: error.status });
      console.error(url.pathname.split("/").slice(0, 3).join("/"), error?.message);
      return Response.json({ error: "trouble" }, { status: 503 });
    }
  },

  async scheduled(event, env) {
    const now = Date.now();
    await env.FRIENDS.batch([
      env.FRIENDS.prepare("DELETE FROM links WHERE state = 'pending' AND expires <= ?").bind(now),
      env.FRIENDS.prepare("DELETE FROM pairs WHERE expires <= ?").bind(now),
      env.FRIENDS.prepare("DELETE FROM limits WHERE resets <= ?").bind(now),
      env.FRIENDS.prepare("DELETE FROM invites WHERE expires <= ?").bind(now - 7 * DAY),
      env.FRIENDS.prepare("DELETE FROM reports WHERE closed <= ?").bind(now - 30 * DAY),
      env.FRIENDS.prepare("DELETE FROM actions WHERE at <= ?").bind(now - 90 * DAY),
    ]);
    await mailReports(env);
  },
};

async function answer(request, url, env, ctx) {
  if (!env.RECOVERY_KEY) throw new Error("RECOVERY_KEY is not set");
  const c = {
    db: env.FRIENDS, env, request, ctx,
    now: env.TEST_CLOCK === "1" && Number(request.headers.get("X-Test-Now")) || Date.now(),
  };
  c.sql = (text, ...values) => c.db.prepare(text).bind(...values);
  const path = url.pathname.slice(4).split("/");
  const route = `${request.method} ${path[0]}`;
  // Leaving always works, even while Friends is switched off.
  if (env.FRIENDS_ON === "0" && !(route === "DELETE me" && path.length === 1)) refuse(503, "off");
  c.body = await readJSON(request);

  // Without a profile yet.
  if (route === "POST profile" && path.length === 1) return createProfile(c);
  if (route === "POST recover" && path.length === 1) return recover(c);
  if (path[0] === "pair" && path.length === 2) {
    if (request.method === "GET") return previewPair(c, path[1]);
    if (request.method === "POST") return joinPair(c, path[1]);
  }

  await signIn(c);
  switch (`${request.method} ${path.map((part, i) => (i && !["number", "recovery", "accept", "decline", "cant", "cancel", "room"].includes(part) ? ":id" : part)).join("/")}`) {
    case "GET live": return goLive(c);
    case "POST invites": return calls.invite(c);
    case "GET invites/:id": return calls.show(c, path[1]);
    case "POST invites/:id/accept": return calls.accept(c, path[1]);
    case "POST invites/:id/decline":
    case "POST invites/:id/cant":
    case "POST invites/:id/cancel": return calls.close(c, path[1], path[2]);
    case "POST invites/:id/room": return calls.room(c, path[1]);
    case "POST reports": return report(c);
    case "GET me": return everything(c);
    case "PATCH me": return changeMe(c);
    case "DELETE me": return deleteProfile(c);
    case "GET me/recovery": return { recovery: await recoveryCode(c.env, c.me.id, c.me.recovery_version) };
    case "POST me/recovery": return newRecovery(c);
    case "POST me/number": return newNumber(c);
    case "POST pair": return newPair(c);
    case "DELETE pair": await c.sql("DELETE FROM pairs WHERE profile = ?", c.me.id).run(); return { ok: true };
    case "PATCH devices/:id": return renameDevice(c, path[1]);
    case "DELETE devices/:id": return removeDevice(c, path[1]);
    case "POST requests": return ask(c);
    case "POST requests/:id/accept": return accept(c, path[1]);
    case "DELETE requests/:id": return dropLink(c, path[1], "pending");
    case "DELETE friends/:id": return dropLink(c, path[1], "friends");
    case "GET blocks": return listBlocks(c);
    case "POST blocks": return block(c);
    case "DELETE blocks/:id": await c.sql("DELETE FROM blocks WHERE blocker = ? AND blocked = ?", c.me.id, path[1]).run(); return { ok: true };
  }
  refuse(404, "not_found");
}

// ---- Who is asking

function credentials(c) {
  const match = (c.request.headers.get("Authorization") || "").match(/^Bearer ([0-9a-f]{32})\.([0-9a-f]{64})$/);
  if (!match) refuse(401, "signed_out");
  return { id: match[1], token: match[2] };
}

async function signIn(c) {
  const { id, token } = credentials(c);
  const row = await c.sql(
    "SELECT p.*, d.token_hash FROM devices d JOIN profiles p ON p.id = d.profile WHERE d.id = ?", id).first();
  // Same answer for a removed device and a deleted profile.
  if (!row || row.token_hash !== (await sha(token))) refuse(401, "signed_out");
  c.device = id;
  c.me = row;
}

/// Friend requests and the like need a profile in good standing.
function needActive(c) {
  if (c.me.status === "suspended") refuse(403, "suspended");
  if (c.me.status === "rename") refuse(403, "rename");
  if (c.me.disabled) refuse(403, "disabled");
}

/// Counts one use of `key`; refuses past `max` in `span`.
async function limit(c, key, max, span) {
  const row = await c.sql(
    `INSERT INTO limits (key, n, resets) VALUES (?1, 1, ?3)
     ON CONFLICT (key) DO UPDATE SET n = CASE WHEN resets <= ?2 THEN 1 ELSE n + 1 END,
       resets = CASE WHEN resets <= ?2 THEN ?3 ELSE resets END RETURNING n`,
    key, c.now, c.now + span).first();
  if (row.n > max) refuse(429, "slow_down");
}

/// A network address, kept only as a keyed hash, and only for the limits.
async function network(c) {
  return (await keyed(c.env, "net:" + (c.request.headers.get("CF-Connecting-IP") || "local"))).slice(0, 24);
}

/// The socket that makes a player online (see player.js).
async function goLive(c) {
  needActive(c);
  if (c.request.headers.get("Upgrade") !== "websocket") refuse(426, "bad_request");
  const headers = new Headers({ Upgrade: "websocket", "X-Device": c.device, "X-Profile": c.me.id });
  return calls.player(c, c.me.id).fetch(new Request("https://player/", { headers }));
}

/// "Something changed, ask again", to a player who is online.
function news(c, id) {
  c.ctx.waitUntil((async () => {
    const row = await c.sql("SELECT online FROM profiles WHERE id = ?", id).first();
    if (row?.online) await calls.tell(c, id, { t: "news" }, "*");
  })().catch(() => {}));
}
const kick = (c, id, device) => c.ctx.waitUntil(calls.player(c, id).kick(device).catch(() => {}));

// ---- Setting up

async function createProfile(c) {
  const again = await alreadyIn(c);
  if (again) return again;
  const device = await deviceFields(c);
  const nickname = nicknameFrom(c.body.nickname);
  const avatar = avatarFrom(c.body.avatar);
  if (c.body.rules !== true) refuse(400, "rules");
  await limit(c, "create:" + (await network(c)), 10, HOUR);
  const id = randomHex(16);
  const recovery = await recoveryCode(c.env, id, 1);
  for (let i = 0; i < 8; i++) {
    const number = randomNumber();
    const [made] = await c.db.batch([
      c.sql(`INSERT OR IGNORE INTO profiles (id, number, nickname, avatar, recovery_hash, created)
             SELECT ?1, ?2, ?3, ?4, ?5, ?6 WHERE NOT EXISTS (SELECT 1 FROM retired_numbers WHERE number = ?2)`,
        id, number, nickname, avatar, await sha(recovery), c.now),
      c.sql("INSERT INTO devices SELECT ?1, id, ?3, ?4, ?5, ?6 FROM profiles WHERE id = ?2",
        device.id, id, device.hash, device.name, device.platform, c.now),
    ]);
    if (made.meta.changes) return welcome(c);
  }
  refuse(503, "trouble");
}

/// The first answer after setting up, linking or recovering.
async function welcome(c) {
  await signIn(c);
  return { ...(await everything(c)), recovery: await recoveryCode(c.env, c.me.id, c.me.recovery_version) };
}

/// The phone asks again because the first answer never arrived.
async function alreadyIn(c) {
  const { id, token } = credentials(c);
  const row = await c.sql("SELECT token_hash FROM devices WHERE id = ?", id).first();
  if (!row) return null;
  if (row.token_hash !== (await sha(token))) refuse(401, "signed_out");
  return welcome(c);
}

async function deviceFields(c) {
  const { id, token } = credentials(c);
  const platform = c.body.platform;
  if (platform !== "ios" && platform !== "android") refuse(400, "platform");
  return { id, hash: await sha(token), platform, name: deviceName(c.body.deviceName) };
}

const deviceName = (value) =>
  (typeof value === "string" ? [...value.replace(/[\p{Cc}\p{Zl}\p{Zp}]/gu, "").trim()].slice(0, 40).join("") : "") || "Device";

function nicknameFrom(value) {
  return cleanNickname(value) ?? refuse(400, "nickname");
}

/// The four parts, by name. The apps draw a plain part for a name they
/// don't know, so new art never breaks an older app.
function avatarFrom(value) {
  const parts = ["color", "eyes", "nose", "mouth"].map((part) => value?.[part]);
  if (!parts.every((name) => typeof name === "string" && /^[a-z0-9-]{1,24}$/.test(name))) refuse(400, "avatar");
  const [color, eyes, nose, mouth] = parts;
  return JSON.stringify({ color, eyes, nose, mouth });
}

// ---- My profile

async function everything(c) {
  const me = c.me.id;
  // Each side through its own index.
  const people = `SELECT l.state, l.asker, l.at, p.id, p.nickname, p.avatar, p.status,
      p.online AND NOT p.appear_offline AND NOT p.disabled AND p.status <> 'suspended' AS online, p.last_model FROM
      (SELECT b AS other, state, asker, at, expires FROM links WHERE a = ?1
       UNION ALL SELECT a, state, asker, at, expires FROM links WHERE b = ?1) l
    JOIN profiles p ON p.id = l.other WHERE l.state = 'friends' OR l.expires > ?2`;
  const [links, devices] = await c.db.batch([
    c.sql(people, me, c.now),
    c.sql("SELECT id, name, platform, added FROM devices WHERE profile = ? ORDER BY added, id", me),
  ]);
  const hidden = c.me.status === "suspended" || c.me.disabled;
  const rows = hidden ? [] : links.results;
  const [friends, invite] = await Promise.all([
    Promise.all(rows.filter((row) => row.state === "friends").map((row) => withStatus(c, row))),
    hidden ? null : calls.current(c),
  ]);
  const pending = rows.filter((row) => row.state === "pending").sort((x, y) => y.at - x.at);
  return {
    me: {
      id: me, number: c.me.number, nickname: c.me.nickname, avatar: JSON.parse(c.me.avatar), status: c.me.status,
      disabled: !!c.me.disabled, appearOffline: !!c.me.appear_offline, requestsOpen: !!c.me.requests_open,
    },
    devices: devices.results.map((row) => ({ ...row, thisDevice: row.id === c.device })),
    invite,
    friends: friends
      .sort((x, y) => (x.state === "offline") - (y.state === "offline") || (x.nickname ?? "").localeCompare(y.nickname ?? "") || (x.id < y.id ? -1 : 1)),
    incoming: pending.filter((row) => row.asker !== me).map(person),
    outgoing: pending.filter((row) => row.asker === me).map(person),
  };
}

/// A friend's row: online, busy or offline, and the toy (its model id).
/// While they're there, also what they can connect with (`toys`; left out
/// for an app too old to say).
/// Only friends marked online are asked for, which keeps this cheap.
async function withStatus(c, row) {
  const now = row.online ? await calls.player(c, row.id).peek(row.id).catch(() => null) : null;
  return { ...person(row), state: now?.state ?? "offline", model: now?.model ?? row.last_model, toys: now?.toys };
}

/// What another player may see. A nickname that was reset stays hidden
/// (null) until its owner picks a new one.
function person(row) {
  return { id: row.id, nickname: row.status === "rename" ? null : row.nickname, avatar: JSON.parse(row.avatar) };
}

async function changeMe(c) {
  const { nickname, avatar, appearOffline, requestsOpen, disabled } = c.body;
  const sets = [];
  const values = [];
  const set = (column, value) => { sets.push(`${column} = ?`); values.push(value); };
  if (nickname !== undefined) {
    if (c.me.status === "suspended") refuse(403, "suspended");
    const name = nicknameFrom(nickname);
    if (c.me.status === "rename" && name === c.me.nickname) refuse(400, "nickname");
    await limit(c, "name:" + c.me.id, 20, DAY);
    set("nickname", name);
    sets.push("status = CASE status WHEN 'rename' THEN 'active' ELSE status END");
  }
  if (avatar !== undefined) set("avatar", avatarFrom(avatar));
  for (const [column, value] of [["appear_offline", appearOffline], ["requests_open", requestsOpen], ["disabled", disabled]]) {
    if (value === undefined) continue;
    if (typeof value !== "boolean") refuse(400, "bad_request");
    set(column, value ? 1 : 0);
  }
  if (!sets.length) refuse(400, "bad_request");
  await c.sql(`UPDATE profiles SET ${sets.join(", ")} WHERE id = ?`, ...values, c.me.id).run();
  if (typeof appearOffline === "boolean" && appearOffline !== !!c.me.appear_offline && c.me.online) {
    c.ctx.waitUntil(tellFriends(c.env, c.me.id, appearOffline ? "offline" : "online").catch(() => {}));
  }
  if (disabled === true) kick(c, c.me.id, "*");
  else c.ctx.waitUntil(calls.tell(c, c.me.id, { t: "news" }, "*"));
  await signIn(c);
  return everything(c);
}

async function newNumber(c) {
  needActive(c);
  await limit(c, "number:" + c.me.id, 5, DAY);
  return { number: await changeNumber(c) };
}

/// Also drops the requests that came in through the old number.
async function changeNumber(c) {
  for (let i = 0; i < 8; i++) {
    const number = randomNumber();
    const [, changed] = await c.db.batch([
      c.sql("INSERT OR IGNORE INTO retired_numbers SELECT number FROM profiles WHERE id = ?", c.me.id),
      c.sql(`UPDATE OR IGNORE profiles SET number = ?1 WHERE id = ?2
             AND NOT EXISTS (SELECT 1 FROM retired_numbers WHERE number = ?1)`, number, c.me.id),
      c.sql("DELETE FROM links WHERE state = 'pending' AND (a = ?1 OR b = ?1) AND asker <> ?1", c.me.id),
    ]);
    if (changed.meta.changes) return number;
  }
  refuse(503, "trouble");
}

async function newRecovery(c) {
  await limit(c, "recovery:" + c.me.id, 10, DAY);
  const version = c.me.recovery_version + 1;
  const recovery = await recoveryCode(c.env, c.me.id, version);
  const done = await c.sql("UPDATE profiles SET recovery_version = ?, recovery_hash = ? WHERE id = ? AND recovery_version = ?",
    version, await sha(recovery), c.me.id, c.me.recovery_version).run();
  if (!done.meta.changes) refuse(409, "try_again");
  return { recovery };
}

async function deleteProfile(c) {
  const me = c.me.id;
  await c.db.batch([
    c.sql("INSERT OR IGNORE INTO retired_numbers SELECT number FROM profiles WHERE id = ?", me),
    c.sql("DELETE FROM links WHERE a = ?1 OR b = ?1", me),
    c.sql("DELETE FROM blocks WHERE blocker = ?1 OR blocked = ?1", me),
    c.sql("DELETE FROM pairs WHERE profile = ?", me),
    c.sql("DELETE FROM limits WHERE key LIKE '%:' || ?", me),
    c.sql("DELETE FROM devices WHERE profile = ?", me),
    c.sql("DELETE FROM invites WHERE sender = ?1 OR receiver = ?1", me),
    c.sql("DELETE FROM reports WHERE reporter = ?1 OR reported = ?1", me),
    c.sql("DELETE FROM actions WHERE profile = ?", me),
    c.sql("DELETE FROM profiles WHERE id = ?", me),
  ]);
  kick(c, me, "*");
  return { ok: true };
}

// ---- Linked devices

async function newPair(c) {
  if (c.me.disabled) refuse(403, "disabled");
  await limit(c, "pair:" + c.me.id, 30, HOUR);
  const { n } = await c.sql("SELECT COUNT(*) AS n FROM devices WHERE profile = ?", c.me.id).first();
  if (n >= MAX_DEVICES) refuse(409, "devices_full");
  for (let i = 0; i < 5; i++) {
    const code = randomLetters(LETTERS, 6);
    const [, , made] = await c.db.batch([
      c.sql("DELETE FROM pairs WHERE profile = ?", c.me.id),
      c.sql("DELETE FROM pairs WHERE code = ? AND expires <= ?", code, c.now),
      c.sql("INSERT OR IGNORE INTO pairs VALUES (?, ?, ?)", code, c.me.id, c.now + PAIR_MINUTES * 60000),
    ]);
    if (made.meta.changes) return { code, expires: c.now + PAIR_MINUTES * 60000 };
  }
  refuse(503, "trouble");
}

async function pairCode(c, typed) {
  const code = typed.toUpperCase();
  if (!/^[A-HJ-NP-Z]{6}$/.test(code)) refuse(404, "no_code");
  await limit(c, "join:" + (await network(c)), 24, HOUR);
  return code;
}

/// Shows whose profile it is before joining, so a phone that already has
/// one can choose. Doesn't use the code up.
async function previewPair(c, typed) {
  const code = await pairCode(c, typed);
  const row = await c.sql("SELECT p.* FROM pairs JOIN profiles p ON p.id = pairs.profile WHERE code = ? AND expires > ?",
    code, c.now).first() ?? refuse(404, "no_code");
  return preview(c, row);
}

async function preview(c, row) {
  const { n } = await c.sql("SELECT COUNT(*) AS n FROM links WHERE (a = ?1 OR b = ?1) AND state = 'friends'", row.id).first();
  return { nickname: row.nickname, avatar: JSON.parse(row.avatar), friends: n };
}

async function joinPair(c, typed) {
  const again = await alreadyIn(c);
  if (again) return again;
  const device = await deviceFields(c);
  const code = await pairCode(c, typed);
  const [added] = await c.db.batch([
    c.sql(`INSERT INTO devices SELECT ?1, profile, ?2, ?3, ?4, ?5 FROM pairs WHERE code = ?6 AND expires > ?5
           AND (SELECT COUNT(*) FROM devices d WHERE d.profile = pairs.profile) < ${MAX_DEVICES}`,
      device.id, device.hash, device.name, device.platform, c.now, code),
    c.sql("DELETE FROM pairs WHERE code = ? AND EXISTS (SELECT 1 FROM devices WHERE id = ?)", code, device.id),
  ]);
  if (!added.meta.changes) {
    const row = await c.sql("SELECT 1 FROM pairs WHERE code = ? AND expires > ?", code, c.now).first();
    refuse(row ? 409 : 404, row ? "devices_full" : "no_code");
  }
  return welcome(c);
}

/// "retire" is a device to remove first, for a profile that is full.
async function recover(c) {
  const again = await alreadyIn(c);
  if (again) return again;
  const device = await deviceFields(c);
  await limit(c, "join:" + (await network(c)), 24, HOUR);
  const typed = typeof c.body.code === "string" ? c.body.code.toUpperCase().replace(/[^A-Z0-9]/g, "") : "";
  const row = await c.sql("SELECT * FROM profiles WHERE recovery_hash = ?", await sha(typed)).first() ?? refuse(404, "no_code");
  if (c.body.preview === true) return preview(c, row);
  const retire = typeof c.body.retire === "string" ? c.body.retire : "";
  const [, added] = await c.db.batch([
    c.sql("DELETE FROM devices WHERE id = ? AND profile = ?", retire, row.id),
    c.sql(`INSERT INTO devices SELECT ?1, id, ?2, ?3, ?4, ?5 FROM profiles WHERE id = ?6 AND recovery_hash = ?7
           AND (SELECT COUNT(*) FROM devices WHERE profile = ?6) < ${MAX_DEVICES}`,
      device.id, device.hash, device.name, device.platform, c.now, row.id, row.recovery_hash),
  ]);
  if (!added.meta.changes) {
    const devices = await c.sql("SELECT id, name, platform, added FROM devices WHERE profile = ? ORDER BY added, id", row.id).all();
    refuse(409, "devices_full", { devices: devices.results });
  }
  return welcome(c);
}

async function renameDevice(c, id) {
  await c.sql("UPDATE devices SET name = ? WHERE id = ? AND profile = ?", deviceName(c.body.name), id, c.me.id).run();
  return everything(c);
}

/// Removing this phone itself is how it leaves the profile. A code the
/// removed device may have made stops working too.
async function removeDevice(c, id) {
  await c.db.batch([
    c.sql("DELETE FROM devices WHERE id = ? AND profile = ?", id, c.me.id),
    c.sql("DELETE FROM pairs WHERE profile = ?", c.me.id),
  ]);
  kick(c, c.me.id, id);
  return { ok: true };
}

// ---- Friends

const pairOf = (x, y) => (x < y ? [x, y] : [y, x]);
const friendCount = (who) => `(SELECT COUNT(*) FROM links WHERE (a = ${who} OR b = ${who}) AND state = 'friends')`;

async function ask(c) {
  needActive(c);
  const number = typeof c.body.number === "string" ? c.body.number.replace(/[\s-]/g, "") : "";
  if (!/^[0-9]{8}$/.test(number)) refuse(400, "number");
  if (number === c.me.number) refuse(400, "yourself");
  await limit(c, "ask:" + c.me.id, 40, HOUR);
  // Unknown, blocked, switched off: always the same answer.
  const them = await c.sql(
    `SELECT id, requests_open FROM profiles p WHERE number = ?1 AND status <> 'suspended' AND disabled = 0
     AND NOT EXISTS (SELECT 1 FROM blocks WHERE (blocker = p.id AND blocked = ?2) OR (blocker = ?2 AND blocked = p.id))`,
    number, c.me.id).first() ?? refuse(404, "unavailable");
  const [a, b] = pairOf(c.me.id, them.id);
  for (let i = 0; i < 2; i++) {
    const link = await c.sql("SELECT * FROM links WHERE a = ? AND b = ? AND (state = 'friends' OR expires > ?)", a, b, c.now).first();
    if (link?.state === "friends") refuse(409, "already_friends");
    if (link?.asker === c.me.id) return { result: "asked" };
    // They asked first: that makes us friends.
    if (link) return accept(c, them.id);
    if (!them.requests_open) refuse(404, "unavailable");
    const pending = (who, mine) => `(SELECT COUNT(*) FROM links WHERE (a = ${who} OR b = ${who})
      AND state = 'pending' AND expires > ?4 AND asker ${mine ? "=" : "<>"} ${who})`;
    const [, made] = await c.db.batch([
      c.sql("DELETE FROM links WHERE a = ? AND b = ? AND state = 'pending' AND expires <= ?", a, b, c.now),
      c.sql(`INSERT OR IGNORE INTO links (a, b, state, asker, at, expires) SELECT ?1, ?2, 'pending', ?3, ?4, ?5
             WHERE ${friendCount("?3")} < ${MAX_FRIENDS} AND ${pending("?3", true)} < ${MAX_PENDING}
             AND ${pending("?6", false)} < ${MAX_PENDING}
             AND NOT EXISTS (SELECT 1 FROM blocks WHERE (blocker = ?1 AND blocked = ?2) OR (blocker = ?2 AND blocked = ?1))`,
        a, b, c.me.id, c.now, c.now + REQUEST_DAYS * DAY, them.id),
    ]);
    if (made.meta.changes) { news(c, them.id); return { result: "asked" }; }
    const count = await c.sql(`SELECT ${friendCount("?1")} AS friends,
      (SELECT COUNT(*) FROM links WHERE (a = ?1 OR b = ?1) AND state = 'pending' AND expires > ?2 AND asker = ?1) AS sent`,
      c.me.id, c.now).first();
    if (count.friends >= MAX_FRIENDS) refuse(409, "friends_full");
    if (count.sent >= MAX_PENDING) refuse(409, "requests_full");
    // Else their list is full, or their request crossed ours: look again.
  }
  refuse(404, "unavailable");
}

async function accept(c, id) {
  needActive(c);
  const [a, b] = pairOf(c.me.id, id);
  // One statement, so two taps can't pass the limit together.
  const done = await c.sql(
    `UPDATE links SET state = 'friends', expires = NULL, at = ?1
     WHERE a = ?2 AND b = ?3 AND state = 'pending' AND asker = ?4 AND expires > ?1
     AND ${friendCount("?4")} < ${MAX_FRIENDS} AND ${friendCount("?5")} < ${MAX_FRIENDS}`,
    c.now, a, b, id, c.me.id).run();
  if (done.meta.changes) { news(c, id); return { result: "friends" }; }
  const [link, mine] = await Promise.all([
    c.sql("SELECT state, asker FROM links WHERE a = ? AND b = ? AND (state = 'friends' OR expires > ?)", a, b, c.now).first(),
    c.sql(`SELECT ${friendCount("?1")} AS n`, c.me.id).first(),
  ]);
  if (link?.state === "friends") return { result: "friends" };
  if (!link || link.asker !== id) refuse(404, "no_request");
  refuse(409, mine.n >= MAX_FRIENDS ? "friends_full" : "unavailable");
}

/// Declining, cancelling and unfriending: gone for both, with no notice.
async function dropLink(c, id, state) {
  const [a, b] = pairOf(c.me.id, id);
  const gone = await c.sql("DELETE FROM links WHERE a = ? AND b = ? AND state = ? RETURNING asker", a, b, state).first();
  if (!gone) return { ok: true };
  await endInvites(c, id);
  // A declined request isn't announced.
  if (state === "friends" || gone.asker === c.me.id) news(c, id);
  return { ok: true };
}

/// No longer friends: an open invitation between the two goes too.
const endInvites = (c, id) => c.sql(
  `UPDATE invites SET state = 'ended', ended = ?1 WHERE state = 'open'
   AND ((sender = ?2 AND receiver = ?3) OR (sender = ?3 AND receiver = ?2))`, c.now, c.me.id, id).run();

async function listBlocks(c) {
  const rows = await c.sql(
    "SELECT p.id, p.nickname, p.avatar, p.status FROM blocks JOIN profiles p ON p.id = blocked WHERE blocker = ? ORDER BY blocks.at DESC",
    c.me.id).all();
  return { blocked: rows.results.map(person) };
}

async function block(c) {
  const id = c.body.id;
  if (typeof id !== "string" || id === c.me.id) refuse(400, "bad_request");
  const [a, b] = pairOf(c.me.id, id);
  const [, made] = await c.db.batch([
    c.sql("DELETE FROM links WHERE a = ? AND b = ?", a, b),
    c.sql(`INSERT OR IGNORE INTO blocks SELECT ?1, id, ?2 FROM profiles WHERE id = ?3
           AND (SELECT COUNT(*) FROM blocks WHERE blocker = ?1) < ${MAX_BLOCKS}`, c.me.id, c.now, id),
  ]);
  if (!made.meta.changes) {
    const there = await c.sql("SELECT 1 FROM blocks WHERE blocker = ? AND blocked = ?", c.me.id, id).first();
    if (!there) refuse(409, "blocks_full");
  }
  await endInvites(c, id);
  news(c, id);
  // "Block and change my friend number".
  if (c.body.changeNumber === true) {
    await limit(c, "number:" + c.me.id, 5, DAY);
    return { ok: true, number: await changeNumber(c) };
  }
  return { ok: true };
}

// ---- Reports (the review page is src/review.js, a Worker of its own)

async function report(c) {
  const { id, reason } = c.body;
  if (typeof id !== "string" || !["nickname", "harassment", "other"].includes(reason)) refuse(400, "bad_request");
  await limit(c, "report:" + c.me.id, 20, DAY);
  // A second report from the same player about the same one adds nothing.
  await c.sql(
    `INSERT INTO reports (id, reporter, reported, nickname, reason, invites, at)
     SELECT ?1, ?2, p.id, p.nickname, ?3, (SELECT COUNT(*) FROM invites WHERE sender = p.id AND receiver = ?2 AND expires > ?5), ?4
     FROM profiles p WHERE p.id = ?6 AND p.id <> ?2
     AND NOT EXISTS (SELECT 1 FROM reports WHERE reporter = ?2 AND reported = ?6 AND nickname = p.nickname AND closed IS NULL)`,
    randomHex(8), c.me.id, reason, c.now, c.now - 7 * DAY, id).run();
  c.ctx.waitUntil(mailReports(c.env));
  return { ok: true };
}

const calls = invites({ refuse, needActive, limit, randomHex: (count) => randomHex(count), person, pairOf });

// ---- Codes and hashes

function randomLetters(letters, count) {
  // Bytes past the last whole run of letters would favor the first ones.
  const cap = 256 - (256 % letters.length);
  let out = "";
  while (out.length < count) {
    for (const byte of crypto.getRandomValues(new Uint8Array(count))) {
      if (byte < cap && out.length < count) out += letters[byte % letters.length];
    }
  }
  return out;
}

const randomNumber = () => randomLetters("0123456789", 8);
const toHex = (bytes) => Array.from(new Uint8Array(bytes), (byte) => byte.toString(16).padStart(2, "0")).join("");
const randomHex = (count) => toHex(crypto.getRandomValues(new Uint8Array(count)));
const bytesOf = (text) => new TextEncoder().encode(text);
const sha = async (text) => toHex(await crypto.subtle.digest("SHA-256", bytesOf(text)));

async function keyed(env, text) {
  const key = await crypto.subtle.importKey("raw", bytesOf(env.RECOVERY_KEY), { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  return toHex(await crypto.subtle.sign("HMAC", key, bytesOf(text)));
}

/// 32 letters. Worked out from the secret each time, never stored, so any
/// linked device can show it and the database alone gives nobody's away.
async function recoveryCode(env, profile, version) {
  const hash = await keyed(env, `recovery:${profile}:${version}`);
  return hash.match(/../g).map((byte) => RECOVERY_LETTERS[parseInt(byte, 16) % 32]).join("");
}

async function readJSON(request) {
  if (request.method === "GET") return {};
  const text = await request.text();
  if (text.length > 4096) refuse(413, "too_long");
  if (!text) return {};
  try {
    const value = JSON.parse(text);
    if (value && typeof value === "object" && !Array.isArray(value)) return value;
  } catch {}
  refuse(400, "bad_request");
}

// ---- Web pages: the friend link, and the files that open it in the app

async function page(path, request, env, ctx) {
  if (path === "/delete") return deletePage(request, env, ctx);
  const friend = path.match(/^\/f\/([0-9]{4})-?([0-9]{4})\/?$/);
  if (friend) return friendPage(friend[1], friend[2], env);
  if (path === "/.well-known/apple-app-site-association") {
    return Response.json({ applinks: { details: [{ appIDs: [env.APPLE_APP_ID], components: [{ "/": "/f/*" }] }] } });
  }
  if (path === "/.well-known/assetlinks.json") {
    return Response.json([{
      relation: ["delegate_permission/common.handle_all_urls"],
      target: {
        namespace: "android_app", package_name: env.ANDROID_PACKAGE,
        sha256_cert_fingerprints: env.ANDROID_CERT_SHA256.split(",").map((print) => print.trim()),
      },
    }]);
  }
  if (path === "/") return new Response("Tomomix Friends\n");
  return new Response("Not found", { status: 404 });
}

/// Looks nothing up, so a link tells nobody whether the number exists.
function friendPage(first, second, env) {
  return web("Add me in Tomomix", `
  <h1>Add a friend in Tomomix</h1>
  <p>Open Tomomix to send a friend request, or type this friend number in Friends:</p>
  <div class="code">${first}-${second}</div>
  <a class="button" href="tomomix://friend?number=${first}${second}">Open Tomomix</a>
  <p>Don't have Tomomix yet?</p>
  <a class="button store" href="${env.APP_STORE_URL}">Get it for iPhone</a>
  <a class="button store" href="${env.PLAY_STORE_URL}">Get it for Android</a>`);
}

/// For someone who no longer has the app. The recovery code is the proof.
async function deletePage(request, env, ctx) {
  let note = "";
  if (request.method === "POST") {
    if (request.headers.get("Origin") !== new URL(request.url).origin) return new Response("Forbidden", { status: 403 });
    const c = { db: env.FRIENDS, env, request, ctx, now: Date.now() };
    c.sql = (text, ...values) => c.db.prepare(text).bind(...values);
    try {
      await limit(c, "join:" + (await network(c)), 24, HOUR);
      const code = String((await request.formData()).get("code") || "").toUpperCase().replace(/[^A-Z0-9]/g, "");
      c.me = await c.sql("SELECT * FROM profiles WHERE recovery_hash = ?", await sha(code)).first();
      if (c.me) await deleteProfile(c);
      note = c.me ? "Your Friends profile is deleted." : "That code doesn't match a profile.";
    } catch (error) {
      if (!(error instanceof Refusal)) throw error;
      note = "Too many tries. Please wait an hour.";
    }
  }
  return web("Delete a Friends profile", `
  <h1>Delete your Friends profile</h1>
  ${note ? `<p><strong>${note}</strong></p>` : ""}
  <p>In Tomomix: Friends, My Profile, Delete Profile.</p>
  <p>If you no longer have the app, type your recovery code. This deletes your nickname, avatar, friend number, friends, requests and reports for good. Your pets aren't affected.</p>
  <form method="post"><input name="code" autocomplete="off" autocapitalize="characters" required aria-label="Recovery code">
  <button class="button">Delete Profile</button></form>`);
}

function web(title, body) {
  const html = `<!DOCTYPE html>
<html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="robots" content="noindex">
<title>${title}</title>
<style>
  body { font: 17px/1.45 -apple-system, system-ui, sans-serif; margin: 0; padding: 32px 24px; text-align: center;
         background: #fff6fa; color: #2b2230; }
  h1 { font-size: 26px; margin: 24px 0 8px; }
  .code { font: 700 34px/1 ui-monospace, monospace; letter-spacing: 3px; margin: 20px 0; }
  .button { display: block; box-sizing: border-box; width: 100%; max-width: 350px; border: 0; font: inherit; margin: 14px auto; padding: 15px; border-radius: 14px;
             background: #e8467c; color: #fff; text-decoration: none; font-weight: 600; }
  input { font: 17px ui-monospace, monospace; width: 100%; max-width: 350px; box-sizing: border-box; padding: 13px; border-radius: 12px; border: 1px solid #e3d3dc; }
  .store { background: #fff; color: #2b2230; border: 1px solid #e3d3dc; }
  p { color: #6d5f73; max-width: 360px; margin: 8px auto; }
</style></head>
<body>${body}
</body></html>`;
  return new Response(html, { headers: { "Content-Type": "text/html; charset=utf-8", "Cache-Control": "no-store" } });
}
