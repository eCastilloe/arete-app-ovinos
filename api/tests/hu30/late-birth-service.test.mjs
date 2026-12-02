import test from 'node:test';
import assert from 'node:assert/strict';
import { createLateBirthService } from '../../app/static/panel/hu30/late-birth-service.mjs';

const RANCH = '11111111-1111-4111-8111-111111111111';
const BIRTH = '22222222-2222-4222-8222-222222222222';
const PHOTO = '33333333-3333-4333-8333-333333333333';
const CORRECTION = '44444444-4444-4444-8444-444444444444';
const CREATE_PATH = `/ranchos/${RANCH}/altas-extemporaneas`;
const CONFIRM_PATH = `/fotos/${PHOTO}/confirmar`;
const signature = { foto_id: PHOTO, metodo: 'PUT', url_subida: 'https://storage.example.test/signed', encabezados: { 'content-type': 'image/jpeg' } };
const created = () => ({ id: BIRTH, correccion_id: CORRECTION, correccion_origen_id: CORRECTION,
  alta_extemporanea: true, estado: 'registrado', fotos: [{ id: PHOTO, estado_subida: 'pendiente' }] });
function draft() {
  return { id: BIRTH, ranchId: RANCH, motherId: RANCH, birthDate: '2026-10-01', reason: 'Reportado fuera de plazo',
    lambs: [{ key: 'one', sex: 'H', alive: true, weight: '3.5' }],
    photo: { metadata: { id: PHOTO, sha256: 'a'.repeat(64), mime: 'image/jpeg', tamano_bytes: 12 }, file: { name: 'evidencia.jpg' } } };
}
function harness({ handleRequest, handleUpload } = {}) {
  const calls = [];
  const uploads = [];
  const service = createLateBirthService({
    request: async (method, path, body) => {
      calls.push({ method, path, body });
      if (handleRequest) {
        const custom = await handleRequest(method, path, body);
        if (custom !== undefined) return custom;
      }
      if (path === CREATE_PATH) return created();
      if (path === '/fotos/firma') return signature;
      if (path === CONFIRM_PATH) return { foto_id: PHOTO, estado_subida: 'subida' };
      assert.fail(`Ruta inesperada: ${path}`);
    },
    upload: async (signed, file) => {
      uploads.push({ signed, file });
      if (handleUpload) await handleUpload(signed, file);
    },
  });
  return { service, calls, uploads };
}

test('crea el alta y después firma, sube y confirma evidencia de la corrección', async () => {
  const h = harness();
  const value = draft();
  const result = await h.service.save(value);
  assert.deepEqual(h.calls.map(call => [call.method, call.path]), [
    ['POST', CREATE_PATH], ['POST', '/fotos/firma'], ['POST', CONFIRM_PATH],
  ]);
  assert.deepEqual(h.calls[1].body, { foto_id: PHOTO, entidad: 'correccion', entidad_id: CORRECTION,
    sha256: 'a'.repeat(64), mime: 'image/jpeg', tamano_bytes: 12 });
  assert.equal(h.uploads[0].file, value.photo.file);
  assert.equal(h.uploads[0].signed, signature);
  assert.equal(result.birth.id, BIRTH);
  assert.equal(result.birth.alta_extemporanea, true);
  assert.equal(result.birth.fotos[0].estado_subida, 'subida');
  assert.equal(result.evidencePending, false);
  assert.equal(result.error, undefined);
});

test('doble clic y reintento simultáneo comparten operación; una alta completada no se vuelve a enviar', async () => {
  let release;
  const gate = new Promise(resolve => { release = resolve; });
  const h = harness({ handleRequest: async (method, path) => { if (path === CREATE_PATH) await gate; } });
  const first = h.service.save(draft());
  const second = h.service.save(draft());
  const retry = h.service.retryPhoto();
  assert.equal(first, second);
  assert.equal(first, retry);
  release();
  const result = await first;
  assert.equal(await h.service.save(draft()), result);
  assert.equal(await h.service.retryPhoto(), result);
  assert.equal(h.calls.filter(call => call.path === CREATE_PATH).length, 1);
  assert.equal(h.uploads.length, 1);
});

