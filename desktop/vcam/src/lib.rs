//! PCRemoteCam.dll: the "PC Remote Phone Camera" picture source.
//!
//! PC Remote registers a Windows 11 virtual camera (MFCreateVirtualCamera) that names this DLL's
//! COM class. The Windows camera service loads it and, when an app (Zoom, Teams, a browser, OBS)
//! opens the camera, asks it for pictures. They come from the shared memory in share.rs; without
//! a phone the picture is black.
//!
//! Objects: class factory -> [Activate] (IMFActivate) -> [Source] (IMFMediaSourceEx) with one
//! [Stream] (IMFMediaStream2, NV12 1280x720). A thread per running stream answers sample requests
//! at the pace pictures arrive.
#![allow(non_snake_case, non_upper_case_globals)]

pub mod share;

use core::ffi::c_void;
use std::sync::mpsc::{channel, Receiver, Sender};
use std::sync::Mutex;
use std::time::{Duration, Instant};
use windows::Win32::Foundation::*;
use windows::Win32::Media::KernelStreaming::*;
use windows::Win32::Media::MediaFoundation::*;
use windows::Win32::System::Com::StructuredStorage::PROPVARIANT;
use windows::Win32::System::Com::*;
use windows_core::{implement, ComObject, IUnknown, Interface, Ref, Result, BOOL, GUID, HRESULT, PCWSTR, PWSTR};

const FPS: u32 = 30;
const STREAM_ID: u32 = 0;
const SET_NOT_FOUND: HRESULT = HRESULT(0x8007_0492u32 as i32);

fn fail<T>(hr: HRESULT) -> Result<T> {
    Err(hr.into())
}

/// Media Foundation objects are free-threaded; our own state sits behind mutexes.
macro_rules! free_threaded {
    ($($t:ident)*) => { $(unsafe impl Send for $t {} unsafe impl Sync for $t {})* };
}
free_threaded!(Activate Source Stream);

// ---------------------------------------------------------------- DLL entry points

#[implement(IClassFactory)]
struct Factory;

impl IClassFactory_Impl for Factory_Impl {
    fn CreateInstance(&self, outer: Ref<IUnknown>, iid: *const GUID, out: *mut *mut c_void) -> Result<()> {
        if outer.is_some() {
            return fail(CLASS_E_NOAGGREGATION);
        }
        let a: IMFActivate = Activate::new()?.into();
        unsafe { a.query(iid, out).ok() }
    }

    fn LockServer(&self, _lock: BOOL) -> Result<()> {
        Ok(())
    }
}

/// # Safety
/// Called by COM with valid pointers.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn DllGetClassObject(clsid: *const GUID, iid: *const GUID, out: *mut *mut c_void) -> HRESULT {
    unsafe {
        if clsid.is_null() || *clsid != GUID::from_u128(share::CLSID) {
            return CLASS_E_CLASSNOTAVAILABLE;
        }
        let f: IClassFactory = Factory.into();
        f.query(iid, out)
    }
}

/// Never while the service runs: a stream thread may still be finishing.
#[unsafe(no_mangle)]
pub extern "system" fn DllCanUnloadNow() -> HRESULT {
    S_FALSE
}

// ---------------------------------------------------------------- activation object

#[implement(IMFActivate)]
struct Activate {
    attrs: IMFAttributes,
    source: Mutex<Option<IMFMediaSource>>,
}

fn attributes(n: u32) -> Result<IMFAttributes> {
    let mut a = None;
    unsafe { MFCreateAttributes(&mut a, n)? };
    a.ok_or_else(|| E_FAIL.into())
}

impl Activate {
    fn new() -> Result<Activate> {
        Ok(Activate { attrs: attributes(4)?, source: Mutex::new(None) })
    }
}

impl IMFActivate_Impl for Activate_Impl {
    fn ActivateObject(&self, iid: *const GUID, out: *mut *mut c_void) -> Result<()> {
        let mut s = self.source.lock().unwrap();
        if s.is_none() {
            *s = Some(Source::create()?);
        }
        unsafe { s.as_ref().unwrap().query(iid, out).ok() }
    }

    fn ShutdownObject(&self) -> Result<()> {
        if let Some(s) = self.source.lock().unwrap().take() {
            let _ = unsafe { s.Shutdown() };
        }
        Ok(())
    }

