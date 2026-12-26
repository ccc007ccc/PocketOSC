'use strict';
const $ = id => document.getElementById(id);
const tabs = [...document.querySelectorAll('[data-page]')];
const set = (id, value) => {
  if ($(id).textContent !== String(value)) $(id).textContent = value;
};
const pressed = (button, value) => button.setAttribute('aria-pressed', String(value));
function button(title, action) {
  const node = document.createElement('button');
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
function addressOf(s) { return s.address ? s.address + ':' + s.port : '仅本机' }
function destination(s) { return {address: s.address, port: s.port} }
function warn(message) { set('error', message); if (message) $('error').scrollIntoView({block:'nearest'}) }
let snapshot, page = 'quest', online = false, paused = false, activeRequest, timer;
let adbDirty = false, validateAdb = false, heightDirty = false, edit, originalTarget;
let editorError = '', refocusAfterPost = false;

// Only state requests are retried. A timed-out public send may already have arrived.
function schedule(delay) {
  clearTimeout(timer);
  if (!paused && !document.hidden) timer = setTimeout(() => request('state'), delay);
}
function waiting(title, message, stop = false) {
  paused = stop;
  online = false;
  snapshot = edit = null;
  editorError = '';
  refocusAfterPost = false;
  $('editor').value = '';
  set('preview','');
  set('confirmPreview','');
  adbDirty = validateAdb = heightDirty = false;
  document.querySelectorAll('dialog[open]').forEach(d => d.close());
  $('waiting').hidden = false;
  $('waiting').querySelector('h1').textContent = title;
  $('waiting').querySelector('p').textContent = message;
  $('console').hidden = $('exit').hidden = true;
  $('net').className = '';
  set('net', stop ? '已断开' : '等待授权');
  set('retry', stop ? '重新连接' : '刷新状态');
}
async function request(action, extra = {}) {
  if (paused || document.hidden || (action !== 'state' && !online)) return;
  if (activeRequest) {
    if (activeRequest.action !== 'state' || action === 'state') return;
    activeRequest.abort();
  }
  clearTimeout(timer);
  const ticket = activeRequest = new AbortController();
  ticket.action = action;
  const timeout = setTimeout(() => ticket.abort(), 4000);
  if (action !== 'state') {
    warn('');
    $('controls').disabled = true;
    $('target').disabled = $('exit').disabled = $('quickStop').disabled = true;
  }
  try {
    const response = await fetch('/api', {method:'POST', cache:'no-store', signal:ticket.signal,
      headers:{'Content-Type':'application/json'}, body:JSON.stringify({action, ...extra, full:!snapshot})});
    if (activeRequest !== ticket) return;
    if (response.status === 409) return waiting('已有其他设备连接', '请在手机上关闭网页控制并重新开启。', true);
    if (response.status === 403) return waiting('地址无效', '请打开手机显示的完整 HTTP 地址。', true);
    if (!response.ok) throw Error('Request failed');
    const result = await response.json();
    if (activeRequest !== ticket) return;
    if (result.pending) return waiting('请在手机上允许连接', '打开手机上的 PocketOSC，核对设备地址后点击「允许」。此页将自动连接。');
    if (result.closed) return waiting('网页控制已关闭', '其他任务仍在手机上运行。再次连接前，请在手机上开启网页。', true);
    if (result.error) { warn(result.error); return }
    if (['edit','post','draft','repeat'].includes(action)) edit = null;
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
    render(snapshot);
  } catch (error) {
    if (activeRequest !== ticket) return;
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
      $('controls').disabled = $('target').disabled = $('exit').disabled = $('quickStop').disabled = !online;
      if (refocusAfterPost && online && !snapshot.sending) {
        refocusAfterPost = false;
        if (page === 'text' && !snapshot.telemetry && !edit && document.activeElement === document.body) $('editor').focus();
      }
      const sendingOnce = online && snapshot.sending && !snapshot.publishing;
      schedule(!online ? 1300 : sendingOnce ? 100 : page === 'tracking' && snapshot.cameraOpen ? 180 : 850);
    }
  }
}
$('retry').onclick = () => { paused = false; request('state') };
document.addEventListener('visibilitychange', () => {
  clearTimeout(timer);
  if (!document.hidden) request('state');
});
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
  const index = name => tabs.findIndex(tab => tab.dataset.page === name);
  const direction = Math.sign(index(next) - index(page));
  page = next;
  refocusAfterPost = false;
  document.querySelector('nav').dataset.current = page;
  for (const tab of tabs) {
    const selected = tab.dataset.page === page;
    $(tab.dataset.page).hidden = !selected;
    pressed(tab, selected);
  }
  $('skeleton').hidden = page !== 'tracking';
  $('chat').hidden = page === 'tracking';
  $('edit').hidden = page !== 'quest';
  if (snapshot) render(snapshot);
  if (!matchMedia('(prefers-reduced-motion: reduce)').matches) {
    for (const node of document.querySelectorAll('.layout > :not([hidden])')) {
      for (const animation of node.getAnimations()) animation.cancel();
      node.animate([{opacity:.78, transform:'translateX('+direction*32+'px)'}, {opacity:1, transform:'none'}],
        {duration:300, easing:'cubic-bezier(.2,.78,.18,1)'});
    }
  }
  window.scrollTo(0,0);
}
for (const tab of tabs) tab.onclick = () => selectPage(tab.dataset.page);
$('edit').onclick = $('goEdit').onclick = () => selectPage('text');
function render(s) {
  const live = {quest:s.running, text:s.publishing, tracking:s.cameraOpen};
  tabs.forEach(tab => tab.classList.toggle('live', live[tab.dataset.page]));
  set('destination', addressOf(s));
  $('quickStop').hidden = !s.publishing;
  renderMonitor(s);
  if ($('addressDialog').open) updateTarget();
  renderChat(s);
  if (page === 'tracking') renderTracking(s);
}

