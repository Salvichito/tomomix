CREATE TABLE profiles (
  id TEXT PRIMARY KEY,
  number TEXT NOT NULL UNIQUE,
  nickname TEXT NOT NULL,
  avatar TEXT NOT NULL,
  status TEXT NOT NULL DEFAULT 'active',      -- active, suspended, rename
  disabled INTEGER NOT NULL DEFAULT 0,
  appear_offline INTEGER NOT NULL DEFAULT 0,
  requests_open INTEGER NOT NULL DEFAULT 1,
  recovery_version INTEGER NOT NULL DEFAULT 1,
  recovery_hash TEXT NOT NULL UNIQUE,
  created INTEGER NOT NULL
);

CREATE TABLE devices (
  id TEXT PRIMARY KEY,
  profile TEXT NOT NULL,
  token_hash TEXT NOT NULL,
  name TEXT NOT NULL,
  platform TEXT NOT NULL,
  added INTEGER NOT NULL
);
CREATE INDEX devices_profile ON devices (profile);

-- One row per pair of players, a < b. "asker" sent the request.
CREATE TABLE links (
  a TEXT NOT NULL,
  b TEXT NOT NULL,
  state TEXT NOT NULL,                        -- pending, friends
  asker TEXT NOT NULL,
  at INTEGER NOT NULL,
  expires INTEGER,                            -- pending only
  PRIMARY KEY (a, b)
) WITHOUT ROWID;
CREATE INDEX links_b ON links (b);

CREATE TABLE blocks (
  blocker TEXT NOT NULL,
  blocked TEXT NOT NULL,
  at INTEGER NOT NULL,
  PRIMARY KEY (blocker, blocked)
) WITHOUT ROWID;
CREATE INDEX blocks_blocked ON blocks (blocked);

-- Numbers that were changed or deleted are never given to someone else.
CREATE TABLE retired_numbers (number TEXT PRIMARY KEY) WITHOUT ROWID;

-- One pairing code per profile at a time.
CREATE TABLE pairs (
  code TEXT PRIMARY KEY,
  profile TEXT NOT NULL UNIQUE,
  expires INTEGER NOT NULL
) WITHOUT ROWID;

CREATE TABLE limits (
  key TEXT PRIMARY KEY,
  n INTEGER NOT NULL,
  resets INTEGER NOT NULL
) WITHOUT ROWID;
