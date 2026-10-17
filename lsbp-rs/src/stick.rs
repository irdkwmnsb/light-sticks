//! Stick-side behaviour (protocol section 6) as pure state transitions.

use crate::{is_assignable_id, Mac, Message, Ping, Rgb, BROADCAST_ID};

/// What a handled message changed.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct Changes {
    pub color: bool,
    pub id: bool,
}

/// State of one stick (6.1).
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Stick {
    pub mac: Mac,
    pub id: u16,
    pub color: Rgb,
}

impl Stick {
    /// State after boot (6.2): stored ID, all pixels off.
    pub fn new(mac: Mac, id: u16) -> Self {
        Self {
            mac,
            id,
            color: Rgb::BLACK,
        }
    }

    /// Applies a parsed message (6.3).
    pub fn handle(&mut self, message: Message<'_>) -> Changes {
        let mut changes = Changes::default();
        match message {
            Message::SetColor(records) => {
                let id = self.id;
                let applicable = records.filter(|r| r.id == id || r.id == BROADCAST_ID).last();
                if let Some(record) = applicable {
                    if record.color != self.color {
                        self.color = record.color;
                        changes.color = true;
                    }
                }
            }
            Message::SetId(mut records) => {
                let mac = self.mac;
                if let Some(record) = records.find(|r| r.mac == mac) {
                    if is_assignable_id(record.new_id) && record.new_id != self.id {
                        self.id = record.new_id;
                        changes.id = true;
                    }
                }
            }
            // Pings of other sticks are ignored (6.3).
            Message::Ping(_) => {}
        }
        changes
    }

    pub fn ping(&self, model: u8, fw: u8, battery: u8) -> Ping {
        Ping {
            id: self.id,
            model,
            fw,
            color: self.color,
            battery,
        }
    }
}

/// Maps a random word onto the assignable range `0x0001..=0xFFFE` (6.2).
pub fn random_id(random: u32) -> u16 {
    (random % 0xFFFE) as u16 + 1
}

/// Rate-limits ID writes to non-volatile memory (section 9, flash wear).
///
/// The ID is persisted only after it has stayed the same for `quiet_ms`,
/// so a stream of alternating `SET_ID`s costs no writes until it stops,
/// and then exactly one. Unchanged IDs are never written (6.3).
#[derive(Clone, Debug)]
pub struct IdPersistence {
    stored: u16,
    last_seen: u16,
    changed_at_ms: u64,
    quiet_ms: u64,
}

impl IdPersistence {
    pub fn new(stored: u16, quiet_ms: u64) -> Self {
        Self {
            stored,
            last_seen: stored,
            changed_at_ms: 0,
            quiet_ms,
        }
    }

    /// Call with the current ID on every change and periodically. Returns
    /// the ID to write now, if any; the caller must write it.
    pub fn poll(&mut self, current: u16, now_ms: u64) -> Option<u16> {
        if current != self.last_seen {
            self.last_seen = current;
            self.changed_at_ms = now_ms;
        }
        if current != self.stored && now_ms.saturating_sub(self.changed_at_ms) >= self.quiet_ms {
            self.stored = current;
            return Some(current);
        }
        None
    }

