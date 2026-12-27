'use strict';
const $ = id => document.getElementById(id);
const tabs = [...document.querySelectorAll('[data-page]')];
const set = (id, value) => {
  if ($(id).textContent !== String(value)) $(id).textContent = value;
};
const pressed = (button, value) => button.setAttribute('aria-pressed', String(value));
function button(title, action) {
  const node = document.createElement('button');
  node.type = 'button';
  node.textContent = title;
  node.onclick = action;
  return node;
}
function options(node, items, selection) {
  const entries = JSON.stringify(items);
  if (node.dataset.items !== entries) {
    node.replaceChildren(...items.map((label, index) => new Option(label, index)));
    node.dataset.items = entries;
  }
  if (document.activeElement !== node) node.selectedIndex = selection;
}
function validPort(value) { return /^[0-9]{1,5}$/.test(value) && +value >= 1 && +value <= 65535 }
// Match the phone's localEndpoint check before closing the editor. The phone validates again.
function localAddress(value) {
  const parts = value.split('.');
  if (parts.length !== 4 || !parts.every(p => /^(0|[1-9][0-9]{0,2})$/.test(p) && +p <= 255)) return false;
  const [a,b] = parts.map(Number);
  return a === 10 || a === 127 || (a === 172 && b >= 16 && b <= 31) || (a === 192 && b === 168);
}
function validHeight() { return /^[0-9]{2,3}$/.test($('height').value) && +$('height').value >= 50 && +$('height').value <= 300 }
function addressOf(s) { return s.address ? s.address + ':' + s.port : '未设置' }
function destination(s) { return {address: s.address, port: s.port} }
function warn(message) { set('error', message); if (message) $('error').scrollIntoView({block:'nearest'}) }
let snapshot, page, online = false, paused = false, activeRequest, timer;
let adbDirty = false, validateAdb = false, heightDirty = false, edit, originalTarget;
let editorError = '', refocusAfterPost = false;
let targetDirty = false, chosenDevice, originalPhrase;
let lastPhrases, lastDevices;
let composing = false, liveConsent, liveTimer, pendingLive = false, postedDraft, liveVisit = 0;

// Only state requests are retried. A timed-out public send may already have arrived.
function schedule(delay) {
  clearTimeout(timer);
  if (!paused && !document.hidden) timer = setTimeout(() => request('state'), delay);
}
function waiting(title, message, stop = false) {
  paused = stop;
  online = false;
  leaveLive();
  composing = false;
  postedDraft = null;
  snapshot = edit = null;
  editorError = '';
  refocusAfterPost = false;
  $('editor').value = '';
  set('preview',''); set('livePreview',''); set('liveNote',''); set('translationInfo','');
  for (const id of ['history','phraseButtons','savedPhrases','oscDevices']) $(id).replaceChildren();
  for (const id of ['phraseText','address','port','host','adbPort']) $(id).value = '';
  lastPhrases = lastDevices = originalPhrase = originalTarget = chosenDevice = null;
  set('destination',''); set('settingsTarget',''); set('confirmInfo','');
  set('confirmPreview','');
  adbDirty = validateAdb = heightDirty = false;
  document.querySelectorAll('dialog[open]').forEach(d => d.close());
  $('waiting').hidden = false;
  $('waiting').querySelector('h1').textContent = title;
  $('waiting').querySelector('p').textContent = message;
  $('console').hidden = $('exit').hidden = true;
  $('net').className = '';
  set('net', stop ? '已断开' : '正在连接');
  set('retry', stop ? '重新连接' : '刷新状态');
}
function lockControls(locked) {
  $('controls').disabled = $('target').disabled = $('exit').disabled = $('quickStop').disabled = locked;
}
function api(body, signal, keepalive = false) {
  return fetch('/api', {method:'POST', cache:'no-store', signal, keepalive,
    headers:{'Content-Type':'application/json'}, body:JSON.stringify(body)});
}
async function request(action, extra = {}, background = false) {
  if (paused || document.hidden || (action !== 'state' && !online)) return;
  if (activeRequest) {
    if (action === 'state') return;
    // Freeze a click (especially Post) behind an in-flight edit, not behind the next keystroke.
    if (activeRequest.background && !background && !activeRequest.next) {
      activeRequest.next = {action, extra:{...extra}};
      lockControls(true);
      return;
    }
    if (activeRequest.action !== 'state') return;
    activeRequest.abort();
  }
  clearTimeout(timer);
  const ticket = activeRequest = new AbortController();
  ticket.action = action;
  ticket.background = background;
  const timeout = setTimeout(() => ticket.abort(), 4000);
  if (action !== 'state' && !background) {
    warn('');
    lockControls(true);
  }
  try {
    const heartbeat = action === 'state' && snapshot && webLive(snapshot) ? {liveTicket:liveConsent.ticket} : {};
    const response = await api({action, ...extra, ...heartbeat, full:!snapshot}, ticket.signal);
    if (activeRequest !== ticket) return;
    if (response.status === 409) return waiting('已有其他设备连接', '请在手机上关闭网页控制并重新开启。', true);
    if (response.status === 403) return waiting('地址无效', '请打开手机显示的完整 HTTP 地址。', true);
    if (!response.ok) throw Error('Request failed');
    const result = await response.json();
    if (activeRequest !== ticket) return;
    if (result.closed) return waiting('网页控制已关闭', '其他任务仍在手机上运行。再次连接前，请在手机上开启网页。', true);
    if (result.error) {
      if (background) cancelLiveEdit();
      if (action === 'manualOptions' && extra.liveTicket === liveConsent?.ticket && !snapshot.live) leaveLive();
      if ($('phraseDialog').open) { set('phraseIssue', result.error); $('phraseIssue').classList.add('warn') }
      else warn(result.error);
      return;
    }
    acceptInput(action, extra, result, background);
    if (background && ticket.next && ticket.next.extra.revision === extra.revision && sameInput(result, extra)) {
      ticket.next.extra.revision = result.revision;
    }
    if (['savePhrase','removePhrase'].includes(action)) $('phraseDialog').close();
    // A rejected paste belongs to the old text. A replacement from the phone must be usable.
    if (!edit && snapshot && result.revision !== snapshot.revision) editorError = '';
    if (action === 'post') refocusAfterPost = page === 'text' && !extra.telemetry;
    if (action === 'connect' || result.running) adbDirty = validateAdb = false;
    if (action === 'height' || result.active) heightDirty = false;
    if (!snapshot) initialize(result);
    snapshot = Object.assign(snapshot || {}, result);
    online = true;
    $('console').hidden = $('exit').hidden = false;
    $('waiting').hidden = true;
    $('net').className = 'online';
    set('net', '手机已连接');
    if (!snapshot.live || !snapshot.liveWeb) {
      liveConsent = null;
      cancelLiveEdit();
    } else if (liveConsent && !webLive(snapshot)) leaveLive();
    render(snapshot);
    ticket.ok = true;
    return true;
  } catch (error) {
    if (activeRequest !== ticket) return;
    leaveLive();
    online = false;
    document.querySelectorAll('dialog[open]').forEach(d => d.close());
    $('net').className = '';
    set('net', '正在重连…');
    if (!snapshot) {
      $('waiting').querySelector('h1').textContent = '暂时连不上手机';
      $('waiting').querySelector('p').textContent = '请检查 Wi-Fi 和手机上的网页开关。此页将自动重试。';
    } else {
      $('view').width = 0;
      set('stats', '连接中断，等待刷新');
      if (action !== 'state') warn('操作结果未知，请核对手机状态。不会自动重发。');
    }
  } finally {
    clearTimeout(timeout);
    if (activeRequest === ticket) {
      activeRequest = null;
      lockControls(!online);
      if (refocusAfterPost && online && !snapshot.sending && !snapshot.busyManual) {
        refocusAfterPost = false;
        if (page === 'text' && !snapshot.telemetry && !edit && document.activeElement === document.body) $('editor').focus();
      }
      const sendingOnce = online && (snapshot.sending || snapshot.busyManual) && !snapshot.publishing;
      schedule(!online ? 1300 : !ticket.ok || sendingOnce ? 100 : page === 'tracking' && snapshot.cameraOpen ? 180 : 850);
      const next = ticket.next;
      if (next && ticket.ok && !document.hidden && !(next.action === 'manualOptions' && next.extra.live &&
          liveConsent?.ticket !== next.extra.liveTicket)) {
        request(next.action, next.extra);
      } else if (ticket.ok) flushLiveEdit();
    }
  }
}
$('retry').onclick = () => { paused = false; request('state') };
document.addEventListener('visibilitychange', () => {
  clearTimeout(timer);
  if (document.hidden) {
    if ($('confirm').open) $('confirm').close();
    leaveLive();
  }
  else request('state');
});
window.addEventListener('pagehide', leaveLive);
window.addEventListener('pageshow', () => request('state'));

