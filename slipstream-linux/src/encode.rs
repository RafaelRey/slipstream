#[cfg(feature = "cuda")]
use std::os::fd::AsRawFd;
use std::str::FromStr;
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};

use catplay_carplay::video::AvccConfig;
use libslipstream::access_unit::{AccessUnit, NAL_SIZE_LEN, split_access_unit};
use eyre::{Result, eyre};
use futures::StreamExt;
use gstreamer as gst;
use gstreamer::prelude::*;
use gstreamer_allocators::DmaBufAllocator;
use gstreamer_allocators::prelude::*;
use gstreamer_app as gst_app;
use gstreamer_video as gst_video;
use smithay::backend::allocator::Buffer as _;
use smithay::backend::allocator::Fourcc;
use smithay::backend::allocator::dmabuf::Dmabuf;
use std::os::fd::BorrowedFd;
use tokio::sync::{mpsc, watch};
use tokio_util::task::AbortOnDropHandle;

use crate::compositor::CapturedFrame;
use crate::config::{CodecChoice, ZeroCopyMode};
use libslipstream::airplay::{EncodedFrame, VideoCodec};

/// Encoder descriptions use `{kbps}` or `{bps}`, since encoders disagree on units.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Bitrate {
    kbps: u32,
}

impl Bitrate {
    pub fn from_kbps(kbps: u32) -> Self {
        Self { kbps }
    }

    fn apply(self, desc: &str) -> String {
        desc.replace("{kbps}", &self.kbps.to_string())
            .replace("{bps}", &(self.kbps as u64 * 1000).to_string())
    }
}

impl Default for Bitrate {
    fn default() -> Self {
        Self::from_kbps(crate::config::DEFAULT_BITRATE_KBPS)
    }
}

impl std::fmt::Display for Bitrate {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "{} kbit/s", self.kbps)
    }
}

/// Lets a frame be re-pushed without copying.
struct FrameData(Arc<CapturedFrame>);

impl AsRef<[u8]> for FrameData {
    fn as_ref(&self) -> &[u8] {
        match &*self.0 {
            CapturedFrame::Shm { data, .. } => data,
            CapturedFrame::Dmabuf(_) => &[],
        }
    }
}

/// Chosen with the encode chain, so the buffer kind matches its first element.
enum FrameFeeder {
    Shm,
    DmaDrm(DmaBufAllocator),
    #[cfg(feature = "cuda")]
    Cuda(Arc<cuda_dmabuf::CudaImporter>),
}

#[derive(Clone)]
pub enum EncodeBackend {
    Hw {
        backend: &'static HwBackend,
        codec: VideoCodec,
        /// `Some` exactly for [`Import::Cuda`].
        #[cfg(feature = "cuda")]
        importer: Option<Arc<cuda_dmabuf::CudaImporter>>,
    },
    /// System-memory frames, to a hardware encoder if there is one.
    Software { codec: VideoCodec },
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum FrameFormat {
    Shm,
    Argb,
    /// Converted by [`crate::nv12`].
    Nv12,
}

impl EncodeBackend {
    pub fn is_zero_copy(&self) -> bool {
        !matches!(self, Self::Software { .. })
    }

    pub fn frame_format(&self) -> FrameFormat {
        match self {
            Self::Software { .. } => FrameFormat::Shm,
            Self::Hw { backend, .. } => match backend.import {
                Import::Nv12DmaBuf => FrameFormat::Nv12,
                Import::DmaBuf => FrameFormat::Argb,
                #[cfg(feature = "cuda")]
                Import::Cuda => FrameFormat::Argb,
            },
        }
    }

    pub fn codec(&self) -> VideoCodec {
        match self {
            Self::Hw { codec, .. } | Self::Software { codec } => *codec,
        }
    }

    pub fn with_codec(&self, codec: VideoCodec) -> Self {
        match self {
            Self::Hw {
                backend,
                #[cfg(feature = "cuda")]
                importer,
                ..
            } => Self::Hw {
                backend,
                codec,
                #[cfg(feature = "cuda")]
                importer: importer.clone(),
            },
            Self::Software { .. } => Self::Software { codec },
        }
    }

