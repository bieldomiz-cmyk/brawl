'use strict';
const O = {
  battleUpdate: 0xc21a5c, ownChar: 0xc239b0, ownTeam: 0xc23608,
  getX: 0xb5e44c, getY: 0xb5e454,
  projCtor: 0xb6f19c, projSpeed: 0xafb0f0, projRadius: 0xafb170,
  mgr: 0x28, arr: 0x0, cnt: 0xc, stride: 0x8,
  team: 0x40, dead: 0xd0, angle: 0x1d4, projTeam: 0x40, vtableProj: 0x12080a0,
};
const TUNE = { minSpeed: 280, ttiMax: 0.45, perpMax: 320, out: '/data/local/tmp/state' };

const mod = Process.findModuleByName('libg.so');
if (!mod) console.log('[!] libg.so ausente');
else {
  const base = mod.base, f = r => base.add(r);
  const broken = [];
  for (const [k, r] of Object.entries(O)) {
    try { if (!f(r).readU8()) broken.push(k); } catch (e) { broken.push(k); }
  }
  if (broken.length) console.log('[!] offsets inválidos: ' + broken.join(', '));
  else console.log('[+] tabla validada');

  const fx = new NativeFunction(f(O.getX), 'float', ['pointer']);
  const fy = new NativeFunction(f(O.getY), 'float', ['pointer']);
  const ownChar = new NativeFunction(f(O.ownChar), 'pointer', ['pointer']);
  const ownTeam = new NativeFunction(f(O.ownTeam), 'int', ['pointer']);
  const pSpeed = new NativeFunction(f(O.projSpeed), 'float', ['pointer']);
  const pRad = new NativeFunction(f(O.projRadius), 'float', ['pointer']);

  const shots = new Map();
  try {
    Interceptor.attach(f(O.projCtor), {
      onEnter(a) { try { shots.set(a[0].toString(), { p: a[0], d: a[1], t: Date.now() }); } catch (e) {} },
    });
  } catch (e) { console.log('[!] ctor no engancha'); }

  let battle = null;
  try { Interceptor.attach(f(O.battleUpdate), { onEnter(a) { battle = a[0]; } }); }
  catch (e) { console.log('[!] update no engancha, buscando...'); }

  function findBattle() {
    let budget = 48 * 1024 * 1024;
    for (const r of Process.enumerateRanges('rw-')) {
      if (r.size < 0x2000 || budget <= 0) continue;
      budget -= r.size;
      for (let off = 0; off < r.size - 0x40; off += 8) {
        try {
          const p = r.base.add(off);
          const q = p.add(O.mgr).readPointer();
          if (q.isNull()) continue;
          const cnt = q.add(O.cnt).readU32();
          if (cnt < 4 || cnt > 1200) continue;
          const arr = q.add(O.arr).readPointer();
          if (arr.isNull()) continue;
          let ok = 0;
          for (let i = 0; i < Math.min(cnt, 8); i++) {
            const o = arr.add(i * O.stride).readPointer();
            if (o.isNull()) break;
            if (o.add(O.team).readU8() <= 2) ok++;
          }
          if (ok >= Math.min(cnt, 8) * 0.75) { console.log('[+] batalla encontrada'); return p; }
        } catch (e) {}
      }
    }
    return null;
  }

  setInterval(() => {
    if (!battle) { battle = findBattle(); return; }
    try { tick(); } catch (e) {}
  }, 16);

  function tick() {
    const me = ownChar(battle);
    if (me.isNull()) return;
    const my = ownTeam(battle), mx = fx(me), mY = fy(me), now = Date.now();

    let best = 1e9, ux = 0, uy = 0, sa = 0, sb = 0, n = 0;
    for (const [k, s] of shots) {
      if (now - s.t > 4000) { shots.delete(k); continue; }
      if (s.p.add(O.projTeam).readU32() === my) continue;
      const dx = mx - fx(s.p), dy = mY - fy(s.p), d = Math.hypot(dx, dy);
      if (d < 30) continue;
      const sp = pSpeed(s.d) || 1, rad = pRad(s.d) || 0;
      const a = (s.p.add(O.angle).readU32() % 360) * Math.PI / 180;
      const vx = Math.cos(a) * sp, vy = Math.sin(a) * sp;
      if ((vx * dx + vy * dy) / (sp * d) < 0.7) continue;
      if (Math.abs(vx * dy - vy * dx) / sp > TUNE.perpMax + rad) continue;
      const tti = d / sp;
      if (tti > TUNE.ttiMax) continue;
      sa += dx; sb += dy; n++;
      if (tti < best) { best = tti; ux = vx / sp; uy = vy / sp; }
    }
    let sx = 0, sy = 0;
    if (n) {
      let nx = -uy, ny = ux;
      if (nx * sa + ny * sb > 0) { nx = -nx; ny = -ny; }
      sx = nx; sy = ny;
    }

    let near = 1e9;
    const mgr = battle.add(O.mgr).readPointer();
    if (!mgr.isNull()) {
      const cnt = mgr.add(O.cnt).readU32(), arr = mgr.add(O.arr).readPointer();
      if (cnt < 1200 && !arr.isNull())
        for (let i = 0; i < cnt; i++) {
          const o = arr.add(i * O.stride).readPointer();
          if (o.isNull() || o.add(O.team).readU32() === my) continue;
          if (o.add(O.dead).readU32()) continue;
          const dd = Math.hypot(mx - fx(o), mY - fy(o));
          if (dd < near) near = dd;
        }
    }

    const file = new File(TUNE.out, 'a');
    file.write(sx.toFixed(3) + ' ' + sy.toFixed(3) + ' ' + Math.round(near) + '\n');
    file.flush(); file.close();
  }
}
