//! Light Sticks Broadcast Protocol (LSBP), version 1.
//!
//! Codec for the messages defined in `docs/protocol_v1.md` plus the pure
//! stick-side logic ([`stick`], [`power`], [`fade`]). No BLE, no allocation: the
//! firmware feeds raw advertising data in and gets decisions out.

#![cfg_attr(not(test), no_std)]

use core::marker::PhantomData;

pub mod fade;
pub mod power;
pub mod stick;

/// Company ID carrying LSBP messages (3.3).
pub const COMPANY_ID: u16 = 0xFFFF;
/// `LS` (4.2).
pub const MAGIC: [u8; 2] = *b"LS";
pub const VERSION: u8 = 0x01;
pub const HEADER_LEN: usize = 4;

/// AD type of Manufacturer Specific Data.
pub const AD_TYPE_MANUFACTURER_DATA: u8 = 0xFF;

/// `SET_COLOR` record ID addressing every stick (2.2).
pub const BROADCAST_ID: u16 = 0xFFFF;

/// Message types (10.1).
pub mod msg_type {
    pub const SET_COLOR: u8 = 0x01;
    pub const SET_ID: u8 = 0x02;
    pub const PING: u8 = 0x10;
}

/// Stick models (10.2).
pub mod model {
    pub const METER: u8 = 0x01;
    pub const HALF: u8 = 0x02;
}

/// `Battery` value meaning "unknown" (10.3).
pub const BATTERY_UNKNOWN: u8 = 255;

/// Public BLE address in display order: `AA:BB:CC:DD:EE:FF` is
/// `[0xAA, 0xBB, 0xCC, 0xDD, 0xEE, 0xFF]` (4.6).
pub type Mac = [u8; 6];

/// Whether `id` may be assigned to a stick (2.2).
pub const fn is_assignable_id(id: u16) -> bool {
    id != 0x0000 && id != BROADCAST_ID
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Hash)]
pub struct Rgb {
    pub r: u8,
    pub g: u8,
    pub b: u8,
}

impl Rgb {
    pub const BLACK: Rgb = Rgb::new(0, 0, 0);

    pub const fn new(r: u8, g: u8, b: u8) -> Self {
        Self { r, g, b }
    }
}

/// Fixed-length record of a message type.
pub trait Record: Sized {
    const TYPE: u8;
    const LEN: usize;

    /// `bytes.len() == Self::LEN`.
    fn decode(bytes: &[u8]) -> Self;

    /// `out.len() == Self::LEN`.
    fn encode(&self, out: &mut [u8]);
}

/// `SET_COLOR` record (4.5).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct SetColor {
    pub id: u16,
    pub color: Rgb,
}

impl Record for SetColor {
    const TYPE: u8 = msg_type::SET_COLOR;
    const LEN: usize = 5;

    fn decode(b: &[u8]) -> Self {
        Self {
            id: u16::from_le_bytes([b[0], b[1]]),
            color: Rgb::new(b[2], b[3], b[4]),
        }
    }

    fn encode(&self, out: &mut [u8]) {
        out[0..2].copy_from_slice(&self.id.to_le_bytes());
        out[2] = self.color.r;
        out[3] = self.color.g;
        out[4] = self.color.b;
    }
}

/// `SET_ID` record (4.6). `new_id` is raw: check it with
/// [`is_assignable_id`] before use.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct SetId {
    pub mac: Mac,
    pub new_id: u16,
}

impl Record for SetId {
    const TYPE: u8 = msg_type::SET_ID;
    const LEN: usize = 8;

    fn decode(b: &[u8]) -> Self {
        let mut mac = [0; 6];
        mac.copy_from_slice(&b[0..6]);
        Self {
            mac,
            new_id: u16::from_le_bytes([b[6], b[7]]),
        }
    }

    fn encode(&self, out: &mut [u8]) {
        out[0..6].copy_from_slice(&self.mac);
        out[6..8].copy_from_slice(&self.new_id.to_le_bytes());
    }
}

/// `PING` record (4.7).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Ping {
    pub id: u16,
    pub model: u8,
    pub fw: u8,
    pub color: Rgb,
    pub battery: u8,
}

impl Record for Ping {
    const TYPE: u8 = msg_type::PING;
    const LEN: usize = 8;

    fn decode(b: &[u8]) -> Self {
        Self {
            id: u16::from_le_bytes([b[0], b[1]]),
            model: b[2],
            fw: b[3],
            color: Rgb::new(b[4], b[5], b[6]),
            battery: b[7],
        }
    }

    fn encode(&self, out: &mut [u8]) {
        out[0..2].copy_from_slice(&self.id.to_le_bytes());
        out[2] = self.model;
        out[3] = self.fw;
        out[4] = self.color.r;
        out[5] = self.color.g;
        out[6] = self.color.b;
        out[7] = self.battery;
    }
}

/// Length of a `PING` message (5).
pub const PING_MESSAGE_LEN: usize = HEADER_LEN + Ping::LEN;

