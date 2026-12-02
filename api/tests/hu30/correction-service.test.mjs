import test from 'node:test';
import assert from 'node:assert/strict';
import { buildCorrectionPayload } from '../../app/static/panel/hu30/domain.mjs';
import { createCorrectionService } from '../../app/static/panel/hu30/correction-service.mjs';

const ids = { ranch: '11111111-1111-4111-8111-111111111111', birth: '22222222-2222-4222-8222-222222222222',
  mother: '33333333-3333-4333-8333-333333333333', correction: '44444444-4444-4444-8444-444444444444',
  photo: '55555555-5555-4555-8555-555555555555', newLamb: '66666666-6666-4666-8666-666666666666' };
function draft() {
  const initial = { id: ids.birth, ranchId: ids.ranch, motherId: ids.mother, birthDate: '2026-11-15',
    lambs: [1, 3].map(order => ({ key: `original-${order}`, order, original: true, originalAlive: true,
      sex: 'H', alive: true, weight: '3.4', folio: `A-${order}`, observations: `Nota ${order}` })) };
  return { ...structuredClone(initial), original: structuredClone(initial), birthDate: '2026-11-16',
    reason: 'Corrección de la fecha registrada.', photo: { file: new Blob(['foto'], { type: 'image/jpeg' }),
      metadata: { id: ids.photo, mime: 'image/jpeg', sha256: 'a'.repeat(64), tamano_bytes: 4 } } };
}
function current(overrides = {}) {
  return { id: ids.correction, parto_id: ids.birth, rancho_id: ids.ranch,
    tipo: 'correccion_datos', estado: 'solicitada', fotos: [{ id: ids.photo, mime: 'image/jpeg', estado_subida: 'pendiente' }], ...overrides };
}
function applied() {
  return { id: ids.birth, rancho_id: ids.ranch, estado: 'corregido', correccion_id: ids.correction,
    fecha_parto: '2026-11-16', aplicada_en: '2026-12-02T15:00:00Z', crias_nacidas: 2 };
}
function snapshot() {
  return current({ estado: 'aplicada', aplicada_en: '2026-12-02T15:00:00Z',
    datos_despues: { parto: applied(), crias: [{ orden: 1 }, { orden: 3 }] } });
}
function setup(handler = () => undefined, uploader = async () => {}) {
  const calls = [];
  let state = current();
  const service = createCorrectionService({
    request: async (method, path, body) => {
      calls.push({ method, path, body });
      const special = await handler(method, path, body, calls);
      if (special !== undefined) return special;
      if (path === `/partos/${ids.birth}/correcciones`) return state;
      if (method === 'GET') return state;
      if (path === '/fotos/firma') return { foto_id: ids.photo };
      if (path.endsWith('/confirmar')) {
        state = current({ fotos: [{ id: ids.photo, mime: 'image/jpeg', estado_subida: 'subida' }] });
        return { foto_id: ids.photo, estado_subida: 'subida' };
      }
      if (path.endsWith('/aplicar')) return applied();
      throw new Error('Unexpected request');
    }, upload: uploader,
  });
  return { service, calls };
}

test('date-only correction omits lambs so their notes and identity are untouched', () => {
  assert.deepEqual(buildCorrectionPayload(draft()), { motivo: 'Corrección de la fecha registrada.',
    fecha_parto: '2026-11-16', fotos: [draft().photo.metadata] });
});

test('removed first lamb keeps original order 3, new lamb has no order and notes survive', () => {
  const value = draft();
  value.lambs[0].removed = true;
  value.lambs[1].sex = 'M';
  value.lambs.push({ key: 'new', id: ids.newLamb, sex: 'H', alive: true, weight: '4', folio: 'N-4' });
  assert.deepEqual(buildCorrectionPayload(value).crias, [
    { orden: 3, sexo: 'M', nacio_vivo: true, peso_nacimiento_kg: 3.4, observaciones: 'Nota 3' },
    { id: ids.newLamb, sexo: 'H', nacio_vivo: true, peso_nacimiento_kg: 4, observaciones: null, folio: 'N-4' },
  ]);
});

