/* HU-30: reglas de captura compartidas por el panel y su vista previa local. */
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const SHA256 = /^[0-9a-f]{64}$/;
const MIME_TYPES = new Set(['image/jpeg', 'image/webp']);
const MAX_PHOTO_BYTES = 5_242_880;

const text = value => String(value ?? '').trim();
const activeLambs = draft => (draft.lambs ?? []).filter(lamb => !lamb.removed);
const optionalNumber = value => text(value) === '' ? null : Number(value);

function dateInMexico() {
  const parts = new Intl.DateTimeFormat('en', {
    timeZone: 'America/Mexico_City', year: 'numeric', month: '2-digit', day: '2-digit',
  }).formatToParts(new Date());
  const part = name => parts.find(item => item.type === name).value;
  return `${part('year')}-${part('month')}-${part('day')}`;
}

function validDate(value) {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value ?? '')) return false;
  const parsed = new Date(`${value}T12:00:00Z`);
  return !Number.isNaN(parsed.getTime()) && parsed.toISOString().slice(0, 10) === value;
}

/** Devuelve errores por campo sin modificar el borrador ni sus crías originales. */
export function validateBirth(draft, { today = dateInMexico(), mode = 'late' } = {}) {
  const errors = {};
  if (!UUID.test(draft.ranchId ?? '')) errors.ranchId = 'Selecciona un rancho disponible.';
  if (!UUID.test(draft.motherId ?? '')) errors.motherId = 'Selecciona la madre del parto.';
  if (draft.id && !UUID.test(draft.id)) errors.id = 'El identificador del parto no es válido.';
  if (!validDate(draft.birthDate)) {
    errors.birthDate = 'Escribe una fecha de parto válida.';
  } else if (draft.birthDate > today) {
    errors.birthDate = 'La fecha del parto no puede ser futura.';
  } else if (mode === 'late' && draft.birthDate.slice(0, 7) === today.slice(0, 7)) {
    errors.birthDate = 'El alta extemporánea es solo para meses ya cerrados.';
  }
  const reason = text(draft.reason);
  if (reason.length < 10) errors.reason = 'Escribe un motivo de al menos 10 caracteres.';
  else if (reason.length > 1000) errors.reason = 'El motivo no puede superar 1000 caracteres.';

  const lambs = activeLambs(draft);
  if (lambs.length < 1 || lambs.length > 5) errors.lambs = 'El parto debe tener entre 1 y 5 crías activas.';
  lambs.forEach((lamb, index) => {
    const prefix = `lambs.${lamb.key ?? index}`;
    if (!['H', 'M'].includes(lamb.sex)) errors[`${prefix}.sex`] = 'Selecciona hembra o macho.';
    if (typeof lamb.alive !== 'boolean') errors[`${prefix}.alive`] = 'Indica si la cría nació viva.';
    const weight = optionalNumber(lamb.weight);
    if (weight !== null && (!Number.isFinite(weight) || weight <= 0 || weight >= 15)) {
      errors[`${prefix}.weight`] = 'El peso debe ser mayor a 0 y menor a 15 kg, o quedar vacío.';
    }
    if (lamb.alive && text(lamb.folio).length > 30) {
      errors[`${prefix}.folio`] = 'El folio no puede superar 30 caracteres.';
    }
    if (lamb.alive && lamb.id && !UUID.test(lamb.id)) {
      errors[`${prefix}.id`] = 'El identificador de la cría no es válido.';
    }
  });

  const photo = draft.photo;
  const metadata = photo?.metadata;
  if (!photo?.file || !metadata) {
    errors.photo = 'Adjunta la foto de evidencia antes de guardar.';
  } else if (!MIME_TYPES.has(metadata.mime)) {
    errors.photo = 'La foto debe ser JPEG o WebP.';
  } else if (!Number.isInteger(metadata.tamano_bytes) || metadata.tamano_bytes <= 0 || metadata.tamano_bytes > MAX_PHOTO_BYTES) {
    errors.photo = 'La foto debe ocupar como máximo 5 MiB y no estar vacía.';
  } else if (!UUID.test(metadata.id ?? '') || !SHA256.test(metadata.sha256 ?? '')) {
    errors.photo = 'La foto no está preparada; vuelve a seleccionarla.';
  } else if ((typeof photo.file.size === 'number' && photo.file.size !== metadata.tamano_bytes)
    || (photo.file.type && photo.file.type !== metadata.mime)) {
    errors.photo = 'La foto seleccionada cambió; vuelve a prepararla antes de guardar.';
  }
  return errors;
}

/** Solo campos del esquema AltaExtemporaneaCrear; nunca envía estado visual ni originales. */
export function buildLateBirthPayload(draft) {
  const metadata = draft.photo?.metadata ?? {};
  return {
    ...(draft.id ? { id: draft.id } : {}),
    madre_id: draft.motherId,
    fecha_parto: draft.birthDate,
    motivo: text(draft.reason),
    crias: activeLambs(draft).map(lamb => ({
      ...(lamb.alive && lamb.id ? { id: lamb.id } : {}),
      sexo: lamb.sex,
      nacio_vivo: lamb.alive,
      peso_nacimiento_kg: optionalNumber(lamb.weight),
      ...(lamb.alive && text(lamb.folio) ? { folio: text(lamb.folio) } : {}),
    })),
    fotos: [{
      id: metadata.id,
      sha256: metadata.sha256,
      mime: metadata.mime,
      tamano_bytes: metadata.tamano_bytes,
    }],
  };
}

