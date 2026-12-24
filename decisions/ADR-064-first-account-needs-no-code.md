# ADR-064: The first account needs no code (replaces points 4 and 6 of ADR-043)

**Status:** accepted
**Date:** 2026-12-23
**Approved by:** the project owner, 2026-12-23 ("We can drop it, that works for me. And we can do that before we label it version one point zero on GitHub. I am okay with that.")

See ADR-043 for the registration switch, the closed answer and the check inside the insert transaction, which this ADR keeps as they are.

## Context

ADR-043 asks the first registration for an install code: a one-time text that the server writes into its data folder and the install script prints. It proves that the person who makes the first account can read the server's disk.

An owner meets the code once, on the way from the install to the first sign-in. He has to copy 43 characters from a terminal to a phone or a browser, and a sign-up without the code fails with an answer that does not say why.

The owner's rule for the sign-up, in his words of 2026-12-18: "If no accounts then no sign in and only first sign up. If account, then no admin first sign in but maby open sign up for normal accounts if turned on. That should probably be the logic gate."

## Decision

1. **No code.** The server makes, reads, checks and prints no install code. The website, the phone app and the install script have no field, no text and no output for one.

2. **The first sign-up.** While no account exists, the register route takes the first valid sign-up, and that account becomes the admin. With one account or more it answers 403 `registration_closed`, unless the admin's switch `registration_open` is on (ADR-043, points 1 to 3). The phone shows "Registration is closed." on that answer.

3. **`install_code` in the register body** is accepted and ignored, for one release, for clients that send it, because the contract allows no unknown member. A text, a whole number, `true`, `false`, `null` or an object there makes no difference to the answer. An array or a fraction makes the body malformed (400), as it does anywhere in this body. The release after that removes the member from the contract.

4. **What lies on a server stays there.** A file `install-code` beside the database and the variable `BREAKER_SYNC_API_INSTALL_CODE_FILE` are not read, not checked and not deleted.

5. **The install script asks for the first account.** Every run that leaves the stack up with a passed vpn-bind check prints one line twice: as soon as that check has passed, and as its very last line, also when the app could not be published. The line names the address to open and says that the first account made there becomes the admin. When a database is there before the run, the line starts with `if this server has no account yet`, because the script does not look into the database.

6. **The website offers what the server takes.** `GET /v1/auth/setup` needs no sign-in and answers two booleans, `needs_first_account` and `registration_open`, and nothing else: no number of accounts and no name. It has a limit of its own (ADR-041). The website of a server without an account offers the first sign-up alone. With an account it offers Log In, and a sign-up only while registration is open. Without a usable answer it keeps what it heard last, and while it has heard nothing it shows Log In with a link to the first sign-up. The register route decides in every case: the answer opens and closes nothing.

## The risk, and what bounds it

**Until the first account exists, whoever opens the address first becomes the admin.** The project owner accepts this. The window opens when the stack starts and closes with the first account. The first of the two lines comes before the app is signed, so the owner need not wait for the end of the run. The setup answer tells any visitor that no account exists yet, which a sign-up would tell him too. A run that stops between the start of the stack and that line prints neither, though the stack can be up.

What bounds it:

- **Who can reach the address.** The install refuses a public bind address and `0.0.0.0`, and stops the stack when the vpn-bind check finds the port exposed (ADR-042). The people who can be first are those on the VPN or the local network. A way in from the internet, through a reverse proxy, a port forward or a public address of the provider, is outside this check: the owner closes it until the first account exists, and makes that account at the bind address and the proxy port, even when the line names the address of `--public-url`.
- **One admin.** The count of the accounts, the read of the switch and the insert are one transaction, so of two sign-ups at the same moment exactly one gets in.
- **Closed after the first.** The next sign-up is refused until the admin opens registration. The last admin can be neither demoted nor reset, and no route deletes an account, so a server with an account does not come back to the open state. A server whose database is gone does.
- **The register limit** (ADR-041: 10 requests a minute for one address, 120 for all) bounds the work a flood makes. It does not keep a stranger out: one request is enough.

**The way out is a clean install.** An owner who finds registration closed on a server where he made no account, or whose first account is no admin, removes the data volumes and installs again (`docs/06-sideload-and-install.md`, Step 1). On a server that new he has nothing to lose.

## Reasons

- The people who can reach a new server are the owner's own network, and the window is as long as he makes it.
- A stranger who came first is noticed at the owner's first visit, which offers no first sign-up, or at his first sign-up, which is refused or makes no admin. The repair costs one install.
- A sign-up that asks for a name and a password only is the same on the website, in the app and in the documents.
- The lock of ADR-043 does its work without the code: it guards a server from its first account on.

## Consequences

Rules in: a first sign-up without a code, which becomes the admin; `install_code` accepted and ignored for one release; the line of the install script that asks for the first account, printed twice; the open window named in `docs/03` and `docs/06`; a test for two sign-ups at once and one for the register limit on an empty server.

Rules out: a code, a token or a file that the first account needs; a change to the lock after the first account; a public bind address.

**Known limit:** a server of an older version asks for its install code at the first account. That account is made on the website of that server, or the server is updated first.

Amended 2026-12-24 (ADR-066): under "Closed after the first", the words "no route deletes an account" are replaced by this: an admin can delete another account, and no route deletes an admin. A server with an account still does not come back to the open state.
