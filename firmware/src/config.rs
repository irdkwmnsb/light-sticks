//! Build-time constants of this stick.

use lsbp::power::PowerBudget;

/// Protocol model (10.2). Only the half-size stick exists for now.
pub const MODEL: u8 = lsbp::model::HALF;

/// `FW` field of the ping (4.7).
pub const FW_VERSION: u8 = 1;

/// Pixels on each of the four strips (GPIO 13, 18, 17, 16).
pub const PIXELS_PER_STRIP: usize = 73;
pub const STRIPS: usize = 4;

/// WS2815 at 12 V draws about 0.3 W (~25 mA) per pixel at full white,
/// so ~9 mA per channel at 255. Estimate; check with an ammeter.
pub const CHANNEL_MA: u32 = 9;

/// Battery: LiitoKala 2p3s with a 20 A BMS; keep the LEDs at half of it.
/// The full half-size stick in white is ~7.9 A by the estimate above, so
/// the limit does not kick in for this model.
pub const POWER_BUDGET: PowerBudget = PowerBudget {
    pixels: (PIXELS_PER_STRIP * STRIPS) as u32,
    channel_ma: CHANNEL_MA,
    budget_ma: 10_000,
};

/// Ping advertising interval (3.2), in ms.
pub const PING_INTERVAL_MS: u32 = 1000;

/// Scan interval = scan window: listen all the time (3.1).
pub const SCAN_INTERVAL_MS: u32 = 100;

/// A new ID is written to NVS after it has been stable for this long.
pub const ID_WRITE_QUIET_MS: u64 = 2000;

/// Strips are rewritten with the current color this often, to recover
/// from glitches on the data line.
pub const LED_REFRESH_MS: u64 = 1000;

/// A new color fades in over this time, linearly in CIELAB.
pub const FADE_MS: u64 = 100;

/// Frame period during a fade. One frame takes ~3 ms on the strips.
pub const FADE_FRAME_MS: u64 = 10;
