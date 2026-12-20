//! Dumps the encoded stream through the backend `main` would pick, to inspect the picture.
//!
//! ```text
//! SLIPSTREAM_DUMP_PATH=/tmp/enc.h264 cargo test --test encode_dump -- --ignored --nocapture
//! ffmpeg -i /tmp/enc.h264 -vf fps=1 /tmp/enc-%03d.png
//! ```
//!
//! Also `SLIPSTREAM_DESKTOP_CMD`, `SLIPSTREAM_DUMP_FRAMES`, `SLIPSTREAM_DUMP_WIDTH`/`_HEIGHT`.

use std::io::Write;
use std::os::unix::process::CommandExt;

use slipstream::compositor::Compositor;
use slipstream::config::{Cli, Config};
use slipstream::encode::{Bitrate, encode_h264_to_channel, resolve_backend};
use clap::Parser;
use eyre::{Result, eyre};
use libslipstream::airplay::EncodedFrame;
use tokio::sync::mpsc;
use tokio_util::task::AbortOnDropHandle;

fn env_or<T: std::str::FromStr>(key: &str, default: T) -> T {
    std::env::var(key)
        .ok()
        .and_then(|s| s.parse().ok())
        .unwrap_or(default)
}

#[tokio::test]
#[ignore = "writes a file; run explicitly with --ignored"]
async fn dump_encoded_stream() -> Result<()> {
    let _ = tracing_subscriber::fmt()
        .with_env_filter(tracing_subscriber::EnvFilter::from_default_env())
        .try_init();

    let cfg = Config::load(&Cli::parse_from(["slipstream"]))?;
    let node = slipstream::config::resolve_render_node(&cfg.graphics.drm_device)?;
    let backend = resolve_backend(
        cfg.graphics.zerocopy,
        &node,
        slipstream::encode::resolve_codec(cfg.graphics.codec, true),
    )?;
    let (width, height) = (
        env_or("SLIPSTREAM_DUMP_WIDTH", 800u32),
        env_or("SLIPSTREAM_DUMP_HEIGHT", 1280u32),
    );
    let path = std::env::var("SLIPSTREAM_DUMP_PATH").unwrap_or_else(|_| "/tmp/enc.h264".to_string());
    let frames: u64 = env_or("SLIPSTREAM_DUMP_FRAMES", 150);
    println!("backend={} {width}x{height} -> {path}", backend.describe());

    let comp = Compositor::start(
        node,
        backend.frame_format(),
        slipstream::encode::importable_modifiers(&backend),
        width,
        height,
        30,
    )?;

    let cmd =
        std::env::var("SLIPSTREAM_DESKTOP_CMD").unwrap_or_else(|_| cfg.desktop_command().to_string());
    println!("client: {cmd}");
    let mut child = std::process::Command::new("sh")
        .arg("-c")
        .arg(format!("exec {cmd}"))
        .env("WAYLAND_DISPLAY", &comp.socket_name)
        .process_group(0)
        .spawn()
        .map_err(|e| eyre!("spawn client: {e}"))?;

    let (video_tx, mut video_rx) = mpsc::channel::<EncodedFrame>(64);
    let (_keyframe_tx, keyframe_rx) = mpsc::channel::<()>(1);
    let _encoder = AbortOnDropHandle::new(tokio::spawn(encode_h264_to_channel(
        comp.subscribe_frames(),
        video_tx,
        backend.clone(),
        Bitrate::from_kbps(cfg.graphics.bitrate),
        keyframe_rx,
    )));

    let mut file = std::fs::File::create(&path)?;
    let mut written = 0u64;
    let mut bytes = 0u64;
    let mut keyframes = 0u64;
    while written < frames {
        let Some(frame) = video_rx.recv().await else {
            break;
        };
        // Parameter sets travel separately; put them back before their keyframe.
        keyframes += u64::from(frame.keyframe);
        if let Some(config) = frame.config.as_ref() {
            file.write_all(&config.sps_pps)?;
            bytes += config.sps_pps.len() as u64;
        }
        bytes += frame.data.len() as u64;
        file.write_all(&frame.data)?;
        written += 1;
    }
    file.flush()?;
    child.kill().ok();
    child.wait().ok();

    println!("wrote {written} AUs ({bytes} bytes, {keyframes} keyframes) to {path}");
    assert!(written > 0, "the encoder produced nothing");
    Ok(())
}
