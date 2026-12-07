// Checks the relay end to end. Start it first with `npm run dev`, then
// `npm test` (or RELAY=https://... npm test for the live one).
const base = process.env.RELAY || "http://127.0.0.1:8787";
const wsBase = base.replace(/^http/, "ws");
let failures = 0;
const check = (ok, what) => { console.log(`${ok ? "ok  " : "FAIL"} ${what}`); if (!ok) failures++; };

function open(path) {
  const ws = new WebSocket(wsBase + path);
  ws.binaryType = "arraybuffer";
  ws.inbox = [];
  ws.waiters = [];
  ws.closed = new Promise((resolve) => ws.addEventListener("close", (e) => resolve(e.code)));
  ws.addEventListener("message", (e) => {
    const w = ws.waiters.shift();
    if (w) w(e.data); else ws.inbox.push(e.data);
  });
  return ws;
}
const next = (ws, ms = 3000) =>
  ws.inbox.length ? Promise.resolve(ws.inbox.shift())
    : Promise.race([new Promise((r) => ws.waiters.push(r)), new Promise((_, j) => setTimeout(() => j(new Error("timeout")), ms))]);
const opened = (ws) => new Promise((r) => ws.addEventListener("open", r));

const host = open("/ws/new");
await opened(host);
const room = JSON.parse(await next(host));
check(room.t === "room" && /^[A-HJ-NP-Z]{6}$/.test(room.code), `inviter gets a code (${room.code})`);

const guest = open(`/ws/join/${room.code.toLowerCase()}`);
await opened(guest);
check(JSON.parse(await next(guest)).t === "peer", "friend hears the inviter is there");
check(JSON.parse(await next(host)).t === "peer", "inviter hears the friend arrived");

host.send(new Uint8Array([2, 123, 125]));
const got = new Uint8Array(await next(guest));
check(got.length === 3 && got[0] === 2, "bytes go inviter -> friend unchanged");

// 600 frames each way, as a short Tama conversation would send.
const t0 = Date.now();
let rtts = [];
for (let i = 0; i < 200; i++) {
  const s = Date.now();
  guest.send(new Uint8Array([1, i & 255]));
  const back = new Uint8Array(await next(host));
  if (back[1] !== (i & 255)) { check(false, `message ${i} arrived in order`); break; }
  rtts.push(Date.now() - s);
}
rtts.sort((a, b) => a - b);
check(true, `200 one-way trips, median ${rtts[100]} ms, worst ${rtts[199]} ms (${Date.now() - t0} ms total)`);

host.send("ping");
check((await next(host)) === "pong", "ping is answered");

const third = open(`/ws/join/${room.code}`);
check((await third.closed) === 4409, "a third phone is turned away");

const wrong = open("/ws/join/ABCDEF");
check((await wrong.closed) === 4404, "a wrong code is refused");

host.close(1000);
check((await guest.closed) === 4000, "friend is told when the inviter leaves");

const again = open(`/ws/join/${room.code}`);
check((await again.closed) === 4404, "a used code can't be joined again");

const page = await fetch(`${base}/j/${room.code}?m=plus-color`);
const html = await page.text();
check(page.ok && html.includes(`tomomix://join?code=${room.code}&m=plus-color`), "invite page links into the app");
const aasa = await fetch(`${base}/.well-known/apple-app-site-association`).then((r) => r.json());
check(aasa.applinks.details[0].components[0]["/"] === "/j/*", "iPhone app-link file is served");

console.log(failures ? `${failures} failed` : "all passed");
process.exit(failures ? 1 : 0);
