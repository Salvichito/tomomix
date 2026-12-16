// Tomomix internet play relay.
//
// Two phones, one room. The inviter opens /ws/new and gets a 6-letter
// code; the friend opens /ws/join/<CODE>. From then on every binary
// WebSocket message one phone sends is handed to the other, untouched.
// The relay never reads them (they are the Tamas' infrared signals plus
// a small "which Tama am I" hello the apps check themselves), and it
// keeps nothing once either phone leaves.
//
// Text messages from the relay to a phone (JSON):
//   {"t":"room","code":"ABCDEF"}   your invite code (inviter only)
//   {"t":"peer"}                   the other phone is here, say hello
// The relay ends a room by closing the sockets, with these codes:
//   4000 the other phone left      4404 no such invite (wrong or used)
//   4408 the invite expired        4409 someone already joined
// "ping" text gets "pong" without waking the room (keeps mobile
// networks from dropping a quiet connection).
//
// Also serves the invite link page (/j/<CODE>) and the two files that
// let iPhone and Android open those links straight in the app.

import { handleSync } from "./sync.js";
export { SyncGroup, SyncPair, SyncLimiter } from "./sync.js";

const CODE_LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ"; // no I or O
const CODE_RE = /^[A-HJ-NP-Z]{6}$/;
const MODEL_RE = /^[a-z0-9~_-]{1,40}$/;
const INVITE_MINUTES = 10;
const MAX_MESSAGE = 64 * 1024;

function newCode() {
  const bytes = crypto.getRandomValues(new Uint8Array(6));
  return Array.from(bytes, (b) => CODE_LETTERS[b % CODE_LETTERS.length]).join("");
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const path = url.pathname;

    // Tomomix Sync (see sync.js).
    const synced = await handleSync(request, env);
    if (synced) return synced;

    if (path === "/ws/new") {
      if (request.headers.get("Upgrade") !== "websocket") return new Response("WebSocket only", { status: 426 });
      // A clash with a live room is very unlikely; try a few codes.
      for (let i = 0; i < 5; i++) {
        const code = newCode();
        const room = env.ROOMS.get(env.ROOMS.idFromName(code));
        const headers = new Headers(request.headers);
        headers.set("X-Room-Code", code);
        headers.set("X-Room-Role", "host");
        const response = await room.fetch(new Request(request.url, { headers }));
        if (response.status !== 409) return response;
      }
      return new Response("Busy, try again", { status: 503 });
    }

    const join = path.match(/^\/ws\/join\/([A-Za-z]{6})$/);
    if (join) {
      if (request.headers.get("Upgrade") !== "websocket") return new Response("WebSocket only", { status: 426 });
      const code = join[1].toUpperCase();
      const room = env.ROOMS.get(env.ROOMS.idFromName(code));
      const headers = new Headers(request.headers);
      headers.set("X-Room-Code", code);
      headers.set("X-Room-Role", "guest");
      return room.fetch(new Request(request.url, { headers }));
    }

    const page = path.match(/^\/j\/([A-Za-z]{6})\/?$/);
    if (page) return invitePage(page[1].toUpperCase(), url.searchParams.get("m"), env);

    if (path === "/.well-known/apple-app-site-association") {
      if (!env.APPLE_APP_ID) return new Response("Not found", { status: 404 });
      return Response.json({
        applinks: { details: [{ appIDs: [env.APPLE_APP_ID], components: [{ "/": "/j/*" }] }] },
      });
    }

    if (path === "/.well-known/assetlinks.json") {
      const prints = (env.ANDROID_CERT_SHA256 || "").split(",").map((s) => s.trim()).filter(Boolean);
      if (!env.ANDROID_PACKAGE || prints.length === 0) return new Response("Not found", { status: 404 });
      return Response.json([
        {
          relation: ["delegate_permission/common.handle_all_urls"],
          target: { namespace: "android_app", package_name: env.ANDROID_PACKAGE, sha256_cert_fingerprints: prints },
        },
      ]);
    }

    if (path === "/") return new Response("Tomomix relay\n");
    return new Response("Not found", { status: 404 });
  },
};

