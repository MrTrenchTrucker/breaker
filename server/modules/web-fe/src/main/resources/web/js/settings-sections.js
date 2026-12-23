// The sections that sit under the settings view, mounted into the settings root in this order:
// the password change section, then the clear my transcriptions section. Each one mounts only
// while a person is signed in.
import { mountPasswordChangeSection } from './password-change-mount.js';
import { mountClearTranscriptions } from './clear-transcriptions-mount.js';

export function mountSettingsSections(root, { session, fetchFn, crypto, onSignedOut, onNotChanged, onChanged, document }) {
  mountPasswordChangeSection(root, { session, fetchFn, crypto, onSignedOut, onNotChanged, onChanged, document });
  mountClearTranscriptions(root, { session, fetchFn, onSignedOut, document });
}
