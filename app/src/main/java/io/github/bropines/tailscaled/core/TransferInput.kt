package io.github.bropines.tailscaled.core

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import java.io.FilterInputStream
import java.io.InputStream

// A provider may expose just one asset inside a larger file. Passing its raw
// descriptor to Go would disclose other assets. Only borrow a complete file.
internal fun wholeTransferFile(offset: Long, length: Long, size: Long): Boolean =
    offset == 0L && size >= 0 && (length == size || length == -1L)

internal class TransferInput private constructor(
    input: InputStream,
    private val source: ParcelFileDescriptor,
    val directSize: Long?,
) : FilterInputStream(input) {
    private var closed = false

    // Taildrop can cancel and close the input from another thread.
    @Synchronized fun borrow(): ParcelFileDescriptor {
        check(!closed && directSize != null)
        return ParcelFileDescriptor.dup(source.fileDescriptor)
    }

    override fun close() {
        synchronized(this) {
            if (closed) return
            closed = true
        }
        super.close()
    }

    companion object {
        fun open(resolver: ContentResolver, uri: Uri): TransferInput? {
            val asset = resolver.openAssetFileDescriptor(uri, "r") ?: return null
            try {
                val fd = asset.fileDescriptor
                val size = runCatching {
                    val stat = Os.fstat(fd)
                    check(OsConstants.S_ISREG(stat.st_mode))
                    check(wholeTransferFile(asset.startOffset, asset.declaredLength, stat.st_size))
                    check(Os.lseek(fd, 0, OsConstants.SEEK_CUR) == 0L)
                    stat.st_size
                }.getOrNull()
                return TransferInput(asset.createInputStream(), asset.parcelFileDescriptor, size)
            } catch (e: Throwable) {
                asset.close()
                throw e
            }
        }
    }
}
