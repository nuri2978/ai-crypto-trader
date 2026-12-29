// Run with: node --test app/src/test/js/adfilter.test.js
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const source = fs.readFileSync(path.join(__dirname, '../../main/assets/adfilter.js'), 'utf8');

function page(pathname = '/watch') {
  const state = { ad: false, tick: null, ticks: [], on: {} };
  const video = { muted: false, currentTime: 0, duration: 15 };
  const player = {
    classList: { contains: () => state.ad },
    querySelector: (selector) => (selector === 'video' ? video : null),
  };
  class Response {
    constructor(body) { this.body = body; }
    async json() { return this.body; }
  }
  const context = vm.createContext({
    Response,
    location: { pathname, hash: '' },
    addEventListener() {},
    setInterval: (fn) => { state.tick = fn; state.ticks.push(fn); },
    document: {
      head: { appendChild() {} },
      getElementById: () => null,
      createElement: () => ({}),
      addEventListener: (type, fn) => { state.on[type] = fn; },
      querySelector: (selector) => (selector === '.html5-video-player' ? player : null),
    },
  });
  vm.runInContext('var window = globalThis; var top = globalThis;', context);
  vm.runInContext(source, context);
  return { context, state, video, Response };
}
const plain = (value) => JSON.parse(JSON.stringify(value));
const RESPONSE = { adPlacements: [1], playerAds: [1], adSlots: [1], videoDetails: { title: 'x' } };
const CLEAN = { videoDetails: { title: 'x' } };

test('ad schedule is removed from every way player data arrives', async () => {
  const { context, Response } = page();
  context.text = JSON.stringify(RESPONSE);
  assert.deepStrictEqual(plain(vm.runInContext('JSON.parse(text)', context)), CLEAN);
  context.text = JSON.stringify([{ playerResponse: RESPONSE }]);
  assert.deepStrictEqual(plain(vm.runInContext('JSON.parse(text)', context)), [{ playerResponse: CLEAN }]);
  assert.deepStrictEqual(plain(await new Response(plain(RESPONSE)).json()), CLEAN);
  context.data = plain(RESPONSE);
  vm.runInContext('var ytInitialPlayerResponse = data;', context);
  assert.deepStrictEqual(plain(vm.runInContext('ytInitialPlayerResponse', context)), CLEAN);
});

test('JSON.parse keeps primitives, null and the reviver', () => {
  const { context } = page();
  assert.strictEqual(vm.runInContext('JSON.parse("null")', context), null);
  assert.strictEqual(vm.runInContext('JSON.parse("5")', context), 5);
  assert.strictEqual(vm.runInContext('JSON.parse("[1,null]", (k, v) => v === 1 ? 2 : v)[0]', context), 2);
});

test('an ad that still starts is skipped and sound is restored', () => {
  const { state, video } = page();
  state.tick();
  assert.strictEqual(video.currentTime, 0);
  state.ad = true;
  state.tick();
  assert.strictEqual(video.muted, true);
  assert.strictEqual(video.currentTime, 15);
  state.ad = false;
  state.tick();
  assert.strictEqual(video.muted, false);
});

test('a video the user muted stays muted after an ad', () => {
  const { state, video } = page();
  video.muted = true;
  state.ad = true;
  state.tick();
  state.ad = false;
  state.tick();
  assert.strictEqual(video.muted, true);
});

test('TV feeds lose ad items; the phone site is left to CSS', async () => {
  const feed = { rows: [{ adSlotRenderer: {} }, { video: 1 }, { items: [{ tvMastheadRenderer: {} }, { video: 2 }] }] };
  const clean = { rows: [{ video: 1 }, { items: [{ video: 2 }] }] };
  const tv = page('/tv');
  tv.context.text = JSON.stringify(feed);
  assert.deepStrictEqual(plain(vm.runInContext('JSON.parse(text)', tv.context)), clean);
  assert.deepStrictEqual(plain(await new tv.Response(plain(feed)).json()), clean);
  const phone = page();
  phone.context.text = JSON.stringify(feed);
  assert.deepStrictEqual(plain(vm.runInContext('JSON.parse(text)', phone.context)), feed);
  assert.strictEqual(phone.context.__duruKey, undefined);
});

test('sound in one page is reported so the app can pause the other', () => {
  const { context, state } = page();
  let calls = 0;
  context.DuruApp = { playing: () => { calls += 1; } };
  state.on.play({ target: { paused: false, muted: true } });
  assert.strictEqual(calls, 0);
  state.on.play({ target: { paused: false, muted: false } });
  assert.strictEqual(calls, 1);
  state.on.volumechange({ target: { paused: true, muted: false } });
  assert.strictEqual(calls, 1);
});

test('the app hears what plays in the background and can control it', () => {
  const { context, state, video } = page();
  const reports = [];
  context.DuruApp = { state: (...args) => reports.push(args) };
  context.document.title = 'Piyano - YouTube';
  const tick = () => state.ticks.forEach((fn) => fn());
  Object.assign(video, {
    paused: false, muted: true, currentTime: 3,
    play() { this.paused = false; }, pause() { this.paused = true; },
  });
  tick();
  assert.deepStrictEqual(reports, [], 'a muted preview is not playback');
  video.muted = false;
  tick();
  tick();
  assert.deepStrictEqual(reports, [[true, 'Piyano', '', 3, 15]]);
  context.__duruMedia('pause');
  tick();
  assert.strictEqual(reports.length, 2);
  assert.strictEqual(reports[1][0], false);
  context.__duruMedia('seek', 9);
  assert.strictEqual(video.currentTime, 9);
  assert.strictEqual(context.document.hidden, false);
  assert.strictEqual(page('/tv').context.__duruMedia, undefined);
});
