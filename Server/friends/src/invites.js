// "Connect" invitations between friends. They live in the database, so two
// taps can't both win; the sockets only carry the news. Once accepted, the
// sender's app opens a room on the relay as it always has and leaves its
// code here for the other phone. Only those two ever see it.
import { MODEL } from "./player.js";

const OPEN_FOR = 60000;
const COOLDOWN = 60000;

export function invites({ refuse, needActive, limit, randomHex, person, pairOf }) {
  const player = (c, id) => c.env.PLAYERS.get(c.env.PLAYERS.idFromName(id));
  const tell = (c, id, message, device) => player(c, id).push(message, device).catch(() => false);

  /// One invitation as `viewer` sees it. Declined and expired look alike.
  async function view(c, row, viewer) {
    const mine = row.sender === viewer;
    const them = await c.sql("SELECT id, nickname, avatar, status FROM profiles WHERE id = ?", mine ? row.receiver : row.sender).first();
    let state = row.state;
    if (state === "open" && row.expires <= c.now) state = "expired";
    if (mine && (state === "expired" || state === "declined")) state = "unavailable";
    return {
      id: row.id, mine, friend: them ? person(them) : null, state,
      model: mine ? row.receiver_model : row.sender_model,
      seconds: state === "open" ? Math.ceil((row.expires - c.now) / 1000) : 0,
      code: row.state === "accepted" ? row.code : null,
    };
  }

  const get = (c, id) => c.sql("SELECT * FROM invites WHERE id = ?1 AND (sender = ?2 OR receiver = ?2)", id, c.me.id).first();
  async function tellBoth(c, row) {
    await Promise.all([[row.sender, row.sender_device], [row.receiver, row.receiver_device]]
      .map(async ([id, device]) => tell(c, id, { t: "invite", invite: await view(c, row, id) }, device)));
  }

  /// The invitation this player is in the middle of, for a phone that
  /// comes back. Not on phones that didn't take part.
  async function current(c) {
    const row = await c.sql(
      `SELECT * FROM invites WHERE state = 'open' AND expires > ?2 AND ((sender = ?1 AND sender_device = ?3) OR receiver = ?1)
       ORDER BY expires DESC LIMIT 1`, c.me.id, c.now, c.device).first();
    return row ? view(c, row, c.me.id) : null;
  }

  async function invite(c) {
    needActive(c);
    const { friend, model } = c.body;
    if (typeof friend !== "string" || !MODEL.test(model)) refuse(400, "bad_request");
    await limit(c, "invite:" + c.me.id, 60, 3600000);
    const [a, b] = pairOf(c.me.id, friend);
    const them = await c.sql(
      `SELECT p.* FROM links JOIN profiles p ON p.id = ?1 WHERE a = ?2 AND b = ?3 AND state = 'friends'
       AND p.status <> 'suspended' AND disabled = 0`, friend, a, b).first() ?? refuse(404, "unavailable");
    // They invited us first: show that one instead.
    const crossed = await c.sql("SELECT * FROM invites WHERE sender = ? AND receiver = ? AND state = 'open' AND expires > ?", friend, c.me.id, c.now).first();
    if (crossed) return { invite: await view(c, crossed, c.me.id) };
    const last = await c.sql(
      `SELECT MAX(CASE state WHEN 'open' THEN expires ELSE ended END) AS at FROM invites
       WHERE sender = ? AND receiver = ? AND state IN ('open', 'declined', 'cancelled')`, c.me.id, friend).first();
    if (last.at && last.at <= c.now && last.at + COOLDOWN > c.now) refuse(429, "cooldown", { seconds: Math.ceil((last.at + COOLDOWN - c.now) / 1000) });
    const there = them.online && !them.appear_offline ? await player(c, friend).peek(friend) : null;
    if (there?.state !== "online") refuse(409, "unavailable");
    const id = randomHex(16);
    const made = await c.sql(
      `INSERT INTO invites (id, sender, receiver, sender_device, sender_model, expires)
       SELECT ?1, ?2, ?3, ?4, ?5, ?6 WHERE NOT EXISTS (SELECT 1 FROM invites WHERE sender = ?2 AND state = 'open' AND expires > ?7)`,
      id, c.me.id, friend, c.device, model, c.now + OPEN_FOR, c.now).run();
    if (!made.meta.changes) refuse(409, "one_at_a_time");
    const row = await get(c, id);
    if (!(await tell(c, friend, { t: "invite", invite: await view(c, row, friend) }))) {
      // Gone in the meantime. Nothing arrived, so no waiting time.
      await c.sql("UPDATE invites SET state = 'ended', ended = ? WHERE id = ?", c.now, id).run();
      refuse(409, "unavailable");
    }
    return { invite: await view(c, row, c.me.id) };
  }

  async function show(c, id) {
    return { invite: await view(c, (await get(c, id)) ?? refuse(404, "no_invite"), c.me.id) };
  }

  async function accept(c, id) {
    needActive(c);
    if (!MODEL.test(c.body.model)) refuse(400, "bad_request");
    const done = await c.sql(
      `UPDATE invites SET state = 'accepted', ended = ?1, receiver_device = ?2, receiver_model = ?3
       WHERE id = ?4 AND receiver = ?5 AND state = 'open' AND expires > ?1
       AND EXISTS (SELECT 1 FROM links WHERE state = 'friends' AND a = MIN(sender, receiver) AND b = MAX(sender, receiver))
       AND NOT EXISTS (SELECT 1 FROM invites other WHERE other.receiver = ?5 AND other.state = 'accepted' AND other.code IS NULL AND other.ended > ?1 - 15000)`,
      c.now, c.device, c.body.model, id, c.me.id).run();
    const row = await get(c, id);
    if (!done.meta.changes) {
      // The answer to an earlier tap got lost.
      if (row?.state === "accepted" && row.receiver_device === c.device) return show(c, id);
      refuse(404, "no_invite");
    }
    // Anyone else waiting for either of the two: no longer free, no penalty.
    const rest = await c.sql(
      `UPDATE invites SET state = 'ended', ended = ?1 WHERE state = 'open' AND expires > ?1 AND (sender IN (?2, ?3) OR receiver IN (?2, ?3)) RETURNING *`,
      c.now, row.sender, row.receiver).all();
    await Promise.all([tellBoth(c, row), ...rest.results.map((other) => tellBoth(c, other))]);
    return show(c, id);
  }

  /// decline, cant (nothing here connects with it) and cancel.
  async function close(c, id, how) {
    const state = { decline: "declined", cant: "cant", cancel: "cancelled" }[how];
    const side = how === "cancel" ? "sender" : "receiver";
    const done = await c.sql(`UPDATE invites SET state = ?, ended = ? WHERE id = ? AND ${side} = ? AND state = 'open' AND expires > ?`,
      state, c.now, id, c.me.id, c.now).run();
    if (done.meta.changes) await tellBoth(c, await get(c, id));
    return { ok: true };
  }

  async function room(c, id) {
    const code = c.body.code;
    if (typeof code !== "string" || !/^[A-Z]{6}$/.test(code)) refuse(400, "bad_request");
    const done = await c.sql("UPDATE invites SET code = ? WHERE id = ? AND sender = ? AND state = 'accepted' AND code IS NULL AND ended > ?",
      code, id, c.me.id, c.now - 60000).run();
    if (!done.meta.changes) refuse(404, "no_invite");
    await tellBoth(c, await get(c, id));
    return { ok: true };
  }

  return { invite, show, accept, close, room, current, player, tell };
}
