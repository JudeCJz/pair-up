//! `ICredentialProvider` and `ICredentialProviderCredential` implementation for Pair Up
//! fingerprint unlock.
//!
//! Tile fields:
//!   0: Large text label ("Pair Up Fingerprint")
//!   1: Small status text ("Tap to unlock with your phone" / waiting / error)
//!   2: Submit button ("Unlock with Phone")

use crate::pipe;
use crate::proto::{
    CpRequest, REQ_CANCEL_CHALLENGE, REQ_POLL_CHALLENGE, REQ_START_CHALLENGE, REQ_STATUS,
    ST_CANCELLED, ST_NOT_ENROLLED, ST_NOT_RUNNING, ST_READY, ST_VERIFIED, ST_WAITING,
};
use crate::OBJECT_COUNT;
use std::sync::atomic::Ordering;
use std::sync::Mutex;
use std::time::{Duration, Instant};
use windows::core::{implement, Result, GUID, PCWSTR, PWSTR};
use windows::Win32::Foundation::{E_INVALIDARG, E_NOTIMPL, E_POINTER, S_OK};
use windows::Win32::System::Com::CoTaskMemAlloc;
use windows::Win32::UI::Shell::{
    CREDENTIAL_PROVIDER_CREDENTIAL_SERIALIZATION, CREDENTIAL_PROVIDER_FIELD_DESCRIPTOR,
    CREDENTIAL_PROVIDER_GET_SERIALIZATION_RESPONSE, CREDENTIAL_PROVIDER_STATUS_ICON,
    CREDENTIAL_PROVIDER_USAGE_SCENARIO, CPGSR_NO_CREDENTIAL_FINISHED, CPGSR_RETURN_CREDENTIAL_FINISHED,
    CPFT_LARGE_TEXT, CPFT_SMALL_TEXT, CPFT_SUBMIT_BUTTON, CPFS_DISPLAY_IN_BOTH,
    CPUS_UNLOCK_WORKSTATION, CPSI_ERROR, CPSI_NONE, CPSI_SUCCESS,
    ICredentialProvider, ICredentialProvider_Impl,
    ICredentialProviderCredential, ICredentialProviderCredential_Impl,
    ICredentialProviderCredentialEvents, ICredentialProviderEvents,
};
use windows_core::BOOL;

const FIELD_TITLE: u32 = 0;
const FIELD_STATUS: u32 = 1;
const FIELD_SUBMIT: u32 = 2;
const FIELD_COUNT: u32 = 3;

const POLL_INTERVAL: Duration = Duration::from_millis(250);
const CHALLENGE_TIMEOUT: Duration = Duration::from_secs(45);

fn alloc_pwstr(s: &str) -> Result<PWSTR> {
    let wide: Vec<u16> = s.encode_utf16().chain(std::iter::once(0)).collect();
    let bytes = wide.len() * 2;
    let ptr = unsafe { CoTaskMemAlloc(bytes) } as *mut u16;
    if ptr.is_null() {
        return Err(E_POINTER.into());
    }
    unsafe { std::ptr::copy_nonoverlapping(wide.as_ptr(), ptr, wide.len()) };
    Ok(PWSTR(ptr))
}

struct SendCred(ICredentialProviderCredential);
unsafe impl Send for SendCred {}
unsafe impl Sync for SendCred {}

#[implement(ICredentialProvider)]
pub struct PairUpProvider {
    usage: Mutex<CREDENTIAL_PROVIDER_USAGE_SCENARIO>,
    cred: Mutex<Option<SendCred>>,
}

impl PairUpProvider {
    pub fn new() -> Self {
        OBJECT_COUNT.fetch_add(1, Ordering::Relaxed);
        Self {
            usage: Mutex::new(CREDENTIAL_PROVIDER_USAGE_SCENARIO(0)),
            cred: Mutex::new(None),
        }
    }
}

impl Drop for PairUpProvider {
    fn drop(&mut self) {
        OBJECT_COUNT.fetch_sub(1, Ordering::Relaxed);
    }
}

