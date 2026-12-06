'use strict';

const assert = require('node:assert/strict');
const { spawn } = require('node:child_process');
const { once } = require('node:events');
const { setTimeout: delay } = require('node:timers/promises');
const { existsSync, createWriteStream, mkdirSync, readFileSync, writeFileSync, unlinkSync } = require('node:fs');
const { createHmac } = require('node:crypto');
const { createServer } = require('node:http');
const { inflateSync } = require('node:zlib');
const path = require('node:path');
const { DatabaseSync } = require('node:sqlite');

const [directoryArg, java, bot] = process.argv.slice(2);
const directory = path.resolve(directoryArg);
const { TestClient, matchEvent, pause } = require(path.resolve(bot));
const port = Number(process.env.PMAG_MC_PORT ?? 25623);
const ownerName = 'PMagArtist';
const playerName = 'PMagGuest';
const webPort = Number(process.env.PMAG_WEB_PORT ?? 18722);
const base = 'http://127.0.0.1:' + webPort;
const webhookSecret = 'local-smoke-webhook';
const config = path.join(directory, 'plugins', 'PotatoMapArtGuard', 'config.yml');
let token;

async function until(test, label, timeout = 12000) {
  const end = Date.now() + timeout;
  while (Date.now() < end) {
    const result = await test();
    if (result) return result;
    await pause(80);
  }
  throw new Error('Timed out waiting for ' + label);
}

