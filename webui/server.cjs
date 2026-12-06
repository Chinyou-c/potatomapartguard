'use strict';

const http = require('node:http');
const { mkdirSync, readFileSync } = require('node:fs');
const { link, unlink, writeFile } = require('node:fs/promises');
const { randomBytes, scrypt, timingSafeEqual } = require('node:crypto');
const { pipeline } = require('node:stream');
const { promisify } = require('node:util');
const { dirname, join } = require('node:path');
const { createGallery } = require('./gallery.cjs');

const bind = process.env.PMAG_WEB_BIND || '127.0.0.1';
const port = Number(process.env.PMAG_WEB_PORT || 8722);
const origin = new URL(process.env.PMAG_WEB_ORIGIN || `http://${bind}:${port}`);
const originsByHost = new Map([[origin.host, origin]]);
if (process.env.PMAG_WEB_ADDITIONAL_ORIGIN) {
  const additionalOrigin = new URL(process.env.PMAG_WEB_ADDITIONAL_ORIGIN);
  if (additionalOrigin.protocol !== origin.protocol || additionalOrigin.href !== additionalOrigin.origin + '/') {
    throw new Error('PMAG_WEB_ADDITIONAL_ORIGIN must be an origin with the same protocol as PMAG_WEB_ORIGIN');
  }
  originsByHost.set(additionalOrigin.host, additionalOrigin);
}
const backend = process.env.PMAG_BACKEND_SOCKET
  ? { socketPath: process.env.PMAG_BACKEND_SOCKET }
  : { hostname: '127.0.0.1', port: Number(process.env.PMAG_BACKEND_PORT || 18722) };
const dockerSetup = process.env.PMAG_DOCKER_SETUP === 'true' && origin.hostname === '127.0.0.1';
const secretPath = process.env.PMAG_BACKEND_SECRET_FILE;
const data = process.env.PMAG_WEB_DATA || '/data';
const web = process.env.PMAG_WEB_ASSETS || join(__dirname, '..', 'src', 'main', 'resources', 'web');
const accountPath = join(data, 'account.json');
const usernamePattern = /^[A-Za-z0-9_.-]{1,32}$/;
const scryptAsync = promisify(scrypt);
const bodyLimit = 8192;
const sessionDuration = 12 * 60 * 60 * 1000;
const cookieName = 'pmag_session';
const cookieAttributes = '; Path=/; HttpOnly; SameSite=Strict' + (origin.protocol === 'https:' ? '; Secure' : '');
const loopback = new Set(['127.0.0.1', '::1', '::ffff:127.0.0.1']);
const sessions = new Map();
const attempts = new Map();
const attemptDuration = 5 * 60 * 1000;
let hashing = 0;
let registering = false;

const headers = {
  'Cache-Control': 'no-store',
  'Referrer-Policy': 'no-referrer',
  'X-Content-Type-Options': 'nosniff',
  'Content-Security-Policy': "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' blob:; connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
};
const assets = new Map([
  ['/', asset('index.html', 'text/html')],
  ['/app.js', asset('app.js', 'text/javascript')],
  ['/style.css', asset('style.css', 'text/css')],
]);

mkdirSync(data, { recursive: true, mode: 0o700 });
let account = readAccount();
backendSecret();

function backendSecret() {
  const secret = readFileSync(secretPath, 'utf8').trim();
  if (!/^[A-Za-z0-9_-]{32,128}$/.test(secret)) throw new Error('Invalid private backend credential');
  return secret;
}

function readAccount() {
  let saved;
  try {
    saved = JSON.parse(readFileSync(accountPath, 'utf8'));
  } catch (error) {
    if (error.code === 'ENOENT') return null;
    throw error;
  }
  if (!usernamePattern.test(saved.username) || !/^[0-9a-f]{32}$/.test(saved.salt) || !/^[0-9a-f]{64}$/.test(saved.hash)) {
    throw new Error('Invalid persisted WebUI account');
  }
  return saved;
}

function asset(name, type) {
  return { bytes: readFileSync(join(web, name)), type: type + '; charset=utf-8' };
}

function json(response, status, value, extra = {}) {
  if (response.headersSent) return response.destroy();
  response.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', ...extra });
  response.end(JSON.stringify(value));
}

function error(response, status, message, headers) {
  return json(response, status, { error: message }, headers);
}

class BadRequest extends Error {
  constructor(status, message) {
    super(message);
    this.status = status;
  }
}