test('unchanged correction and broken original identity are rejected without creating anything', () => {
  const value = draft();
  value.birthDate = value.original.birthDate;
  assert.throws(() => buildCorrectionPayload(value), error => error.status === 422);
  value.lambs[0].order = 3;
  assert.throws(() => buildCorrectionPayload(value), error => error.status === 422);
});

test('dead-to-live original creates a new ficha but never sends the parto_cria id', () => {
  const value = draft();
  value.original.lambs[0].alive = false;
  value.original.lambs[0].originalAlive = false;
  Object.assign(value.lambs[0], { originalAlive: false, id: ids.newLamb, folio: 'NACIDA-VIVA' });
  const first = buildCorrectionPayload(value).crias[0];
  assert.equal(first.orden, 1);
  assert.equal(first.folio, 'NACIDA-VIVA');
  assert.equal(first.id, undefined);
});

test('creates, uploads original bytes, confirms photo, and only then applies', async () => {
  const sent = [];
  const { service, calls } = setup(undefined, async (...args) => { sent.push(args); });
  const value = draft();
  const result = await service.save(value);
  assert.equal(result.birth.estado, 'corregido');
  assert.equal(result.pending, false);
  assert.equal(sent[0][1], value.photo.file);
  assert.deepEqual(calls.map(call => call.path), [`/partos/${ids.birth}/correcciones`, '/fotos/firma',
    `/fotos/${ids.photo}/confirmar`, `/correcciones/${ids.correction}/aplicar`]);
  assert.equal(calls[1].body.entidad_id, ids.correction);
});

test('concurrent double click and repeated save produce only one correction', async () => {
  const { service, calls } = setup();
  const first = service.save(draft());
  assert.equal(service.save(draft()), first);
  const [a, b] = await Promise.all([first, service.save(draft())]);
  assert.equal(a, b);
  await service.save(draft());
  assert.equal(calls.filter(call => call.path.endsWith('/correcciones')).length, 1);
});

test('photo failure leaves no corrected birth; explicit retry reads state and never recreates it', async () => {
  let attempts = 0;
  const { service, calls } = setup(undefined, async () => {
    if (++attempts === 1) throw { status: 503, body: {} };
  });
  const pending = await service.save(draft());
  assert.equal(pending.birth, null);
  assert.equal(pending.stage, 'photo');
  assert.equal(pending.retryable, true);
  assert.equal(calls.some(call => call.path.endsWith('/aplicar')), false);
  const done = await service.retry();
  assert.equal(done.birth.estado, 'corregido');
  assert.equal(calls.filter(call => call.path.endsWith('/correcciones')).length, 1);
  assert.equal(calls[2].method, 'GET');
});

test('lost apply response is resolved by reading applied snapshot, not applying twice', async () => {
  const { service, calls } = setup((method, path) => {
    if (path.endsWith('/aplicar')) throw new Error('Response lost');
    if (method === 'GET') return snapshot();
  });
  const done = await service.save(draft());
  assert.equal(done.birth.estado, 'corregido');
  assert.equal(done.birth.crias_nacidas, 2);
  assert.equal(calls.filter(call => call.path.endsWith('/aplicar')).length, 1);
  await service.retry();
  assert.equal(calls.filter(call => call.path.endsWith('/aplicar')).length, 1);
});

test('apply timeout with unknown state waits for explicit retry and reads before applying', async () => {
  let reads = 0;
  let applies = 0;
  const { service, calls } = setup((method, path) => {
    if (path.endsWith('/aplicar') && ++applies === 1) throw new Error('Lost response');
    if (method === 'GET' && ++reads === 1) throw new Error('Offline');
  });
  const pending = await service.save(draft());
  assert.equal(pending.stage, 'state');
  assert.equal(pending.birth, null);
  assert.equal(applies, 1);
  assert.equal((await service.retry()).birth.estado, 'corregido');
  assert.equal(reads, 2);
  assert.equal(applies, 2);
  assert.equal(calls.filter(call => call.path === '/fotos/firma').length, 1);
});

