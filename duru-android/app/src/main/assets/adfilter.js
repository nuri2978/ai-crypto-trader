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

  const parse = JSON.parse;
  JSON.parse = function (...args) { return prune(parse.apply(this, args)); };
  const json = Response.prototype.json;
  Response.prototype.json = function () { return json.call(this).then(prune); };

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
    ytm-display-ad-renderer, ytm-in-feed-ad-layout-renderer, #masthead-ad,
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

  addStyle();
  document.addEventListener('DOMContentLoaded', addStyle);
  setInterval(() => { addStyle(); skipAd(); }, 300);
})();