async function readBody(request) {
  if (Number(request.headers['content-length']) > bodyLimit) throw new BadRequest(413, '请求内容过长。');
  const parts = [];
  let size = 0;
  for await (const chunk of request.iterator({ destroyOnReturn: false })) {
    size += chunk.length;
    if (size > bodyLimit) throw new BadRequest(413, '请求内容过长。');
    parts.push(chunk);
  }
  return Buffer.concat(parts, size);
}

async function credentials(request) {
  if (request.headers['content-type']?.split(';')[0].trim().toLowerCase() !== 'application/json') {
    throw new BadRequest(415, '请求格式不受支持。');
  }
  const raw = await readBody(request);
  let payload;
  try { payload = JSON.parse(raw); } catch { throw new BadRequest(400, '请求内容无效。'); }
  if (typeof payload?.username !== 'string' || typeof payload?.password !== 'string') {
    throw new BadRequest(400, '请输入用户名和密码。');
  }
  return { username: payload.username.trim(), password: payload.password };
}

async function passwordHash(password, salt) {
  if (hashing >= 4) throw new BadRequest(429, '请求过多，请稍后再试。');
  hashing++;
  try {
    return await scryptAsync(password, Buffer.from(salt, 'hex'), 32, { N: 65536, r: 8, p: 1, maxmem: 96 * 1024 * 1024 });
  } finally {
    hashing--;
  }
}

async function register(request) {
  if (account || registering) throw new BadRequest(409, '管理员已注册或正在注册，请刷新后重试。');
  if (!dockerSetup && !loopback.has(request.socket.remoteAddress)) {
    throw new BadRequest(403, '首次注册需要通过服务器本机或 SSH 隧道打开。');
  }
  const { username, password } = await credentials(request);
  if (!usernamePattern.test(username)) throw new BadRequest(400, '用户名需为 1–32 位字母、数字、点、下划线或连字符。');
  if ([...password].length < 12 || password.length > 128) throw new BadRequest(400, '密码需要 12–128 个字符。');
  if (account || registering) throw new BadRequest(409, '管理员已注册或正在注册，请刷新后重试。');
  registering = true;
  const temporary = join(data, '.account-' + randomBytes(12).toString('hex'));
  try {
    const salt = randomBytes(16).toString('hex');
    const hash = await passwordHash(password, salt);
    const saved = { username, salt, hash: hash.toString('hex') };
    await writeFile(temporary, JSON.stringify(saved) + '\n', { flag: 'wx', mode: 0o600, flush: true });
    try {
      await link(temporary, accountPath);
      account = saved;
    } catch (failure) {
      if (failure.code !== 'EEXIST') throw failure;
      account = readAccount();
      throw new BadRequest(409, '管理员已注册，请登录。');
    }
    return username;
  } finally {
    registering = false;
    await unlink(temporary).catch(() => {});
  }
}

function attempt(address) {
  const now = Date.now();
  let current = attempts.get(address);
  if (!current || current.expires <= now) {
    if (attempts.size >= 2048) throw new BadRequest(429, '请求过多，请稍后再试。');
    current = { count: 0, expires: now + attemptDuration };
    attempts.set(address, current);
  }
  if (current.count >= 8) throw new BadRequest(429, '登录尝试过多，请稍后再试。');
  current.count++;
}

async function login(request) {
  if (!account) throw new BadRequest(409, '请先注册管理员账号。');
  const { username, password } = await credentials(request);
  const address = request.socket.remoteAddress;
  attempt(address);
  if (password.length > 128) throw new BadRequest(401, '用户名或密码错误。');
  const hash = await passwordHash(password, account.salt);
  if (!timingSafeEqual(hash, Buffer.from(account.hash, 'hex')) || username !== account.username) {
    throw new BadRequest(401, '用户名或密码错误。');
  }
  attempts.delete(address);
  return account.username;
}

function sessionId(request) {
  return (request.headers.cookie || '').match(/(?:^|;\s*)pmag_session=([A-Za-z0-9_-]{43})(?:;|$)/)?.[1];
}

function session(request) {
  const id = sessionId(request);
  const stored = sessions.get(id);
  if (!stored || stored.expires <= Date.now()) {
    if (stored) sessions.delete(id);
    return null;
  }
  return stored;
}

function newSession(request, response, username) {
  sessions.delete(sessionId(request));
  if (sessions.size >= 128) sessions.delete(sessions.keys().next().value);
  const id = randomBytes(32).toString('base64url');
  sessions.set(id, { username, expires: Date.now() + sessionDuration });
  json(response, 200, { authenticated: true }, {
    'Set-Cookie': `${cookieName}=${id}${cookieAttributes}; Max-Age=${sessionDuration / 1000}`,
  });
}

