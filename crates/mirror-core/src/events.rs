use serde::Serialize;
use serde_json::Value;

/// Platform-neutral event emission sink replacing shell-specific emitters.
pub trait EventSink: Send + Sync + 'static {
    fn emit_json(&self, event: &str, payload: Value);
}

/// No-op sink used in tests or headless contexts.
#[derive(Debug, Default, Clone, Copy)]
pub struct NoopEventSink;

impl EventSink for NoopEventSink {
    fn emit_json(&self, _event: &str, _payload: Value) {}
}

pub fn emit_typed<T: Serialize + ?Sized>(sink: &dyn EventSink, event: &str, payload: &T) {
    if let Ok(value) = serde_json::to_value(payload) {
        sink.emit_json(event, value);
    }
}
