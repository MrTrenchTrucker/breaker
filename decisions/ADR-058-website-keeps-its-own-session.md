# ADR-058: The website keeps its own signed-in session, with the data key in memory only

**Status:** accepted, amended 2026-12-23
**Date:** 2026-12-10
**Approved by:** the project owner, 2026-12-09

Related: ADR-036 (sign-in from the website hands the login to the app; this ADR adds a second, separate use of the website sign-in), ADR-006 (the web path derives the KEK in the browser), ADR-034 (plain http to the configured server is allowed), ADR-055 (one published port behind a path-routing proxy). Built by #724 and #726 (contributed by @PrompDev).

## Context

ADR-036 decided that signing in on the website hands the login to the app: the key lives on the phone, and the website is only the doorway. The feature list (F15) asks to view, search and copy past transcriptions on the website, which needs the account's data key in the browser. #724 built that: after sign-in the browser tab unlocks the data key and keeps its own session, so the history can be shown without a phone. #726 adds the admin panel on the same session.

The tradeoff, as explained to the project owner: a web page is downloaded again from the server on every visit, so a server that someone has taken over could serve a page that captures the password. That risk already exists for the website sign-in of ADR-036; this decision makes the browser also hold the data key while the tab is open. On the owner's own server, reached over a local network or a VPN, the owner accepts it. The owner then asked whether the website can be signed the way the app is. A browser cannot check a signature on an ordinary web page the way Android checks an APK, so three layers were offered: (1) sign the website files at release and have the installer and the update refuse unsigned or changed files; (2) pin every script in the page by its hash (Subresource Integrity) under the strict Content Security Policy; (3) a browser extension or a signed Isolated Web App.

The owner's words (2026-12-09): "Approved, and can we make the website so that it gets signed just like the app does?" and, on the three layers, "One and two approved, three denied."

## Decision

