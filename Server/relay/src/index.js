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
//   {"t":"room","code":"ABCDEF","key":"..."}   same, when the inviter
//                                  opened /ws/new?resume=1: the key lets
//                                  it come back to the same room with
//                                  /ws/rehost/<CODE>?key=<key> after its
//                                  app was in the background (sending
//                                  the code from another app kills the
//                                  socket). Such a room outlives the
//                                  inviter's socket until it expires, and
//                                  a friend who joins meanwhile waits:
//                                  what they send is kept for the inviter.
//   {"t":"peer"}                   the other phone is here, say hello
//   {"t":"peer","back":true}       same, and both apps opened with back=1:
//                                  a phone that drops (its app left the
//                                  screen) has RETURN_MINUTES to come back
//                                  with /ws/back/<CODE>?key=<key>. Then
//                                  both hear "peer" again and start their
//                                  link afresh.
//   {"t":"seat","key":"..."}       the friend's own key for that (the
//                                  inviter uses the one from "room")
//   {"t":"away"}                   the other phone dropped, wait for it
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
/// How long a phone that dropped out of a connection may take to return.
const RETURN_MINUTES = 2;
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

    const rehost = path.match(/^\/ws\/rehost\/([A-Za-z]{6})$/);
    if (rehost) {
      if (request.headers.get("Upgrade") !== "websocket") return new Response("WebSocket only", { status: 426 });
      const code = rehost[1].toUpperCase();
      const room = env.ROOMS.get(env.ROOMS.idFromName(code));
      const headers = new Headers(request.headers);
      headers.set("X-Room-Code", code);
      headers.set("X-Room-Role", "rehost");
      return room.fetch(new Request(request.url, { headers }));
    }

    const back = path.match(/^\/ws\/back\/([A-Za-z]{6})$/);
    if (back) {
      if (request.headers.get("Upgrade") !== "websocket") return new Response("WebSocket only", { status: 426 });
      const code = back[1].toUpperCase();
      const room = env.ROOMS.get(env.ROOMS.idFromName(code));
      const headers = new Headers(request.headers);
      headers.set("X-Room-Code", code);
      headers.set("X-Room-Role", "back");
      return room.fetch(new Request(request.url, { headers }));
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
///
/// Storage: created, joined, key (resumable rooms), paired (the inviter
/// has sent its first message, so both sides are talking), backlog (what
/// the friend sent while the inviter was away), hostBack / guestBack /
/// guestKey (that phone's app can return to a connection it dropped out
/// of, see /ws/back).
const MAX_BACKLOG = 32;

export class Room {
  constructor(ctx, env) {
    this.ctx = ctx;
    this.ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair("ping", "pong"));
  }

  refuse(code, reason) {
    const [client, server] = Object.values(new WebSocketPair());
    server.accept();
    server.close(code, reason);
    return new Response(null, { status: 101, webSocket: client });
  }

  async fetch(request) {
    const code = request.headers.get("X-Room-Code");
    const role = request.headers.get("X-Room-Role");
    const storage = this.ctx.storage;
    const url = new URL(request.url);

    if (role === "host") {
      if (await storage.get("created")) return new Response("Taken", { status: 409 });
      await storage.put("created", Date.now());
      await storage.setAlarm(Date.now() + INVITE_MINUTES * 60 * 1000);
      let key = null;
      if (url.searchParams.get("resume") === "1") {
        key = crypto.randomUUID();
        await storage.put("key", key);
        if (url.searchParams.get("back") === "1") await storage.put("hostBack", true);
      }
      const [client, server] = Object.values(new WebSocketPair());
      this.ctx.acceptWebSocket(server, ["host"]);
      server.send(JSON.stringify(key ? { t: "room", code, key } : { t: "room", code }));
      return new Response(null, { status: 101, webSocket: client });
    }

    if (role === "rehost") {
      const key = await storage.get("key");
      if (!(await storage.get("created")) || !key || url.searchParams.get("key") !== key) {
        return this.refuse(4404, "No such invite");
      }
      if (await storage.get("paired")) return this.refuse(4000, "Friend left");
      // The old socket may still look open here; this one replaces it.
      this.replace("host");
      const [client, server] = Object.values(new WebSocketPair());
      this.ctx.acceptWebSocket(server, ["host"]);
      server.send(JSON.stringify({ t: "room", code, key }));
      if (await storage.get("joined")) {
        server.send(await this.peerMessage());
        const backlog = (await storage.get("backlog")) || [];
        for (const message of backlog) server.send(message);
        await storage.delete("backlog");
      }
      return new Response(null, { status: 101, webSocket: client });
    }

    if (role === "back") {
      const given = url.searchParams.get("key");
      const mine = !given ? null
        : given === (await storage.get("key")) ? "host"
        : given === (await storage.get("guestKey")) ? "guest" : null;
      if (!mine || !(await storage.get("paired")) || !(await this.canReturn())) {
        return this.refuse(4404, "No such connection");
      }
      this.replace(mine);
      const [client, server] = Object.values(new WebSocketPair());
      this.ctx.acceptWebSocket(server, [mine]);
      const others = this.live(mine === "host" ? "guest" : "host");
      if (others.length === 0) {
        server.send(JSON.stringify({ t: "away" }));
      } else {
        // Both are here again: each says hello and starts counting from 0.
        await storage.deleteAlarm();
        const peer = await this.peerMessage();
        for (const ws of others) {
          try { ws.send(peer); } catch { /* closing */ }
        }
        server.send(peer);
      }
      return new Response(null, { status: 101, webSocket: client });
    }

    const resumable = !!(await storage.get("key"));
    const hosts = this.live("host");
    if (!(await storage.get("created")) || (hosts.length === 0 && !resumable)) {
      return this.refuse(4404, "No such invite");
    }
    if ((await storage.get("joined")) || this.ctx.getWebSockets("guest").length > 0) {
      return this.refuse(4409, "Already joined");
    }
    await storage.put("joined", true);
    if (resumable) {
      // Give an inviter who is away (sending the code) time to come back.
      await storage.setAlarm(Date.now() + INVITE_MINUTES * 60 * 1000);
    } else {
      await storage.deleteAlarm();
    }
    const [client, server] = Object.values(new WebSocketPair());
    this.ctx.acceptWebSocket(server, ["guest"]);
    if (resumable && url.searchParams.get("back") === "1") {
      const key = crypto.randomUUID();
      await storage.put({ guestBack: true, guestKey: key });
      server.send(JSON.stringify({ t: "seat", key }));
    }
    const hello = await this.peerMessage();
    for (const ws of hosts) ws.send(hello);
    server.send(hello);
    return new Response(null, { status: 101, webSocket: client });
  }

  /// This side's sockets that weren't replaced by a newer one or lost.
  live(role) {
    return this.ctx.getWebSockets(role).filter((ws) => !ws.deserializeAttachment()?.replaced);
  }

  /// This side is opening a new socket. The old one may still look open
  /// here; from now on nothing it says or does counts.
  replace(role) {
    for (const old of this.ctx.getWebSockets(role)) {
      old.serializeAttachment({ replaced: true });
      try { old.close(1000, "Replaced"); } catch { /* already gone */ }
    }
  }

  /// Both apps know how to return to a connection.
  async canReturn() {
    return !!(await this.ctx.storage.get("hostBack")) && !!(await this.ctx.storage.get("guestBack"));
  }

  async peerMessage() {
    return JSON.stringify((await this.canReturn()) ? { t: "peer", back: true } : { t: "peer" });
  }

  async webSocketMessage(ws, message) {
    if (typeof message === "string") return; // only "ping" is expected
    if (message.byteLength > MAX_MESSAGE) return;
    const mine = this.ctx.getTags(ws)[0];
    const storage = this.ctx.storage;
    if (ws.deserializeAttachment()?.replaced) return;
    if (mine === "host") {
      if (!(await storage.get("paired")) && (await storage.get("joined"))) {
        // Both sides are talking now: the room no longer waits for anyone.
        await storage.put("paired", true);
        await storage.delete("backlog");
        await storage.deleteAlarm();
      }
      for (const peer of this.live("guest")) {
        try { peer.send(message); } catch { /* closing */ }
      }
      return;
    }
    // Until the inviter answers, keep what the friend says: the inviter's
    // socket may be a dead one the relay hasn't noticed yet (its phone
    // is in the background), and a rehost replays all of it.
    if (!(await storage.get("paired")) && (await storage.get("key"))) {
      const backlog = (await storage.get("backlog")) || [];
      if (backlog.length < MAX_BACKLOG) {
        backlog.push(message);
        await storage.put("backlog", backlog);
      }
    }
    for (const peer of this.live("host")) {
      try { peer.send(message); } catch { /* closing */ }
    }
  }

  async webSocketClose(ws, code) {
    await this.socketGone(ws, code === 1000);
  }

  async webSocketError(ws) {
    await this.socketGone(ws, false);
  }

  /// `cancelled`: the phone closed on purpose (Cancel Invite, Disconnect),
  /// not a connection lost because its app went to the background.
  async socketGone(ws, cancelled) {
    const storage = this.ctx.storage;
    if (ws.deserializeAttachment()?.replaced) return;
    if (this.ctx.getTags(ws)[0] === "host" && !cancelled) {
      // A resumable inviter that stepped away
      // before the two were talking: keep the room for its return.
      if ((await storage.get("key")) && !(await storage.get("paired"))) return;
    }
    if (!cancelled && (await storage.get("paired")) && (await this.canReturn())) {
      // Dropped out of a connection: hold it for a while, and tell the other.
      ws.serializeAttachment({ replaced: true });
      await storage.setAlarm(Date.now() + RETURN_MINUTES * 60 * 1000);
      const away = JSON.stringify({ t: "away" });
      for (const other of this.live(this.ctx.getTags(ws)[0] === "host" ? "guest" : "host")) {
        try { other.send(away); } catch { /* closing */ }
      }
      return;
    }
    await this.end(ws, 4000, "Friend left");
  }

  /// The invite ran out before a friend joined (or before the inviter
  /// came back to a friend who did), or a phone that dropped out of a
  /// connection didn't return in time.
  async alarm() {
    if (await this.ctx.storage.get("paired")) {
      if (this.live("host").length && this.live("guest").length) return;
      await this.end(null, 4000, "Friend left");
      return;
    }
    if (!(await this.ctx.storage.get("key")) && (await this.ctx.storage.get("joined"))) return;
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
