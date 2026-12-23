# AGENTS.md — android/modules/crypto/

## Purpose

Client-side key derivation and encryption for encryption by default (F24,
ADR-006, ADR-018). Derives the user's KEK and auth verifier from their
password, generates and wraps the per-user DEK, encrypts/decrypts
transcriptions with AES-256-GCM, generates the owner's X25519 box keypair,
and unseals agent-token results sealed to it — all locally. Nothing here ever
sends the password, the KEK, or a plaintext DEK off the device.
Generating and wrapping the data key and the box keypair, and unsealing results sealed to the account (`unsealAndReencrypt`), are built here (`AccountKeyServiceImpl`). The app's use of these operations is built: the phone login settles the account keys at rest (see the Build phase line below).

**Build phase:** Phase 11 builds key derivation (`deriveKeys`). BUILT for the sign-in work: unwrapping the data key with a key-encryption key, AES-256-GCM encrypt and decrypt with associated data, nonces from a secure random source, and opening a sign-in package (a sealed box) with the one-time private key, and making the one-time sign-in secret and key pair in memory (SignInStarterImpl). BUILT in the account key service (`AccountKeyServiceImpl`): generating the data key and the box keypair, wrapping a new data key, wrapping and unwrapping the box private key, wrapping and unwrapping the previous data key, the box public key check, and unsealing a sealed agent result and encrypting it again (`unsealAndReencrypt`), telling whether a sealed result can be converted (`sealedConvertible`), re-encrypting a record under a new data key (`reencrypt`), and sealing and opening opaque record bytes (`encryptBytes`, `decryptBytes`). BUILT: the sync records' key port (`RecordKeysImpl`, the `core.RecordKeys` implementation): it seals, opens, reseals and converts sync records at key_version 1 or higher over the keys at rest and tells whether a waiting result can be converted, so the sync module can stop pushing key_version 0; the app does not hand it to sync yet (that switch is the sync wiring's work). Built: the app's use of the account key operations (the phone login settles the keys at rest). The sealed-box open itself now lives in `shared/modules/seal` (`SealedBox.open`); this module holds the thin `SealedBoxOpener` wrapper that maps its `SealRefused` to `CryptoRefused`. Not this module's work, and built in the app: the phone's stored keys. After a website sign-in or a password login the app keeps the plain data key and box private key in memory only while in use and, at rest, only as a blob sealed under an Android Keystore key (a file of its own, behind the core `CredentialVault` port); it never stores the server-wrapped forms. This module holds no Keystore code. Needs first: `core` (on main).

## Owns
Client-side key derivation (Argon2id + HKDF), DEK generation/wrap/unwrap,
AES-256-GCM encrypt/decrypt, X25519 box keypair generation, and the phone's
thin mapping wrapper over the shared sealed-box open. The sealed-box open itself
(HSalsa20, `SealedBox.open`, `SealedBox.seal`) lives in `shared/modules/seal`;
this module only maps its `SealRefused` to `CryptoRefused`.

## Public Interface `core.CryptoService` port with its implementation `CryptoServiceImpl`, the `core.AccountKeyService` port (including the bytes-level `encryptBytes` and `decryptBytes`) with its implementation `AccountKeyServiceImpl`, `KdfImpl`, the `core.KeyDerivation` implementation, and `RecordKeysImpl`, the `core.RecordKeys` implementation.

