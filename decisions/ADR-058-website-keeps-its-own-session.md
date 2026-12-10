# ADR-058: The website keeps its own signed-in session, with the data key in memory only

**Status:** accepted
**Date:** 2026-12-10
**Approved by:** the project owner, 2026-12-09

Related: ADR-036 (sign-in from the website hands the login to the app; this ADR adds a second, separate use of the website sign-in), ADR-006 (the web path derives the KEK in the browser), ADR-034 (plain http to the configured server is allowed), ADR-055 (one published port behind a path-routing proxy). Built by #724 and #726 (contributed by @PrompDev).

## Context

ADR-036 decided that signing in on the website hands the login to the app: the key lives on the phone, and the website is only the doorway. The feature list (F15) asks to view, search and copy past transcriptions on the website, which needs the account's data key in the browser. #724 built that: after sign-in the browser tab unlocks the data key and keeps its own session, so the history can be shown without a phone. #726 adds the admin panel on the same session.

The tradeoff, as explained to the project owner: a web page is downloaded again from the server on every visit, so a server that someone has taken over could serve a page that captures the password. That risk already exists for the website sign-in of ADR-036; this decision makes the browser also hold the data key while the tab is open. On the owner's own server, reached over a local network or a VPN, the owner accepts it. The owner then asked whether the website can be signed the way the app is. A browser cannot check a signature on an ordinary web page the way Android checks an APK, so three layers were offered: (1) sign the website files at release and have the installer and the update refuse unsigned or changed files; (2) pin every script in the page by its hash (Subresource Integrity) under the strict Content Security Policy; (3) a browser extension or a signed Isolated Web App.

The owner's words (2026-12-09): "Approved, and can we make the website so that it gets signed just like the app does?" and, on the three layers, "One and two approved, three denied."

## Decision

1. The website keeps its own signed-in session. After sign-in it derives the KEK in the browser (ADR-006's web path), unwraps the data key and holds it **in memory only**: never in localStorage, sessionStorage, IndexedDB or a cookie. The key is wiped on sign-out, on a 401, on page hide and when the tab closes.
2. The website session is an ordinary session (ADR-031): it can be listed and ended like any device.
3. The hand-off to the app (ADR-036) stays as it is. Both uses of the website sign-in exist side by side.
4. **Release signing.** The website files are signed at release with the owner's key. The installer and the update refuse website files that are unsigned or that do not match the signed list.
5. **Script pinning.** Every script the pages load carries an `integrity` hash (Subresource Integrity) that matches the shipped file, under the strict Content Security Policy. A check fails the build if a script has no hash or the hash does not match.
6. Framing is refused: the website responses carry `frame-ancestors 'none'` in a Content-Security-Policy response header and `X-Frame-Options: DENY` (a CSP in a meta tag cannot set frame-ancestors).
7. Not done: a browser extension or a signed Isolated Web App.

## Reasons

- F15 needs the history on the website, and that needs the data key in the browser.
- Memory only, wiped on every way out, keeps the key off the disk of a shared or lost computer.
- Signing at release and refusing changed files means an install or update cannot quietly ship a changed page; script pinning means the page refuses a script that was swapped after the page was written.
- The owner runs Breaker on his own network or a VPN, where the remaining risk is small.

## Consequences

Rules in: the website session with the data key in memory only; the admin panel on that session (every admin route checks admin on the server); release-signed website files with the installer and the update refusing unsigned or changed files; an integrity hash on every script, checked in the build; frame-ancestors 'none' and X-Frame-Options DENY on the website responses.

Rules out: keeping the data key in any browser storage; serving a script without a matching integrity hash; a browser extension or Isolated Web App for verification.

**Trust boundary, named.** Whoever fully controls the **running** server can still change what it serves to the browser, and a changed page can capture the password. Signing and script pinning protect what is installed and updated, not a server that has been taken over while it runs. The network (local network or VPN) and the hardening of the server cover that part.