    pub fn describe(&self) -> String {
        match self {
            Self::Hw { backend, codec, .. } => {
                format!("zero-copy hardware '{}' {}", backend.name, codec.describe())
            }
            Self::Software { codec } => format!("system-memory {}", codec.describe()),
        }
    }
}

/// The first init builds the registry, which takes seconds. Blocking.
pub fn init_gstreamer() -> Result<()> {
    gst::init()?;
    Ok(())
}

/// Zero-copy backends must be on `render_node`'s GPU.
pub fn resolve_backend(
    mode: ZeroCopyMode,
    render_node: &str,
    codec: VideoCodec,
) -> Result<EncodeBackend> {
    let _ = gst::init();
    match mode {
        ZeroCopyMode::Off => Ok(EncodeBackend::Software { codec }),
        ZeroCopyMode::Force => try_zero_copy(render_node, codec).ok_or_else(|| {
            eyre!(
                "zerocopy=true but no zero-copy backend is available on {render_node} (tried: {})",
                HW_BACKENDS
                    .iter()
                    .map(|b| b.describe_elements(codec))
                    .collect::<Vec<_>>()
                    .join(", ")
            )
        }),
        ZeroCopyMode::Auto => Ok(try_zero_copy(render_node, codec).unwrap_or_else(|| {
            match system_memory_encoder(codec) {
                Some((desc, true)) => tracing::warn!(
                    "zerocopy=auto: no zero-copy backend available on {render_node}; encoding on \
                     hardware '{}' fed system memory (a CPU copy per frame)",
                    encoder_name(&desc)
                ),
                Some((desc, false)) => tracing::warn!(
                    "zerocopy=auto: no zero-copy backend available on {render_node}, falling back \
                     to SOFTWARE encode with '{}'",
                    encoder_name(&desc)
                ),
                None => tracing::warn!(
                    "zerocopy=auto: no zero-copy backend available on {render_node}, and no \
                     {} encoder at all",
                    codec.describe()
                ),
            }
            EncodeBackend::Software { codec }
        })),
    }
}

/// `auto` sends HEVC only when declared: some undeclared devices show black for it.
pub fn resolve_codec(choice: CodecChoice, accessory_declares_hevc: bool) -> VideoCodec {
    let wanted = match choice {
        CodecChoice::H264 => VideoCodec::H264,
        CodecChoice::Hevc => VideoCodec::Hevc,
        CodecChoice::Auto if accessory_declares_hevc => VideoCodec::Hevc,
        CodecChoice::Auto => VideoCodec::H264,
    };
    if wanted == VideoCodec::H264 || encoder_installed(VideoCodec::Hevc) {
        return wanted;
    }
    tracing::warn!(
        "codec={choice:?} wants HEVC but no HEVC encoder is installed; falling back to H264"
    );
    VideoCodec::H264
}

fn encoder_installed(codec: VideoCodec) -> bool {
    let _ = gst::init();
    HW_BACKENDS.iter().any(|b| b.encodes(codec))
        || sw_encoder_candidates(codec).any(|d| element_available(encoder_name(d)))
}

/// Rows for the node's driver first: a mismatched GPU probes fine but fails every import.
fn try_zero_copy(render_node: &str, codec: VideoCodec) -> Option<EncodeBackend> {
    let driver = crate::config::render_node_driver(render_node);
    let mut candidates: Vec<&HwBackend> = Vec::new();
    let mut rejected: Vec<String> = Vec::new();
    for backend in HW_BACKENDS.iter().filter(|b| wanted(b)) {
        if !backend.can_import_from(driver.as_deref()) {
            rejected.push(format!(
                "{} (runs on {})",
                backend.name,
                backend.drivers.join("/")
            ));
        } else if !backend.available(codec) {
            rejected.push(format!(
                "{} (missing {})",
                backend.name,
                backend.missing_elements(codec).join(", ")
            ));
        } else {
            candidates.push(backend);
        }
    }
    candidates.sort_by_key(|b| !b.matches_driver(driver.as_deref()));
    tracing::info!(
        "{render_node} is driven by {}; usable zero-copy backends: {}{}",
        driver.as_deref().unwrap_or("an unknown driver"),
        if candidates.is_empty() {
            "none".to_string()
        } else {
            candidates
                .iter()
                .map(|b| b.name)
                .collect::<Vec<_>>()
                .join(", ")
        },
        if rejected.is_empty() {
            String::new()
        } else {
            format!("; skipped: {}", rejected.join(", "))
        },
    );

    for backend in candidates {
        match backend.import {
            Import::DmaBuf => {
                return Some(EncodeBackend::Hw {
                    backend,
                    codec,
                    #[cfg(feature = "cuda")]
                    importer: None,
                });
            }
            // Also needs the GPU to render NV12.
            Import::Nv12DmaBuf => {
                if crate::nv12::supported(render_node) {
                    return Some(EncodeBackend::Hw {
                        backend,
                        codec,
                        #[cfg(feature = "cuda")]
                        importer: None,
                    });
                }
                tracing::warn!(
                    "'{}' needs NV12 rendering, which {render_node} cannot do",
                    backend.name
                );
            }
            // Needs a context on `render_node`, which fails on non-NVIDIA nodes.
            #[cfg(feature = "cuda")]
            Import::Cuda => match cuda_dmabuf::CudaImporter::new(render_node) {
                Ok(imp) => {
                    return Some(EncodeBackend::Hw {
                        backend,
                        codec,
                        importer: Some(Arc::new(imp)),
                    });
                }
                Err(e) => {
                    tracing::warn!(
                        "'{}' zero-copy unavailable on {render_node}: {e}",
                        backend.name
                    )
                }
            },
        }
    }
    None
}

/// For the compositor's allocation; empty means unconstrained.
pub fn importable_modifiers(backend: &EncodeBackend) -> Vec<u64> {
    let EncodeBackend::Hw { backend, .. } = backend else {
        return Vec::new();
    };
    let Some(postproc) = backend.postproc else {
        return Vec::new();
    };
    let _ = gst::init();
    // Must outlive the query, or the pad answers with template caps.
    let Ok(element) = gst::ElementFactory::make(postproc).build() else {
        return Vec::new();
    };
    let Some(pad) = element.static_pad("sink") else {
        return Vec::new();
    };
    let mut out = Vec::new();
    for structure in pad.query_caps(None).iter() {
        let Ok(value) = structure.value("drm-format") else {
            continue;
        };
        if let Ok(one) = value.get::<&str>() {
            collect_argb_modifier(one, &mut out);
        } else if let Ok(list) = value.get::<gst::List>() {
            for item in list.iter() {
                if let Ok(one) = item.get::<&str>() {
                    collect_argb_modifier(one, &mut out);
                }
            }
        }
    }
    out
}

/// A bare `"AR24"` means linear.
fn collect_argb_modifier(drm_format: &str, out: &mut Vec<u64>) {
    let (fourcc, modifier) = match drm_format.split_once(':') {
        Some((f, m)) => (
            f,
            u64::from_str_radix(m.trim_start_matches("0x"), 16).unwrap_or(0),
        ),
        None => (drm_format, 0),
    };
    if fourcc == "AR24" && !out.contains(&modifier) {
        out.push(modifier);
    }
}

pub fn driver_has_zero_copy_backend(driver: &str) -> bool {
    let _ = gst::init();
    HW_BACKENDS
        .iter()
        .any(|b| wanted(b) && b.matches_driver(Some(driver)) && b.encodes(VideoCodec::H264))
}

/// `CARPLAY_ENCODE_BACKEND`, unset for all.
fn wanted(b: &HwBackend) -> bool {
    std::env::var("CARPLAY_ENCODE_BACKEND")
        .ok()
        .is_none_or(|f| f.eq_ignore_ascii_case(b.name))
}

pub async fn encode_h264_to_channel(
    frame_rx: watch::Receiver<Option<Arc<CapturedFrame>>>,
    video_tx: mpsc::Sender<EncodedFrame>,
    backend: EncodeBackend,
    bitrate: Bitrate,
    keyframe_rx: mpsc::Receiver<()>,
) -> Result<()> {
    gst::init()?;

    let codec = backend.codec();
    let pipeline = gst::Pipeline::new();

    let mk = |name: &str, label: &str| {
        gst::ElementFactory::make(name)
            .name(label)
            .build()
            .map_err(|_| eyre!("failed to create {label} ({name})"))
    };

    // Buffers arrive without PTS.
    let src = gst::ElementFactory::make("appsrc")
        .name("source")
        .build()
        .map_err(|_| eyre!("failed to create source (appsrc)"))?
        .downcast::<gst_app::AppSrc>()
        .map_err(|_| eyre!("'source' is not an appsrc"))?;
    src.set_property("is-live", true);
    src.set_property_from_str("format", "time");
    src.set_property("do-timestamp", true);
    pipeline.add(&src).map_err(|_| eyre!("add source"))?;

    // Leaky, so falling behind drops frames instead of adding latency.
    let queue = mk("queue", "queue")?;
    queue.set_property_from_str("leaky", "downstream");
    queue.set_property("max-size-buffers", 3u32);
    queue.set_property("max-size-time", 0u64);
    queue.set_property("max-size-bytes", 0u32);
    pipeline.add(&queue).map_err(|_| eyre!("add queue"))?;
    src.link(&queue).map_err(|_| eyre!("link src-queue"))?;

    let (encoder, feeder) = build_backend(&pipeline, &queue, &backend, bitrate)?;
    tracing::info!("Encode backend: {} at {bitrate}", backend.describe());

    let _frame_feeder = AbortOnDropHandle::new(tokio::spawn(async move {
        let appsrc = src;
        let mut frame_rx = frame_rx;
        let mut caps_set = false;
        let mut warned_mismatch = false;
        loop {
            if frame_rx.changed().await.is_err() {
                break;
            }
            let Some(frame) = frame_rx.borrow_and_update().clone() else {
                continue;
            };
            let buffer = match (&feeder, &*frame) {
                (
                    FrameFeeder::Shm,
                    CapturedFrame::Shm {
                        width,
                        height,
                        gst_format,
                        ..
                    },
                ) => {
                    if !caps_set {
                        appsrc.set_caps(Some(
                            &gst::Caps::builder("video/x-raw")
                                .field("format", *gst_format)
                                .field("width", *width as i32)
                                .field("height", *height as i32)
                                .field("framerate", gst::Fraction::new(30, 1))
                                .build(),
                        ));
                        caps_set = true;
                    }
                    gst::Buffer::from_slice(FrameData(frame.clone()))
                }
                (FrameFeeder::DmaDrm(allocator), CapturedFrame::Dmabuf(dmabuf)) => {
                    if !caps_set {
                        match dmabuf_caps(dmabuf) {
                            Ok(caps) => appsrc.set_caps(Some(&caps)),
                            Err(e) => {
                                tracing::warn!("dmabuf caps failed: {e}");
                                continue;
                            }
                        }
                        caps_set = true;
                    }
                    match wrap_dmabuf(allocator, dmabuf) {
                        Ok(buf) => buf,
                        Err(e) => {
                            tracing::warn!("wrap dmabuf failed: {e}");
                            continue;
                        }
                    }
                }
                #[cfg(feature = "cuda")]
                (FrameFeeder::Cuda(importer), CapturedFrame::Dmabuf(dmabuf)) => {
                    if !caps_set {
                        appsrc.set_caps(Some(&cuda_caps(dmabuf)));
                        caps_set = true;
                    }
                    let Some(plane) = first_plane(dmabuf) else {
                        tracing::warn!("dmabuf has no plane 0");
                        continue;
                    };
                    match importer.import(&plane) {
                        Ok(buf) => buf,
                        Err(e) => {
                            tracing::warn!(
                                fourcc = %fourcc_str(plane.fourcc),
                                modifier = format!("{:#018x}", plane.modifier),
                                planes = dmabuf.handles().count(),
                                width = plane.width,
                                height = plane.height,
                                stride = plane.stride,
                                offset = plane.offset,
                                "cuda import failed: {e}"
                            );
                            continue;
                        }
                    }
                }
                _ => {
                    if !warned_mismatch {
                        tracing::warn!("frame variant does not match the selected encode backend");
                        warned_mismatch = true;
                    }
                    continue;
                }
            };
            if appsrc.push_buffer(buffer).is_err() {
                break;
            }
        }
    }));

    drive_video_pipeline(&pipeline, &encoder, codec, video_tx, keyframe_rx).await
}

/// The ScreenCast node, scaled to the accessory at 30fps.
pub async fn encode_pipewire_to_channel(
    node_id: u32,
    width: u32,
    height: u32,
    zerocopy: ZeroCopyMode,
    codec: VideoCodec,
    bitrate: Bitrate,
    video_tx: mpsc::Sender<EncodedFrame>,
    desktop_size_tx: tokio::sync::watch::Sender<Option<(u32, u32)>>,
    keyframe_rx: mpsc::Receiver<()>,
) -> Result<()> {
    gst::init()?;
    let pipeline = gst::Pipeline::new();
    let src = gst::ElementFactory::make("pipewiresrc")
        .name("source")
        .build()
        .map_err(|_| eyre!("failed to create pipewiresrc"))?;
    src.set_property_from_str("path", &node_id.to_string());
    pipeline.add(&src).map_err(|_| eyre!("add pipewiresrc"))?;

    // Touch scales to the negotiated size, not the portal's reported one.
    if let Some(pad) = src.static_pad("src") {
        pad.add_probe(gst::PadProbeType::EVENT_DOWNSTREAM, move |_pad, info| {
            if let Some(gst::PadProbeData::Event(ev)) = &info.data
                && let gst::EventView::Caps(caps) = ev.view()
                    && let Some(s) = caps.caps().structure(0)
                        && let (Ok(w), Ok(h)) = (s.get::<i32>("width"), s.get::<i32>("height")) {
                            desktop_size_tx.send_if_modified(|cur| {
                                let next = Some((w as u32, h as u32));
                                if *cur != next {
                                    tracing::info!(
                                        "desktop stream size {w}x{h} (touch scales to this)"
                                    );
                                    *cur = next;
                                    true
                                } else {
                                    false
                                }
                            });
                        }
            gst::PadProbeReturn::Ok
        });
    }

    let encoder = build_pipewire_encode(&pipeline, &src, width, height, zerocopy, codec, bitrate)?;
    drive_video_pipeline(&pipeline, &encoder, codec, video_tx, keyframe_rx).await
}

/// Prefers a backend on the desktop's GPU. Returns the encoder.
fn build_pipewire_encode(
    pipeline: &gst::Pipeline,
    src: &gst::Element,
    width: u32,
    height: u32,
    zerocopy: ZeroCopyMode,
    codec: VideoCodec,
    bitrate: Bitrate,
) -> Result<gst::Element> {
    let mk = |name: &str, label: &str| {
        gst::ElementFactory::make(name)
            .name(label)
            .build()
            .map_err(|_| eyre!("failed to create {label} ({name})"))
    };
    let caps = |feature: Option<&str>| -> gst::Caps {
        let fps = gst::Fraction::new(30, 1);
        match feature {
            Some(f) => gst::Caps::builder("video/x-raw")
                .features([f])
                .field("width", width as i32)
                .field("height", height as i32)
                .field("framerate", fps)
                .build(),
            None => gst::Caps::builder("video/x-raw")
                .field("width", width as i32)
                .field("height", height as i32)
                .field("framerate", fps)
                .build(),
        }
    };

    // On NVIDIA the GL->CUDA handoff still downloads, as interop fails.
    let build_hw = |b: &HwBackend| -> Result<gst::Element> {
        let desc = b
            .encoder_desc(codec, bitrate)
            .ok_or_else(|| eyre!("'{}' cannot encode {}", b.name, codec.describe()))?;
        let (enc_name, encoder) = make_encoder(&desc)?;
        let mut chain = b
            .desktop
            .iter()
            .map(|name| mk(name, name))
            .collect::<Result<Vec<_>>>()?;
        chain.push(mk("videorate", "videorate")?);
        pipeline
            .add_many(&chain)
            .map_err(|_| eyre!("add hw elements"))?;
        pipeline.add(&encoder).map_err(|_| eyre!("add encoder"))?;
        gst::Element::link_many(std::iter::once(src).chain(chain.iter()))
            .map_err(|_| eyre!("link hw chain"))?;
        chain
            .last()
            .expect("chain always ends with videorate")
            .link_filtered(&encoder, &caps(Some(b.desktop_memory)))
            .map_err(|_| eyre!("link hw-encoder"))?;
        tracing::info!(
            "Encode source: desktop zero-copy hardware '{}' ({} ! {enc_name}) at {bitrate}",
            b.name,
            b.desktop.join(" ! ")
        );
        Ok(encoder)
    };

    // Without a vendor postproc: still a readback, but of NV12.
    let build_gl = || -> Result<gst::Element> {
        let (enc_name, encoder) = make_encoder(&software_encoder_desc(codec, bitrate)?)?;
        let rate = mk("videorate", "videorate")?;
        let mut chain = vec![rate];
        for (i, name) in DESKTOP_GL_CHAIN.iter().enumerate() {
            chain.push(mk(name, &format!("gl{i}_{name}"))?);
        }
        pipeline
            .add_many(&chain)
            .map_err(|_| eyre!("add gl elements"))?;
        pipeline.add(&encoder).map_err(|_| eyre!("add encoder"))?;
        gst::Element::link_many(std::iter::once(src).chain(chain.iter()))
            .map_err(|_| eyre!("link gl chain"))?;
        // Naming NV12 makes GL do the conversion.
        chain
            .last()
            .expect("chain is never empty")
            .link_filtered(
                &encoder,
                &gst::Caps::builder("video/x-raw")
                    .field("format", "NV12")
                    .field("width", width as i32)
                    .field("height", height as i32)
                    .field("framerate", gst::Fraction::new(30, 1))
                    .build(),
            )
            .map_err(|_| eyre!("link gl-encoder"))?;
        tracing::info!(
            "Encode source: desktop GPU convert/scale ({} ! {enc_name}) at {bitrate}",
            DESKTOP_GL_CHAIN.join(" ! ")
        );
        Ok(encoder)
    };

    if !matches!(zerocopy, ZeroCopyMode::Off) {
        // Avoids a cross-GPU copy; others stay as fallbacks.
        let driver = crate::config::desktop_render_driver();
        let mut candidates: Vec<&HwBackend> = HW_BACKENDS.iter().filter(|b| wanted(b)).collect();
        candidates.sort_by_key(|b| !b.matches_driver(driver.as_deref()));
        tracing::info!(
            "desktop renders on GPU driver {}; preferring '{}' encode backend",
            driver.as_deref().unwrap_or("unknown"),
            candidates.first().map(|b| b.name).unwrap_or("none"),
        );
        if let Some(b) = candidates.into_iter().find(|b| b.desktop_available(codec)) {
            return build_hw(b);
        }
        if matches!(zerocopy, ZeroCopyMode::Force) {
            return Err(eyre!(
                "zerocopy=true but no zero-copy desktop backend available (tried: {})",
                HW_BACKENDS
                    .iter()
                    .map(|b| format!("{}: {}", b.name, b.desktop.join(" ! ")))
                    .collect::<Vec<_>>()
                    .join(", ")
            ));
        }
        tracing::warn!("no zero-copy desktop backend available");
        if DESKTOP_GL_CHAIN.iter().copied().all(element_available) {
            return build_gl();
        }
        tracing::warn!("no GL convert/scale either, falling back to the CPU");
    }

    let (enc_name, encoder) = make_encoder(&software_encoder_desc(codec, bitrate)?)?;
    let rate = mk("videorate", "videorate")?;
    let scale = mk("videoscale", "videoscale")?;
    let convert = mk("videoconvert", "videoconvert")?;
    pipeline
        .add_many([&rate, &scale, &convert, &encoder])
        .map_err(|_| eyre!("add sw elements"))?;
    gst::Element::link_many([src, &rate, &scale, &convert]).map_err(|_| eyre!("link sw chain"))?;
    convert
        .link_filtered(&encoder, &caps(None))
        .map_err(|_| eyre!("link convert-encoder"))?;
    tracing::info!("Encode source: desktop software (videoconvert ! {enc_name}) at {bitrate}");
    Ok(encoder)
}

/// Runs until EOS or error; dropping it tears the pipeline down.
async fn drive_video_pipeline(
    pipeline: &gst::Pipeline,
    encoder: &gst::Element,
    codec: VideoCodec,
    video_tx: mpsc::Sender<EncodedFrame>,
    keyframe_rx: mpsc::Receiver<()>,
) -> Result<()> {
    let mk = |name: &str, label: &str| {
        gst::ElementFactory::make(name)
            .name(label)
            .build()
            .map_err(|_| eyre!("failed to create {label} ({name})"))
    };
    // Annex-B, parameter sets inline before every IDR.
    let (media_type, parser_name) = match codec {
        VideoCodec::H264 => ("video/x-h264", "h264parse"),
        VideoCodec::Hevc => ("video/x-h265", "h265parse"),
    };
    let output_caps = gst::Caps::builder(media_type)
        .field("stream-format", "byte-stream")
        .field("alignment", "au")
        .build();

    let parser = mk(parser_name, parser_name)?;
    parser.set_property("config-interval", -1i32);
    // A device asking for a keyframe has lost its decoder and needs the config again.
    let answer_with_config = Arc::new(AtomicBool::new(true));

    // An upstream force-key-unit works on every backend.
    let _keyframe_pump = {
        let encoder = encoder.clone();
        let answer_with_config = answer_with_config.clone();
        let mut keyframe_rx = keyframe_rx;
        AbortOnDropHandle::new(tokio::spawn(async move {
            while keyframe_rx.recv().await.is_some() {
                let Some(pad) = encoder.static_pad("src") else {
                    tracing::warn!("Encoder has no src pad; cannot force a keyframe");
                    continue;
                };
                let event = gst_video::UpstreamForceKeyUnitEvent::builder()
                    .all_headers(true)
                    .build();
                if !pad.send_event(event) {
                    tracing::warn!("Encoder refused the force-keyframe event");
                } else {
                    answer_with_config.store(true, Ordering::Relaxed);
                    tracing::debug!("Forced a keyframe");
                }
            }
        }))
    };

    // Leaky, so a stalled consumer can't build a permanent delay.
    let sink_queue = mk("queue", "sink_queue")?;
    sink_queue.set_property_from_str("leaky", "downstream");
    sink_queue.set_property("max-size-buffers", 3u32);
    sink_queue.set_property("max-size-time", 0u64);
    sink_queue.set_property("max-size-bytes", 0u32);
    let appsink = mk("appsink", "sink")?;
    appsink.set_property("sync", false);

    pipeline
        .add(&parser)
        .map_err(|_| eyre!("add {parser_name}"))?;
    pipeline
        .add(&sink_queue)
        .map_err(|_| eyre!("add sink_queue"))?;
    pipeline.add(&appsink).map_err(|_| eyre!("add appsink"))?;
    tracing::debug!(?pipeline, "Gstreamer pipeline");
    encoder
        .link(&parser)
        .map_err(|_| eyre!("link encoder-parse"))?;
    parser
        .link(&sink_queue)
        .map_err(|_| eyre!("link parse-queue"))?;
    sink_queue
        .link_filtered(&appsink, &output_caps)
        .map_err(|_| eyre!("link queue-sink"))?;

    let appsink = appsink
        .downcast::<gst_app::AppSink>()
        .map_err(|_| eyre!("'sink' is not an appsink"))?;
    let answer_with_config = answer_with_config.clone();
    appsink.set_callbacks(
        gst_app::AppSinkCallbacks::builder()
            .new_sample(move |sink| {
                let sample = sink.pull_sample().map_err(|_| gst::FlowError::Eos)?;
                let buffer = sample.buffer().ok_or(gst::FlowError::Error)?;
                let keyframe = !buffer.flags().contains(gst::BufferFlags::DELTA_UNIT);
                let map = buffer.map_readable().map_err(|_| gst::FlowError::Error)?;
                let AccessUnit {
                    data,
                    nals,
                    parameter_sets,
                } = split_access_unit(map.as_slice(), codec);
                // Only consumed by a keyframe that carries parameter sets.
                let config = (keyframe
                    && !parameter_sets.is_empty()
                    && answer_with_config.swap(false, Ordering::Relaxed))
                .then_some(AvccConfig {
                    nal_size_len: NAL_SIZE_LEN,
                    sps_pps: parameter_sets,
                });
                match video_tx.blocking_send(EncodedFrame {
                    data,
                    nals,
                    keyframe,
                    config,
                }) {
                    Ok(()) => Ok(gst::FlowSuccess::Ok),
                    Err(_) => Err(gst::FlowError::Eos),
                }
            })
            .build(),
    );

    struct StopGuard(gst::Pipeline);
    impl Drop for StopGuard {
        fn drop(&mut self) {
            let _ = self.0.set_state(gst::State::Null);
        }
    }
    pipeline.set_state(gst::State::Playing)?;
    let _guard = StopGuard(pipeline.clone());

    let bus = pipeline.bus().ok_or_else(|| eyre!("pipeline has no bus"))?;
    let mut messages = bus.stream();
    while let Some(msg) = messages.next().await {
        match msg.view() {
            gst::MessageView::Eos(_) => {
                tracing::info!("GStreamer pipeline reached end of stream");
                break;
            }
            gst::MessageView::Error(err) => {
                return Err(eyre!(
                    "GStreamer error from {:?}: {}",
                    err.src().map(|s| s.path_string()),
                    err.error()
                ));
            }
            _ => {}
        }
    }
    Ok(())
}

/// Compositor path only.
#[derive(Clone, Copy, PartialEq)]
enum Import {
    /// Imported by `postproc`.
    DmaBuf,
    /// Converted by [`crate::nv12`], for platforms with no postproc.
    Nv12DmaBuf,
    #[cfg(feature = "cuda")]
    Cuda,
}

/// Used only when all its elements exist. The compositor path uses `import`/`postproc`, the
/// desktop path `desktop`/`desktop_memory`.
pub struct HwBackend {
    /// Also the `CARPLAY_ENCODE_BACKEND` value.
    name: &'static str,
    drivers: &'static [&'static str],
    import: Import,
    /// `None` when the import is already encoder-ready (CUDA).
    postproc: Option<&'static str>,
    /// Between `pipewiresrc` and `videorate`: import, convert and scale on the GPU.
    desktop: &'static [&'static str],
    desktop_memory: &'static str,
    /// Used on GPU and system memory alike. VBR so a still screen costs little; CBR pads with
    /// filler. `CARPLAY_ENCODER` overrides it.
    encoder: &'static str,
    encoder_hevc: Option<&'static str>,
    /// `vah265enc` encodes `vapostproc`'s YUY2 as 4:2:2 unless NV12, with its memory feature, is
    /// spelled out.
    encoder_input: Option<&'static str>,
}

