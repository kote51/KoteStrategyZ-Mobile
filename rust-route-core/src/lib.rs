//! Pure, deterministic route-policy prototype.
//!
//! This crate intentionally owns no sockets, Android objects, TUN descriptors,
//! timers, or background workers. Kotlin remains the runtime authority until
//! parity and Android lifecycle tests justify a future JNI boundary.

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum PhysicalTransport {
    Wifi,
    Cellular,
    Ethernet,
    Other,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct NetworkCandidate {
    pub handle: u64,
    pub transport: PhysicalTransport,
    pub validated: bool,
    pub vpn: bool,
    pub active: bool,
}

impl NetworkCandidate {
    fn suitable(self) -> bool {
        self.validated && !self.vpn && self.transport != PhysicalTransport::Other
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum RouteMode {
    Auto,
    AwgOnly,
    DirectOnly,
    DirectWss,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum UpstreamRoute {
    AmneziaWg,
    PhysicalNetwork,
    Unavailable,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct RouteAvailability {
    pub awg_ready: bool,
    pub physical_validated: bool,
    pub physical_binding_verified: bool,
}

pub const INVALID_NETWORK_GRACE_MS: u64 = 3_000;

/// Additional waiter allowance beyond the owner's probe-operation budget.
pub const PROBE_WAITER_GRACE: std::time::Duration = std::time::Duration::from_secs(10);

/// Mirrors Kotlin's bounded probe waiter budget: operation budget plus grace.
pub fn probe_waiter_budget(operation_budget: std::time::Duration) -> std::time::Duration {
    operation_budget.saturating_add(PROBE_WAITER_GRACE)
}

/// Selection parity target for Kotlin MtProtoDirectNetworkSelectionPolicy.
pub fn select_physical_network(
    candidates: &[NetworkCandidate],
    preferred_handle: Option<u64>,
) -> Option<NetworkCandidate> {
    let suitable = |candidate: &&NetworkCandidate| candidate.suitable();

    if let Some(handle) = preferred_handle {
        if let Some(candidate) = candidates.iter().filter(suitable).find(|c| c.handle == handle) {
            return Some(*candidate);
        }
    }

    if let Some(candidate) = candidates.iter().filter(suitable).find(|c| c.active) {
        return Some(*candidate);
    }

    candidates
        .iter()
        .filter(suitable)
        .min_by_key(|candidate| match candidate.transport {
            PhysicalTransport::Wifi => 0,
            PhysicalTransport::Cellular => 1,
            PhysicalTransport::Ethernet => 2,
            PhysicalTransport::Other => 3,
        })
        .copied()
}

/// Keeps a sticky physical binding while it remains suitable, or during the
/// same bounded 3-second invalid/lost grace window used by the Kotlin policy.
pub fn should_retain_binding(
    bound_handle: u64,
    candidates: &[NetworkCandidate],
    invalid_since_ms: Option<u64>,
    now_ms: u64,
) -> bool {
    if candidates
        .iter()
        .any(|candidate| candidate.handle == bound_handle && candidate.suitable())
    {
        return true;
    }

    invalid_since_ms
        .filter(|started| now_ms >= *started)
        .is_some_and(|started| now_ms - started < INVALID_NETWORK_GRACE_MS)
}

/// Fail-closed AWG/physical route decision. DNS and socket binding are verified
/// by the Android adapter, never by this pure policy crate.
pub fn select_route(mode: RouteMode, availability: RouteAvailability) -> UpstreamRoute {
    let physical_ready = availability.physical_validated && availability.physical_binding_verified;
    match mode {
        RouteMode::Auto if availability.awg_ready => UpstreamRoute::AmneziaWg,
        RouteMode::Auto if physical_ready => UpstreamRoute::PhysicalNetwork,
        RouteMode::Auto => UpstreamRoute::Unavailable,
        RouteMode::AwgOnly if availability.awg_ready => UpstreamRoute::AmneziaWg,
        RouteMode::AwgOnly => UpstreamRoute::Unavailable,
        RouteMode::DirectOnly | RouteMode::DirectWss if physical_ready => {
            UpstreamRoute::PhysicalNetwork
        }
        RouteMode::DirectOnly | RouteMode::DirectWss => UpstreamRoute::Unavailable,
    }
}

/// A selected AUTO route may survive a transient candidate-probe failure only
/// while the exact same underlying route identity is still independently ready.
pub fn retain_auto_route(
    current: UpstreamRoute,
    current_identity: &str,
    awg_ready: bool,
    awg_identity: Option<&str>,
    physical_ready: bool,
    physical_identity: Option<&str>,
) -> Option<UpstreamRoute> {
    match current {
        UpstreamRoute::AmneziaWg
            if awg_ready && Some(current_identity) == awg_identity =>
        {
            Some(current)
        }
        UpstreamRoute::PhysicalNetwork
            if physical_ready && Some(current_identity) == physical_identity =>
        {
            Some(current)
        }
        _ => None,
    }
}

/// Rejects stale Android underlay snapshots. Generation numbers are monotonic;
/// a callback from an older Network state cannot overwrite a newer decision.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct GenerationFence {
    current: u64,
}

impl GenerationFence {
    pub const fn new(initial_generation: u64) -> Self {
        Self { current: initial_generation }
    }

    pub const fn current(&self) -> u64 {
        self.current
    }

    pub fn accept(&mut self, incoming_generation: u64) -> bool {
        if incoming_generation <= self.current {
            return false;
        }
        self.current = incoming_generation;
        true
    }
}


/// Failure stages shared by the Rust MTProto core and Android diagnostics.
/// Only failures after a real upstream attempt count as remote circuit failures.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum FailureStage {
    Dns,
    CandidatePolicy,
    RouteBinding,
    EndpointCooldown,
    NegativeCache,
    CircuitOpen,
    RouteUnavailable,
    TcpConnect,
    TransportIo,
    TlsHandshake,
    WebSocketUpgrade,
    MtprotoHandshake,
    Unknown,
}

impl FailureStage {
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::Dns => "dns",
            Self::CandidatePolicy => "candidate_policy",
            Self::RouteBinding => "route_binding",
            Self::EndpointCooldown => "endpoint_cooldown",
            Self::NegativeCache => "negative_cache",
            Self::CircuitOpen => "circuit_open",
            Self::RouteUnavailable => "route_unavailable",
            Self::TcpConnect => "tcp_connect",
            Self::TransportIo => "transport_io",
            Self::TlsHandshake => "tls_handshake",
            Self::WebSocketUpgrade => "websocket_upgrade",
            Self::MtprotoHandshake => "mtproto_handshake",
            Self::Unknown => "unknown",
        }
    }

    /// Keep parity with the Android circuit-breaker admission policy.
    pub const fn is_remote_circuit_failure(self) -> bool {
        matches!(
            self,
            Self::TcpConnect
                | Self::TransportIo
                | Self::TlsHandshake
                | Self::WebSocketUpgrade
                | Self::MtprotoHandshake
        )
    }

    /// Higher values represent a later, more meaningful protocol failure.
    pub const fn rank(self) -> u8 {
        match self {
            Self::MtprotoHandshake => 6,
            Self::WebSocketUpgrade => 5,
            Self::TlsHandshake => 4,
            Self::TransportIo => 3,
            Self::TcpConnect => 2,
            Self::Dns => 1,
            _ => 0,
        }
    }
}

/// Structured inputs avoid depending on platform exception classes in Rust.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum TransportErrorKind {
    DnsResolution,
    CandidateRejected,
    RouteBinding,
    EndpointCooldown,
    NegativeCache,
    CircuitOpen,
    RouteUnavailable,
    TcpTimeout,
    TcpRefused,
    TlsFailure,
    WebSocketUpgradeFailure,
    MtprotoHandshakeFailure,
    EndOfStreamAfterConnect,
    EstablishedSocketIo,
    Unknown,
}