**Key flow:**
1. **Registration:** the client derives one Argon2id output from the
   password and a random 16-byte salt (64 MiB memory, 3 iterations,
   parallelism 1, 32-byte output — ADR-006's floor, which this module
   refuses to derive below even if some future server response offers
   weaker parameters), then HKDF-splits it with distinct labels into a KEK
   (`breaker-kek-v1`) and an auth verifier (`breaker-auth-verifier-v1`).
   Only the salt, the KDF parameters/version, and the auth verifier are sent
   anywhere — never the password, the KEK, or a DEK. Registration alone
   creates no DEK and no box keypair (Phase 11 ships derivation only;
   ADR-006). Before it becomes bytes the password is normalised to Unicode
   NFC (`java.text.Normalizer.Form.NFC`) and encoded as UTF-8, with no case
   folding, no trimming and nothing else, so the same password typed composed
   or decomposed on different keyboards still logs in. The HKDF step is
   HKDF-SHA256 Extract with an empty salt (RFC 5869 treats it as 32 zero
   bytes) over the 32-byte Argon2id output, then Expand with `info` set to the
   ASCII bytes of the label and length 32. The KEK (an AES-256 key) and the
   auth verifier are each exactly 32 bytes; the client sends exactly 32
   verifier bytes and the server refuses any other length before hashing (the
   wire encoding, base64 or hex, is decided in api-contracts).
