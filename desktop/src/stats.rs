//! PC status for the phone's stats card and widget: CPU, RAM, battery, and (NVIDIA) GPU load
//! and temperature. Only measured when the phone asks, so it costs nothing otherwise.

use windows_sys::Win32::Foundation::FILETIME;
use windows_sys::Win32::System::LibraryLoader::{GetProcAddress, LoadLibraryW};
use windows_sys::Win32::System::Power::{GetSystemPowerStatus, SYSTEM_POWER_STATUS};
use windows_sys::Win32::System::SystemInformation::{GlobalMemoryStatusEx, GetTickCount64, MEMORYSTATUSEX};
use windows_sys::Win32::System::Threading::GetSystemTimes;

pub struct Sample {
    pub cpu: u8,
    pub ram_used_mb: u32,
    pub ram_total_mb: u32,
    /// 0-100, 255 = no battery (desktop PC)
    pub battery: u8,
    pub charging: bool,
    /// 255 = unknown (no NVIDIA GPU / driver)
    pub gpu: u8,
    pub gpu_temp: u8,
    pub uptime_min: u32,
    /// Celsius, 255 = unknown
    pub cpu_temp: u8,
}

impl Sample {
    /// cpu u8, ram used u32, ram total u32 (MB), battery u8, charging u8, gpu u8, gpu temp u8, uptime u32 (min), cpu temp u8
    pub fn encode(&self) -> Vec<u8> {
        let mut v = vec![self.cpu];
        v.extend_from_slice(&self.ram_used_mb.to_le_bytes());
        v.extend_from_slice(&self.ram_total_mb.to_le_bytes());
        v.push(self.battery);
        v.push(self.charging as u8);
        v.push(self.gpu);
        v.push(self.gpu_temp);
        v.extend_from_slice(&self.uptime_min.to_le_bytes());
        v.push(self.cpu_temp);
        v
    }
}

fn ft(t: FILETIME) -> u64 {
    ((t.dwHighDateTime as u64) << 32) | t.dwLowDateTime as u64
}

type NvmlInit = unsafe extern "system" fn() -> i32;
type NvmlHandleByIndex = unsafe extern "system" fn(u32, *mut usize) -> i32;
type NvmlUtil = unsafe extern "system" fn(usize, *mut [u32; 2]) -> i32;
type NvmlTemp = unsafe extern "system" fn(usize, u32, *mut u32) -> i32;

/// NVIDIA's management library, loaded on first use from the driver (nvml.dll).
struct Nvml {
    dev: usize,
    util: NvmlUtil,
    temp: NvmlTemp,
}

impl Nvml {
    fn load() -> Option<Nvml> {
        unsafe {
            let name: Vec<u16> = "nvml.dll".encode_utf16().chain(std::iter::once(0)).collect();
            let lib = LoadLibraryW(name.as_ptr());
            if lib.is_null() {
                return None;
            }
            let f = |n: &[u8]| GetProcAddress(lib, n.as_ptr());
            let init: NvmlInit = std::mem::transmute(f(b"nvmlInit_v2\0")?);
            let by_index: NvmlHandleByIndex = std::mem::transmute(f(b"nvmlDeviceGetHandleByIndex_v2\0")?);
            let util: NvmlUtil = std::mem::transmute(f(b"nvmlDeviceGetUtilizationRates\0")?);
            let temp: NvmlTemp = std::mem::transmute(f(b"nvmlDeviceGetTemperature\0")?);
            if init() != 0 {
                return None;
            }
            let mut dev = 0usize;
            if by_index(0, &mut dev) != 0 {
                return None;
            }
            Some(Nvml { dev, util, temp })
        }
    }
}

pub struct Stats {
    prev: Option<(u64, u64)>,
    nvml: Option<Option<Nvml>>,
}

impl Stats {
    pub fn new() -> Stats {
        Stats { prev: None, nvml: None }
    }

    pub fn sample(&mut self) -> Sample {
        unsafe {
            // CPU: share of non-idle time since the previous request (first call: since boot).
            let (mut idle, mut kernel, mut user) = (std::mem::zeroed(), std::mem::zeroed(), std::mem::zeroed());
            GetSystemTimes(&mut idle, &mut kernel, &mut user);
            let (idle, total) = (ft(idle), ft(kernel) + ft(user));
            let cpu = match self.prev {
                Some((pi, pt)) if total > pt => {
                    let busy = (total - pt).saturating_sub(idle - pi);
                    (busy * 100 / (total - pt)) as u8
                }
                _ => 0,
            };
            self.prev = Some((idle, total));

            let mut mem: MEMORYSTATUSEX = std::mem::zeroed();
            mem.dwLength = std::mem::size_of::<MEMORYSTATUSEX>() as u32;
            GlobalMemoryStatusEx(&mut mem);
            let total_mb = (mem.ullTotalPhys / (1024 * 1024)) as u32;
            let used_mb = ((mem.ullTotalPhys - mem.ullAvailPhys) / (1024 * 1024)) as u32;

            let mut ps: SYSTEM_POWER_STATUS = std::mem::zeroed();
            GetSystemPowerStatus(&mut ps);
            let battery = if ps.BatteryFlag == 128 || ps.BatteryLifePercent > 100 { 255 } else { ps.BatteryLifePercent };

            let nv = self.nvml.get_or_insert_with(Nvml::load);
            let (mut gpu, mut gpu_temp) = (255u8, 255u8);
            if let Some(n) = nv {
                let mut u = [0u32; 2];
                if (n.util)(n.dev, &mut u) == 0 {
                    gpu = u[0].min(100) as u8;
                }
                let mut t = 0u32;
                if (n.temp)(n.dev, 0, &mut t) == 0 {
                    gpu_temp = t.min(254) as u8;
                }
            }

            Sample {
                cpu,
                ram_used_mb: used_mb,
                ram_total_mb: total_mb,
                battery,
                charging: ps.ACLineStatus == 1,
                gpu,
                gpu_temp,
                uptime_min: (GetTickCount64() / 60_000) as u32,
                cpu_temp: 255,
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sample_encode_layout_18_bytes() {
        let s = Sample {
            cpu: 42,
            ram_used_mb: 8192,
            ram_total_mb: 16384,
            battery: 88,
            charging: true,
            gpu: 35,
            gpu_temp: 64,
            uptime_min: 1234,
            cpu_temp: 58,
        };
        let b = s.encode();
        assert_eq!(b.len(), 18);
        assert_eq!(b[0], 42);
        assert_eq!(u32::from_le_bytes(b[1..5].try_into().unwrap()), 8192);
        assert_eq!(u32::from_le_bytes(b[5..9].try_into().unwrap()), 16384);
        assert_eq!(b[9], 88);
        assert_eq!(b[10], 1);
        assert_eq!(b[11], 35);
        assert_eq!(b[12], 64);
        assert_eq!(u32::from_le_bytes(b[13..17].try_into().unwrap()), 1234);
        assert_eq!(b[17], 58);
    }
}
