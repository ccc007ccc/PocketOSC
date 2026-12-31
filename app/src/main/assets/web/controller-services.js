'use strict';

// Share the same presentation of a route across the chooser, camera-free
// dictation prompt, public captions and manual publication confirmation.
function serviceKind(kind) {
  return ({local:t('本机模型'), extension:t('离线扩展'), shared:t('局域网模型'),
    lan:t('局域网扩展'), cloud:t('在线服务')})[kind] || t('不可用');
}
function serviceDisclosure(item, speech) {
  const route = serviceKind(item.kind)+' · '+item.label;
  const data = speech ? t('语音片段') : t('文字');
  if (item.kind === 'cloud') return t('{0}将上传至 {1}，可能产生费用。',data,route);
  if (item.kind === 'lan') return t('{0}将通过明文 TCP 发往 {1}。',data,route);
  if (item.kind === 'shared') return t('{0}将通过 TLS 发往 {1}。',data,route);
  return route;
}
function serviceUse(s, speech, text) {
  const data = s.services;
  return [speech && data.asr.usable && serviceDisclosure(data.asr,true),
    text && data.mt.usable && serviceDisclosure(data.mt,false)].filter(Boolean).join('\n');
}
function serviceBlocked(s,key) {
  if (!externalModel(s.offline,key)) return false;
  const item = s.services[key];
  return !item.usable || item.kind === 'local' || (item.kind !== 'extension' && !s.services.allowed);
}
function textConsent(s) {
  const serviceTicket = s.services.mt.serviceTicket;
  return serviceTicket ? {serviceTicket,serviceConfirmed:true} : {};
}

// Preserve keyboard focus when an unrelated poll arrives. All labels, including
// DNS-SD names and sensor advertisements, go through textContent.
function webRows(id, key, rows) {
  const root = $(id), revision = JSON.stringify([pocketLocale.language,key]);
  if (root.dataset.revision === revision) return;
  const focused = [...root.children].indexOf(document.activeElement);
  root.dataset.revision = revision;
  root.replaceChildren(...rows());
  if (focused >= 0) root.children[focused]?.focus({preventScroll:true});
}