2. **First login with no keys yet (Phase 19, or any later first login on a
   keyless account — ADR-006's bootstrap):** generate a 256-bit DEK and an
   X25519 box keypair, wrap the DEK with the KEK and the box private key with
   the DEK, and upload both wrapped forms plus the plain box public key.
3. **Ordinary login:** re-derive KEK + auth verifier from the password and
   the stored salt/params; send only the auth verifier; unwrap the DEK with
   the KEK and the box private key with the DEK; cache both in memory only
   (the password path stores them at rest too; the phone keeps them as Keystore-sealed blobs and
   never as the server-wrapped forms, see the Build phase line).
   Also recompute the box public key from the just-unwrapped private key
   (`crypto_scalarmult_base`) and compare it to the `box_pubkey` the login
   response carried — a mismatch means the stored key was swapped since this
   device last set it (T26), and this module surfaces that as tampering
   rather than silently accepting the new key or re-bootstrapping over it.
4. **Encrypt/decrypt:** transcriptions encrypt with AES-256-GCM before
   upload; decrypt after download. Server stores ciphertext only.
5. **Unseal (ADR-018):** for each pending sealed record the account has
   (agent-token job results sealed to this account's box public key), unseal
   with the box private key and immediately re-encrypt the plaintext under
   the ordinary DEK, producing ciphertext indistinguishable from any other
   transcription. This module has no way to tell a record `whisper-server`
   actually sealed from one someone with database write access inserted
   directly — sealing is unauthenticated by construction (T26) — so this
   step converts either kind without review. `android/modules/sync` fetches
   the records and uploads the result; this module only does the
   cryptography.
6. **Password change (ADR-006/ADR-018) — every call re-keys, there is no
   lighter re-wrap path:** if login returned `prev_wrapped_dek`, first finish
   that earlier, unfinished re-key (the server refuses a new change with 409
   until it is done); then convert any pending sealed record still
   under the current keys (step 5, right before the change request; a list
   that cannot be read, or any fault that can pass, stops the change; a
   record that can never be saved is counted, and the person is told the
   number and asked before the change request is sent); then generate a **new** DEK and a **new** box
   keypair, wrap the new DEK with the new KEK and the new box private key with
   the new DEK, wrap the OLD DEK with the new DEK (`prev_wrapped_dek`), and
   send all of it with `new_key_version` = current + 1 through
   `change-password`. Only after that call succeeds are the account's records
   below the new `key_version` re-encrypted under the new DEK and replaced
   (`android/modules/sync`); if that is interrupted, the next login returns
   `prev_wrapped_dek`, which this module unwraps with the new DEK so the
   remaining records can still be read (ADR-006). The device's own
   not-yet-synced queue is re-encrypted under the new DEK at the same time,
   before it is pushed.
   There is no special case for a change that happens to follow a reset —
   this is what every password change does, which is what bounds how long
   whoever completed a reset (normally the user, but see ADR-018) keeps
   access to anything written after this point.

**Interfaces:**
- `deriveKeys(password: CharArray, salt, kdfParams) -> {kek, authVerifier}` - one
  Argon2id run, then two HKDF expansions with distinct labels; the
  normalisation builds one transient String (the only String copy of the
  password; its encoded bytes are wiped) and the caller's CharArray is never
  changed; there is no function that returns the KEK alone, so nothing that
  computes the auth verifier without the password can also produce the KEK.
- `generateDataKey() -> DataEncryptionKey` and `wrapDek(dek, kek, salt) -> WrappedDek`
  (built, `core.AccountKeyService`): the data key is 32 bytes from the secure random
  source; the wrap has the same ONE byte form as `unwrapDek` below, with its nonce from
  the nonce source.
- `unwrapDek(wrappedDek, kek) -> DataEncryptionKey` (built). The wrapped data key has ONE byte form,
  so that the website page builds the same bytes: 60 raw bytes (not base64),
  nonce(12) || ciphertext(32) || tag(16), AES-256-GCM under the key-encryption key, with
  EMPTY associated data. Any other length, or a wrong key, is refused. The salt field of
  the wrapped key is not used. The caller derives the key-encryption key; no password
  reaches this operation.
- `encrypt(plaintext, dek, aad) -> {ciphertext, nonce, tag}` (built): AES-256-GCM with a
  12-byte nonce that comes only from a secure random source and a 16-byte tag. The
  associated data is opaque bytes built by the caller (the client id as UTF-8, a newline,
  the decimal key version); that form is pinned by test vectors (ADR-006 P2).
- `decrypt({ciphertext, nonce, tag}, dek, aad) -> plaintext` (built): refuses a nonce
  that is not 12 bytes, a tag that is not 16 bytes, a key that is not 32 bytes, a wrong
  key, wrong associated data and any damage, all as the one plain `CryptoRefused`.
- `openSignInPackage(sealedPackage, signInPrivateKey) -> {dek, boxPrivateKey}` (built):
  opens the sealed box (libsodium `crypto_box_seal`, the ADR-018 construction) with the
  one-time private key, then reads the package plaintext. The package plaintext has ONE
  byte form: exactly 65 bytes = 0x01 || data key (32) || box private key (32). It is
  refused unless the length is exactly 65 and the first byte is 1; there is no key
  version inside and the keys are not inspected. The shared known-answer vector (a real
  `crypto_box_seal` box, with its secret key and public key) is in `SignInPackageTest`.
  A sealed box uses a random ephemeral key, so the website page cannot reproduce those
  bytes; its own test is to OPEN that box with the secret key and get the 65 bytes, and
  to do its own seal-then-open round trip.
- `SignInStarterImpl` - the `SignInStarter` port of core. `begin()` takes 32 random bytes for the secret text and 32 more for the X25519 private key, in that order, from one secure random source (the source is a constructor parameter, so tests can feed known bytes). The secret text is the base64url of the first 32 bytes without padding: 43 characters, canonical. The challenge is the base64url of the SHA-256 of the text's ASCII bytes, not of the decoded bytes. The public key is the X25519 public key of the private key. A Kotlin String cannot be wiped: the secret text exists as a String only while it is built, and the exchange request makes its String at the moment of the call and nowhere else. The attempt lives in memory only: no Keystore, no file, no settings, no log.
- `generateBoxKeyPair() -> BoxKeyPair`, `wrapBoxPrivateKey(boxPrivateKey, dek)`,
  `unwrapBoxPrivateKey(wrapped, dek)`, `wrapPreviousDek(previousDek, newDek)`,
  `unwrapPreviousDek(wrapped, newDek)` and `verifyBoxPublicKey(boxPrivateKey, publicKey)`
  (built, `core.AccountKeyService`). Each wrapped box key and each wrapped previous key is
  60 raw bytes, AES-256-GCM, with a nonce from the nonce source only and its own purpose
  string as associated data (see Invariants); a blob offered in the other slot is refused.
  `verifyBoxPublicKey` recomputes the X25519 public key from the private key and compares
  it in constant time; a difference is a refusal, never a silent replacement.
- `unsealAndReencrypt(sealed, boxPrivateKey, dek, aad) -> CipherText` (built,
  `core.AccountKeyService`). This is the libsodium `crypto_box_seal` open, immediately followed
  by an ordinary AES-256-GCM encrypt, applied to results sealed to the account. The order: the
  box size cap, the data key size, the open, the plaintext cap of 524288 bytes, the strict R1
  body check (key order, source server), then one nonce and the AES-256-GCM encryption of the
  SAME validated bytes under `dek` with `aad`. The plaintext is zeroed on every path, the nonce
  source is never asked on a refusal, and every failure is the one plain `CryptoRefused`. This
  module never seals (that happens server-side in `whisper-server`, ADR-018); it only opens.
- `sealedConvertible(sealed, boxPrivateKey) -> Boolean` (built, `core.AccountKeyService`): true when the box
  opens with that key and its body is a valid server body of at most 524288 bytes. False when it can never be
  converted: a box over 524336 bytes, a box that does not open, a body of the wrong form or over the limit;
  before it answers false for a box that does not open it checks the opener on a known box. The opened bytes are
  zeroed. A crypto failure is the one plain `CryptoRefused`.
- `reencrypt(cipherText, oldDek, oldAad, newDek, newAad) -> CipherText` (built,
  `core.AccountKeyService`). Opens a record under the old data key and encrypts the SAME plaintext
  bytes under the new data key, with no String and no re-serialising. The order: the ciphertext
  cap of 524288 bytes, the two key sizes (32), the nonce (12) and tag (16) sizes, the open (the tag
  is checked first), then one nonce, asked only after the open, and the encryption. The associated
  data is opaque bytes and there is no R1 body check. The plaintext is zeroed on every path, the
  nonce source is never asked on a refusal, and every failure is the one plain `CryptoRefused`.
- `encryptBytes(plain, dek, aad) -> CipherText` and `decryptBytes(cipherText, dek, aad) -> ByteArray`
  (built, `core.AccountKeyService`, bodies in `RecordBytes.kt`). AES-256-GCM over opaque bytes with
  no String and no body check. `encryptBytes`: the plaintext cap of 524288 bytes, the key size (32),
  then exactly one nonce (12 bytes), then the seal; the caller's `plain` is never written and the
  sealed copy is zeroed. `decryptBytes`: the ciphertext cap, the key (32), nonce (12) and tag (16)
  sizes, then the open (the tag is checked first); it never asks the nonce source, and the returned
  array belongs to the caller, who wipes it. Every failure is the one plain `CryptoRefused`.

- `RecordKeysImpl(keys: AccountKeyService, vault: CredentialVault)` (built, `core.RecordKeys`, ADR-006
  P1/P2). The sync module's view of the keys: it hands in R1 body bytes and gets a `SealedRecord`, or the
  other way round, and never sees a key, a nonce or the associated data. The frame is the shared
  `RecordFrame` of api-contracts: standard padded base64 of nonce (12) || ciphertext || tag (16), at
  least 28 decoded bytes; the associated data is `RecordFrame.aad(clientId, keyVersion)` (the client id
  as UTF-8, a newline, the decimal key version; a client id that is not a lowercase canonical UUID is
  refused). The key version is the one `CredentialVault.readKeys()` stores with the keys; no keys, an
  unreadable store, or a stored version 0 read as version 0 and every other member answers null.
  `seal` is `encryptBytes` at the stored version. `open` is `decryptBytes`, only for a row at exactly
  the stored version. `reseal` takes key version 0 (the text must pass the strict `SyncBodyCodec.decodePlain`,
  then its bytes are sealed) or the stored version (`reencrypt` under the same key with a fresh nonce);
  the stored previous version is re-sealed from the previous data key while the vault holds it; any other version is null. `convertSealed` is `unsealAndReencrypt` with the stored box private key. `sealedConvertible` asks the account key service whether a box can be converted with that key: true, false (an empty box too), or null when this cannot be told (no keys, an unreadable store, a crypto failure).
  Every member reads the keys afresh, wipes the holder before it returns, zeroes the plaintext copies it
  makes, never writes the caller's arrays, never throws and never logs; it holds no state and no lock.
  A row at the stored previous key version is not opened; `reseal` seals it again with the current key.
  A row at any other older version is neither opened nor resealed and stays on the server.

`deriveKeys` implements its own core port, `core.KeyDerivation`;
`core.CryptoService` is the port the other operations implement, and
`CryptoServiceImpl` implements it. `core.AccountKeyService` is the port for making
and wrapping the account keys, and `AccountKeyServiceImpl` implements it.
The port changed once, in the sign-in slice
(ADR-006, planned items P1 to P4): `unwrapDek` takes the key-encryption key,
`encrypt` and `decrypt` take the associated data, and `openSignInPackage` was added.

**Security notes:**
- Same Argon2id parameters, HKDF labels, and test vectors as the server and
  web FE (shared spec in api-contracts, R21) — all clients must interoperate,
  and so must the one libsodium sealed-box construction (ADR-018) across a
  JVM sealer and Android/browser unsealers.
- The module checks the KDF parameters before it derives anything, whatever
  `kdf_version` is claimed: memory 64 to 256 MiB, iterations 3 to 10,
  parallelism 1 to 4, output length exactly 32 bytes. Login hands the stored
  parameters back to the phone, so a buggy or hostile value must not make
  every login try to allocate it. A `kdf_version` other than 1 is refused
  after those range checks.
- No plaintext keys on disk; the plain DEK, box private key and, while a re-key is unfinished, the previous DEK live in memory while in use and, at rest, only as Keystore-sealed stored blobs in the app (never the server-wrapped forms). `AccountKeys.wipe()` zeroes both keys; the hand-off finish calls it as soon as the keys are stored or the sign-in fails, and the app's logout removes the stored blobs (see Invariants).
- The client enforces a 12-character minimum password and warns further on
  common/weak passwords (ADR-006) — a nudge, not a guarantee: see the
  honest limit below.
- **Honest limit (ADR-006):** this module keeps the password and every
  key it derives from leaving the device. It does not, and cannot, stop
  someone who later obtains the stored auth-verifier hash or a wrapped DEK
  from testing password guesses offline at one Argon2id run per guess.

## Invariants
- Round-trip encrypt/decrypt with shared test vectors (interop with web FE
  and, for the sealed box, with the server's libsodium binding).
- The account's wrapped keys have three forms, each 60 raw bytes under AES-256-GCM: the data key
  under the key-encryption key with empty associated data, the box private key under the data key
  with `breaker-box-privkey-v1`, and the previous data key under the new data key with
  `breaker-prev-dek-v2` + newline + slot version (KeyWrap.kt:previousDekVersionedAad). The purpose strings match the shared vectors.
- Ciphertext at rest; server cannot decrypt without the password (F24, T17) —
  this is not a claim that the password cannot be guessed offline (T25).
- Built in the app: a logout, or a failed store, wipes the stored DEK and box private key through the app's session vault that also clears the keys, so a signed-out phone keeps no account keys at rest. A password login saves its session and also stores the account keys at rest, and does not remove keys a website sign-in stored; only a clear does. Built: a re-login by password unwraps the keys again and stores them.
- A keyless account (no `wrapped_dek` yet) generates and uploads its DEK +
  box keypair exactly once, on its first login after both exist client-side (built: the phone login settles them at rest).

## Depends On
- android (registered in modules.toml)
- android_core (registered in modules.toml)
- shared_api_contracts (registered in modules.toml)
- shared_seal (registered in modules.toml)

## Does Not Own
- Key wrapping of any kind performed server-side — there is none; the server
  never wraps or unwraps a key (server/sync-api)
- Token storage (auth-client)
- Sealing a job result to the owner's public key — that happens server-side,
  in `whisper-server`, using a JVM libsodium binding (ADR-018)

## Test Locations
- Unit (Kotlin): `android/modules/crypto/src/test/kotlin/`, one test class beside each implementation class. Run: `./gradlew :android:modules:crypto:test`
  The KDF, wrapped-key, X25519 and sealed-box vectors are also in the shared file
  `shared/modules/api-contracts/examples/crypto_vectors.json`, proved by `CryptoVectorFileTest`
  and `SealVectorFileTest`.
- Re-encrypt: `AccountKeyReencryptTest` (Kotlin) and
  `tests/unit/shared/api-contracts/test_reencrypt_limits.py` (order, cap and zeroing, read as text).
- Bytes encrypt and decrypt: `AccountKeyBytesTest` (Kotlin) and
  `tests/unit/shared/api-contracts/test_bytes_limits.py` (order, cap, one nonce request and zeroing, read as text).
- Record keys port: `RecordKeysImplTest` (version, seal, open: framing vector one and the ADR-006 negatives)
  and `RecordKeysResealTest` (reseal from version 0 and the stored version, convertSealed with the
  libsodium vectors), over the in-memory vault in `RecordKeysTestRig.kt`.
- Whether a sealed result can be converted: `RecordKeysSealedConvertibleTest`.
- The server's sealed copy opens to a History body: `ServerSealedCopyTest`.
- Contract: `tests/contract/test_crypto_contract.py`. Run: `python3 -m unittest discover -s tests/contract -t tests/contract -p test_crypto_contract.py`
- Every run must report more than 0 tests. A mistyped path or pattern runs nothing and still prints OK.

## Test Requirement
Every test added or touched for this module must be proven to fail loudly:
break the protected behavior on purpose, confirm the test fails and says why,
then restore the code. A test that only ever passes proves nothing. This
applies to every tier and invariant listed above, not only the ones that seem
fragile.

## How This Module Is Built
One engineer owns this module and delivers it as one pull request, working on
one module at a time. The owner does not write the module's code. The owner:
- splits the work into sub-modules and has sub-agents write each one, code and
  tests;
- coordinates and orchestrates those sub-agents, checks every piece of their
  work, and sends back anything that is wrong until it is right;
- convenes a small council of sub-agents to advise on design, risks and tests
  before and during the build;
- hands the finished, checked module directly to the reviewer as a single pull
  request.
The owner's own work is orchestration, checking and correction, not writing
code.

This is how the project's own team builds modules. It is recommended for AI
agents, not required: an outside contributor may write the code themselves
(`.github/CONTRIBUTING.md`).

## Known Gotchas
- An old-version record this device cannot decrypt keeps `prev_wrapped_dek` alive, so the server refuses every password change (409) until it is gone. Tell the user which record is stuck and let them delete it; deleting it clears the block (ADR-006).
- KDF params + test vectors must match the server and web FE (interop); the
  sealed-box construction (libsodium `crypto_box_seal`, no Tink) must match
  `whisper-server`'s JVM binding, pinned by the same cross-platform vectors.
- Bouncy Castle keeps its own internal copies of key material (the private-key
  parameters, the key agreement and the cipher state), and this module cannot zero
  them; it zeroes only the arrays it owns.
- A keyless account's first login uploads its DEK + box keypair exactly
  once — the server refuses a second upload (ADR-006), so a retry after a
  dropped response must check whether the keys already landed before
  regenerating them.
- Do not confuse "first login ever" with "a password change" — both generate
  a fresh DEK + box keypair, but the first is a bootstrap (`POST
  /v1/auth/keys`, no prior wrapped DEK to replace) and the second rides
  `POST /v1/auth/change-password`, which replaces the prior wrapped DEK on
  **every** call, not only one that happens to follow a reset (ADR-006).
- The contract's `encrypted` field is ONE string: nonce || ciphertext || tag, joined and
  base64-encoded together. `toEncryptedText` here still gives three separate base64
  parts; the single string is joined and split by the shared `RecordFrame` (api-contracts),
  which `RecordKeysImpl` uses. Do not build the frame anywhere else.
- `RecordKeysImpl` opens only the stored key version. It reseals a row at the previous version from
  the previous data key while the `CredentialVault` holds it.
- The wrapped data key and the sign-in package plaintext have one byte form each (see
  Interfaces). The website page must build exactly those bytes, so change neither form
  without changing the page and the shared vectors in the same step.