    fn DetachObject(&self) -> Result<()> {
        *self.source.lock().unwrap() = None;
        Ok(())
    }
}

/// Forwards one IMFAttributes call to the inner store.
macro_rules! inner {
    ($s:ident.$f:ident($($a:expr),*)) => {
        unsafe { (Interface::vtable(&$s.attrs).$f)(Interface::as_raw(&$s.attrs), $($a),*).ok() }
    };
}

/// Same, for calls with one result value.
macro_rules! inner_out {
    ($s:ident.$f:ident($($a:expr),*)) => {{
        let mut v = Default::default();
        inner!($s.$f($($a,)* &mut v)).map(|_| v)
    }};
}

fn raw<T: Interface>(r: &Ref<T>) -> *mut c_void {
    r.as_ref().map_or(core::ptr::null_mut(), |x| x.as_raw())
}

impl IMFAttributes_Impl for Activate_Impl {
    fn GetItem(&self, k: *const GUID, v: *mut PROPVARIANT) -> Result<()> {
        inner!(self.GetItem(k, v as _))
    }
    fn GetItemType(&self, k: *const GUID) -> Result<MF_ATTRIBUTE_TYPE> {
        inner_out!(self.GetItemType(k))
    }
    fn CompareItem(&self, k: *const GUID, v: *const PROPVARIANT) -> Result<BOOL> {
        inner_out!(self.CompareItem(k, v as _))
    }
    fn Compare(&self, o: Ref<IMFAttributes>, t: MF_ATTRIBUTES_MATCH_TYPE) -> Result<BOOL> {
        inner_out!(self.Compare(raw::<IMFAttributes>(&o), t))
    }
    fn GetUINT32(&self, k: *const GUID) -> Result<u32> {
        inner_out!(self.GetUINT32(k))
    }
    fn GetUINT64(&self, k: *const GUID) -> Result<u64> {
        inner_out!(self.GetUINT64(k))
    }
    fn GetDouble(&self, k: *const GUID) -> Result<f64> {
        inner_out!(self.GetDouble(k))
    }
    fn GetGUID(&self, k: *const GUID) -> Result<GUID> {
        inner_out!(self.GetGUID(k))
    }
    fn GetStringLength(&self, k: *const GUID) -> Result<u32> {
        inner_out!(self.GetStringLength(k))
    }
    fn GetString(&self, k: *const GUID, v: PWSTR, n: u32, len: *mut u32) -> Result<()> {
        inner!(self.GetString(k, v, n, len))
    }
    fn GetAllocatedString(&self, k: *const GUID, v: *mut PWSTR, len: *mut u32) -> Result<()> {
        inner!(self.GetAllocatedString(k, v, len))
    }
    fn GetBlobSize(&self, k: *const GUID) -> Result<u32> {
        inner_out!(self.GetBlobSize(k))
    }
    fn GetBlob(&self, k: *const GUID, b: *mut u8, n: u32, len: *mut u32) -> Result<()> {
        inner!(self.GetBlob(k, b, n, len))
    }
    fn GetAllocatedBlob(&self, k: *const GUID, b: *mut *mut u8, len: *mut u32) -> Result<()> {
        inner!(self.GetAllocatedBlob(k, b, len))
    }
    fn GetUnknown(&self, k: *const GUID, iid: *const GUID, out: *mut *mut c_void) -> Result<()> {
        inner!(self.GetUnknown(k, iid, out))
    }
    fn SetItem(&self, k: *const GUID, v: *const PROPVARIANT) -> Result<()> {
        inner!(self.SetItem(k, v as _))
    }
    fn DeleteItem(&self, k: *const GUID) -> Result<()> {
        inner!(self.DeleteItem(k))
    }
    fn DeleteAllItems(&self) -> Result<()> {
        inner!(self.DeleteAllItems())
    }
    fn SetUINT32(&self, k: *const GUID, v: u32) -> Result<()> {
        inner!(self.SetUINT32(k, v))
    }
    fn SetUINT64(&self, k: *const GUID, v: u64) -> Result<()> {
        inner!(self.SetUINT64(k, v))
    }
    fn SetDouble(&self, k: *const GUID, v: f64) -> Result<()> {
        inner!(self.SetDouble(k, v))
    }
    fn SetGUID(&self, k: *const GUID, v: *const GUID) -> Result<()> {
        inner!(self.SetGUID(k, v))
    }
    fn SetString(&self, k: *const GUID, v: &PCWSTR) -> Result<()> {
        inner!(self.SetString(k, *v))
    }
    fn SetBlob(&self, k: *const GUID, b: *const u8, n: u32) -> Result<()> {
        inner!(self.SetBlob(k, b, n))
    }
    fn SetUnknown(&self, k: *const GUID, v: Ref<IUnknown>) -> Result<()> {
        inner!(self.SetUnknown(k, raw::<IUnknown>(&v)))
    }
    fn LockStore(&self) -> Result<()> {
        inner!(self.LockStore())
    }
    fn UnlockStore(&self) -> Result<()> {
        inner!(self.UnlockStore())
    }
    fn GetCount(&self) -> Result<u32> {
        inner_out!(self.GetCount())
    }
    fn GetItemByIndex(&self, i: u32, k: *mut GUID, v: *mut PROPVARIANT) -> Result<()> {
        inner!(self.GetItemByIndex(i, k, v as _))
    }
    fn CopyAllItems(&self, d: Ref<IMFAttributes>) -> Result<()> {
        inner!(self.CopyAllItems(raw::<IMFAttributes>(&d)))
    }
}

