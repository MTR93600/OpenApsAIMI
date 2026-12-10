// Plugin ML AIMI - MTRDIAB
//! The corpus buffer given by the Kotlin shell to `aimi_ml_train_start` (spec 2, "Formats
//! d'échange", with the label computed by the shell: spec 7 section 7).
//!
//! The exact layout is in SPEC_NOTES.md, point 18. Little-endian everywhere. Values are read
//! with byte copies, so the buffer needs no alignment.

use aimi_ml_core::format::{HeadMode, HOST_ID_LEN};
use aimi_ml_core::schema::{KnownSchema, FEATURE_SCHEMA_VERSION};

/// `AIMICRP1`.
pub const CORPUS_MAGIC: [u8; 8] = *b"AIMICRP1";
pub const CORPUS_FORMAT_VERSION: u16 = 1;
pub const CORPUS_HEADER_LEN: usize = 64;
/// Row bytes that are not features: `row_len = ROW_FIXED_LEN + 4 * feature_count`.
pub const ROW_FIXED_LEN: usize = 40;

/// Offsets in the corpus header.
pub mod header {
    pub const MAGIC: usize = 0;
    pub const FORMAT_VERSION: usize = 8;
    pub const HEADER_LEN: usize = 10;
    pub const FEATURE_SCHEMA_VERSION: usize = 12;
    pub const SCHEMA_CODE: usize = 14;
    pub const HEAD_MODE: usize = 15;
    pub const FEATURE_COUNT: usize = 16;
    pub const ROW_LEN: usize = 18;
    pub const ROW_COUNT: usize = 20;
    pub const HOST_ID: usize = 24;
    pub const ROWS_IN_TABLE: usize = 40;
    // 44 to 63: reserved, written as 0x00, not checked.
}

/// `schema_code` values of the corpus header.
pub mod schema_code {
    pub const SMB_CORE_V1: u8 = 1;
    pub const AIMI_UAM_V1: u8 = 2;
}

/// Bits of the per-row `presence` mask.
pub mod presence {
    /// The label (computed by the shell) is there.
    pub const LABEL: u32 = 1 << 0;
    /// The host baseline is there.
    pub const BASELINE: u32 = 1 << 1;
    /// Every required feature had a real value (none was made up by the shell).
    pub const REQUIRED_FEATURES: u32 = 1 << 2;
}

/// Bits of the per-row `markers` field.
pub mod marker {
    /// Interval shadow of spec 1: the row is not used at all.
    pub const SHADOW: u32 = 1 << 0;
    /// `decisionOrigin = ML` with `|a(t)| > 0.005 U` (spec 6 section 4.3).
    pub const ML_INFLUENCED: u32 = 1 << 1;
    /// Spec 7 D7-17: the row belongs to an older regime whose profile is not coherent with the
    /// current one (ISF, IC or basal mean of the day more than x2 or below /2), or that is cut
    /// from it by a host or baseline version change. The row is not used, but it still counts
    /// for the regime events (the washout after the change).
    pub const REGIME_INCOHERENT: u32 = 1 << 2;
}

/// Where a row comes from (spec 1).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Provenance {
    Native = 0,
    ReconstructedBdd = 1,
    ReconstructedTreatments = 2,
}

impl Provenance {
    fn from_code(code: u8) -> Option<Provenance> {
        match code {
            0 => Some(Provenance::Native),
            1 => Some(Provenance::ReconstructedBdd),
            2 => Some(Provenance::ReconstructedTreatments),
            _ => None,
        }
    }
}

/// One corpus row.
#[derive(Debug, Clone, PartialEq)]
pub struct Row {
    pub ts_ms: i64,
    pub row_id: i64,
    pub features: Vec<f32>,
    pub label: f32,
    pub baseline: f32,
    pub presence: u32,
    pub regime_id: u32,
    pub markers: u32,
    pub baseline_formula_version: u16,
    pub provenance: Provenance,
}

impl Row {
    pub fn has(&self, bit: u32) -> bool {
        self.presence & bit != 0
    }
    pub fn marked(&self, bit: u32) -> bool {
        self.markers & bit != 0
    }
}

/// A parsed corpus.
#[derive(Debug, Clone, PartialEq)]
pub struct Corpus {
    pub schema: KnownSchema,
    pub head_mode: HeadMode,
    pub host_id: [u8; HOST_ID_LEN],
    pub rows_in_table: u32,
    pub rows: Vec<Row>,
}

impl Corpus {
    /// The host id without the 0x00 padding.
    pub fn host(&self) -> &str {
        let n = self.host_id.iter().position(|&b| b == 0).unwrap_or(HOST_ID_LEN);
        std::str::from_utf8(&self.host_id[..n]).unwrap_or("")
    }
}

