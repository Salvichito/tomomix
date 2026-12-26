// Checks the Friends server end to end. Start it first with `npm run dev`,
// then `npm test`. Only for the local one: it moves the clock.
import { execFileSync } from "node:child_process";
const base = process.env.FRIENDS || "http://127.0.0.1:8788";
let failures = 0, count = 0, clock = Date.now(), nets = Math.floor(Math.random() * 60000);
const check = (ok, what) => { count++; if (!ok) failures++; console.log(`${ok ? "ok  " : "FAIL"} ${what}`); };
const hex = (n) => Buffer.from(crypto.getRandomValues(new Uint8Array(n))).toString("hex");
const MINUTE = 60000, DAY = 86400000;
const avatar = { color: "peach", eyes: "dot", nose: "round", mouth: "smile" };
const sql = (text) => execFileSync("npx", ["wrangler", "d1", "execute", "FRIENDS", "--local", "--json", "--command", text], { stdio: ["ignore", "pipe", "ignore"] });

// Each phone is on its own network unless told otherwise.
function phone(net = `10.0.${nets >> 8}.${nets++ & 255}`) {
  const auth = `Bearer ${hex(16)}.${hex(32)}`;
  const call = async (method, path, body, auth2 = auth) => {
    const r = await fetch(base + "/v1/" + path, { method, headers: { Authorization: auth2, "X-Test-Now": String(clock), "CF-Connecting-IP": net },
      body: body && JSON.stringify(body) });
    const data = await r.json();
    return { status: r.status, ...data };
  };
  call.id = auth.slice(7, 39);
  call.auth = auth;
  return call;
}
const newDevice = { platform: "ios", deviceName: "iPhone" };
async function player(nickname, net) {
  const p = phone(net);
  const r = await p("POST", "profile", { nickname, avatar, rules: true, ...newDevice });
  if (r.status !== 200) throw new Error(`no profile for ${nickname}: ${JSON.stringify(r)}`);
  return Object.assign(p, { number: r.me.number, me: r.me.id, recovery: r.recovery });
}
const befriend = async (x, y) => { await x("POST", "requests", { number: y.number }); return y("POST", `requests/${x.me}/accept`); };
let r;

// D10, D11: setting up.
const salvi = await player("Salvi"), mika = await player("Mika");
r = await salvi("GET", "me");
check(r.status === 200 && r.me.nickname === "Salvi" && /^[0-9]{8}$/.test(r.me.number) && !("token_hash" in r.me), "a profile gets a nickname and an 8-digit number");
r = await salvi("POST", "profile", { nickname: "Other", avatar, rules: true, ...newDevice });
check(r.me.nickname === "Salvi" && r.recovery === salvi.recovery, "asking again after a lost answer gives the same profile");
r = await phone()("GET", "me");
check(r.status === 401, "a stranger's phone is refused");
r = await phone()("GET", "me", undefined, salvi.auth.slice(0, -4) + "0000");
check(r.status === 401, "a wrong token is refused");
r = await phone()("POST", "profile", { nickname: "X", avatar, ...newDevice });
check(r.error === "rules", "the rules must be accepted");
r = await phone()("POST", "profile", { nickname: "X", avatar: { ...avatar, eyes: "<b>" }, rules: true, ...newDevice });
check(r.error === "avatar", "a strange avatar is refused");
const family = "👨‍👩‍👧‍👦";
for (const [name, ok] of [["", 0], ["   ", 0], ["M", 1], ["1234567890123456", 1], ["12345678901234567", 0], ["たまごっち", 1],
  ["Alex_95", 1], ["Mochi♡", 1], [family.repeat(3), 1], ["é".repeat(16), 1], ["e\u0301".repeat(16), 1], ["\u200B\u200B", 0], ["\u3164", 0],
  ["\u2800", 0], ["a\nb", 0], ["a\u202Eb", 0], ["محمد", 1], ["हिन्दी", 1], ["x" + "\u0301".repeat(30), 0], [7, 0]]) {
  r = await mika("PATCH", "me", { nickname: name });
  if ((r.status === 200) !== !!ok) check(false, `nickname ${JSON.stringify(name)} should be ${ok ? "fine" : "refused"}`);
  clock += DAY / 10;
}
r = await mika("PATCH", "me", { nickname: "  Mika " });
check(r.me.nickname === "Mika", "nicknames: 0, 1, 16 and 17 characters, alphabets, emoji, invisible ones; spaces trimmed");
r = await player("Mika");
check(r.number !== mika.number, "two players may share a nickname");

