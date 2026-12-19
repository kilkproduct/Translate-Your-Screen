#!/usr/bin/env python3
"""Line-by-line Python mirror of the Kotlin tokenizer port.

This is NOT sentencepiece; it transliterates DartsTrie.kt,
SentencePieceNormalizer.kt, SentencePieceModel.kt and MarianTokenizer.kt
logic as written, then checks all golden fixtures. Its purpose is to catch
transcription/logic errors in the Kotlin before CI compiles it.
"""
import json, struct, sys

MODEL = "/home/user/model-parts/extracted/zh-en"
FIXTURES = "/home/user/Translate-Your-Screen/app/src/test/resources/marian_fixtures.json"

# ---------------------------------------------------------------- blob load
with open(f"{MODEL}/source.spm", "rb") as f:
    model_bytes = f.read()

def read_varint(data, pos):
    result = 0; shift = 0
    while True:
        b = data[pos]; pos += 1
        result |= (b & 0x7F) << shift
        if not (b & 0x80): return result, pos
        shift += 7

def parse_model(data):
    pieces = []; scores = []; types = []
    charsmap = b""
    add_dummy = remove_extra = escape_ws = True
    treat_suffix = False
    pos = 0
    while pos < len(data):
        tag, pos = read_varint(data, pos)
        field, wire = tag >> 3, tag & 7
        if field == 1 and wire == 2:
            length, pos = read_varint(data, pos)
            inner = data[pos:pos + length]; pos += length
            ip = 0; piece = b""; score = 0.0; ptype = 1
            while ip < len(inner):
                itag, ip = read_varint(inner, ip)
                ifield, iwire = itag >> 3, itag & 7
                if ifield == 1 and iwire == 2:
                    l, ip = read_varint(inner, ip)
                    piece = inner[ip:ip + l]; ip += l
                elif ifield == 2 and iwire == 5:
                    score = struct.unpack("<f", inner[ip:ip + 4])[0]; ip += 4
                elif ifield == 3 and iwire == 0:
                    ptype, ip = read_varint(inner, ip)
                elif iwire == 0: _, ip = read_varint(inner, ip)
                elif iwire == 2:
                    l, ip = read_varint(inner, ip); ip += l
                elif iwire == 5: ip += 4
                elif iwire == 1: ip += 8
            pieces.append(piece.decode("utf-8")); scores.append(score); types.append(ptype)
        elif field == 3 and wire == 2:
            length, pos = read_varint(data, pos)
            inner = data[pos:pos + length]; pos += length
            ip = 0
            while ip < len(inner):
                itag, ip = read_varint(inner, ip)
                ifield, iwire = itag >> 3, itag & 7
                if ifield == 2 and iwire == 2:
                    l, ip = read_varint(inner, ip)
                    charsmap = inner[ip:ip + l]; ip += l
                elif ifield in (3, 4, 5) and iwire == 0:
                    v, ip = read_varint(inner, ip)
                    if ifield == 3: add_dummy = v != 0
                    elif ifield == 4: remove_extra = v != 0
                    else: escape_ws = v != 0
                elif iwire == 0: _, ip = read_varint(inner, ip)
                elif iwire == 2:
                    l, ip = read_varint(inner, ip); ip += l
                elif iwire == 5: ip += 4
                elif iwire == 1: ip += 8
        elif field == 2 and wire == 2:
            length, pos = read_varint(data, pos)
            inner = data[pos:pos + length]; pos += length
            ip = 0
            while ip < len(inner):
                itag, ip = read_varint(inner, ip)
                ifield, iwire = itag >> 3, itag & 7
                if ifield == 24 and iwire == 0:
                    v, ip = read_varint(inner, ip); treat_suffix = v != 0
                elif iwire == 0: _, ip = read_varint(inner, ip)
                elif iwire == 2:
                    l, ip = read_varint(inner, ip); ip += l
                elif iwire == 5: ip += 4
                elif iwire == 1: ip += 8
        elif wire == 0: _, pos = read_varint(data, pos)
        elif wire == 2:
            l, pos = read_varint(data, pos); pos += l
        elif wire == 5: pos += 4
        elif wire == 1: pos += 8
        else: raise SystemExit(f"bad wire {wire}")
    return pieces, scores, types, charsmap, add_dummy, remove_extra, escape_ws, treat_suffix

PIECES, SCORES, TYPES, CHARSMAP, ADD_DUMMY, REMOVE_EXTRA, ESCAPE_WS, TREAT_SUFFIX = parse_model(model_bytes)

