//! WS2815 strips, one RMT TX channel each. The whole stick shows a single
//! color.

use core::time::Duration;

use esp_idf_svc::hal::delay::Ets;
use esp_idf_svc::hal::gpio::AnyOutputPin;
use esp_idf_svc::hal::rmt::config::{MemoryAccess, TransmitConfig, TxChannelConfig};
use esp_idf_svc::hal::rmt::encoder::{BytesEncoder, BytesEncoderConfig};
use esp_idf_svc::hal::rmt::{PinState, Symbol, TxChannelDriver};
use esp_idf_svc::hal::units::Hertz;
use esp_idf_svc::sys::EspError;
use lsbp::Rgb;

use crate::config::{PIXELS_PER_STRIP, STRIPS};

/// 1 tick = 100 ns.
const RESOLUTION: Hertz = Hertz(10_000_000);

// WS2815 timing: T0H 220–380 ns, T0L 580–1600 ns, T1H 580–1600 ns,
// T1L 220–420 ns, reset ≥ 280 µs.
const T0H: Duration = Duration::from_nanos(300);
const T0L: Duration = Duration::from_nanos(900);
const T1H: Duration = Duration::from_nanos(900);
const T1L: Duration = Duration::from_nanos(300);
const RESET_US: u32 = 300;

/// One RMT memory block per channel. ESP32-S3 has 4 TX channels with
/// 48-symbol blocks; a larger block would take a neighbour's memory and the
/// 4th channel would fail. ESP32 blocks hold 64 symbols.
#[cfg(esp_idf_idf_target_esp32s3)]
const MEMORY_BLOCK_SYMBOLS: usize = 48;
#[cfg(not(esp_idf_idf_target_esp32s3))]
const MEMORY_BLOCK_SYMBOLS: usize = 64;

struct Strip<'d> {
    channel: TxChannelDriver<'d>,
    encoder: BytesEncoder,
}

pub struct Leds<'d> {
    strips: [Strip<'d>; STRIPS],
    /// One strip's worth of RGB bytes (checked on the stick's WS2815).
    frame: [u8; PIXELS_PER_STRIP * 3],
}

impl<'d> Leds<'d> {
    pub fn new(pins: [AnyOutputPin<'d>; STRIPS]) -> Result<Self, EspError> {
        let bit0 = Symbol::new_with(RESOLUTION, PinState::High, T0H, PinState::Low, T0L)?;
        let bit1 = Symbol::new_with(RESOLUTION, PinState::High, T1H, PinState::Low, T1L)?;
        let channel_config = TxChannelConfig {
            resolution: RESOLUTION,
            memory_access: MemoryAccess::Indirect {
                memory_block_symbols: MEMORY_BLOCK_SYMBOLS,
            },
            transaction_queue_depth: 1,
            ..Default::default()
        };
        let encoder_config = BytesEncoderConfig {
            bit0,
            bit1,
            msb_first: true,
            ..Default::default()
        };

        let mut strips = Vec::with_capacity(STRIPS);
        for pin in pins {
            strips.push(Strip {
                channel: TxChannelDriver::new(pin, &channel_config)?,
                encoder: BytesEncoder::with_config(&encoder_config)?,
            });
        }
        let Ok(strips) = strips.try_into() else {
            unreachable!("one strip per pin");
        };

        Ok(Self {
            strips,
            frame: [0; PIXELS_PER_STRIP * 3],
        })
    }

    /// Paints every pixel with `color`; the strips are written in
    /// parallel. Blocks for ~30 µs per pixel of a strip.
    pub fn show(&mut self, color: Rgb) -> Result<(), EspError> {
        for pixel in self.frame.chunks_exact_mut(3) {
            pixel.copy_from_slice(&[color.r, color.g, color.b]);
        }
        // `start_send` hands the C bytes encoder straight to the driver.
        // `send_and_wait` would wrap it in esp-idf-hal's Rust encoder shim,
        // which (0.47) panics in the RMT ISR on the combined state
        // `COMPLETE | MEM_FULL` that the bytes encoder returns.
        let transmit = TransmitConfig::default();
        let mut started = Ok(());
        for strip in &mut self.strips {
            // SAFETY: the encoder and `frame` stay in place and unmodified
            // until every transmission is done: we wait for all of them
            // below before returning, even on error.
            started = unsafe {
                strip
                    .channel
                    .start_send(&mut strip.encoder, &self.frame, &transmit)
            };
            if started.is_err() {
                break;
            }
        }
        for strip in &mut self.strips {
            strip.channel.wait_all_done(None)?;
        }
        started?;
        // Latch: the line must stay low before the next frame.
        Ets::delay_us(RESET_US);
        Ok(())
    }
}
