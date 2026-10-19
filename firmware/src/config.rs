//! Build-time constants of this stick. The model is a cargo feature,
//! `half` (ESP32-S3) or `meter` (ESP32); see `.cargo/config.toml`.

use esp_idf_svc::hal::gpio::{AnyOutputPin, Pins};
use lsbp::power::PowerBudget;

#[cfg(all(feature = "half", feature = "meter"))]
compile_error!("enable exactly one model feature: `half` or `meter`");
#[cfg(not(any(feature = "half", feature = "meter")))]
compile_error!("enable one model feature: `half` or `meter`");
#[cfg(all(feature = "half", not(esp_idf_idf_target_esp32s3)))]
compile_error!("the half-size stick runs on ESP32-S3: build it with `cargo half`");
#[cfg(all(feature = "meter", not(esp_idf_idf_target_esp32)))]
compile_error!("the meter stick runs on ESP32: build it with `cargo meter`");

#[cfg(feature = "half")]
mod model {
    use super::*;

    /// Protocol model (10.2).
    pub const MODEL: u8 = lsbp::model::HALF;

    pub const STRIPS: usize = 4;
    pub const PIXELS_PER_STRIP: usize = 73;

    /// LiitoKala 2p3s with a 20 A BMS: keep the LEDs at half of it.
    /// Full white is ~7.9 A by the `CHANNEL_MA` estimate, so the limit
    /// does not kick in.
    pub const BUDGET_MA: u32 = 10_000;

    pub fn strip_pins(pins: Pins) -> [AnyOutputPin<'static>; STRIPS] {
        [
            pins.gpio13.into(),
            pins.gpio18.into(),
            pins.gpio17.into(),
            pins.gpio16.into(),
        ]
    }
}

#[cfg(feature = "meter")]
mod model {
    use super::*;

    /// Protocol model (10.2).
    pub const MODEL: u8 = lsbp::model::METER;

    pub const STRIPS: usize = 1;
    pub const PIXELS_PER_STRIP: usize = 144;

    /// Plain 3S pack, no BMS limit known. Full white is ~3.9 A by the
    /// `CHANNEL_MA` estimate, so the limit does not kick in.
    pub const BUDGET_MA: u32 = 5_000;

    pub fn strip_pins(pins: Pins) -> [AnyOutputPin<'static>; STRIPS] {
        [pins.gpio16.into()]
    }
}

pub use model::*;

/// `FW` field of the ping (4.7).
pub const FW_VERSION: u8 = 1;

/// WS2815 at 12 V draws about 0.3 W (~25 mA) per pixel at full white,
/// so ~9 mA per channel at 255. Estimate; check with an ammeter.
pub const CHANNEL_MA: u32 = 9;

pub const POWER_BUDGET: PowerBudget = PowerBudget {
    pixels: (PIXELS_PER_STRIP * STRIPS) as u32,
    channel_ma: CHANNEL_MA,
    budget_ma: BUDGET_MA,
};

/// Ping advertising interval (3.2), in ms.
pub const PING_INTERVAL_MS: u32 = 1000;

/// Ping interval right after a change of ID or color (3.2), in ms: the
/// remote sees the confirmation sooner, and one lost ping costs 200 ms
/// instead of a second.
pub const PING_BURST_INTERVAL_MS: u32 = 200;

/// How long the fast pings last after the last change, in ms. The loop
/// tick comes on top; 3.2 allows 1000 ms in all.
pub const PING_BURST_MS: u64 = 800;

/// Scan interval = scan window: listen all the time (3.1).
pub const SCAN_INTERVAL_MS: u32 = 100;

/// A new ID is written to NVS after it has been stable for this long.
pub const ID_WRITE_QUIET_MS: u64 = 2000;

/// Strips are rewritten with the current color this often, to recover
/// from glitches on the data line.
pub const LED_REFRESH_MS: u64 = 1000;

/// A new color fades in over this time, linearly in CIELAB.
pub const FADE_MS: u64 = 100;

/// Frame period during a fade. A frame takes ~30 µs per pixel of the
/// longest strip: ~2 ms on the half-size stick, ~4 ms on the meter.
pub const FADE_FRAME_MS: u64 = 10;