impl ICredentialProvider_Impl for PairUpProvider_Impl {
    fn SetUsageScenario(&self, cpus: CREDENTIAL_PROVIDER_USAGE_SCENARIO, _dwflags: u32) -> Result<()> {
        if cpus != CPUS_UNLOCK_WORKSTATION {
            return Err(E_NOTIMPL.into());
        }
        *self.usage.lock().unwrap_or_else(|e| e.into_inner()) = cpus;
        let reply = pipe::call(&CpRequest::new(REQ_STATUS, 0));
        if reply.status == ST_READY {
            let c: ICredentialProviderCredential = PairUpCredential::new().into();
            *self.cred.lock().unwrap_or_else(|e| e.into_inner()) = Some(SendCred(c));
            Ok(())
        } else {
            *self.cred.lock().unwrap_or_else(|e| e.into_inner()) = None;
            Err(E_NOTIMPL.into())
        }
    }

    fn SetSerialization(&self, _pcpcs: *const CREDENTIAL_PROVIDER_CREDENTIAL_SERIALIZATION) -> Result<()> {
        Err(E_NOTIMPL.into())
    }

    fn Advise(&self, _pcpe: windows_core::Ref<'_, ICredentialProviderEvents>, _upadvisecontext: usize) -> Result<()> {
        Ok(())
    }

    fn UnAdvise(&self) -> Result<()> {
        Ok(())
    }

    fn GetFieldDescriptorCount(&self) -> Result<u32> {
        Ok(FIELD_COUNT)
    }

    fn GetFieldDescriptorAt(&self, dwindex: u32) -> Result<*mut CREDENTIAL_PROVIDER_FIELD_DESCRIPTOR> {
        let (field_id, cpft, label) = match dwindex {
            FIELD_TITLE => (FIELD_TITLE, CPFT_LARGE_TEXT, "Pair Up Fingerprint"),
            FIELD_STATUS => (FIELD_STATUS, CPFT_SMALL_TEXT, "Status"),
            FIELD_SUBMIT => (FIELD_SUBMIT, CPFT_SUBMIT_BUTTON, "Unlock with Phone"),
            _ => return Err(E_INVALIDARG.into()),
        };
        let ptr = unsafe { CoTaskMemAlloc(std::mem::size_of::<CREDENTIAL_PROVIDER_FIELD_DESCRIPTOR>()) }
            as *mut CREDENTIAL_PROVIDER_FIELD_DESCRIPTOR;
        if ptr.is_null() {
            return Err(E_POINTER.into());
        }
        unsafe {
            (*ptr).dwFieldID = field_id;
            (*ptr).cpft = cpft;
            (*ptr).pszLabel = alloc_pwstr(label)?;
            (*ptr).guidFieldType = GUID::zeroed();
        }
        Ok(ptr)
    }

    fn GetCredentialCount(&self, pdwcount: *mut u32, pdwdefault: *mut u32, pbautologonwithdefault: *mut BOOL) -> Result<()> {
        if pdwcount.is_null() || pdwdefault.is_null() || pbautologonwithdefault.is_null() {
            return Err(E_POINTER.into());
        }
        let has = self.cred.lock().unwrap_or_else(|e| e.into_inner()).is_some();
        unsafe {
            *pdwcount = if has { 1 } else { 0 };
            *pdwdefault = if has { 0 } else { u32::MAX };
            *pbautologonwithdefault = BOOL(0);
        }
        Ok(())
    }

    fn GetCredentialAt(&self, dwindex: u32) -> Result<ICredentialProviderCredential> {
        if dwindex != 0 {
            return Err(E_INVALIDARG.into());
        }
        self.cred
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .as_ref()
            .map(|sc| sc.0.clone())
            .ok_or_else(|| E_INVALIDARG.into())
    }
}

#[implement(ICredentialProviderCredential)]
struct PairUpCredential {
    active_session: Mutex<Option<u64>>,
    status_text: Mutex<String>,
}

impl PairUpCredential {
    fn new() -> Self {
        OBJECT_COUNT.fetch_add(1, Ordering::Relaxed);
        Self {
            active_session: Mutex::new(None),
            status_text: Mutex::new("Touch fingerprint on your phone to unlock".to_string()),
        }
    }
}

