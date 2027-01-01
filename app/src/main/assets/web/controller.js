'use strict';
const t = pocketLocale.text;
const $ = id => document.getElementById(id);
const tabs = [...document.querySelectorAll('nav [data-page]')];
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
function addressOf(s) { return s.address ? s.address + ':' + s.port : t('未设置') }
function destination(s) { return {address: s.address, port: s.port} }
function warn(message) { set('error', message); if (message) $('error').scrollIntoView({block:'nearest'}) }
let snapshot, page, online = false, paused = false, activeRequest, timer;
let questMode = 'monitor';
let languageRevision;
const reducedMotion = matchMedia('(prefers-reduced-motion: reduce)');
const toolbar = document.querySelector('.toolbar');
let adbEditTicket, validateAdb = false, heightDirty = false, edit, originalTarget;
let editorError = '', refocusAfterPost = false;
let targetDirty = false, chosenDevice, originalPhrase;
let lastPhrases, lastDevices, lastAdbDevices;
let composing = false, liveConsent, liveTimer, pendingLive = null, postedDraft, liveVisit = 0;

// These preferences belong to the display rendering the controller. The
// phone and other browsers retain their own theme and accessibility settings.
function setupAppearance() {
  const root = document.documentElement, theme = $('interfaceTheme'), reduce = $('reduceTransparency');
  const dark = matchMedia('(prefers-color-scheme:dark)');
  const solid = matchMedia('(prefers-reduced-transparency:reduce)');
  let requested = false;
  try {
    const saved = localStorage.getItem('pocketosc.theme');
    if (saved === 'dark' || saved === 'light') theme.value = saved;
    requested = localStorage.getItem('pocketosc.solid') === 'true';
  } catch { /* Private tabs may block storage. */ }
  function update() {
    root.classList.toggle('dark', theme.value ? theme.value === 'dark' : dark.matches);
    reduce.checked = solid.matches || requested;
    reduce.disabled = solid.matches;
    root.classList.toggle('solid', reduce.checked);
  }
  function save() {
    update();
    try {
      localStorage.setItem('pocketosc.theme',theme.value);
      localStorage.setItem('pocketosc.solid',String(requested));
    } catch { /* Keep this tab's settings in memory. */ }
  }
  theme.onchange = save;
  reduce.onchange = () => { requested = reduce.checked; save() };
  dark.addEventListener('change',update);
  solid.addEventListener('change',update);
  update();
}
setupAppearance();

// Keep native values, labels and change handlers for each setting.
// A single modal list prevents a tap outside from reaching a send or delete action.
const picker = $('picker'), choices = $('choices');
const pickers = new Map();
let menu, restorePickerFocus;
for (const select of document.querySelectorAll('select')) {
  const label = select.labels[0];
  const trigger = $('pickerTrigger').content.firstElementChild.cloneNode(true);
  trigger.id = select.id+'Button';
  trigger.firstElementChild.id = select.id+'Value';
  label.id = select.id+'Label';
  label.htmlFor = trigger.id;
  trigger.setAttribute('aria-labelledby', label.id+' '+trigger.firstElementChild.id);
  trigger.onclick = () => openPicker(select);
  trigger.onkeydown = event => {
    if (event.repeat && ['Enter',' '].includes(event.key)) return event.preventDefault();
    if (!['ArrowDown','ArrowUp','Home','End'].includes(event.key)) return;
    event.preventDefault();
    openPicker(select);
    if (event.key === 'Home' || event.key === 'End') moveChoice(event.key === 'Home' ? 0 : select.length-1);
  };
  select.hidden = true;
  select.after(trigger);
  pickers.set(select,{trigger,label});
}
function syncPickers() {
  for (const [select, {trigger}] of pickers) {
    const option = select.selectedOptions[0];
    set(trigger.firstElementChild.id, option?.label || '—');
    trigger.firstElementChild.lang = option?.lang || document.documentElement.lang;
    trigger.disabled = select.disabled || !select.length;
  }
  if (menu && !currentMenu()) closePicker();
}
function pickerKey(select) {
  // A poll may replace lens indices, lock preferences or advance the draft revision.
  return JSON.stringify([select.selectedIndex, ['seconds','splitSeconds','splitCycles'].includes(select.id) && snapshot.revision,
    [...select.options].map(item => [item.value,item.label,item.disabled])]);
}
function currentMenu() {
  return online && !document.hidden && !menu.select.matches(':disabled') &&
    menu.trigger.getClientRects().length && menu.key === pickerKey(menu.select);
}
function positionPicker() {
  if (!menu || !picker.open) return;
  const rect = menu.trigger.getBoundingClientRect(), viewport = window.visualViewport;
  const left = (viewport?.offsetLeft || 0)+10, top = (viewport?.offsetTop || 0)+10;
  const width = (viewport?.width || innerWidth)-20, height = (viewport?.height || innerHeight)-20;
  const below = top+height-rect.bottom-6, above = rect.top-top-6;
  picker.style.width = Math.min(width,Math.max(rect.width,210))+'px';
  const up = below < Math.min(choices.scrollHeight+12,380) && above > below;
  const room = up ? above : below;
  // In a short landscape viewport the menu may cover the trigger.
  picker.style.maxHeight = Math.min(380,room < 150 ? height : room)+'px';
  const x = rect.right-picker.offsetWidth, y = up ? rect.top-6-picker.offsetHeight : rect.bottom+6;
  picker.style.left = Math.max(left,Math.min(x,left+width-picker.offsetWidth))+'px';
  picker.style.top = Math.max(top,Math.min(y,top+height-picker.offsetHeight))+'px';
  picker.style.transformOrigin = (x < left ? 'left ' : 'right ')+(up ? 'bottom' : 'top');
}
function moveChoice(index) {
  if (!menu) return;
  const row = choices.children[index];
  if (!row || row.getAttribute('aria-disabled') === 'true') return;
  choices.children[menu.index]?.classList.remove('active');
  menu.index = index;
  row.classList.add('active');
  choices.setAttribute('aria-activedescendant',row.id);
  if (row.offsetTop < choices.scrollTop) choices.scrollTop = row.offsetTop;
  else if (row.offsetTop+row.offsetHeight > choices.scrollTop+choices.clientHeight) {
    choices.scrollTop = row.offsetTop+row.offsetHeight-choices.clientHeight;
  }
}
function openPicker(select) {
  if (!online || menu || select.matches(':disabled') || !select.length) return;
  const {trigger,label} = pickers.get(select);
  menu = {select,trigger,key:pickerKey(select),index:select.selectedIndex,search:'',typed:0};
  for (const node of [picker,choices]) node.setAttribute('aria-label',label.textContent);
  choices.replaceChildren(...[...select.options].map((item,index) => {
    const row = document.createElement('div');
    row.id = 'choice-'+index;
    row.setAttribute('role','option');
    row.setAttribute('aria-selected',String(item.selected));
    if (item.disabled) row.setAttribute('aria-disabled','true');
    if (item.lang) row.lang = item.lang;
    row.textContent = item.label;
    row.onclick = () => chooseOption(index);
    return row;
  }));
  trigger.setAttribute('aria-expanded','true');
  picker.showModal();
  positionPicker();
  moveChoice(Math.max(0,select.selectedIndex));
}
function closePicker() {
  if (!menu) return;
  const {trigger} = menu;
  trigger.setAttribute('aria-expanded','false');
  menu = null;
  if (picker.open) {
    picker.close();
    // Some browsers don't focus buttons on a pointer click before showModal().
    if (online && !document.hidden && document.activeElement !== trigger) trigger.focus({preventScroll:true});
  }
  choices.removeAttribute('aria-activedescendant');
  choices.replaceChildren();
}
function chooseOption(index) {
  if (!menu || !currentMenu()) return closePicker();
  const {select} = menu;
  if (!select.options[index] || select.options[index].disabled) return;
  closePicker();
  if (select.selectedIndex === index && !(select.id === 'points' && select.value === '0')) return;
  select.selectedIndex = index;
  syncPickers();
  select.dispatchEvent(new Event('change',{bubbles:true}));
}
picker.oncancel = event => { event.preventDefault(); closePicker() };
picker.onclose = () => { if (!picker.open) closePicker() };
picker.onclick = event => {
  if (event.target !== picker) return;
  const rect = picker.getBoundingClientRect();
  if (event.clientX < rect.left || event.clientX > rect.right || event.clientY < rect.top || event.clientY > rect.bottom) closePicker();
};
picker.onkeydown = event => {
  if (!menu || event.isComposing || event.ctrlKey || event.metaKey) return;
  if (event.key === 'Tab') return closePicker();
  const items = [...menu.select.options];
  const index = menu.index;
  if (['Enter',' '].includes(event.key)) {
    event.preventDefault();
    if (!event.repeat) chooseOption(index);
    return;
  }
  const directions = {ArrowDown:index+1, ArrowUp:index-1, Home:0, End:items.length-1};
  if (Object.hasOwn(directions,event.key)) {
    event.preventDefault();
    if (event.altKey && event.key === 'ArrowUp') return closePicker();
    moveChoice(directions[event.key]);
  } else if (event.key.length === 1 && !event.altKey) {
    event.preventDefault();
    const now = performance.now();
    menu.search = (now-menu.typed < 700 ? menu.search : '')+event.key.toLocaleLowerCase();
    menu.typed = now;
    moveChoice(items.findIndex(item => item.label.toLocaleLowerCase().startsWith(menu.search) ||
      item.value.toLocaleLowerCase().startsWith(menu.search)));
  }
};
window.addEventListener('resize',positionPicker);
window.visualViewport?.addEventListener('resize',positionPicker);
window.visualViewport?.addEventListener('scroll',positionPicker);

