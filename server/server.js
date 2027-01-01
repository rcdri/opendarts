/**
 * Serves the app and passes room messages between devices. Nothing is written to disk.
 *   PORT=8080 node server.js
 * Phones only allow the camera on https pages, so put this behind a proxy that adds https (Caddy does it in one line).
 */
import { createReadStream } from 'node:fs';
import { stat } from 'node:fs/promises';
import { createServer } from 'node:http';
import { extname, join, normalize, sep } from 'node:path';
import { fileURLToPath } from 'node:url';
import { WebSocketServer } from 'ws';

const TYPES = { '.html': 'text/html; charset=utf-8', '.js': 'text/javascript', '.css': 'text/css', '.svg': 'image/svg+xml', '.png': 'image/png', '.woff2': 'font/woff2', '.webmanifest': 'application/manifest+json', '.odn': 'application/octet-stream' };
const MAX_MESSAGE = 256 * 1024, MAX_DEVICES = 24, PER_SECOND = 40;

export function makeServer(root = join(fileURLToPath(new URL('.', import.meta.url)), '../app/dist')) {
  const http = createServer(async (req, res) => {
    if (req.method !== 'GET' && req.method !== 'HEAD') return void res.writeHead(405).end();
    try {
      const path = normalize(decodeURIComponent(new URL(req.url, 'http://x').pathname)), file = join(root, path.endsWith(sep) ? path + 'index.html' : path);
      if (!file.startsWith(normalize(root) + sep) || !(await stat(file)).isFile()) throw 0;
      res.writeHead(200, { 'content-type': TYPES[extname(file)] ?? 'application/octet-stream', 'cache-control': file.includes(`${sep}assets${sep}`) ? 'public, max-age=31536000, immutable' : 'no-cache', 'x-content-type-options': 'nosniff' });
      if (req.method === 'HEAD') res.end(); else createReadStream(file).pipe(res);
    } catch { res.writeHead(404, { 'content-type': 'text/plain' }).end('Not found'); }
  });

  const rooms = new Map(), wss = new WebSocketServer({ noServer: true, maxPayload: MAX_MESSAGE });
  http.on('upgrade', (req, socket, head) => {
    const code = /^\/room\/([A-Z0-9]{4,8})$/.exec(new URL(req.url, 'http://x').pathname)?.[1], room = rooms.get(code);
    if (!code || (room && room.size >= MAX_DEVICES)) return void socket.end('HTTP/1.1 404 Not Found\r\n\r\n');
    wss.handleUpgrade(req, socket, head, (ws) => {
      const all = rooms.get(code) ?? new Set();
      rooms.set(code, all.add(ws));
      let left = PER_SECOND, since = Date.now();
      ws.alive = true;
      ws.on('pong', () => { ws.alive = true; });
      ws.on('error', () => {});
      ws.on('message', (data, binary) => {
        const now = Date.now();
        if (now - since > 1000) { left = PER_SECOND; since = now; }
        if (binary || left-- <= 0) return;
        for (const o of all) if (o !== ws && o.readyState === 1) o.send(data, { binary: false });
      });
      ws.on('close', () => { all.delete(ws); if (!all.size) rooms.delete(code); });
    });
  });
  const beat = setInterval(() => wss.clients.forEach((ws) => { if (!ws.alive) return ws.terminate(); ws.alive = false; ws.ping(); }), 30000);
  beat.unref();
  http.on('close', () => { clearInterval(beat); wss.clients.forEach((ws) => ws.terminate()); });
  return { http, rooms };
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const port = Number(process.env.PORT ?? 8080);
  makeServer().http.listen(port, () => console.log(`opendarts is on http://localhost:${port}`));
}
