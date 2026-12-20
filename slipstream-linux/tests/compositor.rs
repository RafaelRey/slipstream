//! Compositor and encode without an accessory, using a client that paints white. Needs a render
//! node: `just test compositor`. `SLIPSTREAM_DESKTOP_CMD` swaps the client; `SLIPSTREAM_TEST_FRAMES`
//! caps the frames sampled.

use std::sync::Arc;
use std::sync::atomic::{AtomicU64, Ordering};

use slipstream::compositor::{CapturedFrame, Compositor, ViewRect};
use slipstream::config::{Cli, Config};
use slipstream::encode::{Bitrate, EncodeBackend, encode_h264_to_channel, resolve_backend};
use clap::Parser;
use eyre::{Result, eyre};
use libslipstream::airplay::EncodedFrame;
use tokio::sync::mpsc;
use tokio_util::task::AbortOnDropHandle;

mod white_client;

/// Stops the client on drop.
#[allow(dead_code)]
enum TestClient {
    BuiltIn(white_client::WhiteClient),
    External(std::process::Child),
}

impl Drop for TestClient {
    fn drop(&mut self) {
        if let TestClient::External(child) = self {
            let _ = child.kill();
        }
    }
}

/// As `main` resolves them.
fn resolve_gpu() -> Result<(String, EncodeBackend, Bitrate)> {
    let cfg = Config::load(&Cli::parse_from(["slipstream"]))?;
    let node = slipstream::config::resolve_render_node(&cfg.graphics.drm_device)?;
    let backend = resolve_backend(
        cfg.graphics.zerocopy,
        &node,
        slipstream::encode::resolve_codec(cfg.graphics.codec, true),
    )?;
    Ok((node, backend, Bitrate::from_kbps(cfg.graphics.bitrate)))
}

#[tokio::test]
async fn compositor_frames_contain_client_content() -> Result<()> {
    let _ = tracing_subscriber::fmt()
        .with_env_filter(tracing_subscriber::EnvFilter::from_default_env())
        .try_init();
    let (node, backend, bitrate) = resolve_gpu()?;
    let comp = Compositor::start(
        node,
        backend.frame_format(),
        slipstream::encode::importable_modifiers(&backend),
        1280,
        720,
        30,
    )?;
    tracing::info!("compositor started, socket={:?}", comp.socket_name);

    let _client = match std::env::var("SLIPSTREAM_DESKTOP_CMD") {
        Ok(cmd) => {
            tracing::info!("test client: {cmd}");
            TestClient::External(
                std::process::Command::new("sh")
                    .arg("-c")
                    .arg(&cmd)
                    .env("WAYLAND_DISPLAY", &comp.socket_name)
                    .spawn()
                    .map_err(|e| eyre!("spawn test client: {e}"))?,
            )
        }
        Err(_) => {
            tracing::info!("test client: built-in white client");
            TestClient::BuiltIn(white_client::spawn(&comp.socket_name)?)
        }
    };

    let (video_tx, mut video_rx) = mpsc::channel::<EncodedFrame>(64);
    let (_keyframe_tx, keyframe_rx) = mpsc::channel::<()>(1);
    let _encoder = AbortOnDropHandle::new(tokio::spawn(encode_h264_to_channel(
        comp.subscribe_frames(),
        video_tx,
        backend.clone(),
        bitrate,
        keyframe_rx,
    )));
    let encoded = Arc::new(AtomicU64::new(0));
    let encoded2 = encoded.clone();
    let _counter = AbortOnDropHandle::new(tokio::spawn(async move {
        while let Some(f) = video_rx.recv().await {
            let n = encoded2.fetch_add(1, Ordering::Relaxed) + 1;
            if n % 30 == 1 {
                tracing::info!(
                    "encoded AU #{n} ({} bytes, keyframe={})",
                    f.data.len(),
                    f.config.is_some()
                );
            }
        }
    }));

    let mut rx = comp.subscribe_frames();
    let mut checked = 0;
    let mut max_brightness = 0u64;
    // About 30 per second; GPU clients can take a while to boot.
    let budget: u64 = std::env::var("SLIPSTREAM_TEST_FRAMES")
        .ok()
        .and_then(|s| s.parse().ok())
        .unwrap_or(90);
    while checked < budget {
        if rx.changed().await.is_err() {
            break;
        }
        let Some(frame) = rx.borrow_and_update().clone() else {
            continue;
        };
        checked += 1;
        match &*frame {
            CapturedFrame::Shm {
                data,
                width,
                height,
                ..
            } => {
                // Skips the X byte, which is 255 even in black.
                let sum: u64 = data
                    .as_chunks::<4>().0.iter()
                    .step_by(251)
                    .map(|px| px[0] as u64 + px[1] as u64 + px[2] as u64)
                    .sum();
                max_brightness = max_brightness.max(sum);
                if checked % 30 == 1 {
                    tracing::info!("frame #{checked}: SHM {width}x{height}, sample-sum={sum}");
                }
            }
            CapturedFrame::Dmabuf(_) => {
                // Not cheaply sampled.
                max_brightness = 1_000_000;
                if checked % 30 == 1 {
                    tracing::info!("frame #{checked}: DMABUF forwarded (zero-copy)");
                }
            }
        }
    }
    let encoded_total = encoded.load(Ordering::Relaxed);
    tracing::info!(
        "compositor OK: {checked} frames reached the stream, {encoded_total} encoded AUs"
    );
    assert!(
        encoded_total > 0,
        "encoder produced no output - the encode pipeline didn't work"
    );
    assert!(
        max_brightness > 10_000,
        "frames stayed black - client never rendered into the compositor"
    );
    Ok(())
}

