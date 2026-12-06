'use strict';

const queue = document.querySelector('#queue');
const detail = document.querySelector('#detail');
const filter = document.querySelector('#filter');
const refresh = document.querySelector('#refresh');
const notice = document.querySelector('#notice');
const imageDialog = document.querySelector('#image-dialog');
const imageScroll = document.querySelector('#image-scroll');
const imageScale = document.querySelector('#image-scale');
const cancelReviewDialog = document.querySelector('#cancel-review-dialog');
const cancelReviewMessage = document.querySelector('#cancel-review-message');
const unlockDialog = document.querySelector('#unlock-dialog');
const destroyDialog = document.querySelector('#destroy-dialog');
const destroyCode = document.querySelector('#destroy-code');
const destroyConfirm = document.querySelector('#destroy-confirm');
const archiveView = document.querySelector('#archives');
const archiveRows = document.querySelector('#archive-rows');
const mapFilter = document.querySelector('#map-filter');
const archiveToggle = document.querySelector('#open-archives');
const reviewPage = document.querySelector('#review-page');
const authDialog = document.querySelector('#auth-dialog');
const authHeading = document.querySelector('#auth-heading');
const authDescription = document.querySelector('#auth-description');
const authForm = document.querySelector('#auth-form');
const authUser = document.querySelector('#auth-user');
const authPassword = document.querySelector('#auth-password');
const authError = document.querySelector('#auth-error');
const authSubmit = document.querySelector('#auth-submit');
const authRetry = document.querySelector('#auth-retry');
const logout = document.querySelector('#logout');
const dates = new Intl.DateTimeFormat('zh-Hans', { dateStyle: 'medium', timeStyle: 'short' });
const states = { pending: '待审核', approved: '已通过', rejected: '已拒绝', unlocked: '已解除封锁', destroyed: '已销毁' };
const modes = { 'live-chunks': '在线区块', 'region-file': '磁盘区块' };
const pageSize = 24;
const drafts = new Map();
let entries = [];
let selected = null;
let visible = pageSize;
let loadController;
let rowController;
let detailController;
let originalController;
let originalUrl;
let cancelReviewTarget = null;
let confirmId = null;
let destroyId = null;
let actionPending = false;
let poll;
let authMode;

function node(tag, className, text) {
  const element = document.createElement(tag);
  if (className) element.className = className;
  if (text !== undefined) element.textContent = text;
  return element;
}

function button(label, className, execute, focusKey) {
  const control = node('button', className, label);
  control.type = 'button';
  control.addEventListener('click', execute);
  if (focusKey) control.dataset.control = focusKey;
  return control;
}

async function api(path, options = {}) {
  const result = await fetch('/api' + path, options);
  if (result.status === 401) location.reload();
  if (!result.ok) {
    const body = await result.json().catch(() => ({}));
    throw new Error(body.error || '请求失败，请刷新后重试。');
  }
  return result;
}

async function authRequest(path, credentials) {
  const result = await fetch('/auth/' + path, path === 'status' ? {} : {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(credentials ?? {})
  });
  const state = await result.json();
  if (!result.ok) throw Object.assign(new Error(state.error), { status: result.status });
  return state;
}

function openReview() {
  authForm.reset();
  if (authDialog.open) authDialog.close();
  reviewPage.hidden = false;
  load();
}

async function checkAuth() {
  if (!authDialog.open) authDialog.showModal();
  authRetry.hidden = true;
  authError.hidden = true;
  try {
    const state = await authRequest('status');
    if (state.authenticated) return openReview();
    const registration = state.registrationRequired;
    authMode = registration ? 'register' : 'login';
    authHeading.textContent = registration ? '创建管理员账号' : '登录地图画审核';
    authDescription.textContent = registration
      ? '首次使用，请设置用户名与密码。密码至少 12 个字符。'
      : '请使用管理员账号登录。';
    authPassword.autocomplete = registration ? 'new-password' : 'current-password';
    authPassword.minLength = registration ? 12 : 1;
    authSubmit.textContent = registration ? '注册并登录' : '登录';
    authForm.hidden = false;
    authUser.focus();
  } catch (error) {
    authForm.hidden = true;
    authDescription.textContent = '无法连接审核后台，请重试。';
    authRetry.hidden = false;
    authRetry.focus();
  }
}

