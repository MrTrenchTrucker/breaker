# ADR-025: The app tells the user where the speech model is downloaded from

**Status:** accepted, amended 2026-11-18 (a second model, Parakeet, comes from the same GitHub release host; each model's download line names its own size) and 2026-12-24 (ADR-068 and its amendment: a model downloads from the user's own Breaker server when one is set, else from GitHub; the line names the source)
**Date:** 2026-10-12

**Amendment 2026-11-18 (ADR-050, decided, not built).** A second speech model, Parakeet TDT 0.6B v3, is decided. It is downloaded from the same GitHub release host as the first model, so the source sentence above stays true for both. Each model's download line uses its own size from its registry entry. The About screen and the NOTICE file also carry the CC BY 4.0 attribution for Parakeet (ADR-050, H). The original text below is kept as written.

**Amendment 2026-12-24 (round 2, owner's ruling; ADR-068, decided, not built).** The speech models and the keyword model now download
from the user's own Breaker server, not from GitHub. The server fetches them from the speech library
makers' GitHub release once a day and checks them before it offers them; the phone checks the file again
against the server's list before it uses it. The model step and the download notice say: "Downloading
the speech model from your Breaker server ({size} MB)...". The size comes from the server's list. This
replaces the source sentence of the Decision below (GitHub, the Local Server not used) and the
2026-11-18 amendment's "same GitHub release host"; per the Consequences, the registry changes with it
(the `hosted` flag, ADR-068). The original text below is kept as written.

**Amendment 2026-12-24, second (ADR-068 Amendment, owner's later answers; decided, not built).** The first
2026-12-24 amendment above is replaced on one point: the source. A model comes from the user's own Breaker server when an
address is set, and from GitHub (k2-fsa/sherpa-onnx, the speech library makers' release, found by the archive's name and
checked against GitHub's published digest) when none is set or the server does not answer. The model page and the
download line name the source each time: "From your server" or "From GitHub (k2-fsa/sherpa-onnx)"; after a fall back the
line "Your server didn't answer, so the model came from GitHub (k2-fsa/sherpa-onnx)." is shown. The download notice
reads "Downloading the speech model from your Breaker server ({size} MB)..." or "Downloading the speech model from GitHub
(k2-fsa/sherpa-onnx) ({size} MB)...", with the size of the resolved pin. The original text below is kept as written.

Amended 2026-12-24: the line after a fall back reads
"Your server could not give this model, so it came from GitHub (k2-fsa/sherpa-onnx)."
It is shown when the server cannot be reached, answers with a server error (5xx), is too old for the route or has no copy yet.

## Context
The on-device speech model is about 366 MB (349 MiB) and is not shipped inside the app.
The first time the user taps the download button, the phone fetches it from the
public GitHub release page of the speech library's makers, not from the Local
Server. Nothing in the app said so, and the user had to ask where the file
came from.

## Decision
The model step in the launcher, and the notice shown while the download runs,
name the source in plain words: the download comes from GitHub, the public
page of the speech library makers; the Local Server is not used; the file is
checked before it is used. The size shown comes from the model registry entry,
never from a number written into the screen. The registry stores MiB, so the
screen converts it to the decimal MB that Android shows for storage, and a test
pins that unit.

## Reasons
A download of this size over mobile data is the user's to approve knowingly,
and a file that arrives from the internet should say so before it arrives.

## Consequences
- The registry entry is the single source for the address, the size and the
  fingerprint the app checks; the screen text reads the size from it.
- Changing the download host is a change to the registry and to this text
  together.
- Other downloads added later (for example further models) get the same
  kind of statement.
