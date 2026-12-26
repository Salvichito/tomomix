// The owner's page for reports: what was reported, and four buttons.
// The browser asks for the password (REVIEW_KEY, any user name) and can
// remember it. Without that secret the page refuses everyone.
import { tellFriends } from "./player.js";

const DAY = 86400000;

export default {
  async fetch(request, env) {
    if (!(await isOwner(request, env))) {
      return new Response("Not signed in", { status: 401, headers: { "WWW-Authenticate": 'Basic realm="Tomomix reports", charset="UTF-8"' } });
    }
    const url = new URL(request.url);
    if (request.method === "POST") {
      if (request.headers.get("Origin") !== url.origin) return new Response("Forbidden", { status: 403 });
      await act(await request.formData(), env);
      return new Response(null, { status: 303, headers: { Location: "/" } });
    }
    if (url.pathname !== "/") return new Response("Not found", { status: 404 });
    return show(env);
  },
};

async function isOwner(request, env) {
  const [kind, sent] = (request.headers.get("Authorization") || "").split(" ");
  if (!env.REVIEW_KEY || kind !== "Basic" || !sent) return false;
  let given;
  try { given = atob(sent); } catch { return false; }
  // Hashed first: the same length, whatever was typed.
  const hash = (text) => crypto.subtle.digest("SHA-256", new TextEncoder().encode(text.trim()));
  return crypto.subtle.timingSafeEqual(await hash(given.slice(given.indexOf(":") + 1)), await hash(env.REVIEW_KEY));
}

async function act(form, env) {
  const id = String(form.get("id")), action = String(form.get("action")), nickname = String(form.get("nickname"));
  const db = env.FRIENDS, now = Date.now();
  // A nickname that changed since the page was opened isn't reset by mistake.
  const change = {
    dismiss: null,
    rename: db.prepare("UPDATE profiles SET status = 'rename' WHERE id = ? AND nickname = ? AND status = 'active'").bind(id, nickname),
    suspend: db.prepare("UPDATE profiles SET status = 'suspended', online = 0 WHERE id = ?").bind(id),
    reinstate: db.prepare("UPDATE profiles SET status = 'active' WHERE id = ? AND status = 'suspended'").bind(id),
  };
  if (!(action in change)) return;
  if (change[action]) {
    const done = await change[action].run();
    if (!done.meta.changes) return;
    await env.PLAYERS.get(env.PLAYERS.idFromName(id)).kick("*").catch(() => {});
    if (action === "suspend") await tellFriends(env, id, "offline");
  }
  await db.batch([
    db.prepare("UPDATE reports SET closed = ? WHERE reported = ? AND closed IS NULL").bind(now, id),
    db.prepare("INSERT INTO actions VALUES (?, ?, ?, ?)").bind(id, action, nickname, now),
  ]);
}

const safe = (text) => String(text).replace(/[&<>"']/g, (c) => `&#${c.charCodeAt(0)};`);
const when = (at) => new Date(at).toISOString().slice(0, 16).replace("T", " ") + " UTC";
const REASONS = { nickname: "Inappropriate nickname", harassment: "Harassment or repeated invitations", other: "Other" };
const DONE = { dismiss: "Dismissed", rename: "Nickname reset", suspend: "Suspended", reinstate: "Reinstated" };

async function show(env) {
  const [open, past, suspended] = await env.FRIENDS.batch([
    env.FRIENDS.prepare(`SELECT r.*, p.nickname AS now, p.status FROM reports r JOIN profiles p ON p.id = r.reported
      WHERE closed IS NULL ORDER BY r.at LIMIT 500`),
    env.FRIENDS.prepare("SELECT * FROM actions WHERE at > ? ORDER BY at DESC LIMIT 200").bind(Date.now() - 90 * DAY),
    env.FRIENDS.prepare("SELECT id, nickname FROM profiles WHERE status = 'suspended' LIMIT 200"),
  ]);
  const cases = Map.groupBy(open.results, (row) => row.reported);
  const button = (id, nickname, action, label, sure) => `<form method="post"${sure ? ` onsubmit="return confirm('${sure}')"` : ""}>
    <input type="hidden" name="id" value="${safe(id)}"><input type="hidden" name="nickname" value="${safe(nickname)}">
    <button name="action" value="${action}">${label}</button></form>`;
  const list = [...cases].map(([id, rows]) => {
    const { now, status } = rows[0];
    const before = past.results.filter((row) => row.profile === id);
    return `<section><h2>${safe(now)}</h2>
      ${status === "rename" ? "<p>Hidden until they choose a new nickname.</p>" : status === "suspended" ? "<p>Suspended.</p>" : ""}
      <ul>${rows.map((row) => `<li>${REASONS[row.reason]}${row.nickname !== now ? `, as <b>${safe(row.nickname)}</b>` : ""}
        <small>${when(row.at)} · ${row.invites} invitations to the reporter that week</small></li>`).join("")}</ul>
      ${before.length ? `<p><small>Before: ${before.map((row) => `${DONE[row.action]} (${when(row.at).slice(0, 10)})`).join(", ")}</small></p>` : ""}
      <div>${button(id, now, "dismiss", "Dismiss")}${status === "active" ? button(id, now, "rename", "Reset nickname") : ""}
      ${status !== "suspended" ? button(id, now, "suspend", "Suspend", "Suspend this player from Friends?") : ""}</div></section>`;
  }).join("");
  const html = `<!DOCTYPE html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>Tomomix reports</title><style>
  :root { color-scheme: light dark; } body { font: 17px/1.45 -apple-system, system-ui, sans-serif; max-width: 640px; margin: 0 auto; padding: 20px; }
  section { border: 1px solid #8885; border-radius: 14px; padding: 4px 16px 14px; margin: 14px 0; } h2 { overflow-wrap: anywhere; } small { display: block; opacity: .7; }
  form { display: inline-block; margin: 0 8px 8px 0; } button { font: inherit; padding: 9px 14px; border-radius: 10px; border: 1px solid #8887; }
</style></head><body><h1>Reports</h1>${list || "<p>Nothing to review.</p>"}
<h1>Suspended</h1>${suspended.results.map((row) => `<section><h2>${safe(row.nickname)}</h2>${button(row.id, row.nickname, "reinstate", "Reinstate")}</section>`).join("") || "<p>Nobody.</p>"}
<h1>Last 90 days</h1><ul>${past.results.map((row) => `<li>${DONE[row.action]}: ${safe(row.nickname)}<small>${when(row.at)}</small></li>`).join("") || "<li>Nothing yet.</li>"}</ul>
</body></html>`;
  return new Response(html, { headers: { "Content-Type": "text/html; charset=utf-8", "Cache-Control": "no-store", "X-Frame-Options": "DENY" } });
}