impl Drop for PairUpCredential {
    fn drop(&mut self) {
        if let Some(sid) = *self.active_session.lock().unwrap_or_else(|e| e.into_inner()) {
            let _ = pipe::call(&CpRequest::new(REQ_CANCEL_CHALLENGE, sid));
        }
        OBJECT_COUNT.fetch_sub(1, Ordering::Relaxed);
    }
}

impl ICredentialProviderCredential_Impl for PairUpCredential_Impl {
    fn Advise(&self, _pcpce: windows_core::Ref<'_, ICredentialProviderCredentialEvents>) -> Result<()> {
        Ok(())
    }

    fn UnAdvise(&self) -> Result<()> {
        Ok(())
    }

    fn SetSelected(&self) -> Result<BOOL> {
        Ok(BOOL(0))
    }

    fn SetDeselected(&self) -> Result<()> {
        if let Some(sid) = self.active_session.lock().unwrap_or_else(|e| e.into_inner()).take() {
            let _ = pipe::call(&CpRequest::new(REQ_CANCEL_CHALLENGE, sid));
        }
        Ok(())
    }

    fn GetFieldState(
        &self,
        dwfieldid: u32,
        pcpfs: *mut windows::Win32::UI::Shell::CREDENTIAL_PROVIDER_FIELD_STATE,
        pcpfis: *mut windows::Win32::UI::Shell::CREDENTIAL_PROVIDER_FIELD_INTERACTIVE_STATE,
    ) -> Result<()> {
        if dwfieldid >= FIELD_COUNT || pcpfs.is_null() || pcpfis.is_null() {
            return Err(E_INVALIDARG.into());
        }
        unsafe {
            *pcpfs = CPFS_DISPLAY_IN_BOTH;
            *pcpfis = windows::Win32::UI::Shell::CPFIS_NONE;
        }
        Ok(())
    }

    fn GetStringValue(&self, dwfieldid: u32) -> Result<PWSTR> {
        match dwfieldid {
            FIELD_TITLE => alloc_pwstr("Pair Up Fingerprint"),
            FIELD_STATUS => {
                let text = self.status_text.lock().unwrap_or_else(|e| e.into_inner()).clone();
                alloc_pwstr(&text)
            }
            FIELD_SUBMIT => alloc_pwstr("Unlock with Phone"),
            _ => Err(E_INVALIDARG.into()),
        }
    }

    fn GetBitmapValue(&self, _dwfieldid: u32) -> Result<windows::Win32::Graphics::Gdi::HBITMAP> {
        Err(E_NOTIMPL.into())
    }

    fn GetCheckboxValue(&self, _dwfieldid: u32, _pbchecked: *mut BOOL, _ppszlabel: *mut PWSTR) -> Result<()> {
        Err(E_NOTIMPL.into())
    }

    fn GetSubmitButtonValue(&self, dwfieldid: u32) -> Result<u32> {
        if dwfieldid == FIELD_SUBMIT {
            Ok(FIELD_STATUS)
        } else {
            Err(E_INVALIDARG.into())
        }
    }

    fn GetComboBoxValueCount(&self, _dwfieldid: u32, _pcitems: *mut u32, _pdwselecteditem: *mut u32) -> Result<()> {
        Err(E_NOTIMPL.into())
    }

    fn GetComboBoxValueAt(&self, _dwfieldid: u32, _dwitem: u32) -> Result<PWSTR> {
        Err(E_NOTIMPL.into())
    }

    fn SetStringValue(&self, _dwfieldid: u32, _psz: &PCWSTR) -> Result<()> {
        Err(E_NOTIMPL.into())
    }

    fn SetCheckboxValue(&self, _dwfieldid: u32, _bchecked: BOOL) -> Result<()> {
        Err(E_NOTIMPL.into())
    }

    fn SetComboBoxSelectedValue(&self, _dwfieldid: u32, _dwselecteditem: u32) -> Result<()> {
        Err(E_NOTIMPL.into())
    }

    fn CommandLinkClicked(&self, _dwfieldid: u32) -> Result<()> {
        Err(E_NOTIMPL.into())
    }

