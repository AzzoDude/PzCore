//! LPAC sandbox launcher.
//!
//! The game is started inside a Least-Privilege AppContainer: a Job Object with
//! a single active process and kill-on-close, and a process token built from an
//! AppContainer profile with no capabilities and the All Application Packages
//! opt-out (the documented LPAC switch). Network access is absent because no
//! `internetClient` capability is granted.

use std::ffi::OsString;
use std::path::PathBuf;

/// What to run inside the sandbox.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SandboxCommand {
    pub executable: PathBuf,
    pub args: Vec<OsString>,
    pub working_dir: PathBuf,
}

impl SandboxCommand {
    pub fn new(executable: impl Into<PathBuf>, working_dir: impl Into<PathBuf>) -> Self {
        Self {
            executable: executable.into(),
            args: Vec::new(),
            working_dir: working_dir.into(),
        }
    }

    pub fn arg(mut self, arg: impl Into<OsString>) -> Self {
        self.args.push(arg.into());
        self
    }
}

#[cfg(windows)]
mod platform {
    use super::SandboxCommand;
    use std::ffi::{OsStr, OsString};
    use std::io;
    use std::mem::size_of;
    use std::os::windows::ffi::OsStrExt;
    use std::path::Path;
    use windows::core::{PCWSTR, PWSTR};
    use windows::Win32::Foundation::CloseHandle;
    use windows::Win32::Security::Isolation::{
        CreateAppContainerProfile, DeriveAppContainerSidFromAppContainerName,
    };
    use windows::Win32::Security::{FreeSid, PSID, SECURITY_CAPABILITIES};
    use windows::Win32::System::JobObjects::{
        AssignProcessToJobObject, CreateJobObjectW, JobObjectExtendedLimitInformation,
        JOBOBJECT_EXTENDED_LIMIT_INFORMATION, JOB_OBJECT_LIMIT_ACTIVE_PROCESS,
        JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE, SetInformationJobObject,
    };
    use windows::Win32::System::Threading::{
        CreateProcessW, DeleteProcThreadAttributeList, GetExitCodeProcess,
        InitializeProcThreadAttributeList, ResumeThread, TerminateProcess,
        UpdateProcThreadAttribute, WaitForSingleObject, CREATE_SUSPENDED,
        EXTENDED_STARTUPINFO_PRESENT, INFINITE, LPPROC_THREAD_ATTRIBUTE_LIST,
        PROC_THREAD_ATTRIBUTE_ALL_APPLICATION_PACKAGES_POLICY,
        PROC_THREAD_ATTRIBUTE_SECURITY_CAPABILITIES, PROCESS_INFORMATION, STARTUPINFOEXW,
    };

    const PROCESS_CREATION_ALL_APPLICATION_PACKAGES_OPT_OUT: u32 = 0x1;
    const ATTRIBUTE_COUNT: u32 = 2;

    pub fn launch_in_lpac(name: &str, command: &SandboxCommand) -> io::Result<u32> {
        let name = wide_str(name);
        unsafe {
            let sid = container_sid(&name).map_err(|error| step("app container profile", error))?;
            let result = launch_with_sid(sid, command);
            FreeSid(sid);
            result
        }
    }

    unsafe fn container_sid(name: &[u16]) -> windows::core::Result<PSID> {
        let name = PCWSTR(name.as_ptr());
        match CreateAppContainerProfile(name, name, name, None) {
            Ok(sid) => Ok(sid),
            Err(created) => DeriveAppContainerSidFromAppContainerName(name).map_err(|_| created),
        }
    }

