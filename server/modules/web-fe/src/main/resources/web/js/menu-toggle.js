// Menu toggle for the site header: the menu button opens and closes the menu drawer. It touches only the
// button, the navigation and the document it is given; it reads no window and no storage.

export function mountMenu({ button, nav, document, rows = [], onRow }) {
  const OPEN = 'site-nav-open';
  const isOpen = () => nav.classList.contains(OPEN);
  const set = (open) => {
    if (open) nav.classList.add(OPEN);
    else nav.classList.remove(OPEN);
    button.setAttribute('aria-expanded', open ? 'true' : 'false');
    if (open) {
      // Focus moves into the drawer on open, to its first link or button that is not hidden.
      const first = typeof nav.querySelector === 'function' ? nav.querySelector('a:not([hidden]), button:not([hidden])') : null;
      if (first !== null && typeof first.focus === 'function') first.focus();
    } else {
      // Closing returns focus to the button.
      button.focus();
    }
  };
  const open = () => set(true);
  const close = () => set(false);

  button.addEventListener('click', () => set(!isOpen()));
  // A click on a link or a button inside the panel closes it, so the page the link opens is not hidden behind the
  // panel, and a sign out tap does not leave the drawer open.
  nav.addEventListener('click', (event) => {
    const target = event.target;
    if (target && typeof target.closest === 'function' && target.closest('a, button') !== null) close();
  });
  // A tap on the dim closes the drawer, as the app's dim does.
  nav.addEventListener('click', (event) => {
    const target = event.target;
    if (target && target.classList !== undefined && target.classList.contains('nav-dim')) close();
  });
  // While the drawer is open, a tap outside the panel closes it and returns focus to the button.
  // A tap on the button, or on a bar inside it, is the toggle, not a close.
  document.addEventListener('click', (event) => {
    if (!isOpen()) return;
    const target = event.target;
    const onButton = typeof button.contains === 'function' ? button.contains(target) : target === button;
    if (onButton || (target && typeof target.closest === 'function' && target.closest('#site-nav') !== null)) return;
    close();
    button.focus();
  });
  // Escape closes an open panel and returns focus to the button; with the panel closed it does nothing.
  document.addEventListener('keydown', (event) => {
    if (event.key !== 'Escape' || !isOpen()) return;
    close();
    button.focus();
  });
  // The rows that have no page show the app's notice and close the drawer, so the notice is visible.
  for (const row of rows) {
    if (row === null || typeof row.addEventListener !== 'function') continue;
    row.addEventListener('click', () => { close(); if (typeof onRow === 'function') onRow(); });
  }

  return { open, close, isOpen };
}