// ---------------------------------------------------------------- media source

#[implement(IMFMediaSourceEx, IMFGetService, IKsControl, IMFSampleAllocatorControl)]
struct Source {
    attrs: IMFAttributes,
    events: IMFMediaEventQueue,
    presentation: IMFPresentationDescriptor,
    /// None after Shutdown (also breaks the source <-> stream reference cycle).
    stream: Mutex<Option<ComObject<Stream>>>,
    started_before: Mutex<bool>,
}

fn video_type() -> Result<IMFMediaType> {
    unsafe {
        let t = MFCreateMediaType()?;
        let (w, h) = (share::W as u64, share::H as u64);
        t.SetGUID(&MF_MT_MAJOR_TYPE, &MFMediaType_Video)?;
        t.SetGUID(&MF_MT_SUBTYPE, &MFVideoFormat_NV12)?;
        t.SetUINT32(&MF_MT_INTERLACE_MODE, MFVideoInterlace_Progressive.0 as u32)?;
        t.SetUINT32(&MF_MT_ALL_SAMPLES_INDEPENDENT, 1)?;
        t.SetUINT32(&MF_MT_FIXED_SIZE_SAMPLES, 1)?;
        t.SetUINT32(&MF_MT_SAMPLE_SIZE, share::FRAME as u32)?;
        t.SetUINT32(&MF_MT_DEFAULT_STRIDE, share::W as u32)?;
        t.SetUINT32(&MF_MT_AVG_BITRATE, share::FRAME as u32 * 8 * FPS)?;
        // The pictures are converted as BT.601, 16-235 (what cameras of this kind send).
        t.SetUINT32(&MF_MT_YUV_MATRIX, MFVideoTransferMatrix_BT601.0 as u32)?;
        t.SetUINT32(&MF_MT_VIDEO_NOMINAL_RANGE, MFNominalRange_16_235.0 as u32)?;
        t.SetUINT64(&MF_MT_FRAME_SIZE, w << 32 | h)?;
        t.SetUINT64(&MF_MT_FRAME_RATE, (FPS as u64) << 32 | 1)?;
        t.SetUINT64(&MF_MT_PIXEL_ASPECT_RATIO, 1 << 32 | 1)?;
        Ok(t)
    }
}

fn mark_stream(a: &IMFAttributes) -> Result<()> {
    unsafe {
        a.SetGUID(&MF_DEVICESTREAM_STREAM_CATEGORY, &PINNAME_VIDEO_CAPTURE)?;
        a.SetUINT32(&MF_DEVICESTREAM_STREAM_ID, STREAM_ID)?;
        a.SetUINT32(&MF_DEVICESTREAM_FRAMESERVER_SHARED, 1)?;
        a.SetUINT32(&MF_DEVICESTREAM_ATTRIBUTE_FRAMESOURCE_TYPES, MFFrameSourceTypes_Color.0 as u32)
    }
}