/// Two `glcolorconvert`s: one to a format `glcolorscale` takes, one to NV12.
const DESKTOP_GL_CHAIN: &[&str] = &[
    "glupload",
    "glcolorconvert",
    "glcolorscale",
    "glcolorconvert",
    "gldownload",
];

/// Probed in order; the first whose elements all exist wins.
const HW_BACKENDS: &[HwBackend] = &[
    // The CUDA importer only takes the compositor's dmabuf, so the desktop goes through GL.
    #[cfg(feature = "cuda")]
    HwBackend {
        name: "cuda",
        drivers: &["nvidia", "nvidia-drm"],
        import: Import::Cuda,
        postproc: None,
        desktop: &["glupload", "glcolorconvert", "glcolorscale"],
        desktop_memory: "memory:GLMemory",
        // At gop-size=30 nvenc emits all IDRs when fed system memory.
        encoder: "nvh264enc preset=p4 tune=ultra-low-latency rc-mode=vbr bitrate={kbps} \
                  gop-size=60 bframes=0 rc-lookahead=0 zerolatency=true",
        encoder_hevc: Some(
            "nvh265enc preset=p4 tune=ultra-low-latency rc-mode=vbr bitrate={kbps} \
             gop-size=60 bframes=0 rc-lookahead=0 zerolatency=true",
        ),
        encoder_input: None,
    },
    // Qualcomm has no m2m converter for `v4l2convert`, so the compositor converts to NV12.
    HwBackend {
        name: "v4l2",
        drivers: &["msm", "msm_drm"],
        import: Import::Nv12DmaBuf,
        postproc: None,
        desktop: &["v4l2convert"],
        desktop_memory: "memory:DMABuf",
        // Mode 0 is VBR.
        encoder: "v4l2h264enc extra-controls=controls,video_bitrate_mode=0,video_bitrate={bps}",
        encoder_hevc: Some(
            "v4l2h265enc extra-controls=controls,video_bitrate_mode=0,video_bitrate={bps}",
        ),
        encoder_input: None,
    },
    HwBackend {
        name: "vaapi",
        drivers: &["i915", "xe", "amdgpu", "radeon"],
        import: Import::DmaBuf,
        postproc: Some("vapostproc"),
        desktop: &["vapostproc"],
        desktop_memory: "memory:DMABuf",
        // `bitrate` is the ceiling; `target-percentage` sets the target.
        encoder: "vah264enc rate-control=vbr bitrate={kbps} b-frames=0 ref-frames=1 \
                  target-usage=6 key-int-max=30",
        encoder_hevc: Some(
            "vah265enc rate-control=vbr bitrate={kbps} b-frames=0 ref-frames=1 \
             target-usage=6 key-int-max=30",
        ),
        encoder_input: Some("video/x-raw(memory:VAMemory), format=NV12"),
    },
];