function unavailable(response) {
  error(response, 502, '地图画审核服务暂时无法连接。');
}

const gallery = createGallery({
  backend, backendSecret, json, error, gallerySecretFile: join(dirname(secretPath), 'gallery-reader.secret'),
});

async function proxy(client, response, url, viewer) {
  const payload = await readBody(client);
  const forward = { 'Content-Length': payload.length };
  if (client.headers['content-type']) forward['Content-Type'] = client.headers['content-type'];
  if (viewer) {
    forward.Authorization = 'Bearer ' + backendSecret();
    forward['X-PMag-Reviewer'] = viewer.username;
  }
  if (url.searchParams.has('token')) url.searchParams.delete('token');
  const request = http.request({
    ...backend, timeout: 15000,
    method: client.method, path: url.pathname + url.search, headers: forward,
  }, upstream => {
    if (upstream.statusCode === 401 && viewer) {
      upstream.resume();
      return unavailable(response);
    }
    if (upstream.statusCode === 401) {
      upstream.resume();
      return error(response, 401, '图片链接无效或已过期。');
    }
    for (const key of ['content-type', 'content-length', 'allow']) {
      if (upstream.headers[key]) response.setHeader(key, upstream.headers[key]);
    }
    response.writeHead(upstream.statusCode);
    pipeline(upstream, response, () => {});
  });
  request.once('error', () => unavailable(response));
  request.once('timeout', () => request.destroy());
  response.once('close', () => { if (!response.writableFinished) request.destroy(); });
  request.end(payload);
}

async function route(request, response) {
  const requestOrigin = originsByHost.get(request.headers.host);
  if (!requestOrigin || !request.url.startsWith('/')) throw new BadRequest(400, '访问地址无效。');
  const url = new URL(request.url, requestOrigin);
  if (url.origin !== requestOrigin.origin) throw new BadRequest(400, '访问地址无效。');
  const path = url.pathname;
  const get = request.method === 'GET';
  const post = request.method === 'POST';
  if (!get && !post) return error(response, 405, '请求方法不受支持。', { Allow: 'GET, POST' });
  if (path === '/api/gallery' || path.startsWith('/api/gallery/')) return gallery(request, response, path);
  if (post && request.headers.origin !== requestOrigin.origin) throw new BadRequest(403, '请求来源无效。');
  const viewer = session(request);

  if (path.startsWith('/api/')) {
    const signedImage = get && /^\/api\/applications\/[1-9][0-9]{0,17}\/image$/.test(path) && url.searchParams.has('signature');
    if (!viewer && !signedImage) throw new BadRequest(401, '请登录地图画审核后台。');
    return proxy(request, response, url, viewer);
  }
  if (get && path === '/auth/status') {
    return json(response, 200, { registrationRequired: !account, authenticated: !!viewer });
  }
  if (post && path === '/auth/register') return newSession(request, response, await register(request));
  if (post && path === '/auth/login') return newSession(request, response, await login(request));
  if (post && path === '/auth/logout') {
    sessions.delete(sessionId(request));
    return json(response, 200, { authenticated: false }, { 'Set-Cookie': cookieName + '=' + cookieAttributes + '; Max-Age=0' });
  }
  if (get && path === '/favicon.ico') return response.writeHead(204).end();
  const page = assets.get(path);
  if (!page) throw new BadRequest(404, '未找到该页面。');
  if (!get) return error(response, 405, '请求方法不受支持。', { Allow: 'GET' });
  response.writeHead(200, { 'Content-Type': page.type, 'Content-Length': page.bytes.length });
  response.end(page.bytes);
}

const server = http.createServer({ requestTimeout: 20000, headersTimeout: 10000 }, (request, response) => {
  for (const [header, value] of Object.entries(headers)) response.setHeader(header, value);
  route(request, response).catch(failure => {
    if (failure instanceof BadRequest) {
      return error(response, failure.status, failure.message, failure.status === 413 ? { Connection: 'close' } : {});
    }
    console.error('WebUI request failed:', failure.code || failure.name);
    return error(response, 500, '服务器无法处理该请求。');
  });
});

setInterval(() => {
  const now = Date.now();
  for (const [id, state] of sessions) if (state.expires <= now) sessions.delete(id);
  for (const [ip, state] of attempts) if (state.expires <= now) attempts.delete(ip);
}, 60_000).unref();

server.listen(port, bind, () => console.log('PotatoMapArtGuard WebUI listening on ' + bind + ':' + port));
for (const signal of ['SIGTERM', 'SIGINT']) process.on(signal, () => server.close(() => process.exit(0)));
