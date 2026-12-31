#!/usr/bin/env python3
"""Opt-in local Wi-Fi acceptance of browser audio, OSCQuery and game-mic transitions.
Advertise a temporary synthetic VRChat OSCQuery service. Only requests from this device
are accepted. All outgoing OSC goes to an ephemeral loopback UDP port.
"""
import argparse
import base64
import ipaddress
import json
import runpy
import socket
import threading
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import ifaddr
from playwright.sync_api import sync_playwright, expect
from zeroconf import ServiceInfo, Zeroconf


def game_check(page, url, udp, game):
    sample = Path('app/src/main/res/raw/offline_benchmark_speech.pcm').read_bytes()
    page.set_default_timeout(12000)
    page.on('pageerror',lambda err: print('JS',err))
    page.goto(url)
    page.wait_for_selector('#console')
    # No physical mic. Feed a single, timed English sentence on demand through Web Audio.
    page.evaluate("""base64 => {
      const values = new Int16Array(Uint8Array.from(atob(base64), c => c.charCodeAt(0)).buffer);
      AudioContext.prototype.createMediaStreamSource = function () {
        const ctx = this;
        const dest = ctx.createGain();
        const silence = ctx.createConstantSource();
        silence.offset.value = 0;
        silence.connect(dest);

        silence.start();
        window.say = () => {
          const source = ctx.createBufferSource();
          source.buffer = ctx.createBuffer(1, values.length, 16000);
          source.buffer.getChannelData(0).set(Float32Array.from(values, x => x/32768));
          source.connect(dest);
          source.start();
        };
        window.fixture = ctx;
        return dest;
      };
      const send = window.fetch;
      window.counts = {silent:0, invalid:0, audible:0};
      window.lastWindow = -1;
      window.fetch = async (path,opts) => {
        if (path === '/microphone' && opts.body instanceof ArrayBuffer) {
          const id = Number(opts.headers['X-PocketOSC-Window']);
          const speech = new Int16Array(opts.body).some(x => Math.abs(x)>1000);
          if (id === 0 && speech) counts.invalid++;
          if (id === 0) counts.silent++;
          if (id > 0 && speech) counts.audible++;
          window.lastWindow = id;
        }
        return send(path,opts);
      };
    }""", base64.b64encode(sample).decode())
    port = udp.getsockname()[1]
    page.wait_for_function("""port => snapshot.oscDevices.some(d => d.address === '127.0.0.1' &&
        d.port === port && d.name.startsWith('VRChat-Client-PocketTest-'))""", arg=port, timeout=24000)
    state = page.evaluate("""async port => await (await api({action:'target',address:'127.0.0.1',port})).json()""", port)
    assert not state.get('error'), state.get('error')
    page.locator('nav [data-page=captions]').click()
    page.wait_for_function('port => snapshot.port === port', arg=port)
    if not state['voice']['followGameMic']:
        page.locator('#followGameMic').click()
        page.wait_for_function('() => snapshot.voice.followGameMic')
    page.locator('#browserCaptions').click()
    page.locator('#micStart').click()
    expect(page.locator('#micState')).to_have_text('游戏已静音 · 暂停接收新语音')
    page.wait_for_function('() => lastWindow === 0')
    page.evaluate('say()')
    udp.settimeout(4.0)
    try:
        udp.recv(4096)
        raise AssertionError('Muted input reached OSC')
    except TimeoutError:
        pass
    print('PASS Android discovered the synthetic OSCQuery device, browser mic muted', flush=True)
    game.muted = False
    page.wait_for_function("() => snapshot.voice.gameMic === 'OPEN' && lastWindow > 0")
    first = page.evaluate('lastWindow')
    page.evaluate('say()')
    # The sample ends at 2.95 s. Mute while the translation is still being finalized.
    time.sleep(2.95)
    game.muted = True
    expect(page.locator('#micState')).to_have_text('游戏已静音 · 暂停接收新语音')
    page.wait_for_function('() => lastWindow === 0')
    udp.settimeout(25)
    packet = udp.recv(4096)
    assert packet.startswith(b'/chatbox/input\x00\x00,sTF\x00')
    text = packet[24:].split(b'\0',1)[0].decode('utf-8')
    assert 'blue portal' in text.lower() and any('\u4e00' <= c <= '\u9fff' for c in text), text
    print('PASS confirmed phrase delivered across mute', repr(text), flush=True)
    game.muted = None
    expect(page.locator('#micState')).to_have_text('等待读取游戏麦克风状态')
    page.evaluate('say()')
    time.sleep(3.4)
    game.muted = False
    page.wait_for_function("id => snapshot.voice.gameMic === 'OPEN' && lastWindow > id", arg=first)
    udp.settimeout(1.3)
    try:
        udp.recv(4096)
        raise AssertionError('Unconfirmed audio crossed an unmute')
    except TimeoutError:
        pass
    page.evaluate('say()')
    udp.settimeout(20)
    fresh = udp.recv(4096)
    assert fresh.startswith(b'/chatbox/input\x00\x00,sTF\x00')
    spoken = fresh[24:].split(b'\0',1)[0].decode('utf-8')
    print('Reopened mic received', repr(spoken), flush=True)
    assert 'blue portal' in spoken.lower(), spoken
    stats = page.evaluate('counts')
    assert stats['invalid'] == 0 and stats['silent'] > 0 and stats['audible'] > 0, stats
    assert game.readings > 8
    page.locator('#stopVoice').click()
    page.wait_for_function('() => !snapshot.voice.active')
    page.wait_for_function("() => fixture.state === 'closed'")
    print('PASS unknown, reopen, fresh sentence, stop', stats, game.readings, flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('url')
    parser.add_argument('fingerprint')
    parser.add_argument('--interface', required=True, help='Local Wi-Fi interface on the Android host')
    args = parser.parse_args()
    pin = runpy.run_path('tools/check-browser-voice.py')['test_identity'](args.url, args.fingerprint)
    ip, = [i.ip for a in ifaddr.get_adapters() if a.name == args.interface for i in a.ips
           if i.is_IPv4 and ipaddress.ip_address(i.ip).is_private and not ipaddress.ip_address(i.ip).is_loopback]

    class Query(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def do_GET(self):
            if self.client_address[0] != ip:
                return
            if self.path == '/?HOST_INFO':
                result = dict(OSC_PORT=udp.getsockname()[1], OSC_TRANSPORT='UDP')
            elif self.path == '/avatar/parameters/MuteSelf?VALUE':
                result = dict(VALUE=[game.muted])
                game.readings += 1
            else:
                self.send_error(404)
                return
            body = json.dumps(result).encode('ascii')
            self.send_response(200)
            self.send_header('Content-Length',str(len(body)))
            self.end_headers()
            self.wfile.write(body)

    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as udp, ThreadingHTTPServer((ip, 0), Query) as game:
        udp.bind(('127.0.0.1',0))
        game.muted = True
        game.readings = 0
        thread = threading.Thread(target=game.serve_forever, daemon=True)
        thread.start()
        service = '_oscjson._tcp.local.'
        name = 'VRChat-Client-PocketTest-' + uuid.uuid4().hex[:8]
        entry = ServiceInfo(service,name+'.'+service,addresses=[socket.inet_aton(ip)],
                            port=game.server_port,server=name+'.local.')
        lan = Zeroconf(interfaces=[ip])
        try:
            lan.register_service(entry)
            with sync_playwright() as pw:
                browser = pw.chromium.launch(args=['--disable-dev-shm-usage','--autoplay-policy=no-user-gesture-required',
                    '--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream',
                    '--ignore-certificate-errors-spki-list='+pin])
                page = browser.new_page(locale='zh-CN',viewport={'width':980,'height':700})
                try:
                    game_check(page,args.url,udp,game)
                except Exception:
                    print("fixture",game.readings,page.evaluate("""() => [window.fixture?.state, window.counts, window.lastWindow,
                      snapshot.voice.gameMic, $('micHelp').textContent]"""), flush=True)
                    raise
                finally:
                    try:
                        page.evaluate("""async () => (await api({action:'closeWeb'})).json()""")
                    finally:
                        browser.close()
        finally:
            lan.unregister_service(entry)
            lan.close()
            game.shutdown()
            thread.join()


if __name__ == '__main__':
    main()