# ------------------------------------------------- DartsTrie (normalizer only)
def u32(buf, off): return struct.unpack_from("<I", buf, off)[0]

TRIE_SIZE = u32(CHARSMAP, 0)
assert TRIE_SIZE >= 1024 and (TRIE_SIZE & 0x3FF) == 0 and TRIE_SIZE < len(CHARSMAP) - 4
UNITS = [u32(CHARSMAP, 4 + i * 4) for i in range(TRIE_SIZE // 4)]
STRINGS = CHARSMAP[4 + TRIE_SIZE:]
assert STRINGS and STRINGS[-1] == 0

def at(i):
    if i < 0 or i >= len(UNITS): raise SystemExit(f"trie index {i}")
    return UNITS[i]

def has_leaf(u): return ((u >> 8) & 1) == 1
def leaf_value(u): return u & 0x7FFFFFFF
def label(u): return u & 0x800000FF
def offset(u): return (u >> 10) << (8 if (u & 0x200) else 0)

class Walk:
    def __init__(self, node_pos=0, key_pos=0):
        self.node_pos = node_pos
        self.key_pos = key_pos

def traverse(key, walk, end):
    """DartsTrie.traverse: processes key[walk.key_pos, end)."""
    nid = walk.node_pos
    unit = at(nid)
    while walk.key_pos < end:
        k = key[walk.key_pos]
        nid = nid ^ offset(unit) ^ k
        unit = at(nid)
        if label(unit) != k: return -2
        walk.node_pos = nid
        walk.key_pos += 1
    if not has_leaf(unit): return -1
    return leaf_value(at(nid ^ offset(unit)))

def common_prefix_search(key, frm, length, max_results):
    """DartsTrie.commonPrefixSearch (flat [value, len] pairs)."""
    results = []
    node_pos = 0
    unit = at(node_pos)
    node_pos = node_pos ^ offset(unit)
    i = 0
    while i < length:
        k = key[frm + i]
        node_pos = node_pos ^ k
        unit = at(node_pos)
        if label(unit) != k: break
        node_pos = node_pos ^ offset(unit)
        if has_leaf(unit) and len(results) < max_results:
            results.append(leaf_value(at(node_pos)))
            results.append(i + 1)
        i += 1
    return results

# ------------------------------------------------- PieceTrie (PieceTrie.kt)
class PieceTrie:
    def __init__(self, slots, leaves):
        self.slots = slots
        self.leaves = leaves
        self.mask = len(slots) - 1

    @staticmethod
    def slot_for(edge, mask):
        h = (edge * 0x9E3779B9) & 0xFFFFFFFF
        h ^= h >> 15
        return (h >> 1) & mask

    def traverse(self, key, walk, end):
        node = walk.node_pos
        while walk.key_pos < end:
            edge = ((node << 8) | (key[walk.key_pos] & 0xFF)) & 0xFFFFFFFF
            index = self.slot_for(edge, self.mask)
            child = -1
            while True:
                entry = self.slots[index]
                if entry == 0:
                    break
                if ((entry >> 32) & 0xFFFFFFFF) - 1 == edge:
                    child = entry & 0xFFFFFFFF
                    break
                index = (index + 1) & self.mask
            if child < 0:
                return -2
            node = child
            walk.node_pos = node
            walk.key_pos += 1
        return self.leaves[node] if node < len(self.leaves) else -1


def build_piece_trie(pieces):
    children = {}
    node_count = 1
    leaves = [-1] * 64

    def ensure(node):
        while node >= len(leaves):
            leaves.extend([-1] * len(leaves))

    for pid, piece in enumerate(pieces):
        if not piece:
            continue
        node = 0
        for b in piece.encode("utf-8"):
            edge = ((node << 8) | b) & 0xFFFFFFFF
            if edge in children:
                node = children[edge]
            else:
                node = node_count
                children[edge] = node
                node_count += 1
            ensure(node)
        ensure(node)
        if leaves[node] == -1:
            leaves[node] = pid
    assert node_count < (1 << 23)
    capacity = 16
    while capacity < len(children) * 2:
        capacity <<= 1
    slots = [0] * capacity
    mask = capacity - 1
    for edge, child in children.items():
        index = PieceTrie.slot_for(edge, mask)
        while slots[index] != 0:
            index = (index + 1) & mask
        slots[index] = (((edge + 1) & 0xFFFFFFFF) << 32) | (child & 0xFFFFFFFF)
    return PieceTrie(slots, leaves[:node_count])


# ------------------------------------------------- SentencePieceNormalizer.kt
ASCII_SPACE = b" "
SPACE_SYMBOL = b"\xe2\x96\x81"  # U+2581
REPLACEMENT = b"\xef\xbf\xbd"
MAX_TRIE_RESULTS = 32

def one_char_len(c):
    if c < 0x80: return 1
    if (c >> 5) == 0x6: return 2
    if (c >> 4) == 0xE: return 3
    if (c >> 3) == 0xF: return 4
    return 1

def is_valid_utf8_first(b0, buf, frm):
    if b0 < 0x80: ln = 1
    elif 0xC2 <= b0 <= 0xDF: ln = 2
    elif 0xE0 <= b0 <= 0xEF: ln = 3
    elif 0xF0 <= b0 <= 0xF4: ln = 4
    else: return False, 0
    if frm + ln > len(buf): return False, 0
    cp = b0 & (0x7F >> ln)
    for i in range(1, ln):
        bi = buf[frm + i]
        if bi & 0xC0 != 0x80: return False, 0
        cp = (cp << 6) | (bi & 0x3F)
    if ln == 1: ok = True
    elif ln == 2: ok = cp >= 0x80
    elif ln == 3: ok = cp >= 0x800 and not (0xD800 <= cp <= 0xDFFF)
    else: ok = 0x10000 <= cp <= 0x10FFFF
    return ok, ln

def normalize_prefix(inp, frm):
    if frm >= len(inp): return b"", 0
    longest_length = 0; longest_value = 0
    results = common_prefix_search(inp, frm, len(inp) - frm, MAX_TRIE_RESULTS)
    k = 0
    while k + 1 < len(results):
        value = results[k]; length = results[k + 1]
        if longest_length == 0 or length > longest_length:
            longest_length = length; longest_value = value
        k += 2
    if longest_length == 0 or longest_length > len(inp) - frm or longest_value >= len(STRINGS):
        ok, ln = is_valid_utf8_first(inp[frm], inp, frm)
        if not ok:
            return REPLACEMENT, 1
        ln = min(one_char_len(inp[frm]), len(inp) - frm)
        return inp[frm:frm + ln], ln
    end = longest_value
    while end < len(STRINGS) and STRINGS[end] != 0: end += 1
    assert end < len(STRINGS)
    return STRINGS[longest_value:end], longest_length

def normalize(text):
    """SentencePieceNormalizer.normalize as written in Kotlin."""
    b = text.encode("utf-8")
    if not b: return ""
    rest = 0
    if REMOVE_EXTRA:
        while rest < len(b):
            t, c = normalize_prefix(b, rest)
            if t != ASCII_SPACE: break
            rest += c
        if rest >= len(b): return ""
    symbol = SPACE_SYMBOL if ESCAPE_WS else ASCII_SPACE
    out = bytearray()
    if not TREAT_SUFFIX and ADD_DUMMY: out += symbol
    is_prev_space = REMOVE_EXTRA
    while rest < len(b):
        sp, consumed = normalize_prefix(b, rest)
        start = 0
        if is_prev_space:
            while start < len(sp) and sp[start] == 0x20: start += 1
        if start < len(sp):
            for n in range(start, len(sp)):
                if sp[n] == 0x20: out += symbol
                else: out.append(sp[n])
            is_prev_space = sp[-1] == 0x20
        rest += consumed
        if not REMOVE_EXTRA: is_prev_space = False
    raw = bytes(out)
    if REMOVE_EXTRA:
        while len(raw) >= len(symbol) and raw[-len(symbol):] == symbol:
            raw = raw[:-len(symbol)]
    if TREAT_SUFFIX and ADD_DUMMY: raw += symbol
    return raw.decode("utf-8")

# ------------------------------------------------- SentencePieceModel.kt
TYPE_NORMAL, TYPE_USER_DEFINED, TYPE_UNUSED = 1, 5, 4  # ModelProto enum: UNUSED=4, USER_DEFINED=5
UNK_PENALTY, SCORE_RESET = 10.0, 100000.0
PIECE_TO_ID = {}
for i, p in enumerate(PIECES):
    PIECE_TO_ID.setdefault(p, i)
UNK_ID = PIECES.index("<unk>") if "<unk>" in PIECES else 0
MIN_SCORE = min(s for s, t in zip(SCORES, TYPES) if t == TYPE_NORMAL)

PIECE_TRIE = build_piece_trie(PIECES)


def encode_normalized(normalized):
    """SentencePieceModel.encodeNormalized as written in Kotlin."""
    data = normalized.encode("utf-8")
    size = len(data)
    if size == 0: return []
    best_score = [0.0] * (size + 1)
    best_start = [-1] * (size + 1)
    best_id = [-1] * (size + 1)
    unk_score = MIN_SCORE - UNK_PENALTY
    starts_at = 0
    max_frontier = 0
    while starts_at < size:
        walk = Walk(0, starts_at)
        score_till_here = best_score[starts_at]
        if score_till_here < -SCORE_RESET or score_till_here > SCORE_RESET:
            offset_v = score_till_here
            i = starts_at
            while i <= max_frontier:
                if i == starts_at or best_start[i] != -1:
                    best_score[i] -= offset_v
                i += 1
            score_till_here = 0.0
        has_single_node = False
        mblen = min(one_char_len(data[starts_at]), size - starts_at)
        while walk.key_pos < size:
            ret = PIECE_TRIE.traverse(data, walk, walk.key_pos + 1)
            if ret == -2: break
            if 0 <= ret < len(PIECES):
                if TYPES[ret] == TYPE_UNUSED: continue
                if walk.key_pos > max_frontier: max_frontier = walk.key_pos
                length = walk.key_pos - starts_at
                piece_score = (0.1 * (length - 1)) if TYPES[ret] == TYPE_USER_DEFINED else SCORES[ret]
                candidate = piece_score + score_till_here
                if best_start[walk.key_pos] == -1 or candidate > best_score[walk.key_pos]:
                    best_score[walk.key_pos] = candidate
                    best_start[walk.key_pos] = starts_at
                    best_id[walk.key_pos] = ret
                if not has_single_node and length == mblen:
                    has_single_node = True
        if not has_single_node:
            if starts_at + mblen > max_frontier: max_frontier = starts_at + mblen
            candidate = unk_score + score_till_here
            at_pos = starts_at + mblen
            if best_start[at_pos] == -1 or candidate > best_score[at_pos]:
                best_score[at_pos] = candidate
                best_start[at_pos] = starts_at
                best_id[at_pos] = UNK_ID
        starts_at += mblen
    ids = []
    ends_at = size
    while ends_at > 0:
        start = best_start[ends_at]
        assert start >= 0 and start < ends_at, "no path"
        ids.append(best_id[ends_at])
        ends_at = start
    ids.reverse()
    return ids

# ------------------------------------------------- MarianTokenizer.kt
with open(f"{MODEL}/vocab.json") as f:
    VOCAB = json.load(f)
assert len(VOCAB) == max(VOCAB.values()) + 1, "vocab ids not contiguous"
ID_TO_TOKEN = [""] * (max(VOCAB.values()) + 1)
for t, i in VOCAB.items():
    assert ID_TO_TOKEN[i] == "", "dup id"
    ID_TO_TOKEN[i] = t
UNKNOWN_ID = VOCAB.get("<unk>", 1)
EOS_ID = VOCAB.get("</s>", 0)
MAX_SOURCE_TOKENS = 512

def encode_source(text):
    spm_ids = encode_normalized(normalize(text))
    usable = min(len(spm_ids), MAX_SOURCE_TOKENS - 1)
    out = [VOCAB.get(PIECES[i], UNKNOWN_ID) for i in spm_ids[:usable]]
    out.append(EOS_ID)
    return out

def decode(ids):
    sb = "".join(ID_TO_TOKEN[i] for i in ids if 0 <= i < len(ID_TO_TOKEN))
    return sb.replace("▁", " ").strip()

# ---------------------------------------------------------------- fixtures
with open(FIXTURES) as f:
    cases = json.load(f)["cases"]

failures = 0
for c in cases:
    pieces = [PIECES[i] for i in encode_normalized(normalize(c["input"]))]
    if pieces != c["srcPieces"]:
        failures += 1
        print("PIECES MISMATCH", repr(c["input"]))
        print("  mirror:", pieces)
        print("  golden:", c["srcPieces"])
    ids = encode_source(c["input"])
    if ids != c["srcIds"]:
        failures += 1
        print("IDS MISMATCH", repr(c["input"]), ids[:8], c["srcIds"][:8])
    text = decode(c["outputIds"])
    if text != c["output"]:
        failures += 1
        print("DECODE MISMATCH", repr(c["output"]), repr(text))

print(f"{len(cases) - failures}/{len(cases) * 3} checks passed" if failures else f"ALL {len(cases) * 3} checks passed (pieces, ids, decode)")
sys.exit(1 if failures else 0)
