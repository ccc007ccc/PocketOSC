'use strict';

function createLibraryPanel() {
  const extensions = $('extensionsDialog');
  let loadDefault = false;

  function node(tag, text, name) {
    const item = document.createElement(tag);
    if (text) item.textContent = text;
    if (name) item.className = name;
    return item;
  }
  function action(parent, label, apply, disabled, style='') {
    const control = button(label,apply);
    control.disabled = !!disabled;
    control.className = style;
    parent.append(control);
    return control;
  }
  function access(s) {
    if (!s.services.secure) return t('请使用应用显示的 HTTPS 地址。');
    if (!s.offline.allowed) return t('请在应用的网页控制中允许管理模型和扩展。');
    return '';
  }
  function extensionCard(item, index, data, catalog, servicesAllowed) {
    const card = node('section','','card');
    const name = item.name+' · '+item.version;
    const locked = !data.editable || data.loading || item.hosting;
    const confirm = (op,title,what,details,accept,language,danger=false) => confirmAction(
      title,what,details,accept,() => request('extensionControl',{op,index,language,ticket:data.ticket,confirmed:true}),danger);
    const task = [item.speech && t('语音识别'),item.text && t('文字翻译'),item.cloud ? t('在线服务') : t('离线扩展')];
    card.append(node('h3',name),node('small',task.filter(Boolean).join(' · ')));
    const attribution = [item.author,item.engine,item.license].filter(Boolean).join(' · ');
    if (catalog) {
      const details = node('details');
      details.append(node('summary',[size(item.size),item.channel === 'EXPERIMENTAL' && t('实验性'),t('文件明细')].filter(Boolean).join(' · ')),
        node('p',attribution),node('p',item.verified),node('small','SHA-256 · '+item.digest));
      card.append(details);
    } else {
      if (attribution) card.append(node('small',attribution));
      const status = [!item.enabled ? t('已停用') : item.preparing ? t('预热中…') : item.ready ?
        t('已就绪') : item.cloud ? t('请在应用中配置扩展账号。') : t('模型未就绪'),item.selected && t('已选用')];
      card.append(node('p',status.filter(Boolean).join(' · ')));
    }
    const actions = node('div','','serviceLinks');
    const install = pack => {
      const update = item.offer === 'UPDATE';
      const bytes = item.size+(pack?.size || 0);
      confirm('install',update ? t('更新扩展？') : t('安装扩展？'),name+(pack ? '\n'+pack.language : ''),
        t('下载量约 {0}，首次安装可能还需运行库。请核对来源和许可。',size(bytes))+' '+attribution,
        update ? t('更新') : t('安装'),pack?.language);
    };
    if (catalog && !['INSTALL','UPDATE'].includes(item.offer)) {
      const label = {CURRENT:t('已安装'),CONFLICT:t('来源或版本冲突'),INCOMPATIBLE:t('不兼容'),
        OLDER:t('旧版本'),ARCHIVED:t('已归档')}[item.offer];
      card.append(node('p',label || t('不可用')));
      return card;
    }
    if (item.packs.length) {
      const details = node('details');
      details.open = catalog;
      details.append(node('summary',t('语言模型')+' · '+(item.packs.find(pack => pack.selected)?.language || item.packs.length)));
      for (const pack of item.packs) {
        const title = pack.language+' · '+size(pack.size);
        const line = node('div','','line');
        line.append(node('span',title));
        if (catalog) action(line,t('安装'),() => install(pack),locked);
        else {
          const label = pack.selected ? t('已选用') : pack.installed ? t('使用') : t('下载');
          action(line,label,() => confirm('model',t('选用语言模型？'),name,title,label,pack.language),
            locked || pack.selected);
          if (pack.installed) action(line,t('移除'),() => confirm('deleteModel',t('移除语言模型？'),name,
            title,t('移除'),pack.language,true),locked,'quiet');
        }
        details.append(line);
      }
      card.append(details);
    }
    if (catalog) {
      if (!item.packs.length) action(actions,item.offer === 'UPDATE' ? t('更新') : t('安装'),() => install(),locked,'primary');
    } else {
      if (item.hosting) {
        card.append(node('p',item.address || t('共享中')));
        if (servicesAllowed) action(actions,t('停止共享'),() => confirm('unshare',t('停止共享？'),name,
          t('依赖此连接的任务会停止。'),t('停止共享'),null,true),false,'danger');
      } else {
        const enable = item.enabled ? t('停用') : t('启用');
        action(actions,enable,() => confirm('toggle',enable,name,t('更改会同步到应用。选择服务不会开始录音或发送。'),enable),locked);
        if (item.shareable && servicesAllowed) action(actions,t('共享'),() => confirm('share',t('共享扩展？'),name,
          t('同一子网内的设备无需配对即可发来语音。此扩展使用明文 TCP，仅在可信网络中共享。'),t('共享')),locked || data.sharing);
        action(actions,t('移除'),() => confirm('remove',t('移除扩展？'),name,
          t('会一并删除此扩展的模型和账号设置。'),t('移除'),null,true),locked || item.selected,'quiet');
        if (item.selected) card.append(node('small',t('移除前请先切换服务。')));
        if (item.shareFailed) card.append(node('p',t('连接失败或已断开，请检查两台设备的网络。'),'warn'));
      }
    }
    if (actions.children.length) card.append(actions);
    return card;
  }
  function renderExtensions(s) {
    const data = s.services.extensions;
    set('extensionAccess',access(s) || (!data ? t('正在加载…') : ''));
    $('extensionContent').hidden = !data;
    $('extensionCancel').hidden = !(data?.loading || data?.cancellable);
    $('extensionProgress').hidden = !data || data.progress < 0;
    if (!data) {
      set('extensionNote','');
      for (const id of ['installedExtensions','extensionSources','extensionCatalog']) webRows(id,null,() => []);
      return;
    }
    const call = (op,index) => request('extensionControl',{op,index,ticket:data.ticket});
    const busy = data.loading || data.busy;
    set('extensionNote',data.loading ? t('正在加载…') : data.busy ? t('正在处理扩展…')+(data.progress >= 0 ? ' '+data.progress+'%' : '') :
      data.failed ? t('无法读取目录，请检查网络后重试。') : data.notice);
    $('extensionNote').classList.toggle('warn',data.error || data.failed);
    $('extensionCancel').onclick = () => call('cancel');
    $('extensionProgress').value = Math.max(0,data.progress);
    const revision = [data.ticket,data.editable,busy,data.sharing];
    webRows('installedExtensions',[revision,data.packages],() => data.packages.length ?
      data.packages.map((item,index) => extensionCard(item,index,data,false,s.services.allowed)) :
      [node('p',t('尚未安装扩展。'),'footnote')]);
    webRows('extensionSources',[revision,data.sources,data.source],() => data.sources.length ?
      data.sources.map((official,index) => {
        const title = official ? t('官方目录') : t('应用来源 {0}',index+1);
        const control = button(t('刷新 {0}',title),() => call('refresh',index));
        pressed(control,data.source === index);
        control.disabled = busy;
        return control;
      }) : [node('p',t('请先在应用中添加扩展来源。'))]);
    webRows('extensionCatalog',[revision,data.entries],() =>
      data.entries.map((item,index) => extensionCard(item,index,data,true,s.services.allowed)));
    if (loadDefault && !busy) {
      loadDefault = false;
      const source = data.sources.indexOf(true);
      if (source >= 0 && data.source < 0) setTimeout(() => {
        if (extensions.open && snapshot?.services.extensions?.ticket === data.ticket) call('load',source);
      },0);
    }
  }

  for (const trigger of document.querySelectorAll('[data-extensions]')) trigger.onclick = () => {
    set('extensionError','');
    loadDefault = true;
    renderExtensions(snapshot);
    extensions.showModal();
    extensions.querySelector('.sheetBody').scrollTop = 0;
    request('state');
  };

  const bench = $('benchDialog');
  let pose = false, prepared = null, uploading = null, photoVersion = 0, inventory;
  function clearPhoto() {
    photoVersion++;
    prepared = null;
    $('benchFile').value = '';
    $('benchPreview').hidden = true;
    $('benchPreview').width = $('benchPreview').height = 1;
  }
  function resetBenchmark() {
    uploading?.abort();
    uploading = null;
    clearPhoto();
    inventory = undefined;
    delete $('benchResults').dataset.key;
    set('benchError','');
    set('benchStatus','');
    set('benchDetails','');
    set('benchRounds','');
    set('benchResultLabel','');
    $('benchTimings').replaceChildren();
    $('benchResults').hidden = $('benchFields').hidden = true;
  }
  function renderResults(data) {
    const result = data.result, previous = $('benchResults');
    previous.hidden = !result;
    if (!result || previous.dataset.key === data.id+pocketLocale.language) return;
    previous.dataset.key = data.id+pocketLocale.language;
    set('benchResultLabel',data.title);
    const details = [result.asrDevice,result.mtDevice,result.audioMs && t('样音 {0} 秒',(result.audioMs/1000).toFixed(2)),
      result.width && result.width+' × '+result.height,result.width && t('可见关节 {0}',result.joints)];
    set('benchDetails',details.filter(Boolean).join(' · '));
    const times = [];
    $('benchTimings').replaceChildren();
    const rows = [[t('语音识别'),result.asr],[t('文字翻译'),result.mt],[t('总计'),result.total]];
    for (const [label,value] of rows) {
      if (!value || value !== result.total && !(result.asr && result.mt)) continue;
      const row = node('tr');
      row.append(node('th',label),...[value.first,value.median,value.max].map(v => node('td',String(v))));
      $('benchTimings').append(row);
      times.push(label+' · '+value.rounds.join(' / ')+' ms');
    }
    set('benchRounds',times.join('\n'));
  }
  function renderBenchmark(s) {
    const data = s.services.benchmark;
    set('benchAccess',access(s) || (!data ? t('正在加载…') : ''));
    $('benchFields').hidden = $('benchStart').hidden = !data;
    if (!data) {
      resetBenchmark();
      $('benchProgress').hidden = true;
      return;
    }
    const {asr,mt,pose:body,running,round,rounds,step,blocked,status} = data;
    const key = JSON.stringify([asr,mt,body.map(x => x.label),pocketLocale.language]);
    if (inventory !== key) {
      inventory = key;
      for (const [id,items] of [['benchAsr',asr],['benchMt',mt]]) {
        const selected = items.findIndex(entry => entry.selected);
        options($(id),[t('不测试'),...items.map(entry => entry.label)],items.length ? Math.max(0,selected)+1 : 0);
      }
      options($('benchPose'),body.map(entry => entry.label),body.length ? 0 : -1);
    }
    const current = pose ? body.length && prepared : $('benchAsr').selectedIndex > 0 || $('benchMt').selectedIndex > 0;
    const task = {ASR:t('语音识别'),MT:t('文字翻译'),POSE:t('身体追踪')}[step] || t('正在加载…');
    set('benchStatus',running ? task+' · '+round+' / '+rounds : uploading ? t('正在传送…') :
      status === 'cancelled' ? t('测速已取消。') : status === 'failed' ? t('测速失败，请检查模型和输入。') : '');
    $('benchStatus').classList.toggle('warn',status === 'failed');
    $('benchProgress').hidden = !running;
    $('benchProgress').max = rounds;
    $('benchProgress').value = round;
    pressed($('benchSpeech'),!pose);
    pressed($('benchTracking'),pose);
    $('benchPoseInput').hidden = !pose;
    $('benchLanguage').hidden = pose;
    $('benchFields').disabled = running || !!uploading;
    $('benchPick').disabled = !body.length;
    const next = $('benchStart');
    next.disabled = !running && (blocked || !current || !!uploading);
    next.className = running ? 'danger block' : 'primary block';
    set('benchStart',running ? t('取消测速') : pose ? t('传送并测速') : t('开始测速'));
    set('benchHint',running ? '' : blocked ? t('请先结束收音、发送、追踪、相机及其他模型任务。') :
      (pose ? !body.length : !asr.length && !mt.length) ? t('没有可用模型，请先在模型中心下载。') : '');
    renderResults(data);
  }

  function switchTest(tracking) {
    pose = tracking;
    if (!pose) clearPhoto();
    renderBenchmark(snapshot);
    syncPickers();
  }
  for (const trigger of document.querySelectorAll('[data-benchmark]')) trigger.onclick = () => {
    resetBenchmark();
    switchTest(trigger.dataset.benchmark === 'pose');
    bench.showModal();
    bench.querySelector('.sheetBody').scrollTop = 0;
    request('state');
  };
  bench.onclose = () => { if (!bench.open) resetBenchmark() };
  $('benchSpeech').onclick = () => switchTest(false);
  $('benchTracking').onclick = () => switchTest(true);
  for (const id of ['benchAsr','benchMt','benchPose']) $(id).onchange = () => renderBenchmark(snapshot);
  $('benchPick').onclick = () => $('benchFile').click();
  $('benchFile').onchange = async () => {
    const file = $('benchFile').files[0];
    if (!file) return;
    clearPhoto();
    const version = photoVersion;
    set('benchError','');
    let image;
    try {
      if (file.size > 24*1024*1024 || !['image/jpeg','image/png','image/webp'].includes(file.type)) throw Error();
      image = await createImageBitmap(file);
      if (version !== photoVersion) return;
      const canvas = $('benchPreview'), scale = Math.min(1,1280/Math.max(image.width,image.height));
      canvas.width = Math.round(image.width*scale);
      canvas.height = Math.round(image.height*scale);
      if (Math.min(canvas.width,canvas.height)<32) throw Error();
      canvas.getContext('2d',{alpha:false}).drawImage(image,0,0,canvas.width,canvas.height);
      const photo = await new Promise(resolve => canvas.toBlob(resolve,'image/jpeg',.90));
      if (version !== photoVersion) return;
      if (!photo || photo.size > 1572864) throw Error();
      prepared = photo;
      canvas.hidden = false;
    } catch {
      if (version === photoVersion) {
        clearPhoto();
        set('benchError',t('请选择 24 MiB 以内的 JPEG、PNG 或 WebP 照片。'));
      }
    } finally {
      image?.close();
      if (bench.open && snapshot) renderBenchmark(snapshot);
    }
  };
  $('benchStart').onclick = async () => {
    const data = snapshot?.services.benchmark;
    if (!data || uploading || document.hidden) return;
    if (data.running) return request('benchmarkControl',{op:'cancel',id:data.id});
    if (!pose) return request('benchmarkControl',{op:'start',ticket:data.ticket,
      asr:$('benchAsr').selectedIndex-1,mt:$('benchMt').selectedIndex-1});
    const ticket = data.pose[$('benchPose').selectedIndex]?.ticket;
    if (!ticket || !prepared) return;
    const current = uploading = new AbortController();
    const timeout = setTimeout(() => current.abort(),8000);
    set('benchError','');
    renderBenchmark(snapshot);
    try {
      const response = await fetch('/benchmark-photo',{method:'POST',cache:'no-store',signal:current.signal,
        headers:{'Content-Type':'image/jpeg','X-PocketOSC-Benchmark':ticket},body:prepared});
      if (!(await response.json()).accepted) throw Error();
      if (uploading === current) clearPhoto();
    } catch {
      if (uploading === current) set('benchError',t('请检查连接和模型状态。不会自动重传照片。'));
    } finally {
      clearTimeout(timeout);
      if (uploading === current) {
        uploading = null;
        request('state');
      }
    }
  };

  return {
    detail:() => bench.open ? 'benchmark' : extensions.open ? 'extensions' : undefined,
    render(s) {
      if (extensions.open) renderExtensions(s);
      if (bench.open) renderBenchmark(s);
    },
    clear() {
      resetBenchmark();
      for (const id of ['installedExtensions','extensionSources','extensionCatalog']) webRows(id,null,() => []);
      for (const id of ['extensionError','extensionNote']) set(id,'');
      $('extensionCancel').onclick = null;
    }
  };
}
