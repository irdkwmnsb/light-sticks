//! BLE side: scanning for commands (3.1) and advertising the ping (3.2).
//!
//! esp32-nimble brings up the host and drives the advertising. The scan
//! goes straight to NimBLE: esp32-nimble's `BLEScan` also scans the Coded
//! PHY, which would halve the time spent listening on 1M.
//!
//! On chips with BLE 5 (ESP32-S3) the stick scans extended advertising and
//! pings through an extended advertising instance with legacy PDUs. The
//! ESP32 controller is BLE 4.2: legacy scan and legacy advertising only.
//! Such a model has no `EXT_ADV_RX` capability (protocol 10.4), and the
//! remote falls back to legacy while it is online (protocol 7.4).

use core::ffi::{c_int, c_void};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::SyncSender;
use std::sync::OnceLock;

use esp32_nimble::{BLEDevice, BLEError};
use esp_idf_svc::sys;
use lsbp::{Mac, Message, Ping, COMPANY_ID, PING_MESSAGE_LEN};

use crate::config::{PING_BURST_INTERVAL_MS, PING_INTERVAL_MS, SCAN_INTERVAL_MS};

/// Commands copied out of the NimBLE host task for the main loop.
static COMMANDS: OnceLock<SyncSender<Vec<u8>>> = OnceLock::new();
static SCANNING: AtomicBool = AtomicBool::new(false);

/// Advertising intervals in 0.625 ms units.
const PING_ITVL: u32 = PING_INTERVAL_MS * 1000 / 625;
const PING_BURST_ITVL: u32 = PING_BURST_INTERVAL_MS * 1000 / 625;
/// Scan interval and window in 0.625 ms units.
const SCAN_ITVL: u16 = (SCAN_INTERVAL_MS * 1000 / 625) as u16;

pub struct Radio {
    device: &'static mut BLEDevice,
    advertising: bool,
    /// The running advertising uses [PING_BURST_ITVL].
    fast: bool,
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
            fast: false,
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
        BLEError::convert(start_scan() as _)?;
        SCANNING.store(true, Ordering::Release);
        log::info!("scanning");
        Ok(())
    }

    /// Advertises `ping` from now on: legacy, non-connectable, from the
    /// public address (3.2), with the burst interval if `fast`. The first
    /// event with the new data follows right away.
    #[cfg(esp_idf_bt_nimble_ext_adv)]
    pub fn set_ping(&mut self, ping: &Ping, fast: bool) -> Result<(), BLEError> {
        use esp32_nimble::enums::{PrimPhy, SecPhy};
        use esp32_nimble::BLEExtAdvertisement;

        const PING_INSTANCE: u8 = 0;

        let mut adv = BLEExtAdvertisement::new(PrimPhy::Phy1M, SecPhy::Phy1M);
        adv.legacy_advertising(true);
        adv.connectable(false);
        adv.scannable(false);
        let itvl = if fast { PING_BURST_ITVL } else { PING_ITVL };
        adv.min_interval(itvl);
        adv.max_interval(itvl);
        adv.manufacturer_data(&manufacturer_data(ping));

        let mut advertising = self.device.get_advertising().lock();
        // An instance is reconfigured only while stopped.
        if self.advertising {
            BLEError::convert(unsafe { sys::ble_gap_ext_adv_stop(PING_INSTANCE) } as _)?;
            self.advertising = false;
        }
        advertising.set_instance_data(PING_INSTANCE, &mut adv)?;
        advertising.start(PING_INSTANCE)?;
        self.advertising = true;
        self.fast = fast;
        Ok(())
    }

    /// Advertises `ping` from now on: legacy, non-connectable, from the
    /// public address (3.2), with the burst interval if `fast`. New data
    /// goes out with the next event; a change of interval restarts the
    /// advertising, and the first event follows right away.
    #[cfg(not(esp_idf_bt_nimble_ext_adv))]
    pub fn set_ping(&mut self, ping: &Ping, fast: bool) -> Result<(), BLEError> {
        use esp32_nimble::enums::ConnMode;

        let mfg = manufacturer_data(ping);
        let mut data = [0; 2 + MANUFACTURER_DATA_LEN];
        data[0] = (1 + MANUFACTURER_DATA_LEN) as u8;
        data[1] = lsbp::AD_TYPE_MANUFACTURER_DATA;
        data[2..].copy_from_slice(&mfg);

        let mut advertising = self.device.get_advertising().lock();
        // Legacy advertising data may change while advertising.
        advertising.set_raw_data(&data)?;
        if self.advertising && self.fast != fast {
            advertising.stop()?;
            self.advertising = false;
        }
        if !self.advertising {
            let itvl = (if fast { PING_BURST_ITVL } else { PING_ITVL }) as u16;
            advertising
                .advertisement_type(ConnMode::Non)
                .scan_response(false)
                .min_interval(itvl)
                .max_interval(itvl);
            advertising.start()?;
            self.advertising = true;
            self.fast = fast;
        }
        Ok(())
    }
}

const MANUFACTURER_DATA_LEN: usize = 2 + PING_MESSAGE_LEN;

/// Manufacturer Specific Data value: Company ID, then the ping (3.3).
fn manufacturer_data(ping: &Ping) -> [u8; MANUFACTURER_DATA_LEN] {
    let mut data = [0; MANUFACTURER_DATA_LEN];
    data[..2].copy_from_slice(&COMPANY_ID.to_le_bytes());
    data[2..].copy_from_slice(&ping.to_message());
    data
}

/// Passive scan on 1M, interval = window, until cancelled. Duplicate
/// filtering is off: the remote changes the data without changing its
/// address (3.1).
#[cfg(esp_idf_bt_nimble_ext_adv)]
fn start_scan() -> c_int {
    let mut params = sys::ble_gap_ext_disc_params {
        itvl: SCAN_ITVL,
        window: SCAN_ITVL,
        ..Default::default()
    };
    params.set_passive(1);
    unsafe {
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
    }
}

/// Passive legacy scan, interval = window, until cancelled. Duplicate
/// filtering is off: the remote changes the data without changing its
/// address (3.1).
#[cfg(not(esp_idf_bt_nimble_ext_adv))]
fn start_scan() -> c_int {
    let mut params = sys::ble_gap_disc_params {
        itvl: SCAN_ITVL,
        window: SCAN_ITVL,
        filter_policy: sys::BLE_HCI_SCAN_FILT_NO_WL as _,
        ..Default::default()
    };
    params.set_passive(1);
    params.set_filter_duplicates(0);
    params.set_limited(0);
    unsafe {
        sys::ble_gap_disc(
            sys::BLE_OWN_ADDR_PUBLIC as _,
            i32::MAX,
            &params,
            Some(on_gap_event),
            core::ptr::null_mut(),
        )
    }
}

extern "C" fn on_gap_event(event: *mut sys::ble_gap_event, _arg: *mut c_void) -> c_int {
    let event = unsafe { &*event };
    match event.type_ as u32 {
        #[cfg(esp_idf_bt_nimble_ext_adv)]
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
        #[cfg(not(esp_idf_bt_nimble_ext_adv))]
        sys::BLE_GAP_EVENT_DISC => {
            let disc = unsafe { &event.__bindgen_anon_1.disc };
            if disc.length_data > 0 {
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
