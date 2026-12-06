//! GPU readings: NVIDIA's management library (NVML), loaded at run time, or a fake reader.

use std::path::{Path, PathBuf};

use nvml_wrapper::Nvml;
use nvml_wrapper::enum_wrappers::device::TemperatureSensor;
use serde::{Deserialize, Serialize};

/// The first GPU's readings. Each is absent when the GPU would not report it.
#[derive(Debug, Default, Deserialize, Serialize)]
pub struct Gpu {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub load_percent: Option<f64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub vram_used_bytes: Option<u64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub vram_total_bytes: Option<u64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub temperature_celsius: Option<f64>,
}

/// Where GPU readings come from, as the config sets it.
#[derive(Clone, Debug)]
pub enum GpuSource {
    /// NVML, from the system's library or from this file.
    Nvml(Option<PathBuf>),
    /// A JSON file shaped like a Snapshot's `gpu`, read each time; for tests.
    Fake(PathBuf),
}

pub enum GpuReader {
    /// Boxed: the library's function table is large.
    Nvml(Box<Nvml>),
    Fake(PathBuf),
    /// No NVIDIA GPU, or no library to reach it: GPU readings stay out.
    None,
}

impl GpuReader {
    /// Loads NVML, which is dropped again with the reader. Without it the readings are absent,
    /// which is noted once, since a PC without an NVIDIA GPU is not broken.
    pub fn open(source: &GpuSource) -> GpuReader {
        match source {
            GpuSource::Fake(path) => GpuReader::Fake(path.clone()),
            GpuSource::Nvml(library) => {
                let opened = match library {
                    Some(path) => Nvml::builder().lib_path(path.as_os_str()).init(),
                    None => Nvml::init(),
                };
                match opened {
                    Ok(nvml) => GpuReader::Nvml(Box::new(nvml)),
                    Err(e) => {
                        eprintln!(
                            "cockpit-host: no NVIDIA GPU to read ({e}); leaving GPU readings out"
                        );
                        GpuReader::None
                    }
                }
            }
        }
    }

    pub fn read(&self) -> Option<Gpu> {
        match self {
            GpuReader::None => None,
            GpuReader::Fake(path) => read_fake(path),
            GpuReader::Nvml(nvml) => {
                let device = nvml.device_by_index(0).ok()?;
                let memory = device.memory_info().ok();
                Some(Gpu {
                    load_percent: device.utilization_rates().ok().map(|u| f64::from(u.gpu)),
                    vram_used_bytes: memory.as_ref().map(|m| m.used),
                    vram_total_bytes: memory.as_ref().map(|m| m.total),
                    temperature_celsius: device
                        .temperature(TemperatureSensor::Gpu)
                        .ok()
                        .map(f64::from),
                })
            }
        }
    }
}

fn read_fake(path: &Path) -> Option<Gpu> {
    serde_json::from_str(&std::fs::read_to_string(path).ok()?).ok()
}
