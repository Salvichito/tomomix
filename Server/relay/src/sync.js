// Tomomix Sync: keeps each pet's save in one place so a player's own
// phones (iPhone or Android) can hand it to each other. See README.md.
//
// No accounts. A sync group is a random secret that only the player's
// devices hold. From it each device works out:
//   group id   which group this is (the server's name for it)
//   auth       proves a request comes from a device in the group (the
//              server keeps only a hash of it)
//   key        encrypts every save on the phone. Never sent: the server
//              stores scrambled bytes it can't read.
//
// Each pet has at most one "holder", the device playing it. Only the
// holder uploads. Another device takes a pet over when the holder isn't
// playing it (no heartbeat for a while), asks the holder to hand it over
// when it is, or forces it (the holder is lost or offline).
//
// Pairing a new device, without the server ever seeing the secret: the
// group device asks for a 6-letter code, the new device sends a public
// key under that code, the group device seals the secret to that key,
// the new device collects it. The code works once and lasts 10 minutes,
// and wrong guesses are limited per network address.
//
// Requests from a group device carry the headers
//   X-Sync-Group, X-Sync-Auth, X-Sync-Device (the device's own random id)
// All answers are JSON except a pet's save itself (bytes).

const API = "/sync/v1";
const CODE_LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ"; // no I or O
const PAIR_MINUTES = 10;
const MAX_DEVICES = 5;
const MAX_PETS = 40;
const MAX_SAVE = 8 * 1024 * 1024;
const CHUNK = 1024 * 1024;
const MAX_META = 4096;
/// A holder that hasn't sent a heartbeat for this long isn't playing
/// the pet right now, so another device may take it without asking.
// Apps beat every 10 s while a pet is on screen: two missed beats and it isn't being played.
const PLAYING_MS = 25 * 1000;
/// A group nobody opens for this long is deleted.
const IDLE_DAYS = 180;
const JOIN_FAILURES_PER_HOUR = 12;

const GROUP_RE = /^[0-9a-f]{32}$/;
const DEVICE_RE = /^[0-9A-Za-z-]{8,64}$/;
const PET_RE = /^[0-9A-Za-z._~-]{1,80}$/;
const CODE_RE = /^[A-HJ-NP-Z]{6}$/;

const json = (value, status = 200) =>
  new Response(JSON.stringify(value), { status, headers: { "Content-Type": "application/json", "Cache-Control": "no-store" } });
const fail = (status, error) => json({ error }, status);

function newCode() {
  const bytes = crypto.getRandomValues(new Uint8Array(6));
  return Array.from(bytes, (b) => CODE_LETTERS[b % CODE_LETTERS.length]).join("");
}

async function sha256Hex(text) {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text));
  return Array.from(new Uint8Array(digest), (b) => b.toString(16).padStart(2, "0")).join("");
}

