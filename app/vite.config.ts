import { createHash } from 'node:crypto';
import preact from '@preact/preset-vite';
import { type Plugin, defineConfig } from 'vite';
import { readFileSync, readdirSync, statSync, writeFileSync } from 'node:fs';
import { join, relative } from 'node:path';

/** Writes a service worker that keeps a copy of every built file, so the app opens and scores with no connection. */
function offline(): Plugin {
  let out = 'dist';
  return {
    name: 'offline',
    apply: 'build',
    configResolved(c) { out = c.build.outDir; },
    closeBundle() {
      const all: string[] = [], walk = (d: string) => readdirSync(d).forEach((f) => { const p = join(d, f); if (statSync(p).isDirectory()) walk(p); else all.push(relative(out, p)); });
      walk(out);
      const files = all.filter((f) => f !== 'sw.js' && !f.endsWith('.map') && !f.startsWith('demo')), h = createHash('sha1');
      files.forEach((f) => h.update(f).update(readFileSync(join(out, f))));
      writeFileSync(join(out, 'sw.js'), `const V='od-${h.digest('hex').slice(0, 10)}',F=${JSON.stringify(['./', ...files.filter((f) => f !== 'index.html')])};
self.addEventListener('install',e=>e.waitUntil(caches.open(V).then(c=>c.addAll(F)).then(()=>self.skipWaiting())));
self.addEventListener('activate',e=>e.waitUntil(caches.keys().then(k=>Promise.all(k.filter(x=>x.startsWith('od-')&&x!==V).map(x=>caches.delete(x)))).then(()=>self.clients.claim())));
self.addEventListener('fetch',e=>{const u=new URL(e.request.url);if(e.request.method!=='GET'||u.origin!==location.origin)return;e.respondWith(caches.open(V).then(async c=>(await c.match(e.request,{ignoreSearch:true}))||(e.request.mode==='navigate'&&(await c.match('./')))||fetch(e.request)))});
`);
    },
  };
}

export default defineConfig({
  base: './',
  plugins: [preact(), offline()],
  build: { target: 'es2019', assetsInlineLimit: 0 },
  worker: { format: 'iife' },
  test: { include: ['test/**/*.test.ts'] },
} as any);
