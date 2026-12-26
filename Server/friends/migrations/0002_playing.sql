-- Who's online. "online" is only a hint: the player's own Durable Object
-- has the last word (see player.js).
ALTER TABLE profiles ADD COLUMN online INTEGER NOT NULL DEFAULT 0;
ALTER TABLE profiles ADD COLUMN last_model TEXT;

CREATE TABLE invites (
  id TEXT PRIMARY KEY,
  sender TEXT NOT NULL,
  receiver TEXT NOT NULL,
  sender_device TEXT NOT NULL,
  receiver_device TEXT,
  sender_model TEXT NOT NULL,
  receiver_model TEXT,
  state TEXT NOT NULL DEFAULT 'open',         -- open, accepted, declined, cancelled, cant, ended
  code TEXT,                                  -- the relay room, once made
  expires INTEGER NOT NULL,
  ended INTEGER
);
CREATE INDEX invites_sender ON invites (sender);
CREATE INDEX invites_receiver ON invites (receiver);
