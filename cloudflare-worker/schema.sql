-- Cloudflare D1 schema for VYNOZA zero-cost FCM push worker

CREATE TABLE IF NOT EXISTS oauth_cache (
  cache_key TEXT PRIMARY KEY,
  access_token TEXT NOT NULL,
  expires_at_ms INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS dispatched_events (
  event_key TEXT PRIMARY KEY,
  event_type TEXT NOT NULL,
  actor_id TEXT NOT NULL,
  recipient_id TEXT NOT NULL,
  target_id TEXT NOT NULL,
  created_at_ms INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_dispatched_events_created_at
  ON dispatched_events (created_at_ms);

CREATE TABLE IF NOT EXISTS activity_cooldowns (
  cooldown_key TEXT PRIMARY KEY,
  last_sent_at_ms INTEGER NOT NULL
);