function confirmAction(title, preview, info, label, perform, danger = false) {
  set('confirmTitle', title);
  set('confirmPreview', preview);
  $('confirmPreview').hidden = !preview;
  set('confirmInfo', info);
  set('accept', label);
  $('accept').className = danger ? 'danger' : 'primary';
  $('accept').onclick = () => { $('confirm').close(); perform() };
  $('confirm').showModal();
}
for (const node of document.querySelectorAll('[data-cancel]')) node.onclick = () => node.closest('dialog').close();
$('confirm').onclose = () => {
  if (!$('confirm').open) {
    set('confirmPreview', '');
    $('accept').onclick = null;
  }
};
$('exit').onclick = () => confirmAction('关闭网页控制？', '', '手机将撤销本次授权。监控、广播和追踪会继续运行。', '关闭网页', () => request('closeWeb'), true);
function selectPage(next) {
  if (page === next) return;
  if (page === 'text') leaveLive();
  const index = name => tabs.findIndex(tab => tab.dataset.page === name);
  const direction = page ? Math.sign(index(next) - index(page)) : 0;
  page = next;
  refocusAfterPost = false;
  nav.dataset.current = page;
  for (const tab of tabs) {
    const selected = tab.dataset.page === page;
    $(tab.dataset.page).hidden = !selected;
    pressed(tab, selected);
  }
  $('skeleton').hidden = page !== 'tracking';
  $('edit').hidden = page === 'text' || page === 'tracking';
  if (snapshot) render(snapshot);
  if (direction && !matchMedia('(prefers-reduced-motion: reduce)').matches) {
    for (const node of document.querySelectorAll('.layout > :not([hidden])')) {
      for (const animation of node.getAnimations()) animation.cancel();
      node.animate([{opacity:.78, transform:'translateX('+direction*32+'px)'}, {opacity:1, transform:'none'}],
        {duration:300, easing:'cubic-bezier(.2,.78,.18,1)'});
    }
  }
  window.scrollTo(0,0);
}
// Preserve native clicks and keyboard activation. Capture only horizontal drags.
const nav = document.querySelector('nav');
let gesture;
nav.onpointerdown = event => {
  if (event.button !== 0 || !event.isPrimary || gesture) return;
  gesture = {id:event.pointerId, x:event.clientX, dragging:false};
};
function tabPosition(x) {
  const first = tabs[0].getBoundingClientRect(), last = tabs.at(-1).getBoundingClientRect();
  const distance = last.left - first.left;
  const offset = Math.max(0, Math.min(distance, x - first.left - first.width / 2));
  return {offset, index:Math.round(offset * (tabs.length - 1) / distance)};
}
nav.onpointermove = event => {
  if (gesture?.id !== event.pointerId) return;
  if (!gesture.dragging) {
    if (Math.abs(event.clientX - gesture.x) < 4) return;
    gesture.dragging = true;
    nav.setPointerCapture(event.pointerId);
    nav.classList.add('dragging');
  }
  nav.style.setProperty('--drag', tabPosition(event.clientX).offset + 'px');
};
function finishGesture(event) {
  if (gesture?.id !== event.pointerId) return;
  const select = gesture.dragging && event.type === 'pointerup';
  gesture = null;
  nav.classList.remove('dragging');
  nav.style.removeProperty('--drag');
  if (select) selectPage(tabs[tabPosition(event.clientX).index].dataset.page);
}
window.addEventListener('pointerup', finishGesture);
window.addEventListener('pointercancel', finishGesture);
nav.onlostpointercapture = finishGesture;
for (const tab of tabs) tab.onclick = () => selectPage(tab.dataset.page);
selectPage('text');
$('edit').onclick = $('goEdit').onclick = () => selectPage('text');
function render(s) {
  const live = {quest:s.running, text:s.publishing || s.live || s.busyManual, tracking:s.cameraOpen};
  tabs.forEach(tab => tab.classList.toggle('live', live[tab.dataset.page]));
  set('destination', addressOf(s));
  $('quickStop').hidden = !(s.publishing || s.busyManual || s.live);
  const stopLabel = s.publishing ? '停止广播' : s.busyManual ? '停止发送' : '停止实时';
  set('quickStop', stopLabel); set('mute', stopLabel);
  renderMonitor(s);
  if ($('addressDialog').open) updateTarget();
  renderChat(s);
  renderSettings(s);
  if (page === 'tracking') renderTracking(s);
}