1. The website keeps its own signed-in session. After sign-in it derives the KEK in the browser (ADR-006's web path), unwraps the data key and holds it **in memory only**: never in localStorage, sessionStorage, IndexedDB or a cookie. The key is wiped on sign-out, on a 401, on page hide and when the tab closes. (Amended 2026-12-23: see the amendment below.)
2. The website session is an ordinary session (ADR-031): it can be listed and ended like any device.
3. The hand-off to the app (ADR-036) stays as it is. Both uses of the website sign-in exist side by side.
4. **Release signing.** Once the release or the installed state names a website key, the website files are signed at release with the owner's key, and the installer and the update refuse website files that are unsigned or that do not match the signed list. Until one is named, install, update and rollback go on without the signature check and say so in one line (ADR-063, point 6). When the release then has neither a manifest nor a signature file, nothing is compared.
5. **Script pinning.** Every script the pages load carries an `integrity` hash (Subresource Integrity) that matches the shipped file, under the strict Content Security Policy. A check fails the build if a script has no hash or the hash does not match.
6. Framing is refused: the website responses carry `frame-ancestors 'none'` in a Content-Security-Policy response header and `X-Frame-Options: DENY` (a CSP in a meta tag cannot set frame-ancestors).
7. Not done: a browser extension or a signed Isolated Web App.

## Reasons

- F15 needs the history on the website, and that needs the data key in the browser.
- Memory only, wiped on every way out, keeps the key off the disk of a shared or lost computer.
- Once a website key is named (point 4), signing at release and refusing changed files means an install or update cannot quietly ship a changed page; script pinning means the page refuses a script that was swapped after the page was written.
- The owner runs Breaker on his own network or a VPN, where the remaining risk is small.

## Consequences

Rules in: the website session with the data key in memory only; the admin panel on that session (every admin route checks admin on the server); release-signed website files with the installer and the update refusing unsigned or changed files; an integrity hash on every script, checked in the build; frame-ancestors 'none' and X-Frame-Options DENY on the website responses.

Rules out: keeping the data key in any browser storage; serving a script without a matching integrity hash; a browser extension or Isolated Web App for verification.

**Trust boundary, named.** Whoever fully controls the **running** server can still change what it serves to the browser, and a changed page can capture the password. Signing and script pinning protect what is installed and updated, not a server that has been taken over while it runs. The network (local network or VPN) and the hardening of the server cover that part.

## Amendment 2026-12-23: a refresh and a closed tab keep the website signed in

**Context.** The owner's words: "If i hit refresh it should stay signed in." and "we have open web UI and I can close all my tabs and open web UI, remember who I am." Under point 1 a refresh signed out, and closing the tab logged the server session out, because the data key lived in memory only. The data key cannot be rebuilt from the session token: it opens only under the key derived from the password, so the browser has to keep the data key, or a key that opens it.

**Decision.**
1. Point 1 is changed. After sign-in the website keeps the session in this browser, not in one tab only. The session token and the data key are stored encrypted under a non-extractable AES-GCM key held in IndexedDB. The key is made at sign-in.
2. On load the page restores the session after the server accepts the token. A token the server refuses is wiped, and the page shows the signed-out home. The stored copy and the key are wiped by Sign out, by a rejected token, by a password change and by a retry of a wipe that failed.
3. The keep applies only when "Keep me signed in" is ticked at sign-in, the browser exposes crypto.subtle with generateKey, encrypt and decrypt (browsers expose it only in a secure context: https, or localhost), and the browser has an IndexedDB factory with an open function. In every other case the data key stays in memory only, as before, and a refresh signs out. Plain http, an unticked box and a browser without a key store all keep memory only.
4. For a kept sign-in, closing a tab does not log the server session out. For a kept sign-in, the session stays live until Sign out or its idle end (ADR-031), and the device list shows it until then. An unkept sign-in (the box unticked, plain http, or a browser that cannot hold the key) logs out at page hide, as before.
5. When the server cannot be reached at restore, the page keeps the session and says it is offline. The first call the server refuses ends the session as it does today.
6. Points 2 to 6 of the Decision stay as they are. After a password change the page logs the current token out once; a logout that fails (offline, or an error) is not retried, the stored copy is wiped anyway, and that server session lives until its idle end (ADR-031).

**Cost.** A page served by a hostile or taken-over server at reload gets the data key and token with no user action, and a stolen data key survives server revocation.

**Limits that remain.** The stored key does not stop a script on the page that can call decrypt, and a disk reader of the browser profile can reach both the stored key and the stored copy. Signing, script pinning, the strict CSP and the trust boundary above are unchanged.

**What the code does, stated plainly.**

- When the server cannot be reached, or answers anything other than a good list or a refusal, the page installs the stored token even though the server may have revoked it; the first server call that is refused ends the session.
- The keep box is unticked by default, so a shared browser keeps nothing unless the person asks. The default is the project leader's call under the owner's delegation.
- Every store operation (opening, reading, writing, deleting, key creation, encrypt and decrypt) and the drop of the whole database is bounded by a timeout of 2000 ms; a timed-out operation counts as a failure, so a hung browser store cannot block Sign out: a hung delete ends as a failed wipe, a hung write falls back to memory only, and a hung read or decrypt answers no stored session; a failed wipe leaves a marker so the next load wipes before it trusts anything.
- A sign-in counts as kept only when its encrypted copy is written to IndexedDB; when the store cannot open or a write fails or times out, the session stays in memory only, is not kept, and the page logs it out at page hide like an unkept sign-in.
- A decrypt that does not settle within the store bound answers no stored session and keeps the stored copy; a decrypt that rejects, or a record that does not parse, wipes it.
- A registration that takes its session hands the keep write to the store; the page redraws when that write answers, so the signed in on this browser line shows for a kept registration.
- A sign-in running in one tab can store its session after another tab has signed out, because each tab orders its own store operations; the next Sign out or the next sign-in replaces it.
- The wipe-pending marker is not cleared by a new store; a sign-in after a failed sign-out is wiped at the next reload (it fails closed).
- A password change ends the session in this tab with a logout of the current token, because the server keeps the presenting session on a password change and ends only the others.

**Rules out (changed).** Keeping the data key or the token unencrypted in any browser storage; keeping the stored copy on plain http; keeping the stored copy when "Keep me signed in" is not ticked.

Known limits, kept for a later change:
- a wipe whose store is hung takes up to two store bounds before it answers;
- restore and wipe touch the store even for a person who never ticked the box, and the first view waits for that;
- the token bytes inside the serialized record are not zero-filled on their own (the data key copy is);
- the page needs crypto.subtle with generateKey, encrypt and decrypt, and an IndexedDB factory with an open function, to keep a sign-in (browsers expose crypto.subtle only in a secure context);
- a failed sign-out is wiped at the next load only while its wipe-pending marker stays in localStorage; if localStorage is cleared, blocked or full, the next load can restore the session token and data key that the failed sign-out left in IndexedDB.
