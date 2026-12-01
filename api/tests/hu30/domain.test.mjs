import test from 'node:test';
import assert from 'node:assert/strict';
import { validateBirth, buildLateBirthPayload, formatApiError } from '../../app/static/panel/hu30/domain.mjs';

const IDS = {
  ranch: '11111111-1111-4111-8111-111111111111',
  mother: '22222222-2222-4222-8222-222222222222',
  birth: '33333333-3333-4333-8333-333333333333',
  lamb: '44444444-4444-4444-8444-444444444444',
  photo: '55555555-5555-4555-8555-555555555555',
};
const OPTIONS = { today: '2026-11-28', mode: 'late' };
function draft() {
  return {
    id: IDS.birth, ranchId: IDS.ranch, motherId: IDS.mother, birthDate: '2026-10-30',
    reason: '  Reportado tarde por falta de señal.  ',
    lambs: [{ key: 'original-1', id: IDS.lamb, sex: 'H', alive: true, weight: '3.4', folio: ' A-01 ', removed: false }],
    photo: { file: { type: 'image/jpeg', size: 12 }, metadata: { id: IDS.photo, sha256: 'a'.repeat(64), mime: 'image/jpeg', tamano_bytes: 12 } },
  };
}

test('acepta un alta de mes cerrado con foto preparada y convierte al contrato real', () => {
  const value = draft();
  assert.deepEqual(validateBirth(value, OPTIONS), {});
  assert.deepEqual(buildLateBirthPayload(value), {
    id: IDS.birth, madre_id: IDS.mother, fecha_parto: '2026-10-30', motivo: 'Reportado tarde por falta de señal.',
    crias: [{ id: IDS.lamb, sexo: 'H', nacio_vivo: true, peso_nacimiento_kg: 3.4, folio: 'A-01' }],
    fotos: [{ id: IDS.photo, sha256: 'a'.repeat(64), mime: 'image/jpeg', tamano_bytes: 12 }],
  });
});

test('valida fechas reales, futuras y mes cerrado sin prohibir corregir un parto del mes actual', () => {
  for (const birthDate of ['2026-02-30', '2026-1-10', '', '2026-11-29', '2026-11-01']) {
    assert.ok(validateBirth({ ...draft(), birthDate }, OPTIONS).birthDate, birthDate);
  }
  assert.equal(validateBirth({ ...draft(), birthDate: '2026-11-01' }, { ...OPTIONS, mode: 'correction' }).birthDate, undefined);
  assert.equal(validateBirth({ ...draft(), birthDate: '2024-02-29' }, OPTIONS).birthDate, undefined);
  assert.ok(validateBirth({ ...draft(), birthDate: '2025-02-29' }, OPTIONS).birthDate);
  assert.equal(validateBirth({ ...draft(), birthDate: '2026-10-31' }, { today: '2026-11-01' }).birthDate, undefined);
});

test('motivo recortado tiene entre diez y mil caracteres; no basta rellenarlo con espacios', () => {
  for (const reason of ['', '   ', ' 123456789 ', 'a'.repeat(1001)]) {
    assert.ok(validateBirth({ ...draft(), reason }, OPTIONS).reason);
  }
  for (const reason of [' 1234567890 ', 'a'.repeat(1000)]) {
    assert.equal(validateBirth({ ...draft(), reason }, OPTIONS).reason, undefined);
  }
});

test('cuenta solo crías activas y conserva originales y retiradas sin mutarlos', () => {
  const value = draft();
  value.original = { motherId: IDS.mother, lambs: [{ key: 'removed' }] };
  value.lambs.push({ key: 'removed', id: IDS.lamb, sex: '', weight: -2, removed: true });
  const before = structuredClone(value);
  assert.deepEqual(validateBirth(value, { ...OPTIONS, mode: 'correction' }), {});
  assert.equal(buildLateBirthPayload(value).crias.length, 1);
  assert.deepEqual(value, before);
  assert.ok(validateBirth({ ...value, lambs: value.lambs.map(lamb => ({ ...lamb, removed: true })) }, OPTIONS).lambs);
  const lambs = Array.from({ length: 6 }, (_, index) => ({ ...value.lambs[0], key: String(index) }));
  assert.ok(validateBirth({ ...value, lambs }, OPTIONS).lambs);
  assert.equal(validateBirth({ ...value, lambs: lambs.slice(0, 5) }, OPTIONS).lambs, undefined);
});

