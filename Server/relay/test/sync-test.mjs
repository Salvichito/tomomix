// Checks Tomomix Sync end to end. Start the worker first with `npm run dev`,
// then `npm run test:sync` (or RELAY=https://... for the live one).
const base = (process.env.RELAY || "http://127.0.0.1:8787") + "/sync/v1";
let failures = 0;
const check = (ok, what) => { console.log(`${ok ? "ok  " : "FAIL"} ${what}`); if (!ok) failures++; };
const hex = (b) => Array.from(new Uint8Array(b), (x) => x.toString(16).padStart(2, "0")).join("");
const b64 = (b) => Buffer.from(b).toString("base64");
const sha = async (s) => new Uint8Array(await crypto.subtle.digest("SHA-256", typeof s === "string" ? new TextEncoder().encode(s) : s));
const cat = (a, b) => { const o = new Uint8Array(a.length + b.length); o.set(a); o.set(b, a.length); return o; };

// What every device derives from the group secret (same as the apps).
async function derive(secret) {
  const enc = new TextEncoder();
  return {
    group: hex(await sha(cat(enc.encode("tomomix-sync-group"), secret))).slice(0, 32),
    auth: Buffer.from(await sha(cat(enc.encode("tomomix-sync-auth"), secret))).toString("base64url"),
  };
}
function device(keys, id) {
  const headers = { "X-Sync-Group": keys.group, "X-Sync-Auth": keys.auth, "X-Sync-Device": id };
  return async (method, path, body, extra = {}) => {
    const r = await fetch(base + path, { method, headers: { ...headers, ...extra },
      body: body === undefined ? undefined : body instanceof Uint8Array ? body : JSON.stringify(body) });
    const type = r.headers.get("Content-Type") || "";
    return { status: r.status, headers: r.headers, body: type.includes("json") ? await r.json() : new Uint8Array(await r.arrayBuffer()) };
  };
}

const secret = crypto.getRandomValues(new Uint8Array(20));
const keys = await derive(secret);
const phone = device(keys, "phone-1234-abcd");
let r = await phone("POST", "/group", { name: "iPhone", platform: "ios" });
check(r.status === 200 && r.body.devices.length === 1, "turn on sync makes the group");

r = await device({ ...keys, auth: "x".repeat(43) }, "intruder-1234")("GET", "/state");
check(r.status === 403, "a wrong key is refused");

// Pairing.
r = await phone("POST", "/pair");
const code = r.body.code;
check(/^[A-HJ-NP-Z]{6}$/.test(code), `phone gets a pairing code (${code})`);
const joinerKeys = await crypto.subtle.generateKey({ name: "ECDH", namedCurve: "P-256" }, true, ["deriveBits"]);
const joinerPub = b64(await crypto.subtle.exportKey("raw", joinerKeys.publicKey));
r = await fetch(`${base}/pair/${code.toLowerCase()}/join`, { method: "POST", body: JSON.stringify({ pub: joinerPub }) });
check(r.status === 200, "new device joins with the code");
r = await fetch(`${base}/pair/${code}/join`, { method: "POST", body: JSON.stringify({ pub: joinerPub }) });
check(r.status === 404, "the code works only once");
r = await phone("GET", `/pair/${code}`);
check(r.body.pub === joinerPub, "phone sees the new device's key");
r = await fetch(`${base}/pair/${code}/sealed`, { method: "POST", body: JSON.stringify({ pub: joinerPub }) });
check((await r.json()).waiting === true, "new device waits for the seal");
r = await phone("POST", `/pair/${code}/seal`, { pub: "A".repeat(88), box: "sealed-secret-bytes" });
check(r.status === 200, "phone seals the secret");
r = await fetch(`${base}/pair/${code}/sealed`, { method: "POST", body: JSON.stringify({ pub: joinerPub }) });
check((await r.json()).box === "sealed-secret-bytes", "new device collects the sealed secret");
r = await fetch(`${base}/pair/${code}/sealed`, { method: "POST", body: JSON.stringify({ pub: joinerPub }) });
check(r.status === 404, "the seal is gone once collected");

const pixel = device(keys, "pixel-5678-efgh");
r = await pixel("POST", "/hello", { name: "Pixel", platform: "android" });
check(r.status === 200 && r.body.devices.length === 2, "second device says hello");

