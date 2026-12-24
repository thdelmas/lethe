use axum::{routing::get, Json, Router};
use serde::Serialize;
use tokio::fs;

/// Existing /api/device contract — consumed by launcher-chat.js every 30s.
#[derive(Serialize)]
pub struct DeviceState {
    pub tor: bool,
    pub burner_mode: bool,
    pub trackers_blocked: u32,
    pub battery: Option<u8>,
    pub battery_charging: Option<bool>,
    pub connectivity: String,
    pub dead_mans_switch: bool,
}

async fn get_device() -> Json<DeviceState> {
    Json(DeviceState {
        tor: service_running("lethe_tor").await,
        burner_mode: prop_bool("persist.lethe.burner.enabled").await,
        trackers_blocked: read_tracker_count().await,
        battery: read_battery_level().await,
        battery_charging: read_battery_charging().await,
        connectivity: detect_connectivity().await,
        dead_mans_switch: prop_bool("persist.lethe.deadman.enabled").await,
    })
}

async fn service_running(name: &str) -> bool {
    // Check Android init service status via the init.svc.* property.
    let key = format!("init.svc.{name}");
    tokio::process::Command::new("sh")
        .arg("-c")
        .arg(format!("getprop {key}"))
        .output()
        .await
        .ok()
        .map(|o| String::from_utf8_lossy(&o.stdout).trim() == "running")
        .unwrap_or(false)
}

async fn prop_bool(key: &str) -> bool {
    // Use sh -c to ensure PATH resolution works on all Android versions.
    // Direct Command::new("getprop") fails silently on Android 7.1 (kernel 3.4.x)
    // because tokio spawns without inheriting the shell PATH.
    tokio::process::Command::new("sh")
        .arg("-c")
        .arg(format!("getprop {key}"))
        .output()
        .await
        .ok()
        .map(|o| matches!(String::from_utf8_lossy(&o.stdout).trim(), "1" | "true"))
        .unwrap_or(false)
}

async fn read_battery_level() -> Option<u8> {
    fs::read_to_string("/sys/class/power_supply/battery/capacity")
        .await
        .ok()
        .and_then(|s| s.trim().parse().ok())
}

async fn read_battery_charging() -> Option<bool> {
    fs::read_to_string("/sys/class/power_supply/battery/status")
        .await
        .ok()
        .map(|s| s.trim().eq_ignore_ascii_case("Charging"))
}

async fn read_tracker_count() -> u32 {
    // Count blocked entries in the LETHE hosts file
    let content = fs::read_to_string("/system/etc/hosts").await.unwrap_or_default();
    content
        .lines()
        .filter(|l| {
            let t = l.trim();
            !t.is_empty() && !t.starts_with('#') && t.starts_with("0.0.0.0")
        })
        .count() as u32
}

async fn detect_connectivity() -> String {
    // Quick check: can we reach the GrapheneOS connectivity endpoint?
    let result = tokio::time::timeout(
        std::time::Duration::from_secs(5),
        tokio::process::Command::new("sh")
            .arg("-c")
            .arg("curl -so /dev/null -w '%{http_code}' --max-time 4 https://connectivity.grapheneos.org/generate_204")
            .output(),
    )
    .await;

    match result {
        Ok(Ok(output)) => {
            let code = String::from_utf8_lossy(&output.stdout);
            if code.trim() == "204" {
                "online".into()
            } else {
                "captive_portal".into()
            }
        }
        _ => "offline".into(),
    }
}

pub fn router() -> Router {
    Router::new().route("/api/device", get(get_device))
}

/// Same contract, read from the phone over adb: in host-brain mode this
/// process runs on the dev machine, whose own state would be wrong.
pub fn adb_router() -> Router {
    Router::new().route("/api/device", get(get_device_adb))
}

/// One round trip; nothing here sends traffic from the phone.
const ADB_SCRIPT: &str = "dumpsys battery | grep -E '^  (level|status):'; \
echo tor=$(getprop init.svc.lethe_tor); \
echo burner=$(getprop persist.lethe.burner.enabled); \
echo dms=$(getprop persist.lethe.deadman.enabled); \
echo trackers=$(grep -c '^0.0.0.0' /system/etc/hosts); \
dumpsys connectivity 2>/dev/null | grep -qE 'Active default network: [0-9]' \
&& echo net=online || echo net=offline";

async fn get_device_adb() -> axum::response::Response {
    use axum::{http::StatusCode, response::IntoResponse};
    let run = tokio::process::Command::new("adb").args(["shell", ADB_SCRIPT]).output();
    match tokio::time::timeout(std::time::Duration::from_secs(4), run).await {
        Ok(Ok(o)) if o.status.success() => {
            Json(parse_adb_state(&String::from_utf8_lossy(&o.stdout))).into_response()
        }
        _ => (StatusCode::SERVICE_UNAVAILABLE, "phone not reachable over adb").into_response(),
    }
}

fn parse_adb_state(out: &str) -> DeviceState {
    let get = |key: &str| {
        out.lines().find_map(|l| l.trim().strip_prefix(key)).map(str::trim).unwrap_or("")
    };
    let on = |key: &str| matches!(get(key), "1" | "true");
    DeviceState {
        tor: get("tor=") == "running",
        burner_mode: on("burner="),
        trackers_blocked: get("trackers=").parse().unwrap_or(0),
        battery: get("level:").parse().ok(),
        // BatteryManager: 2 = charging, 5 = full.
        battery_charging: get("status:").parse::<u8>().ok().map(|s| s == 2),
        connectivity: if get("net=") == "online" { "online" } else { "offline" }.into(),
        dead_mans_switch: on("dms="),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_adb_output() {
        let d = parse_adb_state(
            "  status: 2\n  level: 14\ntor=running\nburner=false\ndms=\ntrackers=37\nnet=offline\n",
        );
        assert_eq!((d.battery, d.battery_charging), (Some(14), Some(true)));
        assert!(d.tor && !d.burner_mode && !d.dead_mans_switch);
        assert_eq!((d.trackers_blocked, d.connectivity.as_str()), (37, "offline"));
    }

    #[test]
    fn missing_values_are_unknown_not_invented() {
        let d = parse_adb_state("");
        assert_eq!((d.battery, d.battery_charging, d.tor), (None, None, false));
    }
}
