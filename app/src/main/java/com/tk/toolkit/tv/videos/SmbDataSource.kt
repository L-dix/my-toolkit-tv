package com.tk.toolkit.tv.videos

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.hierynomus.smbj.share.File
import java.io.IOException

/**
 * Reads a video from the PC's shared folder for the player. Reads go to the PC in large blocks
 * (1 to 4 MB): the player asks for small pieces, and one network round trip per piece would
 * starve it over Wi-Fi.
 */
class SmbDataSource(private val server: SmbServer) : BaseDataSource(/* isNetwork = */ true) {

    private var file: File? = null
    private var uri: Uri? = null
    private var position = 0L
    private var bytesRemaining = 0L
    private var buffer = ByteArray(0)
    private var bufferStart = 0L
    private var bufferLength = 0
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val path = Smb.pathOf(server, dataSpec.uri)
            ?: throw DataSourceException(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)
        val opening = try {
            Smb.open(server, path)
        } catch (e: Exception) {
            throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        }
        file = opening
        val size = opening.fileInformation.standardInformation.endOfFile
        if (dataSpec.position > size) {
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        }
        position = dataSpec.position
        bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else size - position
        val blockSize = Smb.readSize()
        if (buffer.size != blockSize) buffer = ByteArray(blockSize)
        bufferLength = 0
        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(target: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        if (position < bufferStart || position >= bufferStart + bufferLength) fill()
        if (bufferLength <= 0) return C.RESULT_END_OF_INPUT
        val available = bufferStart + bufferLength - position
        val count = minOf(length.toLong(), available, bytesRemaining).toInt()
        System.arraycopy(buffer, (position - bufferStart).toInt(), target, offset, count)
        position += count
        bytesRemaining -= count
        bytesTransferred(count)
        return count
    }

    private fun fill() {
        val current = file ?: throw IOException("fichier fermé")
        bufferStart = position
        bufferLength = try {
            current.read(buffer, position, 0, buffer.size)
        } catch (e: Exception) {
            throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        }
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        runCatching { file?.close() }
        file = null
        bufferLength = 0
        if (opened) {
            opened = false
            transferEnded()
        }
    }
}

/** The player's data source: the PC's shared folder for smb:// addresses, else Media3's own. */
class VideoDataSource(
    private val smb: SmbDataSource?,
    private val other: DataSource,
) : DataSource {

    private var current: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        smb?.addTransferListener(transferListener)
        other.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val source = if (dataSpec.uri.scheme == Smb.SCHEME) {
            smb ?: throw DataSourceException(PlaybackException.ERROR_CODE_IO_NO_PERMISSION)
        } else {
            other
        }
        current = source
        return source.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        current?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT

    override fun getUri(): Uri? = current?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = current?.responseHeaders.orEmpty()

    override fun close() {
        current?.close()
        current = null
    }
}
