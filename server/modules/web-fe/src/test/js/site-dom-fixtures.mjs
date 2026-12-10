// Fakes for the website page tests: a plain element and a document that builds them. Every textContent write is
// recorded and the markup setters throw, so code that writes markup fails the test that drives it. This file is a
// helper, not a test file.

export function fakeElement(tag, id = null) {
  const element = {
    tag,
    id,
    children: [],
    listeners: [],
    writes: [],
    attributes: {},
    text: '',
    value: '',
    className: '',
    disabled: false,
    hidden: false,
    parent: null,
  };
  Object.defineProperty(element, 'textContent', {
    enumerable: true,
    get() { return element.text; },
    set(next) {
      element.writes.push(next);
      element.text = String(next);
      element.children.length = 0;
    },
  });
  Object.defineProperty(element, 'innerHTML', { get: () => '', set: () => { throw new Error('innerHTML was set'); } });
  Object.defineProperty(element, 'outerHTML', { get: () => '', set: () => { throw new Error('outerHTML was set'); } });
  element.insertAdjacentHTML = () => { throw new Error('insertAdjacentHTML was called'); };
  element.setAttribute = (name, value) => {
    if (/^on/i.test(name)) throw new Error('an event attribute was set');
    element.attributes[name] = String(value);
  };
  element.getAttribute = (name) => (Object.hasOwn(element.attributes, name) ? element.attributes[name] : null);
  element.removeAttribute = (name) => { delete element.attributes[name]; };
  element.appendChild = (child) => { element.children.push(child); child.parent = element; return child; };
  Object.defineProperty(element, 'firstChild', { get() { return element.children[0] ?? null; } });
  element.removeChild = (child) => {
    const index = element.children.indexOf(child);
    if (index >= 0) element.children.splice(index, 1);
    return child;
  };
  element.addEventListener = (type, fn) => { element.listeners.push({ type, fn }); };
  element.fire = async (type, event = {}) => {
    const full = { preventDefault() { full.prevented = true; }, prevented: false, ...event };
    for (const listener of element.listeners) {
      if (listener.type === type) await listener.fn(full);
    }
    return full;
  };
  element.click = () => element.fire('click');
  element.focus = () => { element.focused = true; };
  return element;
}

// Every element under a root, depth first, the root included.
export function walk(root) {
  const out = [root];
  for (const child of root.children) out.push(...walk(child));
  return out;
}

// The joined text of every element under a root.
export function allText(root) {
  return walk(root).map((element) => element.text).filter((text) => text !== '').join('\n');
}

// A document whose getElementById answers the elements made for the given ids, and whose createElement makes fakes.
export function fakeDocument(ids = []) {
  const elements = {};
  for (const id of ids) elements[id] = fakeElement('div', id);
  return {
    elements,
    title: '',
    createElement: (tag) => fakeElement(tag),
    getElementById: (id) => (Object.hasOwn(elements, id) ? elements[id] : null),
  };
}