impl Source {
    fn create() -> Result<IMFMediaSource> {
        unsafe {
            let desc = MFCreateStreamDescriptor(STREAM_ID, &[Some(video_type()?)])?;
            desc.GetMediaTypeHandler()?.SetCurrentMediaType(&video_type()?)?;
            mark_stream(&desc.cast()?)?;
            let stream_attrs = attributes(4)?;
            mark_stream(&stream_attrs)?;
            let presentation = MFCreatePresentationDescriptor(Some(&[Some(desc.clone())]))?;
            presentation.SelectStream(0)?;

            let attrs = attributes(4)?;
            // Tells apps this is a plain camera (no HDR or other profiles).
            if let (Ok(all), Ok(p)) = (MFCreateSensorProfileCollection(), MFCreateSensorProfile(&KSCAMERAPROFILE_Legacy, 0, PCWSTR::null())) {
                let _ = p.AddProfileFilter(STREAM_ID, windows_core::w!("((RES==;FRT<=30,1;SUT==))"));
                let _ = all.AddProfile(&p);
                let _ = attrs.SetUnknown(&MF_DEVICEMFT_SENSORPROFILE_COLLECTION, &all);
            }

            let obj = ComObject::new(Source {
                attrs,
                events: MFCreateEventQueue()?,
                presentation,
                stream: Mutex::new(None),
                started_before: Mutex::new(false),
            });
            let source: IMFMediaSource = obj.to_interface::<IMFMediaSourceEx>().cast()?;
            let stream = ComObject::new(Stream {
                source: Mutex::new(Some(source.clone())),
                attrs: stream_attrs,
                desc,
                events: MFCreateEventQueue()?,
                worker: Mutex::new(None),
            });
            *obj.stream.lock().unwrap() = Some(stream);
            Ok(source)
        }
    }

    fn live(&self) -> Result<ComObject<Stream>> {
        self.stream.lock().unwrap().clone().ok_or_else(|| MF_E_SHUTDOWN.into())
    }
}

impl IMFMediaSource_Impl for Source_Impl {
    fn GetCharacteristics(&self) -> Result<u32> {
        self.live()?;
        Ok(MFMEDIASOURCE_IS_LIVE.0 as u32)
    }

    fn CreatePresentationDescriptor(&self) -> Result<IMFPresentationDescriptor> {
        self.live()?;
        unsafe { self.presentation.Clone() }
    }

    fn Start(&self, pd: Ref<IMFPresentationDescriptor>, _format: *const GUID, _pos: *const PROPVARIANT) -> Result<()> {
        let stream = self.live()?;
        let pd = pd.ok()?;
        unsafe {
            let (mut selected, mut desc) = (BOOL(0), None);
            pd.GetStreamDescriptorByIndex(0, &mut selected, &mut desc)?;
            if selected.as_bool() {
                let known = std::mem::replace(&mut *self.started_before.lock().unwrap(), true);
                let ty = if known { MEUpdatedStream } else { MENewStream };
                let unk: IUnknown = stream.to_interface::<IMFMediaStream2>().cast()?;
                self.events.QueueEventParamUnk(ty.0 as u32, &GUID::zeroed(), S_OK, &unk)?;
                stream.start()?;
            }
            let now = PROPVARIANT::from(MFGetSystemTime());
            self.events.QueueEventParamVar(MESourceStarted.0 as u32, &GUID::zeroed(), S_OK, &now)
        }
    }

    fn Stop(&self) -> Result<()> {
        self.live()?.stop()?;
        let now = unsafe { PROPVARIANT::from(MFGetSystemTime()) };
        unsafe { self.events.QueueEventParamVar(MESourceStopped.0 as u32, &GUID::zeroed(), S_OK, &now) }
    }

    fn Pause(&self) -> Result<()> {
        fail(MF_E_INVALID_STATE_TRANSITION)
    }

    fn Shutdown(&self) -> Result<()> {
        let stream = self.stream.lock().unwrap().take().ok_or(MF_E_SHUTDOWN)?;
        stream.shutdown();
        unsafe { self.events.Shutdown() }
    }
}

impl IMFMediaSourceEx_Impl for Source_Impl {
    fn GetSourceAttributes(&self) -> Result<IMFAttributes> {
        self.live()?;
        Ok(self.attrs.clone())
    }

