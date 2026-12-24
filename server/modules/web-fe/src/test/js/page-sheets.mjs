// The sheets of the website page in the order a browser applies them, for the tests that read them all. A linked sheet
// that takes in others with @import counts as those others, so a rule in one of them is read like any other rule.

// read gives the text of a file of the web folder. css/tokens.css lives in another module and is named, not read.
export function pageSheets(read) {
  const open = (path) => {
    if (path === 'css/tokens.css') return [path];
    const text = read(path).replace(/\/\*[\s\S]*?\*\//g, '');
    if (!/@import/i.test(text)) return [path];
    const rest = text.replace(/@import "[a-z-]+\.css";/g, '').trim();
    if (rest !== '') throw new Error(`${path}: a sheet with imports holds something else: ${rest.slice(0, 60)}`);
    return [...text.matchAll(/@import "([a-z-]+\.css)";/g)].flatMap((match) => open('css/' + match[1]));
  };
  return [...read('index.html').matchAll(/<link rel="stylesheet" href="([^"]+)">/g)].flatMap((match) => open(match[1]));
}