impl HwBackend {
    /// `CARPLAY_ENCODER` is assumed to match the codec.
    fn encoder_template(&self, codec: VideoCodec) -> Option<String> {
        if let Some(desc) = encoder_override() {
            return Some(desc);
        }
        match codec {
            VideoCodec::H264 => Some(self.encoder.to_string()),
            VideoCodec::Hevc => self.encoder_hevc.map(str::to_string),
        }
    }

    fn encoder_desc(&self, codec: VideoCodec, bitrate: Bitrate) -> Option<String> {
        self.encoder_template(codec).map(|t| bitrate.apply(&t))
    }

    fn encodes(&self, codec: VideoCodec) -> bool {
        self.encoder_template(codec)
            .is_some_and(|t| element_available(encoder_name(&t)))
    }

    fn available(&self, codec: VideoCodec) -> bool {
        self.postproc.is_none_or(element_available) && self.encodes(codec)
    }

    fn missing_elements(&self, codec: VideoCodec) -> Vec<String> {
        let mut missing = Vec::new();
        if let Some(p) = self.postproc.filter(|p| !element_available(p)) {
            missing.push(p.to_string());
        }
        match self.encoder_template(codec) {
            Some(t) if !element_available(encoder_name(&t)) => {
                missing.push(encoder_name(&t).into())
            }
            None => missing.push(format!("no {} encoder", codec.describe())),
            _ => {}
        }
        missing
    }

