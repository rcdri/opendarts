/** The same relay as server.js, as a Cloudflare Worker: serves the built app and passes room messages on. Stores nothing. */
import { DurableObject } from 'cloudflare:workers';

const MAX_MESSAGE = 256 * 1024, MAX_DEVICES = 24, PER_SECOND = 40;

export class Room extends DurableObject {
  rate = new WeakMap();

  fetch() {
    if (this.ctx.getWebSockets().length >= MAX_DEVICES) return new Response('This room is full', { status: 403 });
    const { 0: client, 1: server } = new WebSocketPair();
    this.ctx.acceptWebSocket(server); // lets the room sleep between throws
    return new Response(null, { status: 101, webSocket: client });
  }

  webSocketMessage(ws, data) {
    const now = Date.now(), r = this.rate.get(ws) ?? { at: now, n: 0 };
    if (now - r.at > 1000) { r.at = now; r.n = 0; }
    this.rate.set(ws, r);
    if (typeof data !== 'string' || data.length > MAX_MESSAGE || ++r.n > PER_SECOND) return;
    for (const o of this.ctx.getWebSockets()) if (o !== ws) { try { o.send(data); } catch { /* it just left */ } }
  }

  webSocketClose(ws, code) { try { ws.close(code === 1005 || code === 1006 ? 1000 : code); } catch { /* already closed */ } }
}

export default {
  fetch(req, env) {
    const path = new URL(req.url).pathname, code = /^\/room\/([A-Z0-9]{4,8})$/.exec(path)?.[1];
    if (code && req.headers.get('Upgrade') === 'websocket') return env.ROOM.get(env.ROOM.idFromName(code)).fetch(req);
    if (path.startsWith('/room/')) return new Response('Not found', { status: 404 });
    return env.ASSETS.fetch(req);
  },
};