authDialog.addEventListener('cancel', event => event.preventDefault());
authRetry.addEventListener('click', checkAuth);
authForm.addEventListener('submit', async event => {
  event.preventDefault();
  authError.hidden = true;
  authSubmit.disabled = true;
  try {
    await authRequest(authMode, { username: authUser.value, password: authPassword.value });
    openReview();
  } catch (error) {
    authPassword.value = '';
    if (error.status === 409) await checkAuth();
    authError.textContent = error.status ? error.message : '无法连接审核后台，请重试。';
    authError.hidden = false;
    authPassword.focus();
  } finally {
    authSubmit.disabled = false;
  }
});

logout.addEventListener('click', async () => {
  logout.disabled = true;
  try {
    await authRequest('logout');
    location.reload();
  } catch (error) {
    notify('退出失败，请重试。', true);
    logout.disabled = false;
  }
});

function notify(text, error = false) {
  notice.textContent = text;
  notice.classList.toggle('error', error);
  notice.hidden = !text;
}

function label(app) {
  return app.display_name ? app.display_name + ' · #' + app.id : '申请 #' + app.id;
}

function ready(app) {
  return app.preview.state === 'ready';
}

function renderQueue(focusId) {
  rowController?.abort();
  rowController = new AbortController();
  queue.replaceChildren();
  if (entries.length === 0) {
    queue.append(node('p', 'placeholder', '当前筛选下没有申请。'));
    return;
  }
  for (const app of entries.slice(0, visible)) {
    const row = button('', 'row', () => select(app, true));
    row.dataset.id = String(app.id);
    row.setAttribute('aria-pressed', String(app.id === selected?.id));
    const artwork = node('span', 'row-art');
    artwork.setAttribute('aria-hidden', 'true');
    const content = node('span', 'row-content');
    content.append(node('span', 'row-title', label(app) + ' · ' + app.applicant_name),
      node('span', 'row-meta', states[app.status] + ' · ' + dates.format(app.applied_at)));
    row.append(artwork, content);
    queue.append(row);
    if (ready(app)) loadImage(artwork, app, '', rowController.signal);
    if (focusId === app.id) row.focus();
  }
  if (visible < entries.length) {
    queue.append(button('显示更多', 'more', () => {
      const next = entries[visible].id;
      visible += pageSize;
      renderQueue(next);
    }));
  }
}

function select(app, clicked) {
  if (actionPending) return;
  selected = app;
  for (const row of queue.querySelectorAll('.row')) row.setAttribute('aria-pressed', String(Number(row.dataset.id) === app.id));
  renderDetail(app);
  if (clicked && matchMedia('(max-width: 46rem)').matches) detail.scrollIntoView({ block: 'start' });
}

async function loadImage(target, app, alt, signal, displayError = false) {
  try {
    const image = await api('/applications/' + app.id + '/thumb', { signal });
    const blob = await image.blob();
    if (signal.aborted) return;
    const imageUrl = URL.createObjectURL(blob);
    const picture = node('img');
    picture.alt = alt;
    picture.addEventListener('load', () => URL.revokeObjectURL(imageUrl), { once: true });
    picture.addEventListener('error', () => URL.revokeObjectURL(imageUrl), { once: true });
    picture.src = imageUrl;
    target.replaceChildren(picture);
  } catch (error) {
    if (!signal.aborted && displayError) target.replaceChildren(node('p', '', '预览读取失败，请刷新后重试。'));
  }
}

function info(label, value) {
  const field = node('div');
  field.append(node('dt', '', label), node('dd', '', value));
  return field;
}

