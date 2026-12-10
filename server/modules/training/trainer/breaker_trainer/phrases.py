"""What the phone expects of a user keyword model, written out from the phone's code.

The phone's own rules live in android/modules/stt-ondevice (FixedPhrases, ExtractionProfiles
KEYWORD, EntryRules, KeywordTokenFile). The trainer cannot import them; the training
service's ArchiveCheck carries the same copy, and both are checked again by the phone.
"""

MARK = "▁"  # the tokeniser's word marker

# The fixed phrases as token lists (FixedPhrases.WAKE, SEND, SEND_NO_APOSTROPHE).
WAKE = (MARK + "B", "RE", "A", "K", "ER", MARK + "B", "RE", "A", "K", "ER")
SEND = (MARK + "AND", MARK + "I", "'", "M", MARK + "GO", "NE")
SEND_NO_APOSTROPHE = (MARK + "AND", MARK + "I", "M", MARK + "GO", "NE")

# Every token those lines use; tokens.txt must hold each one.
PHRASE_TOKENS = frozenset(WAKE + SEND + SEND_NO_APOSTROPHE)

# The four files of a user keyword model, each exactly one folder deep in the archive.
ENCODER = "encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
DECODER = "decoder-epoch-12-avg-2-chunk-16-left-64.onnx"
JOINER = "joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
TOKENS = "tokens.txt"
MODEL_FILES = (ENCODER, DECODER, JOINER, TOKENS)

# The folder the four files sit in. Any single relative name is accepted by the phone.
ARCHIVE_FOLDER = "user-kws"

# The phone's limits (ExtractionProfiles KEYWORD, EntryRules) and the service's cap.
MIB = 1024 * 1024
MAX_ENTRIES = 32
MAX_ENTRY_BYTES = 16 * MIB
MAX_WRITTEN_BYTES = 8 * MIB
MAX_STREAM_BYTES = 32 * MIB
MAX_PATH_LENGTH = 128
MAX_DEPTH = 4
MAX_MODEL_BYTES = 33554432  # TrainingContract.MAX_MODEL_BYTES


def tokens_of(text):
    """The phone's token-line rule (KeywordTokenFile): the token, the last space, then digits."""
    tokens = set()
    for line in text.splitlines():
        cut = line.rfind(" ")
        if cut <= 0:
            continue
        number = line[cut + 1:]
        if not number or not all("0" <= c <= "9" for c in number):
            continue
        tokens.add(line[:cut])
    return tokens


def token_ids(text):
    """token -> id from a tokens.txt, by the same line rule; a token listed twice is refused."""
    ids = {}
    for line in text.splitlines():
        cut = line.rfind(" ")
        if cut <= 0:
            continue
        number = line[cut + 1:]
        if not number or not all("0" <= c <= "9" for c in number):
            continue
        token = line[:cut]
        if token in ids:
            raise ValueError("tokens.txt lists a token twice")
        ids[token] = int(number)
    return ids
