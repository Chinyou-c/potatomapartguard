'use strict';

const assert = require('node:assert/strict');
const { spawn } = require('node:child_process');
const { createHmac } = require('node:crypto');
const { once } = require('node:events');
const { mkdirSync, readFileSync, writeFileSync } = require('node:fs');
const { createServer } = require('node:net');
const path = require('node:path');

async function startFrontend(backendPort, secret, directory) {
  const server = createServer().listen(0, '127.0.0.1');
  await once(server, 'listening');
  const port = server.address().port;
  await new Promise(resolve => server.close(resolve));
  const base = 'http://127.0.0.1:' + port;
  const data = path.join(directory, 'webui-account');
  mkdirSync(data, { recursive: true });
  const credential = path.join(data, 'backend.secret');
  writeFileSync(credential, secret);
  const child = spawn(process.execPath, [path.join(__dirname, '..', 'webui', 'server.cjs')], {
    env: { ...process.env, PMAG_WEB_PORT: String(port), PMAG_WEB_ORIGIN: base,
      PMAG_WEB_DATA: data, PMAG_BACKEND_PORT: String(backendPort), PMAG_BACKEND_SECRET_FILE: credential },
    stdio: ['ignore', 'pipe', 'inherit'], windowsHide: true,
  });
  await Promise.race([
    once(child.stdout, 'data'),
    once(child, 'close').then(([status]) => { throw new Error('WebUI exited during startup (' + status + ')'); }),
  ]);
  return { base, process: child, data };
}

async function stopFrontend(frontend) {
  const exited = once(frontend.process, 'close');
  frontend.process.kill();
  await exited;
}

