#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod audio;
mod config;
mod glyphs;
mod protocol;
mod transport_mqtt;
mod transport_udp;
mod ui;

use eframe::egui::{IconData, ViewportBuilder};
use ui::RadApp;

const RAD_ICON_PNG: &[u8] = include_bytes!("../assets/RAD.png");

fn load_window_icon() -> Option<IconData> {
    let img = image::load_from_memory(RAD_ICON_PNG).ok()?.to_rgba8();
    let (w, h) = img.dimensions();
    Some(IconData {
        rgba: img.into_raw(),
        width: w,
        height: h,
    })
}

fn main() -> eframe::Result<()> {
    let mut viewport = ViewportBuilder::default()
        .with_title("RAD")
        .with_inner_size([380.0, 720.0])
        .with_min_inner_size([320.0, 580.0]);
    if let Some(icon) = load_window_icon() {
        viewport = viewport.with_icon(icon);
    }
    let options = eframe::NativeOptions {
        viewport,
        ..Default::default()
    };
    eframe::run_native("RAD", options, Box::new(|cc| Ok(Box::new(RadApp::new(cc)))))
}
