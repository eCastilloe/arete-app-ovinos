import test from 'node:test';
import assert from 'node:assert/strict';
import { createCorrectionTransport } from '../../app/static/panel/hu30/correction-transport.mjs';

const ranchId = '11111111-1111-4111-8111-111111111111';
const birthId = '22222222-2222-4222-8222-222222222222';
const correctionId = '33333333-3333-4333-8333-333333333333';
const photoId = '44444444-4444-4444-8444-444444444444';
const creation = { id: correctionId, parto_id: birthId, rancho_id: ranchId, tipo: 'correccion_datos' };

test('fixed routes keep auth in HttpOnly cookies and recheck active ranch on state reads', async () => {
  const calls = [];
  const transport = createCorrectionTransport({ ranchId, birthId, csrf: 'csrf-prueba',
    fetcher: async (...args) => { calls.push(args); return Response.json(creation); } });
  await transport.request('POST', `/partos/${birthId}/correcciones`, {});
  await transport.request('GET', `/correcciones/${correctionId}`);
  await transport.request('POST', '/fotos/firma', { entidad_id: correctionId, foto_id: photoId });
  await transport.request('POST', `/fotos/${photoId}/confirmar`);
  await transport.request('POST', `/correcciones/${correctionId}/aplicar`, {});
  assert.deepEqual(calls.map(call => call[0]), [`/panel/correcciones/partos/${birthId}`,
    `/panel/correcciones/${correctionId}`, `/panel/correcciones/${correctionId}/firma`,
    `/panel/correcciones/${correctionId}/fotos/${photoId}/confirmar`, `/panel/correcciones/${correctionId}/aplicar`]);
  for (const [, options] of calls) {
    assert.equal(options.headers['X-Rancho-Id'], ranchId);
    assert.equal(options.headers['X-CSRF-Token'], 'csrf-prueba');
    assert.equal(options.headers.Authorization, undefined);
    assert.equal(options.credentials, 'same-origin');
    assert.equal(options.redirect, 'error');
    assert.equal(options.cache, 'no-store');
  }
  assert.equal(calls[1][1].body, undefined);
});

test('cannot proxy arbitrary requests, wrong birth, or correction before create', async () => {
  const transport = createCorrectionTransport({ ranchId, birthId,
    fetcher: async () => { throw new Error('Must not fetch'); } });
  for (const [method, path] of [['GET', '/auth/yo'], ['POST', `/partos/${ranchId}/correcciones`],
    ['POST', `/correcciones/${correctionId}/aplicar`], ['GET', `/correcciones/${correctionId}`]]) {
    await assert.rejects(transport.request(method, path), error => error.status === 422);
  }
});

test('rejects creation identity mismatch before establishing a correction context', async () => {
  const transport = createCorrectionTransport({ ranchId, birthId,
    fetcher: async () => Response.json({ ...creation, parto_id: ranchId }) });
  await assert.rejects(transport.request('POST', `/partos/${birthId}/correcciones`, {}), error => error.status === 502);
  await assert.rejects(transport.request('GET', `/correcciones/${correctionId}`), error => error.status === 422);
});

test('401 always invokes common login even when the response is not JSON', async () => {
  let expired = 0;
  const transport = createCorrectionTransport({ ranchId, birthId, onSessionExpired: () => { expired++; },
    fetcher: async () => new Response('expired', { status: 401 }) });
  await assert.rejects(transport.request('POST', `/partos/${birthId}/correcciones`, {}), error => error.status === 401);
  assert.equal(expired, 1);
});