    fn desktop_available(&self, codec: VideoCodec) -> bool {
        self.desktop.iter().copied().all(element_available) && self.encodes(codec)
    }

    /// Matches driver families (`msm` covers `msm_dpu`, `msm_drm`): sysfs reports the platform
    /// driver, which varies per SoC.
    fn matches_driver(&self, driver: Option<&str>) -> bool {
        driver.is_some_and(|d| {
            self.drivers.iter().any(|f| {
                d == *f
                    || d.strip_prefix(f)
                        .is_some_and(|rest| rest.starts_with(['_', '-']))
            })
        })
    }

    /// A cross-GPU dmabuf import only fails once frames flow. Permissive for unknown drivers.
    fn can_import_from(&self, driver: Option<&str>) -> bool {
        match self.import {
            Import::DmaBuf | Import::Nv12DmaBuf => driver.is_none() || self.matches_driver(driver),
            #[cfg(feature = "cuda")]
            Import::Cuda => true,
        }
    }

    /// `"name: elem ! elem ! encoder"`.
    fn describe_elements(&self, codec: VideoCodec) -> String {
        let chain = self.postproc.map(|p| format!("{p} ! ")).unwrap_or_default();
        let enc = self
            .encoder_template(codec)
            .map(|t| encoder_name(&t).to_string())
            .unwrap_or_else(|| format!("no {} encoder", codec.describe()));
        format!("{}: {chain}{enc}", self.name)
    }
}

