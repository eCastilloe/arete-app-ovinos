import { validateBirth, formatApiError } from './domain.mjs';

// The HU16 host supplies authenticated services. This module never receives a JWT.
export function mountBirthForm(root, { lateBirthService, saveCorrection } = {}) {
    const form = root.querySelector('[data-birth-form]');
    if (!form) return { destroy() {} };
    const config = JSON.parse(root.querySelector('[data-birth-config]').textContent);
    const draft = structuredClone(config.initial);
    draft.id ||= crypto.randomUUID();
    draft.lambs ||= [];
    draft.lambs.forEach(lamb => { lamb.key ||= crypto.randomUUID(); });
    draft.reason = '';
    draft.photo = null;
    const touched = new Set();
    let busy = false;
    let saved = false;
    let denied = false;
    let photoVersion = 0;
    let previewUrl;
    const save = root.querySelector('[data-save]');
    const status = root.querySelector('[data-form-status]');
    const failure = root.querySelector('[data-failure]');
    const result = root.querySelector('[data-result]');
    const retry = root.querySelector('[data-retry]');
    const lambList = root.querySelector('[data-lambs]');
    const add = root.querySelector('[data-add-lamb]');
    const canSubmit = config.mode === 'late'
        ? Boolean(lateBirthService)
        : config.correctionAvailable && typeof saveCorrection === 'function';

    function refresh() {
        const errors = validateBirth(draft, { today: config.today, mode: config.mode });
        for (const target of root.querySelectorAll('[data-error]')) {
            const key = target.dataset.error;
            target.textContent = touched.has(key) ? errors[key] || '' : '';
        }
        for (const input of form.querySelectorAll('[data-field]')) {
            const key = input.dataset.field;
            input.setAttribute('aria-invalid', String(touched.has(key) && Boolean(errors[key])));
        }
        save.disabled = busy || saved || denied || !canSubmit || Object.keys(errors).length > 0;
        add.disabled = busy || saved || denied || draft.lambs.filter(lamb => !lamb.removed).length >= 5;
        root.querySelectorAll('[data-capture]').forEach(fieldset => {
            fieldset.disabled = busy || saved || denied;
        });
        status.textContent = saved ? 'El parto ya está registrado. Revisa el estado de la evidencia abajo.'
            : busy ? 'Guardando… Mantén abierta esta página.'
            : denied ? 'Vuelve a entrar al panel y revisa el rancho seleccionado.'
            : !canSubmit ? 'El guardado de este formulario aún no está conectado.'
            : Object.keys(errors).length ? 'Completa los datos, el motivo y la foto para guardar.'
            : 'Todo listo para guardar el alta con su evidencia.';
    }

    function element(tag, text, className) {
        const node = document.createElement(tag);
        if (text) node.textContent = text;
        if (className) node.className = className;
        return node;
    }

    function renderLambs(focusKey) {
        lambList.replaceChildren();
        draft.lambs.forEach((lamb, index) => {
            const card = element('div', '', 'birth-lamb');
            card.dataset.removed = Boolean(lamb.removed);
            const heading = element('h3', `Cría ${index + 1}${lamb.folio ? ` · ${lamb.folio}` : ''}`);
            const badge = element('span', lamb.sex === 'H' ? '♀ Hembra' : '♂ Macho', 'birth-sex');
            badge.dataset.sex = lamb.sex;
            heading.append(badge);
            card.append(heading);
            if (lamb.removed) {
                card.append(element('p', 'Retirada de la propuesta. Su anulación se solicitará al guardar; el original se conserva.'));
            } else {
                const grid = element('div', '', 'birth-grid');
                function field(name, label, input) {
                    const key = `lambs.${lamb.key}.${name}`;
                    input.id = `lamb-${lamb.key}-${name}`;
                    input.dataset.field = key;
                    const wrapper = element('div');
                    const caption = element('label', label);
                    caption.htmlFor = input.id;
                    const error = element('p', '', 'birth-error');
                    error.id = `${input.id}-error`;
                    error.dataset.error = key;
                    input.setAttribute('aria-describedby', error.id);
                    input.addEventListener('input', () => {
                        lamb[name] = name === 'weight' && input.validity.badInput ? Number.NaN : input.value;
                        touched.add(key);
                        if (name === 'sex') {
                            badge.textContent = input.value === 'H' ? '♀ Hembra' : '♂ Macho';
                            badge.dataset.sex = input.value;
                        }
                        refresh();
                    });
                    wrapper.append(caption, input, error);
                    grid.append(wrapper);
                }
                const sex = element('select');
                for (const [value, text] of [['H', '♀ Hembra'], ['M', '♂ Macho']]) {
                    const option = element('option', text);
                    option.value = value;
                    sex.append(option);
                }
                sex.value = lamb.sex;
                field('sex', `Sexo de la cría ${index + 1}`, sex);
                const weight = element('input');
                weight.type = 'number';
                weight.step = 'any';
                weight.inputMode = 'decimal';
                weight.value = lamb.weight ?? '';
                field('weight', `Peso al nacer de la cría ${index + 1} (kg, opcional)`, weight);
                const alive = element('input');
                alive.type = 'checkbox';
                alive.checked = Boolean(lamb.alive);
                alive.id = `lamb-${lamb.key}-alive`;
                const aliveLabel = element('label', '', 'birth-alive');
                aliveLabel.htmlFor = alive.id;
                aliveLabel.append(alive, document.createTextNode(`Cría ${index + 1}: nació viva`));
                grid.append(aliveLabel);
                const folio = element('input');
                folio.type = 'text';
                folio.maxLength = 30;
                folio.value = lamb.folio || '';
                folio.disabled = !lamb.alive;
                field('folio', `Folio de la cría ${index + 1} (opcional)`, folio);
                alive.addEventListener('change', () => {
                    lamb.alive = alive.checked;
                    folio.disabled = !lamb.alive;
                    refresh();
                });
                card.append(grid, element('p', 'Si nació muerta, se registra en el parto sin crear una ficha animal.', 'birth-help'));
            }
            const remove = element('button', lamb.removed ? `Restaurar cría ${index + 1}` : `Retirar cría ${index + 1}`, 'birth-secondary');
            remove.type = 'button';
            remove.disabled = Boolean(lamb.removed) && draft.lambs.filter(item => !item.removed).length >= 5;
            remove.addEventListener('click', () => {
                if (config.mode === 'correction' && lamb.original) lamb.removed = !lamb.removed;
                else draft.lambs = draft.lambs.filter(item => item.key !== lamb.key);
                touched.add('lambs');
                renderLambs();
                refresh();
                add.focus();
            });
            const actions = element('div', '', 'birth-lamb-actions');
            actions.append(remove);
            card.append(actions);
            lambList.append(card);
        });
        if (focusKey) root.querySelector(`[id="lamb-${focusKey}-sex"]`)?.focus();
    }

    for (const name of ['motherId', 'birthDate', 'reason']) {
        const input = form.elements.namedItem(name);
        input.value = draft[name] || '';
        input.dataset.field = name;
        input.addEventListener('input', () => {
            draft[name] = input.value;
            touched.add(name);
            refresh();
        });
    }
    add.addEventListener('click', () => {
        const key = crypto.randomUUID();
        draft.lambs.push({ key, id: crypto.randomUUID(), sex: 'H', alive: true, weight: '', folio: '' });
        renderLambs(key);
        refresh();
    });

    root.querySelector('#evidence').addEventListener('change', async event => {
        const version = ++photoVersion;
        draft.photo = null;
        touched.add('photo');
        if (previewUrl) URL.revokeObjectURL(previewUrl);
        const preview = root.querySelector('[data-photo-preview]');
        preview.hidden = true;
        refresh();
        const file = event.target.files[0];
        if (!file) return;
        if (!['image/jpeg', 'image/webp'].includes(file.type) || file.size <= 0 || file.size > 5242880) {
            root.querySelector('[data-error=photo]').textContent = 'Elige una foto JPG o WebP de hasta 5 MB.';
            return;
        }
        try {
            const bytes = await file.arrayBuffer();
            const digest = await crypto.subtle.digest('SHA-256', bytes);
            if (version !== photoVersion) return;
            const sha256 = [...new Uint8Array(digest)].map(value => value.toString(16).padStart(2, '0')).join('');
            draft.photo = { file, metadata: { id: crypto.randomUUID(), sha256, mime: file.type, tamano_bytes: file.size } };
            previewUrl = URL.createObjectURL(file);
            preview.querySelector('img').src = previewUrl;
            preview.querySelector('[data-photo-name]').textContent = file.name;
            preview.hidden = false;
            refresh();
        } catch {
            if (version === photoVersion) root.querySelector('[data-error=photo]').textContent = 'No se pudo leer la foto. Vuelve a seleccionarla.';
        }
    });

    function showResult(value) {
        if (!value?.birth) {
            showError(value?.error || { body: { detalle: 'No se recibió la confirmación del parto. Revisa el registro antes de volver a guardar.' } });
            return;
        }
        saved = true;
        result.hidden = false;
        const birth = value.birth;
        root.querySelector('[data-result-title]').textContent = birth.alta_extemporanea ? 'Alta extemporánea' : 'Corregido';
        const count = birth.crias_nacidas ?? draft.lambs.filter(lamb => !lamb.removed).length;
        root.querySelector('[data-result-summary]').textContent = `Madre ${birth.madre_folio || draft.motherId} · ${birth.fecha_parto} · ${count} ${count === 1 ? 'cría' : 'crías'}`;
        root.querySelector('[data-evidence-status]').textContent = value.evidencePending
            ? `Evidencia pendiente. El parto está registrado; reintenta la foto sin crear otro parto. ${formatApiError(value.error || {})}`
            : 'Evidencia recibida. El motivo queda asociado al registro.';
        retry.hidden = !value.evidencePending || config.mode !== 'late';
        result.focus();
    }

    function showError(error) {
        denied = [401, 403, 404].includes(error.status);
        failure.textContent = formatApiError(error);
        failure.hidden = false;
        failure.focus();
    }

    form.addEventListener('submit', async event => {
        event.preventDefault();
        if (save.disabled) return;
        busy = true;
        failure.hidden = true;
        refresh();
        try {
            const value = config.mode === 'late'
                ? await lateBirthService.save(draft)
                : await saveCorrection(structuredClone(draft));
            showResult(value);
        } catch (error) { showError(error); }
        finally { busy = false; refresh(); }
    });
    retry.addEventListener('click', async () => {
        if (busy) return;
        busy = true;
        retry.disabled = true;
        retry.textContent = 'Subiendo la foto…';
        try { showResult(await lateBirthService.retryPhoto()); }
        catch (error) { showError(error); }
        finally {
            busy = false;
            retry.disabled = false;
            retry.textContent = 'Reintentar subir la foto';
            refresh();
        }
    });
    function beforeUnload(event) {
        if (saved && !retry.hidden) { event.preventDefault(); event.returnValue = ''; }
    }
    window.addEventListener('beforeunload', beforeUnload);
    renderLambs();
    refresh();
    return { destroy() {
        photoVersion++;
        if (previewUrl) URL.revokeObjectURL(previewUrl);
        window.removeEventListener('beforeunload', beforeUnload);
    } };
}
