#!/usr/bin/env python3
"""Check the Android controller with a synthetic Chromium microphone and loopback OSC only."""
import argparse
import base64
import hashlib
from pathlib import Path
import re
import socket
import ssl
import subprocess
import tempfile
import wave
from urllib.parse import urlsplit

from playwright.sync_api import expect, sync_playwright


def test_identity(url, fingerprint):
    if not re.fullmatch(r'https://127\.0\.0\.1:\d{1,5}', url):
        raise ValueError('Use the HTTPS URL printed by the isolated Android fixture')
    cert = ssl.get_server_certificate(('127.0.0.1', urlsplit(url).port), timeout=6)
    assert hashlib.sha256(ssl.PEM_cert_to_DER_cert(cert)).hexdigest() == fingerprint.lower().replace(':', '')
    # Trust only the public key printed by this fixture, for this temporary browser.
    public = subprocess.run(['openssl', 'x509', '-pubkey', '-noout'], check=True,
                            input=cert.encode(), capture_output=True).stdout
    der = subprocess.run(['openssl', 'pkey', '-pubin', '-outform', 'DER'], check=True,
                         input=public, capture_output=True).stdout
    return base64.b64encode(hashlib.sha256(der).digest()).decode()


def sample_file(path):
    pcm = Path('app/src/main/res/raw/offline_benchmark_speech.pcm').read_bytes()
    with wave.open(str(path), 'wb') as out:
        out.setparams((1, 2, 16000, 0, 'NONE', ''))
        out.writeframes(bytes(19200) + pcm + bytes(160000))


def check_resampling(page):
    # 1.28 s is an integer number of both 128-sample render quanta and 80 ms
    # batches at all three rates. The sign change splits a quantum at 44.1 kHz.
    for rate in (16000, 44100, 48000):
        result = page.evaluate("""async rate => {
            const frames = rate * 128 / 100;
            const context = new OfflineAudioContext(1, frames, rate);
            await context.audioWorklet.addModule('/controller-pcm.js');
            const source = context.createBufferSource();
            source.buffer = context.createBuffer(1, frames, rate);
            const samples = source.buffer.getChannelData(0);
            samples.fill(-1, 0, frames / 2);
            samples.fill(.5, frames / 2);
            const node = new AudioWorkletNode(context, 'pocket-pcm',
                {channelCount:1, channelCountMode:'explicit', outputChannelCount:[1]});
            const batches = [];
            const delivered = new Promise((resolve, reject) => {
                const timer = setTimeout(() => reject(Error('Missing PCM batch at ' + rate)), 5000);
                node.port.onmessage = ({data}) => {
                    const view = new DataView(data.data);
                    const expected = batches.length < 8 ? -32768 : 16384;
                    for (let i = 0; i < view.byteLength; i += 2)
                        if (view.getInt16(i, true) !== expected) return reject(Error('PCM mismatch at ' + rate));
                    batches.push(view.byteLength);
                    if (batches.length === 16) { clearTimeout(timer); resolve() }
                };
            });
            source.connect(node).connect(context.destination);
            source.start();
            const [output] = await Promise.all([context.startRendering(), delivered]);
            node.port.close();
            return {batches, silent:output.getChannelData(0).every(value => value === 0)};
        }""", rate)
        assert result == {'batches': [2560] * 16, 'silent': True}, (rate, result)
    print('PASS AudioWorklet 16/44.1/48 kHz, frame alignment, PCM16LE and silent output', flush=True)


