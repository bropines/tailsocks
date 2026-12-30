package appctr

import (
	"os"

	"golang.org/x/sys/unix"
)

// Android holds its descriptor throughout the call. Only duplicate whole,
// seekable files, never interpret a provider's display name as a path.
func transferFile(fd, size int64) (*os.File, error) {
	if fd < 0 || fd > 1<<31-1 || size < 0 {
		return nil, errShareFile
	}
	dup, err := unix.FcntlInt(uintptr(fd), unix.F_DUPFD_CLOEXEC, 0)
	if err != nil {
		return nil, errShareFile
	}
	f := os.NewFile(uintptr(dup), "android-transfer")
	info, err := f.Stat()
	if err != nil || !info.Mode().IsRegular() || info.Size() != size {
		f.Close()
		return nil, errShareFile
	}
	return f, nil
}
