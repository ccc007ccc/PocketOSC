"""Exercise the phone's loopback controller using Chromium and a local OSC receiver."""
import argparse
import re
import socket
from pathlib import Path
from time import monotonic

from playwright.sync_api import expect, sync_playwright


def check(page, url, receiver, quest, screenshots):
    errors = []
    page.on('pageerror', lambda error: errors.append(str(error)))
    page.on('console', lambda entry: errors.append(entry.text) if entry.type == 'error' else None)
    page.set_default_timeout(5000)
    element = page.locator

    def click(selector):
        element(selector).click()

    def tab(name):
        click(f'nav [data-page="{name}"]')
        expect(element('nav')).to_have_attribute('data-current', name)
        selected = element(f'nav [data-page="{name}"]')
        expect(selected).to_have_attribute('aria-pressed', 'true')
        template = name == 'quest' and element('#modePicker').get_attribute('data-mode') == 'telemetry'
        expect(element('#text' if template else '#' + name)).to_be_visible()

    def dialog_glass(selector):
        # Nested sheets share one full-screen blur. The top surface also blurs locally.
        surface, backdrop, count = element(selector).evaluate('''el => {
            const behind = node => getComputedStyle(node,'::backdrop').backdropFilter;
            const layers = [...document.querySelectorAll('dialog[open]')];
            return [getComputedStyle(el).backdropFilter, behind(el),
                    layers.filter(node => behind(node).includes('blur(')).length];
        }''')
        assert 'blur(' in surface and 'blur(' in backdrop and count == 1, (selector, surface, backdrop, count)

    def open_picker(name):
        trigger = element(f'#{name}Button')
        expect(trigger).to_be_enabled()
        trigger.click()
        expect(trigger).to_have_attribute('aria-expanded', 'true')
        expect(element('#choices')).to_be_focused()
        dialog_glass('#picker')
        expect(element('#choices')).to_have_accessible_name(element(f'#{name}Label').inner_text())
        selected = element('#choices [aria-selected=true]')
        expect(selected).to_have_count(1)
        expect(selected).to_have_text(trigger.inner_text())
        assert selected.evaluate("el => getComputedStyle(el,'::after').content !== 'none'")

    def choose(name, value):
        open_picker(name)
        index = element(f'#{name}').evaluate('(el, value) => [...el.options].findIndex(o => o.value === value)', value)
        assert index >= 0
        click(f'#choice-{index}')
        expect(element('#picker')).to_be_hidden()
        expect(element(f'#{name}Button')).to_have_attribute('aria-expanded', 'false')
        expect(element(f'#{name}')).to_have_value(value)

    def capture(name):
        page.wait_for_timeout(360 if screenshots else 300)
        overflow = page.evaluate('''() => {
            // Pills, field groups and buttons can clip text even when the page fits.
            // The quick-phrase strip and editable text explicitly allow scrolling.
            const controls = 'nav button, .segments button, #captionLanguages button, .model button, ' +
                '#modelTasks button, #pauseAllModels, #captionPack, .modelSection button, .model summary, ' +
                '#destination, .compact-switch span, .compact-action, ' +
                '.pickerTrigger, #choices [role=option]';
            const roots = document.querySelectorAll('html, dialog[open], dialog[open] .sheetBody, nav, header, ' +
                '.segments, .card, .line, .model, .modelRow, .modelSection, #modelHeader, #captionCard, ' +
                '#modelTasks, #modelTransfer, .modelDevices, .packHeading, ' +
                '.voiceBanner, .readout, .pair, #manualCount, #composer, ' +
                '#captionLanguages, #syncEditor, #sendActions, .editHeader, .dialogActions, #splitSettings>div, ' + controls);
            return [...roots].filter(el => el.offsetWidth && (el.scrollWidth > el.clientWidth + 1 ||
                el.matches(controls) && el.scrollHeight > el.clientHeight + 1))
                .map(el => [el.id || el.className || el.tagName, el.clientWidth, el.scrollWidth,
                    el.clientHeight, el.scrollHeight]);
        }''')
        assert not overflow, f'overflow at {name} {overflow}'
        if screenshots:
            page.screenshot(path=screenshots / (name + '.png'))

    def can_reach(selector, *, scroll=True):
        # A control must clear the fixed bars, or the title and footer of a modal sheet.
        issue = element(selector).evaluate('''(el, scroll) => {
            if (scroll) el.scrollIntoView({block:'center'});
            const r = el.getBoundingClientRect();
            const sheet = el.closest('.sheetBody, dialog')?.getBoundingClientRect();
            const top = Math.max(0, sheet?.top ?? document.querySelector('header').getBoundingClientRect().bottom);
            const bottom = Math.min(innerHeight, sheet?.bottom ?? document.querySelector('nav').getBoundingClientRect().top);
            const target = document.elementFromPoint(r.x + r.width/2, r.y + r.height/2);
            return r.width > 0 && r.height > 0 && r.left >= -1 && r.right <= innerWidth + 1 &&
                r.top >= top - 1 && r.bottom <= bottom + 1 && target && el.contains(target)
                ? null : [top, bottom, r.toJSON(), target?.id || target?.tagName];
        }''', scroll)
        assert not issue, f'Unreachable control {selector} {issue}'

    def model_panel(kind):
        tab = element('#modelModes [data-kind=' + kind + ']')
        expect(tab).to_have_attribute('aria-selected','true')
        expect(tab).to_have_attribute('tabindex','0')
        expect(element('#modelModes [role=tab][aria-selected=true]')).to_have_count(1)
        expect(element('#modelStack [role=tabpanel][inert]')).to_have_count(2)
        panel = element('#' + tab.get_attribute('aria-controls'))
        expect(panel).to_have_accessible_name(tab.text_content())
        assert not panel.evaluate('el => el.inert')
        return panel

    def settle_models():
        page.wait_for_function("""() => !document.getElementById('modelsDialog').getAnimations({subtree:true})
            .some(motion => motion.playState === 'running')""")

    def model_switch_motion():
        # Measure the outgoing and incoming lists as well as the shared tab indicator in the same frame.
        motion = page.evaluate('''() => {
            const old = $('shared'), next = $('voiceModels');
            const before = $('modelsDialog').getBoundingClientRect();
            $('voiceMode').click();
            const after = $('modelsDialog').getBoundingClientRect();
            const timing = (el, key) => el.getAnimations().filter(a => a.transitionProperty === key)
                .map(a => Math.round(a.effect.getTiming().duration));
            return [getComputedStyle($('modelModes'),'::before').transitionDuration,
                timing(old,'transform'),timing(old,'opacity'),timing(next,'transform'),timing(next,'opacity'),
                old.inert && !next.inert && before.y === after.y && before.height === after.height];
        }''')
        assert motion == ['0.255s',[215],[140],[255],[200],True], motion

    def rapid_model_switches():
        choices = page.evaluate('''() => {
            const selected = [];
            for (const kind of ['pose','runtime','voice','pose','pose','runtime','pose']) {
                $(kind+'Mode').click();
                // Commit styles between taps without letting the previous transition finish.
                const tab = $('modelModes').querySelector('[aria-selected=true]');
                const panel = $(tab.getAttribute('aria-controls'));
                selected.push(!panel.inert && panel.clientWidth > 0 && tab.dataset.kind);
            }
            return selected;
        }''')
        assert choices == ['pose','runtime','voice','pose','pose','runtime','pose'], choices
        settle_models()
        model_panel('pose')
        expect(element('#voiceModels')).to_be_hidden()
        expect(element('#shared')).to_be_hidden()
        assert element('#modelModes').evaluate('''el => {
            const style = getComputedStyle(el,'::before');
            const matrix = new DOMMatrixReadOnly(style.transform);
            return Math.abs(matrix.e-parseFloat(style.width)) < 1;
        }'''), 'The model selector must rest on Body tracking'

    def split_preview(language):
        # Check the longest options at narrow widths without changing any phone preferences.
        labels, fits = page.evaluate('''() => {
            try {
                renderManualOptions({...snapshot, split:true, splitSeconds:15, splitCycles:5},false);
                syncPickers();
                const labels = ['splitSecondsLabel','splitCyclesLabel','splitSecondsValue','splitCyclesValue'];
                return [labels.map(id => $(id).textContent),
                    [...document.querySelectorAll('#splitSettings>div, #splitSettings button')].every(
                        node => node.clientWidth && node.clientWidth + 1 >= node.scrollWidth && node.clientHeight >= 40)];
            } finally { renderChat(snapshot); syncPickers() }
        }''')
        expected = {'zh':['每页停留','播放次数','15 秒','5 轮'], 'en':['Per page','Cycles','15 s','5×'],
                    'ja':['ページ間隔','合計回数','15 秒','5 回'], 'ko':['페이지당','총 재생 횟수','15초','5회']}
        assert fits and labels == expected[language], (language, labels, fits)

    def cloud_preview():
        # Exercise transitions into and out of online translation without credentials or service calls.
        status = page.evaluate('''() => {
            const real = snapshot;
            try {
                snapshot = {...real, translate:true, translationReady:true, plain:'preview',
                    offline:{...real.offline,mtCloud:true,asrCloud:false}};
                renderChat(snapshot);
                renderCaptions(snapshot);
                updateLanguage();
                const locked = $('sendManual').disabled && $('live').disabled && !$('translate').disabled &&
                    $('captionPreferences').disabled && $('languageFields').disabled && $('saveLanguage').disabled &&
                    $('captionPrivacy').textContent.includes(t('识别在手机上完成，在线翻译只上传文字。')) &&
                    $('languageNote').textContent === serviceHint(snapshot);
                const blocked = [['post',{}], ['configureTranslation',{}], ['edit',{realtime:true}],
                    ['captionPreferences',{}], ['manualOptions',{translate:true,live:true}]];
                const safe = [['phrase',{}], ['edit',{}], ['post',{telemetry:true}],
                    ['manualOptions',{translate:false}], ['stopCaptions',{}]];
                const dispatch = blocked.every(([name,data]) => requiresPhone(snapshot,name,data)) &&
                    safe.every(([name,data]) => !requiresPhone(snapshot,name,data));
                const live = {...snapshot, live:true};
                const stop = {translate:true, live:false, split:live.split};
                const stopOnly = !requiresPhone(live,'manualOptions',stop) &&
                    requiresPhone(live,'manualOptions',{...stop,split:!stop.split});
                snapshot = {...snapshot,translate:false};
                renderChat(snapshot);
                const plain = !$('sendManual').disabled && !$('live').disabled && $('translate').disabled;
                snapshot = {...snapshot, offline:{...real.offline,asrCloud:true,mtCloud:false}};
                renderChat(snapshot);
                renderCaptions(snapshot);
                const speech = !$('translate').disabled && $('captionPreferences').disabled &&
                    requiresPhone(snapshot,'captionPreferences',{}) &&
                    $('captionPrivacy').textContent.includes(t('在线识别会上传声音，翻译在手机上完成。'));
                renderCaptions({...snapshot,offline:{...snapshot.offline,mtCloud:true}});
                const both = $('captionPrivacy').textContent.includes(t('在线识别和翻译会上传声音和文字。'));
                renderCaptions({...snapshot,offline:{...snapshot.offline,mt:{...snapshot.offline.mt,ready:false}}});
                const mixed = $('voiceReady').textContent === t('待安装') &&
                    $('voiceHint').textContent === t('请在模型中心补齐离线模型。');
                snapshot = {...real, translate:true, offline:{...real.offline, asrCloud:false, mtCloud:false,
                    asrLan:true, mtLan:true, mt:{...real.offline.mt,ready:true}, asr:{...real.offline.asr,ready:true}}};
                renderChat(snapshot);
                renderCaptions(snapshot);
                const lan = $('captionPreferences').disabled && $('voiceReady').textContent === t('局域网模型') &&
                    $('translationInfo').textContent === serviceHint(snapshot) &&
                    requiresPhone(snapshot,'configureTranslation',{}) && requiresPhone(snapshot,'post',{telemetry:false}) &&
                    requiresPhone(snapshot,'edit',{realtime:true}) && !requiresPhone(snapshot,'edit',{realtime:false});
                renderCaptions({...snapshot,offline:{...snapshot.offline,mt:{...snapshot.offline.mt,ready:false}}});
                const lost = $('voiceReady').textContent === t('已断开');
                return {locked,dispatch,stopOnly,plain,speech,both,mixed,lan,lost};
            } finally {
                snapshot = real;
                renderChat(snapshot);
                renderCaptions(snapshot);
                updateLanguage();
                syncPickers();
            }
        }''')
        assert all(status.values()), status

    def queued_estimate():
        # Start both calls in the same turn so the read-only quote queues behind the edit.
        # All responses are local fixtures. Never change text or start a transfer on the phone.
        done = page.evaluate('''async () => {
            const original = api, seen = [];
            const {uiLanguage,...state} = snapshot;
            const quote = {title:'Preview',plan:{gguf:0},download:32,required:64,free:128,sufficient:true};
            try {
                api = async ({action}) => {
                    seen.push(action);
                    return {ok:true, json:async () => action === 'estimate' ? quote : state};
                };
                const saving = request('edit',inputFrom(snapshot),true);
                const review = reviewDownload({runtime:'gguf'});
                await Promise.all([saving,review]);
                return seen.join(',') === 'edit,estimate' && $('confirm').open &&
                    $('confirmTitle').textContent.includes(quote.title);
            } finally {
                api = original;
                if ($('confirm').open) $('confirm').close();
            }
        }''')
        assert done, 'A queued download estimate must reach its confirmation dialog'

    def model_preview():
        # Use synthetic states and intercept every request, including the download estimate.
        # The preview never changes phone preferences or starts a real transfer.
        status = page.evaluate('''async () => {
            const real = snapshot, original = request, calls = [];
            const oldTask = $('mtChoices').hidden ? 'asr' : 'mt';
            const scroll = $('voiceModels').scrollTop;
            const models = real.offline.models.map(m => ({...m,phase:'READY',supported:true,imports:[],
                canPause:false,error:'',device:m.backend.startsWith('QNN')?'NPU':'CPU',selected:m.backend==='CPU'}));
            const cpu = models.find(m => m.backend === 'CPU');
            const qnn = models.find(m => m.backend === 'QNN_LITE');
            const sense = models.find(m => m.backend === 'SENSE_VOICE');
            const translators = models.filter(m => m.backend === 'MT');
            const [mt,...alternatives] = translators;
            mt.selected = true;
            const row = m => modelCards.get(m.id);
            const device = (m,d) => row(m).querySelector('[data-device='+d+']');
            const primary = m => row(m).querySelector('.modelAction');
            const devices = m => row(m).querySelector('.modelDevices');
            const notice = m => row(m).querySelector('.modelNotice');
            const locked = m => !devices(m).querySelector('button:enabled') && primary(m).disabled;
            const setup = {allowed:true, blocked:false, asrCloud:false, mtCloud:false, gpuSupported:true,
                npuSupported:true, npuReady:true, npuDownloadId:null, checkingModel:'', failedModel:'',
                models, captionPack:[], backend:'CPU', speechDevice:'CPU', textDevice:'CPU', textModel:mt.id,
                asr:{...real.offline.asr,canWarm:true,ready:true,state:'COLD'},
                mt:{...real.offline.mt,canWarm:true,ready:true,state:'COLD'}};
            const update = (changes={}) => {
                snapshot = {...real,foreground:true,offline:{...real.offline,...setup,...changes}};
                renderModels(snapshot);
            };
            const validSize = () => {
                const panel = $('voiceModels');
                const visible = selector => [...panel.querySelectorAll(selector)].filter(node => node.offsetWidth);
                const buttons = visible('.modelDevices button, #modelTasks button');
                return panel.scrollWidth <= panel.clientWidth+1 && buttons.every(node =>
                    node.offsetHeight >= 40 && node.offsetWidth >= 44 &&
                    node.scrollWidth <= node.clientWidth+1 && node.scrollHeight <= node.clientHeight+1) &&
                    visible('.modelDevices').every(group => {
                        const choices = [...group.children].filter(node => !node.hidden);
                        const box = group.getBoundingClientRect();
                        const title = group.parentNode.querySelector('h4').getBoundingClientRect();
                        return box.left >= 0 && box.right <= innerWidth &&
                            (innerWidth > 450 || title.bottom < box.top) &&
                            choices.every(choice => choice.offsetTop === choices[0].offsetTop);
                    });
            };
            try {
                request = (action,data) => calls.push([action,data?.offline,data?.device]);
                update();
                showModelTask('asr');
                const choices = device(cpu,'CPU').disabled && !device(cpu,'VULKAN').disabled &&
                    device(cpu,'CPU').getAttribute('aria-pressed') === 'true' && !primary(qnn).disabled &&
                    !primary(sense).disabled && devices(sense).hidden && devices(qnn).hidden &&
                    !device(cpu,'HEXAGON').disabled && device(cpu,'HEXAGON').offsetWidth >= 44 &&
                    primary(cpu).hidden && !$('asrWarm').disabled && validSize() &&
                    ['Vulkan','Hexagon','QNN'].every(name => $('deviceGuide').textContent.includes(name));
                device(cpu,'VULKAN').click();
                device(cpu,'HEXAGON').click();
                primary(qnn).click();
                primary(sense).click();
                update({speechDevice:'HEXAGON', models:models.map(m => m===cpu ? {...m,device:'HEXAGON'} : m)});
                const speechNpu = device(cpu,'HEXAGON').getAttribute('aria-pressed') === 'true' &&
                    device(cpu,'HEXAGON').disabled && !device(cpu,'CPU').disabled && validSize();
                update();
                showModelTask('mt');
                const text = device(mt,'CPU').disabled && alternatives.every(m => !device(m,'CPU').disabled) &&
                    translators.every(m => !device(m,'VULKAN').disabled && !device(m,'HEXAGON').disabled &&
                        device(m,'HEXAGON').offsetWidth >= 44) && !$('mtWarm').disabled && validSize() &&
                    !$('deviceGuide').textContent.includes('QNN') && $('mtHint').textContent.includes('Q4') &&
                    $('mtHint').textContent.includes('Q3');
                for (const m of alternatives) device(m,'CPU').click();
                for (const m of translators) device(m,'VULKAN').click();
                for (const m of translators) device(m,'HEXAGON').click();
                // Changing the device must never start an implicit transfer. Keep the last selection during checks.
                update({blocked:true, checkingModel:mt.id, mt:{...setup.mt,ready:false}});
                renderCaptions(snapshot);
                const checking = devices(mt).getAttribute('aria-busy') === 'true' &&
                    notice(mt).textContent === t('正在用内置样例测试加速，通过后自动切换。') &&
                    $('modelPermission').textContent === t('手机正在试运行模型，请稍候。') &&
                    $('voiceReady').textContent === t('试运行中…') && !notice(mt).classList.contains('warn') &&
                    models.every(locked) && $('mtWarm').disabled && $('asrWarm').disabled && validSize();
                device(mt,'HEXAGON').click();
                update({failedModel:mt.id});
                const failed = devices(mt).getAttribute('aria-busy') === 'false' &&
                    notice(mt).textContent === t('加速测试未通过，已保留原来的运行方式。') &&
                    notice(mt).classList.contains('warn') && device(mt,'CPU').getAttribute('aria-pressed') === 'true' &&
                    !device(mt,'HEXAGON').disabled && validSize();
                update({textDevice:'HEXAGON', models:models.map(m => m===mt ? {...m,device:'HEXAGON'} : m)});
                const textNpu = device(mt,'HEXAGON').getAttribute('aria-pressed') === 'true' &&
                    device(mt,'HEXAGON').disabled && !device(mt,'CPU').disabled &&
                    !notice(mt).textContent && !notice(mt).classList.contains('warn') && validSize();
                device(mt,'CPU').click();
                // Selection and the task summary follow the full model ID.
                const selection = translators.every(chosen => {
                    update({textModel:chosen.id, mt:{...setup.mt,label:chosen.engine},
                        models:models.map(m => m.backend==='MT' ? {...m,selected:m===chosen} : m)});
                    return $('mtStatus').textContent === chosen.title && validSize() &&
                        translators.every(m => row(m).classList.contains('current') === (m===chosen) &&
                            device(m,'CPU').getAttribute('aria-pressed') === String(m===chosen));
                });
                const label = 'Provider <cloud> / model-name';
                update({mtCloud:true,mt:{...setup.mt,label}});
                const mtLocked = translators.every(locked) &&
                    $('mtWarm').disabled && !device(cpu,'HEXAGON').disabled && $('mtState').textContent === label &&
                    !$('mtState').firstElementChild;
                device(mt,'HEXAGON').click();
                update({asrCloud:true});
                const asrLocked = locked(qnn) && locked(sense) && locked(cpu) && $('asrWarm').disabled &&
                    alternatives.every(m => !device(m,'HEXAGON').disabled);
                update({allowed:false});
                const ungranted = models.every(locked) && $('asrWarm').disabled && $('mtWarm').disabled;
                device(mt,'HEXAGON').click();
                update({npuSupported:false});
                const noNpu = device(mt,'HEXAGON').disabled && device(mt,'HEXAGON').hidden &&
                    !device(mt,'VULKAN').disabled && !primary(qnn).disabled &&
                    !$('deviceGuide').textContent.includes('Hexagon') && validSize();
                device(mt,'HEXAGON').click();
                update({gpuSupported:false});
                const noGpu = device(mt,'VULKAN').disabled && device(mt,'VULKAN').hidden &&
                    !device(mt,'HEXAGON').disabled && !$('deviceGuide').textContent.includes('Vulkan') && validSize();
                update({gpuSupported:false,npuSupported:false});
                const cpuOnly = alternatives.every(m => devices(m).hidden && !primary(m).hidden && !primary(m).disabled) &&
                    $('deviceGuide').textContent === t('这台手机上的 GGUF 模型使用 CPU。') && validSize();
                primary(alternatives[0]).click();
                update({blocked:true});
                const blocked = $('mtWarm').disabled && models.every(locked);
                update({models:models.map(m => m===qnn ? {...m,phase:'DOWNLOADING',canPause:true} : m)});
                const queue = !$('modelTransfer').hidden && !$('pauseAllModels').disabled;
                $('pauseAllModels').click();
                // Simulate a clean install even when a test phone has every dependency.
                // Single-model, combined and direct runtime controls must agree, with
                // no ZIP, user-selected URI or model file crossing the web interface.
                const runtime = real.runtimes.find(r => r.inferenceRuntime && r.id === 'gguf');
                const archive = {name:'PocketOSC-engine-000000000000-arm64.zip',bytes:8612345};
                const renderRuntime = (local,allowed) => {
                    const missing = {phase:'MISSING',imports:local ? [runtime.id] : [],canPause:false,
                        installed:false,removable:false,disk:0,resumable:false,error:'',bytes:0};
                    snapshot = {...real,engineArchive:local ? archive : undefined,
                        runtimes:real.runtimes.map(r => r===runtime ? {...r,...missing} : r),
                        offline:{...real.offline,...setup,allowed,captionPack:[cpu.id,mt.id],
                            models:models.map(m => m===cpu || m===mt ? {...m,...missing} : m)}};
                    renderModels(snapshot);
                };
                renderRuntime(true,true);
                const engineRows = [cpu,mt,runtime];
                const guide = $('voiceEngineGuide').textContent;
                const needed = runtimeList(snapshot,[runtime.id]);
                const fileOnly = engineRows.every(item => primary(item).disabled &&
                    primary(item).textContent === t('手机导入') &&
                    row(item).querySelector('.engineImport').textContent.includes(needed)) &&
                    !row(runtime).querySelector('.transfer').textContent &&
                    row(mt).querySelector('.more').textContent.includes(size(mt.total-runtime.total)) &&
                    $('captionPack').hidden && $('captionPack').disabled &&
                    guide.includes(archive.name) && guide.includes(size(archive.bytes)) &&
                    guide.split(needed).length === 2 && $('sharedEngineGuide').textContent.includes(archive.name) &&
                    !primary(sense).disabled && validSize();
                for (const item of engineRows) primary(item).click();
                $('captionPack').click();
                renderRuntime(false,false);
                const ungrantedRuntime = engineRows.every(item => primary(item).disabled) && $('captionPack').hidden;
                renderRuntime(false,true);
                const onlineRuntime = engineRows.every(item => !primary(item).disabled &&
                    !row(item).querySelector('.engineImport').textContent) &&
                    !$('captionPack').hidden && !$('captionPack').disabled && !$('voiceEngineGuide').textContent;
                // On builds without a separate extension, reuse one existing runtime card as a fixture.
                const htp = real.runtimes.find(item => item.id === real.offline.npuDownloadId) || runtime;
                const total = 6*1024*1024;
                function extension(phase, allowed=true, selected=false) {
                    const installed = phase === 'READY';
                    const bytes = installed ? total : phase === 'DOWNLOADING' ? total/2 : 0;
                    snapshot = {...real,engineArchive:undefined,
                        runtimes:real.runtimes.map(r => r===htp ? {...r,phase,bytes,ownBytes:bytes,total,installed,selected,
                            removable:installed,imports:[],error:'',canPause:phase==='DOWNLOADING'} : r),
                        offline:{...real.offline,...setup,npuReady:installed,npuDownloadId:htp.id,allowed}};
                    renderModels(snapshot);
                }
                const accel = device(mt,'HEXAGON');
                extension('MISSING',false);
                const addOnLocked = accel.disabled && primary(htp).disabled;
                accel.click();
                extension('MISSING');
                const noSwitch = !accel.disabled && !primary(htp).disabled && !primary(qnn).disabled &&
                    !device(mt,'VULKAN').disabled && device(mt,'CPU').getAttribute('aria-pressed') === 'true' &&
                    accel.querySelector('svg').getBoundingClientRect().width > 0 &&
                    accel.getAttribute('aria-label').includes(size(total)) && validSize();
                const downloads = [], plan = {[htp.id]:0};
                request = (action,data) => {
                    downloads.push([action,data.runtime,data.plan]);
                    if (action === 'estimate') return {title:htp.title,download:total,required:total*2,
                        free:total*10,sufficient:true,plan};
                };
                accel.click();
                await Promise.resolve();
                const quoteOnly = $('confirm').open && $('confirmTitle').textContent.includes(htp.title) &&
                    $('confirmPreview').textContent.includes(size(total)) && downloads.length === 1 &&
                    !$('confirmInfo').textContent.includes('Qualcomm AI Stack License');
                extension('MISSING',false);
                const revoked = () => !$('confirm').open &&
                    $('modelError').textContent === t('请在应用的网页控制中允许管理模型和扩展。');
                const grantLost = revoked();
                extension('MISSING');
                accel.click();
                await Promise.resolve();
                $('accept').click();
                extension('DOWNLOADING');
                const downloading = accel.disabled && !device(mt,'VULKAN').disabled && !primary(qnn).disabled &&
                    accel.getAttribute('aria-label').includes('50%') && validSize();
                accel.click();
                row(htp).querySelector('.cancelTransfer').click();
                const cancelOpened = $('confirm').open;
                extension('DOWNLOADING',false);
                const cancelLost = cancelOpened && revoked();
                extension('READY',true,true);
                const addOnReady = !accel.disabled && !accel.querySelector('svg').getBoundingClientRect().width &&
                    row(htp).querySelector('.remove').hidden && primary(htp).textContent === t('已选用') &&
                    JSON.stringify(downloads) === JSON.stringify([
                        ['estimate',htp.id,null],['estimate',htp.id,null],['download',htp.id,plan]]);
                extension('READY');
                const canRemove = !row(htp).querySelector('.remove').hidden;
                row(htp).querySelector('.remove').click();
                const removeOpened = $('confirm').open;
                extension('READY',false);
                const removeLost = removeOpened && revoked();
                extension('READY');
                const menu = {zh:'设置 → 关于 PocketOSC → 开源许可与模型来源',
                    en:'Settings → About PocketOSC → Licenses and model sources',
                    ja:'設定 → PocketOSC について → ライセンスとモデルの出典',
                    ko:'설정 → PocketOSC 정보 → 라이선스 및 모델 출처'}[pocketLocale.language];
                let license = true;
                for (const [key,required] of [[{runtime:'qnn'},true],[{runtime:'qnn-v81'},true],
                    [{offline:qnn.id},true],[{offline:qnn.id},false],[{runtime:'qnn-asr'},false]]) {
                    request = (action,data) => {
                        if (action !== 'estimate' || data !== key) throw Error('Unexpected license preview request');
                        return {title:'QNN',download:total,required:total*2,free:total*10,
                            sufficient:true,qnnLicense:required};
                    };
                    await reviewDownload(key);
                    const info = $('confirmInfo').textContent;
                    license &&= $('confirm').open && !$('accept').disabled &&
                        info.includes('Qualcomm AI Stack License') === required &&
                        info.includes('QNN 2.53.0') === required && info.includes(menu) === required;
                    if (required) {
                        const dialog = $('confirm'), preview = $('confirmPreview');
                        dialog.style.maxHeight = '180px';
                        license &&= dialog.getAttribute('aria-describedby') === 'confirmPreview confirmInfo' &&
                            preview.scrollHeight <= preview.clientHeight + 1 && dialog.scrollHeight > dialog.clientHeight;
                        dialog.scrollTop = dialog.scrollHeight;
                        license &&= $('accept').getBoundingClientRect().bottom <= dialog.getBoundingClientRect().bottom + 1;
                        dialog.style.removeProperty('max-height');
                    }
                    $('confirm').querySelector('[data-cancel]').click();
                }
                const warmRequests = [];
                request = (action, data) => warmRequests.push([action,data.speech,data.model,data.previous,data.enabled]);
                update({asr:{...setup.asr,automatic:false},mt:{...setup.mt,automatic:false}});
                for (const task of ['asr','mt']) {
                    showModelTask(task);
                    $(task+'Warm').click();
                    $(task+'Auto').click();
                }
                const warm = JSON.stringify(warmRequests) === JSON.stringify([
                    ['warmModel',true,setup.backend,false,null], ['autoWarm',true,setup.backend,false,true],
                    ['warmModel',false,mt.id,false,null], ['autoWarm',false,mt.id,false,true]]);
                const expected = [['selectModel',cpu.id,'VULKAN'], ['selectModel',cpu.id,'HEXAGON'],
                    ['selectModel',qnn.id,'NPU'],
                    ['selectModel',sense.id,'CPU'], ...alternatives.map(m => ['selectModel',m.id,'CPU']),
                    ...translators.map(m => ['selectModel',m.id,'VULKAN']),
                    ...translators.map(m => ['selectModel',m.id,'HEXAGON']), ['selectModel',mt.id,'CPU'],
                    ['selectModel',alternatives[0].id,'CPU'], ['pauseAllModels',null,null]];
                const actions = JSON.stringify(calls) === JSON.stringify(expected);
                return {choices,speechNpu,text,checking,failed,textNpu,selection,mtLocked,asrLocked,warm,
                    addOnLocked,noSwitch,quoteOnly,downloading,addOnReady,canRemove,license,grantLost,cancelLost,removeLost,
                    ungranted,noNpu,noGpu,cpuOnly,blocked,queue,fileOnly,ungrantedRuntime,onlineRuntime,actions};
            } finally {
                if ($('confirm').open) $('confirm').close();
                request = original;
                snapshot = real;
                renderCaptions(snapshot);
                showModelTask(oldTask);
                $('voiceModels').scrollTop = scroll;
            }
        }''')
        assert all(status.values()), status

    def caption_preview(language):
        # Render only. No microphone permission or start request is involved.
        started, listening, notice, cancel, controls = page.evaluate('''() => {
            try {
                const voice = {...snapshot.voice,active:true,capturing:false};
                renderCaptions({...snapshot,voice});
                const starting = $('voiceCard').dataset.state === 'STARTING' && $('micState').textContent;
                renderCaptions({...snapshot,voice:{...voice,capturing:true}});
                return [starting,$('micState').textContent,$('micRule').textContent,
                    $('stopVoiceNote').textContent, !$('stopVoice').hidden && !$('stopVoiceNote').hidden &&
                    $('captionPreferences').disabled && $('voiceCard').dataset.state === 'ACTIVE'];
            } finally { renderCaptions(snapshot) }
        }''')
        clues = {'zh':('启动','持续','静音','取消'), 'ja':('起動','翻訳','ミュート','取り消'),
                 'ko':('시작','번역','음소거','취소'), 'en':('Starting','listening','mute','cancel')}
        labels = (started, listening, notice, cancel)
        assert controls and started and all(word in line for word, line in zip(clues[language], labels)), (language, labels)
        assert page.evaluate('''() => {
            try {
                const voice = {...snapshot.voice, active:true, capturing:false, inputSilenced:true,
                    followGameMic:true, gameMic:'WAITING'};
                renderCaptions({...snapshot, voice});
                return $('voiceCard').dataset.state === 'WAITING' && !$('stopVoice').hidden &&
                    $('voicePhase').textContent === t('等待麦克风') &&
                    $('micState').textContent === t('系统已暂停麦克风输入') &&
                    $('voiceHint').textContent === t('麦克风恢复后，字幕会按当前设置继续公开发送。');
            } finally { renderCaptions(snapshot) }
        }''')
        assert page.evaluate('''() => {
            try {
                const states = {OPEN:t('游戏已开麦 · 正在识别'), MUTED:t('游戏已静音 · 暂停接收新语音'),
                    WAITING:t('等待读取游戏麦克风状态')};
                return Object.entries(states).every(([gameMic, label]) => {
                    renderCaptions({...snapshot, voice:{...snapshot.voice,active:true,capturing:true,
                        gameMic,followGameMic:true,onlineNotice:'<fixture>'}});
                    return $('micState').textContent === label && $('followGameMic').checked &&
                        $('followGameMic').disabled && !$('onlineNotice').hidden &&
                        $('onlineNotice').textContent === '<fixture>' && !$('onlineNotice').children.length;
                });
            } finally { renderCaptions(snapshot) }
        }''')
        expect(element('#stopVoice')).to_be_hidden()

    def framing_preview(language):
        # Preview the ready-to-frame guidance even on devices without a pose model.
        text = page.evaluate('''() => {
            try {
                const downloads = snapshot.downloads.map(item => ({...item,phase:'READY'}));
                renderTracking({...snapshot,downloads,cameraOpen:false,cameraSupported:true,
                                foreground:true,cameraAllowed:true});
                return $('hint').textContent;
            } finally { renderTracking(snapshot) }
        }''')
        clues = {'zh':('全身','俯拍','广角'), 'ja':('全身','高い位置','広角'),
                 'ko':('전신','높은 곳','광각'), 'en':('whole body','higher','wide-angle')}
        assert all(word in text for word in clues[language]), (language, text)

    def type_and_touch_sizes():
        sizes = page.evaluate('''() => {
            const size = selector => parseFloat(getComputedStyle(document.querySelector(selector)).fontSize);
            const height = selector => document.querySelector(selector).getBoundingClientRect().height;
            return [size('html'), size('#pageTitle'), size('#editor'), size('#manualCount'), size('nav button'),
                height('#sendManual'), height('nav button'), height('#live')];
        }''')
        base, title, editor_size, counter, label, send, nav, switch = sizes
        assert 14.5 <= base < 16 and base < title <= 30, sizes
        assert 14 <= editor_size <= 16 and counter >= 12 and label >= 11, sizes
        assert send >= 44 and nav >= 44 and switch >= 40, sizes

    def compact_style(selector, active, scheme):
        control = element(selector)
        background = ('rgb(0, 121, 99)' if active else
                      'rgb(48, 53, 60)' if scheme == 'dark' else 'rgb(233, 237, 242)')
        expect(control).to_have_css('background-color', background)
        expect(control).to_have_css('border-top-width', '0px')
        expect(control).to_have_css('border-top-left-radius', '10px')
        expect(control).to_have_css('height', '32px')
        expect(control).to_have_css('transition-duration', '0.18s, 0.18s')
        if active:
            expect(control).to_have_css('color', 'rgb(255, 255, 255)')

    def lens():
        return element('nav').evaluate('''el => {
            const style = getComputedStyle(el,'::before');
            const m = new DOMMatrixReadOnly(style.transform);
            return {x:m.e/parseFloat(style.width), width:m.a, height:m.d, animation:style.animationName};
        }''')

    def touch_navigation():
        # Dispatch browser input so implicit touch capture, cancellation, and native
        # scrolling run through Chromium instead of invoking our handlers directly.
        page.set_viewport_size({'width':390,'height':844})
        page.evaluate('window.scrollTo(0,0)')
        session = page.context.new_cdp_session(page)
        session.send('Emulation.setTouchEmulationEnabled', {'enabled':True, 'maxTouchPoints':2})

        def touch(kind, x=None, y=None):
            points = [] if x is None else [{'x':x,'y':y,'id':1}]
            session.send('Input.dispatchTouchEvent', {'type':'touch'+kind, 'touchPoints':points})

        def slide(y, *xs):
            touch('Start',xs[0],y)
            for x in xs[1:]:
                touch('Move',x,y)

        try:
            y = element('#deviceCard').bounding_box()['y']+55
            slide(y,270,225,140)
            expect(element('nav.swiping .preview')).to_have_attribute('data-page','tracking')
            expect(element('nav')).to_have_attribute('data-current','quest')
            expect(element('#pageTitle')).to_have_text('监控')
            expect(element('.outgoingTitle')).to_have_text('追踪')
            expect(element('#tracking')).to_be_hidden()
            cursor = lens()
            assert 2.5 < cursor['x'] < 2.9 and cursor['width'] == cursor['height'] == 1, cursor
            if screenshots:
                page.screenshot(path=screenshots/'swipe-preview.png')
            touch('Cancel')
            expect(element('nav.swiping, nav.rebounding, .outgoingTitle')).to_have_count(0)
            expect(element('nav')).to_have_attribute('data-current','quest')
            slide(y,270,210,135,237)
            touch('End')
            expect(element('nav')).to_have_attribute('data-current','quest')
            slide(y,270,210,135)
            touch('End')
            expect(element('nav')).to_have_attribute('data-current','tracking')
            cursor = lens()
            assert cursor['width'] == cursor['height'] == 1 and cursor['animation'] == 'none', cursor
            slide(86,20,75,190)  # Leave system edge gestures alone.
            touch('End')
            expect(element('nav')).to_have_attribute('data-current','tracking')
            rect = element('#height').bounding_box()
            slide(rect['y']+15,rect['x']+40,190,115)
            touch('End')
            expect(element('nav')).to_have_attribute('data-current','tracking')
            tab('text')
            element('#editor').fill('手势测试草稿')
            element('#editor').blur()
            # A long strip should scroll independently, without dispatching a phrase.
            element('#phraseButtons').evaluate('''strip => {
                const spacer = document.createElement('span');
                spacer.id = 'scrollProbe';
                spacer.style.minWidth = '700px';
                spacer.style.height = '36px';
                strip.append(spacer);
            }''')
            rect = element('#phraseButtons').bounding_box()
            slide(rect['y']+16,rect['x']+155,rect['x']+105,rect['x']+25)
            touch('End')
            page.wait_for_function("document.querySelector('#phraseButtons').scrollLeft > 0")
            expect(element('nav')).to_have_attribute('data-current','text')
            element('#scrollProbe').evaluate('el => el.remove()')
            history = element('#history').bounding_box()
            slide(history['y']+30,270,190,115)
            touch('End')
            expect(element('nav')).to_have_attribute('data-current','captions')
            tab('text')
            expect(element('#editor')).to_have_value('手势测试草稿')
            click('#clear')
            tab('quest')

            # Scroll the speech list in both directions, then tap every category.
            page.set_viewport_size({'width':390,'height':540})
            click('#modelHub')
            dialog = element('#modelsDialog')
            dialog.evaluate('async el => { await Promise.all(el.getAnimations().map(a => a.finished)) }')
            rect = model_panel('voice').bounding_box()
            x, y = rect['x'] + 30, rect['y'] + 40
            touch('Start',x,y+150)
            touch('Move',x,y+80)
            touch('Move',x,y)
            page.wait_for_function("document.querySelector('#voiceModels').scrollTop > 10")
            touch('Cancel')
            touch('Start',x,y)
            touch('Move',x,y+80)
            touch('Move',x,y+235)
            touch('End')
            page.wait_for_function("document.querySelector('#voiceModels').scrollTop === 0")
            slide(y+35,280,210,134)
            touch('Cancel')
            model_panel('voice')
            for kind, positions in [('pose',(280,210,134)), ('runtime',(270,196,95)),
                                    ('pose',(100,164,250)), ('voice',(103,165,255))]:
                slide(y+40,*positions)
                touch('End')
                model_panel(kind)
                settle_models()
            # Chromium sometimes omits the compatibility click after a fling.
            # Reproduce it deterministically while keeping native pointer events.
            element('#modelModes').evaluate("""el => {
                el.__dropClick = e => { if (e.isTrusted) e.stopImmediatePropagation() };
                el.addEventListener('click', el.__dropClick, true);
            }""")
            box = element('#poseMode').bounding_box()
            touch('Start',box['x'] + box['width']/2,box['y'] + box['height']/2)
            touch('Cancel')
            model_panel('voice')
            for kind in ('pose','runtime','voice','voice','pose','voice','runtime','pose'):
                selector = f'[data-kind={kind}]'
                can_reach(selector,scroll=False)
                box = element(selector).bounding_box()
                touch('Start',box['x'] + box['width']/2,box['y'] + box['height']/2)
                touch('End')
                model_panel(kind)
            element('#modelModes').evaluate("""el => {
                el.removeEventListener('click', el.__dropClick, true);
                delete el.__dropClick;
            }""")
            settle_models()
            can_reach('#modelsDialog [data-cancel]',scroll=False)
            grip = element('#modelGrip').bounding_box()
            x, y = grip['x'] + grip['width']/2, grip['y'] + grip['height']/2
            touch('Start',x,y)
            touch('Move',x,y+66)
            touch('Cancel')
            settle_models()
            expect(dialog).to_be_visible()
            touch('Start',x,y)
            touch('Move',x,y+40)
            touch('Move',x,y+100)
            touch('End')
            expect(dialog).to_be_hidden()
            expect(element('nav')).to_have_attribute('data-current','quest')
        finally:
            session.send('Emulation.setTouchEmulationEnabled', {'enabled':False})
            session.detach()

    def read_osc():
        data = receiver.recv(2048)
        assert len(data) % 4 == 0
        fields = [part.decode() for part in data.split(b'\0') if part]
        if fields[0] == '/chatbox/typing':
            assert fields[1:] in ([',T'], [',F']), fields
            return None
        return fields

    def assert_no_chat(stage):
        # Never drain an unexpected draft. Fail at the first unexpected packet.
        receiver.setblocking(False)
        try:
            while True:
                fields = read_osc()
                assert fields is None, (stage, fields)
        except BlockingIOError:
            pass

    def packet(tags, text=None, timeout=5):
        deadline = monotonic() + timeout
        while True:
            receiver.settimeout(max(0.01, deadline - monotonic()))
            fields = read_osc()
            if fields is not None:
                break
            assert monotonic() < deadline, 'Only typing indicators received'
        assert fields[:2] == ['/chatbox/input', tags], fields
        if text is not None:
            assert fields[2] == text, fields
        return fields[2]

    def command(body):
        return page.evaluate('''body => fetch('/api', {method:'POST', headers:{'Content-Type':'application/json'},
              body:JSON.stringify(body)}).then(r => r.json())''', body)

    def wait_for_language(code):
        # After a reload the page policy may block wait_for_function's in-page eval.
        deadline = monotonic() + 8
        while page.evaluate('() => snapshot.uiLanguage') != code:
            assert monotonic() < deadline, f'Controller language did not settle on {code}'
            page.wait_for_timeout(50)

    def wait_for_state(predicate, timeout=5):
        deadline = monotonic() + timeout
        while True:
            state = command({'action': 'state'})
            if predicate(state):
                return state
            assert monotonic() < deadline, 'Phone did not reach the expected state'
            page.wait_for_timeout(100)

    page.goto(url)
    expect(element('#console')).to_be_visible(timeout=8000)
    expect(element('#destination')).to_have_text('未设置')
    expect(element('#net')).to_have_text('手机已连接')
    initial = command({'action': 'state'})
    assert initial['address'] == ''
    assert not initial['voice']['active'] and not initial['offline']['allowed']
    expect(element('#text')).to_be_visible()
    expect(element('#quest')).to_be_hidden()
    expect(element('nav')).to_have_attribute('data-current', 'text')
    assert element('nav button').all_text_contents() == ['聊天', '字幕', '监控', '追踪', '设置']
    expect(element('html')).to_have_attribute('lang', 'zh-CN')
    assert element('nav [data-page=captions]').evaluate('''button => {
        button.click();
        const nav = button.closest('nav');
        const lens = getComputedStyle(nav,'::before');
        return lens.backgroundColor === 'rgb(20, 62, 52)' && lens.transitionDuration === '0.28s' &&
            ['.outgoingTitle','#pageTitle','#captions'].every(selector =>
                document.querySelector(selector)?.getAnimations().some(a => a.effect.getTiming().duration === 280));
    }'''), 'The old title, new title, active page and navigation glass should move together'
    element('nav [data-page=captions]').press('ArrowLeft')
    element('nav [data-page=text]').press('ArrowRight')
    expect(element('#pageTitle')).to_have_text('字幕')
    expect(element('#captions')).to_be_visible()
    expect(element('#stopVoice')).to_be_hidden()
    assert set(initial['voice']) == {'active', 'capturing', 'ticket', 'caption', 'preferences', 'followGameMic',
                                     'gameMic', 'onlineNotice', 'inputSilenced'}
    assert initial['voice']['inputSilenced'] is False
    assert initial['voice']['gameMic'] == 'OFF' and not initial['voice']['onlineNotice']
    assert initial['voice']['followGameMic'] is False
    assert initial['voice']['capturing'] is False
    expect(element('#micState')).to_have_text('选择字幕的麦克风')
    assert initial['microphone'] == {'allowed':False,'dictating':False,'captioning':False}
    click('#browserCaptions')
    expect(element('#micHelp')).to_contain_text('允许浏览器麦克风')
    expect(element('#micStart')).to_be_hidden()
    click('#micDismiss')
    assert page.evaluate("""async () => {
        const r = await fetch('/microphone', {method:'POST',
          headers:{'Content-Type':'application/json','X-PocketOSC-Stream':'c'.repeat(32)},
          body:JSON.stringify({action:'start',mode:'dictation'})});
        return (await r.json()).error === 'disabled';
    }""")
    caption_preview('zh')
    expect(element('#followGameMic')).not_to_be_checked()
    click('#followGameMic')
    wait_for_state(lambda s: s['voice']['followGameMic'] and not s['voice']['active'])
    expect(element('#followGameMic')).to_be_checked()
    assert 'error' in command({'action':'followGameMic','previous':False,'enabled':False})
    assert 'error' in command({'action':'followGameMic','previous':True,'enabled':'false'})
    assert command({'action':'followGameMic','previous':True,'enabled':False})['voice']['followGameMic'] is False
    expect(element('#followGameMic')).not_to_be_checked()
    assert 'error' in command({'action':'stopCaptions', 'ticket':'expired'})
    assert 'error' in command({'action':'startCaptions'})
    assert 'error' in command({'action':'startDictation'})
    prefs = initial['voice']['preferences']
    assert prefs == {'targets':['en'], 'original':False, 'labels':False}
    expect(element('#captionLanguages [data-code=en]')).to_be_disabled()
    expect(element('#captionLanguages [data-code=en]')).to_have_css('opacity','1')
    click('#captionLanguages [data-code=ja]')
    expect(element('#languageOrder button')).to_contain_text('日语')
    assert 'error' in command({'action':'captionPreferences', 'previous':prefs, 'preferences':prefs})
    click('#languageOrder button')
    expect(element('#languageOrder button')).to_contain_text('英语')
    expect(element('#captionLanguages [data-code=ja]')).to_have_attribute('data-rank','1')
    click('#captionOriginal')
    click('#captionLabels')
    expect(element('#captionPreferences')).to_be_enabled()
    changed = {'targets':['ja','en'], 'original':True, 'labels':True}
    wait_for_state(lambda state: state['voice']['preferences'] == changed)
    capture('captions-ordered')
    assert 'error' in command({'action':'captionPreferences', 'previous':changed,
                               'preferences':dict(changed, targets=[])})
    assert 'error' in command({'action':'captionPreferences', 'previous':changed,
                               'preferences':dict(changed, targets=['en','en'])})
    click('#captionLanguages [data-code=ja]')
    click('#captionOriginal')
    click('#captionLabels')
    wait_for_state(lambda state: state['voice']['preferences'] == prefs)
    tab('text')
    capture('initial-text')
    click('#firstPhrase')
    expect(element('#phraseDialog')).to_be_visible()
    dialog_glass('#phraseDialog')
    click('#phraseDialog [data-cancel]')
    first, second = [element('nav button').nth(i).bounding_box() for i in (0,2)]
    y = first['y'] + first['height'] / 2
    page.mouse.move(first['x'] + first['width'] / 2, y)
    page.mouse.down()
    page.mouse.move(second['x'] + second['width'] / 3, y, steps=8)
    moving = lens()
    assert moving['width'] > moving['height'] and abs(moving['width']*moving['height']-1.05**2) < .01, moving
    assert element('nav').evaluate("el => el.classList.contains('dragging') && parseFloat(el.style.getPropertyValue('--drag')) > 0")
    expect(element('#text')).to_be_visible()
    expect(element('nav .preview')).to_have_attribute('data-page','quest')
    expect(element('.outgoingTitle')).to_have_text('监控')
    expect(element('#pageTitle')).to_have_text('聊天')
    page.wait_for_function("""() => {
        const m = new DOMMatrixReadOnly(getComputedStyle(document.querySelector('nav'),'::before').transform);
        return Math.abs(m.a-m.d) < .005;
    }""")
    page.mouse.up()
    assert lens()['animation'] == 'release-lens'
    expect(element('nav.rebounding')).to_have_count(0)
    assert abs(lens()['x'] - 2) < .01
    expect(element('nav .preview')).to_have_count(0)
    expect(element('#quest')).to_be_visible()
    expect(element('nav')).to_have_attribute('data-current', 'quest')
    page.set_viewport_size({'width':390, 'height':530})
    page.wait_for_function('document.documentElement.scrollHeight - innerHeight >= 80')
    page.evaluate('window.scrollTo(0, 80)')
    page.wait_for_function('scrollY >= 80')
    expect(element('header')).to_have_css('backdrop-filter', re.compile('blur'))
    expect(element('nav')).to_have_css('backdrop-filter', re.compile('blur'))
    assert page.evaluate('''() => {
        const title = document.querySelector('header').getBoundingClientRect();
        const tabs = document.querySelector('nav').getBoundingClientRect();
        return title.top === 0 && tabs.bottom <= innerHeight && tabs.bottom > innerHeight - 20 &&
            document.querySelector('#deviceCard').getBoundingClientRect().top < title.bottom;
    }'''), 'The header and bottom navigation must stay above scrolled content'
    touch_navigation()
    assert command({'action':'state'})['revision'] == initial['revision']
    page.set_viewport_size({'width':1190, 'height':780})
    page.evaluate('window.scrollTo(0, 0)')
    print('PASS connection, elastic navigation drag, touch paging, native scrolling and cancellation', flush=True)
    port = receiver.getsockname()[1]
    click('#target')
    for address in ('192.168.0.256', '192.168.001.2', '1.2.3.4', '172.32.0.1', 'quest.local'):
        element('#address').fill(address)
        expect(element('#setTarget')).to_be_disabled()
        expect(element('#address')).to_have_attribute('aria-invalid', 'true')
        expect(element('#targetTip')).to_contain_text('IPv4')
    for address in ('', '10.0.0.2', '172.16.0.1', '172.31.255.21', '192.168.100.125'):
        element('#address').fill(address)
        expect(element('#setTarget')).to_be_enabled()
    capture('target-dark')
    dialog_glass('#addressDialog')
    page.set_viewport_size({'width':320,'height':580})
    page.emulate_media(color_scheme='light')
    capture('target-light')
    assert element('#addressDialog').evaluate('d => d.scrollWidth <= d.clientWidth')
    page.set_viewport_size({'width':1190,'height':780})
    page.emulate_media(color_scheme='dark')
    click('#local')
    expect(element('#address')).to_have_value('127.0.0.1')
    click('#noOsc')
    expect(element('#address')).to_have_value('')
    click('#local')
    element('#port').fill('0')
    expect(element('#setTarget')).to_be_disabled()
    element('#port').fill(str(port))
    click('#setTarget')
    expect(element('#destination')).to_have_text(f'127.0.0.1:{port}')
    element('#adbPort').fill('5036')
    click('#useOscForAdb')
    expect(element('#host')).to_have_value('127.0.0.1')
    expect(element('#adbPort')).to_have_value('5036')
    tab('text')
    expect(element('nav')).to_have_attribute('data-current', 'text')
    assert page.evaluate("getComputedStyle(document.querySelector('nav'),'::before').transform !== 'none'")
    expect(element('#modePicker')).to_be_hidden()
    click('#language')
    expect(element('#saveLanguage')).to_be_disabled()
    open_picker('manualLanguage')
    capture('translation-language-menu')
    page.keyboard.press('End')
    page.keyboard.press('Escape')
    expect(element('#languageDialog')).to_be_visible()
    expect(element('#manualLanguageButton')).to_be_focused()
    dialog_glass('#languageDialog')
    cloud_preview()
    click('#languageDialog [data-models]')
    expect(element('#mtTask')).to_have_attribute('aria-pressed','true')
    expect(element('#mtChoices')).to_be_visible()
    expect(element('#asrChoices')).to_be_hidden()
    dialog_glass('#modelsDialog')
    page.keyboard.press('Escape')
    expect(element('#modelsDialog')).to_be_hidden()
    dialog_glass('#languageDialog')
    expect(element('#saveLanguage')).to_be_disabled()
    choose('manualLanguage','ja')
    click('#manualOriginal')
    capture('text-translation')
    click('#saveLanguage')
    wait_for_state(lambda state: state['translationLanguage'] == 'ja' and state['showOriginal'])
    assert 'error' in command({'action':'configureTranslation','revision':initial['revision'],
                               'language':'en','showOriginal':False})
    click('#language')
    expect(element('#manualLanguage')).to_have_value('ja')
    choose('manualLanguage','en')
    click('#manualOriginal')
    click('#saveLanguage')
    wait_for_state(lambda state: state['translationLanguage'] == 'en' and not state['showOriginal'])
    print('PASS caption privacy and preference conflicts, text translation setup, keyboard navigation', flush=True)
    expect(element('#editor')).to_be_empty()
    expect(element('#sendManual')).to_be_disabled()
    expect(element('#previewBox')).to_be_hidden()
    expect(element('#sendManual')).to_be_visible()
    expect(element('#post')).to_be_hidden()
    editor = element('#editor')
    editor.fill('   ')
    editor.press('Control+Enter')
    expect(element('#confirm')).to_be_hidden()
    expect(element('#sendManual')).to_be_disabled()
    editor.fill('字' * 145)
    expect(editor).to_have_value('字' * 145)
    expect(element('#length')).to_have_text('145 / 144')
    expect(element('#chatStatus')).to_contain_text('智能拆分')
    for selector in ('#sendManual', '#draft', '#repeat'):
        expect(element(selector)).to_be_disabled()
    editor.fill('字' * 513)
    expect(editor).to_have_value('字' * 145)
    expect(element('#editorError')).to_contain_text('512')
    click('#clear')
    expect(editor).to_have_value('')
    expect(editor).to_be_focused()
    expect(element('#editorError')).to_be_empty()
    editor.fill('🌍' * 72)
    expect(element('#length')).to_have_text('144 / 144')
    expect(element('#sendManual')).to_be_enabled()
    editor.fill('行\n' * 8 + '最后一行')
    expect(element('#lines')).to_have_text('9 / 9 行')
    expect(element('#sendManual')).to_be_enabled()
    editor.press('Enter')
    expect(element('#lines')).to_have_text('10 / 9 行')
    expect(element('#chatStatus')).to_contain_text('智能拆分')
    expect(element('#sendManual')).to_be_disabled()
    expect(element('#confirm')).to_be_hidden()
    editor.fill('等下要发的文字')
    tab('quest')
    expect(element('#device')).to_have_text('未连接')
    assert page.evaluate("""() => {
        try {
            for (const gpu of [0, 53, null]) {
                renderMonitor({...snapshot, device:'Phone', connected:true, running:true, cpu:24, gpu, ram:70,
                    heartConnected:true, heartBpm:81});
                const readings = Array.from(document.querySelectorAll('#gauges strong'), e => e.textContent);
                if (readings.join('/') !== ['24%', gpu == null ? '—' : gpu + '%', '70%'].join('/') ||
                    $('memory').textContent.includes('GPU 暂不可读') !== (gpu == null) ||
                    $('device').textContent !== 'Phone' || $('heartRate').textContent !== '81 bpm') return false;
            }
            return true;
        } finally { renderMonitor(snapshot) }
    }""")
    assert element('#telemetry').evaluate('''button => {
        button.click();
        return document.querySelector('#text').getAnimations().some(animation =>
          animation.effect.getKeyframes().some(frame => frame.opacity === '0.42'));
    }'''), 'Expected an animated panel after switching modes'
    compact_style('#tokens button:first-child', False, 'dark')
    expect(element('#monitor')).to_have_attribute('aria-pressed', 'false')
    expect(element('#telemetry')).to_have_attribute('aria-pressed', 'true')
    expect(element('#presets button')).to_have_count(5)
    click('#heartOnly')
    expect(editor).to_have_value('♥ {hr} bpm')
    expect(element('#preview')).to_have_text('♥ — bpm')
    expect(element('#post')).to_be_disabled()
    click('#everything')
    expect(editor).to_have_value(re.compile(r'\{memory\}.*\{hr\}'))
    click('#shortText')
    element('#telemetry').press('ArrowLeft')
    expect(element('#quest')).to_be_visible()
    expect(element('#preview')).to_contain_text('CPU ')
    tab('text')
    expect(editor).to_have_value('等下要发的文字')
    text = 'PocketOSC · 你好 🌍\n{cpu} <b>文字</b>'
    element('#editor').fill(text)
    expect(element('#preview')).to_have_text(text)
    expect(element('#preview b')).to_have_count(0)
    editor.fill('你好，世界 🌍\n等我一下，马上回来！')
    for width, height, scheme in [(1190,780,'dark'),(872,520,'light'),(390,844,'light'),(320,650,'dark')]:
        page.set_viewport_size({'width':width,'height':height})
        page.emulate_media(color_scheme=scheme)
        capture(f'manual-{width}-{scheme}')
        type_and_touch_sizes()
        expect(element('#sendManual')).to_be_in_viewport(ratio=1)
        assert element('#text').evaluate('card => card.scrollWidth <= card.clientWidth')
        assert page.evaluate('''() => {
            const send = document.querySelector('#sendManual').getBoundingClientRect();
            const nav = document.querySelector('nav').getBoundingClientRect();
            return send.bottom < nav.top;
        }'''), 'The send button must remain clear of the navigation bar'
        for switch in ('live', 'split'):
            compact_style(f'#{switch}+span', False, scheme)
    page.set_viewport_size({'width':1190,'height':780})
    page.emulate_media(color_scheme='dark')
    editor.fill(text)
    title_left = element('#pageTitle').bounding_box()['x']
    tab('settings')
    release = element('#latestRelease')
    expect(element('#version')).to_contain_text(page.evaluate('snapshot.version'))
    expect(release).to_have_text('在 GitHub 查看最新版本')
    expect(release).to_have_attribute('href','https://github.com/ccc007ccc/PocketOSC/releases/latest')
    expect(release).to_have_attribute('target','_blank')
    expect(release).to_have_attribute('rel','noopener noreferrer')
    expect(release).to_have_attribute('referrerpolicy','no-referrer')
    assert element('#settingsChooseTarget').bounding_box()['height'] >= 44
    expect(element('#secondsButton')).to_have_css('border-radius', '24px')
    open_picker('seconds')
    capture('interval-menu')
    assert abs(element('#pageTitle').bounding_box()['x'] - title_left) <= 1
    # A click on the backdrop over the phrase editor must only close the menu.
    rect = element('#addPhrase').bounding_box()
    page.mouse.click(rect['x'] + rect['width']/2, rect['y'] + rect['height']/2)
    expect(element('#picker')).to_be_hidden()
    expect(element('#phraseDialog')).to_be_hidden()
    expect(element('#secondsButton')).to_be_focused()
    element('#secondsButton').press('ArrowDown')
    page.keyboard.press('End')
    expect(element('#choices')).to_have_attribute('aria-activedescendant','choice-5')
    page.keyboard.press('Escape')
    expect(element('#seconds')).to_have_value(str(initial['seconds']))
    element('#secondsButton').press('Space')
    page.keyboard.press('3')
    expect(element('#choices')).to_have_attribute('aria-activedescendant','choice-0')
    page.keyboard.press('Enter')
    expect(element('#secondsButton')).to_be_focused()
    expect(element('#seconds')).to_have_value('3')
    expect(element('#sound')).to_be_enabled()
    expect(element('#sound+span')).to_have_css('width', '63px')
    expect(element('#sound+span')).to_have_css('height', '28px')
    expect(element('#sound+span')).to_have_css('background-color', 'rgb(48, 53, 60)')
    element('#secondsButton').press('Shift+Tab')
    expect(element('#sound')).to_be_focused()
    expect(element('#sound+span')).to_have_css('outline-width', '3px')
    element('#sound').press('Space')
    expect(element('#sound')).to_be_checked()
    expect(element('#sound+span')).to_have_css('background-color', 'rgb(0, 121, 99)')
    expect(element('#addPhrase')).to_be_enabled()
    click('#addPhrase')
    phrase = '马上回来 🌍'
    element('#phraseText').fill(phrase)
    click('#savePhrase')
    expect(element('#savedPhrases')).to_contain_text(phrase)
    tab('text')
    expect(editor).to_have_value(text)
    click('#save')
    expect(element('#edited')).to_have_text('与手机同步')
    before = command({'action':'state'})
    assert before['plain'] == text and not before['telemetry'] and before['seconds'] == 3 and before['sound']
    click('#draft')
    packet(',sFT', text)
    expect(element('#chatStatus')).to_contain_text('填入请求')
    editor.dispatch_event('keydown', {'key':'Enter','ctrlKey':True,'isComposing':True})
    expect(element('#confirm')).to_be_hidden()
    expect(element('#history .message')).to_have_count(0)
    editor.press('Control+Enter')
    expect(element('#confirm')).to_be_hidden()
    packet(',sTT', text)
    expect(element('#chatStatus')).to_contain_text('发送一次')
    expect(editor).to_have_value('')
    expect(editor).to_be_focused()
    expect(element('#sendManual')).to_be_disabled()
    expect(element('#history .message')).to_have_count(1)
    expect(element('#history .message b')).to_have_count(0)
    assert command({'action':'state'})['plain'] == ''
    editor.fill(text)
    click('#sendManual')
    packet(',sTT', text)
    expect(element('#history .message')).to_have_count(2)
    assert len(set(element('#history .message').evaluate_all('nodes => nodes.map(n => n.dataset.id)'))) == 2
    expect(element('#history .message button')).to_have_count(2)
    editor.fill(text)
    click('#phraseButtons button')
    packet(',sTT', phrase)
    expect(element('#history .message')).to_have_count(3)
    expect(editor).to_have_value(text)
    click('#repeat')
    expect(element('#confirmPreview')).to_have_text(text)
    dialog_glass('#confirm')
    expect(element('#confirmPreview b')).to_have_count(0)
    click('#confirm [data-cancel]')
    expect(editor).to_have_value(text)
    expect(element('#confirmPreview')).to_be_empty()
    click('#repeat')
    click('#accept')
    packet(',sTT', text)
    started = monotonic()
    expect(element('#editor')).to_be_disabled()
    expect(element('#secondsButton')).to_be_disabled()
    click('#target')
    expect(element('#address')).to_be_disabled()
    click('#addressDialog [data-cancel]')
    assert 'error' in command({'action':'target', 'address':'', 'port':9000})
    tab('tracking')
    packet(',sTT', text)
    interval = monotonic() - started
    assert 2.6 < interval < 3.8, interval
    click('#quickStop')
    expect(element('#quickStop')).to_be_hidden()
    expect(editor).to_have_value(text)
    before = command({'action':'state'})
    assert len(before['history']) == 3
    print('PASS manual draft limits, keyboard, cancellation, one-shot clear and mode switching', flush=True)
    print(f'PASS UTF-8 draft, post, sound, repeat at {interval:.2f}s, lock and stop', flush=True)
    framing_preview('zh')
    click('#poseModels')
    expect(element('#modelsDialog')).to_be_visible()
    expect(element('#models .model')).to_have_count(5)
    expect(element('#models')).to_contain_text('Google GLR v4 Small')
    expect(element('#models')).to_contain_text('MediaPipe Holistic')
    expect(element('#models')).to_contain_text('Fit1')
    expect(element('#runtimes .model')).to_have_count(len(before['runtimes']))
    capture('pose-models')
    expect(element('#modelModes [role=tab]')).to_have_text(['语音翻译','身体追踪','运行库'])
    model_panel('pose')
    expect(element('#poseMode')).to_be_focused()
    page.keyboard.press('ArrowRight')
    expect(element('#runtimeMode')).to_be_focused()
    model_panel('runtime')
    expect(element('#runtimes')).to_be_visible()
    expect(element('#runtimes')).to_contain_text('ONNX Runtime')
    expect(element('#componentDisk')).to_contain_text('手机占用')
    expect(element('#componentDisk')).to_have_attribute('title', re.compile('共享运行库只计一次'))
    shared = command({'action':'state','full':True})
    library = shared['offline']
    voices = [m for m in library['models'] if m['backend'] != 'MT']
    translators = [m for m in library['models'] if m['backend'] == 'MT']
    assert {m['backend'] for m in voices} == {'CPU','CPU_LITE','QNN','QNN_LITE','SENSE_VOICE'}
    assert len(voices) == 5 and len(translators) == 2
    assert all('Hy-MT3-1.8B' in model['title'] for model in translators)
    assert [m['id'] for m in translators if m['recommended']] == ['hy-mt3-1.8b']
    assert library['recommended'] in {m['backend'] for m in voices}
    assert library['textModel'] in {m['id'] for m in translators}
    assert len({m['id'] for m in library['models']}) == len(library['models'])
    assert all(isinstance(library[k],bool) for k in ['gpuSupported','npuSupported','npuReady','lowMemory','asrCloud','mtCloud'])
    assert not library['npuReady'] or library['npuSupported']
    gguf_ids = {m['id'] for m in library['models'] if m['gguf']}
    assert all(library[k] in gguf_ids | {''} for k in ['checkingModel', 'failedModel'])
    supported_devices = {'CPU'}
    if library['gpuSupported']:
        supported_devices.add('VULKAN')
    if library['npuSupported']:
        supported_devices.add('HEXAGON')
    assert library['speechDevice'] in supported_devices | {'NPU'} and library['textDevice'] in supported_devices
    for model in library['models']:
        assert model['engine'] and model['device'] in supported_devices | {'NPU'}
        assert all(isinstance(model[k],bool) for k in ['gguf','recommended','experimental','supported','selected'])
        assert model['gguf'] == (model['backend'] in ('CPU','CPU_LITE','MT'))
        if model['backend'].startswith('QNN'):
            assert model['device'] == 'NPU'
        elif model['gguf']:
            assert model['device'] in supported_devices
        else:
            assert model['device'] == 'CPU'
    for component in shared['downloads'] + shared['offline']['models'] + shared['runtimes']:
        component_id = component['id']
        row = element(f'.model[data-component="{component_id}"]')
        files = shared['componentFiles'][component_id]
        assert files and len(files) == row.locator('li').count()
        for (name, size), text in zip(files,row.locator('li').all_text_contents()):
            assert size > 0 and text.startswith(name + ' · '), (name,text)
        link = row.locator('.modelLinks a')
        source = shared['componentSources'].get(component_id)
        if source:
            assert source.startswith('https://') and link.get_attribute('href') == source
            expect(link).to_have_attribute('rel','noopener noreferrer')
            expect(link).to_have_attribute('target','_blank')
        else:
            assert link.get_attribute('href') is None
    for i, text in enumerate(shared['poseNotices']):
        expect(element('#models .modelNotice').nth(i)).to_have_text(text)
    assert 'error' in command({'action':'download', 'runtime':'unregistered'})
    assert 'error' in command({'action':'estimate', 'runtime':'unregistered'})
    assert 'error' in command({'action':'estimate', 'captionPack':['other']})
    assert 'error' in command({'action':'download', 'captionPack':['other']})
    assert 'error' in command({'action':'estimate', 'captionPack':shared['offline']['captionPack']})
    assert 'error' in command({'action':'download', 'captionPack':shared['offline']['captionPack']})
    assert shared['translationDisk'] == sum(c['disk'] for c in shared['offline']['models'])
    assert shared['componentDisk'] == shared['translationDisk'] + sum(
        c['disk'] for c in shared['runtimes'] + shared['downloads'])
    if 'engineArchive' in shared:
        archive = shared['engineArchive']
        assert set(archive) == {'name','bytes'} and archive['bytes'] > 0
        assert re.fullmatch(r'PocketOSC-engine-[0-9a-f]{12}-arm64\.zip', archive['name'])
    engine_ids = {r['id'] for r in shared['runtimes'] if r.get('inferenceRuntime')}
    assert 'gguf' in engine_ids
    extension = library.get('npuDownloadId')
    if extension:
        assert extension == 'gguf-htp' and extension in engine_ids
        addon = next(r for r in shared['runtimes'] if r['id'] == extension)
        assert not addon.get('imports') and library['npuReady'] == (addon['phase'] == 'READY')
        assert not addon.get('selected') or not addon['removable']
        assert 'error' in command({'action':'download', 'runtime':extension})
    for component in library['models'] + shared['runtimes']:
        if component.get('imports'):
            assert 'engineArchive' in shared and set(component['imports']) <= engine_ids

    def needs_qnn_license(runtime_ids):
        rows = {r['id']: r for r in shared['runtimes']}
        for runtime_id in runtime_ids:
            if runtime_id == 'qnn' or runtime_id.startswith('qnn-v'):
                runtime = rows[runtime_id]
                own_total = runtime['total'] - (rows['onnx']['total'] if runtime_id == 'qnn' else 0)
                if not runtime['installed'] and runtime['ownBytes'] < own_total:
                    return True
        return False

    def check_download_plan(estimate, root):
        missing = set(estimate['dependencies'])
        assert root['id'] not in missing
        assert set(estimate['runtimes']) == missing.intersection(r['id'] for r in shared['runtimes'])
        if root['id'] == 'face-glr':
            base = next(row for row in shared['downloads'] if row['id'] == 'face-holistic')
            assert ('face-holistic' in missing) == (not base['installed'])
            assert missing.isdisjoint({'qnn','onnx'}), 'GLR requested the optional NPU runtime'
        if not root['installed']:
            missing.add(root['id'])
        data = {item['id']:item['ownBytes'] for item in [*shared['runtimes'],*shared['downloads'],root]}
        assert estimate['plan'] == {key:data[key] for key in missing}

    for i, runtime in enumerate(shared['runtimes']):
        row = element('#runtimes .model').nth(i)
        expect(row).to_contain_text(runtime['title'])
        if runtime['id'] in engine_ids:
            expect(row.locator('.modelAction')).to_be_disabled()
            expect(row.locator('.remove')).to_have_attribute('hidden','')
            expect(row.locator('.cancelTransfer')).to_have_attribute('hidden','')
            assert 'error' in command({'action':'estimate','runtime':runtime['id']})
            continue
        if runtime['requiredBy']:
            expect(row.locator('.remove')).to_have_attribute('hidden','')
            expect(row.locator('.dependents')).to_contain_text(runtime['requiredBy'])
            assert 'error' in command({'action':'remove', 'runtime':runtime['id']})
        if runtime['phase'] == 'READY':
            expect(row.locator('button').first).to_be_disabled()
        elif runtime['phase'] in ('MISSING','FAILED'):
            estimate = command({'action':'estimate','runtime':runtime['id']})
            assert estimate['title'] == runtime['title']
            assert runtime['id'] not in estimate['runtimes']
            check_download_plan(estimate,runtime)
            assert estimate['qnnLicense'] == needs_qnn_license([runtime['id'], *estimate['runtimes']])
            assert estimate['sufficient'] == (estimate['free'] >= estimate['required'])
            assert estimate['download'] >= 0
    capture('shared-runtimes')
    model_switch_motion()
    model_panel('voice')
    expect(element('#translationModels .model')).to_have_count(len(library['models']))
    expect(element('#recognizers .model')).to_have_count(len(voices))
    expect(element('#translators .model')).to_have_count(len(translators))
    expect(element('#asrTask')).to_have_attribute('aria-pressed','true')
    expect(element('#mtTask')).to_have_attribute('aria-pressed','false')
    expect(element('#pauseAllModels')).to_be_hidden()
    assert 'error' in command({'action':'pauseAllModels'})
    expect(element('#modelPermission')).to_contain_text('授权')
    expect(element('#captionPack')).to_be_hidden()
    expect(element('#asrWarm')).to_be_disabled()
    expect(element('#mtWarm')).to_be_disabled()
    assert not shared['offline']['allowed']
    for model in shared['offline']['models']:
        row = element('#translationModels .model[data-component="' + model['id'] + '"]')
        expect(row.locator('h4')).to_have_attribute('title',model['title'])
        expect(row.locator('h4')).to_have_text(model['title'].removesuffix(' · QNN HTP'))
        description = 'NPU · QNN HTP' if model['device'] == 'NPU' else model['engine']
        expect(row.locator('.modelRow small')).to_contain_text(description)
        if model['recommended'] and model['supported'] and model['phase'] != 'UNSUPPORTED':
            expect(row.locator('.inUse')).to_have_text('推荐')
        expect(row.locator('.modelAction')).to_be_disabled()
        expect(row.locator('.modelDevices button:enabled')).to_have_count(0)
        assert 'error' in command({'action':'selectModel','offline':model['id'],'device':model['device']})
        if model['gguf']:
            assert 'error' in command({'action':'selectModel','offline':model['id'],'device':'HEXAGON'})
        expect(row.locator('.remove')).to_have_attribute('hidden','')
        expect(row.locator('.cancelTransfer')).to_be_hidden()
        for action in ('estimate','download','pause','cancel','remove'):
            assert 'error' in command({'action':action, 'offline':model['id']})
    for action in ('speechBackend','warmModel','autoWarm'):
        assert 'error' in command({'action':action, 'previous':shared['offline']['backend']})
    capture('offline-models')
    queued_estimate()
    model_preview()
    element('#asrTask').press('ArrowRight')
    expect(element('#mtTask')).to_be_focused()
    expect(element('#asrChoices')).to_be_hidden()
    expect(element('#mtChoices')).to_be_visible()
    capture('translation-models')
    element('#mtTask').press('ArrowLeft')
    expect(element('#asrTask')).to_be_focused()
    files = element('#recognizers .model').first
    files.locator('summary').click()
    expect(files.locator('details')).to_have_attribute('open','')
    expect(files.locator('li').first).to_be_visible()
    settle_models()
    can_reach('#recognizers .model:first-child a')
    capture('offline-model-files')
    rapid_model_switches()
    element('#poseMode').press('Home')
    expect(element('#voiceMode')).to_be_focused()
    model_panel('voice')
    expect(files.locator('details')).to_have_attribute('open','')
    page.keyboard.press('End')
    expect(element('#runtimeMode')).to_be_focused()
    page.keyboard.press('ArrowLeft')
    expect(element('#poseMode')).to_be_focused()
    model_panel('pose')
    click('#modelsDialog [data-cancel]')
    print('PASS model storage, dependencies, runtime controls and phone-only download grant', flush=True)
    element('#height').fill('175')
    click('#saveHeight')
    expect(element('#heightActions')).to_be_hidden()
    expect(element('#lensButton')).to_be_disabled()
    expect(element('#lensButton')).to_have_text('自动选镜')
    open_picker('points')
    # An external change invalidates the open choices before they can be applied.
    changed_points = 3 if element('#points').input_value() != '3' else 5
    assert 'error' not in command({'action':'points','points':changed_points})
    expect(element('#picker')).to_be_hidden()
    expect(element('#points')).to_have_value(str(changed_points))
    choose('points','1')
    expect(element('.readout span')).to_have_text(['腰'])
    expect(element('#bodyArt [data-tracker="1"]')).to_have_css('opacity','1')
    expect(element('#bodyArt [data-tracker="2"]')).to_have_css('opacity','0')
    open_picker('points')
    click('#choice-4')
    expect(element('#trackersDialog')).to_be_visible()
    switches = element('#trackerSwitches input')
    expect(switches).to_have_count(8)
    for i in range(8):
        if switches.nth(i).is_checked():
            switches.nth(i).click()
    expect(element('#saveTrackers')).to_be_disabled()
    switches.nth(7).click()
    switches.nth(2).click()
    capture('tracker-selection')
    click('#saveTrackers')
    expect(element('#points')).to_have_value('0')
    expect(element('.readout span')).to_have_text(['右脚','右肘'])
    assert command({'action':'state'})['selectedMask'] == 132
    expect(element('#bodyArt [data-tracker="1"]')).to_have_css('opacity','0')
    expect(element('#bodyArt [data-tracker="8"]')).to_have_css('opacity','1')
    click('#editPoints')
    switches.nth(3).click()
    click('#cancelTrackers')
    assert command({'action':'state'})['selectedMask'] == 132
    choose('points','6')
    expect(element('.readout span')).to_have_count(6)
    assert command({'action':'state'})['customMask'] == 132
    click('#faceMode')
    expect(element('#faceProfiles')).to_be_visible()
    click('#enhancedFace')
    wait_for_state(lambda s: s['enhancedFace'] and s['model'] == 4)
    expect(element('#faceMode')).to_have_text('面部捕捉')
    holistic = '#faceDevices [data-model=face-holistic] '
    glr = '#faceDevices [data-model=face-glr] '
    state = command({'action':'state'})
    expect(element(holistic+'button')).to_have_count(2)
    expect(element(glr+'button:visible')).to_have_count(3 if state['glrNpu'] else 2)
    assert 'faceSpeed' not in state
    npu = glr+'[data-device=NPU]'
    qnn = next((r for r in state['runtimes'] if r['id'] == 'qnn'), None)
    if state['glrNpu'] and not state['glrNpuReady'] and qnn and qnn['phase'] in ('MISSING','FAILED'):
        click(npu)
        expect(element('#confirm')).to_be_visible()
        expect(element('#confirmTitle')).to_contain_text(qnn['title'])
        expect(element('#confirmInfo')).to_contain_text('当前设置保持不变')
        click('#confirm [data-cancel]')
        click('#modelsDialog [data-cancel]')
        assert command({'action':'state'})['glrDevice'] == state['glrDevice']
    if state['glrNpuReady'] and state['glrDevice'] != 'NPU':
        click(npu)
        wait_for_state(lambda s: s['glrDevice'] == 'NPU')
        expect(element(npu)).to_have_attribute('aria-pressed','true')
        if state['downloads'][4]['phase'] == 'READY':
            click('#poseModels')
            group = '#models [data-component=face-glr] .faceDevices '
            expect(element(group+'[data-device=NPU]')).to_have_attribute('aria-pressed','true')
            expect(element(group+'[data-model=face-holistic] button:visible')).to_have_count(2)
            click('#modelsDialog [data-cancel]')
        click(glr+f'[data-device={state["glrDevice"]}]')
        wait_for_state(lambda s: s['glrDevice'] == state['glrDevice'])
    for prefix, key in [(holistic,'holisticDevice'),(glr,'glrDevice')]:
        original = state[key]
        changed = 'GPU' if original == 'CPU' else 'CPU'
        click(prefix+f'[data-device={changed}]')
        wait_for_state(lambda s: s[key] == changed)
        expect(element(prefix+'[aria-pressed=true]')).to_have_text(changed)
        body = {'action':'faceDevice', 'faceMode':True, 'enhancedFace':True,
                'model':'face-glr' if prefix == glr else 'face-holistic', 'previous':original, 'device':original}
        assert 'error' in command(body)
        for invalid in ['HEXAGON','VULKAN','auto',True,None]:
            assert 'error' in command({**body, 'previous':changed, 'device':invalid})
        if prefix == holistic or not state['glrNpuReady']:
            assert 'error' in command({**body, 'previous':changed, 'device':'NPU'})
        assert command({'action':'state'})[key] == changed
    capture('desktop-glr')
    click('#basicFace')
    wait_for_state(lambda s: not s['enhancedFace'] and s['model'] == 3)
    expect(element(glr+'button:visible')).to_have_count(0)
    click('#enhancedFace')
    wait_for_state(lambda s: s['enhancedFace'] and s['holisticDevice'] != state['holisticDevice']
                   and s['glrDevice'] != state['glrDevice'])
    for prefix, key in [(holistic,'holisticDevice'),(glr,'glrDevice')]:
        click(prefix+f'[data-device={state[key]}]')
        wait_for_state(lambda s: s[key] == state[key])
    click('#basicFace')
    wait_for_state(lambda s: not s['enhancedFace'] and s['model'] == 3)
    expect(element('#faceFields')).to_be_visible()
    expect(element('#bodyFields')).to_be_hidden()
    expect(element('#faceArt')).to_be_visible()
    expect(element('#bodyArt')).to_be_hidden()
    expect(element('#neutralControls')).to_be_hidden()
    expect(element('#nativeFace')).to_be_checked()
    expect(element('#expressions')).not_to_be_checked()
    click('#nativeFace')
    wait_for_state(lambda s: not s['nativeFace'] and not s['expressions'])
    click('#expressions')
    wait_for_state(lambda s: s['expressions'] and not s['nativeFace'])
    click('#nativeFace')
    wait_for_state(lambda s: s['nativeFace'] and s['expressions'])
    # Simulate the eight meters and processor choices in this tab. No camera or app state changes.
    assert page.evaluate('''() => {
        const base = {...snapshot, cameraOpen:true, ready:true, faceVisible:15, faceMode:true,
            faceMeters:[.1,.2,.3,.4,.5,.6,.7,.8], hands:true, upper:true, neutralProgress:33};
        try {
            renderTracking({...base, neutral:'SAMPLING'});
            if ($('neutralControls').hidden || $('neutralProgress').hidden || !$('start').disabled ||
                $('neutralProgress').value !== 33 || $('faceNeutral').textContent !== '取消校准') return false;
            const meters = [...document.querySelectorAll('#faceLevels progress')];
            if (meters.length !== 8 || meters.some((p,i) => p.value !== base.faceMeters[i])) return false;
            if (!meters[7].parentNode.hidden) return false;
            const enhanced = {...base, enhancedFace:true, holisticDevice:'CPU', glrDevice:'NPU',
                glrNpu:true, glrNpuReady:true, neutral:'OFF'};
            const control = (model,device) =>
                document.querySelector(`#faceDevices [data-model=face-${model}] [data-device=${device}]`);
            const gpu = control('holistic','GPU'), npu = control('glr','NPU');
            renderTracking(enhanced);
            if (meters[7].parentNode.hidden || npu.hidden || gpu.disabled ||
                npu.getAttribute('aria-pressed') !== 'true' || control('holistic','NPU')) return false;
            for (const update of [{active:true}, {neutral:'SAMPLING'}, {benchmarkRunning:true}]) {
                renderTracking({...enhanced,...update});
                if (!gpu.disabled || !control('glr','CPU').disabled || !$('basicFace').disabled) return false;
            }
            renderTracking({...enhanced, glrNpu:false, glrDevice:'GPU', glrNpuReady:false});
            if (!npu.hidden || gpu.disabled) return false;
            renderTracking({...enhanced, glrDevice:'GPU', glrNpuReady:false,
                runtimes:[{id:'qnn',phase:'MISSING',total:1024,bytes:0}]});
            if (npu.disabled || !npu.classList.contains('needDownload') ||
                control('glr','GPU').getAttribute('aria-pressed') !== 'true') return false;
            renderTracking({...base, enhancedFace:false, neutral:'OFF'});
            if (!meters[7].parentNode.hidden || !npu.closest('.faceProcessor').hidden) return false;
            renderTracking({...base, neutral:'READY', hands:false});
            if (!$('neutralProgress').hidden || $('start').disabled || $('faceNeutral').textContent !== '清除校准' ||
                !meters[3].parentNode.hidden || meters[5].parentNode.hidden) return false;
            renderTracking({...base, neutral:'OFF', faceVisible:8});
            if (!$('faceNeutral').disabled) return false;
            renderTracking({...base, neutral:'READY', active:true, avatarFace:false});
            if ($('avatarFace').hidden || !$('avatarFace').textContent.includes('未开启')) return false;
            renderTracking({...base, neutral:'READY', active:true, avatarFace:true});
            if ($('avatarFace').hidden || !$('avatarFace').textContent.includes('已启用')) return false;
            renderTracking({...base, neutral:'READY', active:true, avatarFace:null});
            return $('avatarFace').hidden && $('neutralControls').hidden && $('faceMode').disabled && $('bodyMode').disabled && $('enhancedFace').disabled &&
                !$('stop').hidden && $('nativeFace').disabled && $('hands').disabled && $('upper').disabled && $('expressions').disabled;
        } finally { renderTracking(snapshot) }
    }''')
    click('#hands')
    wait_for_state(lambda s: s['faceMode'] and not s['hands'])
    capture('desktop-face')
    click('#hands')
    wait_for_state(lambda s: s['hands'])
    click('#bodyMode')
    expect(element('#bodyFields')).to_be_visible()
    expect(element('#faceFields')).to_be_hidden()
    expect(element('#points')).to_have_value('6')
    print('PASS waist only, sparse OSC IDs, canceled edits, remembered selection and face device controls', flush=True)
    click('#profiles button:nth-child(2)')
    expect(element('#profiles button:nth-child(2)')).to_have_attribute('aria-pressed','true')
    state = command({'action':'state'})
    assert state['height'] == '175' and state['points'] == 6 and state['smoothing'] == 1 and not state['cameraOpen']
    click('#poseModels')
    for i, model in enumerate(state['downloads']):
        if model['phase'] in ('MISSING','FAILED'):
            estimate = command({'action':'estimate','index':i})
            check_download_plan(estimate,model)
            assert estimate['qnnLicense'] == needs_qnn_license(estimate['runtimes'])
            element('#models .model').nth(i).locator('button').first.click()
            expect(element('#confirm')).to_be_visible()
            expect(element('#confirmTitle')).to_contain_text(estimate['title'])
            expect(element('#confirmInfo')).to_contain_text('手机可用')
            info = element('#confirmInfo').inner_text()
            for component in [*shared['runtimes'], *shared['downloads']]:
                if component['id'] in estimate['dependencies']:
                    assert component['title'] in info, (component['id'], info)
            assert ('Qualcomm AI Stack License' in info) == estimate['qnnLicense'], (estimate, info)
            expect(element('#confirmPreview')).to_contain_text('还需下载')
            click('#confirm [data-cancel]')
            assert command({'action':'state'})['downloading'] == -1
        if model['phase'] != 'READY':
            continue
        select = element('#models .model').nth(i).locator('button').first
        if select.is_enabled():
            select.click()
        expect(select).to_have_text('已选用')
        row = element('#models .model').nth(i)
        row.locator('summary').click()
        expect(row.locator('.modelFiles a')).to_be_visible()
        if model['requiredBy']:
            expect(row.locator('.remove')).to_be_hidden()
            expect(row.locator('.dependents')).to_contain_text(model['requiredBy'])
        else:
            row.locator('.remove').click()
            click('#confirm [data-cancel]')
    click('#modelsDialog [data-cancel]')
    if command({'action':'state'})['faceMode']:
        click('#bodyMode')
        expect(element('#bodyFields')).to_be_visible()
    capture('tracking')
    tab('text')
    element('#editor').fill('未同步的网页草稿')
    change = {key:before[key] for key in ('plain','revision','telemetry','template','seconds','sound')}
    change['plain'] = '来自手机的编辑'
    assert 'error' not in command(dict(change, action='edit'))
    expect(element('#conflict')).to_be_visible()
    expect(element('#editor')).to_have_value('未同步的网页草稿')
    expect(element('#sendManual')).to_be_disabled()
    assert 'error' in command(dict(change, action='post', address='127.0.0.1', port=port))
    click('#reload')
    expect(element('#editor')).to_have_value(change['plain'])
    click('#repeat')
    assert 'error' not in command({'action':'target','address':'127.0.0.1','port':port % 65535 + 1})
    click('#accept')
    expect(element('#error')).to_contain_text('OSC 目标已变化')
    assert 'error' not in command({'action':'target','address':'127.0.0.1','port':port})
    expect(element('#destination')).to_have_text(f'127.0.0.1:{port}')
    tab('quest')
    click('#telemetry')
    expect(element('#editor')).to_have_value(before['template'])
    click('#clear')
    click('#tokens button:first-child')
    expect(element('#editor')).to_have_value('{model}')
    element('#editor').fill('a\n'*9+'b')
    expect(element('#post')).to_be_disabled()
    click('#standard')
    click('#save')
    expect(element('#edited')).to_have_text('与手机同步')
    saved = command({'action':'state'})
    assert saved['telemetry'] and saved['plain'] == change['plain']
    click('#monitor')
    tab('text')
    expect(editor).to_have_value(saved['plain'])
    tab('quest')
    expect(element('#preview')).to_contain_text('CPU ')
    assert command({'action':'state'})['revision'] == saved['revision']
    print('PASS tracking settings, model selection, concurrent edits and stale destination rejection', flush=True)
    page.emulate_media(reduced_motion='reduce')
    tab('tracking')
    assert page.evaluate("""() => ['nav','#pageTitle','#tracking','#skeleton'].every(selector =>
        document.querySelector(selector).getAnimations({subtree:true}).length === 0)""")
    tab_rect = element('nav [data-page=tracking]').bounding_box()
    x = tab_rect['x'] + tab_rect['width']/2
    y = tab_rect['y'] + tab_rect['height']/2
    page.mouse.move(x,y)
    page.mouse.down()
    page.mouse.move(x+18,y,steps=2)
    cursor = lens()
    assert cursor['width'] == cursor['height'] == 1, cursor
    page.mouse.up()
    expect(element('nav.rebounding')).to_have_count(0)
    open_picker('points')
    assert element('#picker').evaluate('el => el.getAnimations({subtree:true}).length === 0')
    page.keyboard.press('Escape')
    click('#modelHub')
    model_panel('pose')
    click('#runtimeMode')
    click('#voiceMode')
    model_panel('voice')
    assert element('#modelsDialog').evaluate('el => el.getAnimations({subtree:true}).length === 0')
    rapid_model_switches()
    page.keyboard.press('Escape')
    expect(element('#modelsDialog')).to_be_hidden()
    page.emulate_media(reduced_motion='no-preference')
    tab('quest')
    adb = initial['adb']
    assert set(adb) == {'ticket', 'locked', 'encrypted', 'finding', 'searching', 'failed', 'devices'}
    assert not adb['devices'] and not adb['locked'] and not adb['finding']
    assert 'error' in command({'action':'connect', 'host':'127.0.0.1', 'adbPort':5555, 'ticket':'expired'})
    assert 'error' in command({'action':'disconnect', 'ticket':adb['ticket']})
    assert 'error' in command({'action':'connectPaired', 'address':'127.0.0.1:5555', 'ticket':adb['ticket']})
    assert 'error' in command({'action':'pair', 'ticket':adb['ticket']})
    click('#findPaired')
    wait_for_state(lambda s: s['adb']['finding'] and not s['running'])
    expect(element('#adbDiscovery')).to_be_visible()
    def paste_address(value):
        element('#host').evaluate('''(node, value) => {
            const data = new DataTransfer();
            data.setData('text/plain', value);
            node.dispatchEvent(new ClipboardEvent('paste', {clipboardData:data, cancelable:true}));
        }''', value)
    paste_address('192.168.100.123:47002')
    paste_address('192.168.100.124:65536')
    expect(element('#host')).to_have_value('192.168.100.123')
    expect(element('#adbPort')).to_have_value('47002')
    assert page.evaluate('''() => {
        const real = snapshot;
        try {
            snapshot = {...real, host:'192.168.100.44', adbPort:'39001', adb:{...real.adb,ticket:'changed'}};
            renderMonitor(snapshot);
            const blocked = !$('adbConflict').hidden && $('connect').disabled && $('adbPort').value === '47002';
            $('keepAdb').click();
            const kept = $('adbConflict').hidden && !$('connect').disabled && $('host').value === '192.168.100.123';
            snapshot = {...snapshot,adb:{...real.adb,ticket:'again'}};
            renderMonitor(snapshot);
            $('reloadAdb').click();
            return blocked && kept && $('adbConflict').hidden && $('host').value === snapshot.host &&
                $('adbPort').value === snapshot.adbPort;
        } finally { snapshot = real; renderMonitor(snapshot) }
    }''')
    paste_address('192.168.100.123:47002')
    assert page.evaluate('''() => {
        const demo = {...snapshot, adb:{...snapshot.adb, devices:['192.168.100.12:39999']}};
        renderMonitor(demo);
        const found = !$('adbDevices').hidden && $('adbDevices').textContent.includes('39999');
        renderMonitor({...demo, adb:{...demo.adb,locked:true}});
        const locked = $('adbFields').hidden && $('adbDevices').hidden && $('connect').disabled;
        renderMonitor({...demo, running:true, connected:true, adb:{...demo.adb,encrypted:true}});
        const encrypted = $('adbStatus').textContent.includes('TLS') && $('findPaired').hidden;
        renderMonitor(snapshot);
        return found && locked && encrypted;
    }''')
    print('PASS paired device lookup, private pairing, TLS status, address paste and stale action rejection', flush=True)
    element('#host').fill('172.32.0.1')
    click('#connect')
    expect(element('#adbStatus')).to_contain_text('IPv4')
    expect(element('#host')).to_have_attribute('aria-invalid', 'true')
    expect(element('#device')).to_have_text('未连接')
    expect(element('#heartRate')).to_have_text('— bpm')
    tab('tracking')
    expect(element('#adbStatus')).to_be_hidden()
    expect(element('#error')).to_be_empty()
    tab('quest')
    element('#host').fill('192.168.1.2')
    element('#adbPort').fill('65536')
    expect(element('#adbStatus')).to_contain_text('65535')
    expect(element('#adbPort')).to_have_attribute('aria-invalid', 'true')
    element('#adbPort').fill('5555')
    expect(element('#adbPort')).to_have_attribute('aria-invalid', 'false')
    expect(element('#host')).to_have_attribute('aria-invalid', 'false')
    if quest:
        element('#host').fill(quest)
        click('#connect')
        expect(element('#sampling')).to_have_text('每秒更新', timeout=39000)
        click('#target')
        click('#useQuest')
        expect(element('#address')).to_have_value(quest)
        click('#addressDialog [data-cancel]')
        expect(element('#destination')).to_have_text(f'127.0.0.1:{port}')
        expect(element('#preview')).to_contain_text('CPU ')
        click('#draft')
        assert 'CPU ' in packet(',sFT')
        print('PASS live Quest ADB monitoring, template preview and loopback draft', flush=True)
    reach = {'quest':'#connect', 'text':'#sendManual', 'tracking':'#poseModels',
             'settings':'#shutdown', 'captions':'#captionLabels'}
    for width,height,scheme in [(1190,780,'dark'),(872,520,'light'),(390,844,'light'),(320,650,'dark')]:
        page.set_viewport_size({'width':width,'height':height})
        page.emulate_media(color_scheme=scheme)
        for name in ('quest','text','captions','tracking','settings'):
            tab(name)
            capture(f'{name}-{width}-{scheme}')
            can_reach(reach[name])
            if name == 'settings' and width == 390:
                click('#modelHub')
                capture('models-light-voice')
                click('#poseMode')
                capture('models-light-pose')
                click('#runtimeMode')
                capture('models-light-runtime')
                click('#modelsDialog [data-cancel]')
            if name == 'quest':
                click('#telemetry')
                capture(f'template-{width}-{scheme}')
                can_reach('#save')
                click('#monitor')
    page.set_viewport_size({'width':740,'height':360})
    tab('text')
    expect(element('#history .message').last).to_be_visible()
    can_reach('#sendManual')
    capture('short-landscape')
    click('#modelHub')
    capture('models-landscape')
    can_reach('#modelHeader [data-cancel]',scroll=False)
    can_reach('#poseMode',scroll=False)
    click('#mtTask')
    can_reach('#translators .model:last-child summary')
    rapid_model_switches()
    click('#modelsDialog [data-cancel]')
    # A resize with the live input focused simulates a resizes-content software keyboard.
    page.set_viewport_size({'width':390,'height':844})
    page.evaluate('window.scrollTo(0,0)')
    editor.focus()
    page.set_viewport_size({'width':390,'height':332})
    capture('keyboard-390')
    expect(editor).to_be_focused()
    can_reach('#editor', scroll=False)
    can_reach('#sendManual', scroll=False)
    editor.blur()
    # Both sides of the Quest and settings single / double column breakpoint.
    for width in (760,761):
        page.set_viewport_size({'width':width,'height':520})
        for name, root in (('quest','.layout'),('settings','#settings')):
            tab(name)
            columns = element(root).evaluate("el => getComputedStyle(el).gridTemplateColumns.split(' ').length")
            assert columns == (1 if width == 760 else 2), (name, width, columns)
            capture(f'{name}-breakpoint-{width}')
            can_reach(reach[name])
    page.set_viewport_size({'width':320,'height':650})
    tab('quest')
    if quest:
        tab('text')
        click('#repeat')
        click('#accept')
        packet(',sTT', change['plain'])
        tab('quest')
        click('#connect')
        expect(element('#device')).to_have_text('未连接')
        expect(element('#quickStop')).to_be_visible()
        packet(',sTT', change['plain'])
        click('#quickStop')
        expect(element('#quickStop')).to_be_hidden()
        print('PASS manual broadcast independent of Quest disconnect', flush=True)
    # Changing the web language must leave messages, editor text and phone preferences alone.
    tab('settings')
    # Browser-only display options survive a reload and follow live OS changes.
    def scheme(theme):
        page.wait_for_function('name => getComputedStyle(document.documentElement).colorScheme === name', arg=theme)
    page.emulate_media(color_scheme='light')
    scheme('light')
    choose('interfaceTheme','dark')
    scheme('dark')
    page.emulate_media(color_scheme='dark')
    choose('interfaceTheme','light')
    scheme('light')
    element('label.switch').filter(has=element('#reduceTransparency')).click()
    expect(element('#reduceTransparency')).to_be_checked()
    assert element('header').first.evaluate('node => getComputedStyle(node).backdropFilter') == 'none'
    page.reload()
    expect(element('#console')).to_be_visible()
    tab('settings')
    scheme('light')
    expect(element('#reduceTransparency')).to_be_checked()
    element('label.switch').filter(has=element('#reduceTransparency')).click()
    expect(element('#reduceTransparency')).not_to_be_checked()
    choose('interfaceTheme','')
    scheme('dark')
    page.emulate_media(color_scheme='light')
    scheme('light')
    for language, labels in [('ja',['チャット','字幕','モニター','追跡','設定']),
                             ('ko',['채팅','자막','모니터','트래킹','설정']),
                             ('en',['Chat','Captions','Monitor','Tracking','Settings'])]:
        choose('interfaceLanguage',language)
        expect(element('html')).to_have_attribute('lang', language)
        wait_for_language(language)
        assert element('nav button').all_text_contents() == labels
        assert element('#destination').evaluate('el => el.scrollWidth <= el.clientWidth + 1')
        expect(element('#savedPhrases')).to_contain_text(phrase)
        capture(f'settings-{language}')
        if language == 'en':
            open_picker('seconds')
            capture('interval-320-en')
            can_reach('#choices [aria-selected=true]',scroll=False)
            page.keyboard.press('Escape')
        expect(release).to_have_text({'ja':'GitHub で最新版を確認', 'ko':'GitHub에서 최신 버전 보기',
                                      'en':'View latest release on GitHub'}[language])
        can_reach('#latestRelease')
        can_reach('#shutdown')
        capture(f'settings-bottom-{language}')
        click('#modelHub')
        capture(f'models-{language}')
        category_labels = {'ja':['音声翻訳','トラッキング','ランタイム'], 'ko':['음성 번역','트래킹','런타임'],
                  'en':['Speech','Body tracking','Runtimes']}
        expect(element('#modelModes [role=tab]')).to_have_text(category_labels[language])
        sheet = model_panel('voice')
        model_preview()
        click('#mtTask')
        can_reach('#translators .model:last-child summary')
        capture(f'translation-models-{language}')
        click('#asrTask')
        can_reach('#recognizers .model:last-child summary')
        capture(f'models-bottom-{language}')
        scrolled = sheet.evaluate('el => el.scrollTop')
        assert scrolled > 0
        positions = {'voice':scrolled,'pose':0,'runtime':0}
        top = element('#modelModes').bounding_box()['y']
        bounds = element('#modelsDialog').bounding_box()
        for kind in ('voice','pose','runtime','voice','runtime','pose','voice'):
            selector = f'[data-kind={kind}]'
            can_reach(selector,scroll=False)
            click(selector)
            panel = model_panel(kind)
            assert abs(element('#modelModes').bounding_box()['y'] - top) < 1
            assert element('#modelsDialog').bounding_box() == bounds
            assert panel.evaluate('el => el.scrollTop') == positions[kind]
            if kind != 'voice' and not positions[kind]:
                capture(f'models-{kind}-{language}')
                positions[kind] = panel.evaluate('el => {el.scrollTop = 117; return el.scrollTop}')
        if language == 'en':
            page.wait_for_timeout(950)  # A state poll must preserve all three list offsets.
            assert sheet.evaluate('el => el.scrollTop') == scrolled
            rapid_model_switches()
            assert model_panel('pose').evaluate('el => el.scrollTop') == positions['pose']
        click('#modelsDialog [data-cancel]')
        click('#modelHub')
        assert model_panel('voice').evaluate('el => el.scrollTop') == 0
        expect(element('#modelStack details[open]')).to_have_count(0)
        click('#modelsDialog [data-cancel]')
        tab('captions')
        caption_preview(language)
        capture(f'captions-{language}')
        can_reach('#captionLabels')
        capture(f'caption-preferences-{language}')
        tab('text')
        capture(f'chat-{language}')
        split_preview(language)
        can_reach('#sendManual')
        tab('quest')
        capture(f'quest-{language}')
        tab('tracking')
        framing_preview(language)
        if language in ('ko', 'en'):
            assert not re.search('[\u3400-\u9fff]', element('#profiles').text_content())
        capture(f'tracking-{language}')
        tab('settings')
    tab('text')
    expect(editor).to_have_value(change['plain'])
    expect(element('#history')).to_contain_text(phrase)
    expect(element('#editor')).to_have_attribute('placeholder', 'Write a message…')
    tab('captions')
    expect(element('#captionLanguages')).to_contain_text('English')
    page.reload()
    expect(element('#console')).to_be_visible()
    expect(element('html')).to_have_attribute('lang', 'en')
    tab('settings')
    choose('interfaceLanguage','')
    expect(element('html')).to_have_attribute('lang', 'zh-CN')
    wait_for_language('zh')
    page.reload()
    expect(element('#console')).to_be_visible()
    print('PASS persistent theme, reduced transparency, system changes, locale and multilingual 320px layout', flush=True)
    expect(element('#destination')).to_have_text(f'127.0.0.1:{port}')
    tab('text')
    expect(element('#editor')).to_have_value('来自手机的编辑')
    # The instrumentation server and the OSC receiver are both on this device. Never use a discovered target.
    state = command({'action':'state'})
    assert (state['address'], state['port']) == receiver.getsockname() == ('127.0.0.1', port)
    assert state['sound'] and not any(state[key] for key in ('live', 'liveWeb', 'translate', 'split'))
    assert state['voice']['preferences'] == prefs
    assert state['history']
    compact = command({'action':'state', 'knownHistory':state['history'][-1]['id']})
    assert not {'history','models','componentFiles','componentSources','poseDescriptions','poseNotices'} & compact.keys()
    assert 'history' in command({'action':'state', 'knownHistory':'older'})
    history = len(state['history'])
    for key in ('live', 'translate', 'split'):
        expect(element('#' + key)).to_be_visible()
        expect(element('#' + key)).not_to_be_checked()

    realtime = []

    def record_live_edit(request):
        if request.method == 'POST' and request.url.endswith('/api'):
            body = request.post_data_json
            if body.get('realtime'):
                realtime.append((body['action'],body['revision'],body['plain']))

    page.on('request', record_live_edit)
    assert_no_chat('Before live consent')
    click('#live')
    expect(element('#confirmPreview')).to_contain_text(f'127.0.0.1:{port}')
    expect(element('#confirmInfo')).to_contain_text('其他玩家可见')
    click('#confirm [data-cancel]')
    expect(element('#live')).not_to_be_checked()
    click('#live')
    click('#accept')
    expect(element('#live')).to_be_checked()
    assert element('#destination').evaluate('el => el.scrollWidth <= el.clientWidth + 1')
    compact_style('#live+span', True, 'dark')
    live = command({'action':'state'})
    assert live['live'] and live['liveWeb'] and live['plain'] == '来自手机的编辑'
    expect(element('#repeat')).to_be_disabled()
    assert not realtime and not live['livePreview'], (realtime, live['livePreview'])
    assert_no_chat('Enabling live must not publish the old draft')
    # Undo a keystroke within the debounce window. The old phone text must stay private.
    editor.evaluate('''node => {
        const previous = node.value;
        node.value += '!';
        node.dispatchEvent(new InputEvent('input'));
        node.value = previous;
        node.dispatchEvent(new InputEvent('input'));
    }''')
    # Hold an IME candidate through a poll. Neither enabling live nor composing publishes a draft.
    editor.evaluate('''node => {
        node.focus(); node.dispatchEvent(new CompositionEvent('compositionstart'));
        node.value = 'nihao'; node.dispatchEvent(new InputEvent('input', {isComposing:true}));
    }''')
    editor.dispatch_event('keydown', {'key':'Enter', 'ctrlKey':True, 'isComposing':True})
    page.wait_for_timeout(950)
    expect(editor).to_have_value('nihao')
    candidate = command({'action':'state'})
    assert candidate['revision'] == live['revision'] and candidate['plain'] == live['plain']
    assert not realtime and not candidate['livePreview'], (realtime, candidate['livePreview'])
    assert_no_chat('IME composition must stay private')
    committed = '你好，回环测试 🌍'
    editor.evaluate('''(node, value) => {
        node.value = value; node.dispatchEvent(new CompositionEvent('compositionend', {data:value}));
        node.dispatchEvent(new InputEvent('input')); node.setSelectionRange(1, 2);
    }''', committed)
    settled = wait_for_state(lambda s: s['revision'] != live['revision'])
    page.remove_listener('request', record_live_edit)
    assert realtime == [('edit',live['revision'],committed)], realtime
    assert settled['plain'] == committed, settled['plain']
    packet(',sTF', committed)
    expect(element('#livePreview')).to_have_text(committed)
    expect(editor).to_be_focused()
    assert editor.evaluate('node => [node.selectionStart, node.selectionEnd]') == [1, 2]
    expect(element('#history .message')).to_have_count(history)

    # Delay just the browser's acknowledgement, not the phone's handling of the real HTTP edit.
    # The final click must keep the latest text and advance only past its own in-flight revision.
    page.evaluate('''() => {
        const original = window.fetch;
        window.fetch = async (url, options) => {
            const body = JSON.parse(options.body);
            if (!body.realtime) return original(url, options);
            window.fetch = original;
            const response = await original(url, options);
            await new Promise(resolve => { window.releaseEdit = resolve });
            return response;
        };
    }''')
    previous = '正在输入'
    editor.fill(previous)
    deadline = monotonic() + 5
    while not page.evaluate('typeof window.releaseEdit === "function"'):
        if monotonic() >= deadline:
            raise AssertionError('Timed out waiting for the live edit response')
        page.wait_for_timeout(25)
    packet(',sTF', previous)
    final = '正在输入，已完成！'
    editor.fill(final[:-1])
    editor.fill(final)
    click('#sendManual')
    page.evaluate('window.releaseEdit()')
    packet(',sTT', final)
    history += 1
    expect(element('#history .message')).to_have_count(history)
    expect(element('#history .message').last).to_contain_text(final)
    expect(editor).to_have_value('')
    expect(element('#conflict')).to_be_hidden()
    tab('settings')
    expect(element('#quickStop')).to_be_hidden()
    assert not command({'action':'state'})['live']
    tab('text')
    print('PASS explicit live consent, IME, silent loopback, concurrent typing, final snapshot and stop', flush=True)

    # A hidden tab must revoke even when its enable response was delayed and it has no acknowledged revision.
    page.evaluate('''() => {
        const original = window.fetch;
        window.fetch = async (url, options) => {
            const body = JSON.parse(options.body);
            if (body.action !== 'manualOptions' || !body.live) return original(url, options);
            window.fetch = original;
            const response = await original(url, options);
            await new Promise(resolve => { window.releaseConsent = resolve });
            return response;
        };
    }''')
    click('#live')
    click('#accept')
    page.wait_for_function('() => typeof window.releaseConsent === "function"')
    assert command({'action':'state'})['live']
    page.evaluate('window.dispatchEvent(new PageTransitionEvent("pagehide"))')
    wait_for_state(lambda s: not s['live'], timeout=2)
    page.evaluate('window.releaseConsent()')
    expect(element('#live')).not_to_be_checked()

    def live_request(state, ticket):
        return {'action':'manualOptions', 'confirmed':True, 'live':True,
                'translate':False, 'split':False, 'liveEpoch':state['liveEpoch'], 'liveTicket':ticket,
                **{k:state[k] for k in ('revision', 'address', 'port')}}

    idle = command({'action':'state'})
    old = 'a' * 32
    command({'action':'stopWebLive', 'liveEpoch':idle['liveEpoch'], 'liveTicket':old})
    assert 'error' in command(live_request(idle, old)), 'A revoked enable must not take effect even at the same draft revision'
    idle = command({'action':'state'})
    current = 'b' * 32
    assert command(live_request(idle, current))['liveWeb']
    command({'action':'stopWebLive', 'liveEpoch':idle['liveEpoch'] - 1, 'liveTicket':old})
    assert command({'action':'state'})['liveWeb'], 'An old tab must not revoke a new owner'
    # The page never receives this ticket, so ordinary polls cannot extend the lease.
    expired = wait_for_state(lambda s: not s['live'], timeout=6)
    assert not expired['targetLocked']
    expect(element('#live')).not_to_be_checked()
    print('PASS out-of-band hide, reordered revoke, stale tab isolation and lease expiry', flush=True)

    # Preserve leading whitespace, consecutive newlines and a compound emoji across page boundaries.
    first = '  <|im_start|>🌍\n\n'
    second = '字' * 129 + '👨‍👩‍👧‍👦'
    pages = ('1/2 ' + first, '2/2 ' + second)
    state = command({'action':'state'})
    assert (state['address'], state['port']) == receiver.getsockname() == ('127.0.0.1', port)
    assert (state['splitSeconds'], state['splitCycles']) == (5, 1) and not state['interruptible']
    split_preview('zh')
    editor.fill(first + second)
    expect(element('#sendManual')).to_be_disabled()
    click('#split')
    expect(element('#split')).to_be_checked()
    expect(element('#splitNote')).to_be_visible()
    for clue in ('144','UTF-16','9 行','页码','单页只发一次','末页','打断轮播'):
        expect(element('#splitNote')).to_contain_text(clue)
    for name, options in [('splitSeconds',[3,5,7,10,15]), ('splitCycles',[1,2,3,4,5])]:
        assert element('#' + name).evaluate('el => [...el.options].map(o => +o.value)') == options
        can_reach('#' + name + 'Button')
    expect(element('#splitSecondsButton')).to_have_text('5 秒')
    expect(element('#splitCyclesButton')).to_have_text('1 轮')
    capture('chat-split-320-zh')
    prior = command({'action':'state'})
    choose('splitSeconds','3')
    expect(element('#splitSecondsButton')).to_have_text('3 秒')
    choose('splitCycles','2')
    expect(element('#splitCyclesButton')).to_have_text('2 轮')
    config = wait_for_state(lambda s: (s['splitSeconds'], s['splitCycles']) == (3, 2))
    assert config['revision'] == prior['revision'] + 2
    assert all(config[key] == prior[key] for key in ('seconds','plain','sound','draftRevision'))
    for revision, seconds, cycles in [(prior['revision'],5,1), (config['revision'],4,1), (config['revision'],3,6)]:
        assert 'error' in command({'action':'configureSplit','revision':revision,'seconds':seconds,'cycles':cycles})
    assert command({'action':'state'})['revision'] == config['revision']
    expect(editor).to_have_value(first + second)
    expect(element('#conflict')).to_be_hidden()
    click('#splitHelp summary')
    expect(element('#splitNote')).to_be_hidden()
    expect(element('#splitSummary')).to_have_text('3 秒 · 2 轮')
    expect(element('#sendManual')).to_be_enabled()
    for selector in ('#draft', '#repeat'):
        expect(element(selector)).to_be_disabled()
    assert_no_chat('Setting page duration and rounds must not publish a draft')

    def start_pages():
        editor.fill(first + second)
        editor.press('Control+Enter')
        packet(',sTT', pages[0])
        sent_at = monotonic()
        expect(element('#quickStop')).to_have_text('停止轮播')
        expect(element('#mute')).to_have_text('停止轮播')
        expect(element('#chatStatus')).to_contain_text('1/2 轮')
        expect(editor).to_have_value('')
        expect(element('#conflict')).to_be_hidden()
        expect(element('#sendManual')).to_have_accessible_name('打断并发送')
        expect(element('#sendManual')).to_be_disabled()
        return sent_at

    started = start_pages()
    playing = command({'action':'state'})
    assert playing['busyManual'] and playing['interruptible'] and not playing['publishing']
    assert isinstance(playing['pageTicket'], str) and playing['pageTicket'].isdigit()
    assert playing['plain'] == '' and playing['pageRestoreRevision'] == playing['revision']
    for selector in ('#split', '#splitSecondsButton', '#splitCyclesButton', '#draft', '#repeat'):
        expect(element(selector)).to_be_disabled()
    expect(element('#phraseButtons button')).to_be_enabled()
    assert 'error' in command({'action':'configureSplit','revision':playing['revision'],'seconds':5,'cycles':1})
    editor.fill('下一条网页草稿')
    expect(element('#sendManual')).to_be_enabled()
    expect(element('#conflict')).to_be_hidden()
    for tags, body in [(',sTF',pages[1]), (',sTT',pages[0]), (',sTF',pages[1])]:
        packet(tags, body, timeout=6)
        interval = monotonic() - started
        started = monotonic()
        assert 2.6 < interval < 4.1, interval
        if body == pages[0]:
            expect(element('#chatStatus')).to_contain_text('2/2 轮')
    history += 1
    expect(element('#history .message')).to_have_count(history)
    assert element('#history .message').last.locator('div').text_content() == first + second
    expect(editor).to_have_value('下一条网页草稿')
    expect(element('#splitNote')).to_be_hidden()
    expect(element('#conflict')).to_be_hidden()
    expect(element('#quickStop')).to_be_hidden()
    print('PASS two rounds with per-page timing, first-page sound, one history entry and next draft', flush=True)

    start_pages()
    replacement = '新消息立即打断轮播'
    editor.fill(replacement)
    expect(element('#sendManual')).to_be_enabled()
    expect(element('#conflict')).to_be_hidden()
    click('#sendManual')
    packet(',sTT', replacement, timeout=2)
    history += 1
    expect(element('#history .message')).to_have_count(history)
    expect(element('#history .message').last).to_contain_text(replacement)
    expect(editor).to_have_value('')
    expect(element('#quickStop')).to_be_hidden()
    page.wait_for_timeout(3300)
    assert_no_chat('Replaced pages must stop and one-page messages must never repeat')

    start_pages()
    click('#phraseButtons button')
    packet(',sTT', phrase, timeout=2)
    history += 1
    expect(element('#history .message')).to_have_count(history)
    expect(element('#history .message').last).to_contain_text(phrase)
    expect(editor).to_have_value(first + second)
    expect(element('#quickStop')).to_be_hidden()

    # Syncing a replacement draft never sends it or stops playback. Stop must keep that new version.
    start_pages()
    saved_next = '保留这条已同步的新草稿'
    editor.fill(saved_next)
    click('#save')
    expect(element('#edited')).to_have_text('与手机同步')
    synced = command({'action':'state'})
    assert synced['interruptible'] and synced['plain'] == saved_next and synced['pageRestoreRevision'] == -1
    click('#mute')
    expect(element('#quickStop')).to_be_hidden()
    expect(editor).to_have_value(saved_next)
    expect(element('#conflict')).to_be_hidden()
    assert_no_chat('Saving an upcoming draft must not publish it')
    start_pages()
    click('#mute')
    expect(element('#quickStop')).to_be_hidden()
    expect(editor).to_have_value(first + second)
    expect(element('#conflict')).to_be_hidden()

    # Stop only the selected page sequence. A live web session remains active until explicitly stopped.
    click('#live')
    click('#accept')
    expect(element('#live')).to_be_checked()
    start_pages()
    assert 'error' in command({'action':'cancelPages','ticket':playing['pageTicket']})
    local_next = '保留这条还没同步的网页草稿'
    editor.fill(local_next)
    page.wait_for_timeout(300)  # The live debounce expired, but explicit pages still have priority.
    expect(element('#sendManual')).to_be_enabled()
    queued = command({'action':'state'})
    assert queued['interruptible'] and queued['plain'] == ''
    assert_no_chat('Typing in Live mode must never interrupt queued pages')
    click('#mute')
    expect(element('#mute')).to_be_hidden()
    expect(element('#quickStop')).to_have_text('停止实时')
    expect(element('#live')).to_be_checked()
    expect(editor).to_have_value(local_next)
    expect(element('#conflict')).to_be_hidden()
    expect(element('#sendManual')).to_have_accessible_name('发送消息')
    page.wait_for_timeout(3300)
    assert_no_chat('A quick phrase or Stop must cancel all remaining pages and rounds')
    stopped = command({'action':'state'})
    assert not stopped['busyManual'] and not stopped['interruptible'] and not stopped['sending']
    assert (stopped['splitSeconds'], stopped['splitCycles']) == (3, 2)
    assert stopped['live'] and stopped['liveWeb'] and stopped['pageTicket'] == ''
    assert stopped['plain'] == first + second and len(stopped['history']) == history
    assert stopped['pageRestoreRevision'] == -1
    expect(editor).to_have_value(local_next)
    expect(element('#conflict')).to_be_hidden()
    click('#quickStop')
    expect(element('#quickStop')).to_be_hidden()
    expect(element('#live')).not_to_be_checked()
    expect(editor).to_have_value(local_next)
    expect(element('#conflict')).to_be_hidden()
    click('#splitHelp summary')
    choose('splitSeconds','5')
    choose('splitCycles','1')
    click('#split')
    expect(element('#split')).not_to_be_checked()
    expect(element('#splitHelp')).to_be_hidden()
    restored = command({'action':'state'})
    assert (restored['splitSeconds'], restored['splitCycles'], restored['seconds']) == (5, 1, prior['seconds'])
    print('PASS new message, phrase and stop interrupt pages without losing the draft or changing repeat', flush=True)

    state = command({'action':'state'})
    if state['translationReady']:
        assert state['translationLanguage'] == 'en' and not state['showOriginal']
        click('#translate')
        expect(element('#translate')).to_be_checked()
        expect(element('#translationInfo')).to_contain_text(state['translationLabel'])
        editor.fill('谢谢你！')
        click('#sendManual')
        english = packet(',sTT', timeout=22)
        assert re.search('[A-Za-z]', english) and not re.search('[\u3400-\u9fff]', english), english
        expect(editor).to_have_value('')
        expect(element('#history .message')).to_have_count(history + 1)
        click('#translate')
        expect(element('#translate')).not_to_be_checked()
        print('PASS offline Chinese-to-English loopback', flush=True)
    else:
        expect(element('#translate')).to_be_disabled()
        expect(element('#translationInfo')).to_contain_text('手机')
        print('SKIP offline translation: phone model not ready', flush=True)

    click('#target')
    click('#noOsc')
    click('#setTarget')
    expect(element('#chooseTarget')).to_be_visible()
    editor.fill('字' * 145)
    editor.press('Control+Enter')
    expect(element('#addressDialog')).to_be_hidden()
    editor.fill('先写好再设置目标')
    editor.press('Control+Enter')
    expect(element('#addressDialog')).to_be_visible()
    click('#addressDialog [data-cancel]')
    expect(editor).to_have_value('先写好再设置目标')
    click('#save')
    expect(element('#edited')).to_have_text('与手机同步')
    editor.fill('字' * 513)
    expect(element('#editorError')).to_contain_text('512')
    state = command({'action':'state'})
    update = {key:state[key] for key in ('revision','telemetry','template','seconds','sound')}
    assert 'error' not in command(dict(update, action='edit', plain='手机\r\n新草稿'))
    expect(editor).to_have_value('手机\n新草稿')
    expect(element('#editorError')).to_be_empty()
    expect(element('#lines')).to_have_text('2 / 9 行')
    expect(element('#length')).to_have_text('7 / 144')
    editor.evaluate('node => {node.focus(); node.setSelectionRange(1, 2)}')
    page.wait_for_timeout(1100)  # One state poll must leave the selection alone.
    assert editor.evaluate('node => [node.selectionStart, node.selectionEnd]') == [1, 2]
    # Network loss hides chat immediately. Only a fresh state poll may restore the unsent draft.
    editor.fill('只保留在网页的草稿')
    page.wait_for_function('() => online && !activeRequest')
    reconnect = page.evaluate('''async () => {
        const original = api, calls = [];
        try {
            api = async body => {
                calls.push([body.action,body.full]);
                if (calls.length === 1) throw Error('Simulated interruption');
                return {ok:true,json:async () => ({...snapshot})};
            };
            await request('state');
            const hidden = !online && $('console').hidden && toolbar.hidden && !$('waiting').hidden &&
                !document.querySelector('dialog[open]');
            await request('state');
            return {hidden,restored:online && !$('console').hidden && !toolbar.hidden && $('waiting').hidden,
                polls:JSON.stringify(calls) === JSON.stringify([['state',false],['state',true]])};
        } finally { api = original }
    }''')
    assert all(reconnect.values()), reconnect
    expect(editor).to_have_value('只保留在网页的草稿')
    expect(element('#edited')).to_contain_text('未同步')
    assert command({'action':'state'})['plain'] == '手机\r\n新草稿'
    tab('settings')
    click('#shutdown')
    click('#accept')
    expect(element('#waiting h1')).to_have_text('网页控制已关闭')
    expect(editor).to_have_value('')
    expect(element('#preview')).to_be_empty()
    expect(element('#history')).to_be_empty()
    expect(element('#captionText')).to_be_empty()
    expect(element('#savedPhrases')).to_be_empty()
    expect(element('#modelsDialog .model')).to_have_count(0)
    assert page.evaluate('() => !snapshot && !edit && !modelCards.size && !$("accept").onclick')
    assert not errors, errors
    print('PASS responsive light/dark pages, reload, local-only mode and revocation')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('url', help='http://127.0.0.1:<port> from -e controller yes')
    parser.add_argument('--quest', help='optional authorized Quest IPv4')
    parser.add_argument('--screenshots', type=Path, help='local private output directory')
    args = parser.parse_args()
    if not re.fullmatch(r'http://127\.0\.0\.1:\d{1,5}', args.url):
        parser.error('only the loopback instrumentation server is supported')
    if args.screenshots:
        args.screenshots.mkdir(parents=True, exist_ok=True)
    with sync_playwright() as playwright, socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as receiver:
        receiver.bind(('127.0.0.1',0))
        receiver.settimeout(5)
        browser = playwright.chromium.launch(args=['--disable-dev-shm-usage'])
        page = browser.new_page(viewport={'width':1190,'height':780}, color_scheme='dark', locale='zh-CN')
        try:
            check(page,args.url,receiver,args.quest,args.screenshots)
        except Exception:
            if args.screenshots:
                page.screenshot(path=args.screenshots / 'failure.png', full_page=True)
            raise
        finally:
            browser.close()


if __name__ == '__main__':
    main()