/// Handles /sync/v1/... ; null for any other path.
export async function handleSync(request, env) {
  const url = new URL(request.url);
  if (!url.pathname.startsWith(API + "/")) return null;
  const path = url.pathname.slice(API.length);

  // Pairing steps the new device makes (it has no group yet).
  let m = path.match(/^\/pair\/([A-Za-z]{6})\/(join|sealed)$/);
  if (m) {
    const code = m[1].toUpperCase();
    const ip = request.headers.get("CF-Connecting-IP") || "local";
    const limiter = env.SYNC_LIMITS.get(env.SYNC_LIMITS.idFromName(ip));
    if (m[2] === "join") {
      const allowed = await (await limiter.fetch("https://limit/check")).json();
      if (!allowed.ok) return fail(429, "too many tries");
    }
    const pair = env.SYNC_PAIRS.get(env.SYNC_PAIRS.idFromName(code));
    const response = await pair.fetch(new Request(`https://pair/${m[2]}`, { method: request.method, body: request.body, headers: request.headers }));
    if (m[2] === "join" && response.status === 404) await limiter.fetch("https://limit/miss");
    return response;
  }

  // Everything else comes from a device in a group.
  const group = request.headers.get("X-Sync-Group") || "";
  const auth = request.headers.get("X-Sync-Auth") || "";
  const device = request.headers.get("X-Sync-Device") || "";
  if (!GROUP_RE.test(group) || auth.length < 20 || auth.length > 100 || !DEVICE_RE.test(device)) {
    return fail(400, "missing sync headers");
  }
  const authHash = await sha256Hex(auth);

  // The group device's side of pairing: make a code, then seal.
  if (path === "/pair" && request.method === "POST") {
    const stub = env.SYNC_GROUPS.get(env.SYNC_GROUPS.idFromName(group));
    const check = await stub.fetch(groupRequest("/check", "GET", null, authHash, device));
    if (!check.ok) return check;
    for (let i = 0; i < 5; i++) {
      const code = newCode();
      const pair = env.SYNC_PAIRS.get(env.SYNC_PAIRS.idFromName(code));
      const r = await pair.fetch(new Request("https://pair/new", { method: "POST", body: JSON.stringify({ group }) }));
      if (r.status !== 409) return json({ code, minutes: PAIR_MINUTES });
    }
    return fail(503, "busy");
  }
  m = path.match(/^\/pair\/([A-Za-z]{6})(\/seal)?$/);
  if (m) {
    const code = m[1].toUpperCase();
    const pair = env.SYNC_PAIRS.get(env.SYNC_PAIRS.idFromName(code));
    const step = m[2] ? "seal" : "peek";
    const headers = new Headers({ "X-Sync-Group": group });
    const stub = env.SYNC_GROUPS.get(env.SYNC_GROUPS.idFromName(group));
    const check = await stub.fetch(groupRequest("/check", "GET", null, authHash, device));
    if (!check.ok) return check;
    return pair.fetch(new Request(`https://pair/${step}`, { method: request.method, body: request.body, headers }));
  }

  const stub = env.SYNC_GROUPS.get(env.SYNC_GROUPS.idFromName(group));
  const inner = new Request(`https://group${path}${url.search}`, { method: request.method, body: request.body, headers: request.headers });
  inner.headers.set("X-Auth-Hash", authHash);
  inner.headers.set("X-Sync-Device", device);
  return stub.fetch(inner);
}

function groupRequest(path, method, body, authHash, device) {
  return new Request(`https://group${path}`, { method, body, headers: { "X-Auth-Hash": authHash, "X-Sync-Device": device } });
}

/// One sync group: its devices, its pets and their encrypted saves.
export class SyncGroup {
  constructor(ctx, env) {
    this.ctx = ctx;
    this.sql = ctx.storage.sql;
    this.setup();
  }

  setup() {
    this.sql.exec(`CREATE TABLE IF NOT EXISTS info (k TEXT PRIMARY KEY, v TEXT)`);
    this.sql.exec(`CREATE TABLE IF NOT EXISTS devices (id TEXT PRIMARY KEY, name TEXT, platform TEXT, seen INTEGER, lost INTEGER DEFAULT 0)`);
    this.sql.exec(`CREATE TABLE IF NOT EXISTS pets (id TEXT PRIMARY KEY, holder TEXT, version INTEGER, saved_at INTEGER,
      uploaded_at INTEGER, beat INTEGER, ask_by TEXT, ask_at INTEGER, meta TEXT, size INTEGER, chunks INTEGER)`);
    this.sql.exec(`CREATE TABLE IF NOT EXISTS blobs (pet TEXT, idx INTEGER, data BLOB, PRIMARY KEY (pet, idx))`);
  }

  info(k) {
    const row = this.sql.exec(`SELECT v FROM info WHERE k = ?`, k).toArray()[0];
    return row ? row.v : null;
  }

