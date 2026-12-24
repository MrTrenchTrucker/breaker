// The page How it works: the title, then the sections of the shared source, the ones about the phone app first and then
// the steps of this website. The words are not in this file: the page is given its sections by the load() it is
// handed. A section has a heading when it has a title, its paragraphs, and a moving picture when it names one. Every
// word is written with textContent, and the page needs no session and no storage. The look is in css/how-look.css.

export const HOW_TITLE = 'How it works';
export const HOW_FAILED = 'This page could not be loaded. Reload the website to try again.';
// The size in pixels of every picture, both of the moving file and of its first frame.
export const HOW_PICTURE = Object.freeze({ width: 432, height: 828 });

const PICTURES = 'js/info-pages/pictures/';

function empty(root) {
  while (root.firstChild !== null) root.removeChild(root.firstChild);
}

// The picture of a section. The first frame is a source for people who ask for less motion; the browser chooses again
// when that setting changes, so the open page follows it. Everything is set before the file is asked for: the first
// frame, the size that keeps the place, and the wait until the picture is near. A file that cannot be loaded hides its
// own picture, so no broken picture and no gap stays.
function addPicture(root, document, { picture: name, alt }) {
  const picture = document.createElement('picture');
  const firstFrame = document.createElement('source');
  firstFrame.setAttribute('media', '(prefers-reduced-motion: reduce)');
  firstFrame.setAttribute('srcset', `${PICTURES}${name}.png`);
  picture.appendChild(firstFrame);
  const image = document.createElement('img');
  image.setAttribute('alt', alt);
  image.setAttribute('width', String(HOW_PICTURE.width));
  image.setAttribute('height', String(HOW_PICTURE.height));
  image.setAttribute('loading', 'lazy');
  image.addEventListener('error', () => { picture.hidden = true; });
  image.addEventListener('load', () => { picture.hidden = false; });
  picture.appendChild(image);
  image.setAttribute('src', `${PICTURES}${name}.gif`);
  root.appendChild(picture);
}

// Fills the root with the title, in place of anything in it, and with the rest when load() has answered. ready
// resolves when the sections or the failure line stand, and never rejects. An answer that comes after dispose() or
// after a later mount draws nothing.
export function mountHowPage({ root, document, load }) {
  empty(root);
  const add = (tag, text) => {
    const element = document.createElement(tag);
    element.textContent = text;
    root.appendChild(element);
    return element;
  };
  const title = add('h1', HOW_TITLE);
  // True only while this page is the one in the root.
  const open = () => root.firstChild === title;
  const draw = (sections) => {
    if (!open()) return;
    for (const section of sections) {
      if (section.title !== null) add('h2', section.title);
      for (const paragraph of section.paragraphs) add('p', paragraph);
      if (section.picture !== null) addPicture(root, document, section);
    }
  };
  const failed = () => { if (open()) add('p', HOW_FAILED); };
  const ready = load().then(draw, failed);
  // Empties the root only while this page is the one in it: a later mount keeps its page.
  return { ready, dispose() { if (open()) empty(root); } };
}