// Settings use one OSC endpoint. The independent ADB endpoint is never changed here.
function resetTarget(s) {
  originalTarget = {...destination(s), automatic:s.oscAutomatic};
  targetDirty = false;
  chosenDevice = null;
  $('address').value = s.address;
  $('port').value = s.port;
}
function openTarget() {
  resetTarget(snapshot);
  updateTarget();
  $('addressDialog').showModal();
}
function previousTarget() {
  return {previousAddress:originalTarget.address, previousPort:originalTarget.port, previousAutomatic:originalTarget.automatic};
}
function updateTarget() {
  const s = snapshot, locked = s.targetLocked;
  if (!targetDirty && (originalTarget.address !== s.address || originalTarget.port !== s.port ||
      originalTarget.automatic !== s.oscAutomatic)) resetTarget(s);
  const stale = originalTarget.address !== s.address || originalTarget.port !== s.port || originalTarget.automatic !== s.oscAutomatic;
  const portOK = validPort($('port').value);
  const host = $('address').value.trim(), hostOK = !host || localAddress(host);
  const devices = s.oscDevices, list = $('oscDevices');
  const same = (a,b) => a.name === b.name && a.address === b.address && a.port === b.port;
  const lost = chosenDevice && !devices.some(d => same(d,chosenDevice));
  $('addressFields').disabled = $('discoveryFields').disabled = locked || stale;
  $('setTarget').disabled = locked || stale || !!lost || !portOK || !hostOK;
  $('useQuest').disabled = !$('host').value.trim();
  $('address').setAttribute('aria-invalid', String(!hostOK));
  $('port').setAttribute('aria-invalid', String(!portOK));
  $('targetTip').classList.toggle('warn', stale || !!lost || !hostOK || !portOK);
  set('targetTip', stale ? '目标已变化，请关闭后重新打开设置。' : locked ? s.targetLockHint :
    lost ? '此设备已离线或地址已变化，请重新选择。' :
    !portOK ? 'UDP 端口应在 1 到 65535 之间。' : !hostOK ? '请填写有效的局域网 IPv4 地址。' :
    !host ? '只在手机上校准和预览，暂停 OSC 输出。' : host.startsWith('127.') ? 'OSC 只发送到这部手机。' :
    '在 VRChat 中开启 OSC，默认接收端口为 9000。');
  set('automaticTarget', s.oscAutomatic && !targetDirty ? '自动选择已开启' : '使用自动选择');
  set('discoveryTip', !s.lanGranted ? '请先在手机上允许局域网访问。' : s.oscSearchFailed ? '搜索失败，可手动填写地址。' :
    s.oscSearching ? '正在搜索同一局域网内的 VRChat…' : !devices.length ? '未发现设备，请检查网络和 VRChat 的 OSC 开关。' :
    devices.length === 1 ? '已发现 '+devices[0].name+' · '+addressOf(devices[0]) : '点选设备后保存，自动选择优先使用上次的设备。');
  const key = JSON.stringify(devices);
  if (key !== lastDevices) {
    lastDevices = key;
    list.replaceChildren(...(devices.length > 1 ? devices.map(d => button(d.name+' · '+addressOf(d), () => {
      chosenDevice = d; targetDirty = true;
      $('address').value = d.address; $('port').value = d.port;
      updateTarget();
    })) : []));
  }
  [...list.children].forEach((node,i) => pressed(node, chosenDevice ? same(devices[i],chosenDevice) :
    !targetDirty && devices[i].address === s.address && devices[i].port === s.port));
}
$('target').onclick = $('chooseTarget').onclick = $('settingsChooseTarget').onclick = openTarget;
function editTarget() { chosenDevice = null; targetDirty = true; updateTarget() }
$('address').oninput = $('port').oninput = editTarget;
$('useQuest').onclick = () => { $('address').value = $('host').value.trim(); editTarget() };
$('local').onclick = () => { $('address').value = '127.0.0.1'; editTarget() };
$('noOsc').onclick = () => { $('address').value = ''; editTarget() };
$('automaticTarget').onclick = () => {
  $('addressDialog').close();
  request('automaticTarget',previousTarget());
};
$('addressForm').onsubmit = event => {
  event.preventDefault();
  if ($('setTarget').disabled) return;
  $('addressDialog').close();
  if (!targetDirty) return;
  if (chosenDevice) request('discoveredTarget',{...chosenDevice,...previousTarget()});
  else request('target', {address:$('address').value.trim(), port:+$('port').value,...previousTarget()});
};

const gauges = ['CPU','GPU','内存'].map(name => {
  const gauge = $('gauge').content.firstElementChild.cloneNode(true);
  gauge.querySelector('span').textContent = name;
  $('gauges').append(gauge);
  return gauge;
});
function renderMonitor(s) {
  set('device', s.device);
  set('hardware', [s.chips, s.cores && s.cores+' 核', s.android && 'Android '+s.android].filter(Boolean).join('  ·  ') || '连接头显后显示机型和硬件配置');
  set('sampling', s.connected ? '每秒更新' : s.retry ? '重连中…' : s.running ? '采样中…' : '等待连接');
  [s.cpu,s.gpu,s.ram].forEach((value,i) => {
    const gauge = gauges[i], arc = gauge.querySelector('circle:last-child');
    arc.setAttribute('stroke-dasharray', (value || 0) * 2.64 + ' 360');
    arc.setAttribute('visibility', value ? 'visible' : 'hidden');
    gauge.querySelector('strong').textContent = value == null ? '—' : value+'%';
  });
  set('memory', [s.memory && '内存  '+s.memory, s.connected && s.gpu == null && 'GPU 暂不可读'].filter(Boolean).join(' · '));
  if (!adbDirty) {
    if (document.activeElement !== $('host')) $('host').value = s.host;
    if (document.activeElement !== $('adbPort')) $('adbPort').value = s.adbPort;
  }
  $('adbFields').hidden = s.running;
  $('useOscForAdb').hidden = s.running || !s.address;
  set('connect', s.connected ? '断开' : s.running ? '取消' : '连接头显');
  $('connect').className = s.running ? '' : 'primary';
  const badHost = validateAdb && !localAddress($('host').value.trim());
  const badPort = validateAdb && !validPort($('adbPort').value);
  $('host').setAttribute('aria-invalid', String(badHost));
  $('adbPort').setAttribute('aria-invalid', String(badPort));
  const issue = badHost ? '请填写 Quest 的局域网 IPv4 地址。' : badPort ? 'ADB 端口应在 1 到 65535 之间。' :
    !adbDirty && s.connectionError;
  $('adbStatus').classList.toggle('warn', !!issue);
  set('adbStatus', issue || (s.running ? s.host+':'+s.adbPort+' · '+
    (s.retry ? '正在重连（'+s.retry+'/3），重连后需手动开启监控广播。' : s.connected ? '切换应用后继续监控。请在手机上允许后台活动。' :
      '请在头显内允许调试，等待采样。') : '请开启头显的网络 ADB。首次连接需在头显内授权。'));
}
$('useOscForAdb').onclick = () => {
  $('host').value = snapshot.address;
  adbDirty = true;
  renderMonitor(snapshot);
};
$('host').oninput = $('adbPort').oninput = () => { adbDirty = true; renderMonitor(snapshot) };
$('connect').onclick = () => {
  if (snapshot.running) return request('disconnect');
  validateAdb = true;
  renderMonitor(snapshot);
  const invalid = $('adbFields').querySelector('[aria-invalid="true"]');
  if (invalid) { invalid.focus(); return }
  request('connect', {host:$('host').value.trim(), adbPort:+$('adbPort').value});
};