exports.verify = async function verify(backendPort, token, directory) {
  const { chromium } = require(process.env.PMAG_PLAYWRIGHT);
  const browser = await chromium.launch({
    headless: true,
    executablePath: process.env.PMAG_CHROMIUM
  });
  const username = 'PMagLocalAdmin';
  const password = 'pmag-test-password-only';
  let frontend;
  try {
    frontend = await startFrontend(backendPort, token, directory);
    let base = frontend.base;
    assert.equal((await fetch(base + '/api/health?token=' + token, { headers: { Authorization: 'Bearer ' + token } })).status, 401);
    assert.equal((await fetch(base + '/auth/register', { method: 'POST', headers: { Origin: 'https://example.invalid' } })).status, 403);
    const expires = Math.floor(Date.now() / 1000) + 60;
    const signature = createHmac('sha256', token).update('pmag:image:1:' + expires).digest('hex');
    const image = base + '/api/applications/1/image?expires=' + expires + '&signature=';
    assert.equal((await fetch(image + signature)).status, 200);
    assert.equal((await fetch(image + 'invalid&token=' + token)).status, 401);
    for (const [name, viewport] of [
      ['desktop', { width: 1365, height: 900 }],
      ['mobile', { width: 390, height: 844 }]
    ]) {
      const page = await browser.newPage({ viewport });
      const failures = [];
      page.on('pageerror', error => failures.push(error.message));
      page.on('console', message => {
        if (message.type() === 'error' && !/status of 401/.test(message.text())) failures.push(message.text());
      });
      await page.goto(base);
      const first = name === 'desktop';
      const title = first ? '创建管理员账号' : '登录地图画审核';
      await page.getByRole('dialog', { name: title }).waitFor();
      assert(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth));
      assert(await page.getByLabel('用户名').evaluate(input => document.activeElement === input));
      await page.screenshot({ path: path.join(directory, 'web-auth-' + name + '.png') });
      if (!first) {
        await page.getByLabel('用户名').fill(username);
        await page.getByLabel('密码').fill('wrong-password');
        await page.getByRole('button', { name: '登录', exact: true }).click();
        await page.getByText('用户名或密码错误。').waitFor();
      }
      await page.getByLabel('用户名').fill(username);
      await page.getByLabel('密码').fill(password);
      await page.getByRole('button', { name: first ? '注册并登录' : '登录', exact: true }).click();
      await page.getByRole('heading', { name: '申请 #1', exact: true }).waitFor();
      assert.equal(new URL(page.url()).search, '');
      assert((await page.context().cookies()).some(cookie => cookie.name === 'pmag_session' && cookie.httpOnly && cookie.sameSite === 'Strict'));
      await page.waitForFunction(() => document.querySelector('.artwork-stage img')?.naturalWidth > 0);
      assert(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth));
      await page.screenshot({ path: path.join(directory, 'web-' + name + '.png'), fullPage: true });
      await page.getByLabel('审核备注（可选）').fill('检查键盘焦点');
      await page.evaluate(() => document.querySelector('#refresh').click());
      await page.locator('#queue[aria-busy="false"]').waitFor();
      assert.equal(await page.locator(':focus').getAttribute('id'), 'review-note');
      assert.equal(await page.getByLabel('审核备注（可选）').inputValue(), '检查键盘焦点');
      await page.getByRole('button', { name: '查看原图' }).click();
      await page.waitForFunction(() => document.querySelector('#image-scroll img')?.naturalWidth === 16);
      await page.getByRole('button', { name: '适应窗口' }).click();
      await page.getByRole('button', { name: '实际像素' }).waitFor();
      await page.keyboard.press('Escape');
      await page.locator('#image-dialog').waitFor({ state: 'hidden' });

      const largePng = await page.evaluate(() => {
        const canvas = document.createElement('canvas');
        canvas.width = 2048;
        canvas.height = 1024;
        const context = canvas.getContext('2d');
        context.fillStyle = '#6d9930';
        context.fillRect(0, 0, canvas.width, canvas.height);
        return canvas.toDataURL('image/png').split(',')[1];
      });
      await page.route('**/api/applications/1/image', route => route.fulfill({
        contentType: 'image/png', body: Buffer.from(largePng, 'base64')
      }));
      await page.getByRole('button', { name: '查看原图' }).click();
      await page.waitForFunction(() => {
        const scroller = document.querySelector('#image-scroll');
        return scroller.firstElementChild?.naturalWidth === 2048 && scroller.scrollWidth > scroller.clientWidth;
      });
      await page.getByRole('button', { name: '适应窗口' }).click();
      await page.waitForFunction(() => {
        const scroller = document.querySelector('#image-scroll');
        return scroller.scrollWidth === scroller.clientWidth;
      });
      await page.getByRole('button', { name: '关闭' }).click();
      await page.getByRole('button', { name: '解除封锁' }).click();
      assert.equal(await page.locator('#unlock-dialog').getAttribute('aria-describedby'), 'unlock-message');
      await page.getByRole('button', { name: '取消' }).click();
      await page.locator('#unlock-dialog').waitFor({ state: 'hidden' });
      await page.getByRole('button', { name: '销毁地图画' }).click();
      const confirmation = page.getByRole('button', { name: '确认销毁' });
      assert(await confirmation.isDisabled());
      await page.getByLabel('输入 DESTROY 确认').fill('DESTROY');
      assert(await confirmation.isEnabled());
      await page.getByRole('button', { name: '取消' }).click();
      await page.locator('#destroy-dialog').waitFor({ state: 'hidden' });
      await page.getByRole('button', { name: '存档管理' }).click();
      await page.getByRole('heading', { name: '存档管理' }).waitFor();
      await page.getByText('没有符合条件的存档。').waitFor();
      await page.getByRole('button', { name: '返回审核' }).click();
      await page.getByRole('combobox').selectOption('approved');
      await page.getByText('当前筛选下没有申请。').waitFor();
      await page.getByRole('combobox').selectOption('pending');
      await page.getByRole('heading', { name: '申请 #1', exact: true }).waitFor();
      await page.route('**/api/applications/1/render', route => route.fulfill({
        status: 202, contentType: 'application/json', body: '{"status":"queued"}'
      }));
      await page.getByRole('button', { name: '重新渲染' }).focus();
      await page.keyboard.press('Enter');
      await page.waitForFunction(() => document.activeElement === document.querySelector('.detail-head h2'));
      const oldHeading = await page.locator('.detail-head h2').elementHandle();
      await page.waitForFunction(heading => !heading.isConnected, oldHeading);
      assert(await page.locator('.detail-head h2').evaluate(heading => document.activeElement === heading));
      await page.route(url => url.pathname === '/api/applications' && url.searchParams.get('status') === 'pending',
        async route => {
          const response = await route.fetch();
          const [app] = await response.json();
          const extra = Array.from({ length: 26 }, (_, index) => ({
            ...app, id: index + 2, preview: { state: 'failed' }
          }));
          await route.fulfill({ json: [app, ...extra] });
        });
      await page.evaluate(() => document.querySelector('#refresh').click());
      const more = page.getByRole('button', { name: '显示更多' });
      await more.focus();
      const oldMore = await more.elementHandle();
      await page.evaluate(() => document.querySelector('#refresh').click());
      await page.waitForFunction(button => !button.isConnected, oldMore);
      assert(await more.evaluate(button => document.activeElement === button));
      assert.equal(failures.length, 0, failures.join('\n'));
      await page.getByRole('button', { name: '退出登录' }).click();
      await page.getByRole('dialog', { name: '登录地图画审核' }).waitFor();
      assert(!(await page.context().cookies()).some(cookie => cookie.name === 'pmag_session'));
      await page.close();
      if (first) {
        const account = JSON.parse(readFileSync(path.join(frontend.data, 'account.json'), 'utf8'));
        assert.equal(account.username, username);
        assert(!JSON.stringify(account).includes(password));
        assert.equal((await fetch(base + '/auth/register', { method: 'POST', headers: { Origin: base } })).status, 409);
        await stopFrontend(frontend);
        frontend = await startFrontend(backendPort, token, directory);
        base = frontend.base;
      }
    }
    console.log('PASS persistent registration and login, private API, logout, responsive review UI, and review controls');
  } finally {
    await browser.close();
    if (frontend && frontend.process.exitCode === null && frontend.process.signalCode === null) await stopFrontend(frontend);
  }
};