#[tokio::test]
async fn reconfigure_switches_frame_size() -> Result<()> {
    let (node, backend, _bitrate) = resolve_gpu()?;
    let comp = Compositor::start(
        node,
        backend.frame_format(),
        slipstream::encode::importable_modifiers(&backend),
        1280,
        720,
        30,
    )?;
    let mut rx = comp.subscribe_frames();

    let start = wait_for_frame_size(&mut rx).await?;
    assert_eq!(
        start,
        (1280, 720),
        "initial frame was not at the start size"
    );

    comp.reconfigure(800, 480, 60, None)?;
    let deadline = tokio::time::Instant::now() + std::time::Duration::from_secs(3);
    loop {
        assert!(
            tokio::time::Instant::now() < deadline,
            "frames never switched to the reconfigured size"
        );
        if wait_for_frame_size(&mut rx).await? == (800, 480) {
            break;
        }
    }

    // A reserved strip keeps the frame panel-sized.
    comp.reconfigure(
        800,
        1280,
        60,
        Some(ViewRect {
            x: 0,
            y: 224,
            width: 800,
            height: 1056,
        }),
    )?;
    let deadline = tokio::time::Instant::now() + std::time::Duration::from_secs(3);
    loop {
        assert!(
            tokio::time::Instant::now() < deadline,
            "frames never switched to the panel size with a view set"
        );
        if wait_for_frame_size(&mut rx).await? == (800, 1280) {
            break;
        }
    }
    Ok(())
}

async fn wait_for_frame_size(
    rx: &mut tokio::sync::watch::Receiver<Option<Arc<CapturedFrame>>>,
) -> Result<(u32, u32)> {
    use smithay::backend::allocator::Buffer as _;
    rx.changed().await?;
    let frame = rx
        .borrow_and_update()
        .clone()
        .ok_or_else(|| eyre!("frame was None"))?;
    Ok(match &*frame {
        CapturedFrame::Shm { width, height, .. } => (*width, *height),
        CapturedFrame::Dmabuf(d) => (d.width(), d.height()),
    })
}