test('fallo de subida conserva el parto y reintenta solo la foto original, aunque cambie el formulario', async () => {
  let fail = true;
  const h = harness({ handleUpload: async () => { if (fail) throw new Error('sin conexión'); } });
  const value = draft();
  const originalFile = value.photo.file;
  const pending = await h.service.save(value);
  assert.equal(pending.birth.id, BIRTH);
  assert.equal(pending.evidencePending, true);
  assert.equal(pending.error.stage, 'photo');
  value.photo = { metadata: { id: 'otra foto', sha256: 'b'.repeat(64) }, file: { name: 'otra.jpg' } };
  value.ranchId = 'otro rancho';
  assert.equal(await h.service.save(value), pending);
  fail = false;
  const result = await h.service.retryPhoto();
  assert.equal(result.evidencePending, false);
  assert.equal(result.error, undefined);
  assert.equal(h.calls.filter(call => call.path === CREATE_PATH).length, 1);
  assert.equal(h.calls.filter(call => call.path === '/fotos/firma').length, 2);
  assert.ok(h.uploads.every(item => item.file === originalFile));
  assert.equal(h.calls.filter(call => call.path === '/fotos/firma')[1].body.sha256, 'a'.repeat(64));
});

for (const codigo of ['FOTO_YA_RECIBIDA', 'FOTO_YA_SUBIDA']) {
  test(`${codigo}: confirma de forma idempotente sin volver a subir bytes`, async () => {
    const h = harness({ handleRequest: async (method, path) => {
      if (path === '/fotos/firma') throw { status: 409, body: { codigo } };
    } });
    const result = await h.service.save(draft());
    assert.equal(result.evidencePending, false);
    assert.equal(h.uploads.length, 0);
    assert.equal(h.calls.at(-1).path, CONFIRM_PATH);
  });
}

test('si se pierde la respuesta de confirmar, el reintento recupera la misma evidencia sin nueva alta', async () => {
  let confirms = 0;
  let signatures = 0;
  const h = harness({ handleRequest: async (method, path) => {
    if (path === '/fotos/firma' && ++signatures > 1) throw { status: 409, body: { codigo: 'FOTO_YA_SUBIDA' } };
    if (path === CONFIRM_PATH && ++confirms === 1) throw new Error('respuesta perdida');
  } });
  assert.equal((await h.service.save(draft())).evidencePending, true);
  assert.equal((await h.service.retryPhoto()).evidencePending, false);
  assert.equal(h.uploads.length, 1);
  assert.equal(h.calls.filter(call => call.path === CREATE_PATH).length, 1);
});

test('rechazo del alta conserva el error y no solicita firma; una corrección del formulario permite reintentar', async () => {
  let reject = true;
  const h = harness({ handleRequest: async (method, path) => {
    if (path === CREATE_PATH && reject) throw { status: 409, body: { codigo: 'MES_EN_CURSO' } };
  } });
  await assert.rejects(h.service.save(draft()), error => {
    assert.equal(error.status, 409);
    assert.equal(error.body.codigo, 'MES_EN_CURSO');
    assert.equal(error.stage, 'create');
    assert.match(error.message, /mes en curso/);
    return true;
  });
  assert.equal(h.calls.length, 1);
  assert.equal(h.uploads.length, 0);
  reject = false;
  assert.equal((await h.service.save(draft())).birth.id, BIRTH);
});

for (const [status, body, message] of [
  [401, {}, /sesión venció/],
  [409, { codigo: 'DUPLICADO' }, /registro ya existe/],
  [422, { detail: [{ type: 'missing', loc: ['body', 'madre_id'] }] }, /madre/],
  [0, {}, /conexión/],
]) {
  test(`create ${status || 'timeout'} rechaza y nunca marca alta ni evidencia guardadas`, async () => {
    const h = harness({ handleRequest: async (method, path) => {
      if (path === CREATE_PATH) throw status ? { status, body } : new Error('timeout');
    } });
    const value = draft();
    await assert.rejects(h.service.save(value), error => {
      assert.equal(error.status, status);
      assert.equal(error.stage, 'create');
      assert.match(error.message, message);
      return true;
    });
    assert.equal(h.calls.length, 1);
    assert.equal(h.uploads.length, 0);
    assert.equal((await h.service.retryPhoto()).birth, null);
    assert.equal(h.calls.length, 1);
    assert.equal(value.id, BIRTH);
  });
}

test('firma rechazada o confirmación sin subida no se presentan como evidencia completa', async () => {
  for (const failure of ['signature', 'confirmation']) {
    const h = harness({ handleRequest: async (method, path) => {
      if (failure === 'signature' && path === '/fotos/firma') throw { status: 409, body: { codigo: 'FOTO_NO_COINCIDE' } };
      if (failure === 'confirmation' && path === CONFIRM_PATH) return { estado_subida: 'pendiente' };
    } });
    const result = await h.service.save(draft());
    assert.equal(result.birth.id, BIRTH);
    assert.equal(result.evidencePending, true);
    assert.equal(result.error.stage, 'photo');
  }
});

test('reintentar evidencia sin un alta guardada no realiza peticiones', async () => {
  const h = harness();
  const result = await h.service.retryPhoto();
  assert.equal(result.birth, null);
  assert.match(result.error.message, /Primero guarda/);
  assert.equal(h.calls.length, 0);
});
