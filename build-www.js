#!/usr/bin/env node
// Copies the web app into a folder with only what the app needs (no node_modules, tests, native dirs).
//   node build-www.js         -> www/  for Capacitor (no service worker: native builds bundle the assets)
//   node build-www.js --web   -> dist/ for the website on Cloudflare (with the service worker)
const fs = require('fs'), path = require('path');
const web = process.argv.includes('--web');
const root = __dirname, out = path.join(root, web ? 'dist' : 'www');
const include = ['index.html', 'manifest.webmanifest', 'version.json', 'privacy.html', 'terms.html', 'css', 'js', 'vendor', 'icons'];
if (web) include.push('sw.js', '_headers');
fs.rmSync(out, { recursive: true, force: true }); fs.mkdirSync(out);
for (const item of include) {
  const src = path.join(root, item); if (!fs.existsSync(src)) continue;
  fs.cpSync(src, path.join(out, item), { recursive: true });
}
console.log(path.basename(out) + '/ built from', include.filter(i => fs.existsSync(path.join(root, i))).join(', '));