// Only state requests are retried. A timed-out public send may already have arrived.
function schedule(delay) {
  clearTimeout(timer);
  if (!paused && !document.hidden) timer = setTimeout(() => request('state'), delay);
}
function clearSession() {
  servicePanel.clear();
  libraryPanel.clear();
  postedDraft = null;
  snapshot = edit = null;
  editorError = '';
  refocusAfterPost = false;
  $('editor').value = '';
  for (const id of ['preview','livePreview','liveNote','translationInfo','captionText','voiceDevice',
      'adbDiscovery','onlineNotice','micState','micRule','voiceHint','processingMode',
      'modelError','asrState','mtState','destination','settingsTarget','confirmTitle','confirmInfo','confirmPreview',
      'error','chatStatus','adbStatus','device','hardware','memory','heartRate','heartHint','stats','status']) set(id,'');
  for (const id of ['history','phraseButtons','savedPhrases','oscDevices','adbDevices','models','runtimes','recognizers','translators'])
    $(id).replaceChildren();
  for (const id of ['phraseText','address','port','host','adbPort','height']) $(id).value = '';
  for (const id of ['followGameMic','asrAuto','mtAuto']) $(id).checked = false;
  // Card handlers can retain a previous snapshot even after the modal closes.
  modelCards.clear();
  modelConfirmation = null;
  $('accept').onclick = null;
  $('target').title = t('设置 OSC 目标');
  lastPhrases = lastDevices = lastAdbDevices = originalPhrase = originalTarget = chosenDevice = null;
  adbEditTicket = undefined;
  validateAdb = heightDirty = false;
}
function waiting(title, message, stop = false) {
  paused = stop;
  online = false;
  browserVoice.dismiss();
  if (stop) liveConsent = null;
  leaveLive();
  composing = false;
  finishGesture();
  stopRebound();
  closePicker();
  document.querySelectorAll('dialog[open]').forEach(d => d.close());
  $('view').width = 0;
  // Hide stale chat and captions during network loss, but preserve an unsaved
  // local draft for conflict resolution. A revoked controller releases its data.
  if (stop) clearSession();
  $('waiting').hidden = false;
  $('waiting').querySelector('h1').textContent = title;
  $('waiting').querySelector('p').textContent = message;
  toolbar.hidden = $('console').hidden = $('exit').hidden = true;
  $('net').className = '';
  set('net', stop ? t('已断开') : snapshot ? t('正在重连…') : t('正在连接'));
  set('retry', stop ? t('重新连接') : t('刷新状态'));
}
function lockControls(locked) {
  if (locked && document.activeElement?.matches('.pickerTrigger')) restorePickerFocus = document.activeElement;
  $('controls').disabled = $('target').disabled = $('exit').disabled = $('quickStop').disabled =
    $('modelHub').disabled = locked;
  // Forms and sheets live outside #controls. The active request still owns the controls.
  for (const node of document.querySelectorAll('dialog')) node.inert = locked && node.open;
  if (!locked && restorePickerFocus) {
    if (document.activeElement === document.body) restorePickerFocus.focus({preventScroll:true});
    restorePickerFocus = null;
  }
}
function api(body, signal, keepalive = false) {
  return fetch('/api', {method:'POST', cache:'no-store', signal, keepalive,
    headers:{'Content-Type':'application/json'}, body:JSON.stringify({detail:libraryPanel.detail(), ...body, uiLanguage:pocketLocale.language})});
}
function externalModel(offline,key) { return !!(offline[key+'Cloud'] || offline[key+'Lan'] || offline[key+'Extension']); }
function lanModel(offline) { return !!(offline.asrLan || offline.mtLan); }
function serviceHint(s) {
  if (!s.services.secure) return t('请使用应用显示的 HTTPS 地址。');
  if (!s.services.allowed) return t('请在应用的网页控制中允许在线服务和局域网共享。');
  return t('服务不可用，请检查账号、模型或局域网连接。');
}
// A stop or a plain draft needs no network consent. Check again at dispatch,
// including actions queued behind an earlier edit or a confirmation dialog.
function canSetCaptions(s) {
  return !serviceBlocked(s,'asr') && !serviceBlocked(s,'mt');
}
function requiresPhone(s, action, data) {
  if (action === 'captionPreferences') return !canSetCaptions(s);
  if (!serviceBlocked(s,'mt')) return false;
  if (action === 'configureTranslation') return true;
  if (action === 'manualOptions') return data.translate && !(s.live && s.translate && !data.live && data.split === s.split);
  return s.translate && (action === 'post' && !data.telemetry || action === 'edit' && data.realtime);
}
async function request(action, extra = {}, background = false) {
  if (paused || document.hidden || (action !== 'state' && !online)) return;
  if (action !== 'state' && requiresPhone(snapshot,action,extra)) return warn(serviceHint(snapshot));
  if (activeRequest) {
    if (action === 'state') return;
    // Freeze a click (especially Post) behind an in-flight edit, not behind the next keystroke.
    if (activeRequest.background && !background && !activeRequest.next) {
      lockControls(true);
      // Keep the caller attached to the eventual response, including download estimates.
      return new Promise(resolve => { activeRequest.next = {action, extra:{...extra}, resolve} });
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
    set('modelError','');
    set('serviceError','');
    set('extensionError','');
    set('benchError','');
    lockControls(true);
  }
  let rendering = false;
  try {
    const heartbeat = action === 'state' && snapshot && webLive(snapshot) ? {liveTicket:liveConsent.ticket} : {};
    const knownHistory = online && action === 'state' ? snapshot?.history.at(-1)?.id : undefined;
    const response = await api({action, ...extra, ...heartbeat, knownHistory, full:!online || snapshot?.uiLanguage !== pocketLocale.language}, ticket.signal);
    if (activeRequest !== ticket) return;
    if (response.status === 409) return waiting(t('已有其他设备连接'), t('请在手机上关闭网页控制并重新开启。'), true);
    if (response.status === 403) return waiting(t('地址无效'), t('请打开手机显示的完整 HTTP 地址。'), true);
    if (!response.ok) throw Error('Request failed');
    const result = await response.json();
    if (activeRequest !== ticket) return;
    if (result.closed) return waiting(t('网页控制已关闭'), t('其他任务仍在手机上运行。再次连接前，请在手机上开启网页。'), true);
    if (result.error) {
      result.error = t(result.error);
      if (background) cancelLiveEdit();
      if (action === 'manualOptions' && extra.liveTicket === liveConsent?.ticket && !snapshot.live) leaveLive();
      if ($('phraseDialog').open) { set('phraseIssue', result.error); $('phraseIssue').classList.add('warn') }
      else if ($('servicesDialog').open) set('serviceError',result.error);
      else if ($('extensionsDialog').open) set('extensionError',result.error);
      else if ($('benchDialog').open) set('benchError',result.error);
      else if ($('modelsDialog').open) {
        set('modelError', result.error);
        $('modelNotices').scrollTop = $('modelNotices').scrollHeight;
      }
      else warn(result.error);
      return;
    }
    if (action === 'estimate') { ticket.ok = true; return result }
    rendering = true;
    if (result.history === undefined && snapshot) result.history = snapshot.history;
    acceptInput(action, extra, result, background);
    if (background && ticket.next && ticket.next.extra.revision === extra.revision && sameInput(result, extra)) {
      ticket.next.extra.revision = result.revision;
    }
    if (['savePhrase','removePhrase'].includes(action)) $('phraseDialog').close();
    // A rejected paste belongs to the old text. A replacement from the phone must be usable.
    if (!edit && snapshot && result.revision !== snapshot.revision) editorError = '';
    if (action === 'post') refocusAfterPost = page === 'text' && !extra.telemetry;
    if (action === 'connect' || action === 'connectPaired' || result.running) {
      adbEditTicket = undefined;
      validateAdb = false;
    }
    if (action === 'height' || result.active) heightDirty = false;
    if (!online) $('history').replaceChildren();
    if (result.uiLanguage) initialize(result);
    snapshot = Object.assign(snapshot || {}, result);
    online = true;
    toolbar.hidden = $('console').hidden = $('exit').hidden = false;
    $('waiting').hidden = true;
    $('net').className = 'online';
    set('net', t('手机已连接'));
    if (!snapshot.live || !snapshot.liveWeb) {
      liveConsent = null;
      cancelLiveEdit();
    } else if (liveConsent && !webLive(snapshot)) leaveLive();
    render(snapshot);
    ticket.ok = true;
    return true;
  } catch (error) {
    if (activeRequest !== ticket) return;
    if (rendering) console.error(error);
    const unknown = t('操作结果未知，请核对手机状态。不会自动重发。');
    if (action !== 'state' && action !== 'estimate') set('error',unknown);
    waiting(snapshot ? t('正在重连…') : t('暂时连不上手机'),
      [$('error').textContent === unknown && unknown, t('请检查 Wi-Fi 和手机上的网页开关。此页将自动重试。')]
        .filter(Boolean).join(' '));
  } finally {
    clearTimeout(timeout);
    if (activeRequest === ticket) {
      activeRequest = null;
      lockControls(!online);
      if (refocusAfterPost && online && (snapshot.interruptible || !snapshot.sending && !snapshot.busyManual)) {
        refocusAfterPost = false;
        if (page === 'text' && !edit && document.activeElement === document.body) $('editor').focus();
      }
      const sendingOnce = online && (snapshot.sending || snapshot.busyManual) && !snapshot.publishing;
      const delay = !online ? 1300 : !ticket.ok || sendingOnce ? 100 :
        page === 'tracking' && snapshot.cameraOpen ? 180 :
        snapshot.services.benchmark?.running || snapshot.services.extensions?.busy ? 320 :
        page === 'captions' && snapshot.voice.active || $('modelsDialog').open && snapshot.downloading >= 0 ? 400 : 850;
      schedule(delay);
      const next = ticket.next;
      if (next && ticket.ok && !document.hidden && !(next.action === 'manualOptions' && next.extra.live &&
          liveConsent?.ticket !== next.extra.liveTicket)) {
        next.resolve(request(next.action, next.extra));
      } else {
        next?.resolve();
        if (ticket.ok) flushLiveEdit();
      }
    }
  }
}
$('retry').onclick = () => { paused = false; request('state') };
document.addEventListener('visibilitychange', () => {
  clearTimeout(timer);
  if (document.hidden) {
    finishGesture();
    stopRebound();
    closePicker();
    if ($('confirm').open) $('confirm').close();
    leaveLive();
  }
  else request('state');
});
window.addEventListener('pagehide', leaveLive);
window.addEventListener('pageshow', () => request('state'));

let modelConfirmation;
function confirmAction(title, preview, info, label, perform, danger = false) {
  modelConfirmation = null;
  set('confirmTitle', title);
  set('confirmPreview', preview);
  $('confirmPreview').hidden = !preview;
  set('confirmInfo', info);
  set('accept', label);
  $('accept').disabled = false;
  $('accept').className = danger ? 'danger' : 'primary';
  $('accept').onclick = () => { $('confirm').close(); perform() };
  $('confirm').showModal();
  $('confirm').scrollTop = $('confirmPreview').scrollTop = 0;
}
for (const node of document.querySelectorAll('[data-cancel]')) node.onclick = () => node.closest('dialog').close();
$('confirm').onclose = () => {
  if (!$('confirm').open) {
    modelConfirmation = null;
    set('confirmPreview', '');
    set('confirmInfo', '');
    $('accept').onclick = null;
  }
};
$('exit').onclick = $('shutdown').onclick = () => confirmAction(t('关闭网页控制？'), '', t('本次网页授权将撤销，浏览器收音会停止。应用端的独立任务会继续。'), t('关闭网页'), () => request('closeWeb'), true);
reducedMotion.addEventListener('change', () => {
  if (reducedMotion.matches) {
    finishGesture();
    stopRebound();
    for (const motion of document.getAnimations()) if (motion.id === 'tool-switch') motion.cancel();
  }
});
// Use the same clock as the navigation glass. Only the old heading remains
// for the crossfade. Outgoing inputs and message panels disappear immediately.
function switchAnimation(node, frames) {
  const style = getComputedStyle(document.documentElement);
  return node.animate(frames, {
    id:'tool-switch',duration:parseFloat(style.getPropertyValue('--switch-duration')),
    easing:style.getPropertyValue('--switch-curve')
  });
}
// Match the phone's short vertical title travel. Clip each label to its own row.
function titleTransform(phase) {
  return 'translate('+Math.abs(phase)*7+'px,'+phase*94+'%)';
}
function animateIn(nodes, direction, opacity = .42) {
  if (reducedMotion.matches) return;
  for (const node of nodes) {
    for (const animation of node.getAnimations()) animation.cancel();
    const transform = node.id === 'pageTitle' ? titleTransform(direction) : 'translateX('+direction * 12+'px)';
    switchAnimation(node,[{opacity,transform},{opacity:1,transform:'none'}]);
  }
}
function titleCopy() {
  const title = $('pageTitle');
  document.querySelector('.outgoingTitle')?.remove();
  if (reducedMotion.matches || !title.getClientRects().length) return;
  const copy = document.createElement('h1');
  copy.className = 'outgoingTitle';
  copy.inert = true;
  copy.setAttribute('aria-hidden','true');
  title.after(copy);
  return copy;
}
function fadeTitle(direction, progress) {
  if (!direction || progress === 1) return;
  const outgoing = titleCopy();
  if (!outgoing) return;
  outgoing.textContent = $('pageTitle').textContent;
  const opacity = Number(getComputedStyle($('pageTitle')).opacity)*(1-progress);
  const motion = switchAnimation(outgoing,[{opacity,transform:titleTransform(-direction*progress)},
    {opacity:0,transform:titleTransform(-direction)}]);
  motion.onfinish = motion.oncancel = () => outgoing.remove();
}
function pageTitle(name = page) {
  if (name === 'tracking') return t('追踪');
  return tabs.find(tab => tab.dataset.page === name).textContent;
}
// Viewing a tool never writes the phone's editor mode. Only an edit or a send carries it.
function selectPage(next, progress = 0) {
  if (gesture) finishGesture();
  if (nav.classList.contains('rebounding')) stopRebound();
  if (page === next || composing) return;
  if (page === 'text') leaveLive();
  const index = name => tabs.findIndex(tab => tab.dataset.page === name);
  const direction = page ? Math.sign(index(next) - index(page)) : 0;
  fadeTitle(direction,progress);
  page = next;
  editorError = '';
  refocusAfterPost = false;
  nav.dataset.current = page;
  $('controls').dataset.page = page;
  for (const tab of tabs) {
    const selected = tab.dataset.page === page;
    $(tab.dataset.page).hidden = !selected;
    pressed(tab, selected);
    if (selected) set('pageTitle', pageTitle());
  }
  $('skeleton').hidden = page !== 'tracking';
  $('modePicker').hidden = page !== 'quest';
  $('trackingModes').hidden = page !== 'tracking';
  updateQuestMode();
  if (snapshot) render(snapshot);
  if (direction) {
    animateIn([$('pageTitle')],direction*(1-progress),progress);
    animateIn(document.querySelectorAll('#modePicker:not([hidden]), .layout > :not([hidden])'),direction);
  }
  window.scrollTo(0,0);
}
function updateQuestMode() {
  const editing = page === 'quest' && questMode === 'telemetry';
  $('modePicker').dataset.mode = questMode;
  pressed($('monitor'), questMode === 'monitor');
  pressed($('telemetry'), questMode === 'telemetry');
  $('quest').hidden = page !== 'quest' || editing;
  $('text').hidden = page !== 'text' && !editing;
  $('chat').hidden = page !== 'quest';
  $('chatHead').hidden = editing;
}
function selectQuestMode(mode) {
  if (mode === questMode || composing || !snapshot) return;
  questMode = mode;
  editorError = '';
  updateQuestMode();
  renderChat(snapshot);
  animateIn([mode === 'telemetry' ? $('text') : $('quest')], mode === 'telemetry' ? 1 : -1);
  window.scrollTo(0,0);
}
function directionalSelection(root, buttons) {
  // Chromium can deliver pointerup after a fling without synthesizing click.
  // Complete a stationary, single-finger tab tap on release. Never do this
  // for actions which send data, start downloads or request permissions.
  let pending, completed;
  root.addEventListener('pointerdown', event => {
    const button = buttons.find(item => item.contains(event.target));
    pending = event.pointerType === 'touch' && event.isPrimary && button && !button.matches(':disabled')
      ? {button, id:event.pointerId, x:event.clientX, y:event.clientY, start:event.timeStamp} : null;
  });
  root.addEventListener('pointermove', event => {
    if (pending && (event.pointerId !== pending.id ||
        Math.hypot(event.clientX-pending.x,event.clientY-pending.y) > 10)) pending = null;
  }, {passive:true});
  root.addEventListener('pointercancel', () => { pending = null });
  root.addEventListener('pointerup', event => {
    const tap = pending;
    pending = null;
    if (!tap || tap.id !== event.pointerId || event.timeStamp-tap.start > 650 ||
        root === nav && gesture?.dragging || tap.button.matches(':disabled') ||
        !tap.button.contains(document.elementFromPoint(event.clientX,event.clientY))) return;
    completed = {button:tap.button, time:event.timeStamp};
    tap.button.focus({preventScroll:true});
    tap.button.click();
  });
  root.addEventListener('click', event => {
    // Keep keyboard, accessibility, mouse and programmatic clicks intact.
    if (event.detail && (event.pointerType === 'touch' || event.sourceCapabilities?.firesTouchEvents) &&
        completed?.button.contains(event.target) && event.timeStamp-completed.time < 700) {
      completed = null;
      event.stopPropagation();
    }
  },true);
  root.addEventListener('keydown', event => {
    const position = buttons.indexOf(event.target);
    if (position < 0 || !['ArrowRight','ArrowLeft','Home','End'].includes(event.key)) return;
    const count = buttons.length;
    const index = event.key === 'Home' ? 0 : event.key === 'End' ? count - 1 :
      (position + (event.key === 'ArrowRight' ? 1 : -1) + count) % count;
    event.preventDefault();
    buttons[index].focus({preventScroll:true});
    buttons[index].click();
  });
}
// Swiping a page previews one neighbour. Only release can leave the live editor.
// A drag on the bar can span all tabs and is the only source of lens deformation.
const nav = document.querySelector('nav'), controls = $('controls'), layout = controls.querySelector('.layout');
const compactViewport = matchMedia('(max-width:760px), (max-height:540px)');
let gesture;
function canSwipe(event) {
  return event.pointerType === 'touch' && compactViewport.matches && !controls.disabled &&
    event.clientX >= 28 && event.clientX <= innerWidth-28 && (window.visualViewport?.scale ?? 1) === 1 &&
    !event.target.closest('input,button,select,textarea,label,a,details,[contenteditable],.segments,#phraseBar,.message,#stage') &&
    !document.activeElement?.matches('input,textarea,[contenteditable]') && window.getSelection()?.isCollapsed;
}
function stopRebound() {
  nav.classList.remove('rebounding');
  for (const name of ['--drag','--shape','--kick']) nav.style.removeProperty(name);
}
nav.addEventListener('animationend', event => {
  if (event.animationName === 'release-lens') stopRebound();
});
function beginGesture(event) {
  if (event.button !== 0 || !event.isPrimary || gesture || composing || !online) return;
  const bar = event.currentTarget === nav;
  if (!bar && !canSwipe(event)) return;
  stopRebound();
  gesture = {id:event.pointerId, surface:event.currentTarget, bar, x:event.clientX, y:event.clientY,
    start:tabs.findIndex(tab => tab.dataset.page === page), phase:0,
    lastX:event.clientX, time:event.timeStamp, velocity:0};
}
function tabPosition(x) {
  const first = tabs[0].getBoundingClientRect(), last = tabs.at(-1).getBoundingClientRect();
  const distance = last.left - first.left;
  const offset = Math.max(0, Math.min(distance, x - first.left - first.width / 2));
  return {offset, position:offset * (tabs.length-1)/distance};
}
// Keep the pressed lens area almost constant as horizontal speed stretches it.
// Decay while stationary so a pause before release does not cause a false fling.
function shapeLens(g, now) {
  const speed = Math.abs(g.velocity)*Math.exp(-Math.max(0,now-g.time)/65);
  const stretch = 1 + .17*Math.tanh(speed/1.35);
  nav.style.setProperty('--shape','scale('+1.05*stretch+','+1.05/stretch+')');
  g.frame = speed > .015 ? requestAnimationFrame(time => shapeLens(g,time)) : 0;
}
function previewBar(g, event) {
  const {offset,position} = tabPosition(event.clientX);
  g.phase = position-g.start;
  nav.style.setProperty('--drag',offset+'px');
  if (!reducedMotion.matches) {
    const speed = (event.clientX-g.lastX)/Math.max(8,event.timeStamp-g.time);
    g.velocity = .45*g.velocity + .55*speed;
    g.lastX = event.clientX;
    g.time = event.timeStamp;
    if (!g.frame) shapeLens(g,g.time);
  }
  return Math.round(position);
}
function previewPage(g, dx) {
  const neighbour = g.start-Math.sign(dx);
  const phase = g.phase = tabs[neighbour] ? -Math.sign(dx)*Math.min(1,Math.abs(dx)/Math.min(innerWidth*.5,240)) : 0;
  nav.style.setProperty('--drag',(g.start+phase)*100+'%');
  if (!reducedMotion.matches) {
    const amount = Math.abs(phase);
    layout.style.transform = 'translateX('+(-12*phase)+'px)';
    layout.style.opacity = 1-.58*amount;
  }
  return g.start+Math.sign(phase)*Math.round(Math.abs(phase));
}
function moveGesture(event) {
  const g = gesture;
  if (g?.id !== event.pointerId) return;
  const dx = event.clientX-g.x, dy = Math.abs(event.clientY-g.y);
  if (!g.dragging) {
    if ((dy > 8 && dy*1.4 > Math.abs(dx)) || (!g.bar && event.timeStamp-g.time > 350)) return finishGesture();
    if (Math.abs(dx) < (g.bar ? 6 : 12) || Math.abs(dx) < dy*1.4) return;
    if (!g.bar && !tabs[g.start-Math.sign(dx)]) return finishGesture();
    g.dragging = true;
    g.surface.setPointerCapture(event.pointerId);
    nav.classList.add(g.bar ? 'dragging' : 'swiping');
    for (const motion of controls.getAnimations({subtree:true})) if (motion.id === 'tool-switch') motion.cancel();
    g.title = titleCopy();
  }
  if (!g.bar && dy > Math.max(45,Math.abs(dx)*.8)) return finishGesture();
  const index = g.bar ? previewBar(g,event) : previewPage(g,dx);
  if (g.title) {
    const direction = Math.sign(g.phase), amount = Math.min(1,Math.abs(g.phase));
    const next = index === g.start ? g.start+direction : index;
    $('pageTitle').style.transform = titleTransform(-direction*amount);
    $('pageTitle').style.opacity = 1-amount;
    g.title.textContent = pageTitle(tabs[next].dataset.page);
    g.title.style.transform = titleTransform(direction*(1-amount));
    g.title.style.opacity = amount;
  }
  tabs.forEach((tab,i) => tab.classList.toggle('preview',index === i));
}
function finishGesture(event) {
  const g = gesture;
  if (!g || event && (event.pointerId !== g.id || event.type === 'lostpointercapture' && event.target !== g.surface)) return;
  gesture = null;
  if (!g.dragging) return;
  if (g.surface.hasPointerCapture(g.id)) g.surface.releasePointerCapture(g.id);
  const released = event?.type === 'pointerup' && online && !composing;
  tabs.forEach(tab => tab.classList.remove('preview'));
  nav.classList.remove('dragging','swiping');
  g.title?.remove();
  $('pageTitle').style.opacity = $('pageTitle').style.transform = '';
  const amount = Math.min(1,Math.abs(g.phase));
  if (g.bar) {
    cancelAnimationFrame(g.frame);
    const dest = released && Math.abs(event.clientY-g.y) <= nav.offsetHeight ?
      Math.round(tabPosition(event.clientX).position) : g.start;
    if (dest !== g.start) selectPage(tabs[dest].dataset.page,g.title ? amount : 0);
    else if (g.title) animateIn([$('pageTitle')],-Math.sign(g.phase)*amount,1-amount);
    if (released && !reducedMotion.matches) {
      const speed = g.velocity*Math.exp(-Math.max(0,event.timeStamp-g.time)/65);
      nav.style.setProperty('--kick',Math.tanh(speed)*8+'px');
      nav.classList.add('rebounding');
    } else stopRebound();
    return;
  }
  nav.style.removeProperty('--drag');
  layout.style.opacity = layout.style.transform = '';
  if (released && amount >= .5 && !controls.disabled) {
    selectPage(tabs[g.start+Math.sign(g.phase)].dataset.page, reducedMotion.matches ? 0 : amount);
  } else if (amount) {
    animateIn([$('pageTitle')],-g.phase,1-amount);
    animateIn([layout],-g.phase,1-.58*amount);
  }
}
nav.onpointerdown = controls.onpointerdown = beginGesture;
window.addEventListener('pointerdown', event => { if (!event.isPrimary) finishGesture() },true);
window.addEventListener('pointermove',moveGesture,{passive:true});
for (const name of ['pointerup','pointercancel','lostpointercapture']) window.addEventListener(name,finishGesture);
for (const name of ['blur','resize','pagehide']) window.addEventListener(name,() => finishGesture());
for (const tab of tabs) tab.onclick = () => selectPage(tab.dataset.page);
directionalSelection(nav, tabs);
directionalSelection($('modePicker'), [$('monitor'), $('telemetry')]);
$('monitor').onclick = () => selectQuestMode('monitor');
$('edit').onclick = $('telemetry').onclick = () => selectQuestMode('telemetry');
$('goEdit').onclick = () => {
  if (edit?.telemetry) selectQuestMode('telemetry'); else selectPage('text');
};
selectPage('text');
function render(s) {
  const live = {quest:s.running || s.heartConnected || s.publishing && s.telemetry, text:s.publishing && !s.telemetry || s.live || s.busyManual,
    tracking:s.cameraOpen, captions:s.voice.active, settings:s.downloading >= 0};
  $('modelHub').classList.toggle('live', s.downloading >= 0);
  $('modelHub').title = s.downloading < 0 ? t('模型中心') : t('正在下载 · {0}%', s.downloading);
  tabs.forEach(tab => tab.classList.toggle('live', live[tab.dataset.page]));
  set('destination', addressOf(s));
  $('target').title = t('设置 OSC 目标')+' · '+addressOf(s);
  $('quickStop').hidden = !(s.publishing || s.busyManual || s.live || s.microphone.captioning);
  const stopLabel = s.publishing ? t('停止广播') : s.interruptible ? t('停止轮播') :
    s.busyManual ? t('停止发送') : t('停止实时');
  set('quickStop', s.microphone.captioning ? t('停止字幕') : stopLabel); set('mute', stopLabel);
  renderMonitor(s);
  if ($('addressDialog').open) updateTarget();
  renderChat(s);
  renderSettings(s);
  renderCaptions(s);
  browserVoice.render(s);
  servicePanel.render(s);
  libraryPanel.render(s);
  if ($('languageDialog').open) updateLanguage();
  if ($('modelsDialog').open) renderModels(s);
  if (page === 'tracking') renderTracking(s);
  syncPickers();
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
  $('automaticTarget').disabled = !s.lanGranted;
  $('setTarget').disabled = locked || stale || !!lost || !portOK || !hostOK;
  $('useBrowser').disabled = !s.browserAddress || !localAddress(s.browserAddress);
  $('useQuest').disabled = !$('host').value.trim();
  $('address').setAttribute('aria-invalid', String(!hostOK));
  $('port').setAttribute('aria-invalid', String(!portOK));
  $('targetTip').classList.toggle('warn', stale || !!lost || !hostOK || !portOK);
  set('targetTip', stale ? t('目标已变化，请关闭后重新打开设置。') : locked ? s.targetLockHint :
    lost ? t('此设备已离线或地址已变化，请重新选择。') :
    !portOK ? t('UDP 端口应在 1 到 65535 之间。') : !hostOK ? t('请填写有效的局域网 IPv4 地址。') :
    !host ? t('只在手机上校准和预览，暂停 OSC 输出。') : host.startsWith('127.') ? t('OSC 只发送到运行 PocketOSC 的设备。') :
    t('在 VRChat 中开启 OSC，默认接收端口为 9000。'));
  set('automaticTarget', s.oscAutomatic && !targetDirty ? t('自动选择已开启') : t('使用自动选择'));
  set('discoveryTip', !s.lanGranted ? t('请先在手机上允许局域网访问。') : s.oscSearchFailed ? t('搜索失败，可手动填写地址。') :
    s.oscSearching ? t('正在搜索同一局域网内的 VRChat…') : !devices.length ? t('未发现设备，请检查网络和 VRChat 的 OSC 开关。') :
    t('点选设备后保存，自动选择优先使用上次的设备。'));
  const key = JSON.stringify(devices);
  if (key !== lastDevices) {
    lastDevices = key;
    list.replaceChildren(...devices.map(d => {
      const node = button(d.name+' · '+addressOf(d), () => {
        chosenDevice = d; targetDirty = true;
        $('address').value = d.address; $('port').value = d.port;
        updateTarget();
      });
      node.className = 'line';
      return node;
    }));
  }
  [...list.children].forEach((node,i) => pressed(node, chosenDevice ? same(devices[i],chosenDevice) :
    !targetDirty && devices[i].address === s.address && devices[i].port === s.port));
}
$('target').onclick = $('voiceTarget').onclick = $('chooseTarget').onclick = $('settingsChooseTarget').onclick = openTarget;
function editTarget() { chosenDevice = null; targetDirty = true; updateTarget() }
$('address').oninput = $('port').oninput = editTarget;
// Read only an explicit paste, before the single IP field truncates the port.
for (const [ip, port] of [['address','port'], ['host','adbPort']]) {
  $(ip).onpaste = event => {
    const value = event.clipboardData?.getData('text/plain').trim();
    if (!value?.includes(':')) return;
    event.preventDefault();
    const parts = value.split(':').map(part => part.trim());
    if (parts.length !== 2 || !localAddress(parts[0]) || !validPort(parts[1])) return;
    $(ip).value = parts[0];
    $(port).value = String(+parts[1]);
    $(ip).oninput();
  };
}
$('useBrowser').onclick = () => { $('address').value = snapshot.browserAddress; editTarget() };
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

const gauges = ['CPU','GPU',t('内存')].map(name => {
  const gauge = $('gauge').content.firstElementChild.cloneNode(true);
  gauge.querySelector('span').textContent = name;
  $('gauges').append(gauge);
  return gauge;
});
function renderMonitor(s) {
  set('device', s.device || t('未连接'));
  set('heartRate', (s.heartBpm ?? '—') + ' bpm');
  set('heartHint', !s.heartConnected ? t('请在应用的网页控制中允许控制蓝牙心率设备，并使用安全连接。') :
    s.heartBpm == null ? t('等待心率数据，请检查佩戴情况。') : t('发送含心率的模板会对其他玩家公开。'));
  set('hardware', [s.chips, s.cores && t('{0} 核', s.cores), s.android && 'Android '+s.android].filter(Boolean).join('  ·  ') || t('连接设备后显示机型和硬件配置'));
  set('sampling', s.connected ? t('每秒更新') : s.retry ? t('重连中…') : s.running ? t('采样中…') : 'ADB');
  [s.cpu,s.gpu,s.ram].forEach((value,i) => {
    const gauge = gauges[i], arc = gauge.querySelector('circle:last-child');
    if (i === 2) gauge.querySelector('span').textContent = t('内存');
    arc.setAttribute('stroke-dasharray', (value || 0) * 2.64 + ' 360');
    arc.setAttribute('visibility', value ? 'visible' : 'hidden');
    gauge.querySelector('strong').textContent = value == null ? '—' : value+'%';
  });
  set('memory', [s.memory && t('内存')+'  '+s.memory, s.connected && s.gpu == null && t('GPU 暂不可读')].filter(Boolean).join(' · '));
  if (adbEditTicket === undefined) {
    if (document.activeElement !== $('host')) $('host').value = s.host;
    if (document.activeElement !== $('adbPort')) $('adbPort').value = s.adbPort;
  }
  const {locked, devices, finding, searching, failed, ticket, encrypted} = s.adb;
  const hide = s.running || locked;
  const conflict = !hide && adbEditTicket !== undefined && adbEditTicket !== ticket;
  $('adbConflict').hidden = !conflict;
  $('adbFields').hidden = $('findPaired').hidden = hide;
  $('findPaired').disabled = searching || !s.lanGranted;
  $('adbDevices').hidden = hide || !devices.length;
  const key = JSON.stringify([ticket,devices]);
  if (lastAdbDevices !== key) {
    lastAdbDevices = key;
    $('adbDevices').replaceChildren(...devices.map(address => {
      const row = button('TLS · '+address, () => request('connectPaired', {address,ticket}));
      row.className = 'line';
      return row;
    }));
  }
  $('adbDiscovery').hidden = hide || devices.length > 0 || !(finding || failed);
  set('adbDiscovery', failed ? t('搜索失败，可手动填写地址。') : searching ?
    t('正在查找已配对设备…') : t('未找到已配对设备。请在手机上配对，或手动填写连接地址。'));
  $('connect').disabled = locked || conflict || (!s.running && !s.lanGranted);
  $('useOscForAdb').hidden = hide || !s.address;
  set('connect', s.connected ? t('断开') : s.running ? t('取消') : t('连接设备'));
  $('connect').className = s.running ? '' : 'primary';
  const badHost = validateAdb && !localAddress($('host').value.trim());
  const badPort = validateAdb && !validPort($('adbPort').value);
  $('host').setAttribute('aria-invalid', String(badHost));
  $('adbPort').setAttribute('aria-invalid', String(badPort));
  const issue = locked ? t('请先在手机上完成设备选择或配对。') :
    conflict ? t('手机上的设备地址已更改，请选择要使用的版本。') :
    badHost ? t('请填写设备的局域网 IPv4 地址。') :
    badPort ? t('ADB 端口应在 1 到 65535 之间。') :
    adbEditTicket === undefined && s.connectionError;
  $('adbStatus').classList.toggle('warn', !!issue);
  set('adbStatus', issue || (s.running ? (encrypted ? 'TLS · ' : '')+s.host+':'+s.adbPort+' · '+
    (s.retry ? t('正在重连（{0}/3），重连后需手动开启监控广播。',s.retry) : s.connected ? t('切换应用后继续监控。请在手机上允许后台活动。') :
      encrypted ? t('正在建立加密连接…') : t('请在目标设备上允许调试，等待采样。')) : t('首次配对请在手机上操作。手动连接请填写连接端口。')));
}
$('findPaired').onclick = () => request('findPaired',{ticket:snapshot.adb.ticket});
$('reloadAdb').onclick = () => {
  adbEditTicket = undefined;
  validateAdb = false;
  renderMonitor(snapshot);
};
$('keepAdb').onclick = () => {
  adbEditTicket = snapshot.adb.ticket;
  renderMonitor(snapshot);
};
$('useOscForAdb').onclick = () => {
  $('host').value = snapshot.address;
  $('host').oninput();
};
$('host').oninput = $('adbPort').oninput = () => {
  adbEditTicket ??= snapshot.adb.ticket;
  renderMonitor(snapshot);
};
$('connect').onclick = () => {
  const ticket = snapshot.adb.ticket;
  if (snapshot.running) return request('disconnect',{ticket});
  validateAdb = true;
  renderMonitor(snapshot);
  const invalid = $('adbFields').querySelector('[aria-invalid="true"]');
  if (invalid) { invalid.focus(); return }
  request('connect', {ticket,host:$('host').value.trim(), adbPort:+$('adbPort').value});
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
    if (action === 'post' && !sent.telemetry && result.busyManual) {
      postedDraft = {...inputFrom(result), plain:sent.plain, draftRevision:result.draftRevision};
    }
  } else if (['preferences','manualOptions','configureTranslation','configureSplit'].includes(action) && edit && edit.revision === sent.revision) {
    edit.revision = result.revision;
    edit.seconds = result.seconds;
    edit.sound = result.sound;
  } else if (action === 'mute' && edit && edit.revision === snapshot.revision && sameInput(result, snapshot)) {
    edit.revision = result.revision;
  }
  // Rebase only across the phone's own first-page clear, successful final clear or exact restoration.
  // A genuine phone edit still requires the user to choose a draft.
  const firstPage = result.interruptible && result.pageRestoreRevision === result.revision;
  if (!postedDraft && firstPage && snapshot?.plain && result.revision === snapshot.revision + 1 &&
      result.draftRevision === snapshot.draftRevision + 1 && sameInput(result,{...snapshot,plain:''})) {
    postedDraft = {...inputFrom(snapshot), draftRevision:snapshot.draftRevision};
  }
  if (postedDraft) {
    const cleared = result.draftRevision === postedDraft.draftRevision + 1 &&
      sameInput(result,{...postedDraft,plain:''}) && (firstPage && result.revision === postedDraft.revision + 1 ||
        !result.busyManual && result.history.at(-1)?.id !== snapshot.history.at(-1)?.id);
    const restored = !result.busyManual && snapshot.interruptible && snapshot.pageRestoreRevision === snapshot.revision &&
      result.revision === snapshot.revision + 1 && result.draftRevision === snapshot.draftRevision + 1 &&
      sameInput(result,postedDraft);
    if (restored) cancelLiveEdit();
    if (edit && (cleared && edit.revision === postedDraft.revision || restored && edit.revision === snapshot.revision)) {
      edit.revision = result.revision;
      if (!composing && sameInput(edit, result)) { edit = null; cancelLiveEdit() }
    }
    if (!result.busyManual) postedDraft = null;
  }
}
function manualOptions(s) {
  return {revision:s.revision, ...destination(s), live:s.live, translate:s.translate, split:s.split};
}
// Consent is local to this visible tab and the exact destination / publicly visible languages.
function liveKey(s) {
  return JSON.stringify([s.address, s.port, s.split, s.translate, s.services.mt.serviceTicket, s.translate && s.translationLanguage,
    s.translate && s.showOriginal, s.translate && externalModel(s.offline,'mt')]);
}
function webLive(s) {
  return s.live && s.liveWeb && liveConsent?.key === liveKey(s) && page === 'text' && !document.hidden &&
    !s.telemetry && (!s.translate || s.translationReady && !serviceBlocked(s,'mt'));
}
function cancelLiveEdit() {
  clearTimeout(liveTimer);
  liveTimer = null;
  pendingLive = null;
}
function queueLiveEdit() {
  cancelLiveEdit();
  if (!edit || edit.telemetry || !webLive(snapshot) || edit.revision !== snapshot.revision) return;
  pendingLive = {plain:edit.plain};
  if (edit.plain) liveTimer = setTimeout(() => { liveTimer = null; flushLiveEdit() }, 160);
  else flushLiveEdit();
}
function flushLiveEdit() {
  if (!pendingLive || liveTimer || composing || !online || (activeRequest && activeRequest.action !== 'state')) return;
  const s = snapshot;
  if (s.busyManual || s.sending) return; // Final pages have priority over subsequent typing.
  // Compare against the acknowledged draft after earlier edits settle. This preserves
  // a real undo while excluding editor-mode changes and untouched phone drafts.
  const {plain} = pendingLive;
  cancelLiveEdit();
  if (!edit || edit.telemetry || plain !== edit.plain || plain === s.plain || edit.revision !== s.revision ||
      !webLive(s) || s.publishing || s.phoneComposing || editorError) return;
  const body = {...inputFrom(edit), ...destination(s), realtime:true, liveTicket:liveConsent.ticket, ...liveConsent.service};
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
  return t(s.showOriginal ? '{0}（含原文）' : '{0}（仅译文）', s.translationLabel);
}
async function applyManualOptions(next) {
  const visit = liveVisit;
  // A local switch from a monitoring template must reach the phone before manualOptions.
  // Saving an existing draft never marks it as a live keystroke.
  if (snapshot.telemetry || edit && next.live && !snapshot.live) {
    if (!await request('edit', currentInput(snapshot))) return;
    if (visit !== liveVisit || page !== 'text' || document.hidden || snapshot.telemetry) return;
    next.revision = snapshot.revision;
  }
  if (next.translate && serviceBlocked(snapshot,'mt')) return warn(serviceHint(snapshot));
  if (next.live) {
    const ticket = liveConsent?.ticket || Array.from(crypto.getRandomValues(new Uint8Array(16)),
      value => value.toString(16).padStart(2, '0')).join('');
    const service = next.translate ? textConsent(snapshot) : {};
    if (service.serviceTicket !== next.serviceTicket) return warn(t('目标、草稿或设置已变化，请重新确认。'));
    liveConsent = {ticket, service, epoch:snapshot.liveEpoch, key:liveKey({...snapshot, ...next})};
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
  if (next.translate && serviceBlocked(s,'mt')) return warn(serviceHint(snapshot));
  if (next.translate && !s.translationReady) return warn(s.offline.checkingModel ?
    t('手机正在试运行模型，请稍候。') : t('翻译尚未就绪，请检查翻译服务和模型。'));
  if (!next.live) return applyManualOptions(next);
  if (!s.address) return openTarget();
  const key = liveKey(s), wasLive = s.live;
  if (next.translate) Object.assign(next,textConsent(s));
  confirmAction(s.live ? t('更改实时显示设置？') : t('开启实时显示？'), t('发送至 {0}',addressOf(s)),
    t('在此页输入时会自动公开{0}。其他玩家可见，无法可靠撤回。切页或隐藏网页将停止实时显示。',
      next.translate ? translationName(s) : t('输入的原文')) +
      (next.serviceTicket ? '\n'+serviceUse(s,false,true) : '') +
      (next.split ? ' '+t('多页消息只实时显示末页，点击发送后才会逐页发送全文。') : ''), t('确认公开'), () => {
      if (page !== 'text' || document.hidden || snapshot.revision !== next.revision ||
          liveKey(snapshot) !== key || snapshot.live !== wasLive || (snapshot.live && !webLive(snapshot))) {
        return warn(t('目标、草稿或设置已变化，请重新确认。'));
      }
      cancelLiveEdit();
      applyManualOptions({...next, confirmed:true});
    }, true);
}
for (const id of ['live','translate','split']) $(id).onchange = () => toggleManual(id);

function currentInput(s) {
  return {...inputFrom(edit || s), telemetry:page === 'quest'};
}
function preview(s) {
  const input = currentInput(s);
  if (!input.telemetry) return input.plain;
  return input.template.replace(/\{([a-zA-Z]+)\}/g, (literal, key) =>
    Object.prototype.hasOwnProperty.call(s.values, key) ? s.values[key] : literal);
}
function problem(s, input, text, finalPost = false) {
  if (input.telemetry) {
    if (input.template.includes('{hr}') && s.heartBpm == null) return t('请连接心率设备，等待实时读数。');
    if (!s.connected && Object.keys(s.values).some(key => key !== 'hr' && input.template.includes('{'+key+'}')))
      return t('连接 Android 设备后即可发送性能数据。');
  }
  if (!text.trim()) return t('请输入要发送的文字。');
  if (text.includes('\0') || /[\ud800-\udfff]/u.test(text)) return t('文字中含无效字符，请重新输入。');
  const manualPost = finalPost && !input.telemetry;
  if (manualPost) {
    if (s.translate && serviceBlocked(s,'mt')) return serviceHint(s);
    if (s.translate && !s.translationReady) return s.offline.checkingModel ?
      t('手机正在试运行模型，请稍候。') : t('翻译尚未就绪，请检查翻译服务和模型。');
    if (s.translate || s.split) return ''; // The phone validates the final layout, not the source length.
  }
  const overLength = text.length > s.chatLimit;
  const overLines = text.split(/\r\n|\r|\n/).length > s.lineLimit;
  if (manualPost && (overLength || overLines)) return t('超出单页限制，请缩短消息或开启智能拆分。');
  if (overLength) return t('超出 {0} 个字符，请缩短内容。',text.length-s.chatLimit);
  if (overLines) return t('聊天框最多显示 {0} 行，请减少换行。',s.lineLimit);
  return '';
}
// Move the same controls between the editor and the preview; keep one set of handlers and locks.
function placeDelivery(manual) {
  const destination = $(manual ? 'manualDelivery' : 'panelDelivery');
  if ($('outbox').parentNode !== destination) destination.append($('outbox'));
  $('text').classList.toggle('manual', manual);
  $('dictate').hidden = $('sendManual').hidden = $('history').hidden = $('phraseBar').hidden = !manual;
  $('conversation').hidden = !manual;
  $('post').hidden = manual;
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
    copy.textContent = t('已复制');
  } catch { copy.textContent = t('请手动复制') }
  setTimeout(() => { copy.textContent = t('复制') }, 1500);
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
    const copy = button(t('复制'), () => copyMessage(message.text,text,copy));
    copy.className = 'quiet';
    item.append(copy, text);
    root.append(item);
  }
  root.scrollTop = root.scrollHeight;
}
function renderSettings(s) {
  set('settingsTarget',addressOf(s));
  set('modelSummary',s.downloading >= 0 ? t('正在下载 · {0}%',s.downloading) : size(s.componentDisk));
  const mode = key => s.offline[key+'Extension'] ? t('扩展中心') : s.offline[key+'Lan'] ? t('局域网模型') : s.offline[key+'Cloud'] ? t('在线服务') : t('本机模型');
  set('processingMode', t('语音识别')+' · '+mode('asr')+' / '+t('文字翻译')+' · '+mode('mt'));
  set('settingsTargetLanguage', externalModel(s.offline,'mt') ? mode('mt')+' · '+s.translationLabel : s.translationLabel);
  set('version',t('版本 {0}',s.version));
  const locked = s.sending || s.publishing || s.busyManual || s.phoneDictation, conflict = !!edit && edit.revision !== s.revision;
  $('delivery').disabled = locked || conflict;
  set('deliveryHint', locked ? t('发送结束后可以修改偏好。') : conflict ? t('请先解决草稿冲突。') : t('修改后自动同步到手机。'));
  set('phraseCount',t('已保存 {0} / {1} 条。在聊天页点常用语会直接发送。',s.phrases.length,s.phraseLimit));
  $('addPhrase').disabled = s.phrases.length >= s.phraseLimit;
  const key = JSON.stringify(s.phrases);
  if (key !== lastPhrases) {
    lastPhrases = key;
    $('savedPhrases').replaceChildren(...s.phrases.map(value => {
      const row = document.createElement('div'), text = document.createElement('span');
      row.className = 'line'; text.textContent = value; text.dir = 'auto';
      row.append(text,button(t('编辑'), () => editPhrase(value)));
      return row;
    }));
    $('phraseButtons').replaceChildren(...s.phrases.map(phrase => {
      const node = button(phrase, () => {
        if (!snapshot.address) return openTarget();
        if (snapshot.interruptible) cancelLiveEdit();
        request('phrase',{phrase,...destination(snapshot),revision:snapshot.revision});
      });
      node.title = phrase;
      return node;
    }));
    set('managePhrases', s.phrases.length ? t('管理常用语') : t('添加常用语'));
    if ($('phraseDialog').open) validatePhrase();
  }
  for (const node of $('phraseButtons').children) node.disabled = s.phoneDictation || s.publishing ||
    ((s.sending || s.busyManual) && !s.interruptible);
}
function editPhrase(value) {
  originalPhrase = value;
  $('phraseText').value = value || '';
  set('phraseTitle', value ? t('编辑常用语') : t('添加常用语'));
  $('removePhrase').hidden = !value;
  validatePhrase();
  $('phraseDialog').showModal();
  $('phraseText').focus();
}
function validatePhrase() {
  const value = $('phraseText').value.trim();
  const issue = originalPhrase && !snapshot.phrases.includes(originalPhrase) ? t('这条常用语已修改或删除。') :
    value !== originalPhrase && snapshot.phrases.includes(value) ? t('这条常用语已经保存。') :
    problem(snapshot, {telemetry:false}, value);
  $('savePhrase').disabled = !!issue;
  $('phraseIssue').classList.toggle('warn', !!value && !!issue);
  set('phraseIssue', value && issue || value.length+' / '+snapshot.chatLimit);
}
$('managePhrases').onclick = () => {
  if (!snapshot.phrases.length) return editPhrase(null);
  selectPage('settings');
  $('addPhrase').scrollIntoView({block:'center'});
};
$('firstPhrase').onclick = $('addPhrase').onclick = () => editPhrase(null);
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
  const cloud = serviceBlocked(s,'mt'), unavailable = cloud || !s.translationReady;
  const busy = locked || s.live && !owns;
  $('live').disabled = !s.live && (locked || s.voice.active || !!editorError || (s.translate && unavailable));
  $('split').disabled = busy || cloud && s.translate;
  $('translate').disabled = busy || !s.translate && unavailable;
  $('liveNote').classList.toggle('warn', s.live);
  set('liveNote', !s.live ? '' : owns ? t('网页输入实时公开至 {0} · 其他玩家可见',addressOf(s)) :
    t('{0}正在实时显示。本页不会自动公开输入，可关闭实时显示。',s.liveWeb ? t('其他网页') : t('手机')));
  set('translationInfo', cloud ? serviceHint(s) :
    !s.translationReady && s.offline.checkingModel ? t('手机正在试运行模型，请稍候。') :
    !s.translationReady ? t('离线翻译未就绪，请检查手机上的模型。') :
    s.translate ? [t('发送时翻译为{0}',translationName(s)), s.services.mt.serviceTicket && serviceUse(s,false,true)].filter(Boolean).join(' · ') : '');
  $('language').title = t('翻译设置')+' · '+translationName(s);
  $('splitHelp').hidden = !s.split;
  $('splitSeconds').value = s.splitSeconds;
  $('splitCycles').value = s.splitCycles;
  $('splitSeconds').disabled = $('splitCycles').disabled = $('split').disabled;
  set('splitSummary', t('{0} 秒',s.splitSeconds)+' · '+t('{0} 轮',s.splitCycles));
  set('splitNote', t('超过 {0} 个 UTF-16 单元或 {1} 行时，自动拆成带页码的消息。点发送后按顺序轮播，单页只发一次。实时显示只更新末页。发新消息或常用语会打断轮播。',s.chatLimit,s.lineLimit));
  const text = !edit && !composing && (s.live || s.translate || s.split || s.busyManual) ? s.livePreview : '';
  set('livePreview', text || '');
  $('manualPreview').hidden = !text;
}
function renderChat(s) {
  const input = currentInput(s), locked = s.publishing || s.sending || s.busyManual || s.phoneComposing || s.phoneDictation || s.microphone.dictating;
  const manual = page === 'text';
  // While pages are queued, the phone accepts a replacement plain message with unchanged settings.
  const canInterrupt = manual && s.interruptible && !s.publishing && !s.phoneComposing && !s.phoneDictation &&
    !s.telemetry && input.template === s.template && input.sound === s.sound && input.seconds === s.seconds;
  const editLocked = locked && !canInterrupt;
  const entering = manual && $('history').hidden;
  placeDelivery(manual);
  renderHistory(s.history);
  $('welcome').hidden = !!s.history.length;
  set('welcomeTitle', s.address ? t('从第一条消息开始') : t('发消息到 VRChat'));
  set('welcomeTip', !s.address ? t('先写好消息，再选中运行游戏的设备。') :
    matchMedia('(pointer:coarse)').matches ? t('点箭头发送消息，轻点常用语可直接发送。') :
    t('按 Ctrl 或 ⌘ + 回车发送，回车换行。'));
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
  editor.placeholder = input.telemetry ? t('点下方字段插入实时数据') : t('输入想说的话…');
  $('macros').hidden = !input.telemetry;
  $('manualCount').hidden = input.telemetry;
  $('firstPhrase').hidden = !manual || !!s.phrases.length;
  const lines = displayValue.split('\n').length;
  set('lines', t('{0} / {1} 行',lines,s.lineLimit));
  set('length', value.length+' / '+s.chatLimit);
  $('lines').classList.toggle('warn', !formatted && lines > s.lineLimit);
  $('length').classList.toggle('warn', !formatted && value.length > s.chatLimit);
  set('editorError', editorError);
  editor.setAttribute('aria-invalid', String(!!editorError || (!input.telemetry && !!value && !!issue)));
  set('editorLabel', input.telemetry ? t('编辑监控模板') : t('VRChat 聊天框'));
  $('editorControls').disabled = s.publishing || (s.sending && !s.busyManual);
  $('telemetry').disabled = $('monitor').disabled = composing;
  $('clear').disabled = editLocked || composing || (!value && !editorError);
  $('save').disabled = editLocked || composing || conflict || !edit || !!editorError || !!pendingLive || !!activeRequest?.background;
  $('conflict').hidden = !conflict;
  $('reload').disabled = $('keep').disabled = composing;
  $('syncInline').hidden = !edit || page !== 'quest' || questMode === 'telemetry';
  set('edited', conflict ? t('有编辑冲突') : composing ? t('输入法组字中') : !edit ? t('与手机同步') :
    pendingLive || activeRequest?.background ? t('正在同步到手机…') : t('未同步 · 发送时同步'));
  set('previewTitle', input.telemetry ? t('实时预览') : t('文字预览'));
  set('preview', text.trim() ? text : t('输入后在这里预览'));
  set('counter', text.length+' / '+s.chatLimit);
  $('counter').classList.toggle('warn', !formatted && text.length > s.chatLimit);
  if (document.activeElement !== $('seconds')) $('seconds').value = input.seconds;
  $('sound').checked = input.sound;
  $('sendActions').hidden = !s.address || s.publishing || s.busyManual;
  $('chooseTarget').hidden = !!s.address;
  $('mute').hidden = !s.publishing && !s.busyManual;
  const invalid = composing || !!issue || conflict || !!editorError;
  const blocked = locked || invalid;
  const singleOnly = !input.telemetry && (s.live || s.translate || !!problem(s,input,text));
  $('draft').disabled = !s.address || blocked || singleOnly;
  $('repeat').disabled = $('draft').disabled || s.voice.active;
  $('post').disabled = !s.address || blocked;
  $('dictate').disabled = !manual || locked || s.live || s.voice.active || composing || conflict || !!editorError;
  $('sendManual').disabled = !manual || editLocked || invalid;
  $('sendManual').setAttribute('aria-label', canInterrupt ? t('打断并发送') : t('发送消息'));
  $('sendManual').title = canInterrupt ? t('打断并发送 · Ctrl/⌘ + 回车') : t('发送消息 · Ctrl/⌘ + 回车');
  const help = s.microphone.dictating ? t('浏览器语音输入中…') : s.phoneDictation ? t('手机语音输入中，请稍后发送。') : !s.address ? t('设置目标后即可发送。') :
    manual ? t('发送和实时显示对其他玩家可见。') : t('草稿在游戏内确认。发送和广播对其他玩家可见。');
  const hint = manual && !value ? '' : issue;
  $('chatStatus').classList.toggle('warn', manual && !!hint);
  set('chatStatus', s.publishing ? s.output || t('正在开启广播…') : s.busyManual ? s.output || t('正在处理发送…') : s.sending ? t('正在发送…') :
    conflict ? t('手机上的文字已更改，请确认版本。') : (!edit && s.output) || hint || help);
}
function change(patch, typed = false) {
  if (!online || (snapshot.sending && !snapshot.busyManual) || snapshot.publishing) return;
  edit = Object.assign(currentInput(snapshot), patch);
  if (!activeRequest?.background && !postedDraft && !composing && edit.revision === snapshot.revision && sameInput(edit, snapshot)) edit = null;
  if (typed) queueLiveEdit();
  renderChat(snapshot);
}
function writeText(value, typed = false) {
  const input = currentInput(snapshot);
  const changed = value !== (input.telemetry ? input.template : input.plain).replace(/\r\n?/g, '\n');
  if (typed && !changed && !editorError) {
    change({}); // Composition cancellation or duplicate final input event, not a new public edit.
    return;
  }
  cancelLiveEdit();
  editorError = value.length > snapshot.editorLimit ? t('编辑框最多容纳 {0} 个字符，本次输入未写入。',snapshot.editorLimit) :
    value.includes('\0') || /[\ud800-\udfff]/u.test(value) ? t('文字中含无效字符，本次输入未写入。') : '';
  if (editorError) { renderChat(snapshot); return }
  change(input.telemetry ? {template:value} : {plain:value}, typed && changed && !input.telemetry);
}
function beginComposition() {
  if (composing || !snapshot) return;
  composing = true;
  edit ||= currentInput(snapshot); // Pin the base revision until the IME commits or cancels.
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
      page !== 'text') return;
  event.preventDefault();
  if (!event.repeat && !$('sendManual').disabled) sendChat('post');
};
$('clear').onclick = () => {
  writeText('');
  if (webLive(snapshot)) queueLiveEdit();
  $('editor').focus();
};
$('splitSeconds').onchange = $('splitCycles').onchange = () => request('configureSplit', {
  revision:snapshot.revision, seconds:+$('splitSeconds').value, cycles:+$('splitCycles').value
});
$('seconds').onchange = $('sound').onchange = () => request('preferences', {
  revision:snapshot.revision, seconds:+$('seconds').value, sound:$('sound').checked
});
$('reload').onclick = () => { cancelLiveEdit(); edit = null; editorError = ''; warn(''); renderChat(snapshot) };
$('keep').onclick = () => { cancelLiveEdit(); warn(''); change({revision:snapshot.revision}) };
$('save').onclick = () => request('edit', currentInput(snapshot));
function insertToken(key) {
  const editor = $('editor'), token = '{'+key+'}';
  if (editor.value.length - (editor.selectionEnd-editor.selectionStart) + token.length > snapshot.editorLimit) {
    return warn(t('模板已达长度上限，请缩短后再插入字段。'));
  }
  editor.setRangeText(token,editor.selectionStart,editor.selectionEnd,'end');
  editor.focus();
  writeText(editor.value);
}
function sendChat(mode) {
  const s = snapshot;
  if (composing) return;
  if (!s.address) return openTarget();
  const body = {...currentInput(s), ...destination(s)};
  if (mode === 'post') {
    cancelLiveEdit();
    if (!body.telemetry && s.translate && s.services.mt.serviceTicket) {
      Object.assign(body,textConsent(s));
      if (!webLive(s)) return confirmAction(t('翻译并发送？'),body.plain,
        serviceUse(s,false,true)+'\n'+t('发送至 {0}',addressOf(s))+' · '+translationName(s),
        t('确认公开'),() => request(mode,body));
    }
  }
  if (mode !== 'repeat') return request(mode,body);
  confirmAction(t('开启定时广播？'), preview(s),
    t('发送至 {0}，其他玩家可见。每 {1} 秒发送，锁屏和关闭网页后仍会继续。',addressOf(s),body.seconds),
    t('开启广播'), () => request(mode,body));
}
for (const id of ['draft','post','repeat']) $(id).onclick = () => sendChat(id);
$('sendManual').onclick = () => sendChat('post');
$('quickStop').onclick = () => {
  if (snapshot.microphone.captioning) stopCaptions();
  else $('mute').onclick();
};
$('mute').onclick = () => {
  cancelLiveEdit();
  if (snapshot.interruptible) return request('cancelPages', {ticket:snapshot.pageTicket});
  liveConsent = null;
  request('mute');
};