// D13: requests.
r = await salvi("POST", "requests", { number: `${mika.number.slice(0, 4)}-${mika.number.slice(4)}` });
check(r.result === "asked", "a request, with the number typed with a hyphen");
r = await salvi("POST", "requests", { number: mika.number });
check(r.result === "asked" && (await mika("GET", "me")).incoming.length === 1, "asking twice makes one request");
r = await mika("GET", "me");
check(r.incoming[0].nickname === "Salvi" && r.incoming[0].avatar.eyes === "dot" && !("number" in r.incoming[0]) && r.friends.length === 0, "it shows nickname and avatar only");
r = await salvi("POST", `requests/${mika.me}/accept`);
check(r.error === "no_request", "the sender can't accept their own request");
r = await mika("POST", `requests/${salvi.me}/accept`);
check(r.result === "friends" && (await salvi("GET", "me")).friends[0].nickname === "Mika" && (await mika("GET", "me")).friends[0].nickname === "Salvi", "accepting makes both friends");
r = await salvi("POST", "requests", { number: mika.number });
check(r.error === "already_friends", "can't ask a friend again");
check((await salvi("POST", "requests", { number: salvi.number })).error === "yourself", "can't ask yourself");
await salvi("DELETE", `friends/${mika.me}`);
check((await mika("GET", "me")).friends.length === 0, "unfriending ends it for both");
await salvi("POST", "requests", { number: mika.number });
r = await mika("POST", "requests", { number: salvi.number });
check(r.result === "friends", "crossed requests make a friendship");
await salvi("DELETE", `friends/${mika.me}`);
await Promise.all([salvi("POST", "requests", { number: mika.number }), mika("POST", "requests", { number: salvi.number })]);
check((await mika("GET", "me")).friends.length === 1, "also when sent at the same moment");
await salvi("DELETE", `friends/${mika.me}`);
await salvi("POST", "requests", { number: mika.number });
await mika("DELETE", `requests/${salvi.me}`);
check((await salvi("GET", "me")).outgoing.length === 0, "declining is silent and clears both sides");
await salvi("POST", "requests", { number: mika.number });
await salvi("DELETE", `requests/${mika.me}`);
check((await mika("GET", "me")).incoming.length === 0, "a request can be cancelled");
await mika("PATCH", "me", { requestsOpen: false });
const unknown = await salvi("POST", "requests", { number: "00000000" });
r = await salvi("POST", "requests", { number: mika.number });
check(r.status === 404 && JSON.stringify(r) === JSON.stringify(unknown), "requests off looks the same as an unknown number");
await mika("PATCH", "me", { requestsOpen: true });

// D14: 30 days.
await salvi("POST", "requests", { number: mika.number });
clock += 30 * DAY - 1000;
check((await mika("GET", "me")).incoming.length === 1, "a request is there until day 30");
clock += 1000;
r = await mika("POST", `requests/${salvi.me}/accept`);
check(r.error === "no_request" && (await mika("GET", "me")).incoming.length === 0, "then it's gone");
check((await salvi("POST", "requests", { number: mika.number })).result === "asked", "and can be sent again");
await mika("POST", `requests/${salvi.me}/accept`);

// D11, D13: blocking and changing the number.
const pest = await player("Pest");
await pest("POST", "requests", { number: salvi.number });
r = await salvi("POST", "blocks", { id: pest.me, changeNumber: true });
const oldNumber = salvi.number;
salvi.number = r.number;
check(/^[0-9]{8}$/.test(r.number) && r.number !== oldNumber && (await salvi("GET", "me")).incoming.length === 0, "block and change my number");
check((await pest("POST", "requests", { number: oldNumber })).error === "unavailable", "the old number stops working");
check((await pest("POST", "requests", { number: salvi.number })).error === "unavailable", "someone blocked can't ask through the new one");
check((await salvi("GET", "me")).friends.length === 1, "friends are kept");
check((await salvi("GET", "blocks")).blocked[0].nickname === "Pest", "blocked players are listed");
await salvi("DELETE", `blocks/${pest.me}`);
check((await pest("POST", "requests", { number: salvi.number })).result === "asked", "and can be unblocked");
await salvi("DELETE", `requests/${pest.me}`);
for (let i = 0; i < 4; i++) salvi.number = (await salvi("POST", "me/number")).number;
check((await salvi("POST", "me/number")).error === "slow_down", "the number can change 5 times a day");

