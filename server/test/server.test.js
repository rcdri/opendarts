import assert from 'node:assert/strict';
import { mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { after, before, test } from 'node:test';
import { WebSocket } from 'ws';
import { makeServer } from '../server.js';

let s, base;
before(async () => {
  const root = mkdtempSync(join(tmpdir(), 'od-'));
  writeFileSync(join(root, 'index.html'), '<h1>hi</h1>');
  s = makeServer(root);
  await new Promise((ok) => s.http.listen(0, '127.0.0.1', ok));
  base = `127.0.0.1:${s.http.address().port}`;
});
after(() => s.http.close());
const join_ = (code) => new Promise((ok, no) => { const w = new WebSocket(`ws://${base}/room/${code}`); w.got = []; w.on('message', (m) => w.got.push(String(m))); w.on('open', () => ok(w)); w.on('error', no); });
const wait = (ms = 60) => new Promise((ok) => setTimeout(ok, ms));

test('messages reach the same room only, and never echo back', async () => {
  const a = await join_('ABCD23'), b = await join_('ABCD23'), c = await join_('ZZZZ99');
  a.send('hello'); await wait();
  assert.deepEqual([a.got, b.got, c.got], [[], ['hello'], []]);
  [a, b, c].forEach((w) => w.close()); await wait();
  assert.equal(s.rooms.size, 0);
});
test('a flood is cut off', async () => {
  const a = await join_('FLOOD2'), b = await join_('FLOOD2');
  for (let i = 0; i < 500; i++) a.send(String(i));
  await wait(150);
  assert.ok(b.got.length <= 80, String(b.got.length));
  a.close(); b.close();
});
test('bad room names are refused', async () => { await assert.rejects(join_('no')); await assert.rejects(join_('../../etc')); });
test('serves files, and nothing outside the app folder', async () => {
  assert.equal(await (await fetch(`http://${base}/`)).text(), '<h1>hi</h1>');
  assert.equal((await fetch(`http://${base}/..%2f..%2fetc%2fpasswd`)).status, 404);
  assert.equal((await fetch(`http://${base}/nope`)).status, 404);
});
