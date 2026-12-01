import test from 'node:test';
import assert from 'node:assert/strict';
import { createPanelTransport } from '../../app/static/panel/hu30/panel-transport.mjs';

const ranchId = '00000000-0000-4000-8000-000000000030';
const birthId = '00000000-0000-4000-8000-000000000031';
const photoId = '00000000-0000-4000-8000-000000000033';
const storageOrigin = 'https://prueba.supabase.co';
const file = new Blob(['foto'], { type: 'image/jpeg' });
const signature = () => ({ url_subida: storageOrigin + '/storage/v1/object/upload/sign/photo?token=prueba',
  metodo: 'PUT', encabezados: { 'content-type': file.type }, vence_en: new Date(Date.now() + 60000).toISOString() });

test('JSON uses only panel routes, CSRF and active ranch; no Bearer', async () => {
  const calls = [];
  const transport = createPanelTransport({ ranchId, csrf: 'prueba', storageOrigin,
    fetcher: async (...args) => { calls.push(args); return Response.json({ id: birthId, rancho_id: ranchId, alta_extemporanea: true }); } });
  await transport.request('POST', `/ranchos/${ranchId}/altas-extemporaneas`, {});
  await transport.request('POST', '/fotos/firma', {});
  await transport.request('POST', `/fotos/${photoId}/confirmar`);
  assert.deepEqual(calls.map(x => x[0]), ['/panel/altas-extemporaneas/guardar',
    `/panel/altas-extemporaneas/${birthId}/firma`, `/panel/altas-extemporaneas/${birthId}/fotos/${photoId}/confirmar`]);
  for (const [, options] of calls) {
    assert.equal(options.credentials, 'same-origin');
    assert.equal(options.headers['X-CSRF-Token'], 'prueba');
    assert.equal(options.headers['X-Rancho-Id'], ranchId);
    assert.equal(options.headers.Authorization, undefined);
  }
});

test('no generic proxy or photos before creation', async () => {
  const transport = createPanelTransport({ ranchId, csrf: 'prueba', storageOrigin,
    fetcher: async () => { throw new Error('must not fetch'); } });
  for (const path of ['/auth/yo', '/fotos/firma', `/ranchos/${birthId}/altas-extemporaneas`]) {
    await assert.rejects(transport.request('POST', path), error => error.status === 422);
  }
});

test('signed upload sends original bytes without cookies or Authorization', async () => {
  let args;
  const transport = createPanelTransport({ ranchId, storageOrigin, fetcher: async (...value) => {
    args = value; return new Response('', { status: 200 });
  } });
  await transport.upload(signature(), file);
  assert.equal(args[1].body, file);
  assert.equal(args[1].credentials, 'omit');
  assert.equal(args[1].redirect, 'error');
  assert.deepEqual(args[1].headers, { 'content-type': 'image/jpeg' });
});

test('upload rejects wrong origin, method, expiry and extra headers before fetch', async () => {
  const transport = createPanelTransport({ ranchId, storageOrigin,
    fetcher: async () => { throw new Error('must not fetch'); } });
  for (const overrides of [{ url_subida: 'https://evil.example/photo' }, { metodo: 'POST' },
    { vence_en: '2020-01-01' }, { encabezados: { 'content-type': file.type, Authorization: 'bad' } }]) {
    await assert.rejects(transport.upload({ ...signature(), ...overrides }, file), error => error.status === 422);
  }
});

test('creation errors retain API status for the form', async () => {
  const transport = createPanelTransport({ ranchId, storageOrigin,
    fetcher: async () => Response.json({ detalle: 'Cambió el rancho' }, { status: 409 }) });
  await assert.rejects(transport.request('POST', `/ranchos/${ranchId}/altas-extemporaneas`, {}),
    error => error.status === 409 && error.body.detalle === 'Cambió el rancho');
});

test('expired session returns to the common login', async () => {
  let expired = false;
  const transport = createPanelTransport({ ranchId, storageOrigin, onSessionExpired: () => { expired = true; },
    fetcher: async () => Response.json({ detail: 'Sesión vencida' }, { status: 401 }) });
  await assert.rejects(transport.request('POST', `/ranchos/${ranchId}/altas-extemporaneas`, {}),
    error => error.status === 401);
  assert.equal(expired, true);
});
