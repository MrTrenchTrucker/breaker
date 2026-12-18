// App download view: the DOM part. Everything is built inside the root it is given with document.createElement and
// textContent; manifest text is untrusted and never becomes markup. The link carries the download attribute and
// points only at the same-site /releases/ path download.js accepted.
import { MESSAGES, loadRelease } from './download.js';
import { buildConnectPanel } from './connect-panel.js';

export function mountDownload(root, { net, origin }) {
  const message = document.createElement('p');
  const details = document.createElement('div');
  root.appendChild(message);
  root.appendChild(details);
  root.appendChild(buildConnectPanel(origin));

  function clear() {
    while (details.firstChild !== null) details.removeChild(details.firstChild);
  }

  function line(tag, text, className) {
    const element = document.createElement(tag);
    element.textContent = text;
    if (className) element.className = className;
    details.appendChild(element);
    return element;
  }

  function show(release) {
    clear();
    if (release.kind !== 'release') {
      message.textContent = release.kind === 'none' ? MESSAGES.none : MESSAGES.failed;
      return;
    }
    message.textContent = '';
    line('h3', 'Breaker ' + release.version, 'release-version');
    if (release.notes !== '') line('p', release.notes, 'release-notes');
    if (release.link === null) {
      line('p', MESSAGES.no_link, 'release-no-link');
    } else {
      const link = line('a', 'Get the App', 'button button-primary');
      link.setAttribute('href', release.link);
      link.setAttribute('download', '');
    }
    line('p', MESSAGES.check, 'release-check');
    line('code', release.sha256, 'release-sha');
  }

  let loads = 0;
  async function load() {
    loads += 1;
    const mine = loads;
    message.textContent = MESSAGES.loading;
    const release = await loadRelease(net, origin);
    if (mine === loads) show(release);
    return release;
  }

  return { message, details, load };
}
