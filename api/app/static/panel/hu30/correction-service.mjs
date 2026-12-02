import { buildCorrectionPayload, formatApiError } from './domain.mjs';

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const failure = (detail, status = 502) => ({ status, body: { detalle: detail } });

/** Una instancia es una propuesta. Tras solicitarla solo se continúa esa corrección. */
export function createCorrectionService({ request, upload }) {
  let correction = null;
  let birth = null;
  let capture;
  let inFlight;
  let uncertainCreation = false;
  let lastResult;

  const exclusive = operation => {
    if (inFlight) return inFlight;
    inFlight = Promise.resolve().then(operation).finally(() => { inFlight = null; });
    return inFlight;
  };

  function verifyCorrection(value) {
    if (!UUID.test(value?.id) || (correction && value.id !== correction.id)
      || value.parto_id !== capture.birthId || value.rancho_id !== capture.ranchId
      || value.tipo !== 'correccion_datos' || !Array.isArray(value.fotos)
      || !value.fotos.some(photo => photo.id === capture.photo.metadata.id && photo.mime === capture.photo.metadata.mime)) {
      throw failure('No se pudo verificar la corrección. Revisa la bitácora antes de continuar.');
    }
    return value;
  }

  function complete(value) {
    if (value?.id !== capture.birthId || value.rancho_id !== capture.ranchId || value.estado !== 'corregido') {
      throw failure('No se pudo confirmar el parto corregido. Consulta su estado antes de continuar.');
    }
    birth = value;
    return lastResult = { birth, correction, pending: false, retryable: false };
  }

  function completeSnapshot(value) {
    const snapshot = value.datos_despues;
    if (!snapshot?.parto || !Array.isArray(snapshot.crias) || !value.aplicada_en) {
      throw failure('La corrección aparece aplicada, pero falta su detalle. Revisa la bitácora.');
    }
    return complete({ ...snapshot.parto, crias: snapshot.crias, correccion_id: value.id,
      crias_nacidas: snapshot.crias.length, aplicada_en: value.aplicada_en });
  }

  function pending(error, stage, retryable = true) {
    const normalized = { status: error?.status ?? 0, body: error?.body ?? {},
      message: formatApiError(error), stage };
    return lastResult = { birth: null, correction, pending: true, stage,
      retryable: retryable && ![401, 403, 404].includes(normalized.status), error: normalized };
  }

  async function state() {
    correction = verifyCorrection(await request('GET', `/correcciones/${correction.id}`));
    if (correction.estado === 'aplicada') return completeSnapshot(correction);
    if (correction.estado !== 'solicitada') {
      return pending(failure('Esta corrección ya está cerrada. Revisa su historial; no se enviarán cambios.', 409), 'closed', false);
    }
    return null;
  }

  async function continueCorrection({ readFirst = false } = {}) {
    let stage = 'photo';
    try {
      if (readFirst) {
        stage = 'state';
        const resolved = await state();
        if (resolved) return resolved;
      }
      const photo = capture.photo;
      if (correction.fotos.find(item => item.id === photo.metadata.id)?.estado_subida !== 'subida') {
        stage = 'photo';
        let signature;
        try {
          signature = await request('POST', '/fotos/firma', {
            foto_id: photo.metadata.id, entidad: 'correccion', entidad_id: correction.id,
            sha256: photo.metadata.sha256, mime: photo.metadata.mime, tamano_bytes: photo.metadata.tamano_bytes,
          });
        } catch (error) {
          if (error?.status !== 409 || !['FOTO_YA_RECIBIDA', 'FOTO_YA_SUBIDA'].includes(error?.body?.codigo)) throw error;
        }
        if (signature) {
          if (signature.foto_id !== photo.metadata.id) throw failure('La autorización no corresponde a esta foto.');
          await upload(signature, photo.file);
        }
        const confirmed = await request('POST', `/fotos/${photo.metadata.id}/confirmar`);
        if (confirmed.id !== photo.metadata.id && confirmed.foto_id !== photo.metadata.id) {
          throw failure('No se pudo confirmar la identidad de la evidencia.');
        }
        if (confirmed.estado_subida !== 'subida') throw failure('La foto sigue pendiente; el parto aún no se corrige.', 409);
        correction = { ...correction, fotos: correction.fotos.map(item => item.id === photo.metadata.id
          ? { ...item, estado_subida: 'subida' } : item) };
      }
      stage = 'apply';
      const value = await request('POST', `/correcciones/${correction.id}/aplicar`, {});
      if (value.correccion_id !== correction.id || !value.aplicada_en) throw failure('No se pudo verificar la aplicación de esta corrección.');
      return complete(value);
    } catch (error) {
      // Un timeout no prueba que haya fallado la transacción. Consultar, nunca repetirla a ciegas.
      if (stage === 'apply' && ![401, 403, 404].includes(error?.status)) {
        try {
          const resolved = await state();
          if (resolved) return resolved;
        } catch (readError) { return pending(readError, 'state'); }
      }
      return pending(error, stage, !['PARTO_CAMBIO', 'PARTO_ANULADO'].includes(error?.body?.codigo));
    }
  }

  function save(draft) {
    if (inFlight) return inFlight;
    if (birth || correction || uncertainCreation) return Promise.resolve(lastResult);
    const payload = buildCorrectionPayload(draft);
    capture = { birthId: draft.id, ranchId: draft.ranchId,
      photo: { file: draft.photo.file, metadata: { ...draft.photo.metadata } } };
    return exclusive(async () => {
      try {
        correction = verifyCorrection(await request('POST', `/partos/${capture.birthId}/correcciones`, payload));
        if (correction.estado !== 'solicitada') throw failure('La solicitud no quedó pendiente de aplicar. Revisa el historial.');
      } catch (error) {
        if (!error?.status || error.status >= 500 || error.status === 409) {
          uncertainCreation = true;
          return pending(failure(error.status === 409 ? formatApiError(error)
            : 'No llegó la confirmación de la solicitud. No se reenviará: revisa la bitácora con la Asociación antes de continuar.', error.status || 0), 'create', false);
        }
        throw error;
      }
      return continueCorrection();
    });
  }

  function retry() {
    if (inFlight) return inFlight;
    if (birth || !correction || !lastResult?.retryable) return Promise.resolve(lastResult);
    return exclusive(() => continueCorrection({ readFirst: true }));
  }
  return { save, retry };
}
