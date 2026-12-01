import { mountBirthForm } from './form.mjs';
import { createLateBirthService } from './late-birth-service.mjs';
import { createPanelTransport } from './panel-transport.mjs';

const root = document.querySelector('[data-birth-editor]');
const configNode = root?.querySelector('[data-birth-config]');
if (configNode) {
  const config = JSON.parse(configNode.textContent);
  const transport = createPanelTransport({
    ranchId: config.initial.ranchId, csrf: config.csrf, storageOrigin: config.storageOrigin,
  });
  mountBirthForm(root, { lateBirthService: createLateBirthService(transport) });
}