/// `CARPLAY_ENCODER`, used verbatim.
fn encoder_override() -> Option<String> {
    std::env::var("CARPLAY_ENCODER").ok()
}

/// `"nvh264enc gop-size=6"` -> `"nvh264enc"`.
fn encoder_name(desc: &str) -> &str {
    desc.split_whitespace().next().unwrap_or(desc)
}

fn make_encoder(desc: &str) -> Result<(String, gst::Element)> {
    let (name, props) = parse_encoder_string(desc)?;
    let encoder = gst::ElementFactory::make(&name)
        .name("encoder")
        .build()
        .map_err(|_| eyre!("failed to create encoder '{name}'"))?;
    for (key, val) in &props {
        encoder.set_property_from_str(key, val);
    }
    Ok((name, encoder))
}

fn element_available(name: &str) -> bool {
    gst::ElementFactory::find(name).is_some()
}

fn build_backend(
    pipeline: &gst::Pipeline,
    tail: &gst::Element,
    backend: &EncodeBackend,
    bitrate: Bitrate,
) -> Result<(gst::Element, FrameFeeder)> {
    let codec = backend.codec();
    match backend {
        EncodeBackend::Software { .. } => Ok((
            build_software_chain(pipeline, tail, codec, bitrate)?,
            FrameFeeder::Shm,
        )),
        EncodeBackend::Hw {
            backend,
            codec: _,
            #[cfg(feature = "cuda")]
            importer,
        } => {
            #[cfg(feature = "cuda")]
            if let Some(importer) = importer {
                // Before adding the encoder, so it inherits the importer's context.
                pipeline.set_context(&importer.gst_context());
            }
            let encoder = build_hw_chain(pipeline, tail, backend, codec, bitrate)?;
            #[cfg(feature = "cuda")]
            let feeder = match importer {
                Some(importer) => FrameFeeder::Cuda(importer.clone()),
                None => FrameFeeder::DmaDrm(DmaBufAllocator::new()),
            };
            #[cfg(not(feature = "cuda"))]
            let feeder = FrameFeeder::DmaDrm(DmaBufAllocator::new());
            Ok((encoder, feeder))
        }
    }
}

/// `pass=qual` is x264's bitrate-targeted VBR.
const DEFAULT_SW_ENCODER: &str = "x264enc speed-preset=ultrafast tune=zerolatency pass=qual \
    bitrate={kbps} key-int-max=30 bframes=0 byte-stream=true";

const SW_ENCODER_FALLBACKS: &[&str] =
    &["openh264enc complexity=low rate-control=bitrate bitrate={bps} gop-size=30"];

const DEFAULT_SW_ENCODER_HEVC: &str = "x265enc speed-preset=ultrafast tune=zerolatency \
    bitrate={kbps} key-int-max=30 option-string=bframes=0";
const SW_ENCODER_FALLBACKS_HEVC: &[&str] = &[];

fn sw_encoder_candidates(codec: VideoCodec) -> impl Iterator<Item = &'static str> + Clone {
    let (first, rest) = match codec {
        VideoCodec::H264 => (DEFAULT_SW_ENCODER, SW_ENCODER_FALLBACKS),
        VideoCodec::Hevc => (DEFAULT_SW_ENCODER_HEVC, SW_ENCODER_FALLBACKS_HEVC),
    };
    std::iter::once(first).chain(rest.iter().copied())
}

/// Prefers a hardware encoder fed system memory. `SLIPSTREAM_SW_ENCODE=1` forces CPU.
fn software_encoder_desc(codec: VideoCodec, bitrate: Bitrate) -> Result<String> {
    let (desc, hardware) = system_memory_encoder(codec).ok_or_else(|| {
        eyre!(
            "no {} encoder available (tried: {})",
            codec.describe(),
            sw_encoder_candidates(codec)
                .map(|d| encoder_name(d).to_string())
                .chain(
                    HW_BACKENDS
                        .iter()
                        .filter_map(|b| b.encoder_template(codec))
                        .map(|t| encoder_name(&t).to_string())
                )
                .collect::<Vec<_>>()
                .join(", ")
        )
    })?;
    if hardware {
        tracing::info!(
            "No zero-copy path; using hardware '{}' on system memory",
            encoder_name(&desc)
        );
    }
    Ok(bitrate.apply(&desc))
}

/// The description, and whether it's hardware.
fn system_memory_encoder(codec: VideoCodec) -> Option<(String, bool)> {
    if let Some(desc) = encoder_override() {
        return Some((desc, false));
    }
    if std::env::var("SLIPSTREAM_SW_ENCODE").as_deref() != Ok("1")
        && let Some(desc) = HW_BACKENDS
            .iter()
            .filter_map(|b| b.encoder_template(codec))
            .find(|t| element_available(encoder_name(t)))
    {
        return Some((desc, true));
    }
    sw_encoder_candidates(codec)
        .find(|d| element_available(encoder_name(d)))
        .map(|d| (d.to_string(), false))
}