// D18, D9: linking devices.
r = await salvi("POST", "pair");
const code = r.code;
check(/^[A-HJ-NP-Z]{6}$/.test(code), "a six-letter code");
const ipad = phone();
r = await ipad("GET", `pair/${code}`);
check(r.nickname === "Salvi" && r.friends === 1, "the new device sees whose profile it is");
r = await ipad("POST", `pair/${code.toLowerCase()}`, { platform: "ios", deviceName: "iPad" });
check(r.me.id === salvi.me && r.friends.length === 1 && r.devices.length === 2 && r.recovery === salvi.recovery, "it joins the same profile");
check((await phone()("POST", `pair/${code}`, newDevice)).error === "no_code", "a code works once");
r = await salvi("POST", "pair");
const older = r.code, newer = (await salvi("POST", "pair")).code;
check((await phone()("POST", `pair/${older}`, newDevice)).error === "no_code", "a new code replaces the old one");
await salvi("DELETE", "pair");
check((await phone()("POST", `pair/${newer}`, newDevice)).error === "no_code", "a code can be cancelled");
const late = (await salvi("POST", "pair")).code;
clock += 10 * MINUTE - 1000;
check((await phone()("GET", `pair/${late}`)).status === 200, "a code lasts almost 10 minutes");
clock += 1000;
check((await phone()("POST", `pair/${late}`, newDevice)).error === "no_code", "and not longer");
const racing = (await salvi("POST", "pair")).code;
r = await Promise.all([phone(), phone(), phone()].map((p) => p("POST", `pair/${racing}`, newDevice)));
check(r.filter((x) => x.status === 200).length === 1, "three phones with one code: one gets in");
for (let i = 0; i < 2; i++) await phone()("POST", `pair/${(await salvi("POST", "pair")).code}`, newDevice);
r = await salvi("GET", "me");
check(r.devices.length === 5 && r.devices.filter((d) => d.thisDevice).length === 1, "five devices");
check((await salvi("POST", "pair")).error === "devices_full", "no code for a sixth");
r = await phone()("POST", "recover", { code: salvi.recovery, ...newDevice });
check(r.error === "devices_full" && r.devices.length === 5, "nor with the recovery code");
await salvi("DELETE", `devices/${ipad.id}`);
check((await ipad("GET", "me")).status === 401, "a removed device is out at once");
check((await mika("DELETE", `devices/${salvi.id}`)).ok && (await salvi("GET", "me")).status === 200, "nobody else can remove it");
const guesser = phone();
for (let i = 0; i < 24; i++) await guesser("GET", "pair/ABCDEF");
check((await guesser("GET", "pair/ABCDEF")).error === "slow_down", "guessing codes is stopped");

// D6: recovery.
const found = phone();
r = await found("POST", "recover", { code: salvi.recovery, preview: true, ...newDevice });
check(r.nickname === "Salvi" && !r.me, "the recovery code shows the profile first");
r = await found("POST", "recover", { code: salvi.recovery.toLowerCase().replace(/(.{4})/g, "$1-"), ...newDevice });
check(r.me?.id === salvi.me && r.friends.length === 1, "and brings it back, typed with hyphens");
const third = r.devices.find((d) => !d.thisDevice && d.id !== salvi.id).id;
r = await phone()("POST", "recover", { code: salvi.recovery, retire: third, ...newDevice });
check(r.status === 200 && r.devices.length === 5 && !r.devices.some((d) => d.id === third), "a full profile can swap out a lost device");
r = await salvi("POST", "me/recovery");
check(r.recovery.length === 32 && r.recovery !== salvi.recovery && (await found("GET", "me/recovery")).recovery === r.recovery, "a new recovery code, the same on every device");
check((await phone()("POST", "recover", { code: salvi.recovery, retire: found.id, ...newDevice })).error === "no_code", "the old one stops working");

// D8: disabling.
await salvi("PATCH", "me", { disabled: true });
r = await found("GET", "me");
check(r.me.disabled && r.friends.length === 0, "disabling reaches every linked device");
check((await pest("POST", "requests", { number: salvi.number })).error === "unavailable", "nobody can ask a disabled profile");
check((await salvi("POST", "requests", { number: pest.number })).error === "disabled", "and it can't ask");
r = await salvi("PATCH", "me", { disabled: false });
check(r.friends.length === 1 && r.me.number === salvi.number, "enabling brings everything back");

// D13: 20 waiting, each way.
const shy = await player("Shy"), askers = [];
for (let i = 0; i < 21; i++) askers.push(await player(`A${i}`));
r = await Promise.all(askers.map((p) => p("POST", "requests", { number: shy.number })));
check(r.filter((x) => x.result === "asked").length === 20 && r.filter((x) => x.error === "unavailable").length === 1, "20 requests can wait, also when sent at once");
const eager = await player("Eager");
r = [];
for (const p of askers) r.push(await eager("POST", "requests", { number: p.number }));
check(r.slice(0, 20).every((x) => x.result === "asked") && r[20].error === "requests_full", "20 can be out");
clock += 30 * DAY;
check((await eager("POST", "requests", { number: askers[20].number })).result === "asked", "expired ones free their places");

