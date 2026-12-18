// Menu toggle for the site header: the menu button opens and closes the main links panel. It touches only the
// button, the navigation and the document it is given; it reads no window and no storage.

export function mountMenu({ button, nav, document }) {
  const OPEN = 'site-nav-open';
  const isOpen = () => nav.classList.contains(OPEN);
  const set = (open) => {
    if (open) nav.classList.add(OPEN);
    else nav.classList.remove(OPEN);
    button.setAttribute('aria-expanded', open ? 'true' : 'false');
  };
  const open = () => set(true);
  const close = () => set(false);

  button.addEventListener('click', () => set(!isOpen()));
  // A click on a link inside the panel closes it, so the page the link opens is not hidden behind the panel.
  nav.addEventListener('click', (event) => {
    const target = event.target;
    if (target && typeof target.closest === 'function' && target.closest('a') !== null) close();
  });
  // Escape closes an open panel and returns focus to the button; with the panel closed it does nothing.
  document.addEventListener('keydown', (event) => {
    if (event.key !== 'Escape' || !isOpen()) return;
    close();
    button.focus();
  });

  return { open, close, isOpen };
}