function updateLanguage() {
  const s = snapshot;
  const changed = languageRevision !== s.revision || edit && edit.revision !== s.revision;
  const busy = s.live || s.sending || s.publishing || s.phoneComposing || s.phoneDictation;
  const modified = $('manualLanguage').value !== s.translationLanguage || $('manualOriginal').checked !== s.showOriginal;
  $('languageFields').disabled = !!changed || busy || serviceBlocked(s,'mt');
  $('saveLanguage').disabled = $('languageFields').disabled || !modified;
  set('languageNote', serviceBlocked(s,'mt') ? serviceHint(s) :
    changed ? t('草稿或翻译设置已变化，请关闭后重新打开。') :
    busy ? t('请先完成输入并停止发送和实时显示。') :
    !s.translationReady && s.offline.checkingModel ? t('手机正在试运行模型，请稍候。') :
    !s.translationReady ? t('模型尚未就绪。可以先保存偏好，再安装文字翻译模型。') :
    t('保存后，在聊天页开启翻译。显示原文时，附近玩家也能看到你的原文。'));
}
$('language').onclick = $('settingsLanguage').onclick = () => {
  languageRevision = snapshot.revision;
  $('manualLanguage').value = snapshot.translationLanguage;
  $('manualOriginal').checked = snapshot.showOriginal;
  updateLanguage();
  syncPickers();
  $('languageDialog').showModal();
};
$('manualLanguage').onchange = $('manualOriginal').onchange = updateLanguage;
$('languageForm').onsubmit = event => {
  event.preventDefault();
  if ($('saveLanguage').disabled) return;
  $('languageDialog').close();
  request('configureTranslation', {revision:languageRevision, language:$('manualLanguage').value,
    showOriginal:$('manualOriginal').checked});
};

