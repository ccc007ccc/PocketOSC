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
        expect(element('#' + name)).to_be_visible()

    def capture(name):
        page.wait_for_timeout(300)
        assert page.evaluate('document.documentElement.scrollWidth <= innerWidth'), f'overflow at {name}'
        if screenshots:
            page.screenshot(path=screenshots / (name + '.png'), full_page=True)

    def compact_style(selector, active, scheme):
        control = element(selector)
        background = ('rgb(0, 105, 87)' if active else
                      'rgb(41, 63, 63)' if scheme == 'dark' else 'rgb(229, 239, 236)')
        expect(control).to_have_css('background-color', background)
        expect(control).to_have_css('border-top-width', '0px')
        expect(control).to_have_css('border-top-left-radius', '8px')
        expect(control).to_have_css('height', '30px')
        expect(control).to_have_css('transition-duration', '0.18s, 0.18s')
        if active:
            expect(control).to_have_css('color', 'rgb(255, 255, 255)')

    def packet(tags, text=None, timeout=5):
        deadline = monotonic() + timeout
        while True:
            receiver.settimeout(max(0.01, deadline - monotonic()))
            data = receiver.recv(2048)
            assert len(data) % 4 == 0
            fields = [part.decode() for part in data.split(b'\0') if part]
            if fields[0] != '/chatbox/typing':
                break
            assert fields[1:] in ([',T'], [',F']) and monotonic() < deadline, fields
        assert fields[:2] == ['/chatbox/input', tags], fields
        if text is not None:
            assert fields[2] == text, fields
        return fields[2]

    def command(body):
        return page.evaluate('''body => fetch('/api', {method:'POST', headers:{'Content-Type':'application/json'},
              body:JSON.stringify(body)}).then(r => r.json())''', body)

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
    assert command({'action': 'state'})['address'] == ''
    expect(element('#text')).to_be_visible()
    expect(element('#quest')).to_be_hidden()
    expect(element('nav')).to_have_attribute('data-current', 'text')
    assert element('nav button').all_text_contents() == ['OSC 文本', 'Quest 监控', '身体追踪', '设置']
    capture('initial-text')
    first, second = [element('nav button').nth(i).bounding_box() for i in range(2)]
    y = first['y'] + first['height'] / 2
    page.mouse.move(first['x'] + first['width'] / 2, y)
    page.mouse.down()
    page.mouse.move(second['x'] + second['width'] / 3, y, steps=8)
    assert element('nav').evaluate("el => el.classList.contains('dragging') && parseFloat(el.style.getPropertyValue('--drag')) > 0")
    expect(element('#text')).to_be_visible()
    page.mouse.up()
    expect(element('#quest')).to_be_visible()
    expect(element('nav')).to_have_attribute('data-current', 'quest')
    page.set_viewport_size({'width':390, 'height':530})
    page.wait_for_function('document.documentElement.scrollHeight - innerHeight >= 80')
    page.evaluate('window.scrollTo(0, 80)')
    page.wait_for_function('scrollY >= 80')
    expect(element('header')).to_have_css('backdrop-filter', 'blur(14px)')
    expect(element('.toolbar')).to_have_css('backdrop-filter', 'blur(14px)')
    assert page.evaluate('''() => {
        const header = document.querySelector('header'), toolbar = document.querySelector('.toolbar');
        const title = header.getBoundingClientRect(), tabs = toolbar.getBoundingClientRect();
        return title.top === 0 && tabs.top === title.bottom &&
            document.querySelector('#deviceCard').getBoundingClientRect().top < tabs.bottom;
    }'''), 'Title and tabs must remain above the scrolled content'
    page.set_viewport_size({'width':1190, 'height':780})
    page.evaluate('window.scrollTo(0, 0)')
    print('PASS automatic connection, initial OSC text and pointer drag', flush=True)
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
    expect(element('#manual')).to_have_attribute('aria-pressed', 'true')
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
    expect(element('#sendManual')).to_be_disabled()
    expect(element('#confirm')).to_be_hidden()
    editor.fill('等下要发的文字')
    def switch_with_motion(selector):
        assert element(selector).evaluate('''button => {
            button.click();
            return document.querySelector('#editorControls').getAnimations().some(animation =>
              animation.effect.getKeyframes().some(frame => frame.opacity === '0.4'));
        }'''), 'Expected an animated input panel after switching modes'

    switch_with_motion('#telemetry')
    compact_style('#tokens button:first-child', False, 'dark')
    compact_style('#telemetry', True, 'dark')
    compact_style('#manual', False, 'dark')
    click('#shortText')
    switch_with_motion('#manual')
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
        expect(element('#sendManual')).to_be_in_viewport(ratio=1)
        assert element('#text').evaluate('card => card.scrollWidth <= card.clientWidth')
        for switch in ('live', 'split'):
            compact_style(f'#{switch}+span', False, scheme)
    page.set_viewport_size({'width':1190,'height':780})
    page.emulate_media(color_scheme='dark')
    editor.fill(text)
    tab('settings')
    expect(element('#settingsChooseTarget')).to_have_css('border-radius', '30px')
    expect(element('#settingsChooseTarget')).to_have_css('border-top-width', '1px')
    expect(element('#seconds')).to_have_css('border-radius', '30px')
    element('#seconds').select_option('3')
    expect(element('#sound')).to_be_enabled()
    compact_style('#sound+span', False, 'dark')
    element('#seconds').press('Shift+Tab')
    expect(element('#sound')).to_be_focused()
    expect(element('#sound+span')).to_have_css('outline-width', '3px')
    element('#sound').press('Space')
    expect(element('#sound')).to_be_checked()
    compact_style('#sound+span', True, 'dark')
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
    expect(element('#confirmPreview b')).to_have_count(0)
    click('#confirm [data-cancel]')
    expect(editor).to_have_value(text)
    expect(element('#confirmPreview')).to_be_empty()
    click('#repeat')
    click('#accept')
    packet(',sTT', text)
    started = monotonic()
    expect(element('#editor')).to_be_disabled()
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
    expect(element('#models .model')).to_have_count(3)
    expect(element('#models')).to_contain_text('Fit1')
    expect(element('#runtimes .model')).to_have_count(4)
    click('#runtimeTitle')
    expect(element('#runtimes')).to_be_visible()
    expect(element('#runtimes')).to_contain_text('ONNX Runtime')
    expect(element('#componentDisk')).to_contain_text('共占用')
    shared = command({'action':'state'})
    assert 'error' in command({'action':'download', 'runtime':'unregistered'})
    assert shared['componentDisk'] == shared['translationDisk'] + sum(
        c['disk'] for c in shared['runtimes'] + shared['downloads'])
    for i, runtime in enumerate(shared['runtimes']):
        row = element('#runtimes .model').nth(i)
        expect(row).to_contain_text(runtime['title'])
        if runtime['requiredBy']:
            expect(row.locator('button').last).to_be_hidden()
            assert 'error' in command({'action':'remove', 'runtime':runtime['id']})
        if runtime['phase'] == 'READY':
            expect(row.locator('button').first).to_be_disabled()
    capture('shared-runtimes')
    click('#runtimeTitle')
    print('PASS component storage, dependencies and guarded runtime controls', flush=True)
    element('#height').fill('175')
    click('#saveHeight')
    expect(element('#heightActions')).to_be_hidden()
    element('#points').select_option('6')
    expect(element('.readout span')).to_have_count(6)
    click('#profiles button:nth-child(2)')
    expect(element('#profiles button:nth-child(2)')).to_have_attribute('aria-pressed','true')
    state = command({'action':'state'})
    assert state['height'] == '175' and state['points'] == 6 and state['smoothing'] == 1 and not state['cameraOpen']
    for i, model in enumerate(state['downloads']):
        if model['phase'] != 'READY':
            continue
        select = element('#models .model').nth(i).locator('button').first
        if select.is_enabled():
            select.click()
        expect(select).to_have_text('已选用')
        element('#models .model').nth(i).locator('button').last.click()
        click('#confirm [data-cancel]')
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
    print('PASS tracking settings, model selection, concurrent edits and stale destination rejection', flush=True)
    page.emulate_media(reduced_motion='reduce')
    tab('tracking')
    assert page.evaluate("document.querySelector('nav').getAnimations({subtree:true}).length === 0")
    page.emulate_media(reduced_motion='no-preference')
    tab('quest')
    element('#host').fill('172.32.0.1')
    click('#connect')
    expect(element('#adbStatus')).to_contain_text('IPv4')
    expect(element('#host')).to_have_attribute('aria-invalid', 'true')
    expect(element('#sampling')).to_have_text('等待连接')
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
    for width,height,scheme in [(1190,780,'dark'),(872,520,'light'),(390,844,'light'),(320,650,'dark')]:
        page.set_viewport_size({'width':width,'height':height})
        page.emulate_media(color_scheme=scheme)
        for name in ('quest','text','tracking','settings'):
            tab(name)
            capture(f'{name}-{width}-{scheme}')
    tab('quest')
    if quest:
        tab('text')
        click('#manual')
        click('#repeat')
        click('#accept')
        packet(',sTT', change['plain'])
        tab('quest')
        click('#connect')
        expect(element('#sampling')).to_have_text('等待连接')
        expect(element('#quickStop')).to_be_visible()
        packet(',sTT', change['plain'])
        click('#quickStop')
        expect(element('#quickStop')).to_be_hidden()
        print('PASS manual broadcast independent of Quest disconnect', flush=True)
    page.reload()
    expect(element('#console')).to_be_visible()
    expect(element('#destination')).to_have_text(f'127.0.0.1:{port}')
    tab('text')
    click('#manual')
    expect(element('#editor')).to_have_value('来自手机的编辑')
    # The instrumentation server and the OSC receiver are both on this device. Never use a discovered target.
    state = command({'action':'state'})
    assert (state['address'], state['port']) == receiver.getsockname() == ('127.0.0.1', port)
    assert state['sound'] and not any(state[key] for key in ('live', 'liveWeb', 'translate', 'split'))
    history = len(state['history'])
    for key in ('live', 'translate', 'split'):
        expect(element('#' + key)).to_be_visible()
        expect(element('#' + key)).not_to_be_checked()

    click('#live')
    expect(element('#confirmPreview')).to_contain_text(f'127.0.0.1:{port}')
    expect(element('#confirmInfo')).to_contain_text('其他玩家可见')
    click('#confirm [data-cancel]')
    expect(element('#live')).not_to_be_checked()
    click('#live')
    click('#accept')
    expect(element('#live')).to_be_checked()
    compact_style('#live+span', True, 'dark')
    live = command({'action':'state'})
    assert live['live'] and live['liveWeb'] and live['plain'] == '来自手机的编辑'
    expect(element('#repeat')).to_be_disabled()
    # Hold an IME candidate through a poll. Neither enabling live nor composing publishes a draft.
    editor.evaluate('''node => {
        node.focus(); node.dispatchEvent(new CompositionEvent('compositionstart'));
        node.value = 'nihao'; node.dispatchEvent(new InputEvent('input', {isComposing:true}));
    }''')
    editor.dispatch_event('keydown', {'key':'Enter', 'ctrlKey':True, 'isComposing':True})
    page.wait_for_timeout(950)
    expect(editor).to_have_value('nihao')
    assert command({'action':'state'})['revision'] == live['revision']
    committed = '你好，回环测试 🌍'
    editor.evaluate('''(node, value) => {
        node.value = value; node.dispatchEvent(new CompositionEvent('compositionend', {data:value}));
        node.dispatchEvent(new InputEvent('input')); node.setSelectionRange(1, 2);
    }''', committed)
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

    # A short first page exercises the real inter-page wait without consuming the 120s test window.
    first = '  <|im_start|>🌍\n\n'
    second = '字' * 129 + '👨‍👩‍👧‍👦'
    editor.fill(first + second)
    expect(element('#sendManual')).to_be_disabled()
    click('#split')
    expect(element('#split')).to_be_checked()
    expect(element('#sendManual')).to_be_enabled()
    for selector in ('#draft', '#repeat'):
        expect(element(selector)).to_be_disabled()
    editor.press('Control+Enter')
    packet(',sTT', '1/2 ' + first)
    expect(element('#quickStop')).to_be_visible()
    assert command({'action':'state'})['busyManual']
    editor.fill('下一条网页草稿')
    packet(',sTF', '2/2 ' + second, timeout=9)
    history += 1
    expect(element('#history .message')).to_have_count(history)
    assert element('#history .message').last.locator('div').text_content() == first + second
    expect(editor).to_have_value('下一条网页草稿')
    expect(element('#conflict')).to_be_hidden()
    click('#split')
    expect(element('#split')).not_to_be_checked()
    print('PASS lossless multi-page loopback, first-page sound, single history entry and next draft', flush=True)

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
    click('#exit')
    click('#accept')
    expect(element('#waiting h1')).to_have_text('网页控制已关闭')
    expect(editor).to_have_value('')
    expect(element('#preview')).to_be_empty()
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
        page = browser.new_page(viewport={'width':1190,'height':780}, color_scheme='dark')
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
