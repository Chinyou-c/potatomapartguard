'use strict';

const assert = require('node:assert/strict');
const { copyFileSync, mkdirSync, writeFileSync } = require('node:fs');
const path = require('node:path');
const { DatabaseSync } = require('node:sqlite');
const { start, config } = require('./pmag-smoke.cjs');

function snapshot(file) {
  const database = new DatabaseSync(file, { readOnly: true });
  try {
    const version = database.prepare('PRAGMA user_version').get().user_version;
    const applications = database.prepare('SELECT id,status,applicant_uuid FROM applications ORDER BY id').all();
    const originals = database.prepare('SELECT map_id,owner_uuid FROM map_originals ORDER BY map_id').all();
    const copies = database.prepare('SELECT copy_map_id,source_map_id FROM map_copies ORDER BY copy_map_id').all();
    const trusts = database.prepare('SELECT owner_uuid,trusted_uuid FROM trusts ORDER BY owner_uuid,trusted_uuid').all();
    const notifications = database.prepare('SELECT id,player_uuid,delivered_at FROM pending_notifications ORDER BY id').all();
    return { version, applications, originals, copies, trusts, notifications };
  } finally {
    database.close();
  }
}

async function run() {
  const source = process.argv[5];
  assert(source, 'Provide the cleanly stopped preview 2 database as the fourth argument');
  const before = snapshot(source);
  assert.equal(before.version, 1);
  assert(before.applications.length > 0 && before.originals.length > 0 && before.copies.length > 0);
  mkdirSync(path.dirname(config), { recursive: true });
  writeFileSync(config, 'web:\n  enabled: false\narchive:\n  auto-restore-on-start: false\n', { flag: 'wx' });
  const target = path.join(path.dirname(config), 'database.db');
  copyFileSync(source, target);
  const server = start('migration');
  try {
    await server.ready();
    const after = snapshot(target);
    assert.equal(after.version, 2);
    assert.deepEqual({ ...after, version: 1 }, before);
    console.log('PASS preview 2 SQLite migrated to v2 with applications, map IDs, trust and notifications preserved');
  } finally {
    await server.stop();
  }
}

run().catch(error => {
  console.error(error.stack);
  process.exitCode = 1;
});
