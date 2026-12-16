//! A single image offer carries only the reviewed opaque pixels.
use ironrdp::{
    cliprdr::pdu::{ClipboardPdu, FormatDataResponse},
    core::{Encode, EncodeResult, WriteCursor},
    pdu::{PduError, PduErrorKind, PduResult, rdp::session_info::InfoData},
    svc::{ChannelFlags, SvcEncode, SvcMessage},
};
use zeroize::Zeroizing;

const EDGE: u16 = 1024;
const PIXELS: usize = 320_000;
const MESSAGE: usize = 1024 * 1024;
const HEADER: usize = 40;

pub(crate) fn encode_clipboard_dib(w: u16, h: u16, bgra: &[u8]) -> Option<Zeroizing<Vec<u8>>> {
    if !(1..=EDGE).contains(&w) || !(1..=EDGE).contains(&h) {
        return None;
    }
    let (w, h) = (usize::from(w), usize::from(h));
    let pixels = w.checked_mul(h)?;
    if pixels > PIXELS || bgra.len() != pixels.checked_mul(4)? {
        return None;
    }
    let row = w.checked_mul(3)?;
    let stride = row.checked_add(3)? & !3;
    let image = stride.checked_mul(h)?;
    let len = HEADER.checked_add(image)?;
    if len.checked_add(8)? > MESSAGE {
        return None;
    }

    let mut bytes = Zeroizing::new(Vec::new());
    bytes.try_reserve_exact(len).ok()?;
    bytes.resize(len, 0);
    bytes[..4].copy_from_slice(&40_u32.to_le_bytes());
    bytes[4..8].copy_from_slice(&i32::try_from(w).ok()?.to_le_bytes());
    bytes[8..12].copy_from_slice(&i32::try_from(h).ok()?.to_le_bytes()); // Bottom-up.
    bytes[12..14].copy_from_slice(&1_u16.to_le_bytes());
    bytes[14..16].copy_from_slice(&24_u16.to_le_bytes());
    bytes[20..24].copy_from_slice(&u32::try_from(image).ok()?.to_le_bytes());
    for (dst, src) in bytes[HEADER..]
        .chunks_exact_mut(stride)
        .zip(bgra.chunks_exact(w * 4).rev())
    {
        for (pixel, colour) in dst[..row]
            .as_chunks_mut::<3>()
            .0
            .iter_mut()
            .zip(src.as_chunks::<4>().0)
        {
            if colour[3] != 255 {
                return None; // Never reinterpret unreviewed alpha or hidden RGB.
            }
            pixel.copy_from_slice(&colour[..3]);
        }
    }
    Some(bytes)
}

// Borrow from our zeroizing buffer while the pinned SVC encoder writes it.
// IronRDP's internal transient encode/chunk allocations are not ours to erase.
struct Response(Zeroizing<Vec<u8>>);

impl Encode for Response {
    fn encode(&self, dst: &mut WriteCursor<'_>) -> EncodeResult<()> {
        ClipboardPdu::FormatDataResponse(FormatDataResponse::new_data(self.0.as_slice()))
            .encode(dst)
    }
    fn name(&self) -> &'static str {
        "CLIPRDR_FORMAT_DATA_RESPONSE"
    }
    fn size(&self) -> usize {
        8 + self.0.len()
    }
}

impl SvcEncode for Response {}

pub(super) fn response(dib: Zeroizing<Vec<u8>>) -> SvcMessage {
    SvcMessage::from(Response(dib)).with_flags(ChannelFlags::SHOW_PROTOCOL)
}

// A format data request is exactly a 12-byte PDU. Its typed payload
// discards header flags, so verify the two offer control messages here.
pub(super) fn validate_control(payload: &[u8]) -> PduResult<()> {
    let exact = match payload.first_chunk::<2>() {
        Some([3, 0]) => matches!(payload, [3, 0, 1 | 2, 0, 0, 0, 0, 0]),
        Some([4, 0]) => matches!(payload, [4, 0, 0, 0, 4, 0, 0, 0, _, _, _, _]),
        _ => true,
    };
    if exact {
        Ok(())
    } else {
        Err(PduError::new(
            "CLIPRDR image offer",
            PduErrorKind::Other {
                description: "invalid format-list acknowledgement or format request",
            },
        ))
    }
}

pub(in crate::rdp) struct AccountProof {
    reviewed: String,
    share_id: u32,
    session: AccountState,
}

enum AccountState {
    Waiting,
    Verified(u32),
    Retired,
}

impl AccountProof {
    pub(in crate::rdp) fn new(reviewed: String, share_id: u32) -> Self {
        Self {
            reviewed,
            share_id,
            session: AccountState::Waiting,
        }
    }

    pub(in crate::rdp) fn verified(&self) -> Option<u32> {
        if let AccountState::Verified(id) = self.session {
            Some(id)
        } else {
            None
        }
    }

    pub(in crate::rdp) fn observe(&mut self, share_id: u32, info: &InfoData) {
        if self.share_id != share_id {
            self.session = AccountState::Retired;
            return;
        }
        let logon = match info {
            InfoData::LogonInfoV1(v) => &v.logon_info,
            InfoData::LogonInfoV2(v) => &v.logon_info,
            InfoData::PlainNotify => {
                // A nameless initial logon is not evidence. A later one
                // cannot extend previously reviewed desktop authority.
                if self.verified().is_some() {
                    self.session = AccountState::Retired;
                }
                return;
            }
            InfoData::LogonExtended(v) => {
                if v.errors_info.is_some() {
                    self.session = AccountState::Retired;
                }
                return;
            }
        };
        if !same_account(&self.reviewed, &logon.user_name, &logon.domain_name) {
            self.session = AccountState::Retired;
        } else {
            self.session = match self.session {
                AccountState::Waiting => AccountState::Verified(logon.session_id),
                AccountState::Verified(id) if id == logon.session_id => AccountState::Verified(id),
                _ => AccountState::Retired,
            };
        }
    }
}

fn same_account(reviewed: &str, user: &str, domain: &str) -> bool {
    if let Some((d, u)) = reviewed.split_once('\\') {
        d.eq_ignore_ascii_case(domain) && u.eq_ignore_ascii_case(user)
    } else if let Some((u, d)) = reviewed.split_once('@') {
        domain.is_empty() && reviewed.eq_ignore_ascii_case(user)
            || d.eq_ignore_ascii_case(domain) && u.eq_ignore_ascii_case(user)
    } else {
        // A local account and a domain account with the same short name
        // are not interchangeable. Require a qualified login for named domains.
        domain.is_empty() && reviewed.eq_ignore_ascii_case(user)
    }
}