function createServicePanel() {
  const dialog = $('servicesDialog');
  function open() {
    set('serviceError','');
    render(snapshot);
    dialog.showModal();
    dialog.querySelector('.sheetBody').scrollTop = 0;
  }
  for (const node of document.querySelectorAll('[data-services]')) node.onclick = open;

  function choices(s,key) {
    const {editable} = s.services, current = s.services[key], engine = s.offline[key], speech = key === 'asr';
    const options = [...(current.choices || [])];
    if (!options.some(item => item.selected)) {
      // A disconnected route stays selected until the user replaces it.
      options.push({kind:current.kind,label:current.label || engine.label,selected:true});
    }
    webRows(key+'Services',[current.ticket,options,editable,engine.ready],() => options.map((item,index) => {
      const data = {speech,index,ticket:current.ticket,confirmed:true};
      const row = button('',() => confirmAction(speech ? t('切换语音识别？') : t('切换文字翻译？'),
        serviceDisclosure(item,speech),t('更改会同步到应用。选择服务不会开始录音或发送。'),
        t('切换'),() => request('selectService',data)));
      row.className = 'line';
      row.disabled = !editable || item.selected;
      pressed(row,item.selected);
      const name = document.createElement('span'), type = document.createElement('small'), state = document.createElement('b');
      name.textContent = item.label;
      type.textContent = serviceKind(item.kind);
      state.textContent = !item.selected ? t('使用') : engine.ready ? t('已选用') : t('模型未就绪');
      name.append(type);
      row.append(name,state);
      return row;
    }));
  }

  function clearSharing() {
    webRows('shareDevices',null,() => []);
    for (const id of ['sharingInfo','sharingNote']) set(id,'');
    for (const id of ['findServices','joinModels','shareModels']) $(id).onclick = null;
  }
  function share(s) {
    const info = s.services.sharing;
    $('sharingPanel').hidden = !info;
    if (!info) {
      clearSharing();
      $('shareAddress').value = '';
      return;
    }
    const {ticket,address,devices,joining,peer,hosting,offer,searching} = info;
    const active = joining || peer || hosting;
    const dispatch = (op,extra={}) => request('modelSharing',{op,ticket,confirmed:true,...extra});
    const join = (target,params) => confirmAction(t('连接共享模型？'),target,
      t('请核对提供方。连接使用 TLS，选择模型后才会发送数据。'),t('连接设备'),() => dispatch(params ? 'join' : 'manual',params || {address:target}));
    $('joinModels').onclick = () => {
      const value = $('shareAddress').value.trim(), [ip,port,...extra] = value.split(':');
      if (extra.length || !localAddress(ip) || !validPort(port))
        return set('serviceError',t('请输入局域网 IPv4 地址和端口。'));
      join(value);
    };
    $('manualPeer').hidden = !!active;
    const summary = model => [model.asr,model.mt].filter(Boolean).join('\n');
    set('sharingInfo',hosting ? [address, t('已连接 {0} 台设备',info.connections),summary(hosting)].join('\n') :
      joining ? t('正在连接…')+' '+address : peer ? address+'\n'+summary(peer) :
      info.problem && !searching ? t('连接失败或已断开，请检查两台设备的网络。') :
      info.shared ? t('已断开') : offer ? summary(offer) : t('先选用已安装的本机模型，才能共享。'));
    const scan = $('findServices'), control = $('shareModels');
    set('findServices',searching ? t('停止查找') : t('查找模型和扩展'));
    scan.onclick = () => dispatch(searching ? 'finish' : 'scan');
    control.hidden = !active && !offer;
    control.disabled = !active && !s.services.editable;
    set('shareModels',active ? t('断开') : t('共享本机模型'));
    control.className = active ? 'danger' : 'primary';
    control.onclick = active ? () => confirmAction(t('断开模型连接？'),address,
      t('依赖此连接的任务会停止。'),t('断开'),() => dispatch('stop'),true) :
      () => confirmAction(t('共享本机模型？'),summary(offer),t('同一子网内的设备可使用这些模型，无需配对。只在可信网络中开启。'),
        t('共享本机模型'),() => dispatch('host'));
    webRows('shareDevices',[ticket,devices],() => devices.map(({name,address},index) => {
      const row = button(name+' · '+address,() => join(address,{index}));
      row.className = 'line';
      return row;
    }));
    set('sharingNote',info.failed ? t('查找失败，请检查局域网权限。') :
      searching ? t('查找持续 30 秒。找到的扩展会出现在上方服务列表。') :
      t('关闭网页控制或撤销授权会断开由网页建立的连接。'));
  }
  function render(s) {
    const {secure,allowed,editable} = s.services;
    const help = !secure ? t('请打开应用显示的 HTTPS 地址。首次连接时，请核对地址和证书指纹。普通 HTTP 可继续使用文字控制。') :
      !allowed ? t('在应用的网页控制中允许在线服务和局域网共享，即可使用已配置的账号或附近设备。') :
      t('只列出已配置的服务。请在应用中管理账号和密钥。');
    set('serviceInfo',help);
    const link = $('serviceHttps');
    link.hidden = true;
    link.removeAttribute('href');
    if (!secure && s.https) {
      const url = new URL(s.https);
      if (url.protocol === 'https:' && url.hostname === location.hostname) {
        link.href = url.href;
        link.hidden = false;
        set('serviceHttps',url.href);
      }
    }
    set('serviceBusy',editable ? '' : t('请先结束使用中的任务，再切换或预热模型。'));
    choices(s,'asr');
    choices(s,'mt');
    share(s);
  }
  function sensors(s) {
    const data = s.services.heart;
    $('sensorPanel').hidden = !data;
    if (!data) {
      webRows('sensors',null,() => []);
      $('sensorAction').onclick = null;
      return;
    }
    const {ticket,devices,scanning,selected,message} = data;
    const dispatch = (op,index) => request('heartControl',{op,ticket,index,confirmed:true});
    const running = s.heartConnected;
    set('heartHint',[selected,message,running && s.heartBpm && t('发送含心率的模板会对其他玩家公开。')].filter(Boolean).join(' · '));
    const action = $('sensorAction');
    set('sensorAction',running ? t('断开') : scanning ? t('停止查找') : t('查找心率设备'));
    action.className = running ? 'danger block' : 'block';
    action.onclick = running ? () => confirmAction(t('断开心率设备？'),selected,
      t('依赖此连接的任务会停止。'),t('断开'),() => dispatch('stop'),true) :
      () => dispatch(scanning ? 'finish' : 'scan');
    webRows('sensors',[ticket,devices],() => devices.map((name,index) => {
      const label = (index+1)+' · '+(name || t('蓝牙心率'));
      const item = button(label,() => confirmAction(t('连接设备'),label,
        t('发送含心率的模板会对其他玩家公开。'),t('连接设备'),() => dispatch('connect',index)));
      item.className = 'line';
      return item;
    }));
  }

  function clear() {
    clearSharing();
    for (const id of ['sensors','asrServices','mtServices']) webRows(id,null,() => []);
    for (const id of ['serviceError','serviceInfo','serviceHttps']) set(id,'');
    $('sensorAction').onclick = null;
    $('serviceHttps').removeAttribute('href');
    $('shareAddress').value = '';
  }
  // Drop discovery results and per-service callbacks even if access changes
  // while the sheet is closed. Rebuild from a fresh state on the next open.
  dialog.addEventListener('close', () => {
    if (dialog.open) return;
    clearSharing();
    for (const id of ['asrServices','mtServices']) webRows(id,null,() => []);
  });
  return {clear,render(s) {
    sensors(s);
    if (dialog.open) render(s);
    else if (!s.services.sharing) $('shareAddress').value = '';
  }};
}
