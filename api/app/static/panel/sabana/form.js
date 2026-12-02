/* Progressive enhancement. The host's POST must also validate context, CSRF,
   permissions and dates. No export API URL or query contract is assumed here. */
(() => {
  const form = document.getElementById('sabana-form');
  if (!form) return;
  const button = document.getElementById('sabana-generate');
  const offline = document.getElementById('sabana-offline');
  const message = document.getElementById('sabana-message');
  const progress = document.getElementById('sabana-progress');
  const first = form.elements.born_from;
  const last = form.elements.born_to;
  let busy = false;
  let revision = 0;
  let controller;
  const showError = text => { message.className = 'sabana-error'; message.textContent = text; message.hidden = false; };
  const loginRequired = response => {
    if (response.status !== 401) return false;
    // Destino fijo del panel: nunca navegar a una URL recibida en un error.
    window.location.assign('/panel/login');
    return true;
  };
  const responseError = async response => {
    let payload;
    if (response.headers.get('Content-Type')?.includes('application/json')) {
      try { payload = await response.json(); } catch { /* Respuesta incompleta: usar mensaje seguro. */ }
    }
    const detail = payload?.message || payload?.detail || payload?.detalle;
    return new Error(typeof detail === 'string' && detail ? detail : 'No se pudo generar el archivo. Inténtalo de nuevo.');
  };
  const updateConnection = () => {
    const isOffline = !navigator.onLine || form.dataset.offline === 'true';
    offline.hidden = !isOffline;
    button.disabled = busy || isOffline;
    return !isOffline;
  };
  const validate = () => {
    first.setCustomValidity(''); last.setCustomValidity('');
    if (Boolean(first.value) !== Boolean(last.value)) {
      (first.value ? last : first).setCustomValidity('Completa las dos fechas o deja ambas vacías.');
    } else if (first.value && last.value < first.value) {
      last.setCustomValidity('La fecha final debe ser igual o posterior a la inicial.');
    }
    return form.reportValidity();
  };
  form.addEventListener('input', () => {
    revision++; controller?.abort();
    first.setCustomValidity(''); last.setCustomValidity('');
    message.hidden = true;
  });
  window.addEventListener('offline', () => { controller?.abort(); updateConnection(); });
  window.addEventListener('online', updateConnection);
  window.addEventListener('pagehide', () => { revision++; controller?.abort(); });
  form.addEventListener('submit', async event => {
    event.preventDefault();
    if (busy || !updateConnection() || !validate()) return;
    const submittedRevision = revision;
    busy = true; updateConnection(); progress.hidden = false; message.hidden = true;
    controller = new AbortController();
    try {
      const response = await fetch(form.action, {
        method: 'POST', body: new FormData(form), credentials: 'same-origin',
        redirect: 'error', cache: 'no-store',
        headers: {Accept: 'application/json'}, signal: controller.signal,
      });
      if (loginRequired(response)) return;
      if (!response.ok) throw await responseError(response);
      if (!response.headers.get('Content-Type')?.startsWith('application/vnd.openxmlformats-officedocument.spreadsheetml.sheet')) {
        throw new Error('No se recibió un archivo Excel válido. Inténtalo de nuevo.');
      }
      const blob = await response.blob();
      if (submittedRevision !== revision || !updateConnection()) return;
      if (form.dataset.checkContext === 'true') {
        // Otra pestaña puede haber cambiado la sesión o el rancho durante la generación.
        const current = await fetch('/panel/sabana/contexto', {
          credentials: 'same-origin', redirect: 'error', cache: 'no-store',
          headers: {Accept: 'application/json'}, signal: controller.signal,
        });
        if (loginRequired(current)) return;
        if (!current.ok) throw await responseError(current);
        let context;
        try { context = await current.json(); }
        catch { throw new Error('No se pudo confirmar el rancho activo. Vuelve a abrir la Sábana.'); }
        if (!context?.context_key || context.context_key !== form.elements.context_key.value) {
          throw new Error('Cambió la sesión o el rancho. Vuelve a abrir la Sábana.');
        }
        if (submittedRevision !== revision || !updateConnection()) return;
      }
      const encodedName = response.headers.get('Content-Disposition')?.match(/filename\*=UTF-8''([^;]+)/)?.[1];
      const filename = encodedName ? decodeURIComponent(encodedName) : 'Sabana.xlsx';
      if (!filename.endsWith('.xlsx') || /[/\\\x00-\x1f]/.test(filename)) throw new Error('No se recibió un nombre de archivo válido.');
      const url = URL.createObjectURL(blob);
      const link = document.createElement('a');
      link.href = url; link.download = filename; link.hidden = true;
      document.body.appendChild(link); link.click(); link.remove();
      // Give the browser time to consume the object URL before releasing it.
      setTimeout(() => URL.revokeObjectURL(url), 1000);
      message.className = 'sabana-notice';
      message.textContent = 'Archivo preparado. Revisa las descargas de tu navegador.';
      message.hidden = false;
    } catch (error) {
      if (error.name !== 'AbortError') showError(error.message || 'Revisa tu conexión e inténtalo de nuevo.');
    } finally {
      busy = false; progress.hidden = true; updateConnection();
    }
  });
  updateConnection();
})();