function start(suffix) {
  const native = path.join(directory, 'sqlite-native');
  mkdirSync(native, { recursive: true });
  const process = spawn(java, ['-Xms1G', '-Xmx2G', '-Dstdout.encoding=UTF-8',
    '-Dstderr.encoding=UTF-8', '-Dterminal.jline=false', '-Dorg.sqlite.tmpdir=' + native, '-jar', 'folia-26.3-6.jar', 'nogui'],
    { cwd: directory, windowsHide: true, stdio: ['pipe', 'pipe', 'pipe'] });
  const file = createWriteStream(path.join(directory, 'smoke-' + suffix + '.log'));
  let output = '';
  const record = data => {
    file.write(data);
    output += data;
  };
  process.stdout.setEncoding('utf8').on('data', record);
  process.stderr.setEncoding('utf8').on('data', record);
  process.once('close', () => file.end());
  return {
    ready: () => until(() => output.includes('Done (') || process.exitCode !== null, 'Folia startup', 90000)
      .then(() => {
        assert.equal(process.exitCode, null, output);
        assert.match(output, /PotatoMapArtGuard enabled/);
      }),
    command: value => process.stdin.write(value + '\n'),
    get output() { return output; },
    async stop() {
      if (process.exitCode !== null) return;
      const closed = once(process, 'close');
      this.command('stop');
      const outcome = await Promise.race([closed, delay(30000, null, { ref: false })]);
      if (!outcome) {
        process.kill();
        await closed;
        throw new Error('Folia shutdown timed out');
      }
      assert.equal(outcome[0], 0);
      const errors = output.split('\n').filter(line => /\b(?:ERROR|SEVERE)\b|Can't keep up|Exception:/.test(line));
      assert.deepEqual(errors, []);
    },
  };
}

async function login(name) {
  const client = new TestClient(name, port);
  client.connect();
  await matchEvent(client, 0, 'ready', name, 25000);
  return client;
}

async function chat(client, value, query, command = true) {
  const from = client.events.length;
  if (command) client.command(value);
  else client.chat(value);
  await matchEvent(client, from, 'chat', query);
}

async function con(server, command, expected) {
  const from = server.output.length;
  server.command(command);
  return until(() => server.output.slice(from).replace(/\x1b\[[0-9;]*m/g, '').split('\n').find(line => line.includes(expected)), expected);
}

async function inventory(server, player) {
  const line = await con(server, 'pmagtest inventory ' + player, 'INVENTORY [');
  return JSON.parse(line.split('INVENTORY ')[1]);
}

async function menu(server, player) {
  const line = await con(server, 'pmagtest menu ' + player, 'MENU [');
  return JSON.parse(line.split('MENU ')[1]);
}

async function near(server, client, x, y, z, dimension) {
  const from = client.events.length;
  const command = 'tp ' + client.username + ' ' + [x, y, z].join(' ');
  await con(server, dimension ? 'execute in ' + dimension + ' run ' + command : command, 'Teleported ' + client.username);
  await matchEvent(client, from, 'position', [x, y, z].map(value => value.toFixed(3)).join(','));
}

async function screen(client, act, title) {
  const from = client.events.length;
  act();
  const received = await matchEvent(client, from, 'screen', title);
  await matchEvent(client, received, 'inventory', String(client.events[received - 1].id));
}

function useItem(client, hand = 0) {
  client.send('USE_ITEM', Buffer.from([hand, ++client.blockSequence]), Buffer.alloc(8));
}

function breakBlock(client, x, y, z) {
  const coordinates = Buffer.alloc(8);
  const packed = ((BigInt(x) & 0x3ffffffn) << 38n) | ((BigInt(z) & 0x3ffffffn) << 12n) | (BigInt(y) & 0xfffn);
  coordinates.writeBigUInt64BE(packed);
  const sequence = ++client.blockSequence;
  client.send('PLAYER_ACTION', Buffer.from([0]), coordinates, Buffer.from([1, sequence]));
  return sequence;
}

async function photo(server, client, slot, denied) {
  await con(server, 'pmagtest empty-map ' + client.username + ' ' + slot, 'PLACED EMPTY MAP');
  if (slot !== 40) client.selectHotbar(slot);
  const start = client.events.length;
  useItem(client, slot === 40 ? 1 : 0);
  if (denied) await matchEvent(client, start, 'chat', denied);
  const output = await until(async () => {
    const item = (await inventory(server, client.username)).find(item => item.slot === slot);
    return item?.type === (denied ? 'MAP' : 'FILLED_MAP') ? item : null;
  }, 'map slot ' + slot);
  return output;
}

async function pixels(server, id) {
  const line = await con(server, 'pmagtest pixels ' + id, 'PIXELS ' + id + ' ');
  const match = line.match(/PIXELS \d+ (\d+) (true|false)/);
  assert(match, line);
  return { count: Number(match[1]), locked: match[2] === 'true' };
}

async function operation(path, body) {
  assert.equal((await post(path, body)).status, 202);
  return until(async () => {
    const response = await get(path);
    assert.equal(response.status, 200);
    const result = await response.json();
    assert.notEqual(result.state, 'failed', result.message);
    return result.state === 'done' ? result : null;
  }, path, 105000);
}

function db(readOnly = true) {
  const file = path.join(directory, 'plugins', 'PotatoMapArtGuard', 'database.db');
  assert(existsSync(file));
  return new DatabaseSync(file, { readOnly });
}

function prepareWebhook() {
  const received = [];
  const errors = [];
  const server = createServer(async (request, response) => {
    try {
      const chunks = [];
      for await (const chunk of request) chunks.push(chunk);
      const body = Buffer.concat(chunks);
      assert.equal(request.method, 'POST');
      assert.equal(request.url, '/review');
      assert.equal(request.headers['x-pmag-signature'], createHmac('sha256', webhookSecret).update(body).digest('hex'));
      received.push(JSON.parse(body.toString('utf8')));
      response.writeHead(received.length === 1 ? 503 : 204).end();
    } catch (error) {
      errors.push(error);
      response.writeHead(400).end();
    }
  });
  server.listen(0, '127.0.0.1');
  return { server, received, errors };
}

function get(path, authenticated = true, options = {}) {
  return fetch(base + path, {
    ...options, headers: authenticated ? { ...options.headers, Authorization: 'Bearer ' + token } : options.headers
  });
}

function post(path, body) {
  return get(path, true, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
}

async function preview(id, mode, timeout = 12000) {
  return until(async () => {
    const response = await get('/api/applications/' + id);
    assert.equal(response.status, 200);
    const app = await response.json();
    assert.notEqual(app.preview.state, 'failed', 'Preview rendering failed for #' + id);
    return app.preview.state === 'ready' && app.preview.mode === mode ? app : null;
  }, mode + ' preview', timeout);
}

async function png(path) {
  const response = await get(path);
  assert.equal(response.status, 200);
  assert.equal(response.headers.get('content-type'), 'image/png');
  return Buffer.from(await response.arrayBuffer());
}

function firstPixel(image) {
  assert.equal(image.subarray(1, 4).toString('ascii'), 'PNG');
  assert.equal(image[24], 8);
  assert.equal(image[25], 6);
  const chunks = [];
  for (let offset = 8; offset < image.length;) {
    const size = image.readUInt32BE(offset);
    const tag = image.toString('ascii', offset + 4, offset + 8);
    if (tag === 'IDAT') chunks.push(image.subarray(offset + 8, offset + 8 + size));
    offset += size + 12;
  }
  return inflateSync(Buffer.concat(chunks)).subarray(1, 5).toString('hex');
}

async function run() {
  const webhook = prepareWebhook();
  let server;
  let owner;
  let guest;
  try {
    await once(webhook.server, 'listening');
    mkdirSync(path.dirname(config), { recursive: true });
    assert(!existsSync(config), 'Smoke test needs a fresh plugin data directory');
    writeFileSync(config, 'render:\n  mode: auto\nmap-write-guard:\n  enabled: false\nweb:\n  port: ' + webPort + '\nqq:\n  webhook-url: http://127.0.0.1:'
      + webhook.server.address().port + '/review\n  webhook-secret: ' + webhookSecret + '\n');
    server = start('first');
    await server.ready();
    token = readFileSync(config, 'utf8').match(/^ {2}token: ([A-Za-z0-9_-]+)\s*$/m)?.[1];
    assert(token?.length >= 40, 'Expected a generated review token');
    assert.equal((await get('/api/health', false)).status, 401);
    assert.equal((await get('/api/health')).status, 200);
    assert.equal((await get('/', false)).status, 401);
    assert.equal((await get('/?token=' + token, false)).status, 401);
    assert.equal((await get('/api/applications?status=invalid')).status, 400);
    owner = await login(ownerName);
    guest = await login(playerName);
    await chat(owner, 'pmag help', '地图画保护');
    const beforeTp = owner.events.length;
    await con(server, 'tp ' + ownerName + ' 8.5 -60 8.5', 'Teleported ' + ownerName);
    await matchEvent(owner, beforeTp, 'position', '8.500,-60.000,8.500');
    const origin = owner.position.slice(0, 3).map(Math.floor);
    await con(server, 'pmagtest paint ' + ownerName, 'PAINTED REVIEW FIXTURE');
    await near(server, guest, 8.5, -60, 8.5);
    await con(server, 'give ' + playerName + ' minecraft:stone 3', 'Gave 3');
    guest.selectHotbar(0);
    const block = [origin[0] + 1, origin[1] - 1, origin[2]];

    await chat(owner, 'pmag pos1', '已记录第一个点');
    await chat(owner, 'pmag pos2', '已提交审核');
    const attempted = guest.events.length;
    guest.useBlock(...block, 1, 0.5, 1, 0.5);
    await matchEvent(guest, attempted, 'chat', '这片区域受地图画保护');
    console.log('PASS guest block placement denied immediately after pending submission');
    await chat(owner, 'pmag status', '申请中');
    const initial = db();
    const app = initial.prepare('SELECT id,status FROM applications').get();
    assert.equal(app.status, 'pending');
    assert.equal(initial.prepare('SELECT application_id FROM regions').get().application_id, app.id);
    initial.close();
    console.log('PASS SQLite submission and immediate pending region');
    const endpoint = '/api/applications/' + app.id;
    const livePreview = await preview(app.id, 'live-chunks');
    assert.equal(livePreview.preview.width, 16);
    assert.equal(livePreview.preview.height, 16);
    const liveImage = await png(endpoint + '/image');
    assert.equal(liveImage.readUInt32BE(16), 16);
    assert.equal(liveImage.readUInt32BE(20), 16);
    assert.equal(firstPixel(liveImage), '6d9930ff');
    assert((await png(endpoint + '/thumb')).equals(liveImage));
    assert.equal((await get(endpoint + '/image', false)).status, 401);
    assert.equal((await get(endpoint + '/image%2F..%2Fconfig.yml')).status, 404);
    assert.equal((await get(endpoint + '/approve')).status, 405);
    assert.equal((await post(endpoint + '/reject', { reason: 17 })).status, 400);
    console.log('PASS loopback WebUI auth, image and thumbnail, route validation, live color sample');
    if (process.env.PMAG_PLAYWRIGHT) {
      await require('./pmag-web-browser.cjs').verify(webPort, token, directory);
    }

    await chat(owner, 'pmag trus ' + playerName, '已添加信任');
    const trustedPlacement = [block[0], block[1] + 1, block[2]];
    const seq = guest.useBlock(...block, 1, 0.5, 1, 0.5);
    await matchEvent(guest, attempted, 'blockAck', String(seq));
    await con(server, 'pmagtest block ' + playerName + ' ' + trustedPlacement.join(' '), 'BLOCK STONE');
    await con(server, 'gamemode creative ' + playerName, 'Creative Mode');
    const trustedBreak = guest.events.length;
    const breakSequence = breakBlock(guest, ...trustedPlacement);
    await matchEvent(guest, trustedBreak, 'blockAck', String(breakSequence));
    await con(server, 'pmagtest block ' + playerName + ' ' + trustedPlacement.join(' '), 'BLOCK AIR');
    await con(server, 'pmagtest set ' + ownerName + ' ' + trustedPlacement.join(' ') + ' STONE', 'SET STONE');
    await chat(owner, 'pmag untrust ' + playerName, '已取消信任');
    console.log('PASS trusted guest placement and breaking, then trust removal');
    const breakBefore = guest.events.length;
    breakBlock(guest, ...trustedPlacement);
    await matchEvent(guest, breakBefore, 'chat', '这片区域受地图画保护');
    await con(server, 'gamemode survival ' + playerName, 'Survival Mode');
    const tntFrom = server.output.length;
    await con(server, 'pmagtest tnt ' + ownerName + ' 3.5 -60 9.5', 'PRIMED TEST TNT');
    await until(() => server.output.slice(tntFrom).includes('TEST TNT EXPLODED'), 'TNT explosion');
    await con(server, 'pmagtest block ' + ownerName + ' 2 -61 9', 'BLOCK GRASS_BLOCK');
    console.log('PASS visitor block break and TNT explosion protection');

    await con(server, 'give ' + ownerName + ' minecraft:map', 'Gave 1');
    owner.selectHotbar(0);
    owner.send('USE_ITEM', Buffer.from([0, 1]), Buffer.alloc(8));
    await matchEvent(owner, 0, 'blockAck', '1');
    const [map] = await inventory(server, ownerName);
    assert.equal(map.type, 'FILLED_MAP');
    const id = map.mapId;
    assert(Number.isInteger(id));
    await con(server, 'pmagtest name ' + ownerName, 'NAMED SELECTED MAP');
    await pause(1200);
    await chat(owner, 'pmag protect', '地图画保护已启用');
    const [signed] = await inventory(server, ownerName);
    assert(signed.lore.includes('受版权保护 · 原版'));
    assert(signed.keys.includes('pmag:kind'));
    assert.equal(signed.name, 'PMag Smoke');
    await chat(owner, 'pmag protect', '这张地图已受保护');
    await con(server, 'pmagtest name ' + ownerName + ' PMag Revised', 'NAMED SELECTED MAP');
    await con(server, 'give ' + ownerName + ' minecraft:map', 'Gave 1');
    await chat(owner, 'pmag copy', '请输入您想要复制的份数');
    await chat(owner, '65', '请输入 1 至 64', false);
    await chat(owner, '2', '您准备的空地图不足！请准备足量的空地图！', false);
    assert.equal((await inventory(server, ownerName)).filter(item => item.type === 'MAP').reduce((count, item) => count + item.count, 0), 1);
    await con(server, 'give ' + ownerName + ' minecraft:map 2', 'Gave 2');
    await chat(owner, 'pmag copy', '请输入您想要复制的份数');
    await chat(owner, '2', '已复制 2 张地图', false);
    const contents = await inventory(server, ownerName);
    const copies = contents.filter(item => item.lore.includes('受版权保护 · 副本'));
    assert.equal(copies.reduce((count, item) => count + item.count, 0), 2);
    assert(copies.every(item => item.name === 'PMag Revised' && item.keys.includes('pmag:source_id')));
    assert.equal(contents.filter(item => item.type === 'MAP').reduce((count, item) => count + item.count, 0), 1);
    const maps = db();
    assert.equal(maps.prepare('SELECT source_map_id FROM map_copies').get().source_map_id, id);
    const archive = maps.prepare('SELECT min_x,min_z,pixels FROM map_archive WHERE source=\'protect\'').get();
    assert.equal(archive.pixels.length, 16384);
    assert.equal(archive.pixels[-archive.min_z * 128 - archive.min_x], 5, 'Vanilla grass pixel must match the preview');
    maps.close();
    console.log('PASS original lore and PDC, copy count and name, map fees, pixel archive');

    owner.selectHotbar(copies[0].slot);
    await chat(owner, 'pmag copy', '请手持你有权复制的受保护原版地图');
    const table = [origin[0] + 2, origin[1], origin[2]];
    await con(server, 'pmagtest table ' + ownerName + ' ' + table.join(' '), 'BLOCK CARTOGRAPHY_TABLE');
    const beforeTable = owner.events.length;
    owner.useBlock(...table, 1, 0.5, 1, 0.5);
    const tableScreen = await matchEvent(owner, beforeTable, 'screen', 'cartography');
    await matchEvent(owner, tableScreen, 'inventory', String(owner.events[tableScreen - 1].id));
    for (const slot of [signed.slot, copies[0].slot]) {
      owner.click(30 + slot, 0, 1);
      await pause(150);
      const line = await con(server, 'pmagtest cartography ' + ownerName, 'CARTOGRAPHY CARTOGRAPHY');
      assert.match(line, /CARTOGRAPHY CARTOGRAPHY null null/);
    }
    owner.closeMenu();
    console.log('PASS original and copy rejected by the cartography table');

    assert.equal((await post(endpoint + '/render', {})).status, 202);
    await until(() => (server.output.match(/Preview #1 rendered/g) ?? []).length > 1, 'refresh after fixture changes');
    const finalLiveImage = await png(endpoint + '/image');
    await until(() => webhook.received.length >= 3, 'signed webhook retry');
    assert.deepEqual(webhook.errors, []);
    assert(webhook.received.slice(1).some(event => event.image_url === webhook.received[0].image_url));
    assert.equal(webhook.received[0].application_id, app.id);
    const imageUrl = new URL(webhook.received[0].image_url);
    assert(!imageUrl.searchParams.has('token'), 'Image link must not include admin token');
    assert.equal((await fetch(imageUrl)).status, 200);
    assert.equal((await get('/api/health' + imageUrl.search, false)).status, 401);
    assert.equal((await get(endpoint + '/reject' + imageUrl.search, false, { method: 'POST' })).status, 401);
    console.log('PASS QQ webhook signature and retry, read-only image link');

    owner.close();
    owner = null;
    await until(() => server.output.includes(ownerName + ' lost connection'), 'owner logout');
    const rejected = await post(endpoint + '/reject', { reason: '需要修改' });
    assert.equal(rejected.status, 200);
    assert.equal((await rejected.json()).review_note, '需要修改');
    assert.equal((await post(endpoint + '/approve', { note: '复审确认' })).status, 200);
    assert.equal((await post(endpoint + '/approve', {})).status, 409);
    guest.close();
    guest = null;
    await server.stop();
    const interrupted = db(false);
    interrupted.prepare("UPDATE applications SET preview_state='rendering' WHERE id=?").run(app.id);
    interrupted.close();
    writeFileSync(config, readFileSync(config, 'utf8').replace('mode: auto', 'mode: region-file'));
    server = start('restart');
    await server.ready();
    owner = await login(ownerName);
    await matchEvent(owner, 0, 'chat', '你的地图画审核未通过，请联系OP！');
    await matchEvent(owner, 0, 'chat', '申请的地图画保护已通过');
    await chat(owner, 'pmag status', '已通过');
    const restarted = db();
    assert.equal(restarted.prepare('SELECT count(*) AS count FROM regions').get().count, 1);
    await until(() => restarted.prepare('SELECT count(*) AS count FROM pending_notifications WHERE delivered_at IS NULL')
      .get().count === 0, 'notification acknowledgement');
    restarted.close();
    await preview(app.id, 'region-file');
    assert((await png(endpoint + '/image')).equals(finalLiveImage), 'Saved Anvil render differs from live preview');
    await until(async () => {
      const response = await get('/api/archive?map_id=' + id);
      return (await response.json()).some(archive => archive.source === 'protect' && archive.structure);
    }, 'durable protection archive with block structure', 40000);
    assert.equal((await post(endpoint + '/unlock', {})).status, 200);
    await chat(owner, 'pmag status', '已解除封锁');
    console.log('PASS interrupted render resumed in Anvil mode, same PNG, retained protection, offline notice and Web unlock');

    guest = await login(playerName);
    writeFileSync(config, readFileSync(config, 'utf8').replace('mode: region-file', 'mode: auto').replace('enabled: false', 'enabled: true'));
    await con(server, 'pmag reload', '已重载');
    const otherWorldBefore = owner.events.length;
    await con(server, 'pmagtest world ' + ownerName + ' art_nether', 'WORLD TELEPORT true');
    await matchEvent(owner, otherWorldBefore, 'respawn', 'minecraft:the_nether');
    await chat(owner, 'pmag protect', '地图画功能只能在地图画世界使用');
    await photo(server, owner, 5, null);
    console.log('PASS non-art world rejects protect and keeps vanilla map use');
    const returnFrom = owner.events.length;
    await con(server, 'pmagtest world ' + ownerName + ' art', 'WORLD TELEPORT true');
    await matchEvent(owner, returnFrom, 'respawn', 'minecraft:overworld');
    await near(server, owner, 256.5, -60, 0.5);
    await photo(server, owner, 4, '未提交审核');
    await until(async () => {
      const response = await get('/api/archive');
      return (await response.json()).find(archive => archive.source === 'map_write_attempt' && archive.structure);
    }, 'blocked write archive');
    await con(server, 'pmagtest set ' + ownerName + ' 257 -61 0 DIAMOND_BLOCK', 'SET DIAMOND_BLOCK');
    await near(server, owner, 192.5, -60, -63.5);
    await chat(owner, 'pmag pos1', '已记录第一个点');
    await near(server, owner, 319.5, -60, 63.5);
    await chat(owner, 'pmag pos2', '已提交审核');
    const tileApp = 2;
    const tileEndpoint = '/api/applications/' + tileApp;
    await near(server, owner, 256.5, -60, 0.5);
    await photo(server, owner, 40, '地图画申请中');
    const tilePreview = await preview(tileApp, 'live-chunks');
    assert.equal(tilePreview.preview.width, 128);
    assert.equal((await post(tileEndpoint + '/reject', { reason: 'test' })).status, 200);
    await photo(server, owner, 4, '地图画未通过审核');
    assert.equal((await post(tileEndpoint + '/approve', {})).status, 200);
    const photoMap = await photo(server, owner, 4, null);
    await near(server, guest, 256.5, -60, 0.5);
    await photo(server, guest, 4, '只有作者和信任玩家可以创建地图');
    await chat(owner, 'pmag trust ' + playerName, '已添加信任');
    const guestMap = await photo(server, guest, 40, null);
    await until(() => {
      const data = db();
      const found = data.prepare('SELECT count(*) AS count FROM written_maps WHERE application_id=?').get(tileApp).count;
      assert.equal(data.prepare('SELECT count(*) AS count FROM map_deliveries WHERE application_id=?').get(tileApp).count, 0);
      data.close();
      return found >= 2;
    }, 'written-map registrations');
    console.log('PASS unsubmitted, pending, rejected, approved and guest gate, offhand creation, written-map registration');

    await screen(owner, () => owner.command('pmag gui'), '地图画中心');
    const mainMenu = await menu(server, ownerName);
    assert.deepEqual(mainMenu.map(item => item.name), ['我的地图画', '其它人的地图画', '添加信任', '申请说明', '已信任玩家', '帮助']);
    await screen(owner, () => owner.click(15), '申请说明');
    const helpMenu = await menu(server, ownerName);
    assert.deepEqual(helpMenu.map(item => [item.slot, item.type, item.name]), [
      [11, 'WRITABLE_BOOK', '提交审核'], [12, 'WRITABLE_BOOK', '制作地图'],
      [13, 'WRITABLE_BOOK', '复制地图'], [14, 'WRITABLE_BOOK', '协作与信任'],
      [15, 'WRITABLE_BOOK', '严禁内容'], [22, 'BARRIER', '返回'],
    ]);
    assert.match(helpMenu[0].lore.join(' '), /\/pmag pos1.*\/pmag pos2/);
    assert.match(helpMenu[1].lore.join(' '), /空地图右键.*\/pmag protect/);
    assert.match(helpMenu[2].lore.join(' '), /\/pmag copy.*复制份数/);
    assert.match(helpMenu[3].lore.join(' '), /\/pmag trust/);
    assert.deepEqual(helpMenu[4].lore, [
      '违法违规', '政治敏感', '色情低俗', '血腥暴力恐怖', '邪教迷信', '赌博', '毒品药物', '仇恨歧视',
    ]);
    await screen(owner, () => owner.click(22), '地图画中心');
    await screen(owner, () => owner.click(10), '我的地图画');
    await screen(owner, () => owner.click(0), '编号 #2');
    const renameAt = owner.events.length;
    owner.click(16);
    await matchEvent(owner, renameAt, 'chat', '请输入新的作品名称');
    await chat(owner, '试验作品', '作品名称已更新', false);
    const renamed = await matchEvent(owner, renameAt, 'screen', '试验作品');
    await matchEvent(owner, renamed, 'inventory', String(owner.events[renamed - 1].id));
    const waypoint = owner.events.length;
    owner.click(13);
    await matchEvent(owner, waypoint, 'position', '192.500,-60.000,-63.500');
    await chat(owner, 'pmag name 2 画作二', '作品名称已更新');
    assert.equal((await (await get(tileEndpoint)).json()).display_name, '画作二');
    await screen(guest, () => guest.command('pmag gui'), '地图画中心');
    await screen(guest, () => guest.click(11), '其它人的地图画');
    await screen(guest, () => guest.click(0), ownerName + ' 的地图画');
    guest.closeMenu();
    await screen(owner, () => owner.command('pmag gui'), '地图画中心');
    await screen(owner, () => owner.click(16), '已信任玩家');
    assert((await menu(server, ownerName)).find(item => item.slot === 0).lore.includes('在线'));
    owner.closeMenu();
    guest.close();
    guest = null;
    await until(() => server.output.includes(playerName + ' lost connection'), 'guest disconnect');
    await screen(owner, () => owner.command('pmag gui'), '地图画中心');
    await screen(owner, () => owner.click(16), '已信任玩家');
    const trustedHead = (await menu(server, ownerName)).find(item => item.slot === 0);
    assert.equal(trustedHead.name, playerName);
    assert.equal(trustedHead.type, 'PLAYER_HEAD');
    assert(trustedHead.lore.includes('离线'));
    await screen(owner, () => owner.click(0), '取消信任');
    const untrust = owner.events.length;
    owner.click(11);
    await matchEvent(owner, untrust, 'chat', '已取消信任');
    await matchEvent(owner, untrust, 'screen', '已信任玩家');
    owner.closeMenu();
    console.log('PASS five-menu GUI, five instruction books on one page, rename, coordinates teleport, trusted authors and removal');

    await near(server, owner, 256.5, -60, 0.5);
    owner.selectHotbar(4);
    await chat(owner, 'pmag protect', '地图画保护已启用');
    assert.equal((await pixels(server, photoMap.mapId)).locked, true);
    await con(server, 'give ' + ownerName + ' minecraft:map 2', 'Gave 2');
    await chat(owner, 'pmag copy', '请输入您想要复制的份数');
    await chat(owner, '1', '已复制 1 张', false);
    const related = db();
    const tileCopy = related.prepare('SELECT copy_map_id FROM map_copies WHERE source_map_id=?').get(photoMap.mapId).copy_map_id;
    related.close();
    assert.equal((await post(tileEndpoint + '/destroy', { confirm: 'no' })).status, 400);
    const destroyed = await operation(tileEndpoint + '/destroy', { confirm: 'DESTROY' });
    assert(destroyed.blocks > 0);
    assert.equal(destroyed.maps, 3);
    const affected = [photoMap.mapId, guestMap.mapId, tileCopy];
    for (const affectedId of affected) assert.deepEqual(await pixels(server, affectedId), { count: 0, locked: true });
    assert((await pixels(server, id)).count > 0);
    await con(server, 'pmagtest block ' + ownerName + ' 257 -61 0', 'BLOCK AIR');
    assert.equal((await (await get(tileEndpoint)).json()).status, 'destroyed');
    const afterDestroy = db();
    assert.equal(afterDestroy.prepare('SELECT count(*) AS count FROM regions WHERE application_id=?').get(tileApp).count, 0);
    afterDestroy.close();
    const backups = await (await get('/api/archive?map_id=' + photoMap.mapId)).json();
    assert(backups.some(entry => entry.id === destroyed.archive_id && entry.structure && entry.images === 3));
    const restored = await operation('/api/archive/' + destroyed.archive_id + '/restore', {});
    assert(restored.blocks > 0);
    assert.equal(restored.maps, 3);
    await con(server, 'pmagtest block ' + ownerName + ' 257 -61 0', 'BLOCK DIAMOND_BLOCK');
    assert((await pixels(server, photoMap.mapId)).count > 0);
    await con(server, 'pmag archive restore ' + destroyed.archive_id, '存档已恢复');
    await con(server, 'pmag archive save ' + photoMap.mapId, '已保存存档');
    await con(server, 'pmag archive list ' + photoMap.mapId, '含方块结构');
    console.log('PASS confirmed Web destroy, precise linked blanking, structure and pixel restore, both admin routes');

    writeFileSync(config, readFileSync(config, 'utf8') + '\napply:\n  auto-generate-maps: true\n');
    await con(server, 'pmag reload', '已重载');
    await near(server, owner, 8.5, -60, 8.5);
    await chat(owner, 'pmag pos1', '已记录第一个点');
    await chat(owner, 'pmag pos2', '已提交审核');
    await preview(3, 'live-chunks');
    const generationAt = owner.events.length;
    assert.equal((await post('/api/applications/3/approve', {})).status, 200);
    await matchEvent(owner, generationAt, 'chat', '已发放 1 张审核通过的地图', 30000);
    const generated = db();
    const delivered = generated.prepare('SELECT map_id FROM map_deliveries WHERE application_id=3').get();
    generated.close();
    assert((await pixels(server, delivered.map_id)).count > 0);
    const generatedItem = (await inventory(server, ownerName)).find(item => item.mapId === delivered.map_id);
    assert(generatedItem.keys.includes('pmag:application_id'));
    assert(generatedItem.lore.includes('受版权保护 · 原版'));
    console.log('PASS optional automatic approved map creation and delivery');

    owner.close();
    owner = null;
    await server.stop();
    const mapFile = path.join(directory, 'art', 'data', 'minecraft', 'maps', photoMap.mapId + '.dat');
    assert(existsSync(mapFile));
    unlinkSync(mapFile);
    server = start('recovery');
    await server.ready();
    await until(() => server.output.includes('Recovered saved map #' + photoMap.mapId), 'startup recovery');
    assert((await pixels(server, photoMap.mapId)).count > 0);
    assert(existsSync(path.join(directory, 'art', 'data', 'minecraft', 'maps', id + '.dat')));
    console.log('PASS same-ID startup recovery after deleting the local fixture map data');
  } finally {
    owner?.close();
    guest?.close();
    webhook.server.close();
    await server?.stop();
  }
}

if (require.main === module) {
  run().catch(error => {
    console.error(error.stack);
    process.exitCode = 1;
  });
}

module.exports = { start, login, con, near, chat, until, photo, preview, png, get, config, directory, ownerName, setToken: value => { token = value; } };
