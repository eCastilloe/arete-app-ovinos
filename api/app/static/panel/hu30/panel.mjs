import { mountBirthForm } from './form.mjs';
import { createLateBirthService } from './late-birth-service.mjs';
import { createPanelTransport } from './panel-transport.mjs';
import { createCorrectionTransport } from './correction-transport.mjs';
import { createCorrectionService } from './correction-service.mjs';

const root = document.querySelector('[data-birth-editor]');
const configNode = root?.querySelector('[data-birth-config]');
if (configNode) {
  const config = JSON.parse(configNode.textContent);
  const options = { ranchId: config.initial.ranchId, birthId: config.initial.id,
    csrf: config.csrf, storageOrigin: config.storageOrigin };
  mountBirthForm(root, config.mode === 'correction'
    ? { correctionService: createCorrectionService(createCorrectionTransport(options)) }
    : { lateBirthService: createLateBirthService(createPanelTransport(options)) });
}
