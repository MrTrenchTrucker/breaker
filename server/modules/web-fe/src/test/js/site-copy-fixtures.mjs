// Fixtures for the copy-text tests of the website page. The page builds its copy
// helper from the injected window, document and clipboard, so these fakes carry the
// switches a copy run reads: the secure-context mark, the clipboard API and the
// browser copy command. The document fake also answers getElementById, so the page
// mounts into it, and every element the fallback builds is recorded, so a run that
// leaves a temporary field behind fails the test that drives it.
import { fakeElement } from './site-dom-fixtures.mjs';

// A document fake with an id map, a body, a createElement and, when withCommand is
// true, a copy command that records every call and answers what the test says it
// answers (commandAnswers), false when the answer is not given.
export function copyDocument({ commandAnswers = {}, withCommand = true } = {}) {
  const body = fakeElement('body');
  const commands = [];
  const elements = {};
  const document = {
    body,
    elements,
    commands,
    title: '',
    createElement(tag) {
      return fakeElement(tag);
    },
    getElementById(id) {
      return Object.hasOwn(elements, id) ? elements[id] : null;
    },
  };
  if (withCommand) {
    document.execCommand = (name) => {
      commands.push(name);
      return Object.hasOwn(commandAnswers, name) ? commandAnswers[name] : false;
    };
  }
  return document;
}

// A clipboard fake that records the argument it receives and answers what the test says.
export function clipboardFake({ fails = false } = {}) {
  const written = [];
  return {
    written,
    writeText: async (text) => {
      if (fails) throw new Error('the clipboard refused');
      written.push(text);
    },
  };
}
