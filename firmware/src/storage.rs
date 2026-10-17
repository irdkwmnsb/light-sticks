//! Stick ID in NVS (6.1).

use esp_idf_svc::nvs::{EspDefaultNvsPartition, EspNvs, NvsDefault};
use esp_idf_svc::sys::EspError;

const NAMESPACE: &str = "lsbp";
const KEY_ID: &str = "id";

pub struct IdStore {
    nvs: EspNvs<NvsDefault>,
}

impl IdStore {
    pub fn new(partition: EspDefaultNvsPartition) -> Result<Self, EspError> {
        Ok(Self {
            nvs: EspNvs::new(partition, NAMESPACE, true)?,
        })
    }

    pub fn load(&self) -> Result<Option<u16>, EspError> {
        self.nvs.get_u16(KEY_ID)
    }

    /// `EspNvs::set_u16` commits before returning.
    pub fn save(&mut self, id: u16) -> Result<(), EspError> {
        self.nvs.set_u16(KEY_ID, id)
    }
}
