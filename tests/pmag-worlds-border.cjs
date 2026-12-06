'use strict';

const assert = require('node:assert/strict');
const { mkdirSync, writeFileSync } = require('node:fs');
const path = require('node:path');
const { start, login, con, near, chat, until, photo, config } = require('./pmag-smoke.cjs');
const { matchEvent, pause } = require(path.resolve(process.argv[4]));

function varint(bytes, offset = 0) {
  let value = 0;
  for (let shift = 0; shift < 35; shift += 7) {
    const byte = bytes.readUInt8(offset++);
    value |= (byte & 127) << shift;
    if (byte < 128) return [value, offset];
  }
  throw new Error('Invalid VarInt');
}

function trace(client, ids) {
  const particles = [];
  const suggestions = new Map();
  const original = client.packet.bind(client);
  client.packet = (name, payload) => {
    if (name === 'LEVEL_PARTICLES') {
      const [id, end] = varint(payload);
      if (ids.includes(id)) {
        const dust = id === ids[2];
        const at = end + (dust ? 8 : 0);
        const [count, next] = varint(payload, at + 50);
        particles.push({
          id, color: dust ? payload.readUInt32BE(end) & 0xffffff : null, count,
          x: payload.readDoubleBE(at + 2), y: payload.readDoubleBE(at + 10), z: payload.readDoubleBE(at + 18),
          dx: payload.readFloatBE(at + 26), dy: payload.readFloatBE(at + 30), dz: payload.readFloatBE(at + 34),
          randomization: varint(payload, next)[0],
        });
      }
    }
    if (name === 'COMMAND_SUGGESTIONS') {
      const [id, end] = varint(payload);
      suggestions.set(id, payload.subarray(end));
    }
    original(name, payload);
  };
  return { particles, suggestions };
}

async function complete(client, seen, id, text) {
  suggest(client, id, text);
  return until(() => seen.suggestions.get(id), 'command suggestions for ' + text);
}

function suggest(client, id, text) {
  const data = Buffer.from(text);
  client.send('COMMAND_SUGGESTION', Buffer.from([id, data.length]), data);
}

async function world(server, client, key) {
  const from = client.events.length;
  await con(server, 'world teleport ' + key + ' ' + client.username, 'Teleported ' + client.username + ' to ' + key);
  await matchEvent(client, from, 'respawn', key);
}

async function frame(seen, from, origin, ids) {
  const [minX, y, minZ] = origin;
  const [edge, corner, dust] = ids;
  const maxX = minX + 128, maxZ = minZ + 128;
  const height = 100;
  const points = new Set();
  const key = (id, color, x, a, z, dx, dy, dz) => `${id}:${color}:${x}:${a}:${z}:${dx}:${dy}:${dz}`;
  for (const [id, color, x, z, dx, dz] of [
    [dust, 0xccff33, minX, minZ, 128, 0],
    [edge, null, minX, maxZ, 128, 0],
    [edge, null, minX, minZ, 0, 128],
    [edge, null, maxX, minZ, 0, 128],
  ]) {
    points.add(key(id, color, x, y, z, dx, height, dz));
    points.add(key(id, color, x, y, z, dx, 0, dz));
    points.add(key(id, color, x, y + height, z, dx, 0, dz));
  }
  for (const x of [minX, maxX]) {
    points.add(key(dust, 0xccff33, x, y, minZ, 0, height, 0));
    points.add(key(corner, null, x, y, maxZ, 0, height, 0));
  }
  await until(() => {
    const received = new Set(seen.particles.slice(from).filter(p => p.randomization === 1 && p.count > 1)
        .map(p => key(p.id, p.color, p.x, p.y, p.z, p.dx, p.dy, p.dz)));
    return [...points].every(point => received.has(point));
  }, 'four 100-block-high walls with a yellow-green north wall at ' + origin);
}

function receivedBorder(seen, ids, from = 0) {
  return seen.particles.slice(from).some(particle => ids.includes(particle.id));
}

