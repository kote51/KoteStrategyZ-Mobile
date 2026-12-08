# Incremental TCP/TLS inspection milestone

The packet inspector now exposes TCP sequence numbers and SYN/FIN/RST flags. `TcpPayloadAssembler` joins bounded, contiguous TCP payload segments and tolerates retransmitted overlap. `PacketClassificationPipeline` feeds the accumulated bytes to the existing TLS ClientHello SNI parser.

## Safety limits
- Per-flow accumulation is capped at 16 KiB by default.
- A sequence gap resets that stream rather than concatenating missing bytes.
- FIN/RST clears stream state.
- Contiguous in-order segments and simple overlap retransmissions are supported.
- This is not a full TCP stack: out-of-order queues, sequence wraparound comparison, retransmission timers, IP fragment reassembly, and long-lived cleanup policies still need work.
- QUIC Initial decryption, ECH, DoH/DoT and Telegram MTProto identification remain unsupported.

The parser/pipeline is still not wired into the upstream native TUN loop. These are tested core components, not yet active service-specific traffic routing.
