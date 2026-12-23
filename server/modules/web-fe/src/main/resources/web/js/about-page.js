// The page About: its title, what Breaker does and the licence, the app's About page in the website's words. The model
// notice, the version and the update rows of the app belong to the phone and have no place here. The page is built with
// createElement and textContent in the root it is given; it needs no network, no session and no storage.

export const ABOUT_TEXTS = Object.freeze({
  title: 'About',
  line: 'Breaker turns your voice into text on this website.',
  licence: 'Open source under the Apache License 2.0.',
});

function clear(root) {
  while (root.firstChild !== null) root.removeChild(root.firstChild);
}

// Fills the root with the page, in place of anything in it. dispose() empties the root as long as it holds this page,
// so a late dispose leaves the page of a later mount alone.
export function mountAboutPage({ root, document }) {
  function line(tag, text, className) {
    const element = document.createElement(tag);
    element.className = className;
    element.textContent = text;
    root.appendChild(element);
    return element;
  }

  clear(root);
  const title = line('h1', ABOUT_TEXTS.title, 'about-title');
  line('p', ABOUT_TEXTS.line, 'about-line');
  line('p', ABOUT_TEXTS.licence, 'about-licence');

  return {
    dispose() {
      if (root.firstChild === title) clear(root);
    },
  };
}
