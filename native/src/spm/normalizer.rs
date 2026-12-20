//! SentencePiece precompiled normalizer (nmt_nfkc) — port of the previous
//! Kotlin `SentencePieceNormalizer`, itself a port of sentencepiece's
//! `normalizer.cc` (Apache-2.0, see licenses/NOTICE.md).
//!
//! The blob layout is `<uint32 LE trie size><darts units><NUL-terminated
//! replacement strings>`; rules apply longest-match-first over UTF-8 bytes,
//! with dummy-prefix and whitespace handling exactly as the reference.

use super::proto::u32_at;
use super::trie::DartsTrie;

const MAX_TRIE_RESULTS: usize = 32; // Normalizer::kMaxTrieResultsSize
const ASCII_SPACE: [u8; 1] = [b' '];
const SPACE_SYMBOL: [u8; 3] = [0xE2, 0x96, 0x81]; // U+2581
const REPLACEMENT_CHAR: [u8; 3] = [0xEF, 0xBF, 0xBD]; // U+FFFD

pub struct SentencePieceNormalizer {
    trie: DartsTrie,
    strings: Vec<u8>,
    add_dummy_prefix: bool,
    remove_extra_whitespaces: bool,
    escape_whitespaces: bool,
    treat_whitespace_as_suffix: bool,
}

struct Prefix {
    text: Vec<u8>,
    consumed: usize,
}

impl SentencePieceNormalizer {
    pub fn new(
        precompiled_charsmap: &[u8],
        add_dummy_prefix: bool,
        remove_extra_whitespaces: bool,
        escape_whitespaces: bool,
        treat_whitespace_as_suffix: bool,
    ) -> Result<Self, String> {
        if precompiled_charsmap.len() <= 4 {
            return Err("precompiled_charsmap is too small".into());
        }
        let trie_size = u32_at(precompiled_charsmap, 0) as usize;
        if trie_size < 1024 || trie_size & 0x3FF != 0 {
            return Err("precompiled_charsmap trie size is not a multiple of 1024".into());
        }
        if trie_size >= precompiled_charsmap.len() - 4 {
            return Err("precompiled_charsmap trie size exceeds the blob".into());
        }
        let mut units = Vec::with_capacity(trie_size / 4);
        let mut at = 4;
        while at < 4 + trie_size {
            units.push(u32_at(precompiled_charsmap, at) as i32);
            at += 4;
        }
        let strings = precompiled_charsmap[4 + trie_size..].to_vec();
        if strings.is_empty() || *strings.last().unwrap() != 0 {
            return Err("precompiled_charsmap string block must be NUL terminated".into());
        }
        Ok(Self {
            trie: DartsTrie::new(units),
            strings,
            add_dummy_prefix,
            remove_extra_whitespaces,
            escape_whitespaces,
            treat_whitespace_as_suffix,
        })
    }

    /// Normalizes a UTF-8 string exactly like `Normalizer::Normalize`.
    pub fn normalize(&self, input: &str) -> Result<String, String> {
        let bytes = input.as_bytes();
        if bytes.is_empty() {
            return Ok(String::new());
        }
        let mut rest = 0usize;

        if self.remove_extra_whitespaces {
            while rest < bytes.len() {
                let prefix = self.normalize_prefix(bytes, rest)?;
                if prefix.text != ASCII_SPACE {
                    break;
                }
                rest += prefix.consumed;
            }
            if rest >= bytes.len() {
                return Ok(String::new());
            }
        }

        let symbol: &[u8] = if self.escape_whitespaces {
            &SPACE_SYMBOL
        } else {
            &ASCII_SPACE
        };
        let mut out: Vec<u8> = Vec::with_capacity(bytes.len() + 3);
        if !self.treat_whitespace_as_suffix && self.add_dummy_prefix {
            out.extend_from_slice(symbol);
        }

        let mut is_prev_space = self.remove_extra_whitespaces;
        while rest < bytes.len() {
            let prefix = self.normalize_prefix(bytes, rest)?;
            let sp = &prefix.text;
            let mut start = 0usize;
            if is_prev_space {
                while start < sp.len() && sp[start] == b' ' {
                    start += 1;
                }
            }
            if start < sp.len() {
                for &byte in &sp[start..] {
                    if byte == b' ' {
                        out.extend_from_slice(symbol);
                    } else {
                        out.push(byte);
                    }
                }
                is_prev_space = sp[sp.len() - 1] == b' ';
            }
            rest += prefix.consumed;
            if !self.remove_extra_whitespaces {
                is_prev_space = false;
            }
        }

        if self.remove_extra_whitespaces {
            while out.len() >= symbol.len() && out[out.len() - symbol.len()..] == *symbol {
                out.truncate(out.len() - symbol.len());
            }
        }
        if self.treat_whitespace_as_suffix && self.add_dummy_prefix {
            out.extend_from_slice(symbol);
        }
        String::from_utf8(out).map_err(|_| "normalizer produced invalid UTF-8".to_string())
    }