function captionChanges(patch) {
  const previous = snapshot.voice.preferences;
  request('captionPreferences', {previous, preferences:{...previous, ...patch}});
}
$('captionOriginal').onchange = () => captionChanges({original:$('captionOriginal').checked});
$('captionLabels').onchange = () => captionChanges({labels:$('captionLabels').checked});
$('followGameMic').onchange = event => {
  const previous = snapshot.voice.followGameMic, enabled = event.target.checked;
  event.target.checked = previous;
  if (!snapshot.voice.active && previous !== enabled) request('followGameMic', {previous, enabled});
};
function stopCaptions() {
  if (!browserVoice.stopCaptions()) request('stopCaptions',{ticket:snapshot.voice.ticket});
}
$('stopVoice').onclick = stopCaptions;
function captionPrivacyNote(offline) {
  if (offline.asrExtension || offline.mtExtension) return t('服务不可用，请检查账号、模型或局域网连接。');
  if (lanModel(offline)) return t('局域网任务会将语音片段或文字发给已确认的设备。网页不接收音频。') +
    (offline.asrCloud || offline.mtCloud ? ' ' + t('在线任务可能计费。') : '');
  const {asrCloud, mtCloud} = offline;
  if (!asrCloud && !mtCloud) return t('可在应用或浏览器中开启字幕。声音在应用所在设备离线处理。');
  const route = asrCloud && mtCloud ? t('在线识别和翻译会上传声音和文字。') :
    asrCloud ? t('在线识别会上传声音，翻译在手机上完成。') : t('识别在手机上完成，在线翻译只上传文字。');
  return route+' '+t('在线任务可能计费。');
}
function renderCaptions(s) {
  const {active, capturing, inputSilenced, caption, preferences, followGameMic, gameMic, onlineNotice} = s.voice;
  const {targets, original, labels} = preferences;
  const {asrCloud, mtCloud, asr, mt, checkingModel} = s.offline;
  const lan = lanModel(s.offline);
  const external = !canSetCaptions(s);
  const localVoice = s.microphone.allowed && s.microphone.asrLocal && s.microphone.mtLocal;
  const cloud = asrCloud || mtCloud || lan || s.offline.asrExtension || s.offline.mtExtension;
  const missing = !externalModel(s.offline,'asr') && !asr.ready || !externalModel(s.offline,'mt') && !mt.ready;
  const lost = s.offline.asrLan && !asr.ready || s.offline.mtLan && !mt.ready;
  set('voiceDevice', addressOf(s));
  const extension = s.offline.asrExtension || s.offline.mtExtension;
  set('voiceReady', checkingModel ? t('试运行中…') : lost ? t('已断开') :
    missing || localVoice && (!s.microphone.asrReady || !s.microphone.mtReady) ? t('待安装') :
    lan ? t('局域网模型') : extension ? t('扩展') : cloud ? t('在线服务') : t('已就绪'));
  set('captionPrivacy', external ? captionPrivacyNote(s.offline) :
    cloud ? serviceUse(s,true,true) : t('可在应用或浏览器中开启字幕。声音在应用所在设备离线处理。'));
  set('voicePhase', !active ? t('未开启') : inputSilenced ? t('等待麦克风') : capturing ? t('运行中') : t('启动中'));
  $('followGameMic').checked = !!followGameMic;
  $('followGameMic').disabled = active;
  const browser = s.microphone.captioning;
  set('micRule', followGameMic ? (browser ? t('浏览器持续收音。游戏静音或状态未知时不处理新语音。关麦前的最后一句仍会译完发出。') :
    t('手机持续收音。游戏静音或状态未知时不处理新语音。关麦前的最后一句仍会译完发出。')) :
    t('即使在 VRChat 中静音，字幕仍会发送给其他玩家。'));
  set('micState', !active ? t('选择字幕的麦克风') :
    inputSilenced ? t('系统已暂停麦克风输入') :
    !capturing ? (browser ? t('正在连接语音输入…') : t('正在启动手机麦克风…')) :
    !followGameMic ? (browser ? t('浏览器正在收音和翻译') : t('手机正在持续收音和翻译')) :
    gameMic === 'OPEN' ? t('游戏已开麦 · 正在识别') :
    gameMic === 'MUTED' ? t('游戏已静音 · 暂停接收新语音') : t('等待读取游戏麦克风状态'));
  $('onlineNotice').hidden = !active || !onlineNotice;
  set('onlineNotice', active && onlineNotice || '');
  set('voiceHint', !active && !s.address ? t('先选择运行 VRChat 的设备。') :
    active && inputSilenced ? t('麦克风恢复后，字幕会按当前设置继续公开发送。') :
    !active && checkingModel ? t('手机正在试运行模型，请稍候。') :
    !active && missing ? (cloud ? t('请在模型中心补齐离线模型。') : t('安装一种语音识别模型和文字翻译模型。')) :
    followGameMic && (!active || gameMic === 'WAITING') ? t('请在 VRChat 中开启 OSC 并确认已发现游戏设备。读不到状态时可尝试重开 OSC。') :
    active ? t('停止翻译后可更改开麦识别设置。') :
    !s.microphone.allowed ? t('请在 PocketOSC 的「网页控制」中打开「允许浏览器麦克风」。') :
    external ? serviceHint(s) :
    t('使用下方的浏览器麦克风，或在应用内开启本机收音。'));
  $('voiceHint').hidden = !$('voiceHint').textContent;
  $('voiceCard').dataset.state = !active ? 'OFF' : inputSilenced ? 'WAITING' : capturing ? 'ACTIVE' : 'STARTING';
  $('captionResult').hidden = !caption;
  set('captionText', caption);
  $('stopVoice').hidden = $('stopVoiceNote').hidden = !active;
  $('browserCaptions').hidden = active;
  $('captionPreferences').disabled = active || external;
  set('captionHelp', external ? serviceHint(s) :
    active ? t('停止翻译后可调整语言和格式。') : t('可多选，至少保留一种。设置会同步到手机。'));
  $('captionOriginal').checked = original;
  $('captionLabels').checked = labels;
  for (const node of $('captionLanguages').children) {
    const selected = targets.includes(node.dataset.code);
    pressed(node,selected);
    node.dataset.rank = selected && targets.length > 1 ? String(targets.indexOf(node.dataset.code)+1) : '';
    node.disabled = selected && targets.length === 1;
  }
  const order = $('languageOrder');
  const key = pocketLocale.language + ':' + targets.join(',');
  if (order.dataset.order !== key) {
    order.dataset.order = key;
    const names = Object.fromEntries(s.languages);
    const controls = targets.length < 2 ? [] : targets.slice(1).map(code =>
      button(t('置顶{0}',names[code]), () => captionChanges({targets:[code,...targets.filter(value => value !== code)]})));
    order.replaceChildren(...controls);
  }
}

