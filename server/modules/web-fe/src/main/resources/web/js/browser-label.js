// Coarse browser label: browser family + OS family, max 40 chars, no version, never raw user agent.
export function getCoarseBrowserLabel() {
  // Guard against missing navigator (Node.js environment)
  if (typeof navigator === 'undefined' || !navigator.userAgent) {
    return 'Unknown browser on Unknown OS';
  }

  const ua = navigator.userAgent;

  // Browser family detection (check in order: Edge, Chrome, Firefox, Safari, others)
  let browser = 'Unknown browser';
  if (ua.includes('Edg/') || ua.includes('Edge/')) {
    browser = 'Edge';
  } else if (ua.includes('Chrome/') && !ua.includes('Edg/') && !ua.includes('Edge/')) {
    browser = 'Chrome';
  } else if (ua.includes('Firefox/')) {
    browser = 'Firefox';
  } else if (ua.includes('Safari/') && !ua.includes('Chrome/')) {
    browser = 'Safari';
  }

  // OS family detection
  let os = 'Unknown OS';
  if (ua.includes('Windows')) {
    os = 'Windows';
  } else if (ua.includes('Mac OS') || ua.includes('Macintosh')) {
    os = 'macOS';
  } else if (ua.includes('Linux') && !ua.includes('Android')) {
    os = 'Linux';
  } else if (ua.includes('Android')) {
    os = 'Android';
  } else if (ua.includes('iOS') || ua.includes('iPhone') || ua.includes('iPad')) {
    os = 'iOS';
  }

  // Build label: "Browser on OS", max 40 chars
  const label = `${browser} on ${os}`;
  return label.length > 40 ? label.slice(0, 37) + '...' : label;
}