    unsafe fn launch_with_sid(sid: PSID, command: &SandboxCommand) -> io::Result<u32> {
        let capabilities = SECURITY_CAPABILITIES {
            AppContainerSid: sid,
            Capabilities: std::ptr::null_mut(),
            CapabilityCount: 0,
            Reserved: 0,
        };
        let policy = PROCESS_CREATION_ALL_APPLICATION_PACKAGES_OPT_OUT;

        let mut attribute_size = 0usize;
        let _ = InitializeProcThreadAttributeList(None, ATTRIBUTE_COUNT, None, &mut attribute_size);
        let mut attribute_buffer = vec![0u8; attribute_size];
        let attribute_list = LPPROC_THREAD_ATTRIBUTE_LIST(attribute_buffer.as_mut_ptr().cast());
        InitializeProcThreadAttributeList(Some(attribute_list), ATTRIBUTE_COUNT, None, &mut attribute_size)
            .map_err(|error| step("InitializeProcThreadAttributeList", error))?;
        let _attributes = AttributeList(attribute_list);
        UpdateProcThreadAttribute(
            attribute_list,
            0,
            PROC_THREAD_ATTRIBUTE_SECURITY_CAPABILITIES as usize,
            Some((&capabilities as *const SECURITY_CAPABILITIES).cast()),
            size_of::<SECURITY_CAPABILITIES>(),
            None,
            None,
        )
        .map_err(|error| step("UpdateProcThreadAttribute(capabilities)", error))?;
        UpdateProcThreadAttribute(
            attribute_list,
            0,
            PROC_THREAD_ATTRIBUTE_ALL_APPLICATION_PACKAGES_POLICY as usize,
            Some((&policy as *const u32).cast()),
            size_of::<u32>(),
            None,
            None,
        )
        .map_err(|error| step("UpdateProcThreadAttribute(packages policy)", error))?;

        let mut startup = STARTUPINFOEXW::default();
        startup.StartupInfo.cb = size_of::<STARTUPINFOEXW>() as u32;
        startup.lpAttributeList = attribute_list;

        let program = wide_os(command.executable.as_os_str());
        let mut command_line = command_line(&command.executable, &command.args);
        let working = wide_os(command.working_dir.as_os_str());
        let mut process = PROCESS_INFORMATION::default();
        CreateProcessW(
            PCWSTR(program.as_ptr()),
            Some(PWSTR(command_line.as_mut_ptr())),
            None,
            None,
            false,
            EXTENDED_STARTUPINFO_PRESENT | CREATE_SUSPENDED,
            None,
            PCWSTR(working.as_ptr()),
            &startup.StartupInfo,
            &mut process,
        )
        .map_err(|error| step("CreateProcessW", error))?;

        let job = match CreateJobObjectW(None, PCWSTR::null()) {
            Ok(job) => job,
            Err(error) => {
                let _ = TerminateProcess(process.hProcess, 1);
                let _ = CloseHandle(process.hThread);
                let _ = CloseHandle(process.hProcess);
                return Err(step("CreateJobObjectW", error));
            }
        };
        let mut limits = JOBOBJECT_EXTENDED_LIMIT_INFORMATION::default();
        limits.BasicLimitInformation.LimitFlags =
            JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE | JOB_OBJECT_LIMIT_ACTIVE_PROCESS;
        limits.BasicLimitInformation.ActiveProcessLimit = 1;
        let configured = SetInformationJobObject(
            job,
            JobObjectExtendedLimitInformation,
            &limits as *const _ as *const core::ffi::c_void,
            size_of::<JOBOBJECT_EXTENDED_LIMIT_INFORMATION>() as u32,
        )
        .and_then(|_| AssignProcessToJobObject(job, process.hProcess));

        if let Err(error) = configured {
            let _ = TerminateProcess(process.hProcess, 1);
            let _ = CloseHandle(process.hThread);
            let _ = CloseHandle(process.hProcess);
            let _ = CloseHandle(job);
            return Err(step("job object", error));
        }
        if ResumeThread(process.hThread) == u32::MAX {
            let error = io::Error::last_os_error();
            let _ = TerminateProcess(process.hProcess, 1);
            let _ = CloseHandle(process.hThread);
            let _ = CloseHandle(process.hProcess);
            let _ = CloseHandle(job);
            return Err(error);
        }

        WaitForSingleObject(process.hProcess, INFINITE);
        let mut exit_code = 0u32;
        let result = GetExitCodeProcess(process.hProcess, &mut exit_code)
            .map(|_| exit_code)
            .map_err(|error| step("GetExitCodeProcess", error));
        let _ = CloseHandle(process.hThread);
        let _ = CloseHandle(process.hProcess);
        let _ = CloseHandle(job);
        result
    }

