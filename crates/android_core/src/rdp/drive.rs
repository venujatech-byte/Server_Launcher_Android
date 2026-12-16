//! One immutable memory file. No Android path, descriptor, permission or filesystem call.
use ironrdp::{
    connector::ClientConnector,
    pdu::{PduResult, encode_err},
    rdpdr::{
        Rdpdr, RdpdrBackend,
        pdu::{
            RdpdrPdu,
            efs::*,
            esc::{ReturnCode, ScardCall, ScardIoCtlCode},
        },
    },
    rdpsnd::client::{NoopRdpsndBackend, Rdpsnd},
    svc::SvcMessage,
};
use std::fmt;
use zeroize::Zeroizing;

#[cfg(test)]
mod channel_test;
mod metadata;
#[cfg(test)]
mod tests;

const DRIVE: u32 = 1;
const NAME: &str = "Shared.bin";
const MAX_HANDLES: usize = 8;
const MAX_READ: usize = 64 * 1024;

pub(super) fn attach(connector: &mut ClientConnector, data: Zeroizing<Vec<u8>>, audio: bool) {
    // Windows expects RDPSND alongside RDPDR. Advertise no audio formats
    // unless the user separately enabled playback.
    connector
        .static_channels
        .set_max_message_size(super::SVC_LIMIT);
    if !audio {
        connector.attach_static_channel(Rdpsnd::new(Box::new(NoopRdpsndBackend)));
    }
    let channel = Rdpdr::new(Box::new(Share::new(data)), "ANDROID".into())
        .with_drives(Some(vec![(DRIVE, "SHARED".into())]));
    connector.attach_static_channel(channel);
}

#[derive(Clone, Copy, Eq, PartialEq, Debug)]
enum Object {
    Directory,
    File,
}

struct Share {
    bytes: Zeroizing<Vec<u8>>,
    handles: Vec<(u32, Object)>,
    serial: u32,
    logged_on: bool,
}

impl fmt::Debug for Share {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("Read-only session snapshot")
    }
}

impl Share {
    fn new(bytes: Zeroizing<Vec<u8>>) -> Self {
        Self {
            bytes,
            handles: Vec::new(),
            serial: 0,
            logged_on: false,
        }
    }

    fn object(&self, req: &DeviceIoRequest) -> Option<Object> {
        self.handles
            .iter()
            .find(|(id, _)| self.logged_on && req.device_id == DRIVE && *id == req.file_id)
            .map(|(_, kind)| *kind)
    }

    fn open(&mut self, request: &DeviceCreateRequest) -> Result<u32, NtStatus> {
        use CreateOptions as O;
        use DesiredAccess as A;
        let access = A::GENERIC_READ
            | A::SYNCHRONIZE
            | A::READ_CONTROL
            | A::FILE_READ_ATTRIBUTES
            | A::FILE_READ_DATA_OR_FILE_LIST_DIRECTORY
            | A::FILE_READ_EA;
        let options = O::FILE_DIRECTORY_FILE
            | O::FILE_NON_DIRECTORY_FILE
            | O::FILE_SYNCHRONOUS_IO_ALERT
            | O::FILE_SYNCHRONOUS_IO_NONALERT
            | O::FILE_SEQUENTIAL_ONLY
            | O::FILE_RANDOM_ACCESS
            | O::FILE_NO_INTERMEDIATE_BUFFERING
            | O::FILE_NO_EA_KNOWLEDGE;
        if !self.logged_on
            || request.device_io_request.device_id != DRIVE
            || request.create_disposition != CreateDisposition::FILE_OPEN
            || !access.contains(request.desired_access.clone())
            || !options.contains(request.create_options.clone())
        {
            return Err(NtStatus::ACCESS_DENIED);
        }
        let kind = match request.path.as_str() {
            "" | "\\" => Object::Directory,
            path if path.eq_ignore_ascii_case("\\Shared.bin")
                || path.eq_ignore_ascii_case(NAME) =>
            {
                Object::File
            }
            _ => return Err(NtStatus::NO_SUCH_FILE),
        };
        match kind {
            Object::Directory if request.create_options.contains(O::FILE_NON_DIRECTORY_FILE) => {
                return Err(NtStatus::FILE_IS_A_DIRECTORY);
            }
            Object::File if request.create_options.contains(O::FILE_DIRECTORY_FILE) => {
                return Err(NtStatus::NOT_A_DIRECTORY);
            }
            _ => {}
        }
        if self.handles.len() >= MAX_HANDLES {
            return Err(NtStatus::INSUFFICIENT_RESOURCES);
        }
        self.serial = self
            .serial
            .checked_add(1)
            .ok_or(NtStatus::INSUFFICIENT_RESOURCES)?;
        self.handles.push((self.serial, kind));
        Ok(self.serial)
    }

