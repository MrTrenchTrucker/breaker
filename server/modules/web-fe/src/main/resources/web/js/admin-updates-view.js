/**
 * admin-updates-view.js
 * View module for the app-updates admin card.
 * One button with the label from UPDATES_TEXTS, disabled while busy, answer drawn with createElement + textContent only.
 * Notes in a pre element. No forbidden tokens, no storage, no id lookups.
 */

import { UPDATES_TEXTS } from './admin-updates.js';
import { createAdminUpdates } from './admin-updates.js';

export function mountAdminUpdates(root, { net, onSignedOut }) {
  const heading = document.createElement('h2');
  heading.textContent = UPDATES_TEXTS.heading;
  heading.className = 'admin-section-title';
  root.appendChild(heading);

  const button = document.createElement('button');
  button.textContent = UPDATES_TEXTS.button;
  button.className = 'button-primary';
  root.appendChild(button);

  const messageEl = document.createElement('div');
  messageEl.className = 'admin-status';
  root.appendChild(messageEl);

  const render = {
    showBusy() {
      messageEl.textContent = '';
      const busyDiv = document.createElement('div');
      busyDiv.textContent = UPDATES_TEXTS.busy;
      messageEl.appendChild(busyDiv);
      button.disabled = true;
    },
    showMessage(text) {
      messageEl.textContent = '';
      const msgDiv = document.createElement('div');
      msgDiv.textContent = text;
      messageEl.appendChild(msgDiv);
      button.disabled = false;
    },
    showResult(versionLine, notes) {
      messageEl.textContent = '';
      const versionDiv = document.createElement('div');
      versionDiv.textContent = versionLine;
      messageEl.appendChild(versionDiv);

      if (notes.length > 0) {
        const notesDiv = document.createElement('div');
        notesDiv.className = 'admin-row admin-row-notes';
        const notesLabel = document.createElement('span');
        notesLabel.className = 'admin-row-label';
        notesLabel.textContent = UPDATES_TEXTS.result_notes;
        notesDiv.appendChild(notesLabel);
        const pre = document.createElement('pre');
        pre.className = 'admin-notes';
        pre.textContent = notes;
        notesDiv.appendChild(pre);
        messageEl.appendChild(notesDiv);
      }
      button.disabled = false;
    },
  };

  const logic = createAdminUpdates({ net, render });

  button.addEventListener('click', async () => {
    await logic.check();
  });

  return { render, logic };
}
