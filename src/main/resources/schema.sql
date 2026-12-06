CREATE TABLE IF NOT EXISTS map_originals (
  map_id INTEGER PRIMARY KEY, owner_uuid TEXT NOT NULL, owner_name TEXT NOT NULL,
  created_at INTEGER NOT NULL, display_name TEXT
);
CREATE TABLE IF NOT EXISTS map_copies (
  copy_map_id INTEGER PRIMARY KEY, source_map_id INTEGER NOT NULL REFERENCES map_originals(map_id)
);
CREATE TABLE IF NOT EXISTS applications (
  id INTEGER PRIMARY KEY AUTOINCREMENT, applicant_uuid TEXT NOT NULL, applicant_name TEXT NOT NULL,
  display_name TEXT, world TEXT NOT NULL,
  min_x INTEGER NOT NULL, min_z INTEGER NOT NULL, max_x INTEGER NOT NULL, max_z INTEGER NOT NULL,
  pos1_x INTEGER NOT NULL, pos1_y INTEGER NOT NULL, pos1_z INTEGER NOT NULL,
  status TEXT NOT NULL CHECK (status IN ('pending','approved','rejected','destroyed','unlocked')),
  image_path TEXT, thumb_path TEXT, applied_at INTEGER NOT NULL, reviewed_at INTEGER,
  reviewer TEXT, reject_reason TEXT
);
CREATE TABLE IF NOT EXISTS regions (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  application_id INTEGER UNIQUE NOT NULL REFERENCES applications(id), owner_uuid TEXT NOT NULL,
  world TEXT NOT NULL, min_x INTEGER NOT NULL, min_z INTEGER NOT NULL,
  max_x INTEGER NOT NULL, max_z INTEGER NOT NULL, created_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS pending_notifications (
  id INTEGER PRIMARY KEY AUTOINCREMENT, player_uuid TEXT NOT NULL,
  message TEXT NOT NULL, created_at INTEGER NOT NULL, delivered_at INTEGER
);
CREATE TABLE IF NOT EXISTS written_maps (
  map_id INTEGER PRIMARY KEY, world TEXT NOT NULL, center_x INTEGER NOT NULL, center_z INTEGER NOT NULL,
  owner_uuid TEXT, application_id INTEGER REFERENCES applications(id), created_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS trusts (
  owner_uuid TEXT NOT NULL, trusted_uuid TEXT NOT NULL, created_at INTEGER NOT NULL,
  PRIMARY KEY (owner_uuid, trusted_uuid)
);
CREATE TABLE IF NOT EXISTS map_archive (
  id INTEGER PRIMARY KEY AUTOINCREMENT, archive_key TEXT, map_id INTEGER, world TEXT,
  min_x INTEGER, min_y INTEGER, min_z INTEGER, max_x INTEGER, max_y INTEGER, max_z INTEGER,
  pixels BLOB, blocks BLOB, meta TEXT, source TEXT NOT NULL, created_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS archive_map ON map_archive(map_id, id DESC);
CREATE INDEX IF NOT EXISTS copy_source ON map_copies(source_map_id);
CREATE INDEX IF NOT EXISTS written_map_centers ON written_maps(world,center_x,center_z);
CREATE TABLE IF NOT EXISTS archive_maps (
  archive_id INTEGER NOT NULL REFERENCES map_archive(id), map_id INTEGER NOT NULL,
  pixels BLOB NOT NULL, metadata TEXT NOT NULL,
  PRIMARY KEY (archive_id,map_id)
);
CREATE INDEX IF NOT EXISTS archived_map_id ON archive_maps(map_id,archive_id DESC);
CREATE TABLE IF NOT EXISTS destructions (
  application_id INTEGER PRIMARY KEY REFERENCES applications(id), archive_id INTEGER REFERENCES map_archive(id)
);
CREATE TABLE IF NOT EXISTS blanked_maps (map_id INTEGER PRIMARY KEY);
CREATE TABLE IF NOT EXISTS map_deliveries (
  application_id INTEGER NOT NULL REFERENCES applications(id), tile INTEGER NOT NULL, map_id INTEGER NOT NULL,
  player_uuid TEXT NOT NULL, delivered_at INTEGER, PRIMARY KEY(application_id,tile)
);
CREATE TABLE IF NOT EXISTS generations (application_id INTEGER PRIMARY KEY REFERENCES applications(id));
CREATE TABLE IF NOT EXISTS archive_jobs (job_key TEXT PRIMARY KEY, payload TEXT NOT NULL);
