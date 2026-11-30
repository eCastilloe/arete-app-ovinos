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
        headers: {Accept: 'application/json'}, signal: controller.signal,
      });
      if (!response.ok) {
        const payload = response.headers.get('Content-Type')?.includes('application/json') ? await response.json() : null;
        throw new Error(payload?.message || 'No se pudo generar el archivo. Inténtalo de nuevo.');
      }
      if (!response.headers.get('Content-Type')?.startsWith('application/vnd.openxmlformats-officedocument.spreadsheetml.sheet')) {
        throw new Error('No se recibió un archivo Excel válido. Inténtalo de nuevo.');
      }
      const blob = await response.blob();
      if (submittedRevision !== revision || !updateConnection()) return;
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