// Settings use one OSC endpoint. The independent ADB endpoint is never changed here.
function openTarget() {
  originalTarget = destination(snapshot);
  $('address').value = snapshot.address;
  $('port').value = snapshot.port;
  updateTarget();
  $('addressDialog').showModal();
}
function updateTarget() {
  const s = snapshot, locked = s.active || s.publishing || s.sending;
  const stale = originalTarget.address !== s.address || originalTarget.port !== s.port;
  const portOK = validPort($('port').value);
  const host = $('address').value.trim(), hostOK = !host || localAddress(host);
  $('addressFields').disabled = locked || stale;
  $('setTarget').disabled = locked || stale || !portOK || !hostOK;
  $('useQuest').disabled = !$('host').value.trim();
  $('address').setAttribute('aria-invalid', String(!hostOK));
  $('port').setAttribute('aria-invalid', String(!portOK));
  $('targetTip').classList.toggle('warn', stale || !hostOK || !portOK);
  set('targetTip', stale ? '目标已变化，请关闭后重新打开设置。' : locked ? '停止追踪和广播后即可修改目标。' :
    !portOK ? 'UDP 端口应在 1 到 65535 之间。' : !hostOK ? '请填写有效的局域网 IPv4 地址。' :
    !host ? '只在手机上追踪，不向游戏发送 OSC 消息。' : '在 VRChat 中开启 OSC，默认接收端口为 9000。');
}
$('target').onclick = $('chooseTarget').onclick = openTarget;
$('address').oninput = $('port').oninput = updateTarget;
$('useQuest').onclick = () => { $('address').value = $('host').value.trim(); updateTarget() };
$('local').onclick = () => { $('address').value = ''; updateTarget() };
$('addressForm').onsubmit = event => {
  event.preventDefault();
  if ($('setTarget').disabled) return;
  $('addressDialog').close();
  request('target', {address:$('address').value.trim(), port:+$('port').value,
    previousAddress:originalTarget.address, previousPort:originalTarget.port});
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
function preview(s) {
  if (!edit) return s.preview;
  if (!edit.telemetry) return edit.plain;
  return edit.template.replace(/\{([a-zA-Z]+)\}/g, (literal, key) =>
    Object.prototype.hasOwnProperty.call(s.values, key) ? s.values[key] : literal);
}
function problem(s, input, text) {
  if (input.telemetry && !s.connected) return '连接 Quest 后即可发送监控数据。';
  if (!text.trim()) return '请输入要发送的文字。';
  if (text.includes('\0') || /[\ud800-\udfff]/u.test(text)) return '文字中含无效字符，请重新输入。';
  if (text.length > s.chatLimit) return '超出 '+(text.length-s.chatLimit)+' 个字符，请缩短内容。';
  if (text.split(/\r\n|\r|\n/).length > s.lineLimit) return '聊天框最多显示 '+s.lineLimit+' 行，请减少换行。';
  return '';
}
// Move the same controls between the editor and the preview; keep one set of handlers and locks.
function placeDelivery(manual) {
  const destination = $(manual ? 'manualDelivery' : 'panelDelivery');
  if ($('outbox').parentNode !== destination) {
    destination.append($('outbox'));
    $(manual ? 'manualRepeat' : 'sendActions').append($('repeat'));
    $('post').classList.toggle('primary', manual);
    $('repeat').classList.toggle('primary', !manual);
  }
  set('chatTitle', manual ? '发送选项' : 'VRChat 聊天框');
  $('previewBox').hidden = manual;
  $('keyboardHint').hidden = !manual;
  $('kind').hidden = page !== 'text' || manual;
}
function renderChat(s) {
  const input = edit || s, locked = s.publishing || s.sending;
  const manual = page === 'text' && !input.telemetry;
  placeDelivery(manual);
  const conflict = !!edit && edit.revision !== s.revision;
  const text = preview(s), issue = problem(s,input,text);
  const editor = $('editor'), value = input.telemetry ? input.template : input.plain;
  // Do not replace the selection or interrupt an IME composition during sampling.
  // Textarea normalizes CR and CRLF to LF. Preserve the original message for OSC.
  const displayValue = value.replace(/\r\n?/g, '\n');
  if (editor.value !== displayValue) editor.value = displayValue;
  editor.placeholder = input.telemetry ? '点下方字段插入实时数据' : '输入想说的话…';
  pressed($('manual'), !input.telemetry);
  pressed($('telemetry'), input.telemetry);
  $('macros').hidden = !input.telemetry;
  $('manualCount').hidden = input.telemetry;
  const lines = displayValue.split('\n').length;
  set('lines', lines+' / '+s.lineLimit+' 行');
  set('length', value.length+' / '+s.chatLimit);
  $('lines').classList.toggle('warn', lines > s.lineLimit);
  $('length').classList.toggle('warn', value.length > s.chatLimit);
  set('editorError', editorError);
  editor.setAttribute('aria-invalid', String(!!editorError || (!input.telemetry && !!value && !!issue)));
  set('editorLabel', input.telemetry ? '编辑监控模板' : 'VRChat 聊天框');
  $('editorControls').disabled = $('delivery').disabled = locked;
  $('clear').disabled = locked || (!value && !editorError);
  $('save').disabled = locked || conflict || !edit || !!editorError;
  $('conflict').hidden = !conflict;
  $('syncInline').hidden = !edit || page !== 'quest';
  set('edited', conflict ? '有编辑冲突' : edit ? '未同步 · 发送时同步' : '与手机同步');
  set('kind', input.telemetry ? '监控模板' : '手动输入');
  set('previewTitle', input.telemetry ? '实时预览' : '文字预览');
  set('preview', text.trim() ? text : '输入后在这里预览');
  set('counter', text.length+' / '+s.chatLimit);
  $('counter').classList.toggle('warn', text.length > s.chatLimit);
  if (document.activeElement !== $('seconds')) $('seconds').value = input.seconds;
  $('sound').checked = input.sound;
  $('sendActions').hidden = !s.address || s.publishing;
  $('chooseTarget').hidden = !!s.address;
  $('mute').hidden = !s.publishing;
  $('manualRepeat').hidden = s.publishing;
  for (const id of ['draft','post','repeat']) $(id).disabled = !s.address || locked || !!issue || conflict || !!editorError;
  const help = !s.address ? '填写运行 VRChat 的设备地址即可发送，无需连接 ADB。' :
    manual ? '草稿在游戏内确认，直接发送对其他玩家可见。' : '草稿在游戏内确认。发送和广播对其他玩家可见。';
  const hint = manual && !value ? '' : issue;
  $('chatStatus').classList.toggle('warn', manual && !!hint);
  set('chatStatus', s.publishing ? s.output || '正在开启广播…' : s.sending ? '正在发送…' :
    conflict ? '手机上的文字已更改，请在 OSC 文本页确认版本。' : (!edit && s.output) || hint || help);
}
function change(patch) {
  if (!online || snapshot.sending || snapshot.publishing) return;
  edit = Object.assign(edit || inputFrom(snapshot), patch);
  if (JSON.stringify(edit) === JSON.stringify(inputFrom(snapshot))) edit = null;
  renderChat(snapshot);
}
function writeText(value) {
  const input = edit || snapshot;
  editorError = value.length > snapshot.editorLimit ? '编辑框最多容纳 '+snapshot.editorLimit+' 个字符，本次输入未写入。' :
    value.includes('\0') ? '文字中含无效字符，本次输入未写入。' : '';
  if (editorError) { renderChat(snapshot); return }
  change(input.telemetry ? {template:value} : {plain:value});
}
$('editor').oninput = event => writeText(event.target.value);
$('editor').onkeydown = event => {
  if (event.key !== 'Enter' || !(event.ctrlKey || event.metaKey) || event.isComposing || event.keyCode === 229 ||
      (edit || snapshot).telemetry) return;
  event.preventDefault();
  if (event.repeat || editorError || !$('conflict').hidden || problem(snapshot, edit || snapshot, preview(snapshot))) return;
  if (!snapshot.address) openTarget();
  else if (!$('post').disabled) sendChat('post');
};
$('manual').onclick = () => { editorError = ''; change({telemetry:false}); $('editor').focus() };
$('telemetry').onclick = () => { editorError = ''; change({telemetry:true}) };
$('standard').onclick = () => writeText(snapshot.standard);
$('shortText').onclick = () => writeText(snapshot.shortText);
$('clear').onclick = () => { writeText(''); $('editor').focus() };
$('seconds').onchange = event => change({seconds:+event.target.value});
$('sound').onchange = event => change({sound:event.target.checked});
$('reload').onclick = () => { edit = null; editorError = ''; warn(''); renderChat(snapshot) };
$('keep').onclick = () => { warn(''); change({revision:snapshot.revision}) };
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
  const s = snapshot, body = {...inputFrom(edit || s), ...destination(s)};
  if (mode === 'draft') return request(mode,body);
  const repeat = mode === 'repeat';
  confirmAction(repeat ? '开启定时广播？' : '公开发送一次？', preview(s),
    '发送至 '+addressOf(s)+'，其他玩家可见。'+(repeat ? '每 '+body.seconds+' 秒发送，锁屏和关闭网页后仍会继续。' : ''),
    repeat ? '开启广播' : '发送', () => request(mode,body));
}
for (const id of ['draft','post','repeat']) $(id).onclick = () => sendChat(id);
$('quickStop').onclick = $('mute').onclick = () => request('mute');

