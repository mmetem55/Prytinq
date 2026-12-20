use std::ffi::c_void;
use std::sync::Once;

use libc::{c_int, ssize_t};

const PIPE_BUF_SIZE: c_int = 1024 * 1024;
static IGNORE_SIGPIPE: Once = Once::new();

pub fn ignore_sigpipe() {
    IGNORE_SIGPIPE.call_once(|| unsafe {
        libc::signal(libc::SIGPIPE, libc::SIG_IGN);
    });
}

/// Owns a POSIX pipe with best-effort 1 MB buffer sizing and safe close semantics.
pub struct RasterPipe {
    read_fd: c_int,
    write_fd: c_int,
}

impl RasterPipe {
    pub fn create() -> Option<Self> {
        ignore_sigpipe();
        let mut fds = [0 as c_int; 2];
        if unsafe { libc::pipe(fds.as_mut_ptr()) } != 0 {
            return None;
        }
        #[cfg(any(target_os = "linux", target_os = "android"))]
        unsafe {
            // Best-effort upgrade from default 64 KB to 1 MB so rasterization doesn't stall.
            libc::fcntl(fds[1], libc::F_SETPIPE_SZ, PIPE_BUF_SIZE);
        }
        Some(Self {
            read_fd: fds[0],
            write_fd: fds[1],
        })
    }

    pub fn write_fd(&self) -> c_int {
        self.write_fd
    }

    pub fn take_read_fd(&mut self) -> c_int {
        let fd = self.read_fd;
        self.read_fd = -1;
        fd
    }

    pub fn write_all(&self, data: &[u8]) -> bool {
        if self.write_fd < 0 {
            return false;
        }
        let mut offset = 0usize;
        while offset < data.len() {
            let n: ssize_t = unsafe {
                libc::write(
                    self.write_fd,
                    data[offset..].as_ptr() as *const c_void,
                    data.len() - offset,
                )
            };
            if n < 0 {
                let err = unsafe { *libc::__errno() };
                if err == libc::EINTR {
                    continue;
                }
                return false;
            }
            offset += n as usize;
        }
        true
    }

    pub fn close_write(&mut self) {
        if self.write_fd >= 0 {
            unsafe { libc::close(self.write_fd) };
            self.write_fd = -1;
        }
    }

    pub fn close_read(&mut self) {
        if self.read_fd >= 0 {
            unsafe { libc::close(self.read_fd) };
            self.read_fd = -1;
        }
    }
}

impl Drop for RasterPipe {
    fn drop(&mut self) {
        self.close_write();
        self.close_read();
    }
}