function renderDetail(app) {
  clearTimeout(poll);
  detailController?.abort();
  detailController = new AbortController();
  detail.replaceChildren();
  if (!app) {
    detail.append(node('p', 'placeholder', '选择一条申请查看详情。'));
    return;
  }
  const header = node('div', 'detail-head');
  const title = node('div', 'detail-title');
  const heading = node('h2', '', label(app));
  heading.tabIndex = -1;
  heading.dataset.control = 'heading';
  title.append(heading, node('span', 'state ' + app.status, states[app.status]));
  const metadata = node('dl', 'metadata');
  const bounds = app.bounds;
  metadata.append(
    info('申请人', app.applicant_name),
    info('提交时间', dates.format(app.applied_at)),
    info('区块范围', app.world + ' (' + bounds.min_x + ', ' + bounds.min_z + ') 至 (' + bounds.max_x + ', ' + bounds.max_z + ')')
  );
  header.append(title, metadata);

  const figure = node('figure', 'artwork');
  const stage = node('div', 'artwork-stage');
  const pending = app.preview.state === 'queued' || app.preview.state === 'rendering';
  stage.append(node('p', '', ready(app) ? '正在加载预览…' : pending ? '正在生成地图画预览…' : '预览生成失败。'));
  const caption = node('figcaption', 'artwork-caption');
  const size = ready(app) ? app.preview.width + ' × ' + app.preview.height + ' px · ' + (modes[app.preview.mode] ?? '') : '';
  const artworkActions = node('div', 'button-row');
  if (ready(app)) {
    artworkActions.append(button('查看原图', '', () => showOriginal(app), 'image'));
    loadImage(stage, app, '申请 #' + app.id + ' 的地图画预览', detailController.signal, true);
  }
  const rerender = button('重新渲染', '', () => change(app, 'render'), 'render');
  rerender.disabled = pending;
  artworkActions.append(rerender);
  caption.append(node('span', '', size), artworkActions);
  figure.append(stage, caption);
  detail.append(header, figure, reviewControls(app));
  if (pending) poll = setTimeout(() => load(), 2500);
}

function reviewControls(app) {
  const controls = node('section', 'review-box');
  if (app.reviewed_at) {
    controls.append(node('p', '', '最近操作 · ' + dates.format(app.reviewed_at) + ' · ' + app.reviewer));
    if (app.review_note) controls.append(node('p', '', app.review_note));
  }
  const canApprove = app.status === 'pending' || app.status === 'rejected';
  const canUnlock = canApprove || app.status === 'approved';
  if (!canUnlock) return controls;
  const actions = node('div', 'button-row review-actions');
  if (canApprove) {
    const label = node('label', '', '审核备注（可选）');
    label.htmlFor = 'review-note';
    const note = node('textarea');
    note.id = 'review-note';
    note.dataset.control = 'note';
    note.rows = 2;
    note.maxLength = 1000;
    note.value = drafts.get(app.id) ?? '';
    note.addEventListener('input', () => drafts.set(app.id, note.value));
    note.disabled = !ready(app);
    const decision = node('div', 'button-row');
    const approve = button('通过审核', 'primary', () => change(app, 'approve', { note: note.value }), 'approve');
    approve.disabled = !ready(app);
    decision.append(approve);
    if (app.status === 'pending') {
      const reject = button('拒绝申请', 'danger', () => change(app, 'reject', { reason: note.value }), 'reject');
      reject.disabled = !ready(app);
      const cancelReview = button('撤销审核', '', () => {
        if (actionPending || cancelReviewDialog.open) return;
        cancelReviewTarget = app;
        cancelReviewDialog.returnValue = '';
        cancelReviewMessage.textContent = '申请 #' + app.id + ' 将从审核列表移除。区域会解除封锁，地图画会保留，玩家可重新提交。';
        cancelReviewDialog.showModal();
      }, 'cancel-review');
      decision.append(reject, cancelReview);
    }
    actions.append(decision);
    controls.append(label, note);
  }
  actions.append(button('解除封锁', '', () => {
    confirmId = app.id;
    unlockDialog.returnValue = '';
    document.querySelector('#unlock-message').textContent =
      '申请 #' + app.id + ' 的区域将停止保护，玩家可以重新提交。';
    unlockDialog.showModal();
  }, 'unlock'));
  const warning = node('div', 'danger-area');
  warning.append(button('销毁地图画', 'danger', () => {
    destroyId = app.id;
    destroyDialog.returnValue = '';
    destroyCode.value = '';
    destroyConfirm.disabled = true;
    document.querySelector('#destroy-message').textContent = '申请 #' + app.id
      + ' 的方块会被清空，关联地图与副本会变成空白。系统会先存档。';
    destroyDialog.showModal();
  }, 'destroy'));
  actions.append(warning);
  controls.append(actions);
  return controls;
}