/// What a friend sees if the link opens in a browser instead of the app
/// (app not installed, or the phone didn't hand it over).
function invitePage(code, model, env) {
  if (!CODE_RE.test(code)) return new Response("Not found", { status: 404 });
  const m = model && MODEL_RE.test(model) ? model : "";
  const appLink = `tomomix://join?code=${code}${m ? `&m=${encodeURIComponent(m)}` : ""}`;
  const html = `<!DOCTYPE html>
<html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Join me in Tomomix</title>
<style>
  body { font: 17px/1.45 -apple-system, system-ui, sans-serif; margin: 0; padding: 32px 24px; text-align: center;
         background: #fff6fa; color: #2b2230; }
  h1 { font-size: 26px; margin: 24px 0 8px; }
  .code { font: 700 34px/1 ui-monospace, monospace; letter-spacing: 6px; margin: 20px 0; }
  a.button { display: block; max-width: 320px; margin: 14px auto; padding: 15px; border-radius: 14px;
             background: #e8467c; color: #fff; text-decoration: none; font-weight: 600; }
  a.store { background: #fff; color: #2b2230; border: 1px solid #e3d3dc; }
  p { color: #6d5f73; max-width: 360px; margin: 8px auto; }
</style></head>
<body>
  <h1>A friend wants to connect Tamas</h1>
  <p>Open Tomomix to connect. If it asks, the invite code is:</p>
  <div class="code">${code}</div>
  <a class="button" href="${appLink}">Open Tomomix</a>
  <p>Don't have Tomomix yet?</p>
  <a class="button store" href="${env.APP_STORE_URL}">Get it for iPhone</a>
  <a class="button store" href="${env.PLAY_STORE_URL}">Get it for Android</a>
  <p>Invites last ${INVITE_MINUTES} minutes.</p>
</body></html>`;
  return new Response(html, { headers: { "Content-Type": "text/html; charset=utf-8", "Cache-Control": "no-store" } });
}

/// One invite: the inviter's socket ("host") and, once they arrive, the
/// friend's ("guest"). Uses WebSocket hibernation, so a quiet room costs
/// nothing between messages.
export class Room {
  constructor(ctx, env) {
    this.ctx = ctx;
    this.ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair("ping", "pong"));
  }

  async fetch(request) {
    const code = request.headers.get("X-Room-Code");
    const role = request.headers.get("X-Room-Role");
    const storage = this.ctx.storage;

    if (role === "host") {
      if (await storage.get("created")) return new Response("Taken", { status: 409 });
      await storage.put("created", Date.now());
      await storage.setAlarm(Date.now() + INVITE_MINUTES * 60 * 1000);
      const [client, server] = Object.values(new WebSocketPair());
      this.ctx.acceptWebSocket(server, ["host"]);
      server.send(JSON.stringify({ t: "room", code }));
      return new Response(null, { status: 101, webSocket: client });
    }

    const [client, server] = Object.values(new WebSocketPair());
    const hosts = this.ctx.getWebSockets("host");
    if (!(await storage.get("created")) || hosts.length === 0) {
      server.accept();
      server.close(4404, "No such invite");
      return new Response(null, { status: 101, webSocket: client });
    }
    if ((await storage.get("joined")) || this.ctx.getWebSockets("guest").length > 0) {
      server.accept();
      server.close(4409, "Already joined");
      return new Response(null, { status: 101, webSocket: client });
    }
    await storage.put("joined", true);
    await storage.deleteAlarm();
    this.ctx.acceptWebSocket(server, ["guest"]);
    const hello = JSON.stringify({ t: "peer" });
    for (const ws of hosts) ws.send(hello);
    server.send(hello);
    return new Response(null, { status: 101, webSocket: client });
  }

  async webSocketMessage(ws, message) {
    if (typeof message === "string") return; // only "ping" is expected
    if (message.byteLength > MAX_MESSAGE) return;
    const mine = this.ctx.getTags(ws)[0];
    const other = mine === "host" ? "guest" : "host";
    for (const peer of this.ctx.getWebSockets(other)) {
      try { peer.send(message); } catch { /* closing */ }
    }
  }

  async webSocketClose(ws) {
    await this.end(ws, 4000, "Friend left");
  }

  async webSocketError(ws) {
    await this.end(ws, 4000, "Friend left");
  }

  /// The invite ran out before a friend joined.
  async alarm() {
    if (await this.ctx.storage.get("joined")) return;
    await this.end(null, 4408, "Invite expired");
  }

  async end(gone, code, reason) {
    for (const ws of this.ctx.getWebSockets()) {
      if (ws === gone) continue;
      try { ws.close(code, reason); } catch { /* already closed */ }
    }
    await this.ctx.storage.deleteAlarm();
    await this.ctx.storage.deleteAll();
  }
}