/// Why a corpus buffer is unreadable (`CORPUS_ILLISIBLE`). The text never holds a value of
/// the corpus.
pub type CorpusError = &'static str;

fn u16_at(b: &[u8], o: usize) -> Option<u16> {
    Some(u16::from_le_bytes(b.get(o..o + 2)?.try_into().ok()?))
}
fn u32_at(b: &[u8], o: usize) -> Option<u32> {
    Some(u32::from_le_bytes(b.get(o..o + 4)?.try_into().ok()?))
}
fn i64_at(b: &[u8], o: usize) -> Option<i64> {
    Some(i64::from_le_bytes(b.get(o..o + 8)?.try_into().ok()?))
}
fn f32_at(b: &[u8], o: usize) -> Option<f32> {
    Some(f32::from_le_bytes(b.get(o..o + 4)?.try_into().ok()?))
}

/// Row length for a feature count.
pub const fn row_len(feature_count: usize) -> usize {
    ROW_FIXED_LEN + 4 * feature_count
}

/// Reads a corpus buffer. Any structural problem makes the whole buffer unreadable; bad
/// values inside a row (NaN, out of domain) are not checked here, the pipeline counts them.
pub fn parse(bytes: &[u8]) -> Result<Corpus, CorpusError> {
    const SHORT: CorpusError = "corpus shorter than its header";
    if bytes.len() < CORPUS_HEADER_LEN {
        return Err(SHORT);
    }
    if bytes.get(header::MAGIC..header::MAGIC + 8) != Some(&CORPUS_MAGIC[..]) {
        return Err("bad corpus magic");
    }
    if u16_at(bytes, header::FORMAT_VERSION) != Some(CORPUS_FORMAT_VERSION) {
        return Err("unknown corpus format version");
    }
    if u16_at(bytes, header::HEADER_LEN).map(usize::from) != Some(CORPUS_HEADER_LEN) {
        return Err("corpus header length is not 64");
    }
    if u16_at(bytes, header::FEATURE_SCHEMA_VERSION) != Some(FEATURE_SCHEMA_VERSION) {
        return Err("unknown feature schema version");
    }
    let schema = match bytes[header::SCHEMA_CODE] {
        schema_code::SMB_CORE_V1 => KnownSchema::SmbCoreV1,
        schema_code::AIMI_UAM_V1 => KnownSchema::AimiUamV1,
        _ => return Err("unknown feature schema code"),
    };
    let head_mode = HeadMode::from_code(bytes[header::HEAD_MODE]).ok_or("unknown head mode")?;
    let feature_count = usize::from(u16_at(bytes, header::FEATURE_COUNT).ok_or(SHORT)?);
    if feature_count != schema.features().len() {
        return Err("feature count is not the one of the schema");
    }
    let row_length = usize::from(u16_at(bytes, header::ROW_LEN).ok_or(SHORT)?);
    if row_length != row_len(feature_count) {
        return Err("row length does not match the feature count");
    }
    let row_count = u32_at(bytes, header::ROW_COUNT).ok_or(SHORT)? as usize;
    let expected_len = row_count
        .checked_mul(row_length)
        .and_then(|n| n.checked_add(CORPUS_HEADER_LEN))
        .ok_or("corpus size overflows")?;
    if bytes.len() != expected_len {
        return Err("corpus length does not match the row count");
    }
    let mut host_id = [0u8; HOST_ID_LEN];
    host_id.copy_from_slice(&bytes[header::HOST_ID..header::HOST_ID + HOST_ID_LEN]);
    let n = host_id.iter().position(|&b| b == 0).unwrap_or(HOST_ID_LEN);
    let (text, padding) = host_id.split_at(n);
    if text.is_empty() || !text.iter().all(|&b| (0x21..=0x7E).contains(&b)) || padding.iter().any(|&b| b != 0) {
        return Err("bad host id");
    }
    let rows_in_table = u32_at(bytes, header::ROWS_IN_TABLE).ok_or(SHORT)?;

    let mut rows = Vec::with_capacity(row_count);
    for r in 0..row_count {
        let o = CORPUS_HEADER_LEN + r * row_length;
        let rd_f32 = |off: usize| f32_at(bytes, o + off).ok_or(SHORT);
        let f = 16 + 4 * feature_count;
        let mut features = Vec::with_capacity(feature_count);
        for i in 0..feature_count {
            features.push(rd_f32(16 + 4 * i)?);
        }
        let provenance = Provenance::from_code(bytes[o + f + 22]).ok_or("unknown provenance")?;
        rows.push(Row {
            ts_ms: i64_at(bytes, o).ok_or(SHORT)?,
            row_id: i64_at(bytes, o + 8).ok_or(SHORT)?,
            features,
            label: rd_f32(f)?,
            baseline: rd_f32(f + 4)?,
            presence: u32_at(bytes, o + f + 8).ok_or(SHORT)?,
            regime_id: u32_at(bytes, o + f + 12).ok_or(SHORT)?,
            markers: u32_at(bytes, o + f + 16).ok_or(SHORT)?,
            baseline_formula_version: u16_at(bytes, o + f + 20).ok_or(SHORT)?,
            provenance,
        });
    }
    Ok(Corpus { schema, head_mode, host_id, rows_in_table, rows })
}

