// The website's reader of the information pages: it turns the text of how-it-works.txt or about.txt into the sections
// of one platform. The format is on the card of the module (AGENTS.md); the app's reader, InfoPages.kt, follows the
// same rules, and one set of golden files holds both to the same output. It knows nothing of picture files.

const ID = /^[a-z0-9-]{1,40}$/;
const PICTURE = /^[A-Za-z0-9-]+$/;
const PLATFORMS = Object.freeze({ app: ['app'], web: ['web'], 'app web': ['app', 'web'] });
const TITLE_MAX = 80;

function refuse(reason, sectionId) {
  const error = new Error(`info pages: ${reason}` + (sectionId === null ? '' : ` in the section "${sectionId}"`));
  error.reason = reason;
  error.sectionId = sectionId;
  return error;
}

const isEmpty = (line) => /^[ \t]*$/.test(line);

// The value of the header line "<name>: <value>", '' when nothing follows the colon, or null when the line is another.
function header(line, name) {
  if (line === name + ':') return '';
  const start = name + ': ';
  if (line === undefined || !line.startsWith(start)) return null;
  const value = line.slice(start.length);
  return /^[^ \t\r]([\s\S]*[^ \t\r])?$/.test(value) ? value : null;
}

function headersOf(lines, id) {
  const values = ['title', 'platforms', 'picture', 'alt'].map((name, index) => header(lines[index], name));
  const [title, platforms, picture, alt] = values;
  const broken = values.includes(null) || lines[4] !== ''
    || [...title].length > TITLE_MAX || (picture !== '' && !PICTURE.test(picture)) || (picture === '') !== (alt === '');
  if (broken) throw refuse('BAD_HEADER', id);
  return { title, platforms, picture, alt };
}

// The paragraphs of a body: groups of lines with exactly one empty line between two of them.
function paragraphsOf(lines, id) {
  let end = lines.length;
  while (end > 0 && isEmpty(lines[end - 1])) end -= 1;
  const paragraphs = [];
  let held = [];
  for (const line of [...lines.slice(0, end), '']) {
    if (line.startsWith('#!')) throw refuse('BAD_HEADER', id);
    if (!isEmpty(line)) {
      held.push(line);
      continue;
    }
    if (held.length === 0) throw refuse('EMPTY_BODY', id);
    paragraphs.push(held.join(' '));
    held = [];
  }
  return Object.freeze(paragraphs);
}

function sectionOf(id, lines, seen) {
  const { title, platforms, picture, alt } = headersOf(lines, id);
  if (!ID.test(id)) throw refuse('BAD_ID', id);
  if (seen.has(id)) throw refuse('DUPLICATE_ID', id);
  seen.add(id);
  if (!Object.hasOwn(PLATFORMS, platforms)) throw refuse('UNKNOWN_PLATFORM', id);
  const paragraphs = paragraphsOf(lines.slice(5), id);
  const section = Object.freeze({ id, title: title || null, paragraphs, picture: picture || null, alt: alt || null });
  return { section, platforms: PLATFORMS[platforms] };
}

// The sections of the text that `platform` ('app' or 'web') shows, in file order, frozen. Every section is checked,
// also one that the platform does not show. A broken rule throws an Error with `reason` and `sectionId`.
export function parseSections(text, platform) {
  if (platform !== 'app' && platform !== 'web') throw new TypeError(`info pages: no platform "${platform}"`);
  const lines = text.split('\n');
  const start = lines[0].startsWith('#!') ? 1 : 0;
  if (lines[start] === undefined || !lines[start].startsWith('## ')) throw refuse('BAD_HEADER', null);
  const blocks = [];
  for (const line of lines.slice(start)) {
    if (line.startsWith('## ')) blocks.push({ id: line.slice(3), lines: [] });
    else blocks.at(-1).lines.push(line);
  }
  const seen = new Set();
  const read = blocks.map((block) => sectionOf(block.id, block.lines, seen));
  return Object.freeze(read.filter((one) => one.platforms.includes(platform)).map((one) => one.section));
}