function size(bytes) {
  if (bytes < 1024) return Math.max(0, bytes)+' B';
  if (bytes < 1048576) return Math.ceil(bytes/1024)+' KiB';
  return bytes >= 1073741824 ? (bytes/1073741824).toFixed(2)+' GiB' : (bytes/1048576).toFixed(1)+' MiB';
}
function initialize(s) {
  document.querySelector('.readout').replaceChildren();
  $('languageOrder').dataset.order = '';
  $('presets').replaceChildren(...s.presets.map(([id,title,template]) => {
    const node = button(title, () => writeText(template));
    node.id = id;
    return node;
  }));
  $('tokens').replaceChildren(...s.tokens.map(([key,title]) => {
    const node = button(title, () => insertToken(key));
    node.className = 'compact-action';
    return node;
  }));
  $('seconds').replaceChildren(...s.intervals.map(n => new Option(t('每 {0} 秒',n),n)));
  $('splitSeconds').replaceChildren(...s.splitIntervals.map(n => new Option(t('{0} 秒',n),n)));
  $('splitCycles').replaceChildren(...s.splitCycleRange.map(n => new Option(t('{0} 轮',n),n)));
  $('profiles').replaceChildren(...s.profiles.map((title,index) => button(title, () => request('smoothing',{index}))));
  const pendingLanguage = $('manualLanguage').value;
  $('manualLanguage').replaceChildren(...s.languages.map(([code,title]) => new Option(title,code)));
  if ($('languageDialog').open) $('manualLanguage').value = pendingLanguage;
  $('captionLanguages').replaceChildren(...s.languages.map(([code,title]) => {
    const node = button(title, () => {
      const targets = snapshot.voice.preferences.targets;
      captionChanges({targets:targets.includes(code) ? targets.filter(key => key !== code) : [...targets,code]});
    });
    node.dataset.code = code;
    return node;
  }));
  populateLibrary(s);
}
const modelDialog = $('modelsDialog'), modelModes = $('modelModes'), modelStack = $('modelStack');
const modelButtons = [...modelModes.querySelectorAll('[role=tab]')];
const modelPanels = modelButtons.map(tab => $(tab.getAttribute('aria-controls')));
const modelCards = new Map();
let modelVisit = 0;
function modelName(state) {
  // The QNN runtime is shown with the device, leaving the model name on a single line.
  return state.device === 'NPU' ? state.title.replace(/ · QNN HTP$/, '') : state.title;
}
function populateLibrary(s) {
  // Catalog data arrives once per language. Keep DOM, scroll, focus and open details through all status polls.
  const expanded = new Set([...modelCards].filter(([,node]) => node.querySelector('details').open).map(([id]) => id));
  modelCards.clear();
  function card(state, icon, description, notice = '') {
    const node = $('modelItem').content.firstElementChild.cloneNode(true);
    const title = node.querySelector('h4');
    title.id = 'componentName'+modelCards.size;
    title.textContent = modelName(state);
    title.title = state.title;
    node.dataset.component = state.id;
    node.setAttribute('aria-labelledby', title.id);
    const name = [title.id];
    const importNote = node.querySelector('.engineImport');
    importNote.id = 'importNote'+modelCards.size;
    if (state.backend) {
      const engine = node.querySelector('small');
      engine.id = 'modelEngine'+modelCards.size;
      name.push(engine.id);
      node.querySelector('.modelFiles').prepend(node.querySelector('.dependencies'));
      if (state.gguf) node.querySelector('.modelNotice').setAttribute('role','status');
    }
    for (const action of node.querySelectorAll('button, a, summary')) action.setAttribute('aria-describedby',name.join(' '));
    node.querySelector('.modelAction').setAttribute('aria-describedby',[...name,importNote.id].join(' '));
    node.querySelector('progress').setAttribute('aria-labelledby',title.id);
    node.querySelector('.modelDevices').setAttribute('aria-labelledby',title.id);
    for (const accelerator of node.querySelectorAll('[data-device=VULKAN],[data-device=HEXAGON]')) {
      accelerator.setAttribute('aria-describedby',name.join(' ')+' deviceGuide');
    }
    node.querySelector('use').setAttribute('href','#i-'+icon);
    node.querySelector('small').textContent = description;
    node.querySelector('.modelNotice').textContent = notice;
    node.querySelector('.less').textContent = t('收起明细');
    node.querySelector('details').open = expanded.has(state.id);
    node.querySelector('ul').replaceChildren(...s.componentFiles[state.id].map(([name,bytes]) => {
      const file = document.createElement('li');
      file.textContent = name+' · '+size(bytes);
      return file;
    }));
    const source = s.componentSources[state.id];
    if (source?.startsWith('https://')) {
      const link = node.querySelector('a');
      link.href = source;
      link.textContent = t('来源与许可');
      link.hidden = false;
    }
    if (state.id === 'face-holistic' || state.id === 'face-glr') {
      const controls = $('faceDevices').cloneNode(true);
      controls.removeAttribute('id');
      controls.hidden = true;
      node.querySelector('.modelRow').after(controls);
    }
    modelCards.set(state.id,node);
    return node;
  }
  $('models').replaceChildren(...s.downloads.map((state,i) => card(state,'pose',s.poseDescriptions[i],s.poseNotices[i])));
  $('runtimes').replaceChildren(...s.runtimes.map(state => state.id === s.offline.npuDownloadId ?
    card(state,'bolt',state.version,t('仅供 GGUF 的 NPU 加速使用。CPU、GPU 和 QNN 语音模型无需此扩展。')) :
    card(state,'library','v'+state.version.replace('-', ' · EP '))));
  // Sort only when loading the catalog. An arriving status must not move a button under a finger.
  const priority = state => !state.supported ? 2 : state.recommended ? 0 : 1;
  for (const speech of [true,false]) {
    const rows = s.offline.models.filter(model => (model.backend !== 'MT') === speech)
      .sort((a,b) => priority(a)-priority(b) || a.total-b.total);
    $(speech ? 'recognizers' : 'translators').replaceChildren(...rows.map(state =>
      card(state, !speech ? 'language' : state.device === 'NPU' ? 'bolt' : 'wave', '')));
  }
}
const modelTasks = ['asr','mt'];
function showModelTask(task) {
  for (const key of modelTasks) {
    pressed($(key+'Task'), key === task);
    $(key+'Choices').hidden = key !== task;
  }
  $('voiceModels').scrollTop = 0;
  if (modelDialog.open) {
    modelVisit++;
    set('modelError','');
    renderModels(snapshot);
  }
}
for (const key of modelTasks) $(key+'Task').onclick = () => showModelTask(key);
directionalSelection($('modelTasks'), modelTasks.map(key => $(key+'Task')));
directionalSelection(modelModes, modelButtons);
function openModels(kind, task = 'asr') {
  const index = modelButtons.findIndex(tab => tab.dataset.kind === kind);
  const opening = !modelDialog.open;
  if (index < 0 || !opening && kind === modelModes.dataset.mode) return;
  modelVisit++;
  set('modelError','');
  modelModes.dataset.mode = kind;
  // Commit selection immediately. The browser can reverse a transition without a timer or a stale completion.
  if (modelStack.contains(document.activeElement) || modelModes.contains(document.activeElement)) {
    modelButtons[index].focus({preventScroll:true});
  }
  modelButtons.forEach((tab,i) => {
    const selected = i === index;
    tab.setAttribute('aria-selected',String(selected));
    tab.tabIndex = selected ? 0 : -1;
    const panel = modelPanels[i];
    panel.dataset.side = i < index ? 'before' : 'after';
    panel.inert = !selected;
  });
  if (!opening) return;
  showModelTask(task);
  for (const details of modelStack.querySelectorAll('details[open]')) details.open = false;
  renderModels(snapshot);
  modelDialog.showModal();
  for (const panel of modelPanels) panel.scrollTop = 0;
  modelButtons[index].focus({preventScroll:true});
}
for (const tab of modelButtons) tab.onclick = () => openModels(tab.dataset.kind);