async function showOriginal(app) {
  originalController?.abort();
  originalController = new AbortController();
  const { signal } = originalController;
  document.querySelector('#image-heading').textContent = '申请 #' + app.id + ' · 地图画原图';
  imageScroll.replaceChildren(node('p', 'placeholder', '正在加载原图…'));
  imageScroll.classList.remove('fit');
  imageScale.disabled = true;
  imageScale.textContent = '适应窗口';
  imageDialog.showModal();
  try {
    const response = await api('/applications/' + app.id + '/image', { signal });
    const blob = await response.blob();
    if (signal.aborted) return;
    originalUrl = URL.createObjectURL(blob);
    const image = node('img');
    image.alt = '申请 #' + app.id + ' 的地图画原图';
    image.src = originalUrl;
    imageScroll.replaceChildren(image);
    imageScale.disabled = false;
  } catch (error) {
    if (!signal.aborted) imageScroll.replaceChildren(node('p', 'placeholder', '原图读取失败，请稍后重试。'));
  }
}

async function change(app, action, payload = {}) {
  if (actionPending) return;
  actionPending = true;
  const originalFocus = document.activeElement;
  const enabledControls = [...detail.querySelectorAll('button:enabled,textarea:enabled')];
  for (const control of enabledControls) control.disabled = true;
  try {
    await api('/applications/' + app.id + '/' + action, {
      method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(payload)
    });
    const text = { approve: '已通过审核', reject: '已拒绝', cancel: '已撤销审核', unlock: '已解除封锁', render: '已加入渲染队列' };
    notify('申请 #' + app.id + ' ' + text[action] + '。');
    if (action !== 'render') drafts.delete(app.id);
    await load(false, action === 'render' ? app.id : undefined);
    if (document.activeElement === document.body) {
      (detail.querySelector('h2') ?? filter).focus();
    }
    if (action === 'render') {
      clearTimeout(poll);
      poll = setTimeout(() => load(), 1200);
    }
  } catch (error) {
    notify(error.message, true);
  } finally {
    actionPending = false;
    for (const control of enabledControls) control.disabled = false;
    if (document.activeElement === document.body && originalFocus?.isConnected) originalFocus.focus();
  }
}

async function runOperation(path) {
  await api(path, { method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(path.endsWith('/destroy') ? { confirm: 'DESTROY' } : {}) });
  notify('后台任务正在执行…');
  for (;;) {
    const response = await api(path);
    const result = await response.json();
    if (result.state === 'failed') throw new Error(result.message);
    if (result.state === 'done') {
      notify(result.message + ' 方块 ' + result.blocks + '，地图 ' + result.maps + '，耗时 ' + result.elapsed_millis + ' 毫秒。');
      return;
    }
    await new Promise(resolve => setTimeout(resolve, 1200));
  }
}

async function loadArchives() {
  if (!mapFilter.reportValidity()) return;
  archiveRows.replaceChildren(node('p', 'placeholder', '正在读取存档…'));
  try {
    const match = mapFilter.value ? '?map_id=' + encodeURIComponent(mapFilter.value) : '';
    const response = await api('/archive' + match);
    const archives = await response.json();
    archiveRows.replaceChildren();
    if (archives.length === 0) archiveRows.append(node('p', 'placeholder', '没有符合条件的存档。'));
    for (const archive of archives) {
      const row = node('div', 'archive-row');
      const content = node('div', 'archive-description');
      const sources = { protect: '署名', copy: '复制', approve: '审核后生成', map_write_attempt: '拍图拦截',
        map_write_success: '拍图', before_destroy: '销毁前', manual: '手动存档' };
      const name = archive.map_id === undefined ? '区域' : '地图 #' + archive.map_id;
      const format = archive.structure ? '含方块结构' : '无方块结构';
      content.append(node('strong', '', '存档 #' + archive.id + ' · ' + name),
        node('p', '', [sources[archive.source] ?? archive.source, archive.area.world, dates.format(archive.created_at), format].join(' · ')));
      const restore = button('恢复存档', '', async () => {
        if (actionPending || !window.confirm('恢复存档 #' + archive.id + ' 会将存档内的方块和像素写回服务器。继续吗？')) return;
        actionPending = true;
        restore.disabled = true;
        try { await runOperation('/archive/' + archive.id + '/restore'); }
        catch (error) { notify(error.message, true); }
        finally { actionPending = false; restore.disabled = false; restore.focus(); }
      });
      restore.disabled = !archive.structure && archive.images === 0 && archive.map_id === undefined;
      row.append(content, restore);
      archiveRows.append(row);
    }
  } catch (error) {
    archiveRows.replaceChildren(node('p', 'placeholder', error.message));
  }
}

