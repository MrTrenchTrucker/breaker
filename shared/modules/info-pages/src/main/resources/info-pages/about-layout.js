// The layout of the About page for the website: its parts in order, the buttons, the rows of the setup box, the fixed
// words and the license files. The app's half is AboutLayout.kt; one golden file holds both to the same values. The
// words of the sections are not here, they are in about.txt. The values are described on the card of the module (AGENTS.md).

export const REPO_URL = 'https://github.com/MrTrenchTrucker/breaker';
export const ISSUES_URL = 'https://github.com/MrTrenchTrucker/breaker/issues';

const frozenList = (entries) => Object.freeze(entries.map((entry) => Object.freeze(entry)));

// A part with a sectionId draws that section of about.txt; the two others draw the setup box and the buttons.
export const ABOUT_PARTS = frozenList([
  { id: 'intro', sectionId: 'what' },
  { id: 'privacy', sectionId: 'privacy' },
  { id: 'setup', sectionId: null },
  { id: 'credits', sectionId: 'credits' },
  { id: 'buttons', sectionId: null },
  { id: 'convoy', sectionId: 'convoy' },
]);

// The word of the first paragraph that is a link.
export const INTRO_LINK = Object.freeze({ word: 'MrTrenchTrucker', url: REPO_URL });

// The button without an address opens the license panel in place.
export const ABOUT_BUTTONS = frozenList([
  { id: 'source-code', label: 'Source code on GitHub', url: REPO_URL },
  { id: 'report-problem', label: 'Report a problem', url: ISSUES_URL },
  { id: 'share-and-star', label: 'Share and star on GitHub', url: REPO_URL },
  { id: 'licenses', label: 'Open source licenses', url: null },
]);

export const SETUP_ROWS = frozenList([
  { id: 'app-version', platforms: Object.freeze(['app']) },
  { id: 'server-version', platforms: Object.freeze(['app', 'web']) },
  { id: 'server-address', platforms: Object.freeze(['app', 'web']) },
  { id: 'check-for-updates', platforms: Object.freeze(['app', 'web']) },
  { id: 'install-update', platforms: Object.freeze(['app']) },
]);

export const ABOUT_WORDS = Object.freeze({
  setupTitle: 'Your setup',
  appVersionLabel: 'App version',
  serverVersionLabel: 'Server version',
  serverAddressLabel: 'Server address',
  connected: 'Connected',
  notConnected: 'Not connected',
  checkingConnection: 'Checking the connection...',
  checkForUpdates: 'Check for updates',
  installUpdate: 'Install update',
  licenseUnreadable: 'This license could not be read.',
});

// The title is what a person reads on the row; the file is the path below the folder of the notices. By title after the
// third, and the very long text of the ONNX Runtime notices last, so that nothing stands below it.
export const ABOUT_LICENSES = frozenList([
  { title: 'Breaker: Apache License 2.0', file: 'LICENSE' },
  { title: 'Parakeet TDT 0.6B v3 by NVIDIA: CC BY 4.0', file: 'licenses/parakeet-tdt-0.6b-v3.NOTICE.txt' },
  { title: 'Notices for the parts Breaker uses', file: 'NOTICE' },
  { title: 'Apache Commons Codec', file: 'licenses/commons-codec.NOTICE.txt' },
  { title: 'Apache Commons Compress', file: 'licenses/commons-compress.NOTICE.txt' },
  { title: 'Apache Commons IO', file: 'licenses/commons-io.NOTICE.txt' },
  { title: 'Apache Commons Lang', file: 'licenses/commons-lang.NOTICE.txt' },
  { title: 'Bouncy Castle', file: 'licenses/bouncycastle.LICENSE.md' },
  { title: 'JSON for Modern C++: MIT License', file: 'tools/sherpa-asr/licenses/nlohmann-json.LICENSE.txt' },
  { title: 'kaldi-decoder: Apache License 2.0', file: 'tools/sherpa-asr/licenses/kaldi-decoder.LICENSE.txt' },
  { title: 'kaldi-native-fbank: Apache License 2.0', file: 'tools/sherpa-asr/licenses/kaldi-native-fbank.LICENSE.txt' },
  { title: 'kaldifst: Apache License 2.0', file: 'tools/sherpa-asr/licenses/kaldifst.LICENSE.txt' },
  { title: 'KISS FFT: BSD 3-Clause License', file: 'tools/sherpa-asr/licenses/kissfft.LICENSE.txt' },
  { title: 'noble-ciphers (website): MIT License', file: 'shared/modules/web-libs/noble-ciphers/LICENSE' },
  { title: 'noble-curves (website): MIT License', file: 'shared/modules/web-libs/noble-curves/LICENSE' },
  { title: 'noble-hashes (website): MIT License', file: 'shared/modules/web-libs/noble-hashes/LICENSE' },
  { title: 'ONNX Runtime: MIT License', file: 'tools/sherpa-asr/licenses/onnxruntime.LICENSE.txt' },
  { title: 'OpenFst: Apache License 2.0', file: 'tools/sherpa-asr/licenses/openfst.LICENSE.txt' },
  { title: 'sherpa-onnx: Apache License 2.0', file: 'tools/sherpa-asr/licenses/sherpa-onnx.LICENSE.txt' },
  { title: 'simple-sentencepiece: Apache License 2.0', file: 'tools/sherpa-asr/licenses/simple-sentencepiece.LICENSE.txt' },
  { title: 'SLF4J API', file: 'licenses/slf4j-api.LICENSE.txt' },
  { title: 'SQLite JDBC driver', file: 'licenses/sqlite-jdbc.LICENSE.txt' },
  { title: 'SQLite JDBC driver: Zentus license', file: 'licenses/sqlite-jdbc.LICENSE.zentus.txt' },
  { title: 'ONNX Runtime: third-party notices', file: 'tools/sherpa-asr/licenses/onnxruntime.ThirdPartyNotices.txt' },
]);

// The rows of the setup box that `platform` ('app' or 'web') draws, in order, frozen.
export function setupRows(platform) {
  if (platform !== 'app' && platform !== 'web') throw new TypeError(`about layout: no platform "${platform}"`);
  return Object.freeze(SETUP_ROWS.filter((row) => row.platforms.includes(platform)));
}

// The section of about.txt that the part `partId` draws, or null: the part has none, is unknown, or its section is not there.
export function aboutSection(partId, sections) {
  const part = ABOUT_PARTS.find((one) => one.id === partId);
  if (part === undefined || part.sectionId === null) return null;
  return sections.find((one) => one.id === part.sectionId) ?? null;
}

// Where the link word first stands in `text`, or -1.
export function linkStart(text) {
  if (typeof text !== 'string') throw new TypeError('about layout: the link word is looked for in a text');
  return text.indexOf(INTRO_LINK.word);
}
