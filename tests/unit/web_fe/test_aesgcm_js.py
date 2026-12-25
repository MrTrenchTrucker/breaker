"""Node runner test for web FE AES-GCM JavaScript tests.

- Runs `node --version`, prints it, parses major AND minor
- FAILS (never skips) if node absent or older than 20.19.0
- Runs the web-fe node tests through tools/assemble_weblibs_test_tree.py, which assembles a temp tree with the
  build-output layout (the vendored libraries live in shared/modules/web-libs) and runs `node --test` on the
  named *.test.mjs files there
- Fails unless run reports exactly N tests passed and 0 failed (N pinned)
- Stub proofs: stub node in temp dir printing v20.18.0 -> runner fails;
  stub printing v18.0.0 -> runner fails; stub printing v20.19.0 -> passes;
  missing node (empty PATH folder) -> fails
"""

import glob
import os
import re
import subprocess
import sys
import tempfile
import unittest


ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))

NODE_VERSION_RE = re.compile(r"^v(\d+)\.(\d+)")
NODE_MIN_MAJOR = 20
NODE_MIN_MINOR = 19
# The count of the whole src/test/js suite, pinned so a dropped test file is caught.
# 449 = 319 base (258 + 6 devices-net + 33 devices flow + 22 devices view) + 34 signin-kdf + 9 signin-crypto + 8 noble-curves-served + 9 signin-box + 12 signin-box-aad + 20 signin-seal + 9 signin-e2e + 25 pending-sealed flow + 4 pending-sealed-net.
# 484 = 450 base + 6 status-net + 28 status-banner.
# 475 = 484 - 9 (the tests of the locked wait, removed with the Retry-After read).
# 637 = 475 + 35 users + 54 tokens + 33 store + 40 settings (measured on the
# assembled whole set, not computed from the file counts).
# 675 = 637 + 16 bootstrap-crypto + 22 bootstrap-net (measured on the
# assembled whole set, not computed from the file counts).
# 683 = 675 + 2 bootstrap-crypto + 6 bootstrap-net (the sendback pins,
# measured on the assembled whole set).
# 706 = 683 + 2 new signin-flow bootstrap tests + 21 signin-net postKeys tests
# 691 = 706 - 21 duplicated signin-net postKeys tests (one implementation, tested in bootstrap-net.test.mjs)
# + 3 non-object member cases there + 1 page wiring test + 2 undecodable-wrapped-key refusal cases
# (measured on the assembled whole set).
# 710 = 691 + 19 unseal.test.mjs tests (measured on the assembled whole set).
# 806 = 710 + 96 new registration tests across register-policy.test.mjs,
# register.test.mjs, register-net.test.mjs and register-view.test.mjs
# (measured on the assembled whole set).
# 807 = 806 + 1 register wipe-ordering test (a valid kek must be zeroed when the verifier
# from derive is malformed).
# 814 = 807 + 7 register follow-up tests: the login 503 sentence, the pre-derive username
# pattern (two cases) and install-code shape, the view form with a live status line, the
# autocomplete hints, Enter submission, and keeping the install code on a failure
# (measured on the assembled whole set).
# 921 = 920 + 1 test pinning the leap-year century rule (2000-02-29 accepted, 2100-02-29 refused)
# (measured on the assembled whole set).
# 940 = 921 + 19 signin-conversion.test.mjs tests that drive the injected conversion and the
# page wiring (measured on the assembled whole set).
# 941 = 940 + 1 whole-flow page e2e test in signin-e2e.test.mjs: the real page mounted with the
# real facade, real crypto, fake network/history (measured on the assembled whole set).
# 943 = 941 + 2 page-level stages in signin-e2e.test.mjs: the keyless bootstrap through the real
# page (POST /v1/auth/keys) and the tampered-wrapped-DEK refusal through the real page
# (measured on the assembled whole set).
# 950 = 943 + 2 (signin-flow: a stored account at key_version 0 is refused, keyless 0 still
# bootstraps) + 3 (register: the bootstrap dek and box private key are zeroed after a finished
# run, a thrown upload and an early return) + 2 (bootstrap-crypto: the raw drawn buffers are zero
# after a bootstrap and after a shape refusal).
# 1000 = 950 + 48 (transcriptions/conversion-encrypt: a valid local, server and reordered body
# reads as before; the hole {"text":"x"} and 19 refused plaintext shapes become the fixed
# unreadable row) + 2 (transcriptions-view: a delete re-applies the typed term, and a delete that
# signs out does not).
# 1002 = 1000 + 2 (register-view: each box has a visible label tied by for and id; a left-out
# install code field leaves out its label too).
# 1083 = 1002 + 14 login-steps + 22 web-session + 7 web-router + 11 download + 7 download-view
# + 20 site-page (the website page, with its register wiring; PR #724).
# 1102 = 1083 + 11 admin-panel + 2 web-router admin + 6 site-page admin (the admin view on the
# website page; PR #726).
# 1105 = 1102 + 2 admin-users-view (the grant and remove admin confirms name their
# target and send nothing before use) + 1 net admin-tokens-view (the no-confirm-step
# revoke test is replaced by the revoke confirm naming the token and the cancel test;
# measured on the assembled whole set).
# 1107 = 1105 + 2 admin-panel (a 401 in the users view and a 401 in the settings view
# drop the session through the panel hand-over; measured on the assembled whole set).
# 1108 = 1107 + 1 site-page (a status answer that lands after sign-out does not refill the
# status memory; measured on the assembled whole set).
# 1109 = 1108 + 1 site-page (a status answer from the previous session does not refill the
# memory after sign-out and sign-in again; measured on the assembled whole set).
# 1110 = 1109 + 1 site-page (a back-forward-cache restore re-reads the session and shows no
# stale signed-in view; measured on the assembled whole set).
# 1113 = 1110 + 3 tests of sealed-copy-vector.test.mjs.
# 1212 = 1113 + 99 (the complete-reset page tests: reset-net 43, reset-view 16, reset 40;
# measured on the assembled whole set).
# 1213 = 1212 + 1 site-page (a finished reset shows the sign-in sentence on the home status line;
# measured on the assembled whole set).
# 1237 = 1213 + 24 (the admin git-tag line tests: admin-health-net 6, admin-health-view 5,
# admin-health 13; measured on the assembled whole set).
# 1267 = 1237 + 30 (the devices rename tests: devices-net, devices and devices-view;
# measured on the assembled whole set).
# 1276 = 1267 + 9 (the devices rename surrogate-table tests; measured on the assembled whole set).
# 1344 = 1276 + 68 (the transcription-service admin screen tests: admin-service-net 9, admin-service 40,
# admin-service-view 18, admin-panel 1; measured on the assembled whole set).
# 1348 = 1344 + 4 (the admin-service save-413, load-413, unused-state and own-card heading tests; measured on the assembled whole set).
# 1373 = 1348 + 25 (the web settings page: settings 13, settings-view 8, web-router 1, site-page 3; measured on the assembled whole set).
# 1423 = 1373 + 50: admin-updates-net.test.mjs 7, admin-updates-view.test.mjs 29, admin-updates.test.mjs 12, admin-panel-updates.test.mjs 2 (new files measured on the assembled whole set).
# 1427 = 1423 + 4: admin-updates-dom.test.mjs 4 (new file measured on the assembled whole set).
# 1428 = 1427 + 1: transcriptions 1 (the delete-all surface is exactly the three calls); measured on the assembled whole set.
# 1429 = 1428 + 1: web-router 1 (hashFor round trip); measured on the assembled whole set.
# 1430 = 1429 + 1: admin-tokens 1 (no status message carries a token); measured on the assembled whole set.
# 1438 = 1430 + 8: signin-kdf 1, signin-seal 7 (module tests beside the oracle tests); measured on the assembled whole set.
# 1439 = 1438 + 1: admin-service-view 1 (the one help line of the transcription service view; measured on the assembled whole set).
# 1862: the node test runner total with the devices-view button variant class tests (7 added); measured on the assembled whole set.
# 1872 = 1862 + 10: site-page 7, web-router 3 (admin wrapper inside settings, status refresh and memory hand-off, router alias); measured on the assembled whole set.
# 1897 = 1872 + 25: admin-users-net 6 (listUsers full list, empty list, route failure, 401, 403, network), admin-users 10 (listUsers full list, empty list, malformed, 401, 403, 503, network, no token, unknown, truncated), admin-users-view 9 (L1-L8 loading/empty/errors, L3b truncated) — measured on the assembled whole set.
# 1919 = 1897 + 22: admin-service-panel 31 (10 before), admin-service-view 2 (1 before): the transcription service form and its panel wiring; measured on the assembled whole set.
# 1929 = 1919 + 10: signin-css 4, signin-html 4 (the sign-in page links, submit classes and no header), site-page-home-look 2 (the register card submit class); measured on the assembled whole set.
# 1934 = 1929 + 5: admin-service-panel 5 (the Enabled switch replaces the checkbox, the key is in no value, attribute or text after a GET echo or after Test, Save sends enabled false on an empty row and true after a GET); measured on the assembled whole set.
# 1951 = 1934 + 17: history-look 8, settings-look 3, look-rules 5, download-look 1 (the look classes of the History, Settings and Get the app views and their rules); measured on the assembled whole set.
# 1961 = 1951 + 10: admin-look 10 (the look classes of the admin cards: users, agent tokens, store, app updates, transcription service and settings switches, the anchored rule test and the colour test); measured on the assembled whole set.
# 1963 = 1961 + 2: admin-settings-view 1 (the Unknown word of a row before its first answer), admin-look 1 (a click on the Enabled switch flips its state); measured on the assembled whole set.
# 1972 = 1963 + 9 (the mic-wav.test.mjs tests: the WAV header, the fmt chunk, the little-endian sample bytes, the empty take, the refusals and the module purity; measured on the assembled whole set).
# 1977 = 1972 + 5: look-rules 5 (the header logo height, the hero logo width, the hero logo colour switch, the hero logo position and the hero logo images); measured on the assembled whole set.
# 1978 = 1977 + 1: look-rules 1 (the Home hero card holds exactly one heading); measured on the assembled whole set.
# 1979 = 1978 + 1: register-view 1 (the register submit is built with the button and button-primary classes); measured on the assembled whole set.
# 2001 = 1979 + 22: mic-capture 22 (the capture module, its worklet and the release of the stream tracks); measured on the assembled whole set.
# 2005 = 2001 + 4: mic-capture 4 (the silent sink on the worklet path and on the fallback path, its release on stop, a context without a gain node); measured on the assembled whole set.
# 2007 = 2005 + 2: controls-hover 2 (the outline and the danger hover rules); measured on the assembled whole set.
# 2037 = 2007 + 30: transcriptions-upload 30 (the upload and poll net: the multipart file part and the Authorization header on both calls, the fixed outcome per upload status, the Retry-After seconds read, the queued, failed and done poll answers with the expired and bad-format answers, the refusal when there is no session, the plain-function injection and the frozen outcomes; measured on the assembled whole set).
# 2044 = 2037 + 7: own-account admin buttons 7 (the own name disables the three buttons and shows the one line, the other names do not, the name is passed through the admin panel and the site page); measured on the assembled whole set.
# 2048 = 2044 + 4: agent-token create message 4 (an empty or blank name or owner shows its own one sentence and sends nothing, the name before the owner); measured on the assembled whole set.
# 2050 = 2048 + 2: transcriptions-upload 2 (an upload answered 200 or 201 with a queued job id answers FAILED); measured on the assembled whole set.
# 2076 = 2050 + 26: mic-flow 26 (the flow states, the plain-http refusal, the no-token refusal, the upload and poll retries, the five-minute cap, cancel and the frozen answers); measured on the assembled whole set.
# 2079 = 2076 + 3: mic-flow 3 (a cancel while the permission prompt is open stops the capture that starts afterwards, a second start while it is open starts no second capture, and a take after a cancelled take starts a new capture); measured on the assembled whole set.
# 2081 = 2079 + 2: web look pass row A-D 2 (the service test answer stays on the line, a 401 or 403 on the test shows the test-failed sentence); measured on the assembled whole set.
# 2092 = 2081 + 11: site-page-copy 9 (the secure clipboard path, the plain http fallback and its temporary readonly field, the page without the secure mark, the field removed when a command is refused or throws, and the page with neither clipboard nor command) and transcriptions-view-copy 2 (the copied notice with the disabled button and the copy-failed notice); measured on the assembled whole set.
# 2100 = 2092 + 8: site-setup 6 (the home sign-in area contains no setup fields, the login card contains the first-time setup link, the setup screen contains the register root under its own heading, every register field id sits inside the setup screen, the app hand-off sign-in page contains no setup fields, and the router opens the setup screen for signed-out and signed-in visitors) and site-page 2 (the setup fragment opens the setup screen and mounts the register form into its root, and leaving the setup screen clears the register form); measured on the assembled whole set.
# 2115 = 2100 + 15: mic-view 11 (the Home microphone card view: the idle look, the recording and sending states, the result with its Copy button, the error and refusal sentences, the textContent-only text, the card hidden without a session, the pending-start double tap and the prompt cancel), site-page 1 (the mic card mounts on home for a signed-in session and not for a signed-out one), mic-flow 3 (the poll delay literal, the sixty-second wait cap and the frozen detail); measured on the assembled whole set.
# 2122 = 2115 + 7: mic-view 2 (the flow built on the first tap and the session token never in the card) and site-page-home-wiring 5 (the mic card mounted on home for a signed-in session, not mounted while signed out, the mic root emptied when leaving home, the import map carrying the microphone modules and the page module bringing in the microphone view); measured on the assembled whole set.
# 2131 = 2122 + 9: transcriptions 7 (the list order: the newest take first, equal take times by the change number, a row without a take time sorts by its stored time and stays listed, an unreadable row with a later stored time sorts above the readable rows, an earlier page merges below the rows shown, an earlier page holding a take spoken later sorts above the rows shown, a refreshed list puts a new take on top) and transcriptions-view 2 (a row that cannot be read draws its stored time in the time cell, the list draws the newest take first); measured on the assembled whole set.
# 2144 = 2131 + 13: home-status-look 7 (the Server row wired to the origin host, the Speech model row gone, the dictation row and transcript card hidden until a real dictation, the mic card hidden until signed in, the speed lines in the page flow at the foot of the Home view and the sheet rules behind them, and signing out emptying the dictation words), site-page-home-wiring 5 (the Server row shows the origin host and port, the mic card hidden while signed out and shown on home once signed in, the mic card hidden again on sign-out, a finished dictation filling the Last dictation row and the Last transcript card, and both hiding again on sign-out) and mic-view 1 (the finished dictation handing its text to the page through onResult); measured on the assembled whole set.
# 2146 = 2144 + 2: devices-look 2 (the devices row rule declares display: flex and flex-wrap: wrap, read from the sheet); measured on the assembled whole set.
# 2152 = 2146 + 6: transcriptions 2 (decryptRowText answers the body source, the view rows carry the source), history-look 3 (a Phone pill and a Server pill on readable rows, no pill on an unreadable row), look-rules 1 (the site.css source tag pill rule); measured on the assembled whole set.
# 2154 = 2152 + 2: signin-html 1 (the status paragraph is empty and keeps id/role/aria-live), signin-page 1 (signin-page.js keeps the not_available sentence); measured on the assembled whole set.
# 2168 = 2154 + 14: menu-toggle 4 (the dim tap closes an open panel, the outside tap closes the panel and returns focus to the button, opening moves focus into the drawer and closing returns it to the button, and the drawer rows that have no page show the notice and close the drawer), menu-drawer-look 3 (no hide rule on the menu button at any width, the drawer panel is 266.667px wide, every drawer color is a token), menu-drawer-html 6 (the drawer markup holds the dim and the panel, the panel holds the header, the rule and the rows, the menu button controls the drawer nav, the drawer rows sit in the app order, the import map pins the menu toggle module, the page wires the drawer rows that have no page to the notice), site-page 1 (the sign out row in the drawer follows the session); measured on the assembled whole set.
# 2170 = 2168 + 2: menu-toggle 2 (opening focuses the first visible drawer row and not a hidden one, a tap on the sign out row closes an open drawer); measured on the assembled whole set.
# 2171 = 2170 + 1: menu-toggle 1 (a tap on a bar inside the menu button opens the drawer and leaves it open); measured on the assembled whole set.
# 2218 = 2171 + 47: signin-open-and-pageshow 4 (the Open Breaker button opens on every press, a press before the timer opens once, a pageshow clears the hidden flag, a restored page shows no interrupted line), register-busy-line 6 (the busy line while a run is held, the refusal and created lines with aria-busy false, a throwing run frees the button, no second run while busy, the busy line goes through textContent), admin-users-own-name 6 (the own name check ignores letter case, non-object user entries are skipped), button-base-look 5 (the base button uses the accent outline and not the disabled look, the reset submit carries the primary classes), app-card-hidden 9 (Get the App stays shown only for a good release and hides for a 404, a 500, a throw, a timeout and a bad body, with one manifest GET and no session header), home-hint-text 2 (the Home hint names the tap and copy steps and not the clipboard), upload-processing-pending 3 (a processing job answers QUEUED), mic-flow-done-text 2 (a done job hands its text to the result), mic-view-tap-again 5 (a tap after a result, an error or a refusal starts a new take, a tap while sending does nothing), mic-leave-home 5 (leaving home, signing out or closing the page ends a running take and sends nothing); measured on the assembled whole set.
# 2223 = 2218 + 5: mic-flow-processing-cap 5 (a job that stays processing ends failed after exactly the poll cap, not before it, a processing job that ends done gives the result, queued answers do not count toward the cap, the processing answer carries the processing flag and a queued one does not); measured on the assembled whole set.
# 2376 = 2223 + 153: the stay-signed-in set: session-store 29, session-store-bounds 11, session-store-chain 6,
# session-keep 10, session-keep-durable 5 (kept only on a durable store write), session-adapter 4, session-probe 8,
# session-sync 7, session-words 2, site-restore 8, site-restore-cap 2, site-page-keep 7, site-page-keep-note 3,
# site-page-wipes 4, site-keep-default 2 (the keep box is unticked by default), site-setup 2, web-session-keep 18,
# web-session-restore 20, web-session-drop-restore 2, password-change-end 2, password-change-logout-rejected 1
# (a rejected logout after a password change is sent once and not retried); measured on the assembled whole set.
# 2381 = 2376 + 5: session-keep-forget 5 (a keep the store refuses leaves no memory copy to restore: the store cannot open, the payload write never settles, the write hangs and the read fails; a good store keeps and restores; forgetMemory on a fresh store); measured on the assembled whole set.
# 2383 = 2381 + 2: download 2 (an https page origin keeps a same-origin https link with no port, and refuses a link on the bind address over http); measured on the assembled whole set.
# 2391 = 2383 + 8: session-store-slow-decrypt 2 (a decrypt that never settles answers none and keeps the rows, a rejected decrypt wipes them), session-store-hung-drop 1 (a hung row delete and a hung database drop answer false within two bounds and set the marker), site-restore-untouched 2 (restore with nothing stored answers none), register-keep-line 1 (a kept registration shows the keep line once the keep write settles), session-store-dek-wipe 2 (serialize zero-fills its data key copy and leaves the caller key intact); measured on the assembled whole set.
# 2394 = 2391 + 3: mic-card-refusal-cancel 3 (Cancel stays in reach while a take is sent and ends it with no poll, a refusal shows its sentence with Cancel out of reach and a tap starts a new take, no Cancel on the result look); measured on the assembled whole set.
# 2398 = 2394 + 4: action-rows 4 (the confirm rows on the devices, store, tokens and users pages use the shared action row class); measured on the assembled whole set.
# 2404 = 2398 + 6: browser-label, signin-net-device-name and reset-net-device-name 3 (the coarse browser label, and the sign-in and reset requests carry device_name only when a label function is passed), devices-view-sent-name 3 (a sent label is shown as it is, no name or an empty name shows Unknown device, markup in a name is literal text); measured on the assembled whole set.
# 2405 = 2404 + 1: session-deps-device-name 1 (the website's own sign-in sends the coarse browser label as device_name); measured on the assembled whole set.
# 2408 = 2405 + 3: see the new test files of this change; measured on the assembled whole set.
# 2410 = 2408 + 2: see the new test files of this change; measured on the assembled whole set.
# 2413 = 2410 + 3: see the new test files of this change; measured on the assembled whole set.
# 2414 = 2413 + 1: see the new test files of this change; measured on the assembled whole set.
# 2416 = 2414 + 2: see the new test files of this change; measured on the assembled whole set.
# 2418 = 2416 + 2: see the new test files of this change; measured on the assembled whole set.
# 2421 = 2418 + 3: see the new test files of this change; measured on the assembled whole set.
# 2424 = 2421 + 3: see the new test files of this change; measured on the assembled whole set.
# 2425 = 2424 + 1: see the new test files of this change; measured on the assembled whole set.
# 2426 = 2425 + 1: see the new test files of this change; measured on the assembled whole set.
# 2430 = 2426 + 4: see the new test files of this change; measured on the assembled whole set.
# 2433 = 2430 + 3: see the new tests of this change; measured on the assembled whole set.
# 2443 = 2433 + 10: session-drop-two-tabs 10 (a refused drop wipes only its own stored copy); measured on the assembled whole set.
# 2447 = 2443 + 4: the new look tests of this page; measured on the assembled whole set.
# 2452 = 2447 + 5: the new look tests of this page; measured on the assembled whole set.
# 2460 = 2452 + 8: the new look tests of this page; measured on the assembled whole set.
# 2465 = 2460 + 5: the new look tests of this page; measured on the assembled whole set.
# 2474 = 2465 + 9: the new look tests of this page; measured on the assembled whole set.
# 2477 = 2474 + 3: the new look tests of this page; measured on the assembled whole set.
# 2483 = 2477 + 6: the new look tests of this page; measured on the assembled whole set.
# 2487 = 2483 + 4: the new look tests of this page; measured on the assembled whole set.
# 2492 = 2487 + 5: the new look tests of this page; measured on the assembled whole set.
# 2497 = 2492 + 5: the new look tests of this page; measured on the assembled whole set.
# 2506 = 2497 + 9: the new look tests of this page; measured on the assembled whole set.
# 2513 = 2506 + 7: the new look tests of this page; measured on the assembled whole set.
# 2516 = 2513 + 3: the new look tests of this page; measured on the assembled whole set.
# 2519 = 2516 + 3: the new look tests of this page; measured on the assembled whole set.
# 2526 = 2519 + 7: the new look tests of this page; measured on the assembled whole set.
# 2529 = 2526 + 3: the new look tests of this page; measured on the assembled whole set.
# 2534 = 2529 + 5: the new look tests of this page; measured on the assembled whole set.
# 2541 = 2534 + 7: the new look tests of this page; measured on the assembled whole set.
# 2551 = 2541 + 10: the new look tests of this page; measured on the assembled whole set.
# 2556 = 2551 + 5: the new look tests of this page; measured on the assembled whole set.
# 2562 = 2556 + 6: the new look tests of this page; measured on the assembled whole set.
# 2563 = 2562 + 1: the new look tests of this page; measured on the assembled whole set.
# 2565 = 2563 + 2: the new look tests of this page; measured on the assembled whole set.
# 2729 = 2725 + 4: the look tests of the menu rows; measured on the assembled whole set.
# 2735 = 2729 + 6: sealed-copy-convert.test.mjs, the sealed copy through the real converter; measured on the assembled whole set.
# 2797 = 2735 + 62: the tests of the waiting agent results before a password change; measured on the assembled whole set.
# 2839 = 2797 + 42: the tests of the re-seal at sign-in; measured on the assembled whole set.
# 2864 = 2839 + 25: one password change at a time on a page and the line after it, a sign-out in the middle of a change, and at sign-in a list over the page cap and a previous key that does not open; measured on the assembled whole set.
# 3018 = 2864 + 154: the Home row of the menu, the Home look, the microphone, the screen unit and the page lines; measured on the assembled whole set.
# 3020 = 3018 + 2: the line after a sign-in that finished a password change; measured on the assembled whole set.
# 3030 = 3020 + 10: home-holds 8, the reset that is new to a browser 2; measured on the assembled whole set.
# 3037 = 3030 + 7: what Home says and copies, and what a sign-out leaves; measured on the assembled whole set.
# 3087 = 3037 + 50: the tests of the pages How it works and About and of the way to them; measured on the assembled whole set.
# 3085 = 3087 - 2: app-card-hidden without the tests of a check that no page makes; measured on the assembled whole set.
# 3071 = 3085 - 14: the registration form asks for no code (15 tests less, 1 more); measured on the assembled whole set.
# 3107 = 3071 + 36: the page asks who may sign up and follows the answer; measured on the assembled whole set.
# 3165 = 3107 + 58: admin-service-in-use.test.mjs, the speech service in use and the way back to the server's own setting.
# 3173 = 3165 + 8: the size of the logo, logo-size.test.mjs; measured on the assembled whole set.
# 3367 = 3173 + 194: a website take saved to History, the labels, the last day and the owner list of the token form, the Copy buttons, the place of the questions, the user list of the store and the one drop-down; measured on the assembled whole set.
# 3390 = 3367 + 23: the control that deletes an account, admin-delete-account.test.mjs; measured on the assembled whole set.
# 3393 = 3390 + 3: the reader of the page's sheets, which follows the imports, page-sheets.test.mjs; measured on the assembled whole set.
# 3401 = 3393 + 8: the page How it works is given its text by the server, info-mounts.test.mjs; measured on the assembled whole set.
# 3403 = 3401 + 2: How it works has the spaces of the app between its headings and texts, how-spaces.test.mjs; measured on the assembled whole set.
# 3420 = 3403 + 17: About has the live rows of the website and the licence notices, about-licences.test.mjs; measured on the assembled whole set.
# 3443 = 3420 + 23: About is drawn from the shared layout, with its chip, buttons and license texts, about-layout-web.test.mjs; measured on the assembled whole set.
# 3445 = 3443 + 2: the check button of About is the filled one and as wide as its card, about-page.test.mjs; measured on the assembled whole set.
PASSED_COUNT = 3445