  async fetch(request) {
    const url = new URL(request.url);
    const path = url.pathname;
    const me = request.headers.get("X-Sync-Device");
    const authHash = request.headers.get("X-Auth-Hash");
    const now = Date.now();
    const stored = this.info("auth");

    if (path === "/group" && request.method === "POST") {
      // Turn on sync (or come back with the recovery code): the first
      // device makes the group.
      if (stored && stored !== authHash) return fail(403, "not your group");
      const old = this.sql.exec(`SELECT lost FROM devices WHERE id = ?`, me).toArray()[0];
      if (old && old.lost) return fail(410, "this device was removed");
      if (!stored) {
        // A group deleted earlier starts over (recovery code, or turning sync on again).
        this.sql.exec(`DELETE FROM info WHERE k = 'deleted'`);
        this.sql.exec(`INSERT INTO info (k, v) VALUES ('auth', ?)`, authHash);
      }
      const body = await readJSON(request);
      return this.hello(me, body, now);
    }
    // Deleted on one of its devices: the others hear "deleted" (not "no such group") and turn sync off.
    if (!stored) return this.info("deleted") ? fail(410, "deleted") : fail(404, "no such group");
    if (stored !== authHash) return fail(403, "not your group");
    const dev = this.sql.exec(`SELECT lost FROM devices WHERE id = ?`, me).toArray()[0];
    if (dev && dev.lost) return fail(410, "this device was removed");
    await this.ctx.storage.setAlarm(now + IDLE_DAYS * 86400000);

    if (path === "/check") return json({ ok: true });

    if (path === "/hello" && request.method === "POST") return this.hello(me, await readJSON(request), now);
    if (!dev) return fail(401, "say hello first");
    this.sql.exec(`UPDATE devices SET seen = ? WHERE id = ?`, now, me);

    if (path === "/state" && request.method === "GET") return this.state(now);

    if (path === "/group" && request.method === "DELETE") {
      // Delete my synced data: everything, for every device.
      await this.ctx.storage.deleteAlarm();
      await this.ctx.storage.deleteAll();
      this.setup();
      // A tombstone (one tiny row) so the group's other devices learn it was deleted; gone after IDLE_DAYS.
      this.sql.exec(`INSERT INTO info (k, v) VALUES ('deleted', ?)`, String(now));
      await this.ctx.storage.setAlarm(now + IDLE_DAYS * 86400000);
      return json({ ok: true });
    }

    if (path === "/leave" && request.method === "POST") {
      this.sql.exec(`UPDATE pets SET holder = NULL WHERE holder = ?`, me);
      this.sql.exec(`DELETE FROM devices WHERE id = ?`, me);
      return json({ ok: true });
    }

    let m = path.match(/^\/device\/([^/]+)\/lost$/);
    if (m && request.method === "POST") {
      const other = decodeURIComponent(m[1]);
      if (other === me) return fail(400, "that's this device");
      this.sql.exec(`UPDATE devices SET lost = 1 WHERE id = ?`, other);
      this.sql.exec(`UPDATE pets SET holder = NULL, beat = NULL WHERE holder = ?`, other);
      return json({ ok: true });
    }

    m = path.match(/^\/pet\/([^/]+)(\/[a-z]+)?$/);
    if (m) {
      const id = decodeURIComponent(m[1]);
      if (!PET_RE.test(id)) return fail(400, "bad pet id");
      const pet = this.sql.exec(`SELECT * FROM pets WHERE id = ?`, id).toArray()[0];
      const action = m[2] || "";
      if (action === "" && request.method === "PUT") return this.upload(request, id, pet, me, now);
      if (action === "" && request.method === "GET") return this.download(id, pet);
      if (action === "" && request.method === "DELETE") {
        this.sql.exec(`DELETE FROM pets WHERE id = ?`, id);
        this.sql.exec(`DELETE FROM blobs WHERE pet = ?`, id);
        return json({ ok: true });
      }
      if (!pet) return fail(404, "no such pet");
      if (action === "/take" && request.method === "POST") {
        const body = await readJSON(request);
        const mode = body.mode || "auto";
        const free = !pet.holder || pet.holder === me || this.isGone(pet.holder);
        const idle = !pet.beat || now - pet.beat > PLAYING_MS;
        // Asking a device that isn't playing it (closed, in the background) needs no answer.
        if (free || mode === "force" || idle) {
          // Taken to play it: in use from now (with no beat yet it counted as idle, and another
          // device's automatic take grabbed it straight back).
          this.sql.exec(`UPDATE pets SET holder = ?, beat = ?, ask_by = NULL, ask_at = NULL WHERE id = ?`, me, now, id);
          return json({ taken: true, version: pet.version, from: pet.holder === me ? null : pet.holder });
        }
        if (mode === "ask") this.sql.exec(`UPDATE pets SET ask_by = ?, ask_at = ? WHERE id = ?`, me, now, id);
        return json({ taken: false, holder: pet.holder, beat: pet.beat, now }, 409);
      }
      if (action === "/beat" && request.method === "POST") {
        if (pet.holder !== me) return json({ holder: pet.holder, version: pet.version }, 409);
        this.sql.exec(`UPDATE pets SET beat = ? WHERE id = ?`, now, id);
        const ask = pet.ask_by && now - pet.ask_at < 60000 ? pet.ask_by : null;
        return json({ ok: true, ask });
      }
      if (action === "/release" && request.method === "POST") {
        if (pet.holder === me) {
          // Released because another device asked for it: it goes straight to the asker (marked
          // in use, so no other device's automatic take can grab it before the asker's next poll).
          const asker = pet.ask_by && pet.ask_by !== me && now - pet.ask_at < 60000 && !this.isGone(pet.ask_by) ? pet.ask_by : null;
          this.sql.exec(`UPDATE pets SET holder = ?, beat = ?, ask_by = NULL, ask_at = NULL WHERE id = ?`, asker, asker ? now : null, id);
        }
        return json({ ok: true });
      }
    }
    return fail(404, "not found");
  }

