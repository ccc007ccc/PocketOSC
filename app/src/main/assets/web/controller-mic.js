'use strict';

// One owner per tab. Audio is never written to a file, a URL, browser storage or the polling API.
function createBrowserVoice({$, t, set, state, refresh, warn, selection, insert, addressOf}) {
  const dialog = $('micDialog');
  let active = null, prompt = null;
  const endpoint = '/microphone';

  function issue(s, captions) {
    if (!window.isSecureContext || location.protocol !== 'https:' && !['localhost','127.0.0.1'].includes(location.hostname))
      return 'https';
    if (!navigator.mediaDevices?.getUserMedia || !window.AudioWorkletNode || !window.AudioContext) return 'unsupported';
    const mic = s.microphone;
    if (!mic.allowed) return 'disabled';
    if (s.voice.active || mic.dictating || mic.captioning || s.phoneDictation || s.phoneComposing ||
        s.live || s.sending || s.publishing || s.busyManual) return 'busy';
    if (!mic.asrAllowed || captions && !mic.mtAllowed) return 'external';
    if (!mic.asrReady || captions && !mic.mtReady) return 'models';
    if (captions && !s.address) return 'target';
    return '';
  }
  function explain(code) {
    switch (code) {
      case 'https': return t('请打开应用显示的 HTTPS 地址。首次连接时，请核对地址和证书指纹。普通 HTTP 可继续使用文字控制。');
      case 'unsupported': return t('此浏览器不支持网页收音。请使用支持麦克风和 AudioWorklet 的新版浏览器。');
      case 'disabled': return t('请在 PocketOSC 的「网页控制」中打开「允许浏览器麦克风」。');
      case 'busy': return t('请先结束已有的语音、发送、实时显示或测速任务。');
      case 'external': return serviceHint(state());
      case 'models': return t('服务不可用，请检查账号、模型或局域网连接。');
      case 'target': return t('请选择运行 VRChat 的设备，确认 OSC 地址和网络连接。');
      case 'changed': return t('模型、字幕设置或目标已变化，请重新确认。');
      case 'denied': return t('浏览器没有麦克风权限。请检查此网站和系统的麦克风设置。');
      case 'device': return t('找不到可用麦克风，请检查输入设备或关闭其他录音应用。');
      case 'recognition': return t('没有识别到完整语句，请重试。');
      case 'ended': return t('网页语音已停止。');
      default: return t('音频传输中断，已停止收音。请检查网络和浏览器状态后重试。');
    }
  }

  function resetView() {
    for (const id of ['micHelp','micPartial','micTime','micStatus','micHttps']) set(id,'');
    for (const id of ['micLevel','micPartial','micHttps','micFinish','micResult','micCopy',
      'micStart','micBackgroundRow','micBackgroundNote']) $(id).hidden = true;
    $('micLevel').value = 0;
    $('micHttps').removeAttribute('href');
    $('micResult').value = '';
    $('micBackground').checked = false;
    set('micCancel', t('取消'));
    set('micCopy', t('复制'));
  }
  function showPrompt(s) {
    const captions = prompt.captions;
    // Once a public destination has been shown, never replace it under a pending click.
    if (prompt.blocked === 'changed') return;
    const changed = prompt.shown && prompt.consent !== s.microphone.consent;
    const blocked = changed ? 'changed' : issue(s,captions);
    if (blocked === prompt.blocked && s.microphone.consent === prompt.consent) return;
    resetView();
    prompt.blocked = blocked;
    if (!changed) prompt.consent = s.microphone.consent;
    if (blocked) {
      set('micStatus', blocked === 'https' ? t('使用安全连接') : t('暂时无法收音'));
      set('micHelp', explain(blocked));
      set('micCancel', t('关闭'));
      if (blocked === 'https' && s.https) {
        const url = new URL(s.https);
        if (url.protocol === 'https:' && url.hostname === location.hostname) {
          $('micHttps').href = url.href;
          $('micHttps').hidden = false;
          set('micHttps', s.https);
        }
      }
      return;
    }
    $('micStart').hidden = false;
    set('micStart', captions ? t('开启公开字幕') : t('开始说话'));
    prompt.shown = true;
    const remote = !s.microphone.asrLocal || captions && !s.microphone.mtLocal;
    if (captions) {
      const prefs = s.voice.preferences, names = Object.fromEntries(s.languages);
      const languages = prefs.targets.map(key => names[key]).join(' · ');
      set('micStatus', addressOf(s)+'\n'+languages+(prefs.original ? ' · '+t('显示原文') : '')+
        (prefs.labels ? ' · '+t('语种标签') : ''));
      const rule = s.voice.followGameMic ?
        t('仅在 VRChat 开麦时识别。浏览器持续收音。游戏静音或状态未知时不处理新语音。关麦前的最后一句仍会译完发出。检测有延迟，字幕会公开。') :
        t('浏览器会持续传送语音。字幕对其他玩家可见，即使游戏静音也会发送。');
      set('micHelp',[rule,serviceUse(s,true,true)].join('\n'));
      $('micBackgroundRow').hidden = $('micBackgroundNote').hidden = false;
    } else {
      set('micStatus',t('语音输入'));
      set('micHelp',remote ? serviceUse(s,true,false)+'\n'+t('识别结果只写入网页草稿。') : t('声音传到应用离线识别，完成后只写入网页草稿。'));
    }
  }

  function open(captions) {
    const s = state();
    if (!s || active || dialog.open) return;
    prompt = {captions};
    set('micTitle', captions ? t('浏览器字幕') : t('语音输入'));
    showPrompt(s);
    dialog.showModal();
    if (!captions && !prompt.blocked && s.microphone.asrLocal) begin();
  }

  function headers(take, audio) {
    return {'Content-Type':audio ? 'application/octet-stream' : 'application/json',
      'X-PocketOSC-Stream':take.stream};
  }
  async function send(take, command, packet) {
    const h = headers(take,!!packet);
    if (packet) h['X-PocketOSC-Sequence'] = String(take.sequence);
    if (packet && take.follow) h['X-PocketOSC-Window'] = String(packet.window);
    const timeout = setTimeout(() => take.abort.abort(), 2600);
    try {
      const response = await fetch(endpoint,{method:'POST',cache:'no-store',signal:take.abort.signal,
        headers:h,body:packet ? packet.data : JSON.stringify(command)});
      if (!response.ok) throw Error('interrupted');
      const result = await response.json();
      if (result.error) throw Error(result.error);
      if (take.follow && take === active) {
        if (!Number.isSafeInteger(result.window) || result.window < 0) throw Error('interrupted');
        if (result.window !== take.window) {
          take.window = result.window;
          take.node.port.postMessage({window:take.window});
        }
      }
      return result;
    } finally {
      clearTimeout(timeout);
    }
  }

  function releaseAudio(take) {
    clearTimeout(take.silence);
    take.track?.getTracks().forEach(track => {
      track.onended = track.onmute = null;
      track.stop();
    });
    take.input?.disconnect();
    if (take.node) {
      take.node.onprocessorerror = null;
      take.node.port.onmessage = null;
      take.node.port.close();
      take.node.disconnect();
    }
    if (take.context && take.context.state !== 'closed') take.context.close().catch(() => {});
    take.context = take.node = take.track = take.input = null;
  }

  function dispose(take, cancel = true) {
    if (take !== active) return;
    active = null;
    clearTimeout(take.poll);
    clearTimeout(take.flush);
    take.abort.abort();
    releaseAudio(take);
    for (const item of take.queue) new Uint8Array(item.data).fill(0);
    take.queue.length = 0;
    if (cancel && take.requested) {
      // Independent of any aborted audio POST. The server also expires abandoned sessions.
      fetch(endpoint,{method:'POST',cache:'no-store',keepalive:true,headers:headers(take,false),
        body:JSON.stringify({action:'cancel',consent:take.consent})}).catch(() => {});
    }
  }

  function dismiss() {
    if (active) dispose(active);
    prompt = null;
    resetView();
    if (dialog.open) dialog.close();
  }
  function fail(take, error) {
    if (take !== active) return;
    dispose(take);
    prompt = null;
    const code = ['NotAllowedError','SecurityError'].includes(error.name) ? 'denied' :
      ['NotFoundError','NotReadableError','OverconstrainedError'].includes(error.name) ? 'device' :
      error.name === 'NotSupportedError' ? 'unsupported' : error.message;
    const message = explain(code);
    if (dialog.open) {
      resetView();
      set('micStatus',t('已停止收音'));
      set('micHelp',message);
      set('micCancel', t('关闭'));
    } else if (!document.hidden) warn(message);
    refresh();
  }

  async function result(take, answer) {
    if (take !== active) return;
    if (!answer.done) {
      take.poll = setTimeout(() => send(take,{action:'result'}).then(value => result(take,value))
        .catch(error => fail(take,error)), 200);
      return;
    }
    dispose(take,false);
    const text = String(answer.text || '').trim();
    prompt = null;
    resetView();
    if (text && insert(take.selection,text)) {
      dialog.close();
    } else {
      set('micStatus',t('识别结果'));
      set('micHelp',t('草稿已变化或已达输入上限。请复制识别结果后手动合并。'));
      $('micResult').hidden = $('micCopy').hidden = false;
      $('micResult').value = text;
      set('micCancel',t('关闭'));
    }
    refresh();
  }

  // Serialize acknowledgments. Never retry PCM or run inference on a delayed backlog.
  async function pump(take) {
    if (take.sending || take !== active) return;
    take.sending = true;
    try {
      while (take.queue.length && take === active) {
        const packet = take.queue.shift();
        let answer;
        try { answer = await send(take,null,packet) }
        finally { new Uint8Array(packet.data).fill(0) }
        if (take !== active) return;
        take.sequence += packet.data.byteLength / 640;
        if (!take.captions && answer.partial) {
          set('micPartial',answer.partial);
          $('micPartial').hidden = false;
          $('micPartial').scrollTop = $('micPartial').scrollHeight;
        }
      }
      if (take.finished && take === active) {
        const answer = await send(take,{action:'finish',sequence:take.sequence});
        await result(take,answer);
      }
    } catch (error) {
      fail(take,error);
    } finally {
      take.sending = false;
    }
  }

  function heartbeat(take) {
    clearTimeout(take.silence);
    take.silence = setTimeout(() => fail(take,Error('interrupted')),2700);
  }
  function receive(take, packet) {
    if (take !== active) return;
    if (packet.finished) {
      take.finished = true;
      clearTimeout(take.flush);
      releaseAudio(take);
    } else {
      if (take.queue.length >= 8 || take.context.currentTime - packet.time > .75)
        return fail(take,Error('interrupted'));
      heartbeat(take);
      take.queue.push(packet);
      if (!take.captions) {
        $('micLevel').value = Math.sqrt(packet.peak);
        const seconds = Math.floor((performance.now() - take.started)/1000);
        set('micTime', Math.floor(seconds/60)+':'+String(seconds%60).padStart(2,'0'));
      }
    }
    pump(take);
  }

  async function begin() {
    const s = state();
    if (active || !s || !prompt || document.hidden) return;
    const {captions,consent} = prompt;
    if (prompt.blocked || issue(s,captions) || s.microphone.consent !== consent) return showPrompt(s);
    const take = active = {captions,consent,follow:captions && s.voice.followGameMic,
      background:captions && $('micBackground').checked,
      selection:captions ? null : selection(),abort:new AbortController(),sequence:0,queue:[],
      stream:Array.from(crypto.getRandomValues(new Uint8Array(16)),b => b.toString(16).padStart(2,'0')).join('')};
    prompt = null;
    resetView();
    set('micStatus',t('正在请求麦克风权限…'));
    set('micHelp',captions ? t('只使用此浏览器的麦克风。') : serviceUse(s,true,false)+'\n'+t('识别结果只写入网页草稿。'));
    try {
      // Start both operations directly from the user's click (mobile browser gesture requirement).
      try { take.context = new AudioContext({sampleRate:16000,latencyHint:'interactive'}) }
      catch { take.context = new AudioContext() }
      const resume = take.context.resume().catch(() => false);
      const stream = await navigator.mediaDevices.getUserMedia({video:false,audio:{
        channelCount:1,echoCancellation:true,noiseSuppression:true,autoGainControl:true}});
      if (active !== take) { stream.getTracks().forEach(track => track.stop()); return }
      take.track = stream;
      const track = stream.getAudioTracks()[0];
      if (!track || track.readyState !== 'live') throw new DOMException('device','NotReadableError');
      track.onended = track.onmute = () => fail(take, Error('device'));
      set('micStatus',t('正在连接语音输入…'));
      heartbeat(take);
      await resume;
      if (active !== take) return;
      try { take.input = take.context.createMediaStreamSource(stream) }
      catch {
        // Some browsers require the context and capture device to use the same sample rate.
        take.context.close().catch(() => {});
        take.context = new AudioContext();
        take.input = take.context.createMediaStreamSource(stream);
        await take.context.resume();
      }
      if (active !== take) return;
      await take.context.audioWorklet.addModule('/controller-pcm.js');
      if (active !== take) return;
      const node = take.node = new AudioWorkletNode(take.context,'pocket-pcm',
        {channelCount:1,channelCountMode:'explicit',outputChannelCount:[1],processorOptions:{follow:take.follow}});
      node.onprocessorerror = () => fail(take, Error('interrupted'));
      node.port.onmessage = event => receive(take,event.data);
      take.requested = true;
      await send(take,{action:'start',mode:captions?'captions':'dictation',consent,confirmed:captions,serviceConfirmed:true,
        address:s.address,port:s.port,followGameMic:take.follow});
      if (active !== take) return;
      take.started = performance.now();
      take.input.connect(node).connect(take.context.destination);
      heartbeat(take);
      if (captions) {
        dialog.close();
        refresh();
      } else {
        set('micStatus',t('正在听，请说话'));
        $('micLevel').hidden = $('micFinish').hidden = false;
        $('micFinish').focus({preventScroll:true});
      }
    } catch (error) {
      fail(take,error);
    }
  }

  $('micFinish').onclick = () => {
    const take = active;
    if (!take?.node || take.captions || take.flush) return;
    $('micLevel').hidden = $('micFinish').hidden = true;
    set('micStatus', t('正在识别…'));
    take.flush = setTimeout(() => fail(take,Error('interrupted')),1000);
    take.node.port.postMessage('finish');
    take.input.disconnect();
  };
  $('micStart').onclick = begin;
  $('micCancel').onclick = $('micDismiss').onclick = dismiss;
  dialog.oncancel = event => { event.preventDefault(); dismiss() };
  $('micCopy').onclick = async () => {
    const box = $('micResult');
    try {
      if (navigator.clipboard) await navigator.clipboard.writeText(box.value);
      else { box.select(); if (!document.execCommand('copy')) return }
      set('micCopy', t('已复制'));
    } catch { box.select() }
  };
  $('dictate').onclick = () => open(false);
  $('browserCaptions').onclick = () => open(true);
  window.addEventListener('pagehide',dismiss);
  document.addEventListener('freeze',dismiss);
  document.addEventListener('visibilitychange',() => {
    if (document.hidden && (prompt || active && (!active.started || !active.background))) dismiss();
  });
  return {
    dismiss,
    render(s) {
      if (active && !s.microphone.allowed) fail(active,Error('disabled'));
      if (prompt && dialog.open) showPrompt(s);
    },
    stopCaptions() {
      if (!active?.captions) return false;
      dismiss();
      refresh();
      return true;
    }
  };
}