    fn GetSerialization(
        &self,
        pcpgsr: *mut CREDENTIAL_PROVIDER_GET_SERIALIZATION_RESPONSE,
        pcpcs: *mut CREDENTIAL_PROVIDER_CREDENTIAL_SERIALIZATION,
        ppszoptionalstatustext: *mut PWSTR,
        pcpsioptionalstatusicon: *mut CREDENTIAL_PROVIDER_STATUS_ICON,
    ) -> Result<()> {
        if pcpgsr.is_null() || pcpcs.is_null() || ppszoptionalstatustext.is_null() || pcpsioptionalstatusicon.is_null() {
            return Err(E_POINTER.into());
        }
        unsafe {
            *pcpgsr = CPGSR_NO_CREDENTIAL_FINISHED;
            *pcpsioptionalstatusicon = CPSI_ERROR;
            *ppszoptionalstatustext = PWSTR::null();
        }

        // Ask PairUpUnlock service to dispatch a one-time challenge to the paired phone.
        let start = pipe::call(&CpRequest::new(REQ_START_CHALLENGE, 0));
        if start.status == ST_NOT_RUNNING {
            unsafe { *ppszoptionalstatustext = alloc_pwstr("Pair Up is not running for this account")? };
            return Ok(());
        }
        if start.status == ST_NOT_ENROLLED {
            unsafe { *ppszoptionalstatustext = alloc_pwstr("No phone fingerprint key enrolled in Pair Up")? };
            return Ok(());
        }
        if start.status != ST_WAITING || start.session_id == 0 {
            unsafe { *ppszoptionalstatustext = alloc_pwstr("Could not reach your paired phone")? };
            return Ok(());
        }

        let sid = start.session_id;
        *self.active_session.lock().unwrap_or_else(|e| e.into_inner()) = Some(sid);
        let started = Instant::now();

        let mut reply = start;
        while started.elapsed() < CHALLENGE_TIMEOUT {
            std::thread::sleep(POLL_INTERVAL);
            reply = pipe::call(&CpRequest::new(REQ_POLL_CHALLENGE, sid));
            if reply.status != ST_WAITING {
                break;
            }
        }
        *self.active_session.lock().unwrap_or_else(|e| e.into_inner()) = None;

        match reply.status {
            ST_VERIFIED => {
                // In a full KERB_INTERACTIVE_UNLOCK_LOGON pack, the service supplies the
                // DPAPI-unwrapped credential only after verifying the hardware ECDSA signature.
                let status = if reply.secret_len > 0 {
                    unsafe {
                        *pcpgsr = CPGSR_RETURN_CREDENTIAL_FINISHED;
                        *pcpsioptionalstatusicon = CPSI_SUCCESS;
                        *ppszoptionalstatustext = alloc_pwstr("Verified on phone")?;
                    }
                    S_OK
                } else {
                    unsafe {
                        *pcpsioptionalstatusicon = CPSI_NONE;
                        *ppszoptionalstatustext = alloc_pwstr("Verified on phone — credential not yet configured")?;
                    }
                    S_OK
                };
                reply.wipe_secret();
                let _ = status;
                Ok(())
            }
            ST_CANCELLED => {
                unsafe { *ppszoptionalstatustext = alloc_pwstr("Fingerprint unlock cancelled on phone")? };
                Ok(())
            }
            _ => {
                unsafe { *ppszoptionalstatustext = alloc_pwstr("Fingerprint unlock timed out or failed")? };
                Ok(())
            }
        }
    }

    fn ReportResult(
        &self,
        _ntsstatus: windows::Win32::Foundation::NTSTATUS,
        _ntssubstatus: windows::Win32::Foundation::NTSTATUS,
        ppszoptionalstatustext: *mut PWSTR,
        pcpsioptionalstatusicon: *mut CREDENTIAL_PROVIDER_STATUS_ICON,
    ) -> Result<()> {
        if !ppszoptionalstatustext.is_null() {
            unsafe { *ppszoptionalstatustext = PWSTR::null() };
        }
        if !pcpsioptionalstatusicon.is_null() {
            unsafe { *pcpsioptionalstatusicon = CPSI_NONE };
        }
        Ok(())
    }
}
