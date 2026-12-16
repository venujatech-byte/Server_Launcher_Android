use super::*;

fn io(file_id: u32, major_function: MajorFunction) -> DeviceIoRequest {
    DeviceIoRequest {
        device_id: DRIVE,
        file_id,
        completion_id: 42,
        major_function,
        minor_function: 0.into(),
    }
}

fn open(path: &str) -> DeviceCreateRequest {
    DeviceCreateRequest {
        device_io_request: io(0, MajorFunction::Create),
        desired_access: DesiredAccess::GENERIC_READ,
        allocation_size: 0,
        file_attributes: FileAttributes::empty(),
        shared_access: SharedAccess::empty(),
        create_disposition: CreateDisposition::FILE_OPEN,
        create_options: CreateOptions::empty(),
        path: path.into(),
    }
}

fn read(id: u32, offset: u64, length: u32) -> DeviceReadRequest {
    DeviceReadRequest {
        device_io_request: io(id, MajorFunction::Read),
        offset,
        length,
    }
}

fn approved() -> Share {
    let mut share = Share::new(Zeroizing::new(b"synthetic private snapshot".to_vec()));
    let mut channel = Rdpdr::new(Box::new(ironrdp::rdpdr::NoopRdpdrBackend), "test".into());
    share.handle_user_logged_on(&mut channel).unwrap();
    share
}

#[test]
fn deny_prelogin_reset_rejected_device_and_stale_handles() {
    let mut s = Share::new(Zeroizing::new(vec![1, 2, 3]));
    assert_eq!(s.open(&open(NAME)), Err(NtStatus::ACCESS_DENIED));
    let mut s = approved();
    let first = s.open(&open(NAME)).unwrap();
    assert_eq!(s.read(&read(first, 0, 9)).read_data, b"synthetic");
    s.reset().unwrap();
    assert!(s.open(&open(NAME)).is_err());
    assert!(s.read(&read(first, 0, 9)).read_data.is_empty());
    s.logged_on = true;
    let second = s.open(&open(NAME)).unwrap();
    assert_ne!(first, second);
    assert!(s.read(&read(first, 0, 9)).read_data.is_empty());
    s.handle_server_device_announce_response(ServerDeviceAnnounceResponse {
        device_id: DRIVE,
        result_code: NtStatus::UNSUCCESSFUL,
    })
    .unwrap();
    assert!(s.read(&read(second, 0, 9)).read_data.is_empty());
    assert!(s.open(&open(NAME)).is_err());
    assert!(!format!("{s:?}").contains("synthetic"));
}

#[test]
fn one_object_only_no_implicit_paths_streams_or_mutations() {
    let mut s = approved();
    for path in [
        "../Shared.bin",
        "\\..\\Shared.bin",
        "\\Shared.bin:Zone.Identifier",
        "/Shared.bin",
        "\\Shared.bin\0",
        "\\private",
        "\\\\Shared.bin",
        "\\A\\Shared.bin",
    ] {
        assert!(s.open(&open(path)).is_err());
    }
    let mut req = open(NAME);
    req.device_io_request.device_id += 1;
    assert!(s.open(&req).is_err());
    for access in [
        DesiredAccess::GENERIC_WRITE,
        DesiredAccess::DELETE,
        DesiredAccess::GENERIC_ALL,
        DesiredAccess::WRITE_DAC,
        DesiredAccess::FILE_WRITE_DATA_OR_FILE_ADD_FILE,
    ] {
        let mut req = open(NAME);
        req.desired_access |= access;
        assert!(s.open(&req).is_err());
    }
    let mut req = open(NAME);
    req.create_disposition = CreateDisposition::FILE_OPEN_IF;
    assert!(s.open(&req).is_err());
    let mut req = open(NAME);
    req.create_options = CreateOptions::FILE_DELETE_ON_CLOSE;
    assert!(s.open(&req).is_err());
    let id = s.open(&open("\\SHARED.BIN")).unwrap();
    let req = DeviceWriteRequest {
        device_io_request: io(id, MajorFunction::Write),
        offset: 0,
        write_data: b"rewrite".to_vec(),
    };
    let response = s
        .reply(ServerDriveIoRequest::DeviceWriteRequest(req))
        .unwrap();
    let RdpdrPdu::DeviceWriteResponse(reply) = response else {
        panic!()
    };
    assert_eq!(
        reply.device_io_reply.io_status,
        NtStatus::MEDIA_WRITE_PROTECTED
    );
    assert_eq!(reply.length, 0);
    assert_eq!(s.read(&read(id, 0, 9)).read_data, b"synthetic");
}

#[test]
fn directory_has_one_entry_and_no_device_identity_or_phone_paths() {
    let mut s = approved();
    let id = s.open(&open("\\")).unwrap();
    let req = ServerDriveQueryDirectoryRequest {
        device_io_request: io(id, MajorFunction::DirectoryControl),
        file_info_class_lvl: FileInformationClassLevel::FILE_NAMES_INFORMATION,
        initial_query: 1,
        path: "\\*".into(),
    };
    let Some(FileInformationClass::Names(info)) = s.list(req.clone()).buffer else {
        panic!()
    };
    assert_eq!(info.file_name, NAME);
    let next = s.list(ServerDriveQueryDirectoryRequest {
        initial_query: 0,
        ..req
    });
    assert_eq!(next.device_io_reply.io_status, NtStatus::NO_MORE_FILES);
    assert!(next.buffer.is_none());
    let attrs = s.volume(ServerDriveQueryVolumeInformationRequest {
        device_io_request: io(id, MajorFunction::QueryVolumeInformation),
        fs_info_class_lvl: FileSystemInformationClassLevel::FILE_FS_ATTRIBUTE_INFORMATION,
    });
    let Some(FileSystemInformationClass::FileFsAttributeInformation(info)) = attrs.buffer else {
        panic!()
    };
    assert!(
        info.file_system_attributes
            .contains(FileSystemAttributes::FILE_READ_ONLY_VOLUME)
    );
    assert!(s.read(&read(id, 0, 8)).read_data.is_empty());
}

#[test]
fn bounded_handles_reads_eof_and_close_preserve_exact_file() {
    let mut s = approved();
    let id = s.open(&open(NAME)).unwrap();
    for _ in 1..MAX_HANDLES {
        s.open(&open(NAME)).unwrap();
    }
    assert!(s.open(&open(NAME)).is_err());
    assert_eq!(s.read(&read(id, 10, 7)).read_data, b"private");
    assert!(s.read(&read(id, u64::MAX, u32::MAX)).read_data.is_empty());
    assert!(s.read(&read(id, u64::MAX, 4)).read_data.is_empty());
    assert_eq!(
        s.read(&read(id, 0, u32::MAX)).device_io_reply.io_status,
        NtStatus::INVALID_PARAMETER
    );
    let mut other = read(id, 0, 3);
    other.device_io_request.device_id += 1;
    assert!(s.read(&other).read_data.is_empty());
    s.reply(ServerDriveIoRequest::DeviceCloseRequest(
        DeviceCloseRequest {
            device_io_request: io(id, MajorFunction::Close),
        },
    ))
    .unwrap();
    assert!(s.read(&read(id, 0, 1)).read_data.is_empty());
    assert_ne!(s.open(&open(NAME)).unwrap(), id);
}
