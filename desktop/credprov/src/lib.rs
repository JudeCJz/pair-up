//! Pair Up Windows Credential Provider DLL (`PairUpCredProv.dll`).
//!
//! Exposes a single COM class (`{9D4F7A21-6E8B-4C3A-B2D1-7A9C3E5F1B04}`) implementing
//! `ICredentialProvider` for NectarLink-style phone fingerprint unlock on the Windows
//! lock screen. When selected, it asks the `PairUpUnlock` service over a named pipe
//! to send a one-time EC P-256 challenge to the paired Android phone.

pub mod pipe;
pub mod proto;
pub mod provider;

use std::sync::atomic::{AtomicUsize, Ordering};
use windows::core::{implement, Interface, Result, GUID, HRESULT};
use windows::Win32::Foundation::{CLASS_E_CLASSNOTAVAILABLE, E_POINTER, S_FALSE, S_OK};
use windows::Win32::System::Com::{IClassFactory, IClassFactory_Impl};
use windows_core::BOOL;

pub const CLSID: GUID = GUID::from_u128(0x9D4F7A21_6E8B_4C3A_B2D1_7A9C3E5F1B04);

pub static OBJECT_COUNT: AtomicUsize = AtomicUsize::new(0);

#[implement(IClassFactory)]
struct Factory;

impl IClassFactory_Impl for Factory_Impl {
    fn CreateInstance(
        &self,
        _punkouter: windows_core::Ref<'_, windows_core::IUnknown>,
        riid: *const GUID,
        ppvobject: *mut *mut core::ffi::c_void,
    ) -> Result<()> {
        if ppvobject.is_null() || riid.is_null() {
            return Err(E_POINTER.into());
        }
        unsafe { *ppvobject = std::ptr::null_mut() };
        let prov = provider::PairUpProvider::new();
        let unk: windows_core::IUnknown = prov.into();
        unsafe { unk.query(riid, ppvobject).ok() }
    }

    fn LockServer(&self, flock: BOOL) -> Result<()> {
        if flock.as_bool() {
            OBJECT_COUNT.fetch_add(1, Ordering::Relaxed);
        } else {
            OBJECT_COUNT.fetch_sub(1, Ordering::Relaxed);
        }
        Ok(())
    }
}

#[no_mangle]
pub unsafe extern "system" fn DllMain(_hinst: *mut core::ffi::c_void, _reason: u32, _reserved: *mut core::ffi::c_void) -> i32 {
    1
}

#[no_mangle]
pub unsafe extern "system" fn DllGetClassObject(
    rclsid: *const GUID,
    riid: *const GUID,
    ppv: *mut *mut core::ffi::c_void,
) -> HRESULT {
    if rclsid.is_null() || riid.is_null() || ppv.is_null() {
        return E_POINTER;
    }
    *ppv = std::ptr::null_mut();
    if *rclsid != CLSID {
        return CLASS_E_CLASSNOTAVAILABLE;
    }
    let factory: IClassFactory = Factory.into();
    factory.query(riid, ppv)
}

#[no_mangle]
pub extern "system" fn DllCanUnloadNow() -> HRESULT {
    if OBJECT_COUNT.load(Ordering::Acquire) == 0 {
        S_OK
    } else {
        S_FALSE
    }
}