def check(page, url, receiver, images):
    errors = []
    page.set_default_timeout(8000)
    page.on('pageerror', lambda error: errors.append(str(error)))
    page.on('console', lambda message: print('Browser error:', message.text, flush=True)
            if message.type == 'error' else None)
    item = page.locator

    def capture(name):
        if images:
            page.wait_for_timeout(400)
            page.screenshot(path=images / (name + '.png'))

    def click(selector):
        item(selector).click()

    def command(body):
        return page.evaluate("""async body => (await api(body)).json()""", body)

    def idle():
        page.wait_for_function("""() => !snapshot.voice.active && !snapshot.microphone.dictating &&
            !snapshot.microphone.captioning && !snapshot.targetLocked""")
        assert page.evaluate('() => window.fixtureTracks.every(track => track.readyState === "ended")')

    page.add_init_script("""(() => {
        window.fixtureTracks = [];
        const request = navigator.mediaDevices.getUserMedia.bind(navigator.mediaDevices);
        navigator.mediaDevices.getUserMedia = async constraints => {
            if (window.rejectInput) throw new DOMException('Fixture denied','NotAllowedError');
            const stream = await request(constraints);
            if (window.deferInput) await new Promise(resolve => window.releaseInput = resolve);
            window.fixtureTracks.push(...stream.getTracks());
            return stream;
        };
    })()""")
    page.goto(url)
    expect(item('#console')).to_be_visible()
    assert page.evaluate('() => isSecureContext && location.protocol === "https:"')
    state = command({'action':'state'})
    assert state['microphone']['allowed'] and state['microphone']['asrReady'] and state['microphone']['mtReady']
    assert not state['voice']['active'] and not state['plain']
    assert 'error' in command({'action':'microphone', 'mode':'dictation'})
    assert page.evaluate('() => window.fixtureTracks.length') == 0
    print('PASS HTTPS identity, offline models and idle browser', flush=True)
    check_resampling(page)
    page.evaluate('() => window.rejectInput = true')
    click('#dictate')
    expect(item('#micHelp')).to_contain_text('没有麦克风权限')
    assert not command({'action':'state'})['microphone']['dictating']
    click('#micDismiss')
    page.evaluate('() => { window.rejectInput = false; window.deferInput = true }')
    click('#dictate')
    page.wait_for_function('() => !!window.releaseInput')
    click('#micCancel')
    page.evaluate('() => { window.releaseInput(); window.deferInput = false }')
    page.wait_for_function('() => window.fixtureTracks.length === 1')
    idle()
    print('PASS denied permission and cancellation while permission is pending', flush=True)

    # No audio: guests cannot read a take, end it, or cause it to survive a lost owner.
    page.evaluate("""async () => {
        window.micCommand = async (id,action,extra={}) => {
            const response = await fetch('/microphone',{method:'POST',
                headers:{'Content-Type':'application/json','X-PocketOSC-Stream':id.repeat(32)},
                body:JSON.stringify({action,...extra})});
            return response.json();
        };
        window.previousGrant = snapshot.microphone.consent;
        const started = await micCommand('1','start',{mode:'dictation',consent:previousGrant});
        if (!started.ok) throw Error(JSON.stringify(started));
        if (!(await micCommand('2','result')).error) throw Error('Another tab read dictation');
        await micCommand('2','cancel');
    }""")
    owner = command({'action':'state'})
    assert owner['microphone']['dictating'] and owner['targetLocked']
    assert 'partial' not in owner['microphone'] and 'stream' not in owner['microphone']
    page.wait_for_function('() => snapshot.microphone.dictating')
    idle()
    assert page.evaluate("""async () => (await micCommand('1','start',
        {mode:'dictation',consent:previousGrant})).error === 'changed'""")
    print('PASS separate stream ownership, no-audio timeout and stale start rejection', flush=True)

    port = receiver.getsockname()[1]
    click('#target')
    click('#useBrowser')
    expect(item('#address')).to_have_value('127.0.0.1')
    item('#port').fill(str(port))
    click('#setTarget')
    expect(item('#destination')).to_have_text(f'127.0.0.1:{port}')
    editor = item('#editor')
    editor.fill('前文 [] 后文')
    editor.evaluate('e => e.setSelectionRange(4,4)')
    capture('chat')
    click('#dictate')
    expect(item('#micFinish')).to_be_visible()
    page.wait_for_function('() => $("micPartial").textContent.length > 0')
    capture('listening')
    page.wait_for_function('() => $("micTime").textContent === "0:04"')
    assert command({'action':'state'})['plain'] == ''
    click('#micFinish')
    expect(item('#micDialog')).to_be_hidden(timeout=15000)
    expect(editor).to_have_value(re.compile(r'^前文 \[.*blue portal.*\] 后文$'))
    idle()
    state = command({'action':'state'})
    assert state['plain'] == '' and not state['history']
    receiver.settimeout(.35)
    try:
        receiver.recv(2048)
        raise AssertionError('Dictation unexpectedly published to OSC')
    except TimeoutError:
        pass
    print('PASS synthetic Web Audio → Android Vosk → private partials → selection in unsent draft', flush=True)

    before = editor.input_value()
    click('#dictate')
    expect(item('#micFinish')).to_be_visible()
    click('#micCancel')
    idle()
    expect(editor).to_have_value(before)
    print('PASS cancel releases microphone and preserves draft', flush=True)

    click('nav [data-page=captions]')
    expect(item('#captionOriginal')).to_be_enabled()
    click('#followGameMic')
    page.wait_for_function('() => snapshot.voice.followGameMic')
    click('#browserCaptions')
    expect(item('#micHelp')).to_contain_text('仅在 VRChat 开麦时识别')
    expect(item('#micStart')).to_be_visible()
    click('#micStart')
    expect(item('#micState')).to_have_text('等待读取游戏麦克风状态')
    expect(item('#followGameMic')).to_be_disabled()
    capture('waiting')
    assert command({'action':'state'})['voice']['gameMic'] == 'WAITING'
    receiver.settimeout(4.5)
    try:
        receiver.recv(2048)
        raise AssertionError('Published without a game mic reading')
    except TimeoutError:
        pass
    expect(item('#captionResult')).to_be_hidden()
    click('#stopVoice')
    idle()
    print('PASS browser follows the app mic policy and stays silent without OSCQuery', flush=True)
    click('#followGameMic')
    page.wait_for_function('() => !snapshot.voice.followGameMic')
    click('#browserCaptions')
    expect(item('#micStart')).to_be_visible()
    assert 'error' not in command({'action':'target','address':'127.0.0.1','port':port + 1 if port < 65535 else port - 1})
    expect(item('#micHelp')).to_contain_text('目标已变化')
    expect(item('#micStart')).to_be_hidden()
    click('#micCancel')
    assert 'error' not in command({'action':'target','address':'127.0.0.1','port':port})
    expect(item('#destination')).to_have_text(f'127.0.0.1:{port}')
    print('PASS game-mic policy and pending confirmation invalidated by a target edit', flush=True)
    click('#browserCaptions')
    expect(item('#micStart')).to_be_visible()
    expect(item('#micStatus')).to_contain_text(f'127.0.0.1:{port}')
    assert not command({'action':'state'})['voice']['active']
    capture('confirmation')
    click('#micStart')
    expect(item('#stopVoice')).to_be_visible()
    expect(item('#micState')).to_have_text('浏览器正在收音和翻译')
    expect(item('#captionOriginal')).to_be_disabled()
    assert 'error' in command({'action':'target','address':'','port':9000})
    receiver.settimeout(35)
    packet = receiver.recv(2048)
    assert packet.startswith(b'/chatbox/input\x00\x00,sTF\x00'), packet[:32]
    text = packet[24:].split(b'\0',1)[0].decode()
    assert re.search('[一-鿿]', text) and 'blue portal' in text, text
    expect(item('#captionText')).to_contain_text('blue portal')
    capture('captions')
    click('#stopVoice')
    idle()
    print('PASS browser captions → Vosk → Hy-MT3 → public OSC on loopback, stop and release', flush=True)
    page.set_viewport_size({'width':320, 'height':490})
    for background in (False, True):
        click('#browserCaptions')
        expect(item('#micStart')).to_be_visible()
        if background:
            click('#micBackgroundRow')
            expect(item('#micBackground')).to_be_checked()
        page.wait_for_function("""() => {
            const el = $('micDialog');
            return el.scrollWidth <= el.clientWidth && el.getBoundingClientRect().bottom <= innerHeight;
        }""")
        click('#micStart')
        expect(item('#stopVoice')).to_be_visible()
        page.evaluate("""() => {
            Object.defineProperty(document,'hidden',{configurable:true,value:true});
            document.dispatchEvent(new Event('visibilitychange'));
        }""")
        page.wait_for_timeout(600)
        assert command({'action':'state'})['voice']['active'] is background
        page.evaluate("""() => {
            delete document.hidden;
            document.dispatchEvent(new Event('visibilitychange'));
        }""")
        if background:
            click('#quickStop')
        idle()
    print('PASS default hide stops input, explicit background choice, narrow window and quick stop', flush=True)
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
        page = browser.new_page(locale='zh-CN', viewport={'width':390,'height':844})
        try:
            check(page,args.url,receiver,args.screenshots)
        except Exception:
            print('Mic UI:',page.locator('#micDialog').text_content()[:500], flush=True)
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
