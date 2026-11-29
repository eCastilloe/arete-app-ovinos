// Only this TEST host fabricates responses. It never calls a remote server.
import { mountBirthForm } from '/panel/static/hu30/form.mjs';
import { createLateBirthService } from '/panel/static/hu30/late-birth-service.mjs';

const root = document.querySelector('[data-birth-editor]');
const failPhoto = document.body.dataset.failPhoto === 'yes';
let uploadAttempts = 0;
let created;
const service = createLateBirthService({
    async request(method, path, body) {
        if (method === 'POST' && path.endsWith('/altas-extemporaneas')) {
            created = {
                id: body.id, correccion_id: '00000000-0000-4000-8000-000000000099',
                alta_extemporanea: true, fecha_parto: body.fecha_parto,
                madre_folio: body.madre_id.endsWith('079') ? '79' : '80',
                crias_nacidas: body.crias.length, fotos: body.fotos,
            };
            return created;
        }
        if (method === 'POST' && path === '/fotos/firma') {
            return { foto_id: body.foto_id, metodo: 'PUT', encabezados: { 'content-type': body.mime }, url_subida: 'https://storage.invalid/test-only' };
        }
        if (method === 'POST' && path.endsWith('/confirmar')) return { estado_subida: 'subida' };
        throw new Error('El escenario de prueba no reconoce esta operación.');
    },
    async upload() {
        uploadAttempts++;
        if (failPhoto && uploadAttempts === 1) throw { status: 503, body: { detalle: 'Prueba de una interrupción al subir la foto.' } };
    },
});
mountBirthForm(root, { lateBirthService: service });
