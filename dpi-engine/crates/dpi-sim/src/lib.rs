//! Deterministic DPI/network simulator and Stage-0 test infrastructure.
//!
//! This crate intentionally does **not** contain the production bypass engine.
//! It provides the oracle that Stage 1 will be tested against:
//!
//! * a virtual clock and a seeded PRNG, so a scenario is replayable bit-for-bit;
//! * a typed failure taxonomy (`ErrorKind`);
//! * data-driven fault rules (DNS, route, RST, timeout, SNI, fingerprint, QUIC,
//!   partial delivery, target HTTP status);
//! * scenario files in TOML and a machine-readable verdict report;
//! * strict, panic-free reference parsers for TLS ClientHello and QUIC Initial
//!   used to validate the golden fixture corpus.
//!
//! Boundaries are documented in `ARCHITECTURE.md`.

pub mod clock;
pub mod error;
pub mod fault;
pub mod fixture;
pub mod model;
pub mod prng;
pub mod quic;
pub mod report;
pub mod scenario;
pub mod sim;
pub mod tls;

pub use error::{ErrorKind, Phase, ProbeError};
pub use report::{CheckReport, ScenarioReport, Verdict};
pub use scenario::{Check, Scenario};
pub use sim::Sim;