async function run() {
  mkdirSync(path.dirname(config), { recursive: true });
  writeFileSync(config, 'map-art-world: worlds:art\nborder:\n  origin-x: 192\n  origin-z: -64\nweb:\n  enabled: false\n');
  let server = start('worlds');
  let artist;
  let guest;
  try {
    await server.ready();
    if (!server.output.includes("for level 'worlds:art'")) {
      await con(server, 'world create worlds:art', 'Successfully created the world worlds:art');
    }
    artist = await login('PMagArtist');
    guest = await login('PMagGuest');
    const particleLine = await con(server, 'pmagtest particle-ids all', 'PARTICLE IDS');
    const ids = particleLine.match(/PARTICLE IDS (\d+) (\d+) (\d+)/).slice(1).map(Number);
    let artistTrace = trace(artist, ids);
    const guestTrace = trace(guest, ids);

    assert((await complete(artist, artistTrace, 1, '/pmag b')).includes(Buffer.from('border')));
    suggest(artist, 2, '/pmag a');
    await pause(500);
    assert(!artistTrace.suggestions.get(2)?.includes(Buffer.from('archive')));
    assert((await complete(artist, artistTrace, 3, '/pmag trust PMagG')).includes(Buffer.from('PMagGuest')));
    await con(server, 'op PMagArtist', 'Made PMagArtist a server operator');
    assert((await complete(artist, artistTrace, 4, '/pmag archive r')).includes(Buffer.from('restore')));
    await con(server, 'deop PMagArtist', 'Made PMagArtist no longer a server operator');
    await chat(artist, 'pmag border', '该功能只能在地图画世界使用。');
    assert.equal((await photo(server, artist, 0)).type, 'FILLED_MAP');
    console.log('PASS command completions, and the Bukkit world named art is distinct from worlds:art');

    await world(server, artist, 'worlds:art');
    await world(server, guest, 'worlds:art');
    await near(server, artist, 8.5, 150, 8.5, 'worlds:art');
    await near(server, guest, 8.5, 150, 8.5, 'worlds:art');
    assert.equal((await photo(server, artist, 1, '该地图画未提交审核')).type, 'MAP');
    console.log('PASS right-click empty map by a regular player is blocked in the real Worlds plugin dimension');

    await near(server, artist, 192.25, 150, -63.75, 'worlds:art');
    await near(server, guest, 192.25, 150, -63.75, 'worlds:art');
    await chat(artist, 'pmag border', '地图边界已显示');
    await frame(artistTrace, 0, [192, 150, -64], ids);
    await con(server, 'execute in worlds:art run tp PMagArtist 192.25 150 -63.75 180 0', 'Teleported PMagArtist');
    await frame(artistTrace, artistTrace.particles.length, [192, 150, -64], ids);
    for (const [position, origin] of [
      [[250.25, 174, 27.75], [192, 174, -64]],
      [[319.99, 150, 63.99], [192, 150, -64]],
      [[320.01, 150, 63.99], [320, 150, -64]],
      [[319.99, 150, 64.01], [192, 150, 64]],
      [[191.99, 150, -63.99], [64, 150, -64]],
      [[-65.01, 150, -64.01], [-192, 150, -192]],
      [[3389.25, 150, 1990.25], [3264, 150, 1984]],
      [[3390.25, 150, 2005.25], [3264, 150, 1984]],
      [[3391.99, 150, 2005.25], [3264, 150, 1984]],
      [[3392.01, 150, 2005.25], [3392, 150, 1984]],
    ]) {
      await near(server, artist, ...position, 'worlds:art');
      await frame(artistTrace, artistTrace.particles.length, origin, ids);
    }
    assert(!receivedBorder(guestTrace, ids));
    await chat(artist, 'pmag border', '地图边界已隐藏');
    let after = artistTrace.particles.length;
    await pause(650);
    assert(!receivedBorder(artistTrace, ids, after));

    await chat(artist, 'pmag border', '地图边界已显示');
    await world(server, artist, 'minecraft:overworld');
    await chat(artist, 'pmag border', '该功能只能在地图画世界使用。');
    await world(server, artist, 'worlds:art');
    after = artistTrace.particles.length;
    await pause(650);
    assert(!receivedBorder(artistTrace, ids, after));
    await chat(artist, 'pmag border', '地图边界已显示');
    artist.close();
    await until(() => artist.ended, 'client quit');
    artist = await login('PMagArtist');
    artistTrace = trace(artist, ids);
    await pause(650);
    assert(!receivedBorder(artistTrace, ids));
    await chat(artist, 'pmag border', '地图边界已显示');
    console.log('PASS four 100-block walls, yellow-green north through rotation, chunk-aligned fixed map tiles, height, privacy, and cleanup');
  } finally {
    artist?.close();
    guest?.close();
    await server.stop();
  }
}

run().catch(error => {
  console.error(error.stack);
  process.exitCode = 1;
});
