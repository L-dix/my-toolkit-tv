package com.tk.toolkit.tv.videos

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mserref.NtStatus
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.protocol.transport.TransportException
import com.hierynomus.security.bc.BCSecurityProvider
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.common.SMBRuntimeException
import com.hierynomus.spnego.SpnegoException
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.connection.SMBSessionBuilder
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.smbj.share.File
import com.rapid7.client.dcerpc.mssrvs.ServerService
import com.rapid7.client.dcerpc.transport.SMBTransportFactories
import java.io.IOException
import java.net.ConnectException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.EnumSet
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** The PC let the guest in but left its first request unanswered (a signature it won't check). */
class GuestUnanswered : IOException("Le PC ne répond pas à la connexion invité")

/** One entry of a shared folder; [path] is relative to the share, with "/" separators. */
data class SmbEntry(val name: String, val path: String, val isFolder: Boolean, val size: Long)

/** A device answering on the Windows file sharing port, with its Windows name when it gives it. */
data class FoundPc(val address: String, val name: String?)

/**
 * Windows file sharing (SMB 2/3) with the one PC set in [VideoPrefs]. Everything here blocks:
 * call it off the main thread. One connection is kept open and shared by the folder list and
 * the player, and reopened when it drops (Wi-Fi, PC asleep).
 */
object Smb {

    private val client by lazy {
        SMBClient(
            SmbConfig.builder()
                // Android's own crypto has no MD4, which Windows logins (NTLM) need.
                .withSecurityProvider(BCSecurityProvider())
                .withMultiProtocolNegotiate(true)
                .withDfsEnabled(false)
                .withTimeout(20, TimeUnit.SECONDS)
                .withSoTimeout(30, TimeUnit.SECONDS)
                .build()
        )
    }

    private var connection: Connection? = null
    private var session: Session? = null
    private var sessionKey: String? = null
    private val shares = HashMap<String, DiskShare>()

    @Synchronized
    private fun session(host: String, user: String, password: String): Session {
        val key = "$user@$host#${password.hashCode()}"
        val current = session
        if (current != null && key == sessionKey && connection?.isConnected == true) return current
        reset()
        if (user.isBlank()) {
            guestSession(host)
        } else {
            val conn = client.connect(host)
            // "PC\name" or "DOMAIN\name"; a Microsoft account is just its e-mail address.
            val domain = user.substringBefore('\\', "")
            session = runCatching {
                conn.authenticate(AuthenticationContext(user.substringAfter('\\'), password.toCharArray(), domain))
            }.onFailure { runCatching { conn.close() } }.getOrThrow()
            connection = conn
            loginKind = "compte"
        }
        sessionKey = key
        return session!!
    }

    /** Which guest signing worked last on each PC, tried first next time. */
    private val guestSigningOf = HashMap<String, Int>()

    /**
     * Without an account, as VLC does: Windows' guest ("Guest", empty password). A PC that requires
     * signing (Windows 11 24H2 by default) shuts out guests that don't sign: the patched smbj then
     * signs with the empty password's key, as VLC does, else the next try goes on unsigned. A PC
     * may drop a request it can't check without answering, so each try opens IPC$ within a few
     * seconds before it is kept.
     */
    private fun guestSession(host: String) {
        val tries = (listOfNotNull(guestSigningOf[host]) + GUEST_SIGNINGS).distinct()
        var failure: Exception? = null
        for (signing in tries) {
            SMBSessionBuilder.guestSigning = signing
            val conn = try {
                client.connect(host)
            } catch (e: Exception) {
                throw failure?.also { it.addSuppressed(e) } ?: e
            }
            try {
                val opened = conn.authenticate(AuthenticationContext.guest())
                checkWithin(conn, opened)
                guestSigningOf[host] = signing
                connection = conn
                session = opened
                loginKind = "invité"
                return
            } catch (e: Exception) {
                runCatching { conn.close(true) }
                // The PC's own refusal says more than a request it left unanswered.
                val previous = failure
                if (previous == null) {
                    failure = e
                } else if (e.causes().any { it is SMBApiException }) {
                    e.addSuppressed(previous)
                    failure = e
                } else {
                    previous.addSuppressed(e)
                }
            }
        }
        throw failure!!
    }

    private fun checkWithin(conn: Connection, opened: Session) {
        val check = Executors.newSingleThreadExecutor()
        try {
            check.submit<Unit> { opened.connectShare("IPC$").close() }.get(CHECK_SECONDS, TimeUnit.SECONDS)
        } catch (e: java.util.concurrent.ExecutionException) {
            throw e.cause as? Exception ?: e
        } catch (e: java.util.concurrent.TimeoutException) {
            runCatching { conn.close(true) }
            throw GuestUnanswered()
        } finally {
            check.shutdownNow()
        }
    }

    @Synchronized
    private fun share(server: SmbServer): DiskShare {
        val opened = session(server.host, server.user, server.password)
        shares[server.share]?.takeIf { it.isConnected }?.let { return it }
        val share = opened.connectShare(server.share) as? DiskShare
            ?: throw IOException("« ${server.share} » n'est pas un dossier partagé")
        shares[server.share] = share
        return share
    }

    /** Drops the connection, so the next call opens a new one. */
    @Synchronized
    fun reset() {
        runCatching { connection?.close() }
        connection = null
        session = null
        sessionKey = null
        shares.clear()
    }

    /** Runs [block] once more on a fresh connection if the kept one turned out to be dead. */
    private fun <T> retrying(block: () -> T): T =
        try {
            block()
        } catch (e: Exception) {
            if (!isConnectionLost(e)) throw e
            reset()
            block()
        }

    private fun isConnectionLost(e: Throwable): Boolean =
        e.causes().any {
            it is TransportException || it is SocketTimeoutException ||
                (it is SMBApiException && it.status in EXPIRED)
        }

    /**
     * Folders shared by the PC, without Windows' hidden ones (C$, ADMIN$, IPC$). Windows often
     * won't list them to a session without an account: then the usual names are tried one by one.
     */
    fun listShares(host: String, user: String, password: String): List<String> = retrying {
        val opened = session(host, user, password)
        val listed = runCatching {
            val service = ServerService(SMBTransportFactories.SRVSVC.getTransport(opened))
            runCatching { service.shares1.filter { (it.type and 0xF) !in NOT_FOLDERS }.map { it.netName } }
                .getOrElse { service.shares0.map { it.netName } }
        }.getOrDefault(emptyList()).filter { !it.endsWith("$") }
        listed.ifEmpty { USUAL_SHARE_NAMES.filter { canOpen(opened, it) } }
            .distinctBy { it.lowercase() }
            .sortedWith(String.CASE_INSENSITIVE_ORDER)
    }

    private fun canOpen(session: Session, share: String): Boolean =
        runCatching { session.connectShare(share).use { it is DiskShare } }.getOrDefault(false)

    /** How the last connection logged in: "compte" or "invité". */
    @Volatile
    var loginKind = ""
        private set

    /** Subfolders and videos of [folder] ("" = the share's root): folders first, then by name. */
    fun listVideos(server: SmbServer, folder: String): List<SmbEntry> =
        list(server, folder).filter { it.isFolder || isVideo(it.name) }

    /** Everything visible in [folder], hidden and system files aside. */
    fun list(server: SmbServer, folder: String): List<SmbEntry> = retrying {
        share(server).list(folder.toSmbPath())
            .filter { it.fileName != "." && it.fileName != ".." }
            .filter { (it.fileAttributes and (FileAttributes.FILE_ATTRIBUTE_HIDDEN.value or FileAttributes.FILE_ATTRIBUTE_SYSTEM.value)) == 0L }
            .map {
                SmbEntry(
                    name = it.fileName,
                    path = if (folder.isEmpty()) it.fileName else "$folder/${it.fileName}",
                    isFolder = (it.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L,
                    size = it.endOfFile,
                )
            }
            .sortedWith(compareBy<SmbEntry> { !it.isFolder }.thenBy(NaturalOrder) { it.name })
    }

    /** Opens [path] for reading; close the file when done. */
    fun open(server: SmbServer, path: String): File = retrying {
        share(server).openFile(
            path.toSmbPath(),
            EnumSet.of(AccessMask.GENERIC_READ),
            null,
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN,
            null,
        )
    }

    /** Largest read the PC accepts in one request, capped to keep memory use low. */
    fun readSize(): Int =
        (connection?.negotiatedProtocol?.maxReadSize ?: DEFAULT_READ).coerceIn(64 * 1024, MAX_READ)

    /** smb://host/share/folder/file.mkv, the address the player is given. */
    fun uriOf(server: SmbServer, path: String): Uri =
        Uri.Builder().scheme(SCHEME).authority(server.host).appendPath(server.share)
            .apply { path.split('/').filter { it.isNotEmpty() }.forEach(::appendPath) }
            .build()

    /** The path inside the share of an [uriOf] address, if it is on [server]'s share. */
    fun pathOf(server: SmbServer, uri: Uri): String? {
        val segments = uri.pathSegments
        if (uri.scheme != SCHEME || !uri.host.equals(server.host, ignoreCase = true)) return null
        if (segments.isEmpty() || !segments[0].equals(server.share, ignoreCase = true)) return null
        return segments.drop(1).joinToString("/")
    }

    /** The same address with the login in it, for VLC, which reads the share by itself. */
    fun uriWithLogin(server: SmbServer, uri: Uri): Uri {
        if (server.user.isBlank()) return uri
        val login = Uri.encode(server.user) + ":" + Uri.encode(server.password)
        return uri.buildUpon().encodedAuthority(login + "@" + uri.encodedAuthority).build()
    }

    fun isVideo(name: String) = name.substringAfterLast('.', "").lowercase() in VIDEO_EXTENSIONS

    fun isSubtitle(name: String) = name.substringAfterLast('.', "").lowercase() in SUBTITLE_EXTENSIONS

    private fun isUnreachable(error: Throwable): Boolean = error.causes().any {
        it is ConnectException || it is SocketTimeoutException || it is NoRouteToHostException ||
            it is UnknownHostException || it is TransportException
    }

    /** Whether the PC answered but wants a (different) account. */
    fun needsAccount(error: Throwable): Boolean {
        val status = error.causes().filterIsInstance<SMBApiException>().firstOrNull()?.status
        if (status in ACCOUNT_REFUSED) return true
        if (error.causes().any { it is GuestUnanswered }) return true
        // Guest refused for want of signing and the like: smbj's own errors, the network being fine.
        return !isUnreachable(error) && error.causes().any { it is SMBRuntimeException || it is SpnegoException }
    }

    /** A short French explanation of why talking to the PC failed. */
    fun describe(error: Throwable): String {
        val status = error.causes().filterIsInstance<SMBApiException>().firstOrNull()?.status
        return when {
            status == NtStatus.STATUS_LOGON_FAILURE -> "Le PC refuse cet identifiant ou ce mot de passe."
            status == NtStatus.STATUS_PASSWORD_EXPIRED -> "Le mot de passe de ce compte Windows a expiré."
            status == NtStatus.STATUS_ACCESS_DENIED -> "Le PC refuse l'accès à ce dossier avec ce compte."
            error.causes().any { it is GuestUnanswered } ->
                "Le PC n'accepte pas la connexion sans compte : connecte-toi avec un compte Windows du PC."
            status == NtStatus.STATUS_BAD_NETWORK_NAME -> "Ce dossier partagé n'existe plus sur le PC."
            isUnreachable(error) -> "Le PC ne répond pas : est-il allumé, réveillé et sur le même Wi-Fi que la TV ?"
            else -> error.message ?: error.javaClass.simpleName
        }
    }

    /**
     * Devices of the TV's network that accept Windows file sharing, found by trying its port on
     * every address of the local network (a home network is a /24). Takes a few seconds.
     */
    fun findPcs(context: Context): List<FoundPc> {
        val network = context.getSystemService(ConnectivityManager::class.java)
        val own = network.getLinkProperties(network.activeNetwork)?.linkAddresses
            ?.map { it.address }?.filterIsInstance<Inet4Address>()?.firstOrNull()
            ?: return emptyList()
        val prefix = own.hostAddress!!.substringBeforeLast('.')
        val pool = Executors.newFixedThreadPool(SCAN_THREADS)
        try {
            val answers = (1..254).map { "$prefix.$it" }
                .filter { it != own.hostAddress }
                .map { address -> pool.submit<String?> { address.takeIf { acceptsSmb(it) } } }
                .mapNotNull { it.get() }
            return answers.map { address -> pool.submit<FoundPc> { FoundPc(address, netbiosName(address)) } }
                .map { it.get() }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun acceptsSmb(address: String): Boolean =
        runCatching { Socket().use { it.connect(InetSocketAddress(address, 445), SCAN_TIMEOUT_MS) } }.isSuccess

    /** The Windows computer name, from a NetBIOS "node status" request (UDP 137). */
    private fun netbiosName(address: String): String? = runCatching {
        DatagramSocket().use { socket ->
            socket.soTimeout = SCAN_TIMEOUT_MS
            // Header (ID, flags, 1 question), then the name "*" in NetBIOS encoding, type NBSTAT.
            val query = byteArrayOf(0x4E, 0x42, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0x20) +
                "CK".toByteArray() + ByteArray(30) { 'A'.code.toByte() } +
                byteArrayOf(0, 0, 0x21, 0, 1)
            socket.send(DatagramPacket(query, query.size, InetAddress.getByName(address), 137))
            val reply = ByteArray(1024)
            val packet = DatagramPacket(reply, reply.size)
            socket.receive(packet)
            val count = if (packet.length > NAMES_OFFSET) reply[NAMES_OFFSET].toInt() and 0xFF else 0
            (0 until count).map { NAMES_OFFSET + 1 + it * 18 }
                .filter { it + 18 <= packet.length }
                // The computer name: suffix 0x00 and not a group name.
                .firstOrNull { reply[it + 15].toInt() == 0 && (reply[it + 16].toInt() and 0x80) == 0 }
                ?.let { String(reply, it, 15, Charsets.US_ASCII).trim() }
        }
    }.getOrNull()

    private fun String.toSmbPath() = replace('/', '\\')

    private fun Throwable.causes(): Sequence<Throwable> = generateSequence(this) { it.cause?.takeIf { c -> c !== it } }

    /** "Episode 2" before "Episode 10". */
    private object NaturalOrder : Comparator<String> {
        private val chunks = Regex("\\d+|\\D+")
        override fun compare(a: String, b: String): Int {
            val left = chunks.findAll(a.lowercase()).map { it.value }.toList()
            val right = chunks.findAll(b.lowercase()).map { it.value }.toList()
            for (i in 0 until minOf(left.size, right.size)) {
                val x = left[i]
                val y = right[i]
                val result = if (x[0].isDigit() && y[0].isDigit()) {
                    x.trimStart('0').length.compareTo(y.trimStart('0').length).takeIf { it != 0 }
                        ?: x.trimStart('0').compareTo(y.trimStart('0'))
                } else {
                    x.compareTo(y)
                }
                if (result != 0) return result
            }
            return left.size.compareTo(right.size)
        }
    }

    const val SCHEME = "smb"
    private const val DEFAULT_READ = 1 shl 20
    private const val MAX_READ = 4 shl 20
    private const val SCAN_THREADS = 48
    private const val SCAN_TIMEOUT_MS = 600
    /** Header (12) + question name (34) + type, class, TTL, length (10). */
    private const val NAMES_OFFSET = 56
    /** Printers, devices and IPC: not folders. */
    private val NOT_FOLDERS = setOf(1, 2, 3)
    private val USUAL_SHARE_NAMES = listOf(
        "Users", "Videos", "Vidéos", "Video", "Vidéo", "Films", "Film", "Movies", "Series", "Séries",
        "Media", "Médias", "Partage", "Public", "Share", "Shared", "Downloads", "Téléchargements",
        "Download", "Documents", "Data", "Disque", "D", "E", "F", "PARTAGE TV", "Partage TV", "TV",
        "PartageTV", "Partage_TV", "Partage-TV", "Partages", "Commun", "Videos TV", "Vidéos TV",
    )
    /** Signed as VLC does first, then unsigned: see [guestSession]. */
    private val GUEST_SIGNINGS = listOf(SMBSessionBuilder.GUEST_SIGNING_ON, SMBSessionBuilder.GUEST_SIGNING_OFF)
    private const val CHECK_SECONDS = 6L
    private val ACCOUNT_REFUSED = setOf(
        NtStatus.STATUS_LOGON_FAILURE, NtStatus.STATUS_ACCESS_DENIED, NtStatus.STATUS_ACCOUNT_DISABLED,
        NtStatus.STATUS_NOT_SUPPORTED,
    )
    private val EXPIRED = setOf(NtStatus.STATUS_NETWORK_SESSION_EXPIRED, NtStatus.STATUS_USER_SESSION_DELETED)

    private val VIDEO_EXTENSIONS = setOf(
        "mkv", "mp4", "m4v", "avi", "mov", "wmv", "asf", "mpg", "mpeg", "m2v", "ts", "m2ts", "mts",
        "webm", "flv", "vob", "ogv", "3gp", "divx", "xvid", "rmvb", "rm",
    )
    private val SUBTITLE_EXTENSIONS = setOf("srt", "ass", "ssa", "vtt")
}
