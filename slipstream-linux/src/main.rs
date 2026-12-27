use std::sync::Arc;
use std::time::Duration;

use eyre::{Result, eyre};
use tokio::signal::unix::{SignalKind, signal};
use tracing_subscriber::filter::{EnvFilter, LevelFilter};

use slipstream::compositor::Compositor;
use slipstream::config::{Cli, Config, Source, Target};
use slipstream::display_cache::DisplayCache;
use slipstream::encode::{self, Bitrate};
use clap::Parser;

use crate::{wifi_connect::WifiBackend, wireless::IapHost};

mod accessory_settings;
mod app_service;
mod libei;
mod portal;
mod session;
mod setup_portal;
mod usb;
mod wifi_connect;
mod wireless;

#[tokio::main]
async fn main() -> Result<()> {
    color_eyre::install()?;
    tracing_subscriber::fmt()
        .with_env_filter(
            EnvFilter::builder()
                .with_default_directive(LevelFilter::DEBUG.into())
                .from_env_lossy(),
        )
        .init();

    spawn_sigint_watchdog()?;

    let config = Config::load(&Cli::parse())?;

    if config.bluetooth_device().is_none() {
        tracing::info!(
            "No device configured; taking any CarPlay device in range. Pick one from the config \
             portal, or set [bluetooth] device in config.toml"
        );
    }

    // State, not cache: losing it orphans every accessory's pairing.
    match slipstream::paths::state_file("homekit.bin") {
        Ok(path) => libslipstream::airplay::init_homekit_storage(&path)?,
        Err(e) => tracing::warn!("No HomeKit storage path ({e}); pairing from scratch every run"),
    }

    let wifi: Arc<dyn WifiBackend> = wifi_connect::build(config.wifi.clone()).into();
    wifi.check_ready().await?;

    if config.source == Source::Desktop {
        portal::check_available().await?;
    }

    match config.source {
        Source::App => run_app(config, wifi).await,
        Source::Desktop => run_desktop(config, wifi).await,
    }
}

/// A second Ctrl-C kills the process.
fn spawn_sigint_watchdog() -> Result<()> {
    let mut sigint = signal(SignalKind::interrupt())?;
    let mut sigterm = signal(SignalKind::terminate())?;
    tokio::spawn(async move {
        tokio::select! {
            _ = sigint.recv() => {}
            _ = sigterm.recv() => {}
        }
        tracing::info!("Stop requested, shutting down - signal again to exit immediately");
        tokio::select! {
            _ = sigint.recv() => {}
            _ = sigterm.recv() => {}
        }
        tracing::warn!("Second Ctrl-C, forcing exit");
        std::process::exit(130);
    });
    Ok(())
}

async fn shutdown_requested() {
    let mut term = match signal(SignalKind::terminate()) {
        Ok(s) => s,
        Err(e) => {
            tracing::warn!("No SIGTERM handler ({e}); Ctrl-C only");
            let _ = tokio::signal::ctrl_c().await;
            return;
        }
    };
    tokio::select! {
        _ = tokio::signal::ctrl_c() => tracing::info!("Ctrl-C received, shutting down"),
        _ = term.recv() => tracing::info!("SIGTERM received, shutting down"),
    }
}

/// Failures against a named device before falling back to `auto`.
const AUTO_FALLBACK_AFTER: u32 = 3;

fn after_failure(target: Target, failures: &mut u32) -> Target {
    *failures += 1;
    if *failures < AUTO_FALLBACK_AFTER {
        return target;
    }
    match target {
        Target::Auto => Target::Auto,
        Target::Selector(selector) => {
            tracing::warn!(
                %selector,
                "Device has not answered in {AUTO_FALLBACK_AFTER} attempts; falling back to \
                 any CarPlay device in range for the rest of this run"
            );
            *failures = 0;
            Target::Auto
        }
    }
}

/// `true` to stop.
async fn backoff_or_ctrl_c() -> bool {
    tokio::select! {
        _ = shutdown_requested() => true,
        _ = tokio::time::sleep(Duration::from_secs(2)) => false,
    }
}

