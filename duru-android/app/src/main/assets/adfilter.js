// Runs before the page's own scripts on every YouTube document.
(() => {
  'use strict';
  if (window.__duru) return;
  Object.defineProperty(window, '__duru', { value: true });

  // 1. Drop the ad schedule from player data, so the player has no ads to play.
  const AD_KEYS = ['adPlacements', 'adSlots', 'playerAds', 'adBreakHeartbeatParams'];
  const prune = (data) => {
    if (!data || typeof data !== 'object') return data;
    // The player data is either the response itself, nested, or an item of a batch.
    const targets = [data, data.playerResponse];
    if (Array.isArray(data)) for (const item of data) targets.push(item, item && item.playerResponse);
    for (const target of targets) {
      if (!target || typeof target !== 'object') continue;
      for (const key of AD_KEYS) if (key in target) delete target[key];
    }
    return data;
  };

  // The TV interface moves focus between feed items, so ad items are removed from its
  // data instead of being hidden with CSS, which would leave invisible stops.
  const isTv = location.pathname === '/tv';
  const isAdItem = (item) => !!item && typeof item === 'object' &&
    ('adSlotRenderer' in item || 'tvMastheadRenderer' in item);
  const removeAdItems = (node) => {
    if (!node || typeof node !== 'object') return;
    if (Array.isArray(node)) {
      for (let i = node.length - 1; i >= 0; i--) if (isAdItem(node[i])) node.splice(i, 1);
    }
    for (const key in node) removeAdItems(node[key]);
  };

  const parse = JSON.parse;
  JSON.parse = function (...args) {
    const data = prune(parse.apply(this, args));
    if (isTv && /"(adSlotRenderer|tvMastheadRenderer)"/.test(args[0])) removeAdItems(data);
    return data;
  };
  const json = Response.prototype.json;
  Response.prototype.json = function () { 
    return json.call(this).then((data) => {
      prune(data);
      if (isTv) removeAdItems(data);
      return data;
    });
  };

  let initial;
  try {
    Object.defineProperty(window, 'ytInitialPlayerResponse', {
      configurable: true,
      get: () => initial,
      set: (value) => { initial = prune(value); },
    });
  } catch (_) { /* already defined by the page */ }

  // 2. Hide ad cards in feeds, search results and under the video.
  const CSS = `
    ad-slot-renderer, ytm-promoted-video-renderer, ytm-promoted-sparkles-web-renderer,
    ytm-promoted-sparkles-text-search-renderer, ytm-companion-ad-renderer, ytm-companion-slot,
    ytm-display-ad-renderer, ytm-in-feed-ad-layout-renderer, #masthead-ad, ytmusic-mealbar-promo-renderer,
    .ytp-ad-overlay-container, .ytp-ad-message-container
    { display: none !important; }`;
  const addStyle = () => {
    const root = document.head || document.documentElement;
    if (!root || document.getElementById('duru-style')) return;
    const style = document.createElement('style');
    style.id = 'duru-style';
    style.textContent = CSS;
    root.appendChild(style);
  };

  // 3. Fallback: if an ad still starts, mute it and jump to its end.
  let mutedByUs = false;
  const skipAd = () => {
    const player = document.querySelector('.html5-video-player');
    const video = player && player.querySelector('video');
    if (!video) return;
    if (player.classList.contains('ad-showing')) {
      if (!video.muted) { video.muted = true; mutedByUs = true; }
      const button = player.querySelector('.ytp-ad-skip-button, .ytp-ad-skip-button-modern, .ytp-skip-ad-button');
      if (button) button.click();
      if (Number.isFinite(video.duration) && video.currentTime < video.duration - 0.1) {
        video.currentTime = video.duration;
      }
    } else if (mutedByUs) {
      video.muted = false;
      mutedByUs = false;
    }
  };

  // 4. Remote control buttons that WebView does not pass on to the page (see MainActivity).
  if (isTv) {
    const video = () => document.querySelector('video');
    window.__duruKey = (name) => {
      const v = video();
      if (name === 'back') {
        for (const type of ['keydown', 'keyup']) {
          (document.activeElement || document.body).dispatchEvent(new KeyboardEvent(type, {
            key: 'Escape', code: 'Escape', keyCode: 27, which: 27, bubbles: true, cancelable: true,
          }));
        }
      } else if (!v) {
        return;
      } else if (name === 'toggle') {
        if (v.paused) v.play(); else v.pause();
      } else if (name === 'play') {
        v.play();
      } else if (name === 'pause') {
        v.pause();
      } else if (name === 'forward' || name === 'rewind') {
        v.currentTime = Math.max(0, v.currentTime + (name === 'forward' ? 10 : -10));
      }
    };
    // "Exit" in the TV interface closes the window.
    window.close = () => { if (window.DuruApp) DuruApp.exit(); };

    // The page's own keyboard has no Turkish letters, so choosing the search box opens the
    // Android keyboard instead. The page's keyboard next to it keeps working.
    const onSearchBox = (event) => {
      const box = event.target instanceof Element && event.target.closest('ytlr-search-text-box');
      if (!box || !window.DuruApp) return;
      if (event.type !== 'click' && event.keyCode !== 13) return;
      event.preventDefault();
      event.stopImmediatePropagation();
      if (event.type !== 'keyup' && !event.repeat) DuruApp.search();
    };
    for (const type of ['keydown', 'keyup', 'click']) window.addEventListener(type, onSearchBox, true);

    // A cold start shows the profile picker, which forgets the opened link: ask for it again
    // until a profile has been chosen and the page keeps it.
    const link = location.hash;
    if (link.startsWith('#/watch') || link.startsWith('#/search')) {
      let kept = 0;
      let tries = 0;
      const timer = setInterval(() => {
        if (location.hash === link) kept += 1;
        else if (location.hash === '#/') { kept = 0; location.hash = link; }
        else kept = 3; // The user has moved on.
        if (kept >= 3 || (tries += 1) > 120) clearInterval(timer);
      }, 1000);
    }
  } else {
    // Phone: make sure the keyboard opens when a text field is tapped.
    document.addEventListener('focusin', (event) => {
      const tapped = !navigator.userActivation || navigator.userActivation.isActive;
      if (tapped && window.DuruApp && event.target.matches('input, textarea')) DuruApp.keyboard();
    });
    if (window === window.top) backgroundPlayback();
  }

  // Phone: tell the app what is playing, take commands from its notification, and keep the
  // page from pausing itself when the app goes to the background.
  function backgroundPlayback() {
    Object.defineProperty(document, 'hidden', { get: () => false });
    Object.defineProperty(document, 'visibilityState', { get: () => 'visible' });
    window.addEventListener('visibilitychange', (event) => event.stopImmediatePropagation(), true);

    const player = () => document.querySelector('.html5-video-player');
    const media = () => (player() || document).querySelector('video');
    const text = (selector) => {
      const element = document.querySelector(selector);
      return element ? element.textContent.trim() : '';
    };

    let started = false;
    let last = '';
    const report = (force) => {
      if (!window.DuruApp || !DuruApp.state) return;
      const v = media();
      // Muted previews in the feed are not playback; an ad muted by us is a short interruption.
      const playing = !!v && !v.paused && !v.ended && (!v.muted || mutedByUs);
      if (!started && !playing) return;
      started = true;
      const p = player();
      const data = (p && p.getVideoData && p.getVideoData()) || {};
      const title = text('ytmusic-player-bar .title') || data.title ||
        document.title.replace(/ - YouTube( Music)?$/, '');
      const artist = text('ytmusic-player-bar .byline') || data.author || '';
      const duration = v && Number.isFinite(v.duration) ? v.duration : 0;
      const key = [playing, title, artist, Math.round(duration)].join('\n');
      if (key === last && force !== true) return;
      last = key;
      DuruApp.state(playing, title, artist, v ? v.currentTime : 0, duration);
    };
    setInterval(report, 500);
    document.addEventListener('seeked', () => report(true), true);

    window.__duruMedia = (command, value) => {
      const v = media();
      const p = player();
      if (command === 'next' || command === 'previous') {
        const button = document.querySelector(`ytmusic-player-bar .${command}-button`);
        const method = command === 'next' ? 'nextVideo' : 'previousVideo';
        if (button) button.click(); else if (p && p[method]) p[method]();
      } else if (!v) {
        return;
      } else if (command === 'play') {
        v.play();
      } else if (command === 'pause') {
        v.pause();
      } else if (command === 'seek') {
        v.currentTime = value;
      }
    };
  }

  // 5. Video and Music are separate pages in one app: when one makes sound, the app pauses
  // the other. Muted previews in the video feed do not count.
  const onSound = (event) => {
    const media = event.target;
    if (window.DuruApp && DuruApp.playing && !media.paused && !media.muted) DuruApp.playing();
  };
  document.addEventListener('play', onSound, true);
  document.addEventListener('volumechange', onSound, true);

  addStyle();
  document.addEventListener('DOMContentLoaded', addStyle);
  setInterval(() => { addStyle(); skipAd(); }, 300);
})();
