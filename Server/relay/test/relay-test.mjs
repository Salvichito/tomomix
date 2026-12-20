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

// An inviter whose app went to the background (to send the code) comes
// back to the same room, and a friend who joined meanwhile is waiting.
const host2 = open("/ws/new?resume=1");
await opened(host2);
const room2 = JSON.parse(await next(host2));
check(!!room2.key, "a resumable invite comes with a key");
host2.close(3001); // lost, not cancelled (1000 = Cancel Invite)
await host2.closed;
await new Promise((r) => setTimeout(r, 300));
const guest2 = open(`/ws/join/${room2.code}`);
check(JSON.parse(await next(guest2)).t === "peer", "a friend can join while the inviter is away");
guest2.send(new Uint8Array([2, 7]));
const badKey = open(`/ws/rehost/${room2.code}?key=nope`);
check((await badKey.closed) === 4404, "rehost needs the key");
const back = open(`/ws/rehost/${room2.code}?key=${room2.key}`);
const again2 = JSON.parse(await next(back));
check(again2.t === "room" && again2.code === room2.code, "the inviter gets the same code back");
check(JSON.parse(await next(back)).t === "peer", "the returning inviter hears the friend is there");
const kept = new Uint8Array(await next(back));
check(kept[0] === 2 && kept[1] === 7, "what the friend sent meanwhile is handed over");
back.send(new Uint8Array([1, 9]));
const toGuest = new Uint8Array(await next(guest2));
check(toGuest[0] === 1 && toGuest[1] === 9, "the two then talk as usual");
back.close(1000);
check((await guest2.closed) === 4000, "once talking, the inviter leaving ends the room");

// Same, when the relay still thinks the inviter's old socket is open.
const host3 = open("/ws/new?resume=1");
await opened(host3);
const room3 = JSON.parse(await next(host3));
const guest3 = open(`/ws/join/${room3.code}`);
check(JSON.parse(await next(guest3)).t === "peer", "friend joins a resumable invite");
guest3.send(new Uint8Array([2, 5]));
await new Promise((r) => setTimeout(r, 300));
const back3 = open(`/ws/rehost/${room3.code}?key=${room3.key}`);
check(JSON.parse(await next(back3)).t === "room", "rehost replaces a socket that still looks open");
check(JSON.parse(await next(back3)).t === "peer" && new Uint8Array(await next(back3))[1] === 5,
  "the friend's hello is replayed even though it went to the old socket");
check((await host3.closed) === 1000, "the old socket is closed");
back3.close(1000);
check((await guest3.closed) === 4000, "Cancel Invite tells a waiting friend");

const page = await fetch(`${base}/j/${room.code}?m=plus-color`);
const html = await page.text();
check(page.ok && html.includes(`tomomix://join?code=${room.code}&m=plus-color`), "invite page links into the app");
const aasa = await fetch(`${base}/.well-known/apple-app-site-association`).then((r) => r.json());
check(aasa.applinks.details[0].components[0]["/"] === "/j/*", "iPhone app-link file is served");

console.log(failures ? `${failures} failed` : "all passed");
process.exit(failures ? 1 : 0);