// Local drafts carry the base revision. Polls never overwrite an unsaved edit.
function inputFrom(s) {
  return {revision:s.revision, telemetry:s.telemetry, template:s.template, plain:s.plain, seconds:s.seconds, sound:s.sound};
}
function sameInput(a, b) {
  return a.telemetry === b.telemetry && a.plain === b.plain && a.template === b.template &&
    a.seconds === b.seconds && a.sound === b.sound;
}
function acceptInput(action, sent, result, background) {
  if (background) {
    // A second edit can arrive before the first acknowledgement, even undoing it completely.
    if (edit?.revision === sent.revision && sameInput(result, sent)) {
      edit.revision = result.revision;
      if (!composing && sameInput(edit, result)) { edit = null; cancelLiveEdit() }
    }
  } else if (['edit','post','draft','repeat'].includes(action)) {
    edit = null;
    if (action === 'post' && !sent.telemetry && result.busyManual) postedDraft = {...inputFrom(result), draftRevision:result.draftRevision};
  } else if (['preferences','manualOptions'].includes(action) && edit && edit.revision === sent.revision) {
    edit.revision = result.revision;
    edit.seconds = result.seconds;
    edit.sound = result.sound;
  } else if (action === 'mute' && edit && edit.revision === snapshot.revision && sameInput(result, snapshot)) {
    edit.revision = result.revision;
  }
  // The phone consumes our frozen post on completion. Don't discard the next draft or treat
  // that specific clear as a concurrent phone edit. All other revision changes still conflict.
  if (postedDraft && !result.busyManual) {
    if (edit?.revision === postedDraft.revision && result.draftRevision === postedDraft.draftRevision + 1 &&
        sameInput(result, {...postedDraft, plain:''}) && result.history.at(-1)?.id !== snapshot.history.at(-1)?.id) {
      edit.revision = result.revision;
      if (!composing && sameInput(edit, result)) { edit = null; cancelLiveEdit() }
    }
    postedDraft = null;
  }
}
function manualOptions(s) {
  return {revision:s.revision, ...destination(s), live:s.live, translate:s.translate, split:s.split};
}
// Consent is local to this visible tab and the exact destination / publicly visible languages.
function liveKey(s) {
  return JSON.stringify([s.address, s.port, s.split, s.translate, s.translate && s.translationLanguage, s.translate && s.showOriginal]);
}
function webLive(s) {
  return s.live && s.liveWeb && liveConsent?.key === liveKey(s) && page === 'text' && !document.hidden &&
    !(edit || s).telemetry && (!s.translate || s.translationReady);
}
function cancelLiveEdit() {
  clearTimeout(liveTimer);
  liveTimer = null;
  pendingLive = false;
}
function queueLiveEdit() {
  cancelLiveEdit();
  if (!edit || !webLive(snapshot) || edit.revision !== snapshot.revision) return;
  pendingLive = true;
  if (edit.plain) liveTimer = setTimeout(() => { liveTimer = null; flushLiveEdit() }, 160);
  else flushLiveEdit();
}
function flushLiveEdit() {
  if (!pendingLive || liveTimer || composing || !online || (activeRequest && activeRequest.action !== 'state')) return;
  const s = snapshot;
  if (s.busyManual || s.sending) return; // Final pages have priority over subsequent typing.
  cancelLiveEdit();
  if (!edit || edit.revision !== s.revision || !webLive(s) || s.publishing || s.phoneComposing || editorError) return;
  const body = {...inputFrom(edit), ...destination(s), realtime:true, liveTicket:liveConsent.ticket};
  request('edit', body, true);
}
function leaveLive() {
  liveVisit++;
  cancelLiveEdit();
  if (!liveConsent) return;
  const {ticket, epoch} = liveConsent;
  liveConsent = null;
  // Do not wait for outstanding edits or final sends. A failed keepalive still loses its lease.
  api({action:'stopWebLive', liveTicket:ticket, liveEpoch:epoch}, undefined, true).catch(() => {});
  if (online && !activeRequest) schedule(100);
}
function translationName(s) {
  return (s.translationLabel || s.translationLanguage) + (s.showOriginal ? '（含原文）' : '（仅译文）');
}
async function applyManualOptions(next) {
  const visit = liveVisit;
  // A local switch from a monitoring template must reach the phone before manualOptions.
  // Saving an existing draft never marks it as a live keystroke.
  if (edit && (snapshot.telemetry || (next.live && !snapshot.live))) {
    if (!await request('edit', inputFrom(edit))) return;
    if (visit !== liveVisit || page !== 'text' || document.hidden || (edit || snapshot).telemetry) return;
    next.revision = snapshot.revision;
  }
  if (next.live) {
    const ticket = liveConsent?.ticket || Array.from(crypto.getRandomValues(new Uint8Array(16)),
      value => value.toString(16).padStart(2, '0')).join('');
    liveConsent = {ticket, epoch:snapshot.liveEpoch, key:liveKey({...snapshot, ...next})};
    next = {...next, liveTicket:ticket, liveEpoch:liveConsent.epoch};
  }
  request('manualOptions', next);
}
function toggleManual(option) {
  const s = snapshot, next = {...manualOptions(s), [option]:!s[option]};
  $(option).checked = s[option]; // Checked means acknowledged by the phone, not just requested.
  if (option === 'live' && s.live) {
    if (liveConsent) return leaveLive();
    return request('manualOptions', next);
  }
  if (s.live && !webLive(s)) return;
  if (next.translate && !s.translationReady) return warn('请在手机上安装离线翻译模型并设置语言。');
  if (!next.live) return applyManualOptions(next);
  if (!s.address) return openTarget();
  const key = liveKey(s), wasLive = s.live;
  confirmAction(s.live ? '更改实时显示设置？' : '开启实时显示？', '发送至 '+addressOf(s),
    '之后在此页编辑时，无需点发送就会公开'+(next.translate ? translationName(s) : '整段原文')+
    '。其他玩家可见，无法可靠撤回。离开手动输入页或隐藏网页将停止实时显示。', '确认公开', () => {
      if (page !== 'text' || document.hidden || (edit || snapshot).telemetry || snapshot.revision !== next.revision ||
          liveKey(snapshot) !== key || snapshot.live !== wasLive || (snapshot.live && !webLive(snapshot))) {
        return warn('目标、草稿或设置已变化，请重新确认。');
      }
      cancelLiveEdit();
      applyManualOptions({...next, confirmed:true});
    }, true);
}
for (const id of ['live','translate','split']) $(id).onchange = () => toggleManual(id);

