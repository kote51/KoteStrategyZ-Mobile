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
    fn generation_fence_rejects_duplicate_and_stale_callbacks() {
        let mut fence = GenerationFence::new(4);
        assert!(!fence.accept(4));
        assert!(!fence.accept(3));
        assert!(fence.accept(5));
        assert_eq!(fence.current(), 5);
    }
}