/// `source = app`: `[app] command` in our headless compositor.
async fn run_app(config: Config, wifi: Arc<dyn WifiBackend>) -> Result<()> {
    let render_node = slipstream::config::resolve_render_node(&config.graphics.drm_device)?;
    // Provisional until the accessory reports its codecs.
    let backend = encode::resolve_backend(
        config.graphics.zerocopy,
        &render_node,
        encode::resolve_codec(config.graphics.codec, false),
    )?;
    tracing::info!(
        "Render node: {render_node}, encode backend: {}",
        backend.describe()
    );

    let host = Arc::new(IapHost::start(config.hfp.clone()).await?);

    // Lets a non-resizable app boot during connection setup.
    let mut cache = DisplayCache::load();
    let cached = cache.last_props();
    let (start_w, start_h, start_fps) = match cached {
        Some(p) => (p.width, p.height, p.fps),
        None => (
            config.display.width,
            config.display.height,
            config.display.fps,
        ),
    };
    let compositor = Compositor::start(
        render_node,
        backend.frame_format(),
        encode::importable_modifiers(&backend),
        start_w,
        start_h,
        start_fps,
    )?;
    // Needs the compositor's Wayland socket.
    let service =
        app_service::AppService::start(&config.app.service, &compositor.socket_name).await?;

    let mut app = session::DesktopApp::new(
        config.desktop_command().to_owned(),
        compositor.socket_name.clone(),
    );
    // Otherwise `run_session` launches it once the resolution is known.
    if config.app.resizable || cached.is_some() {
        app.launch();
    }

    let portal = setup_portal::Portal::start(&config, host.adapter.clone()).await;

    let mut target = config.bluetooth_device().unwrap_or(Target::Auto);
    let mut failures = 0u32;

    let exit = loop {
        tokio::select! {
            _ = shutdown_requested() => {
                tracing::info!("Ctrl-C received, shutting down");
                break Ok(());
            }
            result = session::run_session(&host, &compositor, &backend, &config, &target, &mut app, &mut cache, &wifi) => {
                match result {
                    Ok(()) => {
                        tracing::info!("Session ended cleanly, exiting");
                        break Ok(());
                    }
                    Err(e) => {
                        tracing::warn!("Session failed, restarting from Bluetooth: {e}");
                        target = after_failure(target, &mut failures);
                        if backoff_or_ctrl_c().await {
                            break Ok(());
                        }
                    }
                }
            }
        }
    };
    if let Some(portal) = &portal {
        portal.stop();
    }

    // Clients first: app, then service, then compositor.
    app.kill();
    drop(service);
    drop(compositor);
    exit
}

/// `source = desktop`: the desktop via xdg-desktop-portal, touch back over libei.
async fn run_desktop(config: Config, wifi: Arc<dyn WifiBackend>) -> Result<()> {
    // Exposes VA-API on non-primary GPUs. Must precede gst init.
    // SAFETY: nothing has initialized gst or read this var yet, and no other thread races on it.
    if std::env::var_os("GST_VA_ALL_DRIVERS").is_none() {
        unsafe { std::env::set_var("GST_VA_ALL_DRIVERS", "1") };
    }

    // A cold registry inside a session costs seconds.
    tokio::task::spawn_blocking(encode::init_gstreamer)
        .await
        .map_err(|e| eyre!("gstreamer init task panicked: {e}"))??;

    let host = Arc::new(IapHost::start(config.hfp.clone()).await?);

    let rd = portal::start_remote_desktop().await?;
    tracing::info!("Desktop source ready (PipeWire node {})", rd.node_id());
    let zerocopy = config.graphics.zerocopy;
    let codec = config.graphics.codec;
    let bitrate = Bitrate::from_kbps(config.graphics.bitrate);
    let mut target = config.bluetooth_device().unwrap_or(Target::Auto);
    let mut failures = 0u32;

    

    loop {
        tokio::select! {
            _ = shutdown_requested() => {
                tracing::info!("Ctrl-C received, shutting down");
                break Ok(());
            }
            result = session::run_desktop_session(&host, &rd, zerocopy, codec, bitrate, &target, &wifi) => {
                // Releases held input; the portal session outlives accessory sessions.
                rd.end_session();
                match result {
                    Ok(()) => {
                        tracing::info!("Session ended cleanly, exiting");
                        break Ok(());
                    }
                    Err(e) => {
                        tracing::warn!("Session failed, restarting from Bluetooth: {e}");
                        target = after_failure(target, &mut failures);
                        if backoff_or_ctrl_c().await {
                            break Ok(());
                        }
                    }
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_named_device_gives_way_to_auto_after_enough_failures() {
        let mut failures = 0;
        let mut target = Target::Selector("MYCAR-1234".into());
        for _ in 1..AUTO_FALLBACK_AFTER {
            target = after_failure(target, &mut failures);
            assert_eq!(target, Target::Selector("MYCAR-1234".into()));
        }
        target = after_failure(target, &mut failures);
        assert_eq!(target, Target::Auto);
    }

    #[test]
    fn auto_stays_auto() {
        let mut failures = 0;
        let mut target = Target::Auto;
        for _ in 0..AUTO_FALLBACK_AFTER * 3 {
            target = after_failure(target, &mut failures);
            assert_eq!(target, Target::Auto);
        }
    }
}
