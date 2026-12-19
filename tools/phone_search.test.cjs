// node --test tools/phone_search.test.cjs
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const script = fs.readFileSync(require.resolve('../res/raw/phone_search.js'), 'utf8');

// 手动推进时间和网络回包，验证输入法事件顺序和晚到的旧回包。
function phone() {
    class Element {
        constructor() { this.value = ''; this.dataset = {}; this.children = []; }
        addEventListener(name, cb) { this[name] = cb; }
        appendChild(child) { this.children.push(child); }
        setAttribute(name, value) { this[name] = value; }
        focus() { this.focused = true; }
        setSelectionRange(start, end) { this.selection = [start, end]; }
        set textContent(s) { this.text = s; this.children = []; }
        get textContent() { return this.text; }
    }
    const dom = { search: new Element(), q: new Element(), send: new Element(),
        status: new Element(), words: new Element() };
    const calls = [];
    class XHR {
        open(method, url) { assert.equal(method, 'POST'); this.url = url; }
        setRequestHeader() {}
        send(body) { this.keyword = new URLSearchParams(body).get('q'); calls.push(this); }
        abort() { this.aborted = true; }
        reply(data) { this.status = 200; this.responseText = JSON.stringify(data); this.onload(); }
    }
    let now = 1000;
    const timers = new Map();
    vm.runInNewContext(script, {
        document: { getElementById: name => dom[name], createElement: () => new Element() },
        XMLHttpRequest: XHR, Date: { now: () => now },
        setTimeout(fn, ms) { timers.set(fn, now + ms); return fn; },
        clearTimeout(fn) { timers.delete(fn); }
    });
    return {
        ...dom, calls,
        tick(ms) {
            now += ms;
            for (const [fn, due] of timers) if (due <= now) { timers.delete(fn); fn(); }
        },
        type(value) { dom.q.value = value; dom.q.input({}); },
        submit() {
            let prevented = false;
            dom.search.submit({ preventDefault() { prevented = true; } });
            assert.ok(prevented, '提交不能跳离搜索页');
        }
    };
}

test('组词期间不请求，确认中文的回车不提交，输入停止后才联想', () => {
    const p = phone();
    p.q.compositionstart();
    p.type('zhou');
    p.tick(300);
    p.submit();
    p.q.keydown({ key: 'Enter', isComposing: true });
    p.q.value = '周';
    p.q.compositionend();
    p.submit();
    p.tick(100);
    p.type('周杰');
    p.tick(199);
    assert.equal(p.calls.length, 0);
    p.tick(1);
    assert.equal(p.calls.length, 1);
    assert.equal(p.calls[0].url, '/suggest');
    assert.equal(p.calls[0].keyword, '周杰');
});

test('联想乱序、特殊字符、单击发送、连点去重，成功后保留文字', () => {
    const p = phone();
    p.type('猫'); p.tick(200);
    p.type('猫和'); p.tick(200);
    assert.ok(p.calls[0].aborted);
    const keyword = '猫和老鼠 + 4K & <猫> 🎵';
    p.calls[1].reply([keyword]);
    p.calls[0].reply(['迟到']);
    const item = p.words.children[0].children[0];
    assert.equal(item.textContent, keyword);
    item.onclick();
    p.submit();
    assert.equal(p.calls.length, 3);
    assert.equal(p.calls[2].url, '/do_search?format=json');
    assert.equal(p.calls[2].keyword, keyword);
    p.calls[2].reply({ ok: true });
    p.submit();
    assert.equal(p.calls.length, 3);
    assert.equal(p.status.dataset.state, 'ok');
    assert.equal(p.words.children.length, 0);
    assert.equal(p.q.value, keyword);
});

test('清空后旧联想失效，空词不发送，联想失败仍能搜索，提交超时可以重试', () => {
    const p = phone();
    p.type('abc'); p.tick(200);
    p.type(' '); p.submit();
    p.calls[0].reply(['旧词']);
    assert.equal(p.words.children.length, 0);
    p.type(' 三国 '); p.tick(200);
    p.calls[1].ontimeout();
    p.submit();
    assert.equal(p.calls[2].keyword, '三国');
    p.calls[2].ontimeout();
    assert.equal(p.send.disabled, false);
    assert.equal(p.send.textContent, '重试');
    assert.equal(p.q.value, '三国');
    p.submit();
    p.calls[3].reply({ ok: false, error: '请回到电视主界面' });
    assert.equal(p.status.textContent, '请回到电视主界面');
    p.submit();
    p.calls[4].reply({ ok: true });
    assert.equal(p.status.dataset.state, 'ok');
});

test('等待回执时继续编辑，旧回执不覆盖新内容', () => {
    const p = phone();
    p.type('甲'); p.submit();
    p.type('乙'); p.tick(200);
    p.calls[1].reply(['乙方']);
    const before = p.status.textContent;
    p.calls[0].reply({ ok: true });
    assert.equal(p.status.textContent, before);
    assert.equal(p.q.value, '乙');
    assert.equal(p.send.disabled, false);
    assert.equal(p.words.children[0].children[0].textContent, '乙方');
});

test('补全候选后可继续输入，不触发提交或跳页', () => {
    const p = phone();
    p.type('santi'); p.tick(200);
    p.calls[0].reply(['三体']);
    p.words.children[0].children[1].onclick();
    assert.equal(p.q.value, '三体');
    assert.equal(p.q.focused, true);
    assert.deepEqual(p.q.selection, [2, 2]);
    p.type('三体电'); p.tick(200);
    assert.deepEqual(p.calls.map(x => x.url), ['/suggest', '/suggest']);
    assert.equal(p.calls[1].keyword, '三体电');
});

test('不将分享链接发送给联想接口，软键盘结束组词不会隐式发起搜索', () => {
    const p = phone();
    p.type('https://b23.tv/abc'); p.tick(250);
    assert.match(p.status.textContent, /链接投送/);
    p.q.compositionstart();
    p.q.value = '音乐';
    p.q.compositionend();
    p.submit();
    assert.equal(p.calls.length, 0);
    p.tick(70);
    p.submit();
    p.tick(200);
    assert.equal(p.calls.length, 1);
    assert.equal(p.calls[0].keyword, '音乐');
});
