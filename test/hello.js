// A player without a game client: logs in to a local server, makes a hero, whispers to the given bots and waits until one answers.
// Usage: node --openssl-legacy-provider test/hello.js <bot name> ...
const net = require('net'), crypto = require('crypto');
const LOGIN = 'hello' + Date.now().toString(36).slice(-6);
const LINE = 'привет, как кач?';

const d = (...v) => { const b = Buffer.alloc(v.length * 4); v.forEach((x, i) => b.writeInt32LE(x | 0, i * 4)); return b; };
const s = (t) => Buffer.from(t + '\0', 'utf16le');
const op = (id, ...parts) => Buffer.concat([Buffer.from([id]), ...parts]);
const readS = (b, o) => { let e = o; while (b.readUInt16LE(e)) e += 2; return [b.toString('utf16le', o, e), e + 2]; };
const sleep = (ms) => new Promise((ok) => setTimeout(ok, ms));

// Lineage 2 reads the words of a Blowfish block from the other end.
const blowfish = (key) => {
  const run = (make) => (b) => { const c = make('bf-ecb', key, null).setAutoPadding(false); return Buffer.concat([c.update(Buffer.from(b).swap32()), c.final()]).swap32(); };
  return { encrypt: run(crypto.createCipheriv), decrypt: run(crypto.createDecipheriv) };
};

class Conn {
  constructor(port) {
    this.queue = []; this.waiters = []; this.buf = Buffer.alloc(0); this.open = (b) => b; this.seal = (b) => b;
    this.sock = net.connect(port, '127.0.0.1');
    this.sock.on('data', (c) => {
      this.buf = Buffer.concat([this.buf, c]);
      while (this.buf.length >= 2 && this.buf.length >= this.buf.readUInt16LE(0)) {
        const n = this.buf.readUInt16LE(0), p = this.open(Buffer.from(this.buf.subarray(2, n)));
        this.buf = this.buf.subarray(n);
        const w = this.waiters.findIndex((x) => x.ids.includes(p[0]));
        if (w >= 0) this.waiters.splice(w, 1)[0].ok(p); else if (this.onPacket) this.onPacket(p); else this.queue.push(p);
      }
    });
    this.sock.on('error', (e) => { throw e; });
  }
  send(b) { b = this.seal(b); const h = Buffer.alloc(2); h.writeUInt16LE(b.length + 2); this.sock.write(Buffer.concat([h, b])); }
  wait(what, ...ids) {
    const i = this.queue.findIndex((p) => ids.includes(p[0]));
    if (i >= 0) return Promise.resolve(this.queue.splice(i, 1)[0]);
    return new Promise((ok, no) => { this.waiters.push({ ids, ok }); setTimeout(() => no(new Error('no answer: ' + what)), 20000).unref(); });
  }
}

async function login() {
  const c = new Conn(2106); let cipher;
  c.open = (raw) => {
    if (cipher) return cipher.decrypt(raw);
    const b = blowfish(Buffer.from('6b60cb5b82ce90b1cc2b6c556c6c6c6c', 'hex')).decrypt(raw);
    let key = b.readInt32LE(b.length - 8);
    for (let i = b.length - 12; i >= 4; i -= 4) { const v = b.readInt32LE(i) ^ key; b.writeInt32LE(v, i); key = (key - v) | 0; }
    cipher = blowfish(b.subarray(153, 169));
    return b;
  };
  const init = await c.wait('login greeting', 0x00), m = Buffer.from(init.subarray(9, 137));
  for (let i = 0; i < 0x40; i++) m[0x40 + i] ^= m[i];
  for (let i = 0; i < 4; i++) m[0x0d + i] ^= m[0x34 + i];
  for (let i = 0; i < 0x40; i++) m[i] ^= m[0x40 + i];
  for (let i = 0; i < 4; i++) [m[i], m[0x4d + i]] = [m[0x4d + i], m[i]];
  c.seal = (b) => {
    b = Buffer.concat([b, Buffer.alloc(((8 - (b.length % 8)) % 8) + 8)]);
    let x = 0; for (let i = 0; i < b.length - 4; i += 4) x ^= b.readInt32LE(i);
    b.writeInt32LE(x, b.length - 4);
    return cipher.encrypt(b);
  };
  c.send(op(0x07, d(init.readInt32LE(1), 0, 0, 0, 0)));
  await c.wait('GameGuard reply', 0x0b);
  const block = Buffer.alloc(128); block.write(LOGIN, 0x5e, 14, 'ascii'); block.write(LOGIN, 0x6c, 16, 'ascii');
  const key = crypto.createPublicKey({ key: { kty: 'RSA', n: m.toString('base64url'), e: 'AQAB' }, format: 'jwk' });
  c.send(op(0x00, crypto.publicEncrypt({ key, padding: crypto.constants.RSA_NO_PADDING }, block)));
  const auth = await c.wait('login', 0x03), lk = [auth.readInt32LE(1), auth.readInt32LE(5)];
  c.send(op(0x05, d(...lk, 0)));
  const list = await c.wait('server list', 0x04);
  c.send(op(0x02, d(...lk), Buffer.from([list[3]])));
  const play = await c.wait('permission to play', 0x07);
  c.sock.destroy();
  return { lk, pk: [play.readInt32LE(1), play.readInt32LE(5)], port: list.readInt32LE(8) };
}

(async () => {
  const { lk, pk, port } = await login(), g = new Conn(port);
  g.send(op(0x00, d(746)));
  const seed = await g.wait('protocol answer', 0x00);
  if (seed.readInt32LE(10)) {
    const make = () => Buffer.concat([seed.subarray(2, 10), Buffer.from('c8279301a16c3197', 'hex')]), [inK, outK] = [make(), make()];
    const step = (k, n) => k.writeInt32LE((k.readInt32LE(8) + n) | 0, 8);
    g.open = (b) => { let last = 0; for (let i = 0; i < b.length; i++) { const e = b[i]; b[i] = e ^ inK[i & 15] ^ last; last = e; } step(inK, b.length); return b; };
    g.seal = (b) => { b = Buffer.from(b); let last = 0; for (let i = 0; i < b.length; i++) last = b[i] = b[i] ^ outK[i & 15] ^ last; step(outK, b.length); return b; };
  }
  g.send(op(0x08, s(LOGIN), d(pk[1], pk[0], ...lk)));
  await g.wait('hero list', 0x13);
  g.send(op(0x0b, s('H' + LOGIN.slice(-8)), d(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)));
  await g.wait('hero creation', 0x19); await g.wait('hero list', 0x13);
  g.send(op(0x0d, d(0), Buffer.alloc(2), d(0, 0, 0)));
  await g.wait('hero selection', 0x15);

  const asked = new Set();
  g.onPacket = (p) => {
    if (p[0] !== 0x4a || p.readInt32LE(5) !== 2) return;
    const [name, e] = readS(p, 9), text = readS(p, e)[0];
    if (!asked.has(name)) return;
    console.log(`${name}: ${text}`);
    process.exit(0);
  };
  g.queue.splice(0).forEach(g.onPacket);
  g.send(op(0x03, Buffer.alloc(104)));
  await sleep(5000);
  for (const bot of process.argv.slice(2)) {
    asked.add(bot); console.log(`me -> ${bot}: ${LINE}`);
    g.send(op(0x38, s(LINE), d(2), s(bot)));
    await sleep(20000);
  }
  throw new Error('nobody answered');
})().catch((e) => { console.error(e.message); process.exit(1); });