function preview(s) {
  if (!edit) return s.preview;
  if (!edit.telemetry) return edit.plain;
  return edit.template.replace(/\{([a-zA-Z]+)\}/g, (literal, key) =>
    Object.prototype.hasOwnProperty.call(s.values, key) ? s.values[key] : literal);
}
function problem(s, input, text, finalPost = false) {
  if (input.telemetry && !s.connected) return '连接 Quest 后即可发送监控数据。';
  if (!text.trim()) return '请输入要发送的文字。';
  if (text.includes('\0') || /[\ud800-\udfff]/u.test(text)) return '文字中含无效字符，请重新输入。';
  if (finalPost && !input.telemetry) {
    if (s.translate && !s.translationReady) return '请先在手机上设置离线翻译。';
    if (s.translate || s.split) return ''; // The phone validates the final layout, not the source length.
  }
  if (text.length > s.chatLimit) return '超出 '+(text.length-s.chatLimit)+' 个字符，请缩短内容。';
  if (text.split(/\r\n|\r|\n/).length > s.lineLimit) return '聊天框最多显示 '+s.lineLimit+' 行，请减少换行。';
  return '';
}
// Move the same controls between the editor and the preview; keep one set of handlers and locks.
let modeAnimation = [];
function placeDelivery(manual) {
  const destination = $(manual ? 'manualDelivery' : 'panelDelivery');
  if ($('outbox').parentNode !== destination) destination.append($('outbox'));
  $('text').classList.toggle('manual', manual);
  $('sendManual').hidden = $('history').hidden = $('phraseBar').hidden = !manual;
  $('post').hidden = manual;
  $('chat').hidden = page !== 'quest' && (page !== 'text' || manual);
  $('kind').hidden = page !== 'text' || manual;
}
async function copyMessage(value, text, copy) {
  try {
    if (navigator.clipboard) await navigator.clipboard.writeText(value);
    else {
      const range = document.createRange(), selection = window.getSelection();
      range.selectNodeContents(text);
      selection.removeAllRanges(); selection.addRange(range);
      if (!document.execCommand('copy')) throw Error('Copy failed');
      selection.removeAllRanges();
    }
    copy.textContent = '已复制';
  } catch { copy.textContent = '请手动复制' }
  setTimeout(() => { copy.textContent = '复制' }, 1500);
}
function renderHistory(history) {
  const root = $('history');
  const latest = history.at(-1);
  if (root.children.length === history.length && (!latest || root.lastElementChild.dataset.id === String(latest.id))) return;
  const ids = new Set(history.map(m => String(m.id)));
  for (const node of [...root.children]) if (!ids.has(node.dataset.id)) node.remove();
  for (const message of history.slice(root.children.length)) {
    const item = document.createElement('div');
    item.className = 'message'; item.dataset.id = message.id;
    const text = document.createElement('div');
    text.dir = 'auto'; text.textContent = message.text;
    const copy = button('复制', () => copyMessage(message.text,text,copy));
    copy.className = 'quiet';
    item.append(copy, text);
    root.append(item);
  }
  root.scrollTop = root.scrollHeight;
}
function renderSettings(s) {
  set('settingsTarget','当前 OSC 目标 · '+addressOf(s));
  set('version','版本 '+s.version);
  const locked = s.sending || s.publishing || s.busyManual, conflict = !!edit && edit.revision !== s.revision;
  $('delivery').disabled = locked || conflict;
  set('deliveryHint', locked ? '发送结束后可以修改偏好。' : conflict ? '请先在 OSC 文本页解决编辑冲突。' : '修改后自动同步到手机。');
  set('phraseCount','已保存 '+s.phrases.length+' / '+s.phraseLimit+' 条，点击手动输入页的常用语即可公开发送。');
  $('addPhrase').disabled = s.phrases.length >= s.phraseLimit;
  const key = JSON.stringify(s.phrases);
  if (key !== lastPhrases) {
    lastPhrases = key;
    $('savedPhrases').replaceChildren(...s.phrases.map(value => {
      const row = document.createElement('div'), text = document.createElement('span');
      row.className = 'between'; text.textContent = value; text.dir = 'auto';
      row.append(text,button('编辑', () => editPhrase(value)));
      return row;
    }));
    $('phraseButtons').replaceChildren(...s.phrases.map(phrase => {
      const node = button(phrase, () => {
        if (!snapshot.address) return openTarget();
        request('phrase',{phrase,...destination(snapshot),revision:snapshot.revision});
      });
      node.title = phrase;
      return node;
    }));
    set('managePhrases', s.phrases.length ? '管理常用语' : '添加常用语');
    if ($('phraseDialog').open) validatePhrase();
  }
  for (const node of $('phraseButtons').children) node.disabled = locked;
}
function editPhrase(value) {
  originalPhrase = value;
  $('phraseText').value = value || '';
  set('phraseTitle', value ? '编辑常用语' : '添加常用语');
  $('removePhrase').hidden = !value;
  validatePhrase();
  $('phraseDialog').showModal();
  $('phraseText').focus();
}
function validatePhrase() {
  const value = $('phraseText').value.trim();
  const issue = originalPhrase && !snapshot.phrases.includes(originalPhrase) ? '这条常用语已修改或删除。' :
    value !== originalPhrase && snapshot.phrases.includes(value) ? '这条常用语已经保存。' :
    problem(snapshot, {telemetry:false}, value);
  $('savePhrase').disabled = !!issue;
  $('phraseIssue').classList.toggle('warn', !!value && !!issue);
  set('phraseIssue', value && issue || value.length+' / '+snapshot.chatLimit);
}
$('managePhrases').onclick = () => selectPage('settings');
$('addPhrase').onclick = () => editPhrase(null);
$('phraseText').oninput = validatePhrase;
$('phraseForm').onsubmit = event => {
  event.preventDefault();
  if (!$('savePhrase').disabled) request('savePhrase',{original:originalPhrase,phrase:$('phraseText').value.trim()});
};
$('removePhrase').onclick = () => request('removePhrase',{phrase:originalPhrase});
$('phraseDialog').onclose = () => { originalPhrase = null; $('phraseText').value = '' };
function renderManualOptions(s, locked) {
  const owns = webLive(s);
  for (const key of ['live','translate','split']) $(key).checked = s[key];
  $('live').disabled = !s.live && (locked || !!editorError || (s.translate && !s.translationReady));
  $('split').disabled = locked || (s.live && !owns);
  $('translate').disabled = $('split').disabled || (!s.translate && !s.translationReady);
  $('liveNote').classList.toggle('warn', s.live);
  set('liveNote', !s.live ? '' : owns ? '网页输入实时公开至 '+addressOf(s)+' · 其他玩家可见' :
    (s.liveWeb ? '其他网页' : '手机')+'正在实时显示。本页不会自动公开输入，可关闭实时显示。');
  set('translationInfo', s.translationReady ? '目标语言：'+translationName(s)+' · 手机设置' :
    '离线翻译未就绪，请在手机上设置。');
  $('splitNote').hidden = !s.split;
  const text = !edit && !composing && (s.live || s.translate || s.split || s.busyManual) ? s.livePreview : '';
  set('livePreview', text || '');
  $('manualPreview').hidden = !text;
}
function renderChat(s) {
  const input = edit || s, locked = s.publishing || s.sending || s.busyManual || s.phoneComposing;
  const manual = page === 'text' && !input.telemetry;
  const entering = manual && $('history').hidden;
  const mode = input.telemetry ? 'telemetry' : 'manual';
  const previousMode = $('text').dataset.mode;
  $('text').dataset.mode = mode;
  placeDelivery(manual);
  if (page === 'text' && previousMode && mode !== previousMode && !matchMedia('(prefers-reduced-motion: reduce)').matches) {
    modeAnimation.forEach(animation => animation.cancel());
    const offset = manual ? -12 : 12;
    const ids = manual ? ['editorControls', 'history', 'manualOptions', 'phraseBar'] : ['editorControls', 'chat'];
    modeAnimation = ids.map(id => $(id).animate([
      {opacity:.4, transform:'translateX('+offset+'px)'}, {opacity:1, transform:'none'}
    ], {duration:250, easing:'cubic-bezier(.2,.7,.2,1)'}));
  }
  renderHistory(s.history);
  if (entering) $('history').scrollTop = $('history').scrollHeight;
  const conflict = !!edit && edit.revision !== s.revision;
  $('manualOptions').hidden = !manual;
  if (manual) renderManualOptions(s, locked || conflict || composing);
  const text = preview(s), issue = problem(s,input,text,true);
  const formatted = !input.telemetry && (s.split || s.translate);
  const editor = $('editor'), value = input.telemetry ? input.template : input.plain;
  // Do not replace the selection or interrupt an IME composition during sampling.
  // Textarea normalizes CR and CRLF to LF. Preserve the original message for OSC.
  const displayValue = value.replace(/\r\n?/g, '\n');
  if (!composing && editor.value !== displayValue) editor.value = displayValue;
  editor.placeholder = input.telemetry ? '点下方字段插入实时数据' : '输入想说的话…';
  pressed($('manual'), !input.telemetry);
  pressed($('telemetry'), input.telemetry);
  $('macros').hidden = !input.telemetry;
  $('manualCount').hidden = input.telemetry;
  const lines = displayValue.split('\n').length;
  set('lines', lines+' / '+s.lineLimit+' 行');
  set('length', value.length+' / '+s.chatLimit);
  $('lines').classList.toggle('warn', !formatted && lines > s.lineLimit);
  $('length').classList.toggle('warn', !formatted && value.length > s.chatLimit);
  set('editorError', editorError);
  editor.setAttribute('aria-invalid', String(!!editorError || (!input.telemetry && !!value && !!issue)));
  set('editorLabel', input.telemetry ? '编辑监控模板' : 'VRChat 聊天框');
  $('editorControls').disabled = s.publishing || (s.sending && !s.busyManual);
  $('manual').disabled = $('telemetry').disabled = locked || composing;
  $('clear').disabled = locked || composing || (!value && !editorError);
  $('save').disabled = locked || composing || conflict || !edit || !!editorError || pendingLive || !!activeRequest?.background;
  $('conflict').hidden = !conflict;
  $('reload').disabled = $('keep').disabled = composing;
  $('syncInline').hidden = !edit || page !== 'quest';
  set('edited', conflict ? '有编辑冲突' : composing ? '输入法组字中' : !edit ? '与手机同步' :
    pendingLive || activeRequest?.background ? '正在同步到手机…' : '未同步 · 发送时同步');
  set('kind', input.telemetry ? '监控模板' : '手动输入');
  set('previewTitle', input.telemetry ? '实时预览' : '文字预览');
  set('preview', text.trim() ? text : '输入后在这里预览');
  set('counter', text.length+' / '+s.chatLimit);
  $('counter').classList.toggle('warn', !formatted && text.length > s.chatLimit);
  if (document.activeElement !== $('seconds')) $('seconds').value = input.seconds;
  $('sound').checked = input.sound;
  $('sendActions').hidden = !s.address || s.publishing || s.busyManual;
  $('chooseTarget').hidden = !!s.address;
  $('mute').hidden = !s.publishing && !s.busyManual;
  const blocked = locked || composing || !!issue || conflict || !!editorError;
  const singleOnly = !input.telemetry && (s.live || s.translate || !!problem(s,input,text));
  $('draft').disabled = $('repeat').disabled = !s.address || blocked || singleOnly;
  $('post').disabled = !s.address || blocked;
  $('sendManual').disabled = !manual || blocked;
  const help = !s.address ? '填写运行 VRChat 的设备地址即可发送，无需连接 ADB。' :
    manual ? '发送和实时显示对其他玩家可见。' : '草稿在游戏内确认。发送和广播对其他玩家可见。';
  const hint = manual && !value ? '' : issue;
  $('chatStatus').classList.toggle('warn', manual && !!hint);
  set('chatStatus', s.publishing ? s.output || '正在开启广播…' : s.busyManual ? s.output || '正在处理发送…' : s.sending ? '正在发送…' :
    conflict ? '手机上的文字已更改，请在 OSC 文本页确认版本。' : (!edit && s.output) || hint || help);
}
function change(patch, typed = false) {
  if (!online || (snapshot.sending && !snapshot.busyManual) || snapshot.publishing) return;
  edit = Object.assign(edit || inputFrom(snapshot), patch);
  if (!activeRequest?.background && !postedDraft && !composing && edit.revision === snapshot.revision && sameInput(edit, snapshot)) edit = null;
  if (typed) queueLiveEdit();
  renderChat(snapshot);
}
function writeText(value, typed = false) {
  const input = edit || snapshot;
  const changed = value !== (input.telemetry ? input.template : input.plain).replace(/\r\n?/g, '\n');
  if (typed && !changed && !editorError) {
    change({}); // Composition cancellation or duplicate final input event, not a new public edit.
    return;
  }
  cancelLiveEdit();
  editorError = value.length > snapshot.editorLimit ? '编辑框最多容纳 '+snapshot.editorLimit+' 个字符，本次输入未写入。' :
    value.includes('\0') || /[\ud800-\udfff]/u.test(value) ? '文字中含无效字符，本次输入未写入。' : '';
  if (editorError) { renderChat(snapshot); return }
  change(input.telemetry ? {template:value} : {plain:value}, typed && changed && !input.telemetry);
}
function beginComposition() {
  if (composing || !snapshot) return;
  composing = true;
  edit ||= inputFrom(snapshot); // Pin the base revision until the IME commits or cancels.
  renderChat(snapshot);
}
$('editor').addEventListener('compositionstart', beginComposition);
$('editor').addEventListener('compositionend', event => {
  if (!composing) return;
  composing = false;
  writeText(event.target.value, true);
  flushLiveEdit();
});
$('editor').oninput = event => {
  if (event.isComposing) beginComposition();
  if (!composing) writeText(event.target.value, true);
};
$('editor').onkeydown = event => {
  if (event.key !== 'Enter' || !(event.ctrlKey || event.metaKey) || composing || event.isComposing || event.keyCode === 229 ||
      (edit || snapshot).telemetry) return;
  event.preventDefault();
  if (!event.repeat && !$('sendManual').disabled) sendChat('post');
};
$('manual').onclick = () => { editorError = ''; change({telemetry:false}); $('editor').focus() };
$('telemetry').onclick = () => { leaveLive(); editorError = ''; change({telemetry:true}) };
$('standard').onclick = () => writeText(snapshot.standard);
$('shortText').onclick = () => writeText(snapshot.shortText);
$('clear').onclick = () => {
  writeText('');
  if (webLive(snapshot)) queueLiveEdit();
  $('editor').focus();
};
$('seconds').onchange = $('sound').onchange = () => request('preferences', {
  revision:snapshot.revision, seconds:+$('seconds').value, sound:$('sound').checked
});
$('reload').onclick = () => { cancelLiveEdit(); edit = null; editorError = ''; warn(''); renderChat(snapshot) };
$('keep').onclick = () => { cancelLiveEdit(); warn(''); change({revision:snapshot.revision}) };
$('save').onclick = () => request('edit', edit);
function insertToken(key) {
  const editor = $('editor'), token = '{'+key+'}';
  if (editor.value.length - (editor.selectionEnd-editor.selectionStart) + token.length > snapshot.editorLimit) {
    return warn('模板已达长度上限，请缩短后再插入字段。');
  }
  editor.setRangeText(token,editor.selectionStart,editor.selectionEnd,'end');
  editor.focus();
  writeText(editor.value);
}
function sendChat(mode) {
  const s = snapshot;
  if (composing) return;
  if (!s.address) return openTarget();
  const body = {...inputFrom(edit || s), ...destination(s)};
  if (mode === 'post') cancelLiveEdit();
  if (mode !== 'repeat') return request(mode,body);
  confirmAction('开启定时广播？', preview(s),
    '发送至 '+addressOf(s)+'，其他玩家可见。每 '+body.seconds+' 秒发送，锁屏和关闭网页后仍会继续。',
    '开启广播', () => request(mode,body));
}
for (const id of ['draft','post','repeat']) $(id).onclick = () => sendChat(id);
$('sendManual').onclick = () => sendChat('post');
$('quickStop').onclick = $('mute').onclick = () => {
  cancelLiveEdit();
  liveConsent = null;
  request('mute');
};