pub const fn classify_transport_error(kind: TransportErrorKind) -> FailureStage {
    match kind {
        TransportErrorKind::DnsResolution => FailureStage::Dns,
        TransportErrorKind::CandidateRejected => FailureStage::CandidatePolicy,
        TransportErrorKind::RouteBinding => FailureStage::RouteBinding,
        TransportErrorKind::EndpointCooldown => FailureStage::EndpointCooldown,
        TransportErrorKind::NegativeCache => FailureStage::NegativeCache,
        TransportErrorKind::CircuitOpen => FailureStage::CircuitOpen,
        TransportErrorKind::RouteUnavailable => FailureStage::RouteUnavailable,
        TransportErrorKind::TcpTimeout | TransportErrorKind::TcpRefused => FailureStage::TcpConnect,
        TransportErrorKind::TlsFailure => FailureStage::TlsHandshake,
        TransportErrorKind::WebSocketUpgradeFailure => FailureStage::WebSocketUpgrade,
        TransportErrorKind::MtprotoHandshakeFailure | TransportErrorKind::EndOfStreamAfterConnect => {
            FailureStage::MtprotoHandshake
        }
        TransportErrorKind::EstablishedSocketIo => FailureStage::TransportIo,
        TransportErrorKind::Unknown => FailureStage::Unknown,
    }
}


