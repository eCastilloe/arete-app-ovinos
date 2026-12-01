import { buildLateBirthPayload, formatApiError } from './domain.mjs';

/**
 * request(method, path, body?) devuelve JSON o lanza {status, body}.
 * El host conserva la sesión; este módulo no recibe ni almacena credenciales.
 * upload(signature, file) ejecuta el PUT firmado con sus encabezados, sin Bearer.
 * save rechaza si no se confirmó la creación; después del 201 resuelve el parto
 * incluso si su evidencia sigue pendiente. Conserva el UUID del borrador ante
 * un timeout: GET /partos no expone motivo/hash para recuperar automáticamente
 * una creación cuya respuesta se perdió y comprobar todo lo enviado.
 */
export function createLateBirthService({ request, upload }) {
  let result = { birth: null, evidencePending: false };
  let committedPhoto = null;
  let inFlight = null;

  function failure(error, stage) {
    const normalized = { status: error?.status ?? 0, body: error?.body ?? {} };
    return { ...normalized, message: formatApiError(normalized), stage };
  }

  function exclusive(operation) {
    if (inFlight) return inFlight;
    inFlight = Promise.resolve().then(operation).finally(() => { inFlight = null; });
    return inFlight;
  }

  async function sendPhoto() {
    const birth = result.birth;
    const metadata = committedPhoto.metadata;
    const correctionId = birth.correccion_id ?? birth.correccion_origen_id;
    try {
      if (!correctionId) {
        throw { status: 422, body: { detalle: 'El parto se guardó, pero falta la referencia de su evidencia. Consulta su detalle.' } };
      }
      let signature;
      try {
        signature = await request('POST', '/fotos/firma', {
          foto_id: metadata.id,
          entidad: 'correccion',
          entidad_id: correctionId,
          sha256: metadata.sha256,
          mime: metadata.mime,
          tamano_bytes: metadata.tamano_bytes,
        });
      } catch (error) {
        if (error?.status !== 409 || !['FOTO_YA_RECIBIDA', 'FOTO_YA_SUBIDA'].includes(error?.body?.codigo)) throw error;
        // Una subida anterior llegó. Confirmar es idempotente y verifica el objeto recibido.
      }
      if (signature) await upload(signature, committedPhoto.file);
      const confirmed = await request('POST', `/fotos/${metadata.id}/confirmar`);
      if (confirmed.estado_subida !== 'subida') {
        throw { status: 409, body: { codigo: 'FOTO_NO_RECIBIDA' } };
      }
      result = {
        birth: {
          ...birth,
          fotos: (birth.fotos ?? []).map(photo => photo.id === metadata.id
            ? { ...photo, estado_subida: 'subida' } : photo),
        },
        evidencePending: false,
      };
    } catch (error) {
      result = { birth, evidencePending: true, error: failure(error, 'photo') };
    }
    return result;
  }

  function save(draft) {
    if (inFlight) return inFlight;
    // Una instancia representa UNA captura. Después del 201 solo se reintenta su foto.
    if (result.birth) return Promise.resolve(result);
    const payload = buildLateBirthPayload(draft);
    const ranchId = draft.ranchId;
    const photo = { metadata: { ...payload.fotos[0] }, file: draft.photo?.file };
    return exclusive(async () => {
      try {
        const birth = await request('POST', `/ranchos/${ranchId}/altas-extemporaneas`, payload);
        committedPhoto = photo;
        result = { birth, evidencePending: true };
      } catch (error) {
        const creationError = failure(error, 'create');
        result = { birth: null, evidencePending: false };
        throw creationError;
      }
      return sendPhoto();
    });
  }

  function retryPhoto() {
    if (inFlight) return inFlight;
    if (!result.birth || !committedPhoto) {
      return Promise.resolve({ birth: null, evidencePending: false, error: {
        status: 422, body: {}, stage: 'photo', message: 'Primero guarda el alta extemporánea.',
      } });
    }
    if (!result.evidencePending) return Promise.resolve(result);
    return exclusive(sendPhoto);
  }

  return { save, retryPhoto };
}