function correctionLamb(lamb) {
  return {
    ...(lamb.original ? { orden: lamb.order } : {}),
    ...(!lamb.original && lamb.alive && lamb.id ? { id: lamb.id } : {}),
    sexo: lamb.sex,
    nacio_vivo: lamb.alive,
    peso_nacimiento_kg: optionalNumber(lamb.weight),
    // El API sustituye la lista completa. Conservar las notas que no se editaron.
    observaciones: lamb.observations ?? null,
    ...((!lamb.original || !lamb.originalAlive) && lamb.alive && text(lamb.folio)
      ? { folio: text(lamb.folio) } : {}),
  };
}

/** Contrato HU-28: `orden` identifica la cría original, nunca su posición visual. */
export function buildCorrectionPayload(draft) {
  const original = draft.original;
  if (!original) throw { status: 422, body: { detalle: 'Vuelve a abrir el parto para recuperar sus datos originales.' } };
  const lambs = activeLambs(draft);
  const orders = lambs.filter(lamb => lamb.original).map(lamb => lamb.order);
  const originalOrders = new Set(original.lambs.map(lamb => lamb.order));
  if (orders.some(order => !Number.isInteger(order) || !originalOrders.has(order))
      || new Set(orders).size !== orders.length) {
    throw { status: 422, body: { detalle: 'No se pudo identificar una cría original. Vuelve a abrir el parto.' } };
  }
  const payload = { motivo: text(draft.reason), fotos: buildLateBirthPayload(draft).fotos };
  if (draft.motherId !== original.motherId) payload.madre_id = draft.motherId;
  if (draft.birthDate !== original.birthDate) payload.fecha_parto = draft.birthDate;
  const proposed = lambs.map(correctionLamb);
  if (JSON.stringify(proposed) !== JSON.stringify(original.lambs.map(correctionLamb))) payload.crias = proposed;
  if (!payload.madre_id && !payload.fecha_parto && !payload.crias) {
    throw { status: 422, body: { detalle: 'Cambia la madre, la fecha o los datos de alguna cría antes de guardar.' } };
  }
  return payload;
}

const MESSAGES = {
  MES_EN_CURSO: 'Este parto es del mes en curso. El alta extemporánea es solo para meses cerrados.',
  OV001: 'El parto está bloqueado. La corrección necesita autorización de la Asociación.',
  OV002: 'El parto está fuera de la ventana de registro.',
  OV003: 'El número de crías no coincide. Revisa las crías del parto.',
  OV004: 'Falta la foto de evidencia.',
  OV005: 'Los datos de una cría son inconsistentes. Revisa sus datos.',
  OV006: 'La madre o el semental no son válidos para este parto.',
  OV007: 'La corrección no es válida.',
  OV010: 'Solo la Asociación o el Técnico pueden realizar esta acción.',
  FOTO_NO_COINCIDE: 'La foto no coincide con la evidencia registrada. Reintenta con el mismo archivo preparado.',
  FOTO_NO_RECIBIDA: 'Todavía no se recibe la foto. Reintenta la subida de evidencia.',
  FOTO_PENDIENTE: 'La evidencia todavía está pendiente de subir.',
  CORRECCION_CERRADA: 'La corrección está cerrada y no admite nuevas fotos.',
  CORRECCION_EN_CURSO: 'Este parto ya tiene una corrección pendiente. Revisa su estado antes de volver a guardar.',
  PARTO_CAMBIO: 'El parto cambió desde que se solicitó esta corrección. Revisa la bitácora con la Asociación antes de continuar.',
  PARTO_ANULADO: 'Este parto está anulado y ya no se puede corregir.',
  ALMACENAMIENTO_NO_CONFIGURADO: 'El almacenamiento de fotos no está configurado. La evidencia sigue pendiente.',
  ALMACENAMIENTO_NO_DISPONIBLE: 'No se pudo contactar el almacenamiento. Reintenta la subida de evidencia.',
};

/** Traduce las dos formas reales de error: negocio y validación de FastAPI. */
export function formatApiError(error = {}) {
  const { status, body = {} } = error;
  if (MESSAGES[body?.codigo]) return MESSAGES[body.codigo];
  if (status === 401) return 'La sesión venció. Inicia sesión de nuevo.';
  if (status === 403) return 'No tienes permiso para realizar esta acción en el rancho.';
  if (status === 404) return 'El registro no está disponible en el rancho activo.';
  if (typeof body?.detalle === 'string') return body.detalle;
  if (typeof body?.detail === 'string') return body.detail;
  if (Array.isArray(body?.detail)) {
    const labels = { madre_id: 'madre', fecha_parto: 'fecha del parto', motivo: 'motivo',
      crias: 'crías', fotos: 'foto', sexo: 'sexo', peso_nacimiento_kg: 'peso al nacer', folio: 'folio' };
    const messages = body.detail.map(item => {
      const field = (item.loc ?? []).slice().reverse().find(part => labels[part]);
      if (item.type === 'missing') return `Falta el campo ${labels[field] ?? 'obligatorio'}.`;
      // Los validadores de negocio devuelven español; los errores internos de Pydantic no.
      if (['peso', 'fecha_futura', 'foto', 'crias', 'motivo'].includes(item.type) && item.msg) return item.msg;
      return `Revisa ${labels[field] ?? 'los datos capturados'}.`;
    });
    return [...new Set(messages)].join(' ') || 'Revisa los datos capturados.';
  }
  if (status === 409) return 'El registro ya existe o cambió. Revisa el detalle antes de volver a guardar.';
  if (status === 422) return 'Revisa los datos capturados antes de guardar.';
  if (status >= 500) return 'El servicio no está disponible. Conserva los datos e inténtalo de nuevo.';
  return 'No se pudo conectar. Revisa tu conexión e inténtalo de nuevo.';
}