  isGone(device) {
    const row = this.sql.exec(`SELECT lost FROM devices WHERE id = ?`, device).toArray()[0];
    return !row || row.lost;
  }

  hello(me, body, now) {
    const name = String(body.name || "Device").slice(0, 60);
    const platform = body.platform === "android" ? "android" : "ios";
    const known = this.sql.exec(`SELECT id FROM devices WHERE id = ?`, me).toArray()[0];
    if (!known) {
      const count = this.sql.exec(`SELECT COUNT(*) AS n FROM devices WHERE lost = 0`).one().n;
      if (count >= MAX_DEVICES) return fail(409, "too many devices");
      this.sql.exec(`INSERT INTO devices (id, name, platform, seen, lost) VALUES (?, ?, ?, ?, 0)`, me, name, platform, now);
    } else {
      this.sql.exec(`UPDATE devices SET name = ?, platform = ?, seen = ? WHERE id = ?`, name, platform, now, me);
    }
    this.ctx.storage.setAlarm(now + IDLE_DAYS * 86400000);
    return this.state(now);
  }

  state(now) {
    const devices = this.sql.exec(`SELECT id, name, platform, seen FROM devices WHERE lost = 0 ORDER BY seen DESC`).toArray();
    const pets = this.sql.exec(`SELECT id, holder, version, saved_at, uploaded_at, beat, meta, size FROM pets ORDER BY id`).toArray()
      .map((p) => ({ id: p.id, holder: p.holder, version: p.version, savedAt: p.saved_at, uploadedAt: p.uploaded_at,
                     playing: !!p.beat && now - p.beat <= PLAYING_MS, meta: p.meta, size: p.size }));
    return json({ now, devices, pets });
  }

  async upload(request, id, pet, me, now) {
    if (pet && pet.holder && pet.holder !== me && !this.isGone(pet.holder)) {
      return json({ error: "held by another device", holder: pet.holder, version: pet.version }, 409);
    }
    if (!pet) {
      const count = this.sql.exec(`SELECT COUNT(*) AS n FROM pets`).one().n;
      if (count >= MAX_PETS) return fail(409, "too many pets");
    }
    const base = request.headers.get("X-Base-Version");
    // A device that never had the group's copy of a pet (no base) never uploads over it: a
    // placeholder made on joining (a newborn Tomomix) once replaced a grown one this way.
    if (pet && base === null) return json({ error: "newer copy exists", version: pet.version }, 409);
    // A device that doesn't hold the pet may only upload over the copy it
    // last saw (never over a newer one from another device).
    if (pet && pet.holder !== me && (base === null || Number(base) !== pet.version)) {
      return json({ error: "newer copy exists", version: pet.version }, 409);
    }
    const meta = request.headers.get("X-Meta") || "";
    if (meta.length > MAX_META) return fail(413, "meta too big");
    const savedAt = Number(request.headers.get("X-Saved-At")) || now;
    const data = new Uint8Array(await request.arrayBuffer());
    if (data.length === 0 || data.length > MAX_SAVE) return fail(413, "save too big");
    const chunks = Math.ceil(data.length / CHUNK);
    const version = (pet ? pet.version : 0) + 1;
    this.ctx.storage.transactionSync(() => {
      this.sql.exec(`DELETE FROM blobs WHERE pet = ?`, id);
      for (let i = 0; i < chunks; i++) {
        this.sql.exec(`INSERT INTO blobs (pet, idx, data) VALUES (?, ?, ?)`, id, i, data.slice(i * CHUNK, (i + 1) * CHUNK).buffer);
      }
      this.sql.exec(`INSERT INTO pets (id, holder, version, saved_at, uploaded_at, beat, meta, size, chunks)
        VALUES (?, ?, ?, ?, ?, NULL, ?, ?, ?)
        ON CONFLICT(id) DO UPDATE SET holder = excluded.holder, version = excluded.version, saved_at = excluded.saved_at,
          uploaded_at = excluded.uploaded_at, meta = excluded.meta, size = excluded.size, chunks = excluded.chunks`,
        id, me, version, savedAt, now, meta, data.length, chunks);
    });
    return json({ version });
  }