/// Thread-safe bounded circuit breaker matching the Kotlin MTProto policy.
/// The caller supplies monotonic milliseconds so tests remain deterministic.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CircuitState {
    Closed,
    Open,
    HalfOpen,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct CircuitDecision {
    pub allowed: bool,
    pub reason: Option<&'static str>,
    pub remaining_ms: u64,
    pub half_open: bool,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct CircuitSnapshot {
    pub state: CircuitState,
    pub failures: u32,
    pub wait_ms: u64,
    pub opened_at_ms: u64,
    pub half_open_in_flight: bool,
}

struct CircuitInner {
    state: CircuitState,
    failures: u32,
    wait_ms: u64,
    opened_at_ms: u64,
    half_open_in_flight: bool,
    last_attempt_at_ms: Option<u64>,
    last_half_open_attempt_at_ms: Option<u64>,
}

/// A per-DC circuit breaker. Wrap one instance per data center; the internal
/// mutex makes concurrent admission atomic and allows exactly one HALF_OPEN probe.
pub struct MtProtoCircuitBreaker {
    inner: std::sync::Mutex<CircuitInner>,
    initial_wait_ms: u64,
    max_wait_ms: u64,
    minimum_half_open_interval_ms: u64,
    minimum_closed_attempt_interval_ms: u64,
}

impl MtProtoCircuitBreaker {
    pub fn new(
        initial_wait_ms: u64,
        max_wait_ms: u64,
        minimum_half_open_interval_ms: u64,
        minimum_closed_attempt_interval_ms: u64,
    ) -> Self {
        assert!(initial_wait_ms > 0);
        assert!(max_wait_ms >= initial_wait_ms);
        assert!(minimum_half_open_interval_ms > 0);
        Self {
            inner: std::sync::Mutex::new(CircuitInner {
                state: CircuitState::Closed,
                failures: 0,
                wait_ms: 0,
                opened_at_ms: 0,
                half_open_in_flight: false,
                last_attempt_at_ms: None,
                last_half_open_attempt_at_ms: None,
            }),
            initial_wait_ms,
            max_wait_ms,
            minimum_half_open_interval_ms,
            minimum_closed_attempt_interval_ms,
        }
    }

    pub fn default_policy() -> Self {
        Self::new(1_000, 30_000, 5_000, 1_000)
    }

    pub fn acquire(&self, now_ms: u64) -> CircuitDecision {
        let mut inner = self.inner.lock().expect("circuit breaker mutex poisoned");
        match inner.state {
            CircuitState::Closed => {
                if let Some(previous) = inner.last_attempt_at_ms {
                    let elapsed = now_ms.saturating_sub(previous);
                    if elapsed < self.minimum_closed_attempt_interval_ms {
                        return CircuitDecision {
                            allowed: false,
                            reason: Some("cooldown"),
                            remaining_ms: self.minimum_closed_attempt_interval_ms - elapsed,
                            half_open: false,
                        };
                    }
                }
                inner.last_attempt_at_ms = Some(now_ms);
                CircuitDecision { allowed: true, reason: None, remaining_ms: 0, half_open: false }
            }
            CircuitState::Open => {
                let elapsed = now_ms.saturating_sub(inner.opened_at_ms);
                let remaining = inner.wait_ms.saturating_sub(elapsed);
                if remaining > 0 {
                    return CircuitDecision {
                        allowed: false, reason: Some("circuit_open"), remaining_ms: remaining, half_open: false,
                    };
                }
                if let Some(previous) = inner.last_half_open_attempt_at_ms {
                    let since_probe = now_ms.saturating_sub(previous);
                    if since_probe < self.minimum_half_open_interval_ms {
                        return CircuitDecision {
                            allowed: false,
                            reason: Some("cooldown"),
                            remaining_ms: self.minimum_half_open_interval_ms - since_probe,
                            half_open: false,
                        };
                    }
                }
                inner.state = CircuitState::HalfOpen;
                inner.half_open_in_flight = true;
                inner.last_half_open_attempt_at_ms = Some(now_ms);
                inner.last_attempt_at_ms = Some(now_ms);
                CircuitDecision { allowed: true, reason: None, remaining_ms: 0, half_open: true }
            }
            CircuitState::HalfOpen => {
                let since_probe = inner.last_half_open_attempt_at_ms
                    .map(|previous| now_ms.saturating_sub(previous))
                    .unwrap_or(0);
                CircuitDecision {
                    allowed: false,
                    reason: Some("circuit_open"),
                    remaining_ms: self.minimum_half_open_interval_ms.saturating_sub(since_probe).max(1),
                    half_open: false,
                }
            }
        }
    }

    pub fn on_success(&self) -> u32 {
        let mut inner = self.inner.lock().expect("circuit breaker mutex poisoned");
        let recovered = inner.failures;
        inner.state = CircuitState::Closed;
        inner.failures = 0;
        inner.wait_ms = 0;
        inner.opened_at_ms = 0;
        inner.half_open_in_flight = false;
        inner.last_attempt_at_ms = None;
        inner.last_half_open_attempt_at_ms = None;
        recovered
    }

    /// Call only after a real upstream transport attempt failed.
    pub fn on_failure(&self, now_ms: u64) -> CircuitSnapshot {
        let mut inner = self.inner.lock().expect("circuit breaker mutex poisoned");
        inner.failures = (inner.failures + 1).min(6);
        inner.wait_ms = if inner.state == CircuitState::HalfOpen && inner.wait_ms > 0 {
            inner.wait_ms.saturating_mul(2).min(self.max_wait_ms)
        } else {
            let mut next = self.initial_wait_ms;
            for _ in 0..inner.failures.saturating_sub(1) {
                next = next.saturating_mul(2).min(self.max_wait_ms);
            }
            next
        };
        inner.state = CircuitState::Open;
        inner.opened_at_ms = now_ms;
        inner.half_open_in_flight = false;
        Self::snapshot_locked(&inner)
    }

    /// A skipped probe is not evidence that the remote DC is unreachable.
    pub fn on_skipped(&self, now_ms: u64) -> CircuitSnapshot {
        let mut inner = self.inner.lock().expect("circuit breaker mutex poisoned");
        if inner.state == CircuitState::HalfOpen || inner.half_open_in_flight {
            inner.state = CircuitState::Open;
            inner.opened_at_ms = now_ms;
            inner.half_open_in_flight = false;
        }
        Self::snapshot_locked(&inner)
    }

    pub fn reset(&self) -> CircuitSnapshot {
        let mut inner = self.inner.lock().expect("circuit breaker mutex poisoned");
        inner.state = CircuitState::Closed;
        inner.failures = 0;
        inner.wait_ms = 0;
        inner.opened_at_ms = 0;
        inner.half_open_in_flight = false;
        inner.last_attempt_at_ms = None;
        inner.last_half_open_attempt_at_ms = None;
        Self::snapshot_locked(&inner)
    }

    pub fn snapshot(&self) -> CircuitSnapshot {
        let inner = self.inner.lock().expect("circuit breaker mutex poisoned");
        Self::snapshot_locked(&inner)
    }

    fn snapshot_locked(inner: &CircuitInner) -> CircuitSnapshot {
        CircuitSnapshot {
            state: inner.state,
            failures: inner.failures,
            wait_ms: inner.wait_ms,
            opened_at_ms: inner.opened_at_ms,
            half_open_in_flight: inner.half_open_in_flight,
        }
    }
}


/// Per-DC probe coalescing. One caller owns the work; concurrent callers
/// join the same flight and receive its cloned result within a bounded wait.
/// The registry lock is held only while looking up/replacing a flight, so
/// independent data centers never block one another.
#[derive(Clone)]
pub struct ProbeFlightRegistry<T: Clone> {
    flights: std::sync::Arc<std::sync::Mutex<std::collections::HashMap<u8, std::sync::Arc<ProbeFlight<T>>>>>,
}

struct ProbeFlight<T: Clone> {
    result: std::sync::Mutex<ProbeFlightState<T>>,
    completed: std::sync::Condvar,
}

enum ProbeFlightState<T> {
    Pending,
    Completed(T),
    Abandoned,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum ProbeWaitError {
    Timeout,
    OwnerAbandoned,
    Cancelled,
}

impl<T: Clone> Default for ProbeFlightRegistry<T> {
    fn default() -> Self {
        Self {
            flights: std::sync::Arc::new(std::sync::Mutex::new(std::collections::HashMap::new())),
        }
    }
}

pub struct ProbeFlightTicket<T: Clone> {
    flight: std::sync::Arc<ProbeFlight<T>>,
    owner: bool,
}

impl<T: Clone> ProbeFlightRegistry<T> {
    pub fn new() -> Self {
        Self::default()
    }

    /// Returns (ticket, is_owner). A completed or abandoned entry is replaced
    /// atomically by the next caller; pending callers join the existing flight.
    pub fn begin_or_join(&self, dc_id: u8) -> (ProbeFlightTicket<T>, bool) {
        let mut flights = self.flights.lock().expect("probe registry mutex poisoned");
        if let Some(existing) = flights.get(&dc_id) {
            let state = existing.result.lock().expect("probe flight mutex poisoned");
            if matches!(*state, ProbeFlightState::Pending) {
                let ticket = ProbeFlightTicket {
                    flight: std::sync::Arc::clone(existing),
                    owner: false,
                };
                return (ticket, false);
            }
        }

        let flight = std::sync::Arc::new(ProbeFlight {
            result: std::sync::Mutex::new(ProbeFlightState::Pending),
            completed: std::sync::Condvar::new(),
        });
        flights.insert(dc_id, std::sync::Arc::clone(&flight));
        (ProbeFlightTicket { flight, owner: true }, true)
    }

    /// Completes the current flight from an external lifecycle event, such as
    /// an underlay generation change. The owner may finish later; its completion
    /// then returns false and cannot overwrite the superseding result.
    pub fn complete_active(&self, dc_id: u8, result: T) -> bool {
        let flights = self.flights.lock().expect("probe registry mutex poisoned");
        let Some(flight) = flights.get(&dc_id) else {
            return false;
        };
        let mut state = flight.result.lock().expect("probe flight mutex poisoned");
        if !matches!(*state, ProbeFlightState::Pending) {
            return false;
        }
        *state = ProbeFlightState::Completed(result);
        flight.completed.notify_all();
        true
    }

    pub fn is_in_flight(&self, dc_id: u8) -> bool {
        let flights = self.flights.lock().expect("probe registry mutex poisoned");
        flights.get(&dc_id).is_some_and(|flight| {
            matches!(
                *flight.result.lock().expect("probe flight mutex poisoned"),
                ProbeFlightState::Pending
            )
        })
    }
}

impl<T: Clone> ProbeFlightTicket<T> {
    /// Publishes one result to every waiter. Only the owner may complete a flight.
    pub fn complete(&self, result: T) -> bool {
        if !self.owner {
            return false;
        }
        let mut state = self.flight.result.lock().expect("probe flight mutex poisoned");
        if !matches!(*state, ProbeFlightState::Pending) {
            return false;
        }
        *state = ProbeFlightState::Completed(result);
        self.flight.completed.notify_all();
        true
    }

    /// Waits at most timeout for the owner, returning the same result to all
    /// joined callers. Waiters do not cancel or take ownership of the probe.
    pub fn wait(&self, timeout: std::time::Duration) -> Result<T, ProbeWaitError> {
        self.wait_cancellable(timeout, None)
    }

    /// Waits with an optional caller-owned cancellation flag. Cancellation
    /// affects only this waiter; it never cancels or abandons the shared owner.
    pub fn wait_cancellable(
        &self,
        timeout: std::time::Duration,
        cancelled: Option<&std::sync::atomic::AtomicBool>,
    ) -> Result<T, ProbeWaitError> {
        // Very large Duration values may not fit in Instant. Treat those as an
        // effectively unbounded deadline instead of panicking on addition.
        let deadline = std::time::Instant::now().checked_add(timeout);
        let poll_interval = std::time::Duration::from_millis(10);
        let mut state = self.flight.result.lock().expect("probe flight mutex poisoned");
        loop {
            match &*state {
                ProbeFlightState::Completed(result) => return Ok(result.clone()),
                ProbeFlightState::Abandoned => return Err(ProbeWaitError::OwnerAbandoned),
                ProbeFlightState::Pending => {}
            }
            if cancelled.is_some_and(|flag| flag.load(std::sync::atomic::Ordering::Acquire)) {
                return Err(ProbeWaitError::Cancelled);
            }
            let now = std::time::Instant::now();
            let slice = if let Some(deadline) = deadline {
                if now >= deadline {
                    return Err(ProbeWaitError::Timeout);
                }
                deadline.saturating_duration_since(now).min(poll_interval)
            } else {
                poll_interval
            };
            let (next, _) = self.flight.completed
                .wait_timeout(state, slice)
                .expect("probe flight mutex poisoned while waiting");
            state = next;
        }
    }

    pub const fn is_owner(&self) -> bool {
        self.owner
    }
}

impl<T: Clone> Drop for ProbeFlightTicket<T> {
    fn drop(&mut self) {
        if !self.owner {
            return;
        }
        let mut state = self.flight.result.lock().expect("probe flight mutex poisoned");
        if matches!(*state, ProbeFlightState::Pending) {
            *state = ProbeFlightState::Abandoned;
            self.flight.completed.notify_all();
        }
    }
}

/// IPv6 address admission parity with Kotlin MtProtoIpv6AddressPolicy.
/// The caller supplies the address bytes from the selected physical Network.
pub fn is_global_unicast_ipv6(address: [u8; 16]) -> bool {
    let first = address[0];
    let in_global_unicast_range = (first & 0xe0) == 0x20; // 2000::/3
    let unique_local = (first & 0xfe) == 0xfc; // fc00::/7
    let unspecified = address.iter().all(|byte| *byte == 0);
    let loopback = address[..15].iter().all(|byte| *byte == 0) && address[15] == 1;
    let multicast = first == 0xff;
    let link_local = first == 0xfe && (address[1] & 0xc0) == 0x80; // fe80::/10
    let site_local = first == 0xfe && (address[1] & 0xc0) == 0xc0; // deprecated fec0::/10
    in_global_unicast_range
        && !unique_local
        && !unspecified
        && !loopback
        && !multicast
        && !link_local
        && !site_local
}

#[cfg(test)]
mod tests {
    use super::*;

    fn wifi(handle: u64) -> NetworkCandidate {
        NetworkCandidate { handle, transport: PhysicalTransport::Wifi, validated: true, vpn: false, active: false }
    }

    fn cell(handle: u64) -> NetworkCandidate {
        NetworkCandidate { handle, transport: PhysicalTransport::Cellular, validated: true, vpn: false, active: false }
    }

    #[test]
    fn sticky_validated_network_beats_active_cellular() {
        let mut active_cell = cell(22);
        active_cell.active = true;
        assert_eq!(select_physical_network(&[wifi(11), active_cell], Some(11)).unwrap().handle, 11);
    }

    #[test]
    fn active_network_beats_transport_preference() {
        let mut active_cell = cell(22);
        active_cell.active = true;
        assert_eq!(select_physical_network(&[wifi(11), active_cell], None).unwrap().handle, 22);
    }

    #[test]
    fn wifi_precedes_cellular_when_no_preference_or_active_default() {
        assert_eq!(select_physical_network(&[cell(22), wifi(11)], None).unwrap().handle, 11);
    }

    #[test]
    fn vpn_unvalidated_and_other_candidates_are_rejected() {
        let mut vpn = wifi(1);
        vpn.vpn = true;
        let mut unvalidated = wifi(2);
        unvalidated.validated = false;
        let other = NetworkCandidate { handle: 3, transport: PhysicalTransport::Other, validated: true, vpn: false, active: true };
        assert_eq!(select_physical_network(&[vpn, unvalidated, other], None), None);
    }

    #[test]
    fn invalid_binding_grace_is_bounded_to_less_than_three_seconds() {
        assert!(should_retain_binding(7, &[], Some(100), 3_099));
        assert!(!should_retain_binding(7, &[], Some(100), 3_100));
        assert!(!should_retain_binding(7, &[], Some(200), 199));
    }

    #[test]
    fn suitable_sticky_binding_is_retained_without_timeout() {
        assert!(should_retain_binding(7, &[wifi(7)], None, 90_000));
    }

    #[test]
    fn auto_prefers_awg_and_falls_back_only_to_verified_physical() {
        let ready = RouteAvailability { awg_ready: true, physical_validated: true, physical_binding_verified: true };
        assert_eq!(select_route(RouteMode::Auto, ready), UpstreamRoute::AmneziaWg);
        assert_eq!(select_route(RouteMode::Auto, RouteAvailability { awg_ready: false, ..ready }), UpstreamRoute::PhysicalNetwork);
    }

    #[test]
    fn explicit_modes_never_cross_fallback_boundaries() {
        let physical_only = RouteAvailability { awg_ready: false, physical_validated: true, physical_binding_verified: true };
        assert_eq!(select_route(RouteMode::AwgOnly, physical_only), UpstreamRoute::Unavailable);
        assert_eq!(select_route(RouteMode::DirectOnly, RouteAvailability { awg_ready: true, ..physical_only }), UpstreamRoute::PhysicalNetwork);
        assert_eq!(select_route(RouteMode::DirectWss, RouteAvailability { awg_ready: true, ..physical_only }), UpstreamRoute::PhysicalNetwork);
    }

    #[test]
    fn unverified_physical_binding_fails_closed_for_every_mode() {
        let unsafe_physical = RouteAvailability { awg_ready: false, physical_validated: true, physical_binding_verified: false };
        for mode in [RouteMode::Auto, RouteMode::AwgOnly, RouteMode::DirectOnly, RouteMode::DirectWss] {
            assert_eq!(select_route(mode, unsafe_physical), UpstreamRoute::Unavailable);
        }
    }

    #[test]
    fn auto_retains_only_the_same_ready_route_identity() {
        assert_eq!(
            retain_auto_route(UpstreamRoute::AmneziaWg, "awg:1", true, Some("awg:1"), true, Some("net:2")),
            Some(UpstreamRoute::AmneziaWg)
        );
        assert_eq!(
            retain_auto_route(UpstreamRoute::PhysicalNetwork, "net:2", true, Some("awg:1"), true, Some("net:2")),
            Some(UpstreamRoute::PhysicalNetwork)
        );
        assert_eq!(
            retain_auto_route(UpstreamRoute::PhysicalNetwork, "net:2", true, Some("awg:1"), true, Some("net:3")),
            None
        );
    }

    #[test]
    fn ipv6_policy_admits_global_unicast_only() {
        let google_dns = [0x20, 0x01, 0x48, 0x60, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x88, 0x88];
        assert!(is_global_unicast_ipv6(google_dns));
    }

    #[test]
    fn ipv6_policy_rejects_non_global_ranges() {
        let unspecified = [0; 16];
        let mut loopback = [0; 16];
        loopback[15] = 1;
        let mut link_local = [0; 16];
        link_local[0] = 0xfe;
        link_local[1] = 0x80;
        let mut unique_local = [0; 16];
        unique_local[0] = 0xfd;
        let mut multicast = [0; 16];
        multicast[0] = 0xff;
        let mut site_local = [0; 16];
        site_local[0] = 0xfe;
        site_local[1] = 0xc0;
        for address in [unspecified, loopback, link_local, unique_local, multicast, site_local] {
            assert!(!is_global_unicast_ipv6(address));
        }
    }

    #[test]
    fn probe_waiter_budget_matches_kotlin_operation_budget_plus_grace() {
        assert_eq!(
            probe_waiter_budget(std::time::Duration::from_secs(8)),
            std::time::Duration::from_secs(18)
        );
    }

    #[test]
    fn probe_flights_coalesce_results_per_dc_and_allow_parallel_dcs() {
        let registry = ProbeFlightRegistry::<String>::new();
        let (dc2_owner, owner) = registry.begin_or_join(2);
        assert!(owner && dc2_owner.is_owner());
        let (dc2_waiter, owner) = registry.begin_or_join(2);
        assert!(!owner && !dc2_waiter.is_owner());
        let (dc4_owner, owner) = registry.begin_or_join(4);
        assert!(owner && dc4_owner.is_owner());
        assert!(registry.is_in_flight(2));
        assert!(registry.is_in_flight(4));

        assert!(dc2_owner.complete("shared-dc2-result".to_string()));
        assert_eq!(dc2_waiter.wait(std::time::Duration::from_millis(10)).unwrap(), "shared-dc2-result");
        assert_eq!(dc2_owner.wait(std::time::Duration::from_millis(10)).unwrap(), "shared-dc2-result");
        assert!(!registry.is_in_flight(2));
        assert!(registry.is_in_flight(4));
        assert!(dc4_owner.complete("dc4-result".to_string()));
    }

    #[test]
    fn probe_waiters_receive_owner_result_when_completion_races_wait() {
        let registry = ProbeFlightRegistry::<u32>::new();
        let (owner, is_owner) = registry.begin_or_join(4);
        assert!(is_owner);
        let (waiter, is_owner) = registry.begin_or_join(4);
        assert!(!is_owner);
        let thread = std::thread::spawn(move || waiter.wait(std::time::Duration::from_secs(1)));
        std::thread::sleep(std::time::Duration::from_millis(1));
        assert!(owner.complete(42));
        assert_eq!(thread.join().unwrap(), Ok(42));
    }

    #[test]
    fn probe_wait_is_bounded_and_owner_drop_wakes_waiters() {
        let registry = ProbeFlightRegistry::<u8>::new();
        let (owner, _) = registry.begin_or_join(2);
        let (waiter, is_owner) = registry.begin_or_join(2);
        assert!(!is_owner);
        assert_eq!(waiter.wait(std::time::Duration::ZERO), Err(ProbeWaitError::Timeout));
        drop(owner);
        assert_eq!(waiter.wait(std::time::Duration::from_millis(10)), Err(ProbeWaitError::OwnerAbandoned));
        assert!(!registry.is_in_flight(2));
        let (replacement, is_owner) = registry.begin_or_join(2);
        assert!(is_owner);
        assert!(replacement.complete(9));
    }

    #[test]
    fn cancelling_one_probe_waiter_does_not_cancel_shared_owner() {
        let registry = ProbeFlightRegistry::<u8>::new();
        let (owner, is_owner) = registry.begin_or_join(4);
        assert!(is_owner);
        let (waiter, is_owner) = registry.begin_or_join(4);
        assert!(!is_owner);
        let cancelled = std::sync::Arc::new(std::sync::atomic::AtomicBool::new(false));
        let thread_cancelled = std::sync::Arc::clone(&cancelled);
        let thread = std::thread::spawn(move || {
            waiter.wait_cancellable(
                std::time::Duration::from_secs(1),
                Some(&thread_cancelled),
            )
        });
        std::thread::sleep(std::time::Duration::from_millis(10));
        cancelled.store(true, std::sync::atomic::Ordering::Release);
        assert_eq!(thread.join().unwrap(), Err(ProbeWaitError::Cancelled));
        assert!(registry.is_in_flight(4));
        assert!(owner.complete(7));
    }


    #[test]
    fn completed_probe_result_wins_over_late_cancellation_and_zero_timeout() {
        let registry = ProbeFlightRegistry::<u8>::new();
        let (owner, is_owner) = registry.begin_or_join(2);
        assert!(is_owner);
        let (waiter, is_owner) = registry.begin_or_join(2);
        assert!(!is_owner);

        assert!(owner.complete(17));
        let cancelled = std::sync::atomic::AtomicBool::new(true);
        assert_eq!(
            waiter.wait_cancellable(std::time::Duration::ZERO, Some(&cancelled)),
            Ok(17)
        );
    }

    #[test]
    fn underlay_invalidation_completes_waiters_and_rejects_late_owner_result() {
        let registry = ProbeFlightRegistry::<Result<&'static str, &'static str>>::new();
        let (owner, is_owner) = registry.begin_or_join(2);
        assert!(is_owner);
        let (waiter, is_owner) = registry.begin_or_join(2);
        assert!(!is_owner);

        assert!(registry.complete_active(2, Err("superseded_by_underlay")));
        assert_eq!(
            waiter.wait(std::time::Duration::from_millis(10)).unwrap(),
            Err("superseded_by_underlay")
        );
        assert!(!owner.complete(Ok("stale-success")));

        let (replacement, is_owner) = registry.begin_or_join(2);
        assert!(is_owner);
        assert!(replacement.complete(Ok("new-generation-success")));
    }


    #[test]
    fn cancelled_waiter_does_not_consume_later_shared_completion() {
        let registry = ProbeFlightRegistry::<u8>::new();
        let (owner, is_owner) = registry.begin_or_join(2);
        assert!(is_owner);
        let (cancelled_waiter, is_owner) = registry.begin_or_join(2);
        assert!(!is_owner);
        let (remaining_waiter, is_owner) = registry.begin_or_join(2);
        assert!(!is_owner);

        let cancelled = std::sync::atomic::AtomicBool::new(true);
        assert_eq!(
            cancelled_waiter.wait_cancellable(
                std::time::Duration::from_secs(1),
                Some(&cancelled)
            ),
            Err(ProbeWaitError::Cancelled)
        );

        assert!(owner.complete(23));
        assert_eq!(
            remaining_waiter.wait(std::time::Duration::ZERO),
            Ok(23)
        );
        assert!(!registry.is_in_flight(2));
    }

    #[test]
    fn owner_completion_and_underlay_invalidation_are_single_winner() {
        let registry = ProbeFlightRegistry::<u8>::new();
        let (owner, is_owner) = registry.begin_or_join(4);
        assert!(is_owner);
        let (waiter, is_owner) = registry.begin_or_join(4);
        assert!(!is_owner);

        let owner_won = owner.complete(31);
        let invalidation_won = registry.complete_active(4, 99);
        assert_ne!(owner_won, invalidation_won);
        assert_eq!(
            waiter.wait(std::time::Duration::ZERO),
            Ok(if owner_won { 31 } else { 99 })
        );
    }

    #[test]
    fn waiter_timeout_does_not_consume_shared_probe_completion() {
        let registry = ProbeFlightRegistry::<u8>::new();
        let (owner, is_owner) = registry.begin_or_join(4);
        assert!(is_owner);
        let (timed_out_waiter, is_owner) = registry.begin_or_join(4);
        assert!(!is_owner);

        assert_eq!(
            timed_out_waiter.wait(std::time::Duration::ZERO),
            Err(ProbeWaitError::Timeout)
        );
        assert!(registry.is_in_flight(4));

        let (remaining_waiter, is_owner) = registry.begin_or_join(4);
        assert!(!is_owner);
        assert!(owner.complete(29));
        assert_eq!(
            remaining_waiter.wait(std::time::Duration::ZERO),
            Ok(29)
        );
    }

    #[test]
    fn concurrent_probe_admission_has_exactly_one_owner_per_dc() {
        let registry = ProbeFlightRegistry::<u8>::new();
        let winners = std::sync::Arc::new(std::sync::atomic::AtomicUsize::new(0));
        let barrier = std::sync::Arc::new(std::sync::Barrier::new(33));
        let threads: Vec<_> = (0..32)
            .map(|_| {
                let registry = registry.clone();
                let winners = std::sync::Arc::clone(&winners);
                let barrier = std::sync::Arc::clone(&barrier);
                std::thread::spawn(move || {
                    let (_ticket, owner) = registry.begin_or_join(2);
                    if owner {
                        winners.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
                    }
                    barrier.wait();
                })
            })
            .collect();
        barrier.wait();
        for thread in threads { thread.join().unwrap(); }
        assert_eq!(winners.load(std::sync::atomic::Ordering::SeqCst), 1);
        assert!(!registry.is_in_flight(2));
    }

    #[test]
    fn generation_fence_rejects_duplicate_and_stale_callbacks() {
        let mut fence = GenerationFence::new(4);
        assert!(!fence.accept(4));
        assert!(!fence.accept(3));
        assert!(fence.accept(5));
        assert_eq!(fence.current(), 5);
    }
}