// A vertical gesture belongs solely to that category's native scroller. Capture only a deliberate horizontal swipe.
let modelSwipe;
modelStack.onpointerdown = event => {
  modelSwipe = event.isPrimary && event.pointerType === 'touch' && (window.visualViewport?.scale ?? 1) === 1
    ? {id:event.pointerId,x:event.clientX,y:event.clientY,visit:modelVisit} : null;
};
modelStack.onpointermove = event => {
  if (!modelSwipe || modelSwipe.id !== event.pointerId || modelSwipe.captured) return;
  const dx = Math.abs(event.clientX-modelSwipe.x), dy = Math.abs(event.clientY-modelSwipe.y);
  if (dy > 9 && dy >= dx) { modelSwipe = null; return }
  if (dx > 12 && dx > dy * 1.35) {
    modelStack.setPointerCapture(event.pointerId);
    modelSwipe.captured = true;
  }
};
modelStack.onpointercancel = () => { modelSwipe = null };
modelStack.onpointerup = event => {
  const swipe = modelSwipe;
  modelSwipe = null;
  if (!swipe?.captured || event.pointerId !== swipe.id || swipe.visit !== modelVisit) return;
  const dx = event.clientX-swipe.x;
  if (Math.abs(dx) < Math.min(64,modelStack.clientWidth*.2) || Math.abs(dx) <= Math.abs(event.clientY-swipe.y)) return;
  const current = modelButtons.findIndex(tab => tab.tabIndex === 0);
  const next = modelButtons[current-Math.sign(dx)];
  if (next) openModels(next.dataset.kind);
};