    fn read(&self, req: &DeviceReadRequest) -> DeviceReadResponse {
        let (status, read_data) = match self.object(&req.device_io_request) {
            Some(Object::File) if req.length as usize <= MAX_READ => {
                let start = req.offset.min(self.bytes.len() as u64) as usize;
                let end = (start + req.length as usize).min(self.bytes.len());
                (NtStatus::SUCCESS, self.bytes[start..end].to_vec())
            }
            Some(Object::File) => (NtStatus::INVALID_PARAMETER, Vec::new()),
            _ => (NtStatus::INVALID_HANDLE, Vec::new()),
        };
        DeviceReadResponse {
            device_io_reply: DeviceIoResponse::new(req.device_io_request.clone(), status),
            read_data,
        }
    }

    fn reply(&mut self, req: ServerDriveIoRequest) -> PduResult<RdpdrPdu> {
        use DeviceIoResponse as Reply;
        use ServerDriveIoRequest::*;
        let denied = NtStatus::MEDIA_WRITE_PROTECTED;
        let unsupported = NtStatus::NOT_SUPPORTED;
        Ok(match req {
            ServerCreateDriveRequest(r) => {
                let (status, file_id) = match self.open(&r) {
                    Ok(id) => (NtStatus::SUCCESS, id),
                    Err(status) => (status, 0),
                };
                DeviceCreateResponse {
                    device_io_reply: Reply::new(r.device_io_request, status),
                    file_id,
                    information: Information::empty(),
                }
                .into()
            }
            DeviceReadRequest(r) => self.read(&r).into(),
            DeviceCloseRequest(r) => {
                let id = r.device_io_request.file_id;
                let status = if self.object(&r.device_io_request).is_some() {
                    self.handles.retain(|(open, _)| *open != id);
                    NtStatus::SUCCESS
                } else {
                    NtStatus::INVALID_HANDLE
                };
                DeviceCloseResponse {
                    device_io_response: Reply::new(r.device_io_request, status),
                }
                .into()
            }
            ServerDriveQueryInformationRequest(r) => self.metadata(r).into(),
            ServerDriveQueryDirectoryRequest(r) => self.list(r).into(),
            ServerDriveQueryVolumeInformationRequest(r) => self.volume(r).into(),
            DeviceWriteRequest(r) => DeviceWriteResponse {
                device_io_reply: Reply::new(r.device_io_request, denied),
                length: 0,
            }
            .into(),
            ServerDriveSetInformationRequest(r) => {
                ClientDriveSetInformationResponse::new(&r, denied)
                    .map_err(|e| encode_err!(e))?
                    .into()
            }
            ServerDriveSetSecurityRequest(r) => ClientDriveSetSecurityResponse::new(&r, denied)
                .map_err(|e| encode_err!(e))?
                .into(),
            ServerDriveQuerySecurityRequest(r) => ClientDriveQuerySecurityResponse {
                device_io_response: Reply::new(r.device_io_request, unsupported),
                security_descriptor: None,
            }
            .into(),
            DeviceControlRequest(r) => DeviceControlResponse {
                device_io_reply: Reply::new(r.header, unsupported),
                output_buffer: None,
            }
            .into(),
            DeviceFlushBuffersRequest(r) => DeviceFlushBuffersResponse {
                device_io_response: Reply::new(r.device_io_request, unsupported),
            }
            .into(),
            ServerDriveLockControlRequest(r) => {
                ClientDriveLockControlResponse::new(r.device_io_request, unsupported).into()
            }
            ServerDriveNotifyChangeDirectoryRequest(r) => {
                ClientDriveNotifyChangeDirectoryResponse::new(
                    r.device_io_request,
                    unsupported,
                    Vec::new(),
                )
                .into()
            }
        })
    }
}

ironrdp::core::impl_as_any!(Share);
impl RdpdrBackend for Share {
    fn reset(&mut self) -> PduResult<()> {
        self.logged_on = false;
        self.handles.clear();
        Ok(())
    }
    // Deliberately no fallback for peers without a UserLoggedon event.
    fn handle_user_logged_on(&mut self, _: &mut Rdpdr) -> PduResult<Vec<SvcMessage>> {
        self.logged_on = true;
        Ok(Vec::new())
    }
    fn remove_drive(&mut self, _: u32) -> PduResult<Vec<SvcMessage>> {
        self.reset()?;
        Ok(Vec::new())
    }
    fn handle_server_device_announce_response(
        &mut self,
        reply: ServerDeviceAnnounceResponse,
    ) -> PduResult<()> {
        if reply.device_id != DRIVE || reply.result_code != NtStatus::SUCCESS {
            self.reset()?;
        }
        Ok(())
    }
    fn handle_scard_call(
        &mut self,
        req: DeviceControlRequest<ScardIoCtlCode>,
        call: ScardCall,
    ) -> PduResult<Vec<SvcMessage>> {
        Ok(vec![SvcMessage::from(RdpdrPdu::DeviceControlResponse(
            call.error_response(req, ReturnCode::NoService),
        ))])
    }
    fn handle_drive_io_request(&mut self, req: ServerDriveIoRequest) -> PduResult<Vec<SvcMessage>> {
        Ok(vec![SvcMessage::from(self.reply(req)?)])
    }
}
