/* Test double for the native "Nearby" Bluetooth plugin: open the site with ?blesim in two tabs of one
 * browser and they can find and play each other as if over Bluetooth. BG_BLESIM.drop(ms) cuts the
 * link for ms milliseconds on both tabs, to test reconnecting. Not loaded unless ?blesim is in the URL.
 */
(function (root) {
  'use strict';
  if (!/[?&]blesim\b/.test(location.search) || typeof BroadcastChannel === 'undefined') return;
  const ch = new BroadcastChannel('bg-blesim');
  const me = Math.random().toString(36).slice(2, 8);
  const L = {}; const emit = (ev, d) => (L[ev] || []).forEach(f => f(d));
  let hosting = null, advT = null, scanning = false, peer = null, down = false;
  const post = m => ch.postMessage(Object.assign({ from: me }, m));
  function cut(ms) { down = true; const p = peer; emit('disconnected', { id: p, reason: 'simulated drop' }); setTimeout(() => { down = false; }, ms); }
  ch.onmessage = e => {
    const m = e.data; if (m.to && m.to !== me) return;
    if (m.k === 'drop') { if (m.from === peer) cut(m.ms); return; }
    if (down) return;
    switch (m.k) {
      case 'adv': if (scanning) emit('found', { id: m.from, name: m.name, rssi: -48 }); break;
      case 'conn': if (hosting && (!peer || peer === m.from)) { peer = m.from; post({ k: 'ack', to: m.from }); emit('connected', { id: m.from }); } break;
      case 'ack': if (peer === m.from) emit('connected', { id: m.from }); break;
      case 'msg': if (m.from === peer) emit('message', { data: m.data }); break;
      case 'bye': if (m.from === peer) { emit('disconnected', { id: m.from, reason: 'peer left' }); if (hosting) peer = null; } break;
    }
  };
  root.BG_BLESIM = {
    me,
    on(ev, cb) { (L[ev] = L[ev] || []).push(cb); return { remove() { L[ev] = L[ev].filter(f => f !== cb); } }; },
    async call(method, o) {
      o = o || {};
      switch (method) {
        case 'state': return { state: 'on' };
        case 'keepAwake': return {};
        case 'host': hosting = o.name; clearInterval(advT); advT = setInterval(() => !down && post({ k: 'adv', name: hosting }), 1000); post({ k: 'adv', name: hosting }); return {};
        case 'scan': scanning = true; return {};
        case 'stopScan': scanning = false; return {};
        case 'connect': peer = o.id; if (!down) post({ k: 'conn', to: o.id }); return {};
        case 'send': if (down || !peer) throw new Error('not connected'); post({ k: 'msg', to: peer, data: o.data }); return {};
        case 'stop': if (peer) post({ k: 'bye', to: peer }); hosting = null; clearInterval(advT); scanning = false; peer = null; return {};
      }
      throw new Error('unknown method ' + method);
    },
    drop(ms) { if (peer) post({ k: 'drop', to: peer, ms: ms || 5000 }); cut(ms || 5000); },
  };
})(window);
