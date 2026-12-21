//! Minimal protobuf wire-format reader for the SentencePiece `ModelProto`
//! fields this app consumes. Direct port of `ProtoReader` from the previous
//! Kotlin implementation (which itself follows Google SentencePiece,
//! Apache-2.0, see licenses/NOTICE.md).

pub const WIRE_VARINT: u8 = 0;
pub const WIRE_FIXED64: u8 = 1;
pub const WIRE_LEN: u8 = 2;
pub const WIRE_FIXED32: u8 = 5;

pub struct ProtoReader<'a> {
    data: &'a [u8],
    pos: usize,
}

impl<'a> ProtoReader<'a> {
    pub fn new(data: &'a [u8]) -> Self {
        Self { data, pos: 0 }
    }

    pub fn at_end(&self) -> bool {
        self.pos >= self.data.len()
    }

    pub fn read_varint(&mut self) -> Result<u64, String> {
        let mut result: u64 = 0;
        let mut shift = 0;
        loop {
            if self.pos >= self.data.len() {
                return Err("Truncated protobuf varint".into());
            }
            let b = self.data[self.pos];
            self.pos += 1;
            result |= ((b & 0x7F) as u64) << shift;
            if b & 0x80 == 0 {
                return Ok(result);
            }
            shift += 7;
            if shift >= 64 {
                return Err("Malformed protobuf varint".into());
            }
        }
    }

    pub fn read_tag(&mut self) -> Result<(u32, u8), String> {
        let tag = self.read_varint()?;
        Ok(((tag >> 3) as u32, (tag & 7) as u8))
    }

    pub fn read_fixed32(&mut self) -> Result<u32, String> {
        if self.pos + 4 > self.data.len() {
            return Err("Truncated protobuf fixed32".into());
        }
        let v = u32::from_le_bytes([
            self.data[self.pos],
            self.data[self.pos + 1],
            self.data[self.pos + 2],
            self.data[self.pos + 3],
        ]);
        self.pos += 4;
        Ok(v)
    }

    pub fn read_length_delimited(&mut self) -> Result<&'a [u8], String> {
        let length = self.read_varint()? as usize;
        if self.pos + length > self.data.len() {
            return Err("Truncated protobuf payload".into());
        }
        let out = &self.data[self.pos..self.pos + length];
        self.pos += length;
        Ok(out)
    }

    pub fn skip(&mut self, wire: u8) -> Result<(), String> {
        match wire {
            WIRE_VARINT => {
                self.read_varint()?;
            }
            WIRE_FIXED64 => {
                if self.pos + 8 > self.data.len() {
                    return Err("Truncated protobuf fixed64".into());
                }
                self.pos += 8;
            }
            WIRE_LEN => {
                self.read_length_delimited()?;
            }
            WIRE_FIXED32 => {
                self.read_fixed32()?;
            }
            other => return Err(format!("Unsupported protobuf wire type {other}")),
        }
        Ok(())
    }
}

/// Little-endian uint32 read from a byte slice.
pub fn u32_at(data: &[u8], offset: usize) -> u32 {
    u32::from_le_bytes([data[offset], data[offset + 1], data[offset + 2], data[offset + 3]])
}