def _run(args, env=None):
    return subprocess.run(args, capture_output=True, text=True, env=env)


def node_major_minor(env=None):
    try:
        result = _run(["node", "--version"], env=env)
    except FileNotFoundError:
        return None
    if result.returncode != 0:
        return None
    m = NODE_VERSION_RE.match(result.stdout.strip())
    if not m:
        return None
    return (int(m.group(1)), int(m.group(2)))


def meets_floor(major, minor):
    return (major > NODE_MIN_MAJOR) or (major == NODE_MIN_MAJOR and minor >= NODE_MIN_MINOR)


def _test_files(test_dir):
    """Explicit test files: newer node versions run nothing when given a folder."""
    return sorted(glob.glob(os.path.join(test_dir, "*.test.mjs")))


HELPER = os.path.join(ROOT, "tools", "assemble_weblibs_test_tree.py")


def node_test_counts(test_dir):
    files = _test_files(test_dir)
    if not files:
        return None
    result = _run([sys.executable, HELPER])
    output = result.stdout + result.stderr
    return parse_node_test_counts(output)


def parse_node_test_counts(output):
    """Parse a `node --test` summary block into (passed, failed, cancelled, skipped).

    Accepts both reporter prefixes: the legacy `# ` and the Node v24 `ℹ `
    (U+2139 INFORMATION SOURCE) followed by a space. Returns None when the
    tests or fail counts are missing so the runner cannot silently pass.
    """
    passed = None
    failed = None
    cancelled = None
    skipped = None

    patterns = {
        "tests": r"^(?:# |ℹ )tests\s+(\d+)\s*$",
        "pass": r"^(?:# |ℹ )pass\s+(\d+)\s*$",
        "fail": r"^(?:# |ℹ )fail\s+(\d+)\s*$",
        "cancelled": r"^(?:# |ℹ )cancelled\s+(\d+)\s*$",
        "skipped": r"^(?:# |ℹ )skipped\s+(\d+)\s*$",
    }
    for label, pattern in patterns.items():
        m = re.search(pattern, output, re.MULTILINE)
        if not m:
            continue
        value = int(m.group(1))
        if label == "tests":
            passed = value
        elif label == "pass":
            passed = value
        elif label == "fail":
            failed = value
        elif label == "cancelled":
            cancelled = value
        elif label == "skipped":
            skipped = value

    if passed is None or failed is None:
        return None
    return (passed, failed, cancelled, skipped)