test('unknown create outcome locks the form and never resubmits automatically or on retry', async () => {
  const { service, calls } = setup(() => { throw new Error('Connection lost'); });
  const pending = await service.save(draft());
  assert.equal(pending.stage, 'create');
  assert.equal(pending.retryable, false);
  await service.save(draft());
  await service.retry();
  assert.equal(calls.length, 1);
});

test('foreign correction response is never used for photo upload or apply', async () => {
  const { service, calls } = setup(() => current({ rancho_id: ids.mother }));
  const result = await service.save(draft());
  assert.equal(result.birth, null);
  assert.equal(result.retryable, false);
  assert.equal(calls.length, 1);
});

test('wrong photo id and incomplete confirmation never reach apply', async () => {
  for (const response of [{ foto_id: ids.mother, estado_subida: 'subida' },
    { foto_id: ids.photo, estado_subida: 'pendiente' }]) {
    const { service, calls } = setup((method, path) => path.endsWith('/confirmar') ? response : undefined);
    const pending = await service.save(draft());
    assert.equal(pending.birth, null);
    assert.equal(calls.some(call => call.path.endsWith('/aplicar')), false);
  }
});

test('rejected correction after photo interruption is not applied or retried', async () => {
  const { service, calls } = setup((method) => method === 'GET' ? current({ estado: 'rechazada' }) : undefined,
    async () => { throw new Error('Offline'); });
  await service.save(draft());
  const result = await service.retry();
  assert.equal(result.stage, 'closed');
  assert.equal(result.retryable, false);
  assert.equal(calls.some(call => call.path.endsWith('/aplicar')), false);
});

test('permission revocation during the operation stops retries', async () => {
  const { service, calls } = setup((method, path) => {
    if (path === '/fotos/firma') throw { status: 403, body: {} };
  });
  assert.equal((await service.save(draft())).retryable, false);
  await service.retry();
  assert.equal(calls.length, 2);
});

test('stale birth conflict remains pending with an explanation, never automatic success', async () => {
  const { service } = setup((method, path) => {
    if (path.endsWith('/aplicar')) throw { status: 409, body: { codigo: 'PARTO_CAMBIO' } };
  });
  const result = await service.save(draft());
  assert.equal(result.birth, null);
  assert.equal(result.retryable, false);
  assert.match(result.error.message, /cambió/);
});

test('422 allows editing the proposal; no photo or application request occurs for invalid data', async () => {
  let attempts = 0;
  const { service, calls } = setup((method, path) => {
    if (path.endsWith('/correcciones') && ++attempts === 1) throw { status: 422, body: { detail: 'Fecha inválida' } };
  });
  await assert.rejects(service.save(draft()), error => error.status === 422);
  assert.equal(calls.length, 1);
  assert.equal((await service.save(draft())).birth.estado, 'corregido');
});

test('a conflict with another pending correction is never adopted and applied silently', async () => {
  const { service, calls } = setup(() => {
    throw { status: 409, body: { codigo: 'CORRECCION_EN_CURSO', correccion_id: ids.mother } };
  });
  const result = await service.save(draft());
  assert.equal(result.correction, null);
  assert.equal(result.retryable, false);
  await service.retry();
  assert.equal(calls.length, 1);
});

test('foreign ranch in applied snapshot never becomes a successful result', async () => {
  const { service } = setup((method, path) => {
    if (path.endsWith('/aplicar')) throw new Error('Lost response');
    if (method === 'GET') {
      const other = snapshot();
      other.datos_despues.parto.rancho_id = ids.mother;
      return other;
    }
  });
  const result = await service.save(draft());
  assert.equal(result.birth, null);
  assert.equal(result.stage, 'state');
});

test('existing notes are sent byte-for-byte in the complete lamb proposal', () => {
  const value = draft();
  value.lambs[0].observations = value.original.lambs[0].observations = '  Nota original\n';
  value.lambs[1].sex = 'M';
  assert.equal(buildCorrectionPayload(value).crias[0].observaciones, '  Nota original\n');
});