    /// Whether the current ID still waits to be written.
    pub fn is_dirty(&self) -> bool {
        self.last_seen != self.stored
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::parse;

    const MAC: Mac = [0xAA, 0xBB, 0xCC, 0xDD, 0xEE, 0xFF];

    fn handle(stick: &mut Stick, message: &[u8]) -> Changes {
        stick.handle(parse(message).expect("valid message"))
    }

    #[test]
    fn boots_black() {
        assert_eq!(Stick::new(MAC, 42).color, Rgb::BLACK);
    }

    #[test]
    fn set_color_by_id() {
        let mut stick = Stick::new(MAC, 42);
        let changes = handle(&mut stick, &[0x4C, 0x53, 0x01, 0x01, 0x2A, 0x00, 0xFF, 0x00, 0x00]);
        assert_eq!(changes, Changes { color: true, id: false });
        assert_eq!(stick.color, Rgb::new(255, 0, 0));

        // Repeat is idempotent and reports no change.
        let changes = handle(&mut stick, &[0x4C, 0x53, 0x01, 0x01, 0x2A, 0x00, 0xFF, 0x00, 0x00]);
        assert_eq!(changes, Changes::default());
    }

    #[test]
    fn set_color_last_applicable_wins() {
        // A.2: all -> blue, then 7 -> green.
        let msg = [0x4C, 0x53, 0x01, 0x01, 0xFF, 0xFF, 0x00, 0x00, 0xFF, 0x07, 0x00, 0x00, 0xFF, 0x00];
        let mut seven = Stick::new(MAC, 7);
        let mut other = Stick::new(MAC, 8);
        handle(&mut seven, &msg);
        handle(&mut other, &msg);
        assert_eq!(seven.color, Rgb::new(0, 255, 0));
        assert_eq!(other.color, Rgb::new(0, 0, 255));
    }

    #[test]
    fn set_color_for_other_stick_is_ignored() {
        let mut stick = Stick::new(MAC, 43);
        let changes = handle(&mut stick, &[0x4C, 0x53, 0x01, 0x01, 0x2A, 0x00, 0xFF, 0x00, 0x00]);
        assert_eq!(changes, Changes::default());
        assert_eq!(stick.color, Rgb::BLACK);
    }

    #[test]
    fn set_color_incomplete_tail_is_ignored() {
        // A.6: the tail `07 00 00` must not touch stick 7.
        let msg = [0x4C, 0x53, 0x01, 0x01, 0x2A, 0x00, 0xFF, 0x00, 0x00, 0x07, 0x00, 0x00];
        let mut seven = Stick::new(MAC, 7);
        assert_eq!(handle(&mut seven, &msg), Changes::default());
        let mut forty_two = Stick::new(MAC, 42);
        assert!(handle(&mut forty_two, &msg).color);
    }

    #[test]
    fn set_id_by_mac() {
        let msg = [0x4C, 0x53, 0x01, 0x02, 0xAA, 0xBB, 0xCC, 0xDD, 0xEE, 0xFF, 0x07, 0x00];
        let mut stick = Stick::new(MAC, 42);
        assert_eq!(handle(&mut stick, &msg), Changes { color: false, id: true });
        assert_eq!(stick.id, 7);
        // Same ID again: no change, so no flash write (6.3).
        assert_eq!(handle(&mut stick, &msg), Changes::default());

        let mut other = Stick::new([0xAA, 0xBB, 0xCC, 0xDD, 0xEE, 0x00], 42);
        assert_eq!(handle(&mut other, &msg), Changes::default());
        assert_eq!(other.id, 42);
    }

    #[test]
    fn set_id_rejects_unassignable() {
        // A.7: New ID = 0xFFFF.
        let mut stick = Stick::new(MAC, 42);
        let msg = [0x4C, 0x53, 0x01, 0x02, 0xAA, 0xBB, 0xCC, 0xDD, 0xEE, 0xFF, 0xFF, 0xFF];
        assert_eq!(handle(&mut stick, &msg), Changes::default());
        let msg = [0x4C, 0x53, 0x01, 0x02, 0xAA, 0xBB, 0xCC, 0xDD, 0xEE, 0xFF, 0x00, 0x00];
        assert_eq!(handle(&mut stick, &msg), Changes::default());
        assert_eq!(stick.id, 42);
    }

    #[test]
    fn pings_are_ignored() {
        let mut stick = Stick::new(MAC, 0x1234);
        let msg = [0x4C, 0x53, 0x01, 0x10, 0x34, 0x12, 0x01, 0x01, 0x10, 0x20, 0x30, 0xFF];
        assert_eq!(handle(&mut stick, &msg), Changes::default());
        assert_eq!(stick.color, Rgb::BLACK);
    }

    #[test]
    fn random_id_stays_assignable() {
        for r in [0, 1, 0xFFFD, 0xFFFE, 0xFFFF, u32::MAX, 123_456_789] {
            assert!(is_assignable_id(random_id(r)), "{r}");
        }
        assert_eq!(random_id(0), 1);
        assert_eq!(random_id(0xFFFD), 0xFFFE);
    }

    #[test]
    fn persistence_waits_for_quiet() {
        let mut p = IdPersistence::new(42, 2000);
        assert_eq!(p.poll(42, 0), None);
        assert_eq!(p.poll(7, 1000), None);
        assert!(p.is_dirty());
        assert_eq!(p.poll(7, 2999), None);
        assert_eq!(p.poll(7, 3000), Some(7));
        assert!(!p.is_dirty());
        assert_eq!(p.poll(7, 10_000), None);
    }

    #[test]
    fn persistence_survives_flood() {
        let mut p = IdPersistence::new(1, 2000);
        let mut writes = 0;
        for t in 0..10_000u64 {
            let id = if t % 2 == 0 { 2 } else { 3 };
            writes += p.poll(id, t * 10).is_some() as u32;
        }
        assert_eq!(writes, 0);
        assert_eq!(p.poll(3, 200_000), Some(3));
    }

    #[test]
    fn persistence_skips_return_to_stored() {
        let mut p = IdPersistence::new(42, 2000);
        assert_eq!(p.poll(7, 0), None);
        assert_eq!(p.poll(42, 500), None);
        assert_eq!(p.poll(42, 5000), None);
        assert!(!p.is_dirty());
    }
}