function size(bytes) { return (bytes/1048576).toFixed(1)+' MiB' }
function initialize(s) {
  $('tokens').replaceChildren(...s.tokens.map(([key,title]) => button(title, () => insertToken(key))));
  $('seconds').replaceChildren(...s.intervals.map(n => new Option('每 '+n+' 秒',n)));
  $('profiles').replaceChildren(...s.profiles.map((title,index) => button(title, () => request('smoothing',{index}))));
  function card(title, note) {
    const node = $('modelItem').content.firstElementChild.cloneNode(true);
    node.querySelector('b').textContent = title;
    node.querySelector('small').textContent = note;
    return node;
  }
  const notes = ['均衡 · 推荐首次使用','轻量 · 省空间','支持头部出框 · 需高通 HTP V79，仅限非商业使用'];
  $('models').replaceChildren(...s.models.map((title,i) => card(title,notes[i])));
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
  set('status', s.status || '身体追踪');
  set('stats',s.stats);
  set('direction',s.width ? (s.width > s.heightPx ? '横屏' : '竖屏')+(s.front ? ' · 镜像' : '') : '');
  set('hint', s.cameraOpen ? '等待人体入镜' : !available ? '在姿态模型中选择并下载一个模型' :
    !s.foreground ? '请将手机上的 PocketOSC 切到前台' : !s.cameraAllowed ? '首次使用请在手机上打开相机并授权' : '小空间优先竖放手机，尽量拍到髋、膝和脚。');
  $('camera').hidden = s.cameraOpen || !s.foreground || !available || !s.cameraAllowed;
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