    struct AttributeList(LPPROC_THREAD_ATTRIBUTE_LIST);

    impl Drop for AttributeList {
        fn drop(&mut self) {
            unsafe {
                DeleteProcThreadAttributeList(self.0);
            }
        }
    }

    fn wide_str(value: &str) -> Vec<u16> {
        OsStr::new(value).encode_wide().chain(Some(0)).collect()
    }

    fn wide_os(value: &OsStr) -> Vec<u16> {
        value.encode_wide().chain(Some(0)).collect()
    }

    fn command_line(program: &Path, args: &[OsString]) -> Vec<u16> {
        let mut line = Vec::new();
        quote(&mut line, program.as_os_str());
        for arg in args {
            line.push(b' ' as u16);
            quote(&mut line, arg);
        }
        line.push(0);
        line
    }

    fn quote(line: &mut Vec<u16>, value: &OsStr) {
        let text: Vec<u16> = value.encode_wide().collect();
        let needs_quotes = text.is_empty() || text.iter().any(|c| *c == b' ' as u16 || *c == b'\t' as u16);
        if !needs_quotes {
            line.extend_from_slice(&text);
            return;
        }
        line.push(b'"' as u16);
        let mut backslashes = 0usize;
        for c in text {
            if c == b'\\' as u16 {
                backslashes += 1;
            } else if c == b'"' as u16 {
                line.extend(std::iter::repeat(b'\\' as u16).take(backslashes * 2 + 1));
                line.push(c);
                backslashes = 0;
            } else {
                line.extend(std::iter::repeat(b'\\' as u16).take(backslashes));
                line.push(c);
                backslashes = 0;
            }
        }
        line.extend(std::iter::repeat(b'\\' as u16).take(backslashes * 2));
        line.push(b'"' as u16);
    }

    fn step(name: &str, error: windows::core::Error) -> io::Error {
        io::Error::other(format!("{name}: {error}"))
    }
}

#[cfg(windows)]
pub use platform::launch_in_lpac;

#[cfg(not(windows))]
pub fn launch_in_lpac(_name: &str, _command: &SandboxCommand) -> std::io::Result<u32> {
    Err(std::io::Error::new(
        std::io::ErrorKind::Unsupported,
        "LPAC sandboxing is only available on Windows",
    ))
}

#[cfg(all(test, windows))]
mod tests {
    use super::{launch_in_lpac, SandboxCommand};

    fn cmd() -> SandboxCommand {
        let system = std::env::var_os("SystemRoot").expect("SystemRoot");
        SandboxCommand::new(
            std::path::Path::new(&system).join("System32").join("cmd.exe"),
            std::env::temp_dir(),
        )
    }

    #[test]
    fn runs_inside_lpac_and_reports_exit_code() {
        let name = format!("pzcore-test-{}", std::process::id());
        let command = cmd().arg("/c").arg("exit 3");

        let code = launch_in_lpac(&name, &command).unwrap();

        assert_eq!(code, 3);
    }

    #[test]
    fn write_outside_grants_is_denied() {
        let name = format!("pzcore-test-write-{}", std::process::id());
        let marker = std::env::temp_dir().join(format!("pzcore-lpac-{}.txt", std::process::id()));
        let _ = std::fs::remove_file(&marker);
        let command = cmd().arg("/c").arg(format!("echo x > {}", marker.display()));

        launch_in_lpac(&name, &command).unwrap();

        assert!(!marker.exists(), "LPAC wrote outside its granted paths");
    }
}