// D12: 100 friends (made straight in the database).
const star = await player("Star");
const fake = Array.from({ length: 99 }, (_, i) => `f${String(i).padStart(3, "0")}`);
sql(`INSERT INTO profiles (id, number, nickname, avatar, recovery_hash, created) VALUES ${fake.map((f, i) => `('${f}${star.me.slice(0, 6)}','x${i}${star.me.slice(0, 6)}','F','${JSON.stringify(avatar)}','${f}${star.me}',0)`).join(",")};
  INSERT INTO links SELECT min(id, '${star.me}'), max(id, '${star.me}'), 'friends', id, 0, NULL FROM profiles WHERE recovery_hash LIKE '%${star.me}'`);
await askers[0]("POST", "requests", { number: star.number });
await askers[1]("POST", "requests", { number: star.number });
r = await Promise.all([star("POST", `requests/${askers[0].me}/accept`), star("POST", `requests/${askers[1].me}/accept`)]);
check(r.filter((x) => x.result === "friends").length === 1 && r.filter((x) => x.error === "friends_full").length === 1, "two accepts for the last place: one gets it");
r = await star("GET", "me");
check(r.friends.length === 100 && r.incoming.length === 1, "100 friends");
check((await star("POST", "requests", { number: askers[2].number })).error === "friends_full", "and no more");
await star("DELETE", `friends/${r.friends[0].id}`);
check((await star("POST", `requests/${r.incoming[0].id}/accept`)).result === "friends", "removing one makes room at once");

// Moderation states (the page that sets them is step 6).
sql(`UPDATE profiles SET status = 'suspended' WHERE id = '${pest.me}'`);
check((await pest("POST", "requests", { number: shy.number })).error === "suspended", "a suspended player can't ask");
r = await phone()("POST", "recover", { code: pest.recovery, ...newDevice });
check(r.me.status === "suspended", "recovering doesn't lift it");
sql(`UPDATE profiles SET status = 'rename' WHERE id = '${mika.me}'`);
check((await salvi("GET", "me")).friends[0].nickname === null, "a reset nickname is hidden");
check((await mika("PATCH", "me", { nickname: "Mika" })).error === "nickname" && (await mika("PATCH", "me", { nickname: "Mika 2" })).me.status === "active", "until a different one is chosen");

// D8: deleting.
check((await salvi("DELETE", "me")).ok, "deleting a profile");
check((await salvi("GET", "me")).status === 401 && (await found("GET", "me")).status === 401, "every device is out");
check((await mika("GET", "me")).friends.length === 0, "friends lose it");
check((await mika("POST", "requests", { number: salvi.number })).error === "unavailable", "the number is dead");
const rest = JSON.parse(sql(`SELECT (SELECT COUNT(*) FROM profiles WHERE id='${salvi.me}') + (SELECT COUNT(*) FROM devices WHERE profile='${salvi.me}')
  + (SELECT COUNT(*) FROM links WHERE a='${salvi.me}' OR b='${salvi.me}') + (SELECT COUNT(*) FROM limits WHERE key LIKE '%${salvi.me}') AS n,
  (SELECT COUNT(*) FROM retired_numbers WHERE number='${salvi.number}') AS retired`))[0].results[0];
check(rest.n === 0 && rest.retired === 1, "nothing is left but the retired number");

// Sign-ups from one network, pages.
const net = `10.9.${clock % 250}.${Math.floor(Math.random() * 250)}`;
for (let i = 0; i < 10; i++) await player("N", net);
r = await phone(net)("POST", "profile", { nickname: "N", avatar, rules: true, ...newDevice });
check(r.error === "slow_down", "ten new profiles an hour from one network");
r = await fetch(base + "/f/0482-9173");
check(r.status === 200 && (await r.text()).includes("0482-9173"), "the friend link opens a page, leading zero kept");
r = await (await fetch(base + "/.well-known/apple-app-site-association")).json();
check(r.applinks.details[0].components[0]["/"] === "/f/*", "iPhone app link file");
r = await fetch(base + "/v1/me", { method: "PATCH", headers: { Authorization: mika.auth }, body: "[1]" });
check(r.status === 400, "nonsense is refused");

console.log(failures ? `\n${failures} of ${count} failed` : `\nall ${count} passed`);
process.exit(failures ? 1 : 0);
