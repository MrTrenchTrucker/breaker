// The page How it works: the title, the sections that show the phone app, each with a moving picture, then the steps
// of this website. The sentences follow the app's own words for its buttons and rows; the steps are the app's sentences
// where they are true of the website, and the website's own way in plain words where they are not. Every word is written
// with textContent, and the page needs no session, no storage and no call to the server but the browser's own load of
// the pictures. The look is in css/how-look.css.

export const HOW_TITLE = 'How it works';
export const HOW_PICTURE_NOTE = 'The pictures show the Breaker app on a phone.';
export const HOW_STEPS_NOTE = 'The next steps are for this website.';

// One row for each section: the name of its two files under img/ (the moving one ends in .gif, its first frame in .png),
// the width and height of both files in pixels, what the picture shows, the heading, the text and the parts below it. A
// height is changed here and nowhere else. The page is whole without the files.
const section = (name, width, height, alt, heading, text, parts = []) => Object.freeze({ name, width, height, alt, heading, text, parts: Object.freeze(parts) });
const part = (heading, text) => Object.freeze({ heading, text });

export const HOW_SECTIONS = Object.freeze([
  section('hiw-00a-install', 432, 828, 'The app is downloaded from the website on the phone and installed.',
    'Get the app', 'To download the app from your own server, open Get the App in the menu of this website. Android will ask you to allow installs from your browser the first time.'),
  // The parts are the headings and reasons of the app's own page How it works, word for word.
  section('hiw-00b-permissions', 432, 828, 'The app asks for its permissions one after the other, and each one is allowed.',
    'Permissions', 'Breaker needs a few things from your phone first. Only the microphone is needed to switch Breaker on.', [
      part('Microphone', 'Breaker needs the microphone to hear you. It records only when you start it. If Android stops asking, allow it in the app info.'),
      part('Display over other apps', 'Breaker puts a small tile on your screen. You tap the tile to start. Android calls this "Display over other apps".'),
      part('Notifications (optional)', 'When notices are allowed, Breaker shows one while it is on. You can skip this step.'),
      part('Accessibility access', 'This lets Breaker put your words into the field you are typing in.'),
    ]),
  section('hiw-01-home', 432, 828, 'The start page of the app with its switch, the microphone and the last transcript.',
    'The start page', 'The start page shows whether Breaker is on, the microphone and your last transcript. The menu leads to History, Settings, How it works and About.'),
  section('hiw-02-talk', 432, 828, 'A tap on the microphone starts a recording, and the spoken words show up as text.',
    'Talk and get your text', 'Tap the microphone and talk, then tap it again when you are done. Your words go straight to the clipboard.'),
  section('hiw-03-history', 432, 828, 'The menu opens History, a list of texts with Copy and Delete under each one.',
    'History', 'On the phone, History shows what you dictated. Copy takes a text to the clipboard, and Delete removes it.'),
  section('hiw-04-appearance', 432, 828, 'The Appearance setting changes the app between System, Light and Dark.',
    'Appearance', 'In Settings you choose System, Light or Dark. System matches your phone\'s light or dark setting.'),
  section('hiw-05-where', 432, 828, 'The setting for where speech turns into text, with Automatic, Phone and Server.',
    'Where speech turns into text', 'In Settings you choose Automatic, Phone or Server. Automatic uses the server when it answers, and the phone when it does not.'),
  section('hiw-06-wake', 432, 828, 'The settings for Wake gesture, Voice control and Sensitivity.',
    'Wake gesture and voice control', 'With Wake gesture you shake the phone to bring the tile back. With Voice control on, Breaker listens for "Breaker Breaker", and a higher Sensitivity hears the phrases more often.'),
  section('hiw-07-model', 432, 828, 'The settings with the speech models and the server address, then the sign-in page of the website.',
    'Speech model and server address', 'Under Speech model you download a model, or change to another one with Use this one. Under Server address you add the address of your own server.'),
  section('hiw-08-training', 432, 828, 'The Train your voice page, where a phrase is recorded.',
    'Train your voice', 'Record "Breaker Breaker" and "And I\'m Gone" in your own voice so Breaker hears you better. Sign in and set a server address first.'),
  section('hiw-09-tile', 432, 828, 'The small Breaker tile floats over a chat with AI Agent, and the spoken words go into the message field.',
    'The floating tile', 'Breaker puts a small tile on your screen, over the app you are using. You tap the tile to start.'),
  section('hiw-10-move-tile', 432, 828, 'The tile is dragged to another place, then onto the box near the bottom of the screen.',
    'Move or remove the tile', 'Drag the tile to the place you want, and it stays there. To remove it, drag it onto the box near the bottom of the screen.'),
]);

export const HOW_PARTS = Object.freeze([
  part('Microphone', 'Breaker needs the microphone to hear you. It records only when you start it. If your browser blocks the microphone, allow it in the browser settings.'),
  part('Tap to talk', 'Log in and open Home. Tap the microphone to start. Tap the check mark when you are done, or the cross to cancel.'),
  part('Your words', 'Your words show up on Home, ready to copy. They are not saved in History, so copy them before you close the page.'),
  part('On your phone', 'The Breaker app can put your words into the field you are typing in. To install it, open Get the App in the menu.'),
]);

function empty(root) {
  while (root.firstChild !== null) root.removeChild(root.firstChild);
}

// The picture of a section. The first frame is a source for people who ask for less motion; the browser chooses again
// when that setting changes, so the open page follows it. Everything is set before the file is asked for: the first
// frame, the size that keeps the place, and the wait until the picture is near. A file that cannot be loaded hides its
// own picture, so no broken picture and no gap stays.
function addPicture(root, document, { name, width, height, alt }) {
  const picture = document.createElement('picture');
  const firstFrame = document.createElement('source');
  firstFrame.setAttribute('media', '(prefers-reduced-motion: reduce)');
  firstFrame.setAttribute('srcset', `img/${name}.png`);
  picture.appendChild(firstFrame);
  const image = document.createElement('img');
  image.setAttribute('alt', alt);
  image.setAttribute('width', String(width));
  image.setAttribute('height', String(height));
  image.setAttribute('loading', 'lazy');
  image.addEventListener('error', () => { picture.hidden = true; });
  image.addEventListener('load', () => { picture.hidden = false; });
  picture.appendChild(image);
  image.setAttribute('src', `img/${name}.gif`);
  root.appendChild(picture);
}

// Fills the root with the page and takes out whatever it held, so a second mount never shows the page twice.
export function mountHowPage({ root, document }) {
  empty(root);
  const add = (tag, text) => {
    const element = document.createElement(tag);
    element.textContent = text;
    root.appendChild(element);
    return element;
  };
  const addPair = (rank, { heading, text }) => {
    add(rank, heading);
    add('p', text);
  };
  const title = add('h1', HOW_TITLE);
  add('p', HOW_PICTURE_NOTE);
  for (const row of HOW_SECTIONS) {
    addPair('h2', row);
    for (const one of row.parts) addPair('h3', one);
    addPicture(root, document, row);
  }
  add('p', HOW_STEPS_NOTE);
  for (const step of HOW_PARTS) addPair('h2', step);
  // Empties the root only while this page is the one in it: a later mount keeps its page.
  return { dispose() { if (root.firstChild === title) empty(root); } };
}