    fn GetStreamAttributes(&self, id: u32) -> Result<IMFAttributes> {
        if id != STREAM_ID {
            return fail(MF_E_INVALIDSTREAMNUMBER);
        }
        Ok(self.live()?.attrs.clone())
    }

    fn SetD3DManager(&self, _manager: Ref<IUnknown>) -> Result<()> {
        Ok(()) // pictures stay in normal memory
    }
}

macro_rules! event_generator {
    ($t:ident) => {
        impl IMFMediaEventGenerator_Impl for $t {
            fn GetEvent(&self, flags: MEDIA_EVENT_GENERATOR_GET_EVENT_FLAGS) -> Result<IMFMediaEvent> {
                unsafe { self.events.GetEvent(flags.0) }
            }
            fn BeginGetEvent(&self, cb: Ref<IMFAsyncCallback>, state: Ref<IUnknown>) -> Result<()> {
                unsafe { self.events.BeginGetEvent(cb.ok()?, state.as_ref()) }
            }
            fn EndGetEvent(&self, r: Ref<IMFAsyncResult>) -> Result<IMFMediaEvent> {
                unsafe { self.events.EndGetEvent(r.ok()?) }
            }
            fn QueueEvent(&self, met: u32, ext: *const GUID, status: HRESULT, v: *const PROPVARIANT) -> Result<()> {
                unsafe { self.events.QueueEventParamVar(met, ext, status, v) }
            }
        }
    };
}
event_generator!(Source_Impl);
event_generator!(Stream_Impl);

macro_rules! no_controls {
    ($t:ident) => {
        // No zoom, exposure or other camera controls: "not found" is the expected answer.
        impl IKsControl_Impl for $t {
            fn KsProperty(&self, _: *const KSIDENTIFIER, _: u32, _: *mut c_void, _: u32, _: *mut u32) -> Result<()> {
                fail(SET_NOT_FOUND)
            }
            fn KsMethod(&self, _: *const KSIDENTIFIER, _: u32, _: *mut c_void, _: u32, _: *mut u32) -> Result<()> {
                fail(SET_NOT_FOUND)
            }
            fn KsEvent(&self, _: *const KSIDENTIFIER, _: u32, _: *mut c_void, _: u32, _: *mut u32) -> Result<()> {
                fail(SET_NOT_FOUND)
            }
        }
    };
}
no_controls!(Source_Impl);
no_controls!(Stream_Impl);

impl IMFGetService_Impl for Source_Impl {
    fn GetService(&self, _service: *const GUID, _iid: *const GUID, _out: *mut *mut c_void) -> Result<()> {
        fail(MF_E_UNSUPPORTED_SERVICE)
    }
}

impl IMFSampleAllocatorControl_Impl for Source_Impl {
    fn SetDefaultAllocator(&self, _stream: u32, _allocator: Ref<IUnknown>) -> Result<()> {
        Ok(())
    }

    fn GetAllocatorUsage(&self, stream: u32, input: *mut u32, usage: *mut MFSampleAllocatorUsage) -> Result<()> {
        if stream != STREAM_ID {
            return fail(MF_E_INVALIDSTREAMNUMBER);
        }
        unsafe {
            if !input.is_null() {
                *input = stream;
            }
            if usage.is_null() {
                return fail(E_POINTER);
            }
            *usage = MFSampleAllocatorUsage_UsesCustomAllocator;
        }
        Ok(())
    }
}

// ---------------------------------------------------------------- stream

#[implement(IMFMediaStream2, IKsControl)]
struct Stream {
    source: Mutex<Option<IMFMediaSource>>,
    attrs: IMFAttributes,
    desc: IMFStreamDescriptor,
    events: IMFMediaEventQueue,
    /// Requests go here while running; dropping it ends the thread.
    worker: Mutex<Option<Sender<Token>>>,
}

/// The token an app sent with its request (free-threaded Media Foundation object).
struct Token(Option<IUnknown>);
unsafe impl Send for Token {}
struct Events(IMFMediaEventQueue);
unsafe impl Send for Events {}

impl Stream {
    fn start(&self) -> Result<()> {
        let (tx, rx) = channel();
        let events = Events(self.events.clone());
        std::thread::Builder::new()
            .name("pcremote-cam".into())
            .spawn(move || pump(events, rx))
            .map_err(|_| windows_core::Error::from(E_FAIL))?;
        *self.worker.lock().unwrap() = Some(tx);
        self.event(MEStreamStarted)
    }

