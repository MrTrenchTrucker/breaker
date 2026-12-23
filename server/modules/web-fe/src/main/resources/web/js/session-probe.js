// The probe a kept sign-in is checked with. It asks the server for the device list with the token, under the page's own
// timeout, and answers the status and a shape flag. The flag is true only for a 200 whose body is an object holding a
// devices array, the shape the devices view takes. A timeout or a network error throws, and the session reads a throw
// as offline. No DOM, no window and no browser storage.
import { withTimeout } from './fetch-timeout.js';
import { createDevicesNet } from './devices-net.js';

function isObject(value) {
  return value !== null && typeof value === 'object';
}

// Returns the probe. Every request it makes carries the page timeout, through the fetch that is passed in.
export function createSessionProbe({ fetchFn }) {
  const net = createDevicesNet({ baseUrl: '', fetchFn: (url, init) => fetchFn(url, withTimeout(init)) });
  return async (token) => {
    const answer = await net.listDevices(token);
    const shape = answer.status === 200 && isObject(answer.body) && Array.isArray(answer.body.devices);
    return { status: answer.status, shape };
  };
}
