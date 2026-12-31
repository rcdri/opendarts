/** A very small neural network runtime: loads .odn files and runs them with the WebAssembly kernels in wasm/nn.c. */
import { fma, scalar, simd } from './nn.wasm';

interface Kernels {
  memory: WebAssembly.Memory;
  alloc(n: number): number;
  mark(): number;
  release(p: number): void;
  conv1(i: number, o: number, ci: number, co: number, n: number, w: number, b: number, relu: number): void;
  conv3s2(i: number, o: number, ci: number, co: number, h: number, w: number, wt: number, b: number, relu: number): void;
  convdw(i: number, o: number, c: number, h: number, w: number, k: number, s: number, p: number, wt: number, b: number, relu: number, tmp: number): void;
  add(a: number, b: number, n: number): void;
  upadd(a: number, b: number, c: number, h: number, w: number): void;
  warp(src: number, sw: number, sh: number, m: number, out: number, dw: number, dh: number, ss: number): void;
  thumb(src: number, sw: number, sh: number, out: number, tw: number, th: number): void;
}

const bytes = (b64: string) => {
  const s = atob(b64);
  const a = new Uint8Array(s.length);
  for (let i = 0; i < s.length; i++) a[i] = s.charCodeAt(i);
  return a;
};

export type Flavour = 'fma' | 'simd' | 'scalar';

/** Picks the fastest build this browser can run. */
export async function loadKernels(only?: Flavour): Promise<{ k: Kernels; flavour: Flavour }> {
  let last: unknown;
  for (const [flavour, b] of [['fma', fma], ['simd', simd], ['scalar', scalar]] as const) {
    if (only && only !== flavour) continue;
    try {
      const { instance } = await WebAssembly.instantiate(bytes(b), {});
      return { k: instance.exports as unknown as Kernels, flavour };
    } catch (e) {
      last = e;
    }
  }
  throw last;
}

type Op =
  | { op: 'conv'; a: number; o: number; ci: number; co: number; k: number; s: number; p: number; g: number; relu: number; w: number; sc: number; b: number }
  | { op: 'copy' | 'add' | 'upadd'; a: number; b?: number; o: number };

interface Head { ops: Op[]; outs: number[]; input: number[] }
interface Shape { c: number; h: number; w: number; p: number }
interface Plan { shapes: Shape[]; steps: (() => void)[]; input: number }

export interface Tensor { c: number; h: number; w: number; data: Float32Array }

export class Net {
  private head: Head;
  private wptr: { w: number; b: number }[] = [];
  private plan: { key: string; mark: number; p: Plan } | null = null;

  constructor(private k: Kernels, file: ArrayBuffer) {
    const v = new DataView(file);
    if (v.getUint32(0, false) !== 0x4f444e31) throw new Error('Not an .odn model');
    const n = v.getUint32(4, true);
    this.head = JSON.parse(new TextDecoder().decode(new Uint8Array(file, 8, n)).trim());
    const base = 8 + n;
    for (const o of this.head.ops) {
      if (o.op !== 'conv') { this.wptr.push({ w: 0, b: 0 }); continue; }
      const per = (o.ci / o.g) * o.k * o.k;
      const w = k.alloc(per * o.co * 4), b = k.alloc(o.co * 4);
      const q = new Int8Array(file, base + o.w, per * o.co), sc = new Float32Array(file.slice(base + o.sc, base + o.sc + 4 * o.co)), bi = new Float32Array(file.slice(base + o.b, base + o.b + 4 * o.co));
      const W = new Float32Array(k.memory.buffer, w, per * o.co);
      for (let c = 0; c < o.co; c++) for (let i = 0; i < per; i++) W[c * per + i] = q[c * per + i] * sc[c];
      new Float32Array(k.memory.buffer, b, o.co).set(bi);
      this.wptr.push({ w, b });
    }
  }

  /** Lay out memory for one input size, reusing buffers as soon as nobody needs them. */
  private build(h: number, w: number): Plan {
    const { k, head } = this;
    const S: Shape[] = [{ c: head.input[0], h, w, p: 0 }];
    let tmp = 0;
    for (const o of head.ops) {
      const a = S[o.a];
      if (o.op === 'conv') {
        const f = (x: number) => Math.floor((x + 2 * o.p - o.k) / o.s) + 1;
        S[o.o] = { c: o.co, h: f(a.h), w: f(a.w), p: 0 };
        if (o.g > 1) tmp = Math.max(tmp, (a.w + 2 * o.p + 8) * (a.h + 2 * o.p));
      } else if (o.op === 'copy') S[o.o] = { ...a, p: 0 };
    }
    const lastUse = S.map(() => -1);
    head.ops.forEach((o, i) => { lastUse[o.a] = i; if (o.op !== 'conv' && o.b !== undefined) lastUse[o.b] = i; lastUse[o.o] = Math.max(lastUse[o.o], i); });
    head.outs.forEach((t) => (lastUse[t] = 1e9));
    const free: { p: number; n: number }[] = [], size = (s: Shape) => s.c * s.h * s.w * 4 + 64;
    const get = (n: number) => {
      free.sort((x, y) => x.n - y.n);
      const i = free.findIndex((f) => f.n >= n && f.n < n * 2.5);
      if (i >= 0) return free.splice(i, 1)[0];
      return { p: k.alloc(n), n };
    };
    const own = new Map<number, { p: number; n: number }>();
    const take = (t: number) => { const m = get(size(S[t])); own.set(t, m); S[t].p = m.p; };
    take(0);
    const T = k.alloc(tmp * 4 + 64), steps: (() => void)[] = [];
    head.ops.forEach((o, i) => {
      if (o.op === 'conv' || o.op === 'copy') take(o.o);
      const a = S[o.a], d = S[o.o], q = this.wptr[i], ap = a.p, dp = d.p;
      if (o.op === 'conv') {
        if (o.g > 1) steps.push(() => k.convdw(ap, dp, a.c, a.h, a.w, o.k, o.s, o.p, q.w, q.b, o.relu, T));
        else if (o.k === 1) steps.push(() => k.conv1(ap, dp, a.c, d.c, a.h * a.w, q.w, q.b, o.relu));
        else steps.push(() => k.conv3s2(ap, dp, a.c, d.c, a.h, a.w, q.w, q.b, o.relu));
      } else if (o.op === 'copy') steps.push(() => { new Uint8Array(k.memory.buffer).copyWithin(dp, ap, ap + a.c * a.h * a.w * 4); });
      else {
        const b = S[o.b!], bp = b.p;
        steps.push(o.op === 'add' ? () => k.add(ap, bp, a.c * a.h * a.w) : () => k.upadd(ap, bp, b.c, b.h, b.w));
      }
      for (const [t, m] of own) if (lastUse[t] <= i) { free.push(m); own.delete(t); }
    });
    return { shapes: S, steps, input: S[0].p };
  }

  /** `fill` writes the input tensor (planar RGB, -1 to 1) at the given address. */
  run(h: number, w: number, fill: (ptr: number) => void): Tensor[] {
    const key = `${h}x${w}`;
    if (this.plan?.key !== key) {
      // Sizes rarely change, so old plans are simply abandoned unless ours was the last allocation.
      const mark = this.k.mark();
      this.plan = { key, mark, p: this.build(h, w) };
    }
    const { p } = this.plan;
    fill(p.input);
    for (const s of p.steps) s();
    return this.head.outs.map((t) => { const s = p.shapes[t]; return { c: s.c, h: s.h, w: s.w, data: new Float32Array(this.k.memory.buffer, s.p, s.c * s.h * s.w) }; });
  }
}

export type { Kernels };