async function load(reset = false, prefer = selected?.id) {
  if (reset) visible = pageSize;
  clearTimeout(poll);
  loadController?.abort();
  loadController = new AbortController();
  const { signal } = loadController;
  refresh.setAttribute('aria-busy', 'true');
  queue.setAttribute('aria-busy', 'true');
  try {
    const status = filter.value ? '?status=' + encodeURIComponent(filter.value) : '';
    const response = await api('/applications' + status, { signal });
    const data = await response.json();
    if (signal.aborted) return;
    const focused = document.activeElement;
    const row = focused?.closest('.row');
    const focusedMore = focused?.classList.contains('more');
    const focusedControl = detail.contains(focused) ? focused.dataset.control : undefined;
    const caret = focusedControl === 'note' ? [focused.selectionStart, focused.selectionEnd] : null;
    entries = data;
    selected = entries.find(app => app.id === prefer) ?? entries[0] ?? null;
    const rowId = Number(row?.dataset.id);
    const rowSurvives = entries.slice(0, visible).some(app => app.id === rowId);
    renderQueue(row ? rowSurvives ? rowId : selected?.id : undefined);
    renderDetail(selected);
    if (row && !selected) filter.focus();
    if (focusedMore) {
      (queue.querySelector('.more') ?? queue.querySelector('.row[aria-pressed="true"]') ?? filter).focus();
    }
    if (focusedControl) {
      const restored = detail.querySelector('[data-control="' + focusedControl + '"]:enabled');
      (restored ?? detail.querySelector('h2') ?? filter).focus();
      if (restored && caret) restored.setSelectionRange(...caret);
    }
  } catch (error) {
    if (!signal.aborted) {
      notify(error.message, true);
      if (!entries.length) queue.replaceChildren(node('p', 'placeholder', '无法读取审核队列。'));
    }
  } finally {
    if (!signal.aborted) {
      refresh.setAttribute('aria-busy', 'false');
      queue.setAttribute('aria-busy', 'false');
    }
  }
}

document.querySelector('#image-close').addEventListener('click', () => imageDialog.close());
imageScale.addEventListener('click', () => {
  imageScale.textContent = imageScroll.classList.toggle('fit') ? '实际像素' : '适应窗口';
});
imageDialog.addEventListener('close', () => {
  originalController?.abort();
  if (originalUrl) URL.revokeObjectURL(originalUrl);
  originalUrl = undefined;
});
cancelReviewDialog.addEventListener('close', () => {
  const app = cancelReviewTarget;
  const result = cancelReviewDialog.returnValue;
  cancelReviewTarget = null;
  cancelReviewDialog.returnValue = '';
  if (app && result === 'revoke') change(app, 'cancel');
});
unlockDialog.addEventListener('close', () => {
  const app = entries.find(entry => entry.id === confirmId);
  if (app && unlockDialog.returnValue === 'unlock') change(app, 'unlock');
  confirmId = null;
});
destroyCode.addEventListener('input', () => { destroyConfirm.disabled = destroyCode.value !== 'DESTROY'; });
destroyDialog.addEventListener('close', async () => {
  const id = destroyId;
  destroyId = null;
  if (!id || destroyDialog.returnValue !== 'destroy' || destroyCode.value !== 'DESTROY' || actionPending) return;
  actionPending = true;
  const controls = [...detail.querySelectorAll('button:enabled,textarea:enabled')];
  for (const control of controls) control.disabled = true;
  try {
    await runOperation('/applications/' + id + '/destroy');
    await load();
  } catch (error) {
    notify(error.message, true);
  } finally {
    actionPending = false;
    for (const control of controls) control.disabled = false;
    (detail.querySelector('h2') ?? filter).focus();
  }
});
archiveToggle.addEventListener('click', () => {
  const show = archiveView.hidden;
  archiveView.hidden = !show;
  document.querySelector('#reviews').hidden = show;
  document.querySelector('#page-heading').textContent = show ? '存档管理' : '地图画审核';
  archiveToggle.setAttribute('aria-pressed', String(show));
  archiveToggle.textContent = show ? '返回审核' : '存档管理';
  if (show) loadArchives();
});
document.querySelector('#filter-archives').addEventListener('click', () => loadArchives());
refresh.addEventListener('click', () => {
  notify('');
  if (archiveView.hidden) load();
  else loadArchives();
});
filter.addEventListener('change', () => {
  notify('');
  load(true);
});
if (location.search) history.replaceState(null, '', location.pathname);
checkAuth();