// Only the handle moves the entire sheet. Scrolling a list to its first item never dismisses it.
const modelGrip = $('modelGrip');
let gripDrag;
function resetGrip() {
  gripDrag = null;
  modelDialog.classList.remove('pulling');
  modelDialog.style.removeProperty('--pull');
}
modelGrip.onpointerdown = event => {
  if (!event.isPrimary || event.button !== 0) return;
  modelGrip.setPointerCapture(event.pointerId);
  gripDrag = {id:event.pointerId, y:event.clientY, time:event.timeStamp};
  modelDialog.classList.add('pulling');
};
modelGrip.onpointermove = event => {
  if (gripDrag?.id === event.pointerId && !reducedMotion.matches) {
    modelDialog.style.setProperty('--pull',Math.max(0,event.clientY-gripDrag.y)+'px');
  }
};
modelGrip.onpointerup = event => {
  if (gripDrag?.id !== event.pointerId) return;
  const dy = event.clientY-gripDrag.y;
  const dismiss = dy > 72 || dy > 20 && dy > (event.timeStamp-gripDrag.time)*.86;
  resetGrip();
  if (dismiss) modelDialog.close();
};
modelGrip.onlostpointercapture = modelGrip.onpointercancel = resetGrip;
modelDialog.onclose = () => {
  if (modelDialog.open) return;
  modelVisit++;
  modelSwipe = null;
  resetGrip();
};
for (const button of document.querySelectorAll('[data-models]')) {
  button.onclick = () => openModels(button.dataset.models, button.dataset.task);
}
$('modelHub').onclick = () => openModels(page === 'tracking' ? 'pose' : 'voice');
for (const key of modelTasks) {
  const speech = key === 'asr';
  function selection() {
    const s = snapshot.offline;
    return {speech, previous:s[key].automatic, model:speech ? s.backend : s.textModel};
  }
  $(key+'Warm').onclick = () => request('warmModel', selection());
  $(key+'Auto').onchange = event => {
    const s = snapshot.offline, before = selection(), enabled = event.target.checked;
    event.target.checked = before.previous;
    if (s.allowed && !s.blocked && !externalModel(s,key) && before.previous !== enabled)
      request('autoWarm', {...before, enabled});
  };
}
$('pauseAllModels').onclick = () => request('pauseAllModels');
$('captionPack').onclick = () => reviewDownload({captionPack:snapshot.offline.captionPack});
// Sizes next to individual runtimes describe installed files. The ZIP and the
// download quote have separate sizes, and shared dependencies count once.
function runtimeList(s, ids) {
  return [...s.runtimes, ...s.downloads].filter(row => ids.includes(row.id)).map(row => {
    const bytes = s.componentFiles[row.id].reduce((total,[,count]) => total+count,0);
    return row.title+' ('+size(bytes)+')';
  }).join(' · ');
}
function confirmComponent(action, key, title, preview, info, label, plan) {
  const data = plan ? {...key,plan} : key;
  confirmAction(title,preview,info,label,() => request(action,data),action !== 'download');
  modelConfirmation = {action,key,plan};
}
// A phone-side change can invalidate a dialog while it is open. Never leave a
// destructive button available after the corresponding card has lost its action.
function checkComponentDialog(s, components) {
  if (!modelConfirmation || !$('confirm').open) return;
  const {action,key,plan} = modelConfirmation;
  const row = key.runtime ? s.runtimes.find(r => r.id === key.runtime) :
    key.offline ? s.offline.models.find(r => r.id === key.offline) : s.downloads[key.index];
  const denied = !s.offline.allowed && (key.offline || key.captionPack || row?.inferenceRuntime);
  const changed = key.captionPack ? JSON.stringify(key.captionPack) !== JSON.stringify(s.offline.captionPack) :
    !row || (action === 'remove' ? !row.removable ||
      (key.offline ? !row.removeTicket || row.removeTicket !== key.removeTicket : row.selected || s.cameraOpen && key.index === s.model) :
      action === 'cancel' ? !row.canPause : !['MISSING','FAILED'].includes(row.phase));
  const stalePlan = plan && components.some(item => Object.hasOwn(plan,item.id) &&
    (item.installed || item.ownBytes < plan[item.id]));
  if (!denied && !changed && !stalePlan) return;
  $('accept').onclick = null;
  $('confirm').close();
  set('modelError', denied ? t('请在应用的网页控制中允许管理模型和扩展。') :
    t('组件正在使用或状态已变化，请刷新后重试。'));
  $('modelNotices').scrollTop = $('modelNotices').scrollHeight;
}
function renderEngineGuide(s) {
  const {offline,engineArchive} = s;
  const packImports = offline.models.filter(row => offline.captionPack.includes(row.id)).flatMap(row => row.imports || []);
  const needsFile = packImports.length > 0;
  $('captionPack').hidden = !offline.allowed || !offline.captionPack.length || needsFile;
  $('captionPack').disabled = $('captionPack').hidden;
  const translating = !$('mtChoices').hidden;
  const taskImports = offline.models.some(row => row.supported && row.imports?.length &&
    (row.backend === 'MT') === translating);
  const guide = engineArchive ? [
    t('请在手机的模型中心导入与当前版本匹配的运行库 ZIP。'),
    engineArchive.name+' · '+size(engineArchive.bytes),
  ].join('\n') : '';
  set('voiceEngineGuide', guide && (needsFile || taskImports) ? guide+'\n'+(needsFile ?
    t('字幕还需导入 {0}',runtimeList(s,packImports)) : t('手动发送文字无需安装运行库。')) : '');
  set('sharedEngineGuide', guide && s.runtimes.some(row => row.imports?.length) ? guide :
    !offline.allowed && s.runtimes.some(row => row.inferenceRuntime && !row.installed) ?
      t('请在手机「网页控制」中授权管理模型。') : '');
}
async function reviewDownload(key, hint = '') {
  const visit = modelVisit;
  const quote = await request('estimate', key);
  if (!quote || document.hidden || !modelDialog.open || visit !== modelVisit) return;
  const storage = t('安装需预留 {0}，手机可用 {1}。',size(quote.required),size(quote.free));
  const note = quote.sufficient ?
    t('手机会从原始来源下载并校验组件。建议使用 Wi-Fi，移动网络可能产生流量费用。') :
    t('手机存储空间不足，请清理后重试。');
  const extra = quote.dependencies ?? quote.runtimes;
  const dependencies = extra?.length ? t('还将安装 {0}。',runtimeList(snapshot,extra))+' ' : '';
  const license = quote.qnnLicense &&
    t('QNN 2.53.0 适用 Qualcomm AI Stack License。请先在手机「设置 → 关于 PocketOSC → 开源许可与模型来源」阅读条款，同意后再下载。');
  confirmComponent('download',key,t('下载 {0}？',quote.title),t('还需下载 {0}',size(quote.download)),
    [dependencies + storage, note, license, hint].filter(Boolean).join(' '), t('下载'),quote.plan);
  $('accept').disabled = !quote.sufficient;
}
// The optional GGUF accelerator is shared by speech and translation. QNN has its own runtime.
function ggufExtension(s) {
  const {npuSupported,npuReady,npuDownloadId} = s.offline;
  if (!npuSupported || !npuDownloadId) return;
  const row = s.runtimes.find(item => item.id === npuDownloadId);
  if (!row) return;
  const available = row.phase === 'MISSING' || row.phase === 'FAILED';
  const percent = Math.min(100, Math.floor(100*row.bytes/Math.max(1,row.total)));
  const status = npuReady ? t('已就绪') :
    row.phase === 'CHECKING' || row.phase === 'VERIFYING' ? t('校验中…') :
    row.phase === 'REMOVING' ? t('移除中…') : row.phase === 'UNSUPPORTED' ? t('不可用') :
    row.phase === 'PAUSING' ? t('暂停中…') : t('正在下载 · {0}%',percent);
  const title = available ? t('下载 NPU 扩展（{0}）', size(row.total-row.bytes)) : 'NPU · Hexagon · '+status;
  return {id:row.id, title, available, error:row.error};
}
function renderModels(s) {
  const warmStates = {COLD:t('未预热'), LOADING:t('载入中…'), WARMING:t('预热中…'), READY:t('已预热'), FAILED:t('预热失败')};
  const offline = s.offline;
  for (const key of modelTasks) {
    const engine = offline[key], lan = offline[key+'Lan'], cloud = externalModel(offline,key), speech = key === 'asr';
    const current = offline.models.find(model => speech ? model.backend === offline.backend : model.id === offline.textModel);
    set(key+'Status', lan ? t('局域网模型') : cloud ? (offline[key+'Extension'] ? t('扩展') : t('在线服务')) : current ? modelName(current) : engine.label);
    const phase = engine.ready ? warmStates[engine.state] : offline.checkingModel ? '' : t('模型未就绪');
    set(key+'State', lan ? (engine.ready ? t('已就绪') : t('已断开')) : cloud ? engine.label : [engine.label, phase,
      engine.automatic && t('自动预热')].filter(Boolean).join(' · '));
    set(key+'Hint', cloud ? (serviceBlocked(s,key) ? serviceHint(s) : serviceDisclosure(s.services[key],speech)) :
      !speech ? t('聊天和字幕共用翻译模型。默认选用 Q4，内存有限时可选 Q3。') :
      offline.lowMemory ? t('手机内存有限，建议使用推荐的轻量模型。') :
      t('语音输入只需识别，字幕还需翻译。'));
    const warm = $(key+'Warm');
    const auto = $(key+'Auto');
    auto.checked = !cloud && engine.automatic;
    auto.parentElement.hidden = cloud;
    auto.disabled = cloud || !offline.allowed || offline.blocked || !!offline.checkingModel;
    set(key+'Warm', engine.state === 'FAILED' ? t('重试') : t('预热'));
    warm.hidden = cloud;
    warm.disabled = auto.disabled || !s.foreground || !engine.canWarm;
  }
  const onlineTask = externalModel(offline, $('asrChoices').hidden ? 'mt' : 'asr');
  $('autoWarmHint').hidden = onlineTask;
  set('modelPermission', !offline.allowed ? t('请在手机「网页控制」中授权管理模型。') : onlineTask ? '' :
    offline.checkingModel ? t('手机正在试运行模型，请稍候。') :
    offline.blocked ? t('请先结束使用中的任务，再切换或预热模型。') :
    !s.foreground ? t('手动预热时，请将手机应用切到前台。') : '');
  const devices = ['CPU', offline.gpuSupported && 'GPU (Vulkan)', offline.npuSupported && 'NPU (Hexagon)'].filter(Boolean);
  const guide = devices.length === 1 ? t('这台手机上的 GGUF 模型使用 CPU。') :
    t('{0} 共用一份 GGUF 文件。手机会用内置样例检查加速是否可用。',devices.join(' / '));
  const extension = ggufExtension(s);
  set('deviceGuide', [guide, extension?.title, extension?.error,
    !$('asrChoices').hidden && t('QNN 语音模型需单独下载，仅适用于已适配的芯片。')].filter(Boolean).join(' '));
  renderEngineGuide(s);
  $('packReady').hidden = externalModel(offline,'asr') || externalModel(offline,'mt') || !offline.asr.ready || !offline.mt.ready;
  set('poseIntro', s.active ? t('请先停止追踪，再切换模型。') : '');
  $('models').classList.toggle('faceFirst',s.faceMode);
  set('runtimeTitle',t('共享运行库')+' · '+s.runtimes.filter(r => r.phase === 'READY').length+'/'+s.runtimes.length);
  const components = [...offline.models,...s.downloads,...s.runtimes];
  checkComponentDialog(s,components);
  const checking = components.some(state => state.phase === 'CHECKING');
  set('componentDisk',t('手机占用 {0}',size(s.componentDisk))+(checking ? ' · '+t('校验中') : ''));
  $('componentDisk').title = t('手机组件共占用 {0}。共享运行库只计一次。',size(s.componentDisk));
  set('modelBackground',s.backgroundLimited ? t('系统限制了后台下载，请保持应用在前台。') : '');
  const pausable = offline.allowed && components.some(state => state.canPause);
  $('pauseAllModels').hidden = $('pauseAllModels').disabled = !pausable;
  $('modelTransfer').hidden = s.downloading < 0 && !pausable;
  const progress = $('modelTransfer').querySelector('progress');
  if (s.downloading >= 0) progress.value = s.downloading;
  else progress.removeAttribute('value');
  set('transferLabel',s.downloading >= 0 ? t('正在下载 · {0}%',s.downloading) : t('下载中…'));
  s.offline.models.forEach((state,i) => renderComponent(s,state,i,'voice',extension));
  s.downloads.forEach((state,i) => renderComponent(s,state,i,'pose'));
  s.runtimes.forEach((state,i) => renderComponent(s,state,i,'runtime'));
}
function renderComponent(s, state, index, kind, extension) {
  const runtime = kind === 'runtime', offline = kind === 'voice', pose = kind === 'pose';
  const node = modelCards.get(state.id);
  const primary = node.querySelector('.modelAction'), remove = node.querySelector('.remove');
  const bar = node.querySelector('progress'), cancel = node.querySelector('.cancelTransfer');
  function label(element, text) {
    const field = typeof element === 'string' ? node.querySelector(element) : element;
    if (field.textContent !== text) field.textContent = text;
  }
  const ready = state.phase === 'READY';
  const selectable = pose || offline;
  const cloud = offline && (state.backend === 'MT' ? externalModel(s.offline,'mt') : externalModel(s.offline,'asr'));
  const supported = state.phase !== 'UNSUPPORTED' && (!offline || state.supported);
  const selected = ready && supported && (pose ? s.model === index : !cloud && !!state.selected);
  const granted = !(offline || state.inferenceRuntime) || s.offline.allowed;
  const canSelect = granted && ready && supported && selectable && !(pose && s.active) && !cloud &&
    !(offline && (s.offline.blocked || s.offline.checkingModel));
  const editable = supported && (state.phase === 'MISSING' || state.phase === 'FAILED');
  const needsFile = editable && !!state.imports?.length;
  label('.engineImport',needsFile ? t('需导入 {0}',runtimeList(s,state.imports)) : '');
  const percent = Math.min(100,Math.floor(100*state.bytes/Math.max(1,state.total)));
  const key = runtime ? {runtime:state.id} : offline ? {offline:state.id} : {index};
  // Queue progress includes local ZIP slices. Do not count those bytes as data usage.
  const imported = needsFile ? s.runtimes.filter(row => state.imports.includes(row.id))
    .reduce((sum,row) => sum+row.total-row.bytes,0) : 0;
  const networkBytes = Math.max(0,state.total-state.bytes-imported);
  const remaining = size(networkBytes);
  const used = pose && s.cameraOpen && (selected || (state.id === 'face-holistic' && s.faceMode && s.enhancedFace));
  const faceDevices = node.querySelector('.faceDevices');
  if (faceDevices) {
    faceDevices.hidden = !selected;
    if (selected) renderFaceDevices(s,faceDevices);
  }
  const recommended = offline && state.recommended && supported;
  if (offline) {
    const devices = node.querySelector('.modelDevices');
    const checking = state.id === s.offline.checkingModel;
    const failed = !checking && !cloud && ready && state.id === s.offline.failedModel;
    devices.hidden = !state.gguf || !ready || !supported || !(s.offline.gpuSupported || s.offline.npuSupported);
    devices.setAttribute('aria-busy', String(checking));
    label('.modelNotice', checking ? t('正在用内置样例测试加速，通过后自动切换。') :
      failed ? t('加速测试未通过，已保留原来的运行方式。') : '');
    node.querySelector('.modelNotice').classList.toggle('warn',failed);
    primary.hidden = !devices.hidden;
    const caption = state.device === 'NPU' ? 'NPU · QNN HTP' : state.engine;
    label('small',state.experimental ? caption+' · '+t('实验性') : caption);
    node.classList.toggle('recommended',recommended);
    for (const option of devices.children) {
      const device = option.dataset.device, current = selected && state.device === device;
      const needsExtension = device === 'HEXAGON' && !s.offline.npuReady;
      if (device === 'HEXAGON') {
        option.classList.toggle('needDownload',!!(needsExtension && extension?.available));
        option.title = extension?.title || 'NPU · Hexagon';
        option.setAttribute('aria-label',option.title);
      }
      pressed(option,current && !needsExtension);
      option.hidden = device === 'VULKAN' && !s.offline.gpuSupported || device === 'HEXAGON' && !s.offline.npuSupported;
      option.disabled = devices.hidden || option.hidden || !canSelect || (needsExtension ? !extension?.available : current);
      option.onclick = needsExtension ? () => reviewDownload({runtime:extension.id},
        t('安装后再次选择 NPU 即可试用，当前设置保持不变。')) : () => request('selectModel',{...key,device});
    }
  }
  const names = {CHECKING:t('校验中…'), READY:selected ? t('已选用') : !selectable ? t('已安装') : t('使用'), PAUSING:t('暂停中…'),
    REMOVING:t('移除中…'), UNSUPPORTED:t('不可用'), VERIFYING:t('校验中…'), FAILED:t('重试'),
    MISSING:state.resumable ? t('继续') : state.installed ? t('补齐') : t('下载')};
  label(primary,needsFile ? t('手机导入') : state.canPause ? t('暂停') : !supported ? t('不可用') : names[state.phase] || t('下载中…'));
  node.classList.toggle('current',selected);
  primary.classList.toggle('selected',ready && (!selectable || selected));
  primary.classList.toggle('primary',editable || ready && selectable && supported && !selected);
  primary.classList.toggle('pausable',state.canPause);
  primary.disabled = primary.hidden || needsFile || !granted || !(editable || state.canPause || canSelect && !selected);
  primary.onclick = () => {
    if (ready && offline) return request('selectModel', {...key,device:state.device});
    if (editable) return reviewDownload(key);
    request(ready ? 'model' : 'pause',key);
  };
  bar.hidden = ready || !supported || needsFile || (editable && !state.resumable) || ['CHECKING','REMOVING','UNSUPPORTED'].includes(state.phase);
  bar.value = percent;
  let transfer = editable && networkBytes > 0 ? t('还需下载 {0}',remaining) : '';
  if (!bar.hidden) {
    const speed = state.speed < 1048576 ? Math.round(state.speed/1024)+' KiB/s' : size(state.speed)+'/s';
    transfer = [state.phase === 'VERIFYING' ? t('校验中') : state.phase === 'MISSING' ? t('已暂停') : state.detail,
      percent+'%', t('剩余 {0}',remaining), state.speed && state.phase === 'DOWNLOADING' ? speed : ''].filter(Boolean).join(' · ');
  }
  const compactTransfer = offline && editable && bar.hidden && !state.disk && !!transfer;
  label('.transfer',compactTransfer ? '' : transfer);
  label('.dependencies',!ready && state.dependencies ? t('依赖  {0}',state.dependencies) : '');
  label('.dependents',state.requiredBy ? t('依赖方  {0}',state.requiredBy) : '');
  label('.modelProblem',state.removeFailed ? t('移除失败，请检查模型占用状态。') : state.removing ? t('移除中…') : state.error);
  label('.more',compactTransfer ? transfer : state.disk ? t('本地 {0}',size(state.disk)) : t('文件明细'));
  label('.inUse',used ? t('相机使用中') : recommended ? t('推荐') : '');
  remove.hidden = offline && !state.removeTicket || !granted || used || runtime && selected || !state.removable || state.canPause;
  label(remove,state.installed ? t('移除') : t('清除进度'));
  remove.onclick = () => confirmComponent('remove',offline ? {...key,removeTicket:state.removeTicket} : key,
    t('移除 {0}？',state.title), '',
    state.inferenceRuntime && state.id !== s.offline.npuDownloadId && s.engineArchive ?
      t('将清除 {0}。再次使用前，请在手机上重新导入配套 ZIP。',size(state.disk)) :
      t('将清除手机上 {0} 的本地文件。需要时可重新下载。',size(state.disk)),
    t('移除'));
  cancel.hidden = !granted || !state.canPause;
  label(cancel,t('取消下载'));
  cancel.onclick = () => confirmComponent('cancel',key,t('取消下载 {0}？',state.title), '',
    t('清除未完成的进度，保留已安装和其他任务正在下载的组件。'), t('取消下载'));
}
const faceSettings = ['nativeFace','expressions','hands','upper'];
const facePreferences = s => Object.fromEntries(faceSettings.map(key => [key,s[key]]));
const trackersDialog = $('trackersDialog');
let editingTrackers;
function openTrackers() {
  const s = snapshot;
  if (s.active || s.faceMode || trackersDialog.open) return;
  editingTrackers = {previousPoints:s.points, previousCustom:s.customMask, mask:s.customMask};
  $('trackerSwitches').replaceChildren(...s.names.map((name,i) => {
    const label = document.createElement('label'), input = document.createElement('input');
    label.className = 'switch line';
    input.type = 'checkbox';
    input.setAttribute('role','switch');
    const bit = 1 << i;
    input.checked = !!(editingTrackers.mask & bit);
    input.onchange = () => {
      editingTrackers.mask = input.checked ? editingTrackers.mask | bit : editingTrackers.mask & ~bit;
      $('saveTrackers').disabled = !editingTrackers.mask;
    };
    label.append((i+1)+' · '+name,input,document.createElement('span'));
    return label;
  }));
  $('saveTrackers').disabled = false;
  trackersDialog.showModal();
}
$('editPoints').onclick = openTrackers;
$('cancelTrackers').onclick = $('dismissTrackers').onclick = () => trackersDialog.close();
$('saveTrackers').onclick = () => {
  if (editingTrackers.mask && !snapshot.active && !snapshot.faceMode) {
    trackersDialog.close();
    request('points',{points:0,...editingTrackers});
  }
};
function faceSelectionLocked(s) {
  return s.active || s.benchmarkRunning || s.neutral === 'SAMPLING';
}
function renderFaceDevices(s, controls) {
  const runtime = s.runtimes.find(item => item.id === 'qnn');
  for (const row of controls.children) {
    const model = row.dataset.model, detail = model === 'face-glr';
    row.hidden = detail && !s.enhancedFace;
    const previous = detail ? s.glrDevice : s.holisticDevice;
    for (const option of row.querySelectorAll('[data-device]')) {
      const device = option.dataset.device;
      const missing = device === 'NPU' && !s.glrNpuReady;
      option.hidden = device === 'NPU' && !s.glrNpu;
      const install = missing && (runtime?.phase === 'MISSING' || runtime?.phase === 'FAILED');
      pressed(option, !missing && previous === device);
      option.classList.toggle('needDownload',!!install);
      option.disabled = row.hidden || option.hidden || faceSelectionLocked(s) ||
        (missing ? !install || runtime.inferenceRuntime && !s.offline.allowed : previous === device);
      if (device === 'NPU') {
        const title = install ? t('下载 NPU 扩展（{0}）',size(runtime.total-runtime.bytes)) : 'NPU · QNN HTP';
        option.title = title;
        option.setAttribute('aria-label',title);
      }
      option.onclick = missing ? () => {
        openModels('pose');
        reviewDownload({runtime:'qnn'},t('安装后再次选择 NPU 即可试用，当前设置保持不变。'));
      } : () => request('faceDevice',{faceMode:true,enhancedFace:s.enhancedFace,model,device,previous});
    }
  }
}
function renderTracking(s) {
  const needsNpu = s.faceMode && s.enhancedFace && s.glrDevice === 'NPU' && !s.glrNpuReady;
  const available = s.downloads[s.model].phase === 'READY' && !needsNpu;
  const cameraSupported = s.cameraSupported !== false;
  const face = !!s.faceMode;
  if (trackersDialog.open && (face || s.active || editingTrackers.previousCustom !== s.customMask ||
      editingTrackers.previousPoints !== s.points)) trackersDialog.close();
  $('trackingModes').dataset.mode = face ? '1' : '0';
  pressed($('bodyMode'),!face);
  pressed($('faceMode'),face);
  $('bodyMode').disabled = $('faceMode').disabled = s.active;
  $('skeleton').dataset.camera = String(s.cameraOpen);
  $('skeleton').dataset.face = String(face);
  $('bodyArt').toggleAttribute('hidden',face);
  $('faceArt').toggleAttribute('hidden',!face);
  const selection = s.selectedMask;
  for (const node of document.querySelectorAll('#bodyArt [data-tracker]'))
    node.style.opacity = selection & (1 << (+node.dataset.tracker-1)) ? '1' : '0';
  $('faceFields').hidden = !face;
  $('faceProfiles').dataset.mode = s.enhancedFace ? '1' : '0';
  pressed($('basicFace'),!s.enhancedFace);
  pressed($('enhancedFace'),!!s.enhancedFace);
  $('basicFace').disabled = $('enhancedFace').disabled = faceSelectionLocked(s);
  if (face) renderFaceDevices(s,$('faceDevices'));
  $('faceLevels').hidden = !s.cameraOpen;
  $('avatarFace').hidden = !face || !s.active || !s.nativeFace || typeof s.avatarFace !== 'boolean';
  set('avatarFace',$('avatarFace').hidden ? '' : s.avatarFace ? t('当前角色已启用原生面捕。') :
    t('当前角色未开启原生面捕。请换用已适配的角色，或试用 VRCFT v2 兼容选项。'));
  $('bodyFields').hidden = face;
  $('editPoints').hidden = face || s.points !== 0;
  $('editPoints').disabled = s.active;
  $('trackingTitle').hidden = s.cameraOpen;
  $('status').classList.toggle('active', s.cameraOpen);
  set('status',face && !s.cameraOpen ? '' : s.status || (s.cameraOpen ? t('身体追踪') : ''));
  set('stats',s.stats);
  set('direction',s.width ? (s.width > s.heightPx ? t('横屏') : t('竖屏'))+(s.front ? ' · '+t('镜像') : '') : '');
  const framing = face ? '' :
    t('先让全身从头到脚入镜。根据空间调整拍摄角度，也可尝试高位俯拍或广角镜头。');
  const remote = face ? t('请使用带摄像头的手机。') : t('请用能拍到全身的手机运行身体追踪，再打开手机的网页控制。');
  set('hint',s.cameraOpen ? framing : !cameraSupported ? remote : !available ?
    (face ? '' : t('在姿态模型中选择并下载一个模型')) :
    !s.foreground ? t('请将手机上的 PocketOSC 切到前台') : !s.cameraAllowed ? t('首次使用请在手机上打开相机并授权') : framing);
  $('camera').hidden = s.cameraOpen || !cameraSupported || !s.foreground || !available || !s.cameraAllowed;
  $('closeCamera').hidden = !s.cameraOpen;
  $('chooseModel').hidden = s.cameraOpen || available || !cameraSupported;
  set('chooseModel',needsNpu ? t('模型中心') : face ? t('下载面部捕捉模型') : t('选择姿态模型'));
  set('trackingModelName',face ? t('面部捕捉模型') : t('姿态模型'));
  set('currentModel',available ? s.models[s.model] : t('尚未选择'));
  $('actions').hidden = !s.cameraOpen;
  $('meter').hidden = face || !s.active;
  $('meter').value = s.progress;
  $('start').hidden = s.active;
  set('start',face ? (s.address ? t('开始并发送 OSC') : t('开始捕捉')) :
    (s.address ? t('校准并发送 OSC') : t('开始本机校准')));
  $('stop').hidden = !s.active;
  $('restart').hidden = face || !s.active;
  $('height').disabled = $('points').disabled = face || s.active;
  if (!heightDirty && document.activeElement !== $('height')) $('height').value = s.height;
  $('heightActions').hidden = face || s.active || (!heightDirty && !(s.cameraOpen && !validHeight()));
  set('heightTip',validHeight() ? t('开始校准时自动保存') : t('身高应在 50 到 300 厘米之间。'));
  $('saveHeight').disabled = !validHeight();
  const sampling = face && s.neutral === 'SAMPLING', centered = face && s.neutral === 'READY';
  $('start').disabled = !s.ready || sampling || (!face && !validHeight());
  $('neutralControls').hidden = !face || !s.cameraOpen || s.active;
  $('neutralProgress').hidden = !sampling;
  $('neutralProgress').value = s.neutralProgress;
  set('neutralTip',sampling ? t('目视屏幕中央，放松表情并保持不动。') :
    centered ? t('已校准正视位置，关闭或切换镜头后清除。') :
    s.neutral === 'RETRY' ? t('未校准。请睁眼、自然闭嘴，面向屏幕再试。') : '');
  set('faceNeutral',sampling ? t('取消校准') : centered ? t('清除校准') : t('校准正视'));
  $('faceNeutral').disabled = !sampling && !centered && (!s.ready || !(s.faceVisible & 1));
  for (const label of document.querySelectorAll('#faceLevels [data-group]'))
    label.hidden = !s[label.dataset.group];
  if (document.activeElement !== $('points')) $('points').value = s.points;
  $('lens').disabled = !s.cameraOpen || s.lenses.length < 2;
  options($('lens'),$('lens').disabled ? [t('自动选镜')] : s.lenses,$('lens').disabled ? 0 : s.lens);
  [...$('profiles').children].forEach((node,i) => pressed(node,i === s.smoothing));
  set('trackingNote',face ? '' :
    (s.approximate ? t('焦距使用估计值。') : '')+t('移动手机、调整角度或切换镜头、模型后需重新校准。应用切到后台后，相机和追踪会停止。'));
  $('profiles').dataset.mode = s.smoothing;
  for (const id of faceSettings) {
    $(id).disabled = s.active;
    $(id).checked = s[id];
  }
  document.querySelectorAll('#faceLevels progress').forEach((meter,i) => meter.value = s.faceMeters[i] ?? 0);
  const points = document.querySelector('.readout');
  const names = face ? [t('脸部'),t('左手'),t('右手'),t('上身')] : s.names;
  const mask = face ? 15 : selection, live = face ? s.faceVisible : s.mask;
  const ids = names.map((_,i) => i).filter(i => mask & (1<<i));
  set('selectedPoints',ids.map(i => names[i]).join(' · '));
  if (points.children.length !== ids.length) points.replaceChildren(...ids.map(() => {
    const node = document.createElement('span');
    node.setAttribute('role','img');
    return node;
  }));
  [...points.children].forEach((node,i) => {
    const id = ids[i], on = !!(live & (1<<id));
    if (node.textContent !== names[id]) node.textContent = names[id];
    node.classList.toggle('ok',on);
    node.setAttribute('aria-label', node.textContent+' · '+t(on ? '追踪中' : '未追踪'));
  });
  draw(s);
}
for (const enhancedFace of [false,true]) $(enhancedFace ? 'enhancedFace' : 'basicFace').onclick = () => {
  if (snapshot.enhancedFace !== enhancedFace)
    request('faceProfile',{enhancedFace,previous:snapshot.enhancedFace});
};
for (const faceMode of [false,true]) $(faceMode ? 'faceMode' : 'bodyMode').onclick = () => {
  if (snapshot.faceMode !== faceMode) request('trackingMode',{faceMode,previous:snapshot.faceMode});
};
$('faceNeutral').onclick = () => request('faceNeutral',{previous:snapshot.neutral});
for (const id of faceSettings) $(id).onchange = () => {
  const previous = facePreferences(snapshot);
  request('faceOptions',{previous,...previous,[id]:$(id).checked});
};
$('height').oninput = () => { heightDirty = true; renderTracking(snapshot) };
$('saveHeight').onclick = () => request('height',{height:+$('height').value});
$('points').onchange = () => {
  const points = +$('points').value;
  $('points').blur();
  if (!points) {
    $('points').value = snapshot.points;
    syncPickers();
    openTrackers();
  } else request('points',{points,previousPoints:snapshot.points});
};
$('lens').onchange = () => { $('lens').blur(); request('lens',{index:$('lens').selectedIndex}) };
$('start').onclick = () => request('start',{faceMode:snapshot.faceMode,enhancedFace:snapshot.enhancedFace,...destination(snapshot),
  ...(snapshot.faceMode ? {neutral:snapshot.neutral,...facePreferences(snapshot)} : {height:+$('height').value,selectedMask:snapshot.selectedMask})});