function size(bytes) { return (bytes/1048576).toFixed(1)+' MiB' }
function initialize(s) {
  $('tokens').replaceChildren(...s.tokens.map(([key,title]) => {
    const node = button(title, () => insertToken(key));
    node.className = 'compact-action';
    return node;
  }));
  $('seconds').replaceChildren(...s.intervals.map(n => new Option('每 '+n+' 秒',n)));
  $('profiles').replaceChildren(...s.profiles.map((title,index) => button(title, () => request('smoothing',{index}))));
  function card(title, note) {
    const node = $('modelItem').content.firstElementChild.cloneNode(true);
    node.querySelector('b').textContent = title;
    node.querySelector('small').textContent = note;
    return node;
  }
  $('models').replaceChildren(...s.models.map((title,i) => card(title,s.modelNotes[i])));
  $('runtimes').replaceChildren(...s.runtimes.map(r => card(r.title,'v'+r.version.replace('-', ' · EP '))));
}
function renderComponent(s, state, index, runtime) {
  const node = $(runtime ? 'runtimes' : 'models').children[index];
  const [primary,remove] = node.querySelectorAll('button');
  const bar = node.querySelector('progress');
  const ready = state.phase === 'READY', selected = !runtime && ready && s.model === index;
  const editable = state.phase === 'MISSING' || state.phase === 'FAILED';
  const percent = Math.min(100, Math.floor(100*state.bytes/state.total));
  const key = runtime ? {runtime:state.id} : {index};
  const remaining = size(state.total-state.bytes);
  bar.hidden = ready || (editable && !state.resumable) || ['REMOVING','UNSUPPORTED'].includes(state.phase);
  if (state.phase === 'CHECKING') bar.removeAttribute('value'); else bar.value = percent;
  const action = ready ? 'model' : state.canPause ? 'pause' : 'download';
  const names = {CHECKING:'校验中…', READY:runtime ? '已安装' : selected ? '已选用' : '使用', PAUSING:'暂停中…',
    REMOVING:'移除中…', UNSUPPORTED:'不可用', VERIFYING:'校验中…', FAILED:'重试',
    MISSING:state.resumable ? '继续' : state.installed ? '补齐' : '下载'};
  primary.textContent = state.canPause ? '暂停' : names[state.phase] || '下载中…';
  primary.className = selected || (runtime && ready) ? 'selected' : editable ? 'primary' : '';
  primary.disabled = !(editable || state.canPause || (ready && !runtime && !selected));
  primary.onclick = () => request(action,key);
  const used = selected && s.cameraOpen;
  const status = [];
  if (!bar.hidden) {
    const speed = state.speed < 1048576 ? Math.round(state.speed/1024)+' KiB/s' : size(state.speed)+'/s';
    status.push([state.phase === 'VERIFYING' ? '校验中' : state.phase === 'MISSING' ? '已暂停' : state.detail,
      percent+'%', '剩余 '+remaining, state.speed && state.phase === 'DOWNLOADING' ? speed : ''].filter(Boolean).join(' · '));
  } else if (editable) status.push('还需下载 '+remaining);
  if (state.disk) status.push('本地 '+size(state.disk)+(used ? ' · 相机使用中' : ''));
  if (state.requiredBy) status.push('依赖方  '+state.requiredBy);
  node.querySelector('.dependencies').textContent = !ready && state.dependencies ? '依赖  '+state.dependencies : '';
  node.querySelector('.transfer').textContent = status.join('\n');
  node.querySelector('p').textContent = state.error;
  remove.hidden = used || !(state.removable || state.canPause);
  remove.textContent = state.canPause ? '取消下载' : state.installed ? '移除' : '清除进度';
  remove.onclick = () => state.canPause ? confirmAction('取消下载 '+state.title+'？', '',
    '清除未完成的进度，保留已安装和其他任务正在下载的组件。', '取消下载', () => request('cancel',key), true) :
    confirmAction('移除 '+state.title+'？', '', '将清除手机上 '+size(state.disk)+' 的本地文件。需要时可重新下载。',
      '移除', () => request('remove',key), true);
}
function renderTracking(s) {
  const available = s.downloads[s.model].phase === 'READY';
  const cameraSupported = s.cameraSupported !== false;
  set('status', s.status || '身体追踪');
  set('stats',s.stats);
  set('direction',s.width ? (s.width > s.heightPx ? '横屏' : '竖屏')+(s.front ? ' · 镜像' : '') : '');
  set('hint', s.cameraOpen ? '等待人体入镜' : !cameraSupported ? '请用能拍到全身的手机运行身体追踪，再打开手机的网页控制。' :
    !available ? '在姿态模型中选择并下载一个模型' :
    !s.foreground ? '请将手机上的 PocketOSC 切到前台' : !s.cameraAllowed ? '首次使用请在手机上打开相机并授权' : '小空间优先竖放手机，尽量拍到髋、膝和脚。');
  $('camera').hidden = s.cameraOpen || !cameraSupported || !s.foreground || !available || !s.cameraAllowed;
  $('closeCamera').hidden = !s.cameraOpen;
  $('actions').hidden = !s.cameraOpen;
  $('meter').hidden = !s.active;
  $('meter').value = s.progress;
  $('start').hidden = s.active;
  set('start',s.address ? '校准并发送 OSC' : '开始本机校准');
  $('stop').hidden = $('restart').hidden = !s.active;
  $('height').disabled = $('points').disabled = s.active;
  if (!heightDirty && document.activeElement !== $('height')) $('height').value = s.height;
  $('heightActions').hidden = s.active || (!heightDirty && !(s.cameraOpen && !validHeight()));
  set('heightTip',validHeight() ? '开始校准时自动保存' : '身高应在 50 到 300 厘米之间。');
  $('saveHeight').disabled = !validHeight();
  $('start').disabled = !s.ready || !validHeight();
  if (document.activeElement !== $('points')) $('points').value = s.points;
  $('lens').disabled = !s.cameraOpen || s.lenses.length < 2;
  options($('lens'),$('lens').disabled ? ['自动选镜'] : s.lenses,s.lens);
  [...$('profiles').children].forEach((node,i) => pressed(node,i === s.smoothing));
  set('trackingNote',(s.approximate ? '焦距使用估计值。' : '')+'旋转手机或切换镜头、模型后需重新校准。手机切到后台后，相机和追踪会停止。');
  s.downloads.forEach((state,i) => renderComponent(s,state,i,false));
  $('shared').hidden = !s.runtimes.length;
  set('runtimeTitle','共享运行库  '+s.runtimes.filter(r => r.phase === 'READY').length+'/'+s.runtimes.length+' · 管理');
  s.runtimes.forEach((state,i) => renderComponent(s,state,i,true));
  set('componentDisk',(s.backgroundLimited ? '系统限制了后台下载，请保持应用在前台。' : '')+
    '本机组件共占用 '+size(s.componentDisk)+'。移除模型会保留共享运行库，可单独清理。');
  const points = document.querySelector('.readout');
  if (points.children.length !== s.points) points.replaceChildren(...s.names.slice(0,s.points).map(name => {
    const node = document.createElement('span'); node.dataset.name = name; return node;
  }));
  [...points.children].forEach((node,i) => {
    const on = Boolean(s.mask & (1<<i));
    node.classList.toggle('ok',on);
    node.textContent = node.dataset.name+(on ? ' ✓' : ' —');
  });
  draw(s);
}
$('height').oninput = () => { heightDirty = true; renderTracking(snapshot) };
$('saveHeight').onclick = () => request('height',{height:+$('height').value});
$('points').onchange = () => { $('points').blur(); request('points',{points:+$('points').value}) };
$('lens').onchange = () => { $('lens').blur(); request('lens',{index:$('lens').selectedIndex}) };
$('start').onclick = () => request('start',{height:+$('height').value,...destination(snapshot)});
$('restart').onclick = () => request('restart',destination(snapshot));
for (const id of ['camera','closeCamera','stop']) $(id).onclick = () => request(id);
function draw(s) {
  const canvas = $('view'), ctx = canvas.getContext('2d'), ratio = Math.min(2,window.devicePixelRatio || 1);
  const w = Math.round(canvas.clientWidth*ratio), h = Math.round(canvas.clientHeight*ratio);
  if (canvas.width !== w || canvas.height !== h) { canvas.width = w; canvas.height = h }
  ctx.clearRect(0,0,w,h);
  $('empty').hidden = s.cameraOpen && s.joints.some(Boolean);
  if (!s.cameraOpen || !s.width || !s.heightPx || !w || !h) return;
  const scale = Math.min((w-16)/s.width,(h-16)/s.heightPx);
  const a = s.width*scale, b = s.heightPx*scale, x = (w-a)/2, y = (h-b)/2;
  ctx.lineWidth = ratio; ctx.strokeStyle = '#36585a'; ctx.strokeRect(x,y,a,b);
  ctx.setLineDash([4*ratio,5*ratio]); ctx.strokeStyle = '#2a4447';
  ctx.beginPath(); ctx.moveTo(w/2,y); ctx.lineTo(w/2,h-y); ctx.moveTo(x,h/2); ctx.lineTo(w-x,h/2); ctx.stroke(); ctx.setLineDash([]);
  const points = s.joints.map(p => p && [x+(s.front ? 1-p[0] : p[0])*a,y+p[1]*b]);
  ctx.lineCap = 'round'; ctx.lineWidth = 3*ratio;
  for (const [i,j,right] of s.bones) {
    if (!points[i] || !points[j]) continue;
    ctx.beginPath(); ctx.strokeStyle = right ? '#ffbd87' : '#67ffda'; ctx.moveTo(...points[i]); ctx.lineTo(...points[j]); ctx.stroke();
  }
  ctx.fillStyle = '#fff';
  for (const point of points) if (point) { ctx.beginPath(); ctx.arc(...point,4*ratio,0,Math.PI*2); ctx.fill() }
}
window.addEventListener('resize', () => { if (online && page === 'tracking') draw(snapshot) });
request('state');
