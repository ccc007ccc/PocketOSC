#!/usr/bin/env python3
"""Run against -e webServices yes only. Mock cloud and Bluetooth, loopback OSC."""
import argparse
import json
from pathlib import Path
import runpy
import socket
import tempfile

from playwright.sync_api import expect, sync_playwright

voice = runpy.run_path(str(Path(__file__).with_name('check-browser-voice.py')))
test_identity = voice['test_identity']
sample_file = voice['sample_file']


def check(page, url, receiver, images, catalog, benchmark, pose, remove):
    errors = []
    page.set_default_timeout(10000)
    page.on('pageerror', lambda error: errors.append(str(error)))
    page.on('console', lambda message: print('Browser error:', message.text, flush=True)
            if message.type == 'error' else None)
    item = page.locator

    def shot(name):
        if images:
            page.wait_for_timeout(320)
            page.screenshot(path=images / (name + '.png'))

    def click(selector):
        item(selector).click()

    def command(body):
        return page.evaluate("""async body => (await api(body)).json()""", body)

    def wait(js):
        page.wait_for_function('() => '+js)

    def idle():
        wait('!activeRequest && !snapshot.targetLocked && !snapshot.microphone.dictating')

    def receive():
        receiver.settimeout(12)
        packet = receiver.recv(4096)
        assert packet.startswith(b'/chatbox/input\0') and b'Hello' in packet

    page.goto(url)
    expect(item('#console')).to_be_visible()
    initial = command({'action':'state'})
    assert all(initial['services'][k] for k in ('secure','allowed','heartAllowed'))
    raw = json.dumps(initial)
    assert 'fixture-text-v2' in raw and 'fixture-asr' in raw
    assert not any(private in raw for private in ('fixture.example','synthetic-device','AA:BB'))
    assert initial['offline']['allowed'] and initial['microphone']['allowed']
    click('#target')
    click('#useBrowser')
    expect(item('#address')).to_have_value('127.0.0.1')
    port = receiver.getsockname()[1]
    item('#port').fill(str(port))
    click('#setTarget')
    expect(item('#destination')).to_have_text(f'127.0.0.1:{port}')
    click('nav [data-page=settings]')
    if remove:
        # Only create and delete a previously absent test model. Do not touch
        # the installed ASR, translation, tracking or extension fixtures.
        def model():
            return next(row for row in command({'action':'state'})['offline']['models']
                        if row['backend']=='SENSE_VOICE')
        before = model()
        assert before['phase']=='MISSING' and not before['selected'] and not before['disk'], before['phase']
        click('#settingsModels')
        click('#asrTask')
        card = item('#recognizers .model').filter(has_text='SenseVoice')
        card.locator('.modelAction').click()
        click('#accept')
        page.wait_for_function("""() => !activeRequest && snapshot.offline.models.some(row =>
            row.backend==='SENSE_VOICE' && ['READY','FAILED'].includes(row.phase))""",timeout=180000)
        ready = model()
        assert ready['installed'] and ready['removeTicket'] and not ready['selected'], ready['error']
        assert 'error' in command({'action':'remove','offline':ready['id'],'removeTicket':'old'})
        assert model()['installed']
        card.locator('summary').click()
        card.locator('.remove').click()
        expect(item('#confirm')).to_be_visible()
        shot('removal')
        click('#accept')
        page.wait_for_function("""() => !activeRequest && snapshot.offline.models.some(row =>
            row.backend==='SENSE_VOICE' && row.phase==='MISSING' && !row.disk)""",timeout=30000)
        assert 'removeTicket' not in model()
        assert 'error' in command({'action':'remove','offline':ready['id'],'removeTicket':ready['removeTicket']})
        page.keyboard.press('Escape')
        expect(item('#modelsDialog')).to_be_hidden()
        print('PASS installed a fresh SenseVoice, rejected stale confirmation, removed model and rejected reuse')
    if benchmark:
        click('#settingsBenchmark')
        expect(item('#benchStart')).to_be_enabled()
        wait('snapshot.services.benchmark && !activeRequest')
        def current():
            return command({'action':'state','detail':'benchmark'})['services']['benchmark']
        def completed():
            page.wait_for_function("""() => snapshot.services.benchmark?.result &&
                !snapshot.services.benchmark.running && !activeRequest""",timeout=120000)
            result = current()['result']
            total = result['total']
            first,*others = total['rounds']
            assert len(others)==3 and first==total['first'] and sorted(others)[1]==total['median']
            assert max(others)==total['max']
            return result
        before = current()
        assert before['asr'] and before['mt']
        # The installed QNN engine and the CPU MT model are selected in the isolated fixture.
        shot('benchmark')
        click('#benchStart')
        wait('snapshot.services.benchmark.running')
        assert 'error' in command({'action':'benchmarkControl','op':'cancel','id':'old'})
        click('#benchStart')
        page.wait_for_function("""() => !snapshot.services.benchmark.blocked &&
            snapshot.services.benchmark.status==='cancelled'""",timeout=60000)
        assert 'error' in command({'action':'benchmarkControl','op':'start','asr':0,'mt':0,'ticket':before['ticket']})
        click('#benchStart')
        wait('snapshot.services.benchmark.id && !snapshot.services.benchmark.status')
        result = completed()
        assert result['asr'] and result['mt'] and result['audioMs']>0
        assert len(result['asr']['rounds']) == len(result['mt']['rounds']) == 4
        assert [k['label'] for k in current()['asr']] == [k['label'] for k in before['asr']]
        assert not command({'action':'state'})['history']
        item('#benchTimings').scroll_into_view_if_needed()
        shot('benchmark-result')
        print('PASS cancel, stale run IDs, four rounds of local ASR + MT, timings',result['total']['rounds'])
        if pose:
            click('#benchTracking')
            wait('!$("benchPick").disabled')
            options = current()['pose']
            fit = next((i for i,v in enumerate(options) if 'Fit1' in v['label']),0)
            click('#benchPoseButton')
            click('#choice-'+str(fit))
            old = current()['id']
            item('#benchFile').set_input_files(pose)
            expect(item('#benchPreview')).to_be_visible()
            expect(item('#benchStart')).to_be_enabled()
            assert current()['id']==old
            click('#benchStart')
            page.wait_for_function('id => snapshot.services.benchmark.id !== id',arg=old)
            score = completed()
            assert score['joints'] > 0 and max(score['width'],score['height'])<=1280
            assert not command({'action':'state'})['cameraOpen']
            expect(item('#benchPreview')).to_be_hidden()
            item('#benchTimings').scroll_into_view_if_needed()
            shot('pose-result')
            print('PASS explicit photo selection and four pose rounds',score)
        page.keyboard.press('Escape')
        expect(item('#benchDialog')).to_be_hidden()
    if catalog:
        click('#settingsExtensions')
        expect(item('#extensionContent')).to_be_visible()
        wait('!snapshot.services.extensions.loading && !activeRequest')
        page.wait_for_timeout(450)
        item('#extensionSources button').filter(has_text='官方目录').click()
        page.wait_for_function('() => !snapshot.services.extensions.loading && !activeRequest',timeout=60000)
        def library():
            result = command({'action':'state','detail':'extensions'})['services']['extensions']
            assert 'https://' not in json.dumps(result) and 'fixture.example' not in json.dumps(result)
            return result
        data = library()
        assert not data['failed'] and data['entries'], 'No verified catalog'
        shot('catalog')
        # Use a known, unconfigured offline package absent when this check started.
        entries = [e for e in data['entries'] if e['offer']=='INSTALL' and e['engine'] in ('wetype-ctc','vosk')]
        assert entries, 'Use the isolated APK with one missing official speech extension'
        title = entries[0]['name']
        old = data['ticket']
        listing = item('#extensionCatalog section').filter(has_text=title)
        if not listing.get_by_role('button',name='安装',exact=True).first.is_visible():
            listing.locator('summary').last.click()
        listing.get_by_role('button',name='安装',exact=True).first.click()
        click('#accept')
        installed = item('#installedExtensions section').filter(has_text=title)
        expect(installed).to_be_visible(timeout=150000)
        wait('!snapshot.services.extensions.busy')
        assert 'error' in command({'action':'extensionControl','op':'toggle','index':0,'ticket':old,'confirmed':True})
        for before,after in [('停用','启用'),('启用','停用')]:
            installed.get_by_role('button',name=before,exact=True).click()
            click('#accept')
            expect(installed.get_by_role('button',name=after,exact=True)).to_be_enabled()
        shot('installed')
        installed.locator('summary').click()
        chosen = installed.locator('details .line').filter(has_text='已选用')
        chosen.get_by_role('button',name='移除',exact=True).click()
        click('#accept')
        wait('!snapshot.services.extensions.busy')
        assert not next(p for p in library()['packages'] if p['name']==title)['ready']
        installed.locator('.serviceLinks').get_by_role('button',name='移除',exact=True).click()
        click('#accept')
        expect(installed).to_have_count(0)
        wait('!snapshot.services.extensions.busy')
        assert len(library()['packages']) == len(data['packages'])
        page.keyboard.press('Escape')
        print('PASS official catalog, install, stale revision, disable, enable and remove temporary extension')
    click('#settings [data-services]')
    expect(item('#servicesDialog')).to_be_visible()
    shot('services')
    for language, theme in [('en','light'),('ja','dark'),('ko','light'),('zh','dark')]:
        page.emulate_media(color_scheme=theme)
        page.set_viewport_size({'width':320,'height':490})
        page.evaluate("""code => { $('interfaceLanguage').value=code; $('interfaceLanguage').onchange() }""",language)
        wait(f"snapshot.uiLanguage === '{language}' && !activeRequest")
        assert page.evaluate("""() => ['servicesDialog','asrServices','mtServices','sharingPanel'].every(id =>
            $(id).scrollWidth <= $(id).clientWidth+1)"""), language
        shot('services-'+language)
    page.set_viewport_size({'width':390,'height':844})
    page.emulate_media(color_scheme='light')
    click('#manualPeer summary')
    item('#shareAddress').fill('invalid')
    click('#joinModels')
    expect(item('#serviceError')).to_contain_text('IPv4')
    click('#manualPeer summary')
    for key,model in [('asr','fixture-asr'),('mt','fixture-text-v2')]:
        option = item('#'+key+'Services button').filter(has_text=model)
        option.focus()
        page.keyboard.press('Enter')
        expect(item('#confirmPreview')).to_contain_text('费用')
        click('#accept')
        wait("snapshot.services."+key+".kind === 'cloud'")
        expect(option).to_have_attribute('aria-pressed','true')
    page.keyboard.press('Escape')
    expect(item('#servicesDialog')).to_be_hidden()
    print('PASS secure service selection, no private URL, four languages, keyboard, narrow views')
    click('nav [data-page=quest]')
    click('#monitor')
    click('#sensorAction')
    sensor = item('#sensors button')
    expect(sensor).to_have_text('1 · Watch <fixture>')
    assert not sensor.locator('fixture').count()
    assert 'AA:BB' not in json.dumps(command({'action':'state'}))
    stale = command({'action':'state'})['services']['heart']['ticket']
    click('#sensorAction')
    wait('!snapshot.services.heart.scanning')
    assert 'error' in command({'action':'heartControl','op':'connect','ticket':stale,'index':0,'confirmed':True})
    sensor.tap()
    click('#accept')
    expect(item('#heartRate')).to_have_text('82 bpm')
    shot('sensor')
    click('#sensorAction')
    click('#accept')
    wait('!snapshot.heartConnected')
    print('PASS synthetic sensor scan, scan expiry, touch, connect, disconnect and address redaction')
    click('nav [data-page=text]')
    click('#dictate')
    expect(item('#micHelp')).to_contain_text('fixture-asr')
    expect(item('#micHelp')).to_contain_text('费用')
    assert not command({'action':'state'})['microphone']['dictating']
    click('#micStart')
    expect(item('#micFinish')).to_be_visible()
    wait('$("micTime").textContent === "0:04"')
    click('#micFinish')
    expect(item('#editor')).to_have_value('你好',timeout=15000)
    idle()
    click('#translate')
    wait('snapshot.translate')
    click('#sendManual')
    expect(item('#confirmInfo')).to_contain_text('fixture-text-v2')
    shot('consent')
    state = command({'action':'state'})
    assert not state['history'] and not state['sending']
    post = {k:state[k] for k in ('revision','address','port','sound','seconds','template')}
    post.update({'action':'post','plain':'你好','telemetry':False})
    for fields in [{},{'serviceTicket':'expired','serviceConfirmed':True},
                   {'serviceTicket':state['services']['mt']['serviceTicket']}]:
        assert 'error' in command({**post,**fields})
    click('#accept')
    receive()
    idle()
    print('PASS synthetic browser audio → online adapter → private draft, stale confirmation rejection, translated OSC')
    click('#live')
    expect(item('#confirmInfo')).to_contain_text('fixture-text-v2')
    click('#accept')
    wait('snapshot.liveWeb && webLive(snapshot)')
    item('#editor').fill('你好')
    receive()
    click('#live')
    idle()
    print('PASS explicit consent for translated live typing')
    click('nav [data-page=captions]')
    click('#browserCaptions')
    expect(item('#micHelp')).to_contain_text('fixture-asr')
    expect(item('#micHelp')).to_contain_text('fixture-text-v2')
    shot('caption-consent')
    click('#micStart')
    wait('snapshot.voice.active')
    receive()
    click('#stopVoice')
    idle()
    print('PASS synthetic online recognition, online translation and public caption to loopback')
    assert not errors, errors


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('url')
    parser.add_argument('fingerprint')
    parser.add_argument('--screenshots', type=Path)
    parser.add_argument('--remove', action='store_true', help='Download, verify and remove a previously absent SenseVoice test model')
    parser.add_argument('--catalog', action='store_true', help='Use the official catalog to install and remove an offline speech extension and its model')
    parser.add_argument('--benchmark',action='store_true',help='Run the installed ASR and MT models on the Android fixture')
    parser.add_argument('--pose',type=Path,help='An optional public full-body test frame for the Android fixture')
    args = parser.parse_args()
    pin = test_identity(args.url, args.fingerprint)
    if args.screenshots:
        args.screenshots.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory() as temp, socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as receiver, sync_playwright() as pw:
        receiver.bind(('127.0.0.1',0))
        sample = Path(temp) / 'speech.wav'
        sample_file(sample)
        browser = pw.chromium.launch(args=['--disable-dev-shm-usage', '--ignore-certificate-errors-spki-list=' + pin,
            '--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream',
            '--use-file-for-fake-audio-capture=' + str(sample)])
        page = browser.new_page(has_touch=True,locale='zh-CN', viewport={'width':390,'height':844})
        try:
            check(page,args.url,receiver,args.screenshots,args.catalog,args.benchmark or args.pose,args.pose,args.remove)
        except Exception:
            print('UI:',page.locator('dialog[open], #error').all_text_contents()[-1][:480], flush=True)
            if args.screenshots:
                page.screenshot(path=args.screenshots/'failure.png', full_page=True)
            raise
        finally:
            try:
                page.evaluate("""async () => (await api({action:'closeWeb'})).json()""")
            finally:
                browser.close()


if __name__ == '__main__':
    main()