$('restart').onclick = () => request('restart',{selectedMask:snapshot.selectedMask,...destination(snapshot)});
$('camera').onclick = () => request('camera',{faceMode:snapshot.faceMode,enhancedFace:snapshot.enhancedFace});
for (const id of ['closeCamera','stop']) $(id).onclick = () => request(id);
function draw(s) {
  const canvas = $('view'), ctx = canvas.getContext('2d'), ratio = Math.min(2,window.devicePixelRatio || 1);
  const w = Math.round(canvas.clientWidth*ratio), h = Math.round(canvas.clientHeight*ratio);
  if (canvas.width !== w || canvas.height !== h) { canvas.width = w; canvas.height = h }
  ctx.clearRect(0,0,w,h);
  $('empty').hidden = s.cameraOpen && (s.joints.some(Boolean) || s.faceMode && s.faceVisible !== 0);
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
// Android usually shrinks the layout viewport for the IME. Some browsers resize
// only the visual viewport. Keep both the input and its send button in the gap
// between the top bar and whichever comes first, navigation or the keyboard.
let fittingComposer;
function fitComposer() {
  if (!online || page !== 'text' || document.activeElement !== $('editor') || fittingComposer) return;
  fittingComposer = requestAnimationFrame(() => {
    fittingComposer = null;
    if (document.activeElement !== $('editor') || page !== 'text') return;
    const viewport = window.visualViewport;
    if (viewport && viewport.scale !== 1) return;
    const box = $('composer').getBoundingClientRect();
    const top = Math.max(document.querySelector('header').getBoundingClientRect().bottom, viewport?.offsetTop || 0) + 6;
    const bottom = Math.min(nav.getBoundingClientRect().top, viewport ? viewport.offsetTop + viewport.height : innerHeight) - 8;
    if (bottom - top < box.height) return;
    if (box.bottom > bottom) window.scrollBy(0,Math.ceil(box.bottom - bottom));
    else if (box.top < top) window.scrollBy(0,Math.floor(box.top - top));
  });
}
window.addEventListener('resize', () => {
  if (online && page === 'tracking') draw(snapshot);
  else fitComposer();
});
window.visualViewport?.addEventListener('resize',fitComposer);
// Capture insertion coordinates before the permission prompt. An asynchronous result must
// never replace another tab's newer draft, an IME composition or a live public edit.
const servicePanel = createServicePanel();
const libraryPanel = createLibraryPanel();
const browserVoice = createBrowserVoice({
  $, t, set, warn, addressOf, state:() => online ? snapshot : null, refresh:() => request('state'),
  selection() {
    const editor = $('editor');
    return {value:editor.value,start:editor.selectionStart,end:editor.selectionEnd,revision:snapshot.revision};
  },
  insert(saved,text) {
    const editor = $('editor'), s = snapshot;
    if (!online || !s || page !== 'text' || s.live || s.phoneComposing || s.sending || s.publishing ||
        composing || editorError || saved.revision !== s.revision || editor.value !== saved.value ||
        edit && edit.revision !== s.revision) return false;
    const value = saved.value.slice(0,saved.start) + text + saved.value.slice(saved.end);
    if (value.length > s.editorLimit) return false;
    writeText(value);
    editor.setSelectionRange(saved.start+text.length,saved.start+text.length);
    return editor.value === value;
  }
});

pocketLocale.onChange(() => {
  if (!snapshot) return;
  lastPhrases = lastDevices = lastAdbDevices = null;
  set('pageTitle', pageTitle());
  set('net', online ? t('手机已连接') : t('正在重连…'));
  for (const copy of $('history').querySelectorAll('button')) copy.textContent = t('复制');
  initialize(snapshot);
  render(snapshot);
  request('state');
});
request('state');
