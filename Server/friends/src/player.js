// One player, while any of their phones has Tomomix open: who's there,
// what they play, and the way to reach them. Nothing is stored here; the
// open sockets are all there is, so an idle player costs nothing.
//
// The phone sends "ping" every 12 s, answered without waking this object
// (Cloudflare doesn't bill those), and {"t":"play", model, busy} when it
// changes, and {"t":"toys", models} with one model of each kind it can
// connect, so a friend only offers what both have. It gets {"t":"news"} (ask /v1/me again), {"t":"invite", invite},
// {"t":"friend", id, state} (a friend came or left: online or offline) and
// {"t":"passive"} (another of the player's phones took over: say "play"
// again at the next button press).
import { DurableObject } from "cloudflare:workers";

const GONE_AFTER = 30000;
const MOST_TOYS = 40;
export const MODEL = /^[a-z0-9-]{1,40}$/;

export class Player extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair("ping", "pong"));
  }

  /// A phone comes in. The Worker has checked who it is.
  async fetch(request) {
    const device = request.headers.get("X-Device");
    const profile = request.headers.get("X-Profile");
    for (const old of this.ctx.getWebSockets(device)) old.close(4000, "replaced");
    const [client, server] = Object.values(new WebSocketPair());
    this.ctx.acceptWebSocket(server, [device]);
    const now = Date.now();
    server.serializeAttachment({ device, profile, seen: now, touched: now, model: null, busy: false });
    await this.mark(profile, true);
    for (const other of this.fresh()) if (other !== server) say(other, { t: "passive" });
    return new Response(null, { status: 101, webSocket: client });
  }

  save(profile, set, where, ...values) {
    return this.env.FRIENDS.prepare(`UPDATE profiles SET ${set} WHERE id = ? AND ${where}`).bind(...values, profile).run();
  }

  /// Comes or goes, and the friends who are there hear of it. Only a real
  /// change counts, so a second phone says nothing.
  async mark(profile, online) {
    const row = await this.env.FRIENDS.prepare(
      "UPDATE profiles SET online = ?1 WHERE id = ?2 AND online = ?3 RETURNING appear_offline")
      .bind(online ? 1 : 0, profile, online ? 0 : 1).first();
    if (row && !row.appear_offline) this.ctx.waitUntil(tellFriends(this.env, profile, online ? "online" : "offline"));
  }

  /// Phones heard from lately. A phone that lost its signal never says bye.
  fresh() {
    const now = Date.now();
    return this.ctx.getWebSockets().filter((socket) => {
      if (socket.readyState !== WebSocket.OPEN) return false;
      const ping = this.ctx.getWebSocketAutoResponseTimestamp(socket)?.getTime() ?? 0;
      return now - Math.max(ping, socket.deserializeAttachment().seen) < GONE_AFTER;
    });
  }

  /// The phone that speaks for the player: one that is connected to a
  /// friend, else the last one touched.
  active() {
    const rank = (socket) => { const a = socket.deserializeAttachment(); return a.touched + (a.busy ? 1e15 : 0); };
    return this.fresh().sort((x, y) => rank(y) - rank(x))[0] ?? null;
  }

  async webSocketMessage(socket, text) {
    if (typeof text !== "string" || text.length > 2000) return;
    let message;
    try { message = JSON.parse(text); } catch { return; }
    if (message?.t === "toys") {
      if (!Array.isArray(message.models) || message.models.length > MOST_TOYS || !message.models.every((id) => typeof id === "string" && MODEL.test(id))) return;
      // Says nothing about which phone is in use.
      return socket.serializeAttachment({ ...socket.deserializeAttachment(), seen: Date.now(), toys: message.models });
    }
    if (message?.t !== "play" || !MODEL.test(message.model)) return;
    const was = this.active();
    const mine = socket.deserializeAttachment();
    const now = Date.now();
    const changed = mine.model !== message.model;
    socket.serializeAttachment({ ...mine, seen: now, touched: now, model: message.model, busy: message.busy === true });
    if (was !== socket) for (const other of this.fresh()) if (other !== socket) say(other, { t: "passive" });
    // While appearing offline, friends keep seeing the toy from before.
    if (changed || was !== socket) {
      await this.save(mine.profile, "last_model = ?", "appear_offline = 0", message.model);
    }
  }

  async webSocketClose(socket, code) {
    try { socket.close(code === 1005 || code === 1006 ? 1000 : code); } catch {}
    await this.left(socket);
  }

  async webSocketError(socket) {
    await this.left(socket);
  }

  async left(socket) {
    if (this.fresh().some((other) => other !== socket)) return;
    await this.mark(socket.deserializeAttachment().profile, false);
  }

  // ---- Asked by the Worker

  async peek(profile) {
    const socket = this.active();
    if (!socket) {
      await this.mark(profile, false);
      return { state: "offline" };
    }
    const busy = this.fresh().some((one) => one.deserializeAttachment().busy);
    const { model, device, toys } = socket.deserializeAttachment();
    return { state: busy ? "busy" : "online", model, device, toys };
  }

  /// To one device, or to the one in use (null), or to all ("*").
  async push(message, device = null) {
    const sockets = device === null ? [this.active()].filter(Boolean)
      : this.fresh().filter((socket) => device === "*" || socket.deserializeAttachment().device === device);
    for (const socket of sockets) say(socket, message);
    return sockets.length > 0;
  }

  /// A removed device, or everyone ("*").
  async kick(device) {
    for (const socket of this.ctx.getWebSockets()) {
      if (device === "*" || socket.deserializeAttachment().device === device) socket.close(4001, "signed out");
    }
  }
}

/// To the friends who have Tomomix open. At most 45: the free plan allows 50
/// calls at a time, and everyone asks again every few minutes anyway.
export async function tellFriends(env, id, state) {
  const { results } = await env.FRIENDS.prepare(
    `SELECT p.id FROM (SELECT b AS id FROM links WHERE a = ?1 AND state = 'friends'
       UNION ALL SELECT a FROM links WHERE b = ?1 AND state = 'friends') l
     JOIN profiles p ON p.id = l.id WHERE p.online AND NOT p.disabled LIMIT 45`).bind(id).all();
  await Promise.allSettled(results.map((row) =>
    env.PLAYERS.get(env.PLAYERS.idFromName(row.id)).push({ t: "friend", id, state }, "*")));
}

function say(socket, message) {
  try { socket.send(JSON.stringify(message)); } catch {}
}
