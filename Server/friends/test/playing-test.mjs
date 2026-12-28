// Who's online, invitations and reports, end to end. Like friends-test.mjs:
// `npm run dev` first, then `npm run test:playing`.
import { execFileSync } from "node:child_process";
const base = process.env.FRIENDS || "http://127.0.0.1:8788";
let failures = 0, count = 0, clock = Date.now(), nets = Math.floor(Math.random() * 60000);
const check = (ok, what) => { count++; if (!ok) failures++; console.log(`${ok ? "ok  " : "FAIL"} ${what}`); };
const hex = (n) => Buffer.from(crypto.getRandomValues(new Uint8Array(n))).toString("hex");
const wait = (ms) => new Promise((done) => setTimeout(done, ms));
const SECOND = 1000, avatar = { color: "peach", eyes: "dot", nose: "round", mouth: "smile" };
const sql = (text) => JSON.parse(execFileSync("npx", ["wrangler", "d1", "execute", "FRIENDS", "--local", "--json", "--command", text], { stdio: ["ignore", "pipe", "ignore"] }))[0].results;

function phone() {
  const net = `10.2.${nets >> 8}.${nets++ & 255}`;
  const auth = `Bearer ${hex(16)}.${hex(32)}`;
  const call = async (method, path, body) => {
    const r = await fetch(base + "/v1/" + path, { method, headers: { Authorization: auth, "X-Test-Now": String(clock), "CF-Connecting-IP": net }, body: body && JSON.stringify(body) });
    return { status: r.status, ...await r.json() };
  };
  /// Opens Tomomix: the socket, and what came in on it.
  call.open = async (model, busy = false) => {
    const socket = new WebSocket(base.replace("http", "ws") + "/v1/live", { headers: { Authorization: auth } });
    const got = [];
    socket.onmessage = (e) => got.push(e.data === "pong" ? { t: "pong" } : JSON.parse(e.data));
    const closed = new Promise((done) => { socket.onclose = (e) => { got.closed = e.code; done(e.code); }; });
    await new Promise((done, fail) => { socket.onopen = done; socket.onerror = () => fail(new Error("no socket")); });
    const line = { got, socket, closed, play: async (m, b = false) => { socket.send(JSON.stringify({ t: "play", model: m, busy: b })); await wait(120); },
      close: async () => { socket.close(1000); await wait(150); }, last: (t) => got.filter((m) => m.t === t).at(-1) };
    if (model) await line.play(model, busy);
    return line;
  };
  call.id = auth.slice(7, 39);
  return call;
}
const device = { platform: "android", deviceName: "Pixel" };
async function player(nickname) {
  const p = phone();
  const r = await p("POST", "profile", { nickname, avatar, rules: true, ...device });
  if (r.status !== 200) throw new Error(JSON.stringify(r));
  return Object.assign(p, { number: r.me.number, me: r.me.id, recovery: r.recovery });
}
const befriend = async (x, y) => { await x("POST", "requests", { number: y.number }); return y("POST", `requests/${x.me}/accept`); };
const seen = async (x, y) => { const f = (await x("GET", "me")).friends.find((one) => one.id === y.me); return f && `${f.state} ${f.model}`; };
let r;

const [salvi, mika, leo, zoe] = await Promise.all(["Salvi", "Mika", "Leo", "Zoe"].map(player));
await befriend(salvi, mika); await befriend(salvi, leo); await befriend(mika, leo);

// Online, busy, offline.
check(await seen(salvi, mika) === "offline null", "never played: offline, no toy");
let m = await mika.open("ps");
check(await seen(salvi, mika) === "online ps", "online with the toy in use");
m.socket.send("ping"); await wait(100);
check(m.last("pong"), "pings are answered");
await m.play("angel", true);
check(await seen(salvi, mika) === "busy angel", "busy while connected");
await m.play("angel");
await m.close();
check(await seen(salvi, mika) === "offline angel", "closing the app: offline at once, last played stays");
m = await mika.open("ps");
await mika("PATCH", "me", { appearOffline: true });
await m.play("friends");
check(await seen(salvi, mika) === "offline ps", "appearing offline hides the new toy too");
r = await salvi("POST", "invites", { friend: mika.me, model: "ps" });
check(r.error === "unavailable", "and can't be invited");
await mika("PATCH", "me", { appearOffline: false });

