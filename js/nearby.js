/* Nearby play over Bluetooth LE (store apps only; the website keeps the Wi-Fi code pairing in net.js).
 *
 * The native side is our own small Capacitor plugin, "Nearby" (ios/App/App/NearbyPlugin.swift,
 * android/.../NearbyPlugin.java). The host phone advertises a "table" with the player's name; the
 * other phone lists the tables it can hear and connects to one with a tap. No hotspot, no codes, no
 * camera, and it works iPhone <-> Android in flight mode with Bluetooth on.
 *
 * Plugin API (all promises):  state() -> {state: on|off|unauthorized|unsupported|unknown}
 *   host({name})   scan()   stopScan()   connect({id})   send({data})   stop()   keepAwake({on})
 * Events: found {id,name,rssi} · connected {id} · disconnected {id,reason} · message {data} · state {state}
 * Messages are strings; the plugin splits them into BLE-sized chunks and joins them again.
 *
 * BLELink has the same interface as the other transports (send/onopen/onmessage/onclose) plus
 * onlinkdown(reason) / onresume() for short drops: the guest keeps trying to reconnect for a while
 * and the host keeps its table open, so a game survives a phone being pocketed or walking apart.
 *
 * For testing in a browser, js/blesim.js (loaded with ?blesim) provides the same plugin between tabs.
 */
(function (root) {
  'use strict';
  const GIVE_UP_MS = 90000;   // how long a dropped game waits for the other phone to come back
  const RETRY_MS = 3000;      // guest: how often to try to reconnect

  function plugin() {
    if (root.BG_BLESIM) return root.BG_BLESIM;
    const C = root.Capacitor;
    if (!C || !C.isNativePlatform || !C.isNativePlatform() || !C.nativePromise) return null;
    if (Array.isArray(C.PluginHeaders) && !C.PluginHeaders.some(h => h.name === 'Nearby')) return null;
    return {
      call: (m, o) => C.nativePromise('Nearby', m, o || {}),
      on: (ev, cb) => C.addListener('Nearby', ev, (data, err) => { if (!err) cb(data || {}); }),
    };
  }

  // One set of native listeners for the whole app; links and the table list subscribe here.
  const subs = { found: new Set(), connected: new Set(), disconnected: new Set(), message: new Set(), state: new Set() };
  let wired = false;
  function wire() {
    const P = plugin(); if (!P || wired) return P; wired = true;
    Object.keys(subs).forEach(ev => P.on(ev, d => subs[ev].forEach(f => { try { f(d); } catch (e) { console.warn(e); } })));
    return P;
  }
  function on(ev, f) { subs[ev].add(f); return () => subs[ev].delete(f); }

  function errState(e) {
    const s = String((e && (e.code || e.message)) || e);
    return /unauthori|denied|permission/i.test(s) ? 'unauthorized' : /off|powered/i.test(s) ? 'off' : /unsupported/i.test(s) ? 'unsupported' : 'error';
  }

  class BLELink {
    constructor(role) {
      this.role = role; this.P = wire();
      this.onopen = this.onmessage = this.onclose = this.onlinkdown = this.onresume = null;
      this.connected = false; this.closed = false; this.opened = false; this.peer = null;
      this._offs = [on('connected', d => this._up(d)), on('disconnected', d => this._down(d)), on('message', d => this._msg(d))];
      this._giveUp = null; this._retry = null;
    }
    async host(name) { this.P.call('keepAwake', { on: true }).catch(() => {}); await this.P.call('host', { name }); }
    async join(id) { this.peer = id; this.P.call('keepAwake', { on: true }).catch(() => {}); await this.P.call('stopScan').catch(() => {}); await this.P.call('connect', { id }); this._armGiveUp('Could not connect to that table. Make sure the other phone is still hosting, then try again.', 25000); }
    _up(d) {
      if (this.closed) return;
      clearTimeout(this._giveUp); clearInterval(this._retry); this._retry = null;
      this.connected = true;
      if (!this.opened) { this.opened = true; if (this.onopen) this.onopen(); }
      else if (this.onresume) this.onresume();
    }
    _down(d) {
      if (this.closed) return;
      const was = this.connected; this.connected = false;
      if (!this.opened) return; // still trying the first connection: the give-up timer reports failure
      if (was && this.onlinkdown) this.onlinkdown(this.role === 'host' ? 'Lost the other phone — waiting for it to come back…' : 'Connection lost — reconnecting…');
      if (this.role === 'guest' && !this._retry) {
        this._retry = setInterval(() => { if (!this.closed && !this.connected) this.P.call('connect', { id: this.peer }).catch(() => {}); }, RETRY_MS);
        this.P.call('connect', { id: this.peer }).catch(() => {});
      }
      this._armGiveUp('The other phone has been out of reach for too long.');
    }
    _armGiveUp(reason, ms) {
      clearTimeout(this._giveUp);
      this._giveUp = setTimeout(() => { if (!this.closed && !this.connected) { clearInterval(this._retry); this._retry = null; if (this.onclose) this.onclose(reason); } }, ms || GIVE_UP_MS);
    }
    _msg(d) { if (this.closed || !this.onmessage) return; try { this.onmessage(JSON.parse(d.data)); } catch (e) { console.warn('bad message', e); } }
    send(obj) { if (!this.connected) return false; this.P.call('send', { data: JSON.stringify(obj) }).catch(() => {}); return true; }
    close() {
      if (this.closed) return; this.closed = true; this.connected = false;
      clearTimeout(this._giveUp); clearInterval(this._retry); this._offs.forEach(f => f());
      this.P.call('stop').catch(() => {}); this.P.call('keepAwake', { on: false }).catch(() => {});
    }
  }

  // Live list of tables in range for the join side. onchange(list) gets [{id,name,rssi}], strongest first.
  class TableScanner {
    constructor(onchange) { this.P = wire(); this.onchange = onchange; this.tables = new Map(); this.timer = null; this.off = null; }
    async start() {
      this.stop(true);
      this.off = on('found', d => { if (!d.id) return; const had = this.tables.has(d.id); this.tables.set(d.id, { id: d.id, name: String(d.name || 'Player').slice(0, 24), rssi: d.rssi | 0, seen: Date.now() }); if (!had) this._emit(); });
      this.timer = setInterval(() => { let gone = false; for (const [k, t] of this.tables) if (Date.now() - t.seen > 8000) { this.tables.delete(k); gone = true; } if (gone) this._emit(); }, 2000);
      this._emit();
      await this.P.call('scan');
    }
    _emit() { if (this.onchange) this.onchange([...this.tables.values()].sort((a, b) => b.rssi - a.rssi)); }
    stop(quiet) { clearInterval(this.timer); this.timer = null; if (this.off) this.off(); this.off = null; this.tables.clear(); if (!quiet) this.P.call('stopScan').catch(() => {}); }
  }

  async function state() {
    const P = wire(); if (!P) return 'unsupported';
    try { const r = await P.call('state'); return r.state || 'unknown'; } catch (e) { return errState(e); }
  }

  function keepAwake(on) { const P = wire(); if (P) P.call('keepAwake', { on: !!on }).catch(() => {}); }

  root.BGNearby = { available: () => !!plugin(), state, keepAwake, onState: f => { wire(); return on('state', d => f(d.state)); }, BLELink, TableScanner, errState };
})(window);
