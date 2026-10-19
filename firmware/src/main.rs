//! Light stick firmware: LSBP v1 (docs/protocol_v1.md) on ESP32-S3.

mod config;
mod leds;
mod radio;
mod storage;

use std::sync::mpsc::{self, RecvTimeoutError};
use std::time::{Duration, Instant};

use esp_idf_svc::hal::peripherals::Peripherals;
use esp_idf_svc::nvs::EspDefaultNvsPartition;
use log::{error, info, warn};
use lsbp::fade::Fade;
use lsbp::stick::{random_id, IdPersistence, Stick};
use lsbp::{is_assignable_id, Rgb, BATTERY_UNKNOWN};

use crate::config::{
    FADE_FRAME_MS, FADE_MS, FW_VERSION, ID_WRITE_QUIET_MS, LED_REFRESH_MS, MODEL, PING_BURST_MS,
    POWER_BUDGET,
};

const COMMAND_QUEUE: usize = 32;
const LOOP_TICK: Duration = Duration::from_millis(100);
const FADE_FRAME: Duration = Duration::from_millis(FADE_FRAME_MS);
const PING_BURST: Duration = Duration::from_millis(PING_BURST_MS);

fn main() -> anyhow::Result<()> {
    esp_idf_svc::sys::link_patches();
    esp_idf_svc::log::EspLogger::initialize_default();

    let peripherals = Peripherals::take()?;
    let mut store = storage::IdStore::new(EspDefaultNvsPartition::take()?)?;

    // 6.2.2: all pixels off.
    let mut leds = leds::Leds::new(config::strip_pins(peripherals.pins))?;
    leds.show(Rgb::BLACK)?;

    // 6.2.3: listen. Commands wait in the queue until the stick is set up.
    let (commands_tx, commands) = mpsc::sync_channel::<Vec<u8>>(COMMAND_QUEUE);
    let mut radio = radio::Radio::start(commands_tx)?;

    // 6.2.1: a random ID, persisted before the first ping. esp_random() is
    // a true RNG only with the radio on, hence after Radio::start.
    let id = match store.load()? {
        Some(id) if is_assignable_id(id) => id,
        _ => {
            let id = random_id(unsafe { esp_idf_svc::sys::esp_random() });
            store.save(id)?;
            info!("first boot: ID {id:#06x}");
            id
        }
    };

    // 6.2.3: ping.
    let mut stick = Stick::new(radio.mac()?, id);
    radio.set_ping(&ping(&stick), false)?;
    info!("stick {} ID {:#06x} model {MODEL} fw {FW_VERSION}", format_mac(&stick.mac), stick.id);

    let boot = Instant::now();
    let now_ms = || boot.elapsed().as_millis() as u64;
    let mut persistence = IdPersistence::new(id, ID_WRITE_QUIET_MS);
    // What the strips show (before the current limit). Lags behind
    // `stick.color` while a fade runs; the ping always reports the target.
    let mut shown = Rgb::BLACK;
    let mut fade: Option<Fade> = None;
    let mut painted = Instant::now();
    let mut ping_stale = false;
    // While set, the ping goes at the burst interval until this moment (3.2).
    let mut burst_until: Option<Instant> = None;

    loop {
        let tick = if fade.is_some() { FADE_FRAME } else { LOOP_TICK };
        match commands.recv_timeout(tick) {
            Ok(message) => {
                let Ok(message) = lsbp::parse(&message) else {
                    continue;
                };
                let changes = stick.handle(message);
                if changes.color {
                    info!("color {:?}", stick.color);
                    let limited = POWER_BUDGET.limit(stick.color);
                    if limited != stick.color {
                        warn!("current limit: {:?} shown as {limited:?}", stick.color);
                    }
                    // Starts from what is lit now, also in the middle of a fade.
                    fade = Some(Fade::new(shown, stick.color, now_ms(), FADE_MS));
                }
                if changes.id {
                    info!("ID {:#06x}", stick.id);
                }
                ping_stale |= changes.color || changes.id;
            }
            Err(RecvTimeoutError::Timeout) => {}
            Err(RecvTimeoutError::Disconnected) => anyhow::bail!("command queue closed"),
        }

        // 6.4: the ping follows the state before the next advertising event,
        // and goes fast for a while after a change (3.2).
        let burst_over = burst_until.is_some_and(|t| Instant::now() >= t);
        if ping_stale || burst_over {
            let fast = ping_stale;
            match radio.set_ping(&ping(&stick), fast) {
                Ok(()) => {
                    ping_stale = false;
                    burst_until = fast.then(|| Instant::now() + PING_BURST);
                }
                Err(e) => error!("updating ping: {e:?}"),
            }
        }

        if let Some(id) = persistence.poll(stick.id, now_ms()) {
            match store.save(id) {
                Ok(()) => info!("ID {id:#06x} saved"),
                Err(e) => error!("saving ID {id:#06x}: {e}"),
            }
        }

        let now = now_ms();
        if let Some(current) = fade {
            if painted.elapsed() >= FADE_FRAME || current.is_done(now) {
                shown = current.color_at(now);
                paint(&mut leds, shown);
                painted = Instant::now();
                if current.is_done(now) {
                    fade = None;
                }
            }
        } else if painted.elapsed() >= Duration::from_millis(LED_REFRESH_MS) {
            paint(&mut leds, shown);
            painted = Instant::now();
        }

        if let Err(e) = radio.keep_scanning() {
            error!("restarting scan: {e:?}");
        }
    }
}

fn ping(stick: &Stick) -> lsbp::Ping {
    stick.ping(MODEL, FW_VERSION, BATTERY_UNKNOWN)
}

/// Shows `color` within the current limit. The stick state keeps the
/// requested color: the ping reports what was asked for.
fn paint(leds: &mut leds::Leds<'_>, color: Rgb) {
    if let Err(e) = leds.show(POWER_BUDGET.limit(color)) {
        error!("writing LEDs: {e}");
    }
}

fn format_mac(mac: &lsbp::Mac) -> String {
    mac.iter().map(|b| format!("{b:02X}")).collect::<Vec<_>>().join(":")
}