class TestNodeAesGcmJsRunner(unittest.TestCase):
    def test_node_version_meets_floor(self):
        """FAILS (never skips) if node absent or older than 20.19.0."""
        info = node_major_minor()
        self.assertIsNotNone(info, "node not found on PATH")
        major, minor = info
        print(f"node version: v{major}.{minor}")
        self.assertTrue(
            meets_floor(major, minor),
            f"node v{major}.{minor} is below required 20.19.0",
        )

    def test_node_test_runner_pins_count(self):
        """Run the web-fe node tests in the assembled tree; fail unless exactly N passed, 0 failed."""
        test_dir = os.path.join(ROOT, "server", "modules", "web-fe", "src", "test", "js")
        self.assertTrue(os.path.isdir(test_dir), f"test directory not found: {test_dir}")
        counts = node_test_counts(test_dir)
        self.assertIsNotNone(counts, "node --test did not report a test count")
        passed, failed, cancelled, skipped = counts
        print(f"node --test: {passed} passed, {failed} failed, {cancelled} cancelled, {skipped} skipped")
        self.assertEqual(passed, PASSED_COUNT, f"expected {PASSED_COUNT} tests, got {passed}")
        self.assertEqual(failed, 0, f"{failed} test(s) failed out of {passed + failed}")
        self.assertEqual(cancelled, 0, f"{cancelled} cancelled")
        self.assertEqual(skipped, 0, f"{skipped} skipped")

    def test_parse_node_test_counts_old_format(self):
        """Legacy `# ` reporter prefix block parses to the pinned counts."""
        output = (
            "TAP version 13\n"
            "# tests 258\n"
            "# pass 258\n"
            "# fail 0\n"
            "# cancelled 0\n"
            "# skipped 0\n"
            "# 1..258\n"
        )
        self.assertEqual(parse_node_test_counts(output), (258, 0, 0, 0))

    def test_parse_node_test_counts_new_format(self):
        """Node v24 `ℹ ` reporter prefix block parses to the pinned counts."""
        output = (
            "TAP version 13\n"
            "ℹ tests 258\n"
            "ℹ pass 258\n"
            "ℹ fail 0\n"
            "ℹ cancelled 0\n"
            "ℹ skipped 0\n"
            "# 1..258\n"
        )
        self.assertEqual(parse_node_test_counts(output), (258, 0, 0, 0))

    def test_parse_node_test_counts_missing_fail_returns_none(self):
        """A summary block with no `fail` line returns None, never a silent pass."""
        output = (
            "TAP version 13\n"
            "# tests 258\n"
            "# pass 258\n"
            "# cancelled 0\n"
            "# skipped 0\n"
        )
        self.assertIsNone(parse_node_test_counts(output))

    def test_stub_proof_v20_18_0_fails(self):
        """Stub node printing v20.18.0 must make meets_floor return False."""
        with tempfile.TemporaryDirectory() as stub_dir:
            stub = os.path.join(stub_dir, "node")
            with open(stub, "w") as fh:
                fh.write("#!/bin/sh\necho v20.18.0\n")
            os.chmod(stub, 0o755)
            env = dict(os.environ, PATH=stub_dir)
            result = _run(["node", "--version"], env=env)
            self.assertEqual(result.stdout.strip(), "v20.18.0")
            major, minor = node_major_minor(env)
            self.assertFalse(meets_floor(major, minor), "v20.18.0 should be below the 20.19.0 floor")

    def test_stub_proof_v18_0_0_fails(self):
        """Stub node printing v18.0.0 must make meets_floor return False."""
        with tempfile.TemporaryDirectory() as stub_dir:
            stub = os.path.join(stub_dir, "node")
            with open(stub, "w") as fh:
                fh.write("#!/bin/sh\necho v18.0.0\n")
            os.chmod(stub, 0o755)
            env = dict(os.environ, PATH=stub_dir)
            result = _run(["node", "--version"], env=env)
            self.assertEqual(result.stdout.strip(), "v18.0.0")
            major, minor = node_major_minor(env)
            self.assertFalse(meets_floor(major, minor), "v18.0.0 should be below the 20.19.0 floor")

    def test_stub_proof_v20_19_0_passes(self):
        """Stub node printing v20.19.0 must make meets_floor return True."""
        with tempfile.TemporaryDirectory() as stub_dir:
            stub = os.path.join(stub_dir, "node")
            with open(stub, "w") as fh:
                fh.write("#!/bin/sh\necho v20.19.0\n")
            os.chmod(stub, 0o755)
            env = dict(os.environ, PATH=stub_dir)
            result = _run(["node", "--version"], env=env)
            self.assertEqual(result.stdout.strip(), "v20.19.0")
            major, minor = node_major_minor(env)
            self.assertTrue(meets_floor(major, minor), "v20.19.0 should meet the 20.19.0 floor")

    def test_stub_proof_missing_node_fails(self):
        """Stub folder with no node binary: node_major_minor returns None."""
        with tempfile.TemporaryDirectory() as stub_dir:
            env = dict(os.environ, PATH=stub_dir)
            self.assertIsNone(node_major_minor(env), "missing node should return None")


if __name__ == "__main__":
    unittest.main()
