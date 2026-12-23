// Sign-out across tabs. The page opens one channel per site. A sign-out is announced as one message whose only
// member is type, holding the word signed-out, and each other tab that receives that message signs itself out.
// With no channel the tab works alone. This module has no DOM and no storage: the page supplies the channel factory.
const SIGNED_OUT = 'signed-out';

export function createSessionSync({ factory, name, onSignOut }) {
  let channel = null;
  try {
    channel = typeof factory === 'function' ? factory(name) : null;
    channel.addEventListener('message', (event) => {
      if (isSignedOut(event)) onSignOut();
    });
  } catch {
    channel = null;
  }

  function announce() {
    if (channel === null) return;
    try {
      channel.postMessage({ type: SIGNED_OUT });
    } catch {
      // The sign-out in this tab does not depend on the message reaching another tab.
    }
  }

  function close() {
    if (channel === null) return;
    try {
      channel.close();
    } catch {
      // A channel that refuses to close leaves nothing more to clean up here.
    }
    channel = null;
  }

  return { announce, close };
}

// Only an object whose one own member is type, holding the word signed-out, counts as a sign-out.
function isSignedOut(event) {
  try {
    const data = event.data;
    return data !== null && typeof data === 'object' && Object.keys(data).length === 1
      && Object.hasOwn(data, 'type') && data.type === SIGNED_OUT;
  } catch {
    return false;
  }
}