// Upload, hand-off.
const save = new Uint8Array(2_500_000).map((_, i) => (i * 7919) & 255);
r = await phone("PUT", "/pet/tomomix", save, { "X-Saved-At": "1000", "X-Meta": "meta1" });
check(r.status === 200 && r.body.version === 1, "phone uploads the pet (2.5 MB, chunked)");
r = await pixel("GET", "/pet/tomomix");
check(r.body.length === save.length && r.body.every((b, i) => b === save[i]) && r.headers.get("X-Meta") === "meta1", "pixel downloads the same bytes");
r = await pixel("PUT", "/pet/tomomix", new Uint8Array([1]));
check(r.status === 409, "pixel can't upload a pet the phone holds");
r = await phone("POST", "/pet/tomomix/beat");
check(r.body.ok && r.body.ask === null, "phone is playing it");
r = await pixel("POST", "/pet/tomomix/take", { mode: "auto" });
check(r.status === 409 && r.body.taken === false, "pixel can't take it silently while the phone plays");
r = await pixel("POST", "/pet/tomomix/take", { mode: "ask" });
r = await phone("POST", "/pet/tomomix/beat");
check(r.body.ask === "pixel-5678-efgh", "phone hears pixel asking for it");
r = await phone("PUT", "/pet/tomomix", new Uint8Array([9, 9]), { "X-Saved-At": "2000", "X-Base-Version": "1" });
check(r.body.version === 2, "phone uploads its last copy");
r = await phone("POST", "/pet/tomomix/release");
r = await phone("POST", "/pet/tomomix/take", { mode: "auto" });
check(r.status === 409 && r.body.taken === false, "after handing over, the phone's own automatic take can't grab it back");
r = await pixel("POST", "/pet/tomomix/take", { mode: "auto" });
check(r.body.taken === true && r.body.version === 2, "pixel takes it after the hand-over");
r = await phone("POST", "/pet/tomomix/take", { mode: "auto" });
check(r.status === 409 && r.body.taken === false, "right after pixel takes it, the phone's automatic take can't grab it back");
r = await phone("POST", "/pet/tomomix/beat");
check(r.status === 409, "phone learns it moved");
r = await phone("PUT", "/pet/tomomix", new Uint8Array([7]), { "X-Base-Version": "2" });
check(r.status === 409, "phone can't overwrite it now");

// The newborn case: a device that joined without a Tomomix gets an empty one made for it. Even
// while it holds the pet, that copy never goes up over the group's (no base: it never had it);
// the hand-off brings the grown one down to it instead.
r = await pixel("POST", "/pet/tomomix/beat");
r = await pixel("PUT", "/pet/tomomix", new Uint8Array([0]), { "X-Saved-At": "3000" });
check(r.status === 409, "a placeholder with no base version can't replace the group's copy, even by its holder");
r = await pixel("GET", "/pet/tomomix");
check(r.body.length === 2 && r.body[0] === 9, "the group's copy is still the grown one");
r = await pixel("PUT", "/pet/tomomix", new Uint8Array([9, 9, 9]), { "X-Saved-At": "3000", "X-Base-Version": "2" });
check(r.status === 200 && r.body.version === 3, "after downloading it (base 2), the holder uploads normally");
r = await phone("POST", "/pet/tomomix/take", { mode: "ask" });
r = await pixel("POST", "/pet/tomomix/beat");
check(r.body.ask === "phone-1234-abcd", "the other way round: pixel hears the phone asking");
r = await pixel("POST", "/pet/tomomix/release");
r = await phone("POST", "/pet/tomomix/take", { mode: "auto" });
check(r.body.taken === true && r.body.version === 3, "the phone gets pixel's latest copy");
r = await pixel("POST", "/pet/tomomix/take", { mode: "ask" });
r = await phone("POST", "/pet/tomomix/beat");
r = await phone("POST", "/pet/tomomix/release");
r = await pixel("POST", "/pet/tomomix/take", { mode: "auto" });
check(r.body.taken === true, "and back to pixel");

// Nobody waits for a device that isn't playing the pet: going to the background uploads and
// releases it, so asking for it takes it at once (and one that just stops beating is free
// after 25 s instead of 90).
r = await pixel("PUT", "/pet/tomomix", new Uint8Array([9, 9, 9, 9]), { "X-Saved-At": "4000", "X-Base-Version": "3" });
r = await pixel("POST", "/pet/tomomix/release");
r = await phone("POST", "/pet/tomomix/take", { mode: "ask" });
check(r.body.taken === true && r.body.version === 4, "asking for a pet its holder put away takes it at once, with its latest copy");
r = await pixel("POST", "/pet/tomomix/take", { mode: "ask" });
r = await phone("POST", "/pet/tomomix/release");
r = await pixel("POST", "/pet/tomomix/take", { mode: "auto" });
check(r.body.taken === true, "a pet released on going to the background is free for the next device");
await new Promise((done) => setTimeout(done, 26_000));
r = await phone("POST", "/pet/tomomix/take", { mode: "ask" });
check(r.body.taken === true, "a holder that stopped beating 25 s ago (closed app) needs no answer: asking takes it");

// Lost device.
r = await phone("POST", "/device/pixel-5678-efgh/lost");
r = await pixel("GET", "/state");
check(r.status === 410, "a device marked lost is shut out");
r = await phone("POST", "/pet/tomomix/take", { mode: "auto" });
check(r.body.taken === true, "phone takes over the lost device's pet");

// Delete everything.
r = await phone("DELETE", "/group");
r = await phone("GET", "/state");
check(r.status === 410 && r.body.error === "deleted", "delete my synced data wipes the group; its devices hear 'deleted'");
r = await phone("POST", "/pet/tomomix/beat");
check(r.status === 410 && r.body.error === "deleted", "a heartbeat after the delete hears 'deleted' too");
r = await phone("POST", "/group", { name: "iPhone", platform: "ios" });
check(r.status === 200 && r.body.pets.length === 0, "turning sync on again after a delete starts a fresh group");
r = await phone("DELETE", "/group");

// Guessing codes is limited.
let limited = false;
for (let i = 0; i < 14; i++) {
  r = await fetch(`${base}/pair/ZZZZZZ/join`, { method: "POST", body: JSON.stringify({ pub: joinerPub }) });
  if (r.status === 429) { limited = true; break; }
}
check(limited, "too many wrong codes are blocked");

console.log(failures ? `${failures} failed` : "all passed");
process.exit(failures ? 1 : 0);