// What a friend can connect with, only while they're there.
const toys = async () => (await salvi("GET", "me")).friends.find((one) => one.id === mika.me).toys;
const tell = async (models) => { m.socket.send(JSON.stringify({ t: "toys", models })); await wait(120); };
check(await toys() === undefined, "an older app: nothing about its toys");
await tell(["ps", "4u-plain", "pix-party"]);
check((await toys())?.join() === "ps,4u-plain,pix-party", "friends learn what they can connect with");
await m.play("ps");
check((await toys())?.length === 3, "playing on doesn't lose it");
await tell(["PS!"]); await tell(Array(41).fill("ps")); await tell("ps");
check((await toys())?.length === 3, "nonsense is ignored");
await tell([]);
check((await toys())?.length === 0, "nothing to connect with is an answer too");
await mika("PATCH", "me", { appearOffline: true });
check(await toys() === undefined, "appearing offline hides it");
await mika("PATCH", "me", { appearOffline: false });

// Friends who are there hear who comes and goes.
const watcher = await leo.open("ps"), stranger = await zoe.open("ps");
const heard = () => watcher.got.filter((x) => x.t === "friend" && x.id === mika.me).map((x) => x.state).join(" ");
await m.close(); m = await mika.open("ps"); await wait(150);
check(heard() === "offline online", "friends hear at once who comes and goes");
await mika("PATCH", "me", { appearOffline: true }); await wait(150);
await m.close(); m = await mika.open("ps"); await wait(150);
check(heard() === "offline online offline", "appearing offline: gone for them, and coming back says nothing");
await mika("PATCH", "me", { appearOffline: false }); await wait(150);
check(heard() === "offline online offline online" && !stranger.last("friend"), "visible again; strangers hear nothing");
await watcher.close(); await stranger.close();

// Two phones of one player: the last one touched counts.
const tablet = phone();
r = await mika("POST", "pair"); await tablet("POST", `pair/${r.code}`, device);
const t = await tablet.open("mix");
check(await seen(salvi, mika) === "online mix" && m.last("passive"), "the other phone takes over, the first is told");
await m.play("ps");
check(await seen(salvi, mika) === "online ps" && t.last("passive"), "and back again");
await mika("DELETE", `devices/${tablet.id}`);
check(await Promise.race([t.closed, wait(2000)]) === 4001, "a removed device is cut off");
check(await seen(salvi, mika) === "online ps", "the other stays online");

// Requests and answers arrive by themselves.
await zoe("POST", "requests", { number: mika.number }); await wait(150);
check(m.last("news"), "a friend request is announced");
await mika("DELETE", `requests/${zoe.me}`);

// Inviting.
const s = await salvi.open("ps");
r = await salvi("POST", "invites", { friend: zoe.me, model: "ps" });
check(r.error === "unavailable", "only friends can be invited");
r = await salvi("POST", "invites", { friend: mika.me, model: "ps" });
let id = r.invite.id;
check(r.invite.state === "open" && r.invite.mine && r.invite.seconds === 60 && r.invite.friend.nickname === "Mika", "an invitation, 60 seconds");
await wait(100);
check(m.last("invite")?.invite.friend.nickname === "Salvi" && m.last("invite").invite.model === "ps" && !m.last("invite").invite.mine, "it reaches the friend");
check((await mika("GET", "me")).invite?.id === id, "and is there after reopening the app");
check((await salvi("POST", "invites", { friend: leo.me, model: "ps" })).error === "unavailable", "Leo isn't there");
const l = await leo.open("ps");
check((await salvi("POST", "invites", { friend: leo.me, model: "ps" })).error === "one_at_a_time", "one invitation at a time");
r = await mika("POST", "invites", { friend: salvi.me, model: "ps" });
check(r.invite.id === id && !r.invite.mine, "inviting each other shows the first one");
check((await leo("GET", `invites/${id}`)).status === 404 && (await leo("POST", `invites/${id}/accept`, { model: "ps" })).status === 404, "nobody else can see or take it");
const both = await Promise.all([mika("POST", `invites/${id}/accept`, { model: "ps" }), mika("POST", `invites/${id}/accept`, { model: "ps" })]);
check(both.every((one) => one.invite?.state === "accepted"), "accepting, even with a double tap");
await wait(100);
check(s.last("invite")?.invite.state === "accepted" && s.last("invite").invite.model === "ps", "the sender hears of it");
check((await mika("POST", `invites/${id}/room`, { code: "ABCDEF" })).status === 404, "only the sender opens the room");
await salvi("POST", `invites/${id}/room`, { code: "ABCDEF" }); await wait(100);
check(m.last("invite").invite.code === "ABCDEF" && (await mika("GET", `invites/${id}`)).invite.code === "ABCDEF", "the friend gets the room's code");
r = await salvi("POST", "invites", { friend: mika.me, model: "ps" });
check(r.status === 200, "no waiting time after a connection");

