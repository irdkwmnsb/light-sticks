//! Runs the shared test vectors from `testvectors/lsbp_v1.json`.

use lsbp::{find_message, parse, Discard, Message, Ping, SetColor, SetId};
use serde_json::{json, Value};

fn vectors() -> Value {
    let path = concat!(env!("CARGO_MANIFEST_DIR"), "/../testvectors/lsbp_v1.json");
    let text = std::fs::read_to_string(path).expect("read test vectors");
    serde_json::from_str(&text).expect("parse test vectors")
}

fn bytes(hex: &str) -> Vec<u8> {
    hex.split_whitespace()
        .map(|b| u8::from_str_radix(b, 16).expect("hex byte"))
        .collect()
}

fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02X}")).collect::<Vec<_>>().join(" ")
}

fn mac(mac: &[u8; 6]) -> String {
    mac.iter().map(|b| format!("{b:02X}")).collect::<Vec<_>>().join(":")
}

fn set_color(r: SetColor) -> Value {
    json!({ "id": r.id, "r": r.color.r, "g": r.color.g, "b": r.color.b })
}

fn set_id(r: SetId) -> Value {
    json!({ "mac": mac(&r.mac), "new_id": r.new_id })
}

fn ping(r: Ping) -> Value {
    json!({
        "id": r.id, "model": r.model, "fw": r.fw,
        "r": r.color.r, "g": r.color.g, "b": r.color.b, "battery": r.battery,
    })
}

fn result(message: &[u8]) -> Value {
    match parse(message) {
        Ok(Message::SetColor(records)) => {
            json!({ "type": "SET_COLOR", "records": records.map(set_color).collect::<Vec<_>>() })
        }
        Ok(Message::SetId(records)) => {
            json!({ "type": "SET_ID", "records": records.map(set_id).collect::<Vec<_>>() })
        }
        Ok(Message::Ping(records)) => {
            json!({ "type": "PING", "records": records.map(ping).collect::<Vec<_>>() })
        }
        Err(discard) => {
            let reason = match discard {
                Discard::TooShort => "too_short",
                Discard::BadMagic => "bad_magic",
                Discard::BadVersion => "bad_version",
                Discard::UnknownType => "unknown_type",
            };
            json!({ "discard": reason })
        }
    }
}

#[test]
fn messages() {
    let vectors = vectors();
    let cases = vectors["messages"].as_array().expect("messages");
    assert!(!cases.is_empty());
    for case in cases {
        let name = case["name"].as_str().unwrap();
        let message = bytes(case["hex"].as_str().unwrap());
        assert_eq!(result(&message), case["result"], "{name}");
    }
}

#[test]
fn advertising() {
    let vectors = vectors();
    let cases = vectors["advertising"].as_array().expect("advertising");
    assert!(!cases.is_empty());
    for case in cases {
        let name = case["name"].as_str().unwrap();
        let adv = bytes(case["hex"].as_str().unwrap());
        let found = find_message(&adv).map(|m| Value::from(hex(m))).unwrap_or(Value::Null);
        assert_eq!(found, case["message"], "{name}");
    }
}

/// Re-encoding parsed records reproduces every vector that has no
/// incomplete trailing record.
#[test]
fn encode_round_trip() {
    let vectors = vectors();
    for case in vectors["messages"].as_array().unwrap() {
        let name = case["name"].as_str().unwrap();
        let message = bytes(case["hex"].as_str().unwrap());
        let mut out = [0u8; 256];
        let len = match parse(&message) {
            Ok(Message::SetColor(r)) => lsbp::encode(&r.collect::<Vec<_>>(), &mut out),
            Ok(Message::SetId(r)) => lsbp::encode(&r.collect::<Vec<_>>(), &mut out),
            Ok(Message::Ping(r)) => lsbp::encode(&r.collect::<Vec<_>>(), &mut out),
            Err(_) => continue,
        }
        .unwrap();
        assert_eq!(hex(&out[..len]), hex(&message[..len]), "{name}");
    }
}