    fn normalize_prefix(&self, input: &[u8], from: usize) -> Result<Prefix, String> {
        if from >= input.len() {
            return Ok(Prefix {
                text: Vec::new(),
                consumed: 0,
            });
        }
        let mut longest_length = 0usize;
        let mut longest_value = 0usize;
        let results = self.trie.common_prefix_search(input, from, input.len() - from, MAX_TRIE_RESULTS)?;
        let mut k = 0usize;
        while k + 1 < results.len() {
            let value = results[k];
            let length = results[k + 1];
            if longest_length == 0 || (length as usize) > longest_length {
                longest_length = length as usize;
                longest_value = value.max(0) as usize;
            }
            k += 2;
        }
        if longest_length == 0
            || longest_length > input.len() - from
            || longest_value >= self.strings.len()
        {
            if !is_valid_utf8_first_sequence(input, from) {
                return Ok(Prefix {
                    text: REPLACEMENT_CHAR.to_vec(),
                    consumed: 1,
                });
            }
            let char_len = one_char_len(input[from]);
            let take = char_len.min(input.len() - from);
            return Ok(Prefix {
                text: input[from..from + take].to_vec(),
                consumed: take,
            });
        }
        let mut end = longest_value;
        while end < self.strings.len() && self.strings[end] != 0 {
            end += 1;
        }
        if end >= self.strings.len() {
            return Err("precompiled_charsmap replacement is not NUL terminated".into());
        }
        Ok(Prefix {
            text: self.strings[longest_value..end].to_vec(),
            consumed: longest_length,
        })
    }
}

/// First UTF-8 sequence length of the byte at `p` (`string_util::OneCharLen`).
pub fn one_char_len(p: u8) -> usize {
    if p < 0x80 {
        1
    } else if p >> 5 == 0x6 {
        2
    } else if p >> 4 == 0xE {
        3
    } else if p >> 3 == 0xF {
        4
    } else {
        1
    }
}

/// Strictly validates the first UTF-8 sequence (RFC 3629: no overlong
/// encodings, no surrogates, no values above U+10FFFF).
pub fn is_valid_utf8_first_sequence(input: &[u8], from: usize) -> bool {
    let b0 = input[from];
    let len = if b0 < 0x80 {
        1
    } else if (0xC2..=0xDF).contains(&b0) {
        2
    } else if (0xE0..=0xEF).contains(&b0) {
        3
    } else if (0xF0..=0xF4).contains(&b0) {
        4
    } else {
        return false;
    };
    if from + len > input.len() {
        return false;
    }
    let mut code_point = (b0 & (0x7F >> len)) as u32;
    for i in 1..len {
        let bi = input[from + i];
        if bi & 0xC0 != 0x80 {
            return false;
        }
        code_point = (code_point << 6) | (bi & 0x3F) as u32;
    }
    match len {
        1 => true,
        2 => code_point >= 0x80,
        3 => code_point >= 0x800 && !(0xD800..=0xDFFF).contains(&code_point),
        _ => (0x10000..=0x10_FFFF).contains(&code_point),
    }
}