// Declining, waiting time.
id = r.invite.id;
await mika("POST", `invites/${id}/decline`); await wait(100);
check(s.last("invite").invite.state === "unavailable", "a decline just says unavailable");
r = await salvi("POST", "invites", { friend: mika.me, model: "ps" });
check(r.error === "cooldown" && r.seconds > 50 && r.seconds <= 60, "a minute to wait after a decline");
r = await salvi("POST", "invites", { friend: leo.me, model: "ps" });
check(r.status === 200, "but not for another friend");
await salvi("POST", `invites/${r.invite.id}/cancel`); await wait(100);
check(l.last("invite").invite.state === "cancelled", "cancelling clears it on the other side");
check((await leo("POST", `invites/${r.invite.id}/accept`, { model: "ps" })).error === "no_invite", "too late to accept then");
check((await salvi("POST", "invites", { friend: leo.me, model: "ps" })).error === "cooldown", "cancelling counts too");
clock += 61 * SECOND;
r = await salvi("POST", "invites", { friend: mika.me, model: "ps" });
await mika("POST", `invites/${r.invite.id}/cant`); await wait(100);
check(s.last("invite").invite.state === "cant" && (r = await salvi("POST", "invites", { friend: mika.me, model: "ps" })).status === 200, "nothing that connects: said so, no waiting");
clock += 61 * SECOND;
check((await salvi("GET", `invites/${r.invite.id}`)).invite.state === "unavailable" && (await mika("GET", `invites/${r.invite.id}`)).invite.state === "expired", "it expires after a minute");
check((await mika("POST", `invites/${r.invite.id}/accept`, { model: "ps" })).error === "no_invite", "and can't be accepted");
check((await salvi("POST", "invites", { friend: mika.me, model: "ps" })).error === "cooldown", "expiring counts too");
await m.play("ps", true); clock += 61 * SECOND;
check((await salvi("POST", "invites", { friend: mika.me, model: "ps" })).error === "unavailable", "busy friends can't be invited");
await m.play("ps");

// Two friends invite Mika; one is taken.
const [a, b] = await Promise.all([salvi("POST", "invites", { friend: mika.me, model: "ps" }), leo("POST", "invites", { friend: mika.me, model: "ps" })]);
const took = await Promise.all([a, b].map((one) => mika("POST", `invites/${one.invite.id}/accept`, { model: "ps" })));
check(took.filter((one) => one.status === 200).length === 1, "accepting two at once takes one");
await wait(100);
check([s, l].map((one) => one.last("invite").invite.state).sort().join() === "accepted,ended", "the other hears it's over");

// Removing a friend ends an invitation, Disable cuts off.
clock += 20 * SECOND;
r = await leo("POST", "invites", { friend: mika.me, model: "ps" });
await mika("DELETE", `friends/${leo.me}`);
check((await mika("POST", `invites/${r.invite.id}/accept`, { model: "ps" })).error === "no_invite", "no longer friends, no connection");
await leo("PATCH", "me", { disabled: true });
check(await Promise.race([l.closed, wait(2000)]) === 4001, "Disable Friends cuts the phones off");
await fetch(base + "/v1/live", { headers: {} }).then((x) => check(x.status === 401, "strangers get no socket"));

// Reports.
await salvi("POST", "requests", { number: zoe.number });
await zoe("POST", "reports", { id: salvi.me, reason: "harassment" });
await zoe("POST", "reports", { id: salvi.me, reason: "nickname" });
check((await zoe("POST", "reports", { id: salvi.me, reason: "because" })).status === 400, "only the three reasons");
await mika("POST", "reports", { id: salvi.me, reason: "harassment" });
const rows = sql(`SELECT nickname, reason, invites FROM reports WHERE reported = '${salvi.me}' ORDER BY invites`);
check(rows.length === 2 && rows[0].nickname === "Salvi" && rows[1].invites >= 5, "reports: one per player, with the nickname and the invitations");
r = await zoe("PATCH", "me", { nickname: "Sh1t" });
check(r.error === "nickname", "the word filter");

// Gone without a word, and the delete page.
await wait(31000);
check(await seen(salvi, mika) === "offline ps", "no sign of life for 30 seconds: offline");
const form = (code, origin = base) => fetch(base + "/delete", { method: "POST", headers: { Origin: origin }, body: new URLSearchParams({ code }) });
check((await form(zoe.recovery, "https://elsewhere.example")).status === 403, "another site can't use the delete page");
check((await (await form("NOPE")).text()).includes("doesn't match"), "a wrong code deletes nothing");
check((await (await form(zoe.recovery)).text()).includes("is deleted") && (await zoe("GET", "me")).status === 401, "the delete page deletes with the recovery code");

console.log(failures ? `\n${failures} of ${count} failed` : `\nall ${count} passed`);
process.exit(failures ? 1 : 0);
