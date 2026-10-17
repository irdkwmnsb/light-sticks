//! BLE side: scanning for commands (3.1) and advertising the ping (3.2).
//!
//! esp32-nimble brings up the host and drives the advertising instance.
//! The scan goes straight to NimBLE: esp32-nimble's `BLEScan` also scans
//! the Coded PHY, which would halve the time spent listening on 1M.

use core::ffi::{c_int, c_void};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::SyncSender;
use std::sync::OnceLock;

use esp32_nimble::enums::{PrimPhy, SecPhy};
use esp32_nimble::{BLEDevice, BLEError, BLEExtAdvertisement};
use esp_idf_svc::sys;
use lsbp::{Mac, Message, Ping, COMPANY_ID, PING_MESSAGE_LEN};

use crate::config::{PING_INTERVAL_MS, SCAN_INTERVAL_MS};

const PING_INSTANCE: u8 = 0;

/// Commands copied out of the NimBLE host task for the main loop.
static COMMANDS: OnceLock<SyncSender<Vec<u8>>> = OnceLock::new();
static SCANNING: AtomicBool = AtomicBool::new(false);

pub struct Radio {
    device: &'static mut BLEDevice,
    advertising: bool,
}

impl Radio {
    /// Brings up NimBLE and starts listening. Received `SET_COLOR` and
    /// `SET_ID` messages go to `commands`.
    pub fn start(commands: SyncSender<Vec<u8>>) -> Result<Self, BLEError> {
        let device = BLEDevice::take();
        if COMMANDS.set(commands).is_err() {
            panic!("radio started twice");
        }
        let mut radio = Self {
            device,
            advertising: false,
        };
        radio.keep_scanning()?;
        Ok(radio)
    }

    /// Public address in display order (4.6).
    pub fn mac(&self) -> Result<Mac, BLEError> {
        Ok(self.device.get_addr()?.as_be_bytes())
    }

    /// Restarts the scan if the host stopped it.
    pub fn keep_scanning(&mut self) -> Result<(), BLEError> {
        if SCANNING.load(Ordering::Acquire) {
            return Ok(());
        }
        let itvl = (SCAN_INTERVAL_MS * 1000 / 625) as u16;
        let mut params = sys::ble_gap_ext_disc_params {
            itvl,
            window: itvl,
            ..Default::default()
        };
        params.set_passive(1);
        // Duration 0: scan until cancelled. Duplicate filtering off: the
        // remote changes the data without changing its address (3.1).
        let rc = unsafe {
            sys::ble_gap_ext_disc(
                sys::BLE_OWN_ADDR_PUBLIC as _,
                0,
                0,
                0,
                sys::BLE_HCI_SCAN_FILT_NO_WL as _,
                0,
                &params,
                core::ptr::null(),
                Some(on_gap_event),
                core::ptr::null_mut(),
            )
        };
        BLEError::convert(rc as _)?;
        SCANNING.store(true, Ordering::Release);
        log::info!("scanning");
        Ok(())
    }

    /// Advertises `ping` from now on: legacy, non-connectable, from the
    /// public address (3.2). The first event with the new data follows
    /// right away.
    pub fn set_ping(&mut self, ping: &Ping) -> Result<(), BLEError> {
        let mut data = [0; 2 + PING_MESSAGE_LEN];
        data[..2].copy_from_slice(&COMPANY_ID.to_le_bytes());
        data[2..].copy_from_slice(&ping.to_message());

        let itvl = PING_INTERVAL_MS * 1000 / 625;
        let mut adv = BLEExtAdvertisement::new(PrimPhy::Phy1M, SecPhy::Phy1M);
        adv.legacy_advertising(true);
        adv.connectable(false);
        adv.scannable(false);
        adv.min_interval(itvl);
        adv.max_interval(itvl);
        adv.manufacturer_data(&data);

        let mut advertising = self.device.get_advertising().lock();
        // An instance is reconfigured only while stopped.
        if self.advertising {
            BLEError::convert(unsafe { sys::ble_gap_ext_adv_stop(PING_INSTANCE) } as _)?;
            self.advertising = false;
        }
        advertising.set_instance_data(PING_INSTANCE, &mut adv)?;
        advertising.start(PING_INSTANCE)?;
        self.advertising = true;
        Ok(())
    }
}

extern "C" fn on_gap_event(event: *mut sys::ble_gap_event, _arg: *mut c_void) -> c_int {
    let event = unsafe { &*event };
    match event.type_ as u32 {
        sys::BLE_GAP_EVENT_EXT_DISC => {
            let disc = unsafe { &event.__bindgen_anon_1.ext_disc };
            // Chained extended advertising arrives in fragments; only a
            // complete report holds a whole message.
            if disc.data_status as u32 == sys::BLE_GAP_EXT_ADV_DATA_STATUS_COMPLETE
                && disc.length_data > 0
            {
                let data = unsafe { core::slice::from_raw_parts(disc.data, disc.length_data as usize) };
                forward(data);
            }
        }
        sys::BLE_GAP_EVENT_DISC_COMPLETE => {
            SCANNING.store(false, Ordering::Release);
        }
        _ => {}
    }
    0
}

/// Runs in the NimBLE host task: keep it short.
fn forward(adv_data: &[u8]) {
    let Some(message) = lsbp::find_message(adv_data) else {
        return;
    };
    // Pings of other sticks are dropped here (6.3); rejected messages
    // change nothing (4.3).
    if !matches!(lsbp::parse(message), Ok(Message::SetColor(_) | Message::SetId(_))) {
        return;
    }
    if let Some(commands) = COMMANDS.get() {
        // A full queue drops the message; the remote repeats it (2.3).
        let _ = commands.try_send(message.to_vec());
    }
}
