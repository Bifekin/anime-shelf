// Receives the generated page as 'html' from OnlineSearchImageTest. No browser or network.
const assert = require('node:assert/strict');
const {runInNewContext} = require('node:vm');
const {getEventListeners} = require('node:events');
const {Blob} = require('node:buffer');
const script = html.match(/<script>([\s\S]+?)<\/script>/)[1];

function page(visible, navigation = 'navigate', previous = null) {
    const document = new EventTarget(), window = new EventTarget(), form = new EventTarget();
    const status = {}, button = {}, progress = {}, timers = new Set();
    const history = {state: previous, replaceState(value) { this.state = value; }};
    let now = Date.now(), sent = 0, stopped = 0;
    window.FormDataEvent = true;
    window.stop = () => stopped++;
    document.forms = [form];
    document.getElementById = () => status;
    document.querySelector = selector => selector === 'button' ? button : progress;
    document.visibilityState = visible ? 'visible' : 'hidden';
    form.submit = () => {
        const files = [];
        form.dispatchEvent(Object.assign(new Event('formdata'), {formData: {append: (...args) => files.push(args)}}));
        assert.equal(files.length, 1);
        assert.equal(files[0][0], 'file');
        assert.equal(files[0][1].type, 'image/jpeg');
        assert.equal(files[0][2], 'query.jpg');
        sent++;
    };
    runInNewContext(script, {
        document, window, history, Blob, Date: {now: () => now},
        performance: {getEntriesByType: () => [{type: navigation}]},
        atob: data => Buffer.from(data, 'base64').toString('binary'),
        setTimeout: task => { timers.add(task); return task; },
        clearTimeout: task => timers.delete(task)
    }, {timeout: 2000});
    return {
        visible() {
            document.visibilityState = 'visible';
            document.dispatchEvent(new Event('visibilitychange'));
        },
        event(type, persisted) { window.dispatchEvent(Object.assign(new Event(type), {persisted})); },
        expire() { now += 120000; },
        timeout() { for (const task of timers) { timers.delete(task); task(); } },
        stop() { button.onclick(); },
        check(expected, pending = 0, waiting = 0, stops = 0) {
            assert.equal(sent, expected, 'submissions');
            assert.equal(timers.size, pending, 'pending timers');
            assert.equal(getEventListeners(document, 'visibilitychange').length, waiting, 'visibility handlers');
            assert.equal(stopped, stops, 'window.stop calls');
        }
    };
}

for (const persisted of [true, false]) {
    const left = page(false);
    left.check(0, 0, 1);
    left.event('pagehide', persisted);
    left.event('pageshow', persisted);
    left.visible(); left.visible(); left.timeout();
    left.check(0);
}
const restored = page(false);
restored.event('pageshow', true);
restored.visible();
restored.check(0);

for (const visible of [true, false]) {
    const normal = page(visible);
    normal.check(visible ? 1 : 0, visible ? 1 : 0, visible ? 0 : 1);
    normal.event('pageshow', false);
    normal.visible(); normal.visible();
    normal.check(1, 1);
    normal.event('pagehide', true);
    normal.event('pageshow', true);
    normal.timeout(); normal.visible();
    normal.check(1);
}
const expired = page(false);
expired.expire(); expired.visible(); expired.visible();
expired.check(0);
for (const cancel of [true, false]) {
    const active = page(true);
    if (cancel) active.stop();
    active.timeout(); active.visible(); active.timeout();
    active.check(1, 0, 0, 1);
}
page(true, 'back_forward').check(0);
page(true, 'reload').check(0);
page(true, 'navigate', {sent: true}).check(0);
