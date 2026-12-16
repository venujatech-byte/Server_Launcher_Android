//! Publish only synthetic attributes, one name and the size of this snapshot.
use super::*;
use FileInformationClass as Info;
use FileInformationClassLevel as Level;

impl Object {
    fn attributes(self) -> FileAttributes {
        match self {
            Self::Directory => FileAttributes::FILE_ATTRIBUTE_DIRECTORY,
            Self::File => FileAttributes::FILE_ATTRIBUTE_READONLY,
        }
    }
}

impl Share {
    fn info(&self, r: &ServerDriveQueryInformationRequest) -> Result<Info, NtStatus> {
        let kind = self
            .object(&r.device_io_request)
            .ok_or(NtStatus::INVALID_HANDLE)?;
        let length = if kind == Object::File {
            self.bytes.len() as i64
        } else {
            0
        };
        Ok(match r.file_info_class_lvl {
            Level::FILE_BASIC_INFORMATION => Info::Basic(FileBasicInformation {
                creation_time: 0,
                last_access_time: 0,
                last_write_time: 0,
                change_time: 0,
                file_attributes: kind.attributes(),
            }),
            Level::FILE_STANDARD_INFORMATION => Info::Standard(FileStandardInformation {
                allocation_size: length,
                end_of_file: length,
                number_of_links: 1,
                delete_pending: Boolean::False,
                directory: if kind == Object::Directory {
                    Boolean::True
                } else {
                    Boolean::False
                },
            }),
            Level::FILE_ATTRIBUTE_TAG_INFORMATION => {
                Info::AttributeTag(FileAttributeTagInformation {
                    file_attributes: kind.attributes(),
                    reparse_tag: 0,
                })
            }
            _ => return Err(NtStatus::NOT_SUPPORTED),
        })
    }

    pub(super) fn metadata(
        &self,
        r: ServerDriveQueryInformationRequest,
    ) -> ClientDriveQueryInformationResponse {
        let info = self.info(&r);
        ClientDriveQueryInformationResponse {
            device_io_response: DeviceIoResponse::new(
                r.device_io_request,
                info.as_ref().err().copied().unwrap_or(NtStatus::SUCCESS),
            ),
            buffer: info.ok(),
        }
    }

    fn entry(&self, r: &ServerDriveQueryDirectoryRequest) -> Result<Info, NtStatus> {
        if self.object(&r.device_io_request) != Some(Object::Directory) {
            return Err(NtStatus::INVALID_HANDLE);
        }
        let path = r.path.strip_prefix('\\').unwrap_or(&r.path);
        if r.initial_query != 1
            || !(matches!(path, "" | "*" | "*.*") || path.eq_ignore_ascii_case(NAME))
        {
            return Err(NtStatus::NO_MORE_FILES);
        }
        let a = Object::File.attributes();
        let size = self.bytes.len() as i64;
        Ok(match r.file_info_class_lvl {
            Level::FILE_BOTH_DIRECTORY_INFORMATION => Info::BothDirectory(
                FileBothDirectoryInformation::new(0, 0, 0, 0, size, a, NAME.into()),
            ),
            Level::FILE_DIRECTORY_INFORMATION => Info::Directory(FileDirectoryInformation::new(
                0,
                0,
                0,
                0,
                size,
                a,
                NAME.into(),
            )),
            Level::FILE_FULL_DIRECTORY_INFORMATION => Info::FullDirectory(
                FileFullDirectoryInformation::new(0, 0, 0, 0, size, a, NAME.into()),
            ),
            Level::FILE_NAMES_INFORMATION => Info::Names(FileNamesInformation::new(NAME.into())),
            _ => return Err(NtStatus::NOT_SUPPORTED),
        })
    }

    pub(super) fn list(
        &self,
        r: ServerDriveQueryDirectoryRequest,
    ) -> ClientDriveQueryDirectoryResponse {
        let entry = self.entry(&r);
        ClientDriveQueryDirectoryResponse {
            device_io_reply: DeviceIoResponse::new(
                r.device_io_request,
                entry.as_ref().err().copied().unwrap_or(NtStatus::SUCCESS),
            ),
            buffer: entry.ok(),
        }
    }

    pub(super) fn volume(
        &self,
        req: ServerDriveQueryVolumeInformationRequest,
    ) -> ClientDriveQueryVolumeInformationResponse {
        use FileSystemAttributes as A;
        use FileSystemInformationClass as Volume;
        use FileSystemInformationClassLevel as V;
        let header = req.device_io_request;
        if self.object(&header).is_none() {
            return ClientDriveQueryVolumeInformationResponse::new(
                header,
                NtStatus::INVALID_HANDLE,
                None,
            );
        }
        let units = self.bytes.len().div_ceil(4096) as i64;
        let info = match req.fs_info_class_lvl {
            V::FILE_FS_ATTRIBUTE_INFORMATION => {
                Volume::FileFsAttributeInformation(FileFsAttributeInformation {
                    file_system_attributes: A::FILE_READ_ONLY_VOLUME
                        | A::FILE_CASE_PRESERVED_NAMES
                        | A::FILE_UNICODE_ON_DISK,
                    max_component_name_len: 255,
                    file_system_name: "MEMFS".into(),
                })
            }
            V::FILE_FS_VOLUME_INFORMATION => {
                Volume::FileFsVolumeInformation(FileFsVolumeInformation {
                    volume_creation_time: 0,
                    volume_serial_number: 1,
                    supports_objects: Boolean::False,
                    volume_label: "SHARED".into(),
                })
            }
            V::FILE_FS_SIZE_INFORMATION => Volume::FileFsSizeInformation(FileFsSizeInformation {
                total_alloc_units: units,
                available_alloc_units: 0,
                sectors_per_alloc_unit: 8,
                bytes_per_sector: 512,
            }),
            V::FILE_FS_FULL_SIZE_INFORMATION => {
                Volume::FileFsFullSizeInformation(FileFsFullSizeInformation {
                    total_alloc_units: units,
                    actual_available_alloc_units: 0,
                    caller_available_alloc_units: 0,
                    sectors_per_alloc_unit: 8,
                    bytes_per_sector: 512,
                })
            }
            V::FILE_FS_DEVICE_INFORMATION => {
                Volume::FileFsDeviceInformation(FileFsDeviceInformation {
                    device_type: 7,
                    characteristics: Characteristics::FILE_READ_ONLY_DEVICE,
                })
            }
            _ => {
                return ClientDriveQueryVolumeInformationResponse::new(
                    header,
                    NtStatus::NOT_SUPPORTED,
                    None,
                );
            }
        };
        ClientDriveQueryVolumeInformationResponse::new(header, NtStatus::SUCCESS, Some(info))
    }
}