/// Writes a corpus buffer: the reference for the Kotlin writer, and test support.
pub fn encode(corpus: &Corpus) -> Vec<u8> {
    let n = corpus.schema.features().len();
    let mut out = Vec::with_capacity(CORPUS_HEADER_LEN + corpus.rows.len() * row_len(n));
    out.extend_from_slice(&CORPUS_MAGIC);
    out.extend_from_slice(&CORPUS_FORMAT_VERSION.to_le_bytes());
    out.extend_from_slice(&(CORPUS_HEADER_LEN as u16).to_le_bytes());
    out.extend_from_slice(&FEATURE_SCHEMA_VERSION.to_le_bytes());
    out.push(match corpus.schema {
        KnownSchema::SmbCoreV1 => schema_code::SMB_CORE_V1,
        KnownSchema::AimiUamV1 => schema_code::AIMI_UAM_V1,
    });
    out.push(corpus.head_mode.code());
    out.extend_from_slice(&(n as u16).to_le_bytes());
    out.extend_from_slice(&(row_len(n) as u16).to_le_bytes());
    out.extend_from_slice(&(corpus.rows.len() as u32).to_le_bytes());
    out.extend_from_slice(&corpus.host_id);
    out.extend_from_slice(&corpus.rows_in_table.to_le_bytes());
    out.resize(CORPUS_HEADER_LEN, 0);
    for r in &corpus.rows {
        out.extend_from_slice(&r.ts_ms.to_le_bytes());
        out.extend_from_slice(&r.row_id.to_le_bytes());
        for i in 0..n {
            let v = r.features.get(i).copied().unwrap_or(f32::NAN);
            out.extend_from_slice(&v.to_le_bytes());
        }
        out.extend_from_slice(&r.label.to_le_bytes());
        out.extend_from_slice(&r.baseline.to_le_bytes());
        out.extend_from_slice(&r.presence.to_le_bytes());
        out.extend_from_slice(&r.regime_id.to_le_bytes());
        out.extend_from_slice(&r.markers.to_le_bytes());
        out.extend_from_slice(&r.baseline_formula_version.to_le_bytes());
        out.push(r.provenance as u8);
        out.push(0);
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use aimi_ml_core::writer::encode_host_id;

    fn sample() -> Corpus {
        Corpus {
            schema: KnownSchema::SmbCoreV1,
            head_mode: HeadMode::Residual,
            host_id: encode_host_id("OPENAPS_SMB").unwrap(),
            rows_in_table: 9,
            rows: (0..3)
                .map(|i| Row {
                    ts_ms: 1_000 + i,
                    row_id: 10 + i,
                    features: (0..20).map(|f| f as f32 + i as f32).collect(),
                    label: 0.25,
                    baseline: -0.5,
                    presence: presence::LABEL | presence::BASELINE | presence::REQUIRED_FEATURES,
                    regime_id: 3,
                    markers: marker::SHADOW,
                    baseline_formula_version: 2,
                    provenance: Provenance::ReconstructedBdd,
                })
                .collect(),
        }
    }

    #[test]
    fn round_trip_and_layout() {
        let c = sample();
        let bytes = encode(&c);
        assert_eq!(bytes.len(), 64 + 3 * (40 + 80));
        assert_eq!(parse(&bytes).unwrap(), c);
        // Row 0: label right after the 20 features.
        let label_offset = 64 + 16 + 80;
        assert_eq!(&bytes[label_offset..label_offset + 4], &0.25f32.to_le_bytes());
    }

    #[test]
    fn structural_errors() {
        let good = encode(&sample());
        assert!(parse(&good[..63]).is_err());
        assert!(parse(&good[..good.len() - 1]).is_err());
        let mut b = good.clone();
        b.push(0);
        assert!(parse(&b).is_err());
        for (offset, value) in [(0usize, b'X'), (header::SCHEMA_CODE, 9), (header::HEAD_MODE, 2), (header::FEATURE_COUNT, 28)] {
            let mut b = good.clone();
            b[offset] = value;
            assert!(parse(&b).is_err(), "offset {offset}");
        }
        let mut b = good.clone();
        b[header::HOST_ID..header::HOST_ID + 16].fill(0);
        assert_eq!(parse(&b), Err("bad host id"));
        let mut b = good;
        let provenance_offset = 64 + 16 + 80 + 22;
        b[provenance_offset] = 7;
        assert_eq!(parse(&b), Err("unknown provenance"));
    }
}