    fn stop(&self) -> Result<()> {
        if self.worker.lock().unwrap().take().is_none() {
            return Ok(());
        }
        self.event(MEStreamStopped)
    }

    fn event(&self, ty: MF_EVENT_TYPE) -> Result<()> {
        let now = unsafe { PROPVARIANT::from(MFGetSystemTime()) };
        unsafe { self.events.QueueEventParamVar(ty.0 as u32, &GUID::zeroed(), S_OK, &now) }
    }

    fn shutdown(&self) {
        *self.worker.lock().unwrap() = None;
        *self.source.lock().unwrap() = None;
        let _ = unsafe { self.events.Shutdown() };
    }
}

impl IMFMediaStream_Impl for Stream_Impl {
    fn GetMediaSource(&self) -> Result<IMFMediaSource> {
        self.source.lock().unwrap().clone().ok_or_else(|| MF_E_SHUTDOWN.into())
    }

    fn GetStreamDescriptor(&self) -> Result<IMFStreamDescriptor> {
        Ok(self.desc.clone())
    }

    fn RequestSample(&self, token: Ref<IUnknown>) -> Result<()> {
        match self.worker.lock().unwrap().as_ref() {
            Some(tx) => tx.send(Token(token.cloned())).map_err(|_| MF_E_SHUTDOWN.into()),
            None => fail(MF_E_INVALIDREQUEST),
        }
    }
}

impl IMFMediaStream2_Impl for Stream_Impl {
    fn SetStreamState(&self, state: MF_STREAM_STATE) -> Result<()> {
        let running = self.worker.lock().unwrap().is_some();
        match state {
            MF_STREAM_STATE_RUNNING if !running => self.start(),
            MF_STREAM_STATE_RUNNING => Ok(()),
            MF_STREAM_STATE_STOPPED => self.stop(),
            _ => fail(MF_E_INVALID_STATE_TRANSITION),
        }
    }

    fn GetStreamState(&self) -> Result<MF_STREAM_STATE> {
        Ok(if self.worker.lock().unwrap().is_some() { MF_STREAM_STATE_RUNNING } else { MF_STREAM_STATE_STOPPED })
    }
}

/// Answers sample requests until the stream stops: a new phone picture as soon as there is one,
/// the last one again after 100 ms without (apps treat a silent camera as broken).
fn pump(events: Events, requests: Receiver<Token>) {
    let events = events; // moves the wrapper in whole, not just its (non-Send) field
    let _ = unsafe { CoInitializeEx(None, COINIT_MULTITHREADED) };
    let mut share = share::Reader::open();
    let mut last_open = Instant::now();
    let mut last_seq = 0u64;
    let mut last_sent = Instant::now();
    for token in requests {
        // Never faster than the announced frame rate (with a little slack).
        if let Some(rest) = Duration::from_millis(30).checked_sub(last_sent.elapsed()) {
            std::thread::sleep(rest);
        }
        while last_sent.elapsed() < Duration::from_millis(100) && share.as_ref().is_none_or(|s| s.seq() == last_seq) {
            std::thread::sleep(Duration::from_millis(2));
        }
        // The phone stopped, or PC Remote restarted with new memory: look again now and then.
        if share.as_ref().is_none_or(|s| s.age() > 1500) && last_open.elapsed() > Duration::from_millis(500) {
            last_open = Instant::now();
            share = None; // let go of the old memory first
            share = share.or_else(share::Reader::open);
        }
        last_sent = Instant::now();
        match picture(share.as_ref(), &mut last_seq, token.0) {
            Ok(s) => {
                if unsafe { events.0.QueueEventParamUnk(MEMediaSample.0 as u32, &GUID::zeroed(), S_OK, &s) }.is_err() {
                    break;
                }
            }
            Err(e) => {
                let _ = unsafe { events.0.QueueEventParamVar(MEError.0 as u32, &GUID::zeroed(), e.code(), &PROPVARIANT::default()) };
            }
        }
    }
    unsafe { CoUninitialize() };
}