  download(id, pet) {
    if (!pet) return fail(404, "no such pet");
    const parts = this.sql.exec(`SELECT data FROM blobs WHERE pet = ? ORDER BY idx`, id).toArray();
    const out = new Uint8Array(pet.size);
    let at = 0;
    for (const p of parts) {
      const bytes = new Uint8Array(p.data);
      out.set(bytes, at);
      at += bytes.length;
    }
    return new Response(out, { headers: { "Content-Type": "application/octet-stream", "Cache-Control": "no-store",
      "X-Version": String(pet.version), "X-Saved-At": String(pet.saved_at), "X-Meta": pet.meta || "" } });
  }

  /// Nobody opened this group for IDLE_DAYS.
  async alarm() {
    await this.ctx.storage.deleteAll();
    this.setup();
  }
}

/// One pairing code, for 10 minutes or until it's used.
export class SyncPair {
  constructor(ctx) {
    this.ctx = ctx;
  }

  async fetch(request) {
    const step = new URL(request.url).pathname.slice(1);
    const s = this.ctx.storage;
    if (step === "new") {
      if (await s.get("group")) return fail(409, "taken");
      const { group } = await readJSON(request);
      await s.put({ group, created: Date.now() });
      await s.setAlarm(Date.now() + PAIR_MINUTES * 60000);
      return json({ ok: true });
    }
    const group = await s.get("group");
    if (!group) return fail(404, "no such code");
    if (step === "join") {
      // The new device leaves its public key. First come only.
      if (await s.get("joiner")) return fail(404, "no such code");
      const { pub } = await readJSON(request);
      if (typeof pub !== "string" || pub.length < 40 || pub.length > 200) return fail(400, "bad key");
      await s.put("joiner", pub);
      return json({ ok: true });
    }
    if (step === "peek") {
      // The group device waits for the new device's key.
      if (request.headers.get("X-Sync-Group") !== group) return fail(404, "no such code");
      return json({ pub: (await s.get("joiner")) || null });
    }
    if (step === "seal") {
      if (request.headers.get("X-Sync-Group") !== group) return fail(404, "no such code");
      const { pub, box } = await readJSON(request);
      if (typeof pub !== "string" || typeof box !== "string" || box.length > 400) return fail(400, "bad seal");
      await s.put("sealed", { pub, box });
      return json({ ok: true });
    }
    if (step === "sealed") {
      // The new device collects the sealed secret with the key it left.
      const { pub } = await readJSON(request);
      if (!pub || pub !== (await s.get("joiner"))) return fail(404, "no such code");
      const sealed = await s.get("sealed");
      if (!sealed) return json({ waiting: true });
      await s.deleteAlarm();
      await s.deleteAll();
      return json(sealed);
    }
    return fail(404, "not found");
  }

  async alarm() {
    await this.ctx.storage.deleteAll();
  }
}

/// Wrong pairing codes per network address, per hour.
export class SyncLimiter {
  constructor(ctx) {
    this.ctx = ctx;
  }

  async fetch(request) {
    const step = new URL(request.url).pathname;
    const s = this.ctx.storage;
    const now = Date.now();
    let misses = ((await s.get("misses")) || []).filter((t) => now - t < 3600000);
    if (step === "/miss") {
      misses.push(now);
      await s.put("misses", misses);
      await s.setAlarm(now + 3600000);
    }
    return json({ ok: misses.length < JOIN_FAILURES_PER_HOUR });
  }

  async alarm() {
    await this.ctx.storage.deleteAll();
  }
}

async function readJSON(request) {
  try {
    const text = await request.text();
    if (text.length > 16384) return {};
    return text ? JSON.parse(text) : {};
  } catch {
    return {};
  }
}