impl Ping {
    pub fn to_message(&self) -> [u8; PING_MESSAGE_LEN] {
        let mut out = [0; PING_MESSAGE_LEN];
        encode(core::slice::from_ref(self), &mut out).expect("PING fits its buffer");
        out
    }
}

/// Records of a message in transmission order; an incomplete trailing
/// record is skipped (4.3, rule 4).
#[derive(Clone, Debug)]
pub struct Records<'a, T> {
    body: &'a [u8],
    _record: PhantomData<T>,
}

impl<'a, T: Record> Records<'a, T> {
    fn new(body: &'a [u8]) -> Self {
        Self {
            body,
            _record: PhantomData,
        }
    }
}

impl<T: Record> Iterator for Records<'_, T> {
    type Item = T;

    fn next(&mut self) -> Option<T> {
        if self.body.len() < T::LEN {
            return None;
        }
        let (record, rest) = self.body.split_at(T::LEN);
        self.body = rest;
        Some(T::decode(record))
    }

    fn size_hint(&self) -> (usize, Option<usize>) {
        let n = self.body.len() / T::LEN;
        (n, Some(n))
    }
}

impl<T: Record> ExactSizeIterator for Records<'_, T> {}

#[derive(Clone, Debug)]
pub enum Message<'a> {
    SetColor(Records<'a, SetColor>),
    SetId(Records<'a, SetId>),
    Ping(Records<'a, Ping>),
}

/// Why a message was dropped without processing (4.3).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Discard {
    TooShort,
    BadMagic,
    BadVersion,
    UnknownType,
}

/// Parses an LSBP message: the Manufacturer Specific Data value after the
/// Company ID (3.3).
pub fn parse(message: &[u8]) -> Result<Message<'_>, Discard> {
    if message.len() < HEADER_LEN {
        return Err(Discard::TooShort);
    }
    if message[0..2] != MAGIC {
        return Err(Discard::BadMagic);
    }
    if message[2] != VERSION {
        return Err(Discard::BadVersion);
    }
    let body = &message[HEADER_LEN..];
    match message[3] {
        msg_type::SET_COLOR => Ok(Message::SetColor(Records::new(body))),
        msg_type::SET_ID => Ok(Message::SetId(Records::new(body))),
        msg_type::PING => Ok(Message::Ping(Records::new(body))),
        _ => Err(Discard::UnknownType),
    }
}

/// Writes a message with `records` into `out`; returns its length, or
/// `None` if it does not fit.
pub fn encode<T: Record>(records: &[T], out: &mut [u8]) -> Option<usize> {
    let len = HEADER_LEN + records.len() * T::LEN;
    let out = out.get_mut(..len)?;
    out[0..2].copy_from_slice(&MAGIC);
    out[2] = VERSION;
    out[3] = T::TYPE;
    for (record, chunk) in records.iter().zip(out[HEADER_LEN..].chunks_exact_mut(T::LEN)) {
        record.encode(chunk);
    }
    Some(len)
}

/// Finds the LSBP message in raw advertising data: the value of the first
/// Manufacturer Specific Data structure with Company ID `0xFFFF`. Other AD
/// structures are skipped (3.3). Malformed data yields `None`.
pub fn find_message(adv_data: &[u8]) -> Option<&[u8]> {
    let mut rest = adv_data;
    while let Some((&len, tail)) = rest.split_first() {
        let len = len as usize;
        if len == 0 || len > tail.len() {
            return None;
        }
        let (structure, next) = tail.split_at(len);
        if structure[0] == AD_TYPE_MANUFACTURER_DATA
            && structure.len() >= 3
            && u16::from_le_bytes([structure[1], structure[2]]) == COMPANY_ID
        {
            return Some(&structure[3..]);
        }
        rest = next;
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ping_round_trip() {
        let ping = Ping {
            id: 0x1234,
            model: model::METER,
            fw: 1,
            color: Rgb::new(0x10, 0x20, 0x30),
            battery: BATTERY_UNKNOWN,
        };
        let msg = ping.to_message();
        assert_eq!(msg, [0x4C, 0x53, 0x01, 0x10, 0x34, 0x12, 0x01, 0x01, 0x10, 0x20, 0x30, 0xFF]);
        let Ok(Message::Ping(mut records)) = parse(&msg) else {
            panic!("not a ping");
        };
        assert_eq!(records.next(), Some(ping));
        assert_eq!(records.next(), None);
    }

    #[test]
    fn encode_rejects_small_buffer() {
        let rec = SetColor { id: 1, color: Rgb::BLACK };
        assert_eq!(encode(&[rec, rec], &mut [0; 13]), None);
        assert_eq!(encode(&[rec, rec], &mut [0; 14]), Some(14));
    }

    #[test]
    fn assignable_ids() {
        assert!(!is_assignable_id(0x0000));
        assert!(is_assignable_id(0x0001));
        assert!(is_assignable_id(0xFFFE));
        assert!(!is_assignable_id(0xFFFF));
    }
}
