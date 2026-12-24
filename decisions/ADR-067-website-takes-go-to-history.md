# ADR-067: A take made on the website goes to History like a take made in the app

**Status:** accepted
**Date:** 2026-12-24
**Approved by:** the owner (typed 2026-12-24: "Aww we found a bug. I guess transcriptions that happen on the website do not go to history..."; later: "I want ALL of them fixed today before we lable it v1.0").

## Context

Measured at main 673b46fe: the website microphone (since 12-20, #972) shows its text on Home under Last transcript with a Copy button and never stores it; the server stores only agent results for the owner (#830); the app stores its own takes. No decision said website takes stay out of History; the How it works page said so ("They are not saved in History, so copy them before you close the page.", since #993).

## Decision

1. After a website take returns its text, the website stores it in the signed-in user's History: it builds the record, seals it with the user's key and sends it through the same path it already uses to convert agent results (`conversion-encrypt.js`, `conversion-upload.js`).
2. Under the text the website says "Saved to History" or "Not saved to History. Copy the text."
3. A failed save never clears the text on Home.
4. The How it works text is corrected in the same work.

## Rules out

- A website take that is shown but silently not kept.