/// `appsrc ! [postproc] ! <encoder>`.
fn build_hw_chain(
    pipeline: &gst::Pipeline,
    src_tail: &gst::Element,
    b: &HwBackend,
    codec: VideoCodec,
    bitrate: Bitrate,
) -> Result<gst::Element> {
    let desc = b
        .encoder_desc(codec, bitrate)
        .ok_or_else(|| eyre!("'{}' cannot encode {}", b.name, codec.describe()))?;
    let (enc_name, encoder) = make_encoder(&desc)?;
    pipeline.add(&encoder).map_err(|_| eyre!("add encoder"))?;

    let mut tail = src_tail.clone();
    if let Some(name) = b.postproc {
        let postproc = gst::ElementFactory::make(name)
            .name("postproc")
            .build()
            .map_err(|_| eyre!("failed to create postproc ({name})"))?;
        pipeline.add(&postproc).map_err(|_| eyre!("add postproc"))?;
        tail.link(&postproc)
            .map_err(|_| eyre!("link src-postproc"))?;
        tail = postproc;
    }
    match b.encoder_input.map(gst::Caps::from_str).transpose()? {
        Some(caps) => tail
            .link_filtered(&encoder, &caps)
            .map_err(|_| eyre!("link encoder ({caps})"))?,
        None => tail.link(&encoder).map_err(|_| eyre!("link encoder"))?,
    }

    let chain = b.postproc.map(|p| format!("{p} ! ")).unwrap_or_default();
    tracing::info!(
        "Encode backend: zero-copy hardware '{}' ({chain}{enc_name}) at {bitrate}",
        b.name
    );
    Ok(encoder)
}

/// `videoconvert` since most encoders reject BGRx.
fn build_software_chain(
    pipeline: &gst::Pipeline,
    src_tail: &gst::Element,
    codec: VideoCodec,
    bitrate: Bitrate,
) -> Result<gst::Element> {
    let mk = |name: &str, label: &str| {
        gst::ElementFactory::make(name)
            .name(label)
            .build()
            .map_err(|_| eyre!("failed to create {label} ({name})"))
    };
    let (enc_name, encoder) = make_encoder(&software_encoder_desc(codec, bitrate)?)?;
    let convert = mk("videoconvert", "videoconvert")?;
    pipeline.add(&convert).map_err(|_| eyre!("add convert"))?;
    pipeline.add(&encoder).map_err(|_| eyre!("add encoder"))?;
    src_tail
        .link(&convert)
        .map_err(|_| eyre!("link src-convert"))?;
    convert
        .link(&encoder)
        .map_err(|_| eyre!("link convert-encoder"))?;
    tracing::info!("Encode backend: software (videoconvert ! {enc_name}) at {bitrate}");
    Ok(encoder)
}

fn dmabuf_caps(dmabuf: &Dmabuf) -> Result<gst::Caps> {
    let info = gst_video::VideoInfo::builder(
        gst_video::VideoFormat::DmaDrm,
        dmabuf.width(),
        dmabuf.height(),
    )
    .fps(gst::Fraction::new(30, 1))
    .build()
    .map_err(|e| eyre!("build video info: {e}"))?;
    let fourcc = dmabuf.format().code as u32;
    let modifier: u64 = dmabuf.format().modifier.into();
    gst_video::VideoInfoDmaDrm::new(info, fourcc, modifier)
        .to_caps()
        .map_err(|e| eyre!("build dma-drm caps: {e}"))
}

/// Argb8888 is BGRA in memory.
#[cfg(feature = "cuda")]
fn cuda_caps(dmabuf: &Dmabuf) -> gst::Caps {
    gst::Caps::builder("video/x-raw")
        .features(["memory:CUDAMemory"])
        .field("format", "BGRA")
        .field("width", dmabuf.width() as i32)
        .field("height", dmabuf.height() as i32)
        .field("framerate", gst::Fraction::new(30, 1))
        .build()
}

#[cfg(feature = "cuda")]
fn fourcc_str(fourcc: u32) -> String {
    String::from_utf8_lossy(&fourcc.to_le_bytes()).into_owned()
}

/// The fd stays owned by the frame.
#[cfg(feature = "cuda")]
fn first_plane(dmabuf: &Dmabuf) -> Option<cuda_dmabuf::DmabufPlane> {
    let fd = dmabuf.handles().next()?;
    let offset = dmabuf.offsets().next()?;
    let stride = dmabuf.strides().next()?;
    Some(cuda_dmabuf::DmabufPlane {
        fd: fd.as_raw_fd(),
        width: dmabuf.width(),
        height: dmabuf.height(),
        fourcc: dmabuf.format().code as u32,
        modifier: dmabuf.format().modifier.into(),
        offset,
        stride,
    })
}

/// Fds are dup'd.
fn wrap_dmabuf(allocator: &DmaBufAllocator, dmabuf: &Dmabuf) -> Result<gst::Buffer> {
    let (width, height) = (dmabuf.width(), dmabuf.height());
    let mut buffer = gst::Buffer::new();
    let bm = buffer
        .get_mut()
        .ok_or_else(|| eyre!("buffer not uniquely owned"))?;

    let offsets: Vec<usize> = dmabuf.offsets().map(|o| o as usize).collect();
    let strides: Vec<i32> = dmabuf.strides().map(|s| s as i32).collect();
    let mut add = |fd: BorrowedFd, size: usize| -> Result<()> {
        let owned = fd
            .try_clone_to_owned()
            .map_err(|e| eyre!("dup dmabuf fd: {e}"))?;
        let mem = unsafe {
            allocator
                .alloc_dmabuf(owned, size)
                .map_err(|e| eyre!("alloc dmabuf memory: {e}"))?
        };
        bm.append_memory(mem);
        Ok(())
    };

    match plane_rows(dmabuf.format().code, height) {
        // One memory with plane offsets: v4l2 refuses a memory per plane.
        Some(rows) => {
            let size = rows
                .iter()
                .zip(&strides)
                .map(|(rows, stride)| *rows as usize * *stride as usize)
                .sum();
            let fd = dmabuf
                .handles()
                .next()
                .ok_or_else(|| eyre!("dmabuf has no plane 0"))?;
            add(fd, size)?;
        }
        None => {
            for (fd, (offset, stride)) in dmabuf.handles().zip(offsets.iter().zip(&strides)) {
                add(fd, *stride as usize * height as usize + offset)?;
            }
        }
    }

    gst_video::VideoMeta::add_full(
        bm,
        gst_video::VideoFrameFlags::empty(),
        meta_format(dmabuf.format().code),
        width,
        height,
        &offsets,
        &strides,
    )
    .map_err(|e| eyre!("attach video meta: {e}"))?;
    Ok(buffer)
}

/// v4l2 needs the real format in the meta, not `DmaDrm`, or every frame map fails.
fn meta_format(fourcc: Fourcc) -> gst_video::VideoFormat {
    match fourcc {
        Fourcc::Nv12 => gst_video::VideoFormat::Nv12,
        Fourcc::Nv21 => gst_video::VideoFormat::Nv21,
        _ => gst_video::VideoFormat::DmaDrm,
    }
}

