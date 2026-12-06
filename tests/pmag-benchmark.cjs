'use strict';

const assert = require('node:assert/strict');
const path = require('node:path');
const { mkdirSync, readFileSync, writeFileSync } = require('node:fs');
const { inflateSync } = require('node:zlib');
const { start, login, con, near, chat, until, preview, png, config, directory, ownerName, setToken } = require('./pmag-smoke.cjs');

function regionCount(rx, rz) {
  const file = path.join(directory, 'art', 'dimensions', 'minecraft', 'overworld', 'region', 'r.' + rx + '.' + rz + '.mca');
  const header = readFileSync(file).subarray(0, 4096);
  let count = 0;
  for (let index = 0; index < 1024; index++) {
    if (header.readUInt32BE(index * 4) !== 0) count++;
  }
  return count;
}

function assertOpaque(image) {
  assert.equal(image[24], 8);
  assert.equal(image[25], 6);
  assert.equal(image[28], 0);
  const parts = [];
  for (let offset = 8; offset < image.length;) {
    const length = image.readUInt32BE(offset);
    if (image.toString('ascii', offset + 4, offset + 8) === 'IDAT') parts.push(image.subarray(offset + 8, offset + 8 + length));
    offset += length + 12;
  }
  const rows = inflateSync(Buffer.concat(parts));
  const stride = 1024 * 4 + 1;
  assert.equal(rows.length, 1024 * stride);
  for (let y = 0; y < 1024; y++) {
    const filter = rows[y * stride];
    assert(filter <= 4);
    // Every reconstructed alpha is 255, so predictors only need a left or prior-row alpha.
    for (let x = 0; x < 1024; x++) {
      const a = x > 0 ? 255 : 0;
      const b = y > 0 ? 255 : 0;
      const c = x > 0 && y > 0 ? 255 : 0;
      const d = a + b - c;
      const p = Math.abs(d - a);
      const q = Math.abs(d - b);
      const r = Math.abs(d - c);
      const paeth = p <= q && p <= r ? a : q <= r ? b : c;
      const delta = [0, a, b, (a + b) >> 1, paeth][filter];
      assert.equal((rows[y * stride + 4 * x + 4] + delta) & 255, 255, 'Missing pixel at ' + x + ',' + y);
    }
  }
}

async function run() {
  mkdirSync(path.dirname(config), { recursive: true });
  const webPort = Number(process.env.PMAG_WEB_PORT ?? 18722);
  writeFileSync(config, 'render:\n  mode: region-file\n  threads: 8\nweb:\n  port: ' + webPort + '\n', { flag: 'wx' });
  let server = start('pregen');
  let bot;
  try {
    await server.ready();
    bot = await login(ownerName);
    await con(server, 'pmagtest pregen ' + ownerName + ' -32 -33 64 65', 'PREGEN START');
    await until(() => server.output.includes('PREGEN COMPLETE 4160'), 'generation of 4160 Folia chunks', 360000);
    bot.close();
    bot = null;
    await server.stop();
    let chunks = 0;
    for (const x of [-1, 0]) for (const z of [-1, 0]) chunks += regionCount(x, z);
    assert.equal(chunks, 4096);
    console.log('Verified ' + chunks + ' generated chunks on disk across four Anvil regions');

    server = start('benchmark');
    await server.ready();
    setToken(readFileSync(config, 'utf8').match(/^ {2}token: ([A-Za-z0-9_-]+)\s*$/m)?.[1]);
    bot = await login(ownerName);
    await near(server, bot, -511.5, -60, -511.5);
    await chat(bot, 'pmag pos1', '已记录第一个点');
    await near(server, bot, 511.5, -60, 511.5);
    const baseline = Number((await con(server, 'pmagtest heap baseline', 'HEAP USED')).match(/HEAP USED (\d+)/)[1]);
    const offset = server.output.length;
    const sample = setInterval(() => server.command('pmagtest heap sample'), 70);
    let result;
    try {
      await chat(bot, 'pmag pos2', '已提交审核');
      result = await preview(1, 'region-file', 65000);
    } finally {
      clearInterval(sample);
    }
    const last = Number((await con(server, 'pmagtest heap last', 'HEAP USED')).match(/HEAP USED (\d+)/)[1]);
    const points = [...server.output.slice(offset).matchAll(/HEAP USED (\d+)/g)].map(match => Number(match[1]));
    assert(points.length > 2, 'Expected heap samples during render');
    const peak = Math.max(baseline, last, ...points);
    const delta = peak - baseline;
    const image = await png('/api/applications/1/image');
    assert.equal(image.readUInt32BE(16), 1024);
    assert.equal(image.readUInt32BE(20), 1024);
    assertOpaque(image);
    assert(result.preview.elapsed_millis <= 60000, 'Benchmark exceeded 60 seconds');
    assert(delta <= 512 * 1024 * 1024, 'Benchmark exceeded the 512 MiB sampled heap budget');
    console.log('PASS 1024x1024 Anvil render with 8 workers in ' + result.preview.elapsed_millis + ' ms');
    console.log(JSON.stringify({ chunks, milliseconds: result.preview.elapsed_millis, heapBaselineBytes: baseline,
      sampledPeakHeapBytes: peak, sampledIncreaseBytes: delta, samples: points.length }));
  } finally {
    bot?.close();
    await server.stop();
  }
}

run().catch(error => {
  console.error(error.stack);
  process.exitCode = 1;
});
