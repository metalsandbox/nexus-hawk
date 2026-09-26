// Dependency-free state regression tests. Browser rendering is verified separately.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');
const source = fs.readFileSync(path.join(__dirname, '../app/src/main/assets/web/app.js'), 'utf8');
const nodes = new Map();
function element() {
  let html = '';
  return {
    value: '', dataset: {}, attributes: {}, writes: 0, appends: 0, hidden: false,
    classList: {add() {}, remove() {}, toggle() {}},
    set innerHTML(value) { html = value; this.writes++; },
    get innerHTML() { return html; },
    get innerText() { return html.replace(/<[^>]*>/g, ''); },
    insertAdjacentHTML(position, value) { assert.equal(position, 'beforeend'); html += value; this.appends++; },
    setAttribute(key, value) { this.attributes[key] = value; },
    getAttribute(key) { return this.attributes[key]; },
    addEventListener() {}, focus() {}, scrollIntoView() {},
    getContext() { return {}; }, querySelector() { return element(); }
  };
}
const get = selector => { if (!nodes.has(selector)) nodes.set(selector, element()); return nodes.get(selector); };
const pending = [];
const context = vm.createContext({
  document: {querySelector: get, querySelectorAll: () => [], createElement: element, addEventListener() {}},
  location: {search: '', origin: 'http://localhost'}, window: {addEventListener() {}},
  URLSearchParams, URL, setTimeout: () => 0, clearTimeout() {},
  fetch: url => new Promise(resolve => pending.push({url, resolve})),
});
// Omit only startup effects (polling and real WebRTC), retaining the application handlers.
const boot = source.lastIndexOf('\nrefresh();startLive();');
assert.ok(boot > 0, 'startup marker must exist');
vm.runInContext(source.slice(0, boot), context);
vm.runInContext('snack = () => {};', context);
const run = code => vm.runInContext(code, context);
function respond(index, data, ok = true) { pending[index].resolve({ok, status: 500, json: async () => data}); }
const event = id => ({id, state: 'closed', startedAt: 1, endedAt: 2, score: 3});

(async () => {
  let task = run('loadEvents()'); respond(0, [event(1)]); await task;
  const list = get('#event-list'), writes = list.writes;
  task = run('loadEvents()'); respond(1, [event(1)]); await task;
  assert.equal(list.writes, writes, 'unchanged refresh must preserve existing nodes');

  task = run('loadEvents(true)'); respond(2, [event(2)]); await task;
  assert.equal(list.writes, writes, 'load more must not replace old thumbnails');
  assert.equal(list.appends, 1);
  assert.match(pending[2].url, /offset=1/);

  get('#event-date').value = '2026-09-13';
  const old = run('loadEvents()');
  get('#event-date').value = '2026-09-14';
  const current = run('loadEvents()');
  respond(4, [event(4)]); await current;
  respond(3, [event(3)]); await old;
  assert.match(list.innerHTML, /Event 4/);
  assert.doesNotMatch(list.innerHTML, /Event 3/);
  assert.equal(list.attributes['aria-busy'], 'false');

  task = run('loadRecordings()');
  respond(5, []); respond(6, {count: 0}); await task;
  const recordings = get('#recording-list'), emptyWrites = recordings.writes;
  task = run('loadRecordings()'); respond(7, []); respond(8, {count: 0}); await task;
  assert.equal(recordings.writes, emptyWrites, 'empty-state refresh must not recreate its surface');
  assert.match(recordings.innerHTML, /No recordings/);

  get('#event-date').value = '2026-09-15';
  task = run('loadEvents()'); respond(9, null, false); await task;
  assert.match(list.innerHTML, /Could not load events/);
  assert.equal(list.attributes['aria-busy'], 'false');
  assert.equal(get('#more-events').disabled, false);
  console.log('PASS: cached list, append-only pagination, stale response, cached empty state, request failure');
})().catch(error => { console.error(error); process.exitCode = 1; });
