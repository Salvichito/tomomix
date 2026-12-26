CREATE TABLE reports (
  id TEXT PRIMARY KEY,
  reporter TEXT NOT NULL,
  reported TEXT NOT NULL,
  nickname TEXT NOT NULL,                     -- as it was when reported
  reason TEXT NOT NULL,                       -- nickname, harassment, other
  invites INTEGER NOT NULL,                   -- sent to the reporter in the last 7 days
  at INTEGER NOT NULL,
  closed INTEGER,
  mailed INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX reports_reported ON reports (reported);

CREATE TABLE actions (
  profile TEXT NOT NULL,
  action TEXT NOT NULL,                       -- dismiss, rename, suspend, reinstate
  nickname TEXT NOT NULL,
  at INTEGER NOT NULL
);
CREATE INDEX actions_profile ON actions (profile);
