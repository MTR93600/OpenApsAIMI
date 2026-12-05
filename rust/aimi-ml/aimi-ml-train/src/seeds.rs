// Plugin ML AIMI - MTRDIAB
//! The three seeds of spec 2 step 11, derived inside the Rust code from the patient master
//! seed (never in Kotlin, so there is one tested implementation):
//!
//! `seed_X = u64_le(SHA-256("aimi-ml-v1/" || X || "/" || master_seed_be64 || corpus_hash || parent_model_id)[0..8])`
//! with `X` in {trainer, split, balance}.

use crate::sha256::sha256;

/// Name of the derivation, written in the journal.
pub const DERIVATION_VERSION: &str = "sha256-splitmix64-v1";

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Seeds {
    /// Weights init, epoch shuffles, dropout masks.
    pub trainer: u64,
    /// Reserved: the split of step 8 uses no randomness in V1.
    pub split: u64,
    /// Step 7, stage 1 only.
    pub balance: u64,
}

fn one(name: &str, master_seed: u64, corpus_hash: &[u8; 32], parent_model_id: &[u8]) -> u64 {
    let mut data = Vec::with_capacity(64 + parent_model_id.len());
    data.extend_from_slice(b"aimi-ml-v1/");
    data.extend_from_slice(name.as_bytes());
    data.push(b'/');
    data.extend_from_slice(&master_seed.to_be_bytes());
    data.extend_from_slice(corpus_hash);
    data.extend_from_slice(parent_model_id);
    let h = sha256(&data);
    let mut first = [0u8; 8];
    first.copy_from_slice(&h[..8]);
    u64::from_le_bytes(first)
}

/// The three seeds of a run.
pub fn derive(master_seed: u64, corpus_hash: &[u8; 32], parent_model_id: &[u8]) -> Seeds {
    Seeds {
        trainer: one("trainer", master_seed, corpus_hash, parent_model_id),
        split: one("split", master_seed, corpus_hash, parent_model_id),
        balance: one("balance", master_seed, corpus_hash, parent_model_id),
    }
}

/// `SHA-256(master_seed_be64)[0..8]`: the only trace of the master seed in the journal.
pub fn master_seed_fingerprint(master_seed: u64) -> [u8; 8] {
    let h = sha256(&master_seed.to_be_bytes());
    let mut out = [0u8; 8];
    out.copy_from_slice(&h[..8]);
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn seeds_are_distinct_and_depend_on_every_input() {
        let hash = [7u8; 32];
        let s = derive(20_260_822, &hash, b"");
        assert_ne!(s.trainer, s.split);
        assert_ne!(s.trainer, s.balance);
        assert_eq!(s, derive(20_260_822, &hash, b""));
        assert_ne!(s, derive(20_260_823, &hash, b""));
        assert_ne!(s, derive(20_260_822, &[8u8; 32], b""));
        assert_ne!(s, derive(20_260_822, &hash, b"m-1"));
        // Hand-checked layout: the trainer seed is the first 8 bytes of this hash, LE.
        let mut data = b"aimi-ml-v1/trainer/".to_vec();
        data.extend_from_slice(&20_260_822u64.to_be_bytes());
        data.extend_from_slice(&hash);
        let h = sha256(&data);
        assert_eq!(s.trainer, u64::from_le_bytes(h[..8].try_into().unwrap()));
    }
}
