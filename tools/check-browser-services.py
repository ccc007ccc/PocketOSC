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


def check(page, url, receiver, images):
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
            check(page,args.url,receiver,args.screenshots)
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
