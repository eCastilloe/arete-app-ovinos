import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';

const source = readFileSync(new URL('../../app/static/panel/sabana/form.js', import.meta.url), 'utf8');
const mime = 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet';
const contextKey = 'contexto-rancho-a';
const xlsx = () => new Response(new Blob(['PK-fixture']), {headers: {
  'Content-Type': mime, 'Content-Disposition': "attachment; filename*=UTF-8''Sabana_Rancho_A_2026-12-02.xlsx",
}});

// Ejecuta el script real con DOM mínimo: observa navegación, mensajes y descarga.
function mount(fetcher, {preview = false} = {}) {
  const listeners = {};
  const calls = [], navigations = [], downloads = [];
  let objectUrls = 0;
  const field = () => ({value: '', setCustomValidity() {}});
  const form = {
    action: '/panel/sabana', dataset: {offline: 'false', checkContext: preview ? 'false' : 'true'},
    elements: {born_from: field(), born_to: field(), context_key: {value: contextKey}},
    reportValidity: () => true, addEventListener: (name, callback) => {listeners[name] = callback;},
  };
  const ids = {
    'sabana-form': form, 'sabana-generate': {}, 'sabana-offline': {},
    'sabana-message': {hidden: true}, 'sabana-progress': {hidden: true},
  };
  const sandbox = {
    document: {
      getElementById: id => ids[id], body: {appendChild() {}},
      createElement() {return {click() {downloads.push(this.download);}, remove() {}};},
    },
    window: {addEventListener() {}, location: {assign: path => navigations.push(path)}},
    navigator: {onLine: true}, AbortController,
    FormData: class {constructor(value) {assert.equal(value, form);}},
    URL: {createObjectURL() {objectUrls++; return 'blob:local';}, revokeObjectURL() {}},
    setTimeout: callback => callback(),
    fetch: async (...args) => {calls.push(args); return fetcher(...args);},
  };
  vm.runInNewContext(source, sandbox);
  return {calls, navigations, downloads, form, message: ids['sabana-message'],
    get objectUrls() {return objectUrls;},
    submit: () => listeners.submit({preventDefault() {}}),
    edit: () => listeners.input(),
  };
}

test('401 navega solo al login fijo y no interpreta el cuerpo como Excel', async () => {
  const ui = mount(async () => Response.json({message: 'Sesión vencida', redirect: 'https://ajeno.invalid'}, {status: 401}));
  await ui.submit();
  assert.deepEqual(ui.navigations, ['/panel/login']);
  assert.deepEqual(ui.downloads, []);
  assert.equal(ui.objectUrls, 0);
  assert.equal(ui.calls.length, 1);
  assert.equal(ui.calls[0][1].redirect, 'error');
  assert.equal(ui.calls[0][1].cache, 'no-store');
});

for (const key of ['message', 'detail', 'detalle']) {
  test(`403 muestra el texto ${key} sin descargar ni cerrar sesión`, async () => {
    const ui = mount(async () => Response.json({[key]: 'Solicitud inválida. Recarga la página.'}, {status: 403}));
    await ui.submit();
    assert.equal(ui.message.textContent, 'Solicitud inválida. Recarga la página.');
    assert.deepEqual(ui.navigations, []);
    assert.deepEqual(ui.downloads, []);
  });
}

test('solo descarga cuando una consulta nueva confirma el contexto original', async () => {
  const ui = mount(async path => path === '/panel/sabana' ? xlsx() : Response.json({context_key: contextKey}));
  await ui.submit();
  assert.deepEqual(ui.calls.map(([path]) => path), ['/panel/sabana', '/panel/sabana/contexto']);
  assert.equal(ui.calls[1][1].credentials, 'same-origin');
  assert.equal(ui.calls[1][1].cache, 'no-store');
  assert.equal(ui.calls[1][1].redirect, 'error');
  assert.deepEqual(ui.downloads, ['Sabana_Rancho_A_2026-12-02.xlsx']);
  assert.equal(ui.objectUrls, 1);
});

test('cambio de rancho o sesión durante generación descarta el archivo anterior', async () => {
  const ui = mount(async path => path === '/panel/sabana' ? xlsx() : Response.json({context_key: 'otro-contexto'}));
  await ui.submit();
  assert.match(ui.message.textContent, /Cambió la sesión o el rancho/);
  assert.deepEqual(ui.downloads, []);
  assert.equal(ui.objectUrls, 0);
});

test('sesión vencida en la comprobación final lleva al login y descarta el archivo', async () => {
  const ui = mount(async path => path === '/panel/sabana' ? xlsx() : Response.json({}, {status: 401}));
  await ui.submit();
  assert.deepEqual(ui.navigations, ['/panel/login']);
  assert.deepEqual(ui.downloads, []);
  assert.equal(ui.objectUrls, 0);
});

test('cambiar filtros mientras se consulta el contexto descarta la descarga', async () => {
  let ui;
  ui = mount(async path => {
    if (path === '/panel/sabana') return xlsx();
    ui.edit();
    return Response.json({context_key: contextKey});
  });
  await ui.submit();
  assert.deepEqual(ui.downloads, []);
  assert.equal(ui.objectUrls, 0);
});

test('respuesta de contexto inválida no entrega un archivo ni informa éxito', async () => {
  const ui = mount(async path => path === '/panel/sabana' ? xlsx() : new Response('<html>'));
  await ui.submit();
  assert.match(ui.message.textContent, /No se pudo confirmar el rancho/);
  assert.deepEqual(ui.downloads, []);
});

test('preview conserva su descarga explícitamente simulada sin consultar rutas de producción', async () => {
  const ui = mount(async () => xlsx(), {preview: true});
  await ui.submit();
  assert.equal(ui.calls.length, 1);
  assert.equal(ui.downloads.length, 1);
});