test('peso vacío es opcional; cero, quince, infinito y texto se señalan en la cría correcta', () => {
  for (const weight of ['', '  ', null, undefined, '0.01', 14.99]) {
    const value = draft();
    value.lambs[0].weight = weight;
    assert.equal(validateBirth(value, OPTIONS)['lambs.original-1.weight'], undefined);
  }
  for (const weight of [0, 15, -1, Infinity, NaN, 'tres']) {
    const value = draft();
    value.lambs[0].weight = weight;
    assert.ok(validateBirth(value, OPTIONS)['lambs.original-1.weight']);
  }
});

test('crías nacidas muertas no envían ficha ni folio; tampoco se filtran propiedades visuales al API', () => {
  const value = draft();
  value.lambs[0] = { ...value.lambs[0], alive: false, weight: '', original: { immutable: true }, color: 'ignorado' };
  value.photo.metadata.ruta = 'no debe enviarse';
  const body = buildLateBirthPayload(value);
  assert.deepEqual(body.crias, [{ sexo: 'H', nacio_vivo: false, peso_nacimiento_kg: null }]);
  assert.deepEqual(Object.keys(body.fotos[0]).sort(), ['id', 'mime', 'sha256', 'tamano_bytes']);
  assert.equal('ranchId' in body, false);
  assert.equal('photo' in body, false);
});

test('foto requiere archivo, hash, MIME y tamaño coherentes; acepta JPEG/WebP hasta cinco MiB', () => {
  const missing = draft();
  missing.photo.file = null;
  assert.ok(validateBirth(missing, OPTIONS).photo);
  const badMetadata = [
    { mime: 'image/png' }, { sha256: 'A'.repeat(64) }, { id: 'foto' },
    { tamano_bytes: 0 }, { tamano_bytes: 5_242_881 }, { tamano_bytes: 1.2 },
  ];
  for (const patch of badMetadata) {
    const value = draft();
    Object.assign(value.photo.metadata, patch);
    assert.ok(validateBirth(value, OPTIONS).photo);
  }
  const mismatched = draft();
  mismatched.photo.file.size = 13;
  assert.ok(validateBirth(mismatched, OPTIONS).photo);
  for (const mime of ['image/jpeg', 'image/webp']) {
    const value = draft();
    Object.assign(value.photo.metadata, { mime, tamano_bytes: 5_242_880 });
    value.photo.file = { size: 5_242_880, type: mime };
    assert.equal(validateBirth(value, OPTIONS).photo, undefined);
  }
});

test('identificadores, sexo, nacimiento y folio se validan antes de construir la petición', () => {
  const value = draft();
  value.ranchId = 'ajeno';
  value.motherId = '';
  Object.assign(value.lambs[0], { sex: 'X', alive: 'true' });
  const errors = validateBirth(value, OPTIONS);
  assert.ok(errors.ranchId && errors.motherId && errors['lambs.original-1.sex'] && errors['lambs.original-1.alive']);
  value.lambs[0].alive = true;
  value.lambs[0].folio = 'a'.repeat(31);
  assert.ok(validateBirth(value, OPTIONS)['lambs.original-1.folio']);
});

test('traduce errores de negocio, sesión y los errores estructurados de FastAPI', () => {
  assert.match(formatApiError({ status: 409, body: { codigo: 'MES_EN_CURSO' } }), /mes en curso/);
  assert.match(formatApiError({ status: 401 }), /sesión venció/);
  assert.match(formatApiError({ status: 403 }), /permiso/);
  assert.match(formatApiError({ status: 404 }), /rancho activo/);
  assert.equal(formatApiError({ status: 409, body: { codigo: 'DUPLICADO', detalle: 'Ya existe ese folio.' } }), 'Ya existe ese folio.');
  assert.equal(formatApiError({ status: 422, body: { detail: [
    { type: 'missing', loc: ['body', 'madre_id'], msg: 'Field required' },
    { type: 'float_parsing', loc: ['body', 'crias', 0, 'peso_nacimiento_kg'], msg: 'Input should be a valid number' },
  ] } }), 'Falta el campo madre. Revisa peso al nacer.');
  assert.match(formatApiError(new Error('fetch failed')), /conexión/);
});