fn picture(share: Option<&share::Reader>, last_seq: &mut u64, token: Option<IUnknown>) -> Result<IMFSample> {
    unsafe {
        let buf = MFCreateMemoryBuffer(share::FRAME as u32)?;
        let mut p = core::ptr::null_mut();
        buf.Lock(&mut p, None, None)?;
        let out = core::slice::from_raw_parts_mut(p, share::FRAME);
        match share.filter(|s| s.seq() > 0 && s.age() < 3000) {
            Some(s) => *last_seq = s.read(out),
            None => {
                let (y, uv) = out.split_at_mut(share::W * share::H);
                y.fill(16);
                uv.fill(128);
            }
        }
        buf.Unlock()?;
        buf.SetCurrentLength(share::FRAME as u32)?;
        let sample = MFCreateSample()?;
        sample.AddBuffer(&buf)?;
        sample.SetSampleTime(MFGetSystemTime())?;
        sample.SetSampleDuration(10_000_000 / FPS as i64)?;
        if let Some(t) = token {
            sample.SetUnknown(&MFSampleExtension_Token, &t)?;
        }
        Ok(sample)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// The way Windows uses the DLL: class factory, activation, then a source reader pulling
    /// pictures that a writer (PC Remote) puts into shared memory.
    #[test]
    fn delivers_the_phones_pictures() {
        unsafe {
            CoInitializeEx(None, COINIT_MULTITHREADED).ok().unwrap();
            MFStartup(MF_VERSION, MFSTARTUP_NOSOCKET).unwrap();
            let mut f: *mut c_void = core::ptr::null_mut();
            DllGetClassObject(&GUID::from_u128(share::CLSID), &IClassFactory::IID, &mut f).ok().unwrap();
            let f = IClassFactory::from_raw(f);
            let act: IMFActivate = f.CreateInstance(None::<&IUnknown>).unwrap();
            // The activation object is also a working attribute store.
            act.SetUINT32(&MF_DEVICESTREAM_STREAM_ID, 7).unwrap();
            assert_eq!(act.GetUINT32(&MF_DEVICESTREAM_STREAM_ID).unwrap(), 7);
            assert_eq!(act.GetCount().unwrap(), 1);
            let src: IMFMediaSource = act.ActivateObject().unwrap();
            assert!(src.cast::<IMFMediaSourceEx>().unwrap().GetStreamAttributes(0).is_ok());
            assert!(src.cast::<IKsControl>().is_ok());
            let reader = MFCreateSourceReaderFromMediaSource(&src, None).unwrap();
            let any = MF_SOURCE_READER_FIRST_VIDEO_STREAM.0 as u32;
            let pull = || loop {
                let mut s = None;
                let mut flags = 0u32;
                reader.ReadSample(any, 0, None, Some(&mut flags), None, Some(&mut s)).unwrap();
                assert_eq!(flags & MF_SOURCE_READERF_ERROR.0 as u32, 0);
                if let Some(s) = s {
                    let b = s.ConvertToContiguousBuffer().unwrap();
                    let (mut p, mut n) = (core::ptr::null_mut(), 0u32);
                    b.Lock(&mut p, None, Some(&mut n)).unwrap();
                    assert_eq!(n as usize, share::FRAME);
                    let r = (*p, *p.add(share::W * share::H));
                    b.Unlock().unwrap();
                    return r;
                }
            };
            assert_eq!(pull(), (16, 128), "black without a phone");

            let mut w = share::Writer::create().unwrap();
            println!("global memory: {}", w.global);
            w.write(|b| b.fill(1));
            let t = Instant::now();
            while pull().0 != 1 {
                assert!(t.elapsed() < Duration::from_secs(3), "finds the phone's pictures");
            }
            // Every new picture arrives quickly, in order.
            let mut worst = Duration::ZERO;
            for i in 2..40u8 {
                let t = Instant::now();
                w.write(|b| b.fill(i));
                while pull().0 != i {
                    assert!(t.elapsed() < Duration::from_secs(1));
                }
                worst = worst.max(t.elapsed());
            }
            println!("worst delay {worst:?}");
            assert!(worst < Duration::from_millis(150));
            let t = Instant::now();
            for _ in 0..30 {
                pull();
            }
            assert!(t.elapsed() > Duration::from_millis(800), "never floods the app");
            drop(reader);
            act.ShutdownObject().unwrap();
            assert!(src.GetCharacteristics().is_err());
        }
    }
}