/// `None` for packed formats.
fn plane_rows(fourcc: Fourcc, height: u32) -> Option<Vec<u32>> {
    match fourcc {
        Fourcc::Nv12 | Fourcc::Nv21 => Some(vec![height, height.div_ceil(2)]),
        _ => None,
    }
}

/// `"nvh264enc gop-size=6"` -> a factory name and property list.
fn parse_encoder_string(s: &str) -> Result<(String, Vec<(String, String)>)> {
    let mut parts = s.split_whitespace();
    let name = parts
        .next()
        .ok_or_else(|| eyre!("empty encoder string"))?
        .to_string();
    let mut props = Vec::new();
    for p in parts {
        if let Some(eq) = p.find('=') {
            props.push((p[..eq].to_string(), p[eq + 1..].to_string()));
        }
    }
    Ok((name, props))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn argb_modifiers_are_parsed_and_filtered_by_fourcc() {
        let mut out = Vec::new();
        for s in [
            "NV12:0x0100000000000002",
            "AR24:0x0100000000000002",
            "YU12",
            "AR24",
            "AR24:0x0100000000000002",
            "AB24:0x1",
        ] {
            super::collect_argb_modifier(s, &mut out);
        }
        assert_eq!(out, vec![0x0100000000000002, 0]);
    }

    #[test]
    fn software_backend_is_unconstrained() {
        assert!(
            super::importable_modifiers(&EncodeBackend::Software {
                codec: VideoCodec::Hevc
            })
            .is_empty()
        );
    }

    /// Skipped without the element.
    #[test]
    fn an_available_dmabuf_backend_reports_its_modifiers() {
        let _ = gst::init();
        let Some(hw) = HW_BACKENDS.iter().find(|b| {
            b.import == Import::DmaBuf && b.postproc.is_some() && b.available(VideoCodec::Hevc)
        }) else {
            return;
        };
        let backend = EncodeBackend::Hw {
            backend: hw,
            codec: VideoCodec::Hevc,
            #[cfg(feature = "cuda")]
            importer: None,
        };
        assert!(
            !super::importable_modifiers(&backend).is_empty(),
            "'{}' reported no importable modifiers",
            hw.name
        );
    }

    #[test]
    fn dmabuf_backends_are_confined_to_their_own_gpu() {
        for b in HW_BACKENDS
            .iter()
            .filter(|b| matches!(b.import, Import::DmaBuf | Import::Nv12DmaBuf))
        {
            assert!(
                !b.can_import_from(Some("nvidia")),
                "'{}' must not be offered for an nvidia render node",
                b.name
            );
            assert!(b.can_import_from(Some(b.drivers[0])), "'{}'", b.name);
            assert!(b.can_import_from(None), "'{}'", b.name);
        }
    }

    /// `glcolorscale` takes neither `glupload`'s output nor NV12.
    #[test]
    fn the_desktop_gl_chain_keeps_its_verified_order() {
        assert_eq!(
            DESKTOP_GL_CHAIN,
            [
                "glupload",
                "glcolorconvert",
                "glcolorscale",
                "glcolorconvert",
                "gldownload"
            ]
        );
    }

    #[test]
    fn only_backends_without_a_postproc_ask_the_compositor_for_nv12() {
        for b in HW_BACKENDS {
            if matches!(b.import, Import::Nv12DmaBuf) {
                assert!(
                    b.postproc.is_none(),
                    "'{}' asks the compositor for NV12 but also names a postproc",
                    b.name
                );
            }
        }
        let vaapi = HW_BACKENDS.iter().find(|b| b.name == "vaapi").unwrap();
        assert!(matches!(vaapi.import, Import::DmaBuf));
        assert_eq!(
            vaapi.postproc,
            Some("vapostproc"),
            "vaapi must keep converting in vapostproc, not in the compositor"
        );
    }

    #[test]
    fn frame_format_follows_the_backend() {
        let hw = |name: &str| EncodeBackend::Hw {
            backend: HW_BACKENDS.iter().find(|b| b.name == name).unwrap(),
            codec: VideoCodec::H264,
            #[cfg(feature = "cuda")]
            importer: None,
        };
        assert_eq!(hw("v4l2").frame_format(), FrameFormat::Nv12);
        assert_eq!(hw("vaapi").frame_format(), FrameFormat::Argb);
        assert_eq!(
            EncodeBackend::Software {
                codec: VideoCodec::H264
            }
            .frame_format(),
            FrameFormat::Shm
        );
    }

    #[test]
    fn driver_names_match_their_family() {
        let v4l2 = HW_BACKENDS.iter().find(|b| b.name == "v4l2").unwrap();
        for driver in ["msm", "msm_drm", "msm_dpu", "msm_mdss"] {
            assert!(v4l2.matches_driver(Some(driver)), "{driver}");
            assert!(v4l2.can_import_from(Some(driver)), "{driver}");
        }
        assert!(!v4l2.matches_driver(Some("msmith")));
        assert!(!v4l2.matches_driver(Some("i915")));
    }

    #[test]
    fn bitrate_substitutes_the_unit_each_encoder_wants() {
        let b = Bitrate::from_kbps(3000);
        assert_eq!(b.apply("x264enc bitrate={kbps}"), "x264enc bitrate=3000");
        assert_eq!(
            b.apply("openh264enc bitrate={bps}"),
            "openh264enc bitrate=3000000"
        );
        assert_eq!(b.apply("x264enc bitrate=8000"), "x264enc bitrate=8000");
    }

    #[test]
    fn every_encoder_takes_the_configured_bitrate() {
        let b = Bitrate::from_kbps(4500);
        for desc in HW_BACKENDS
            .iter()
            .map(|hw| hw.encoder)
            .chain(std::iter::once(DEFAULT_SW_ENCODER))
            .chain(SW_ENCODER_FALLBACKS.iter().copied())
        {
            let applied = b.apply(desc);
            assert_ne!(
                applied,
                desc,
                "'{}' has no {{kbps}}/{{bps}} placeholder, so it ignores the configured bitrate",
                encoder_name(desc)
            );
            assert!(
                !applied.contains('{'),
                "'{applied}' still holds an unsubstituted placeholder"
            );
            let (name, props) = parse_encoder_string(&applied).unwrap();
            assert_eq!(name, encoder_name(desc));
            assert!(
                props.iter().any(|(_, v)| v.contains("4500")),
                "no property carries the bitrate in '{applied}'"
            );
        }
    }

    #[test]
    fn v4l2_extra_controls_parse_as_one_property() {
        let v4l2 = HW_BACKENDS.iter().find(|b| b.name == "v4l2").unwrap();
        let desc = v4l2
            .encoder_desc(VideoCodec::H264, Bitrate::from_kbps(3000))
            .expect("the v4l2 row has an H264 encoder");
        let (name, props) = parse_encoder_string(&desc).expect("v4l2 encoder description parses");
        assert_eq!(name, "v4l2h264enc");
        assert_eq!(
            props,
            vec![(
                "extra-controls".to_string(),
                // Mode 0 is VBR.
                "controls,video_bitrate_mode=0,video_bitrate=3000000".to_string()
            )]
        );
    }
}
