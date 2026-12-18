package com.tk.toolkit.tv.videos

import android.content.Intent
import android.os.Bundle
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.tk.toolkit.tv.launcher.ui.ActionItem
import com.tk.toolkit.tv.launcher.ui.TextInputDialog
import com.tk.toolkit.tv.launcher.ui.requestFocusWhenReady
import com.tk.toolkit.tv.ui.theme.ToolkitColors
import com.tk.toolkit.tv.ui.theme.ToolkitTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * "Vidéos PC" tile: browses the videos of a Windows PC's shared folder and plays them in
 * [PlayerActivity]. The first time, it finds the PCs of the network, asks for the Windows
 * login and lets the user pick the shared folder; then it reopens the last folder browsed.
 */
class VideosActivity : ComponentActivity() {

    /** Bumped on each return to this screen, to refresh the "resume at" times. */
    private val visits = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            ToolkitTheme {
                Box(Modifier.fillMaxSize().background(ToolkitColors.Background)) {
                    VideosScreen(visits.intValue, onClose = ::finish)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        visits.intValue++
    }
}

private sealed interface Screen {
    /** Looking for the PCs of the network. */
    data object Search : Screen
    /** [refused]: the PC turned down the attempt without an account. */
    data class Login(val host: String, val name: String?, val refused: Boolean = false) : Screen
    /** [withoutAccount]: first try, like other apps, before asking for a Windows account. */
    data class Shares(
        val host: String,
        val user: String,
        val password: String,
        val name: String? = null,
        val withoutAccount: Boolean = false,
    ) : Screen
    data class Folder(val server: SmbServer, val path: String) : Screen
}

/** One line of the list; [key] is the file path, or ":name" for the other entries. */
private data class ListEntry(val key: String, val title: String, val subtitle: String, val onClick: () -> Unit)

private enum class Field { Address, User, Password, Share }

@Composable
private fun VideosScreen(visits: Int, onClose: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { VideoPrefs(context) }
    var screen by remember {
        mutableStateOf<Screen>(prefs.server?.let { Screen.Folder(it, prefs.lastFolder) } ?: Screen.Search)
    }
    var status by remember { mutableStateOf("") }
    var rows by remember { mutableStateOf(emptyList<ListEntry>()) }
    var loading by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Field?>(null) }
    var user by remember { mutableStateOf(prefs.server?.user.orEmpty()) }
    var password by remember { mutableStateOf(prefs.server?.password.orEmpty()) }
    /** Row to focus once the rows are shown: the one focused before, or the folder just left. */
    var focusKey by remember { mutableStateOf<String?>(null) }
    var searchRound by remember { mutableIntStateOf(0) }

    fun play(server: SmbServer, entry: SmbEntry) {
        focusKey = entry.path
        context.startActivity(
            Intent(context, PlayerActivity::class.java)
                .setData(Smb.uriOf(server, entry.path))
                .putExtra(PlayerActivity.EXTRA_TITLE, entry.name)
        )
    }

    fun open(next: Screen) {
        screen = next
        if (next is Screen.Folder) prefs.lastFolder = next.path
    }

    BackHandler {
        when (val current = screen) {
            is Screen.Folder -> if (current.path.isEmpty()) {
                onClose()
            } else {
                focusKey = current.path
                open(current.copy(path = current.path.substringBeforeLast('/', "")))
            }
            is Screen.Shares -> if (current.withoutAccount) open(Screen.Search) else open(Screen.Login(current.host, current.name))
            is Screen.Login -> open(Screen.Search)
            Screen.Search -> prefs.server?.let { open(Screen.Folder(it, prefs.lastFolder)) } ?: onClose()
        }
    }

    // Loads what the current screen lists; reloads a folder on each return (resume times).
    LaunchedEffect(screen, searchRound, if (screen is Screen.Folder) visits else 0) {
        loading = true
        when (val current = screen) {
            Screen.Search -> {
                status = "Recherche des PC sur le Wi-Fi de la TV…"
                rows = emptyList()
                val found = withContext(Dispatchers.IO) { runCatching { Smb.findPcs(context) }.getOrDefault(emptyList()) }
                status = if (found.isEmpty()) {
                    "Aucun PC trouvé. Le PC doit être allumé, sur le même réseau, avec le partage de fichiers activé."
                } else {
                    "Choisis le PC qui partage les vidéos."
                }
                rows = found.map { pc ->
                    ListEntry(pc.address, pc.name ?: pc.address, if (pc.name != null) pc.address else "Nom inconnu") {
                        open(Screen.Shares(pc.address, "", "", pc.name, withoutAccount = true))
                    }
                } + listOf(
                    ListEntry(":manual", "Saisir l'adresse du PC", "Par exemple 192.168.1.20") { editing = Field.Address },
                    ListEntry(":again", "Chercher à nouveau", "") { searchRound++ },
                )
            }
            is Screen.Login -> {
                status = (if (current.refused) "Ce PC n'ouvre pas son partage sans compte. " else "") +
                    "Connexion à ${current.name ?: current.host} : le compte Windows du PC " +
                    "(pour un compte Microsoft, son adresse e-mail et son mot de passe, pas le code PIN)."
                rows = emptyList()
            }
            is Screen.Shares -> {
                status = "Connexion…"
                rows = emptyList()
                val result = withContext(Dispatchers.IO) {
                    runCatching { Smb.listShares(current.host, current.user, current.password) }
                }
                result.onSuccess { shares ->
                    status = when {
                        shares.isNotEmpty() -> "Choisis le dossier partagé où sont les vidéos."
                        Smb.loginKind == "compte" -> "Le PC ne montre aucun dossier partagé à ce compte. Saisis son nom."
                        else -> "Le PC accepte la connexion sans compte (${Smb.loginKind}) mais ne montre pas ses dossiers. " +
                            "Saisis le nom du dossier partagé, ou connecte-toi avec un compte."
                    }
                    rows = shares.map { share ->
                        ListEntry(share, share, "Dossier partagé") {
                            val server = SmbServer(current.host, current.user, current.password, share)
                            prefs.server = server
                            open(Screen.Folder(server, ""))
                        }
                    } + listOfNotNull(
                        ListEntry(":share", "Saisir le nom du dossier partagé", "Celui sous lequel le PC le partage, par exemple Vidéos") {
                            editing = Field.Share
                        },
                        if (current.user.isBlank()) {
                            ListEntry(":account", "Se connecter avec un compte Windows", "Si le PC demande un identifiant") {
                                open(Screen.Login(current.host, current.name))
                            }
                        } else null,
                    )
                }.onFailure {
                    if (current.withoutAccount && Smb.needsAccount(it)) {
                        open(Screen.Login(current.host, current.name, refused = true))
                    } else {
                        status = Smb.describe(it)
                        rows = listOf(ListEntry(":back", "Se connecter avec un compte", "") { open(Screen.Login(current.host, current.name)) })
                    }
                }
            }
            is Screen.Folder -> {
                if (rows.isEmpty()) status = "Chargement…"
                val server = current.server
                val result = withContext(Dispatchers.IO) { runCatching { Smb.listVideos(server, current.path) } }
                val change = ListEntry(":change", "Changer de PC ou de dossier partagé", "${server.host} › ${server.share}") {
                    open(Screen.Search)
                }
                result.onSuccess { entries ->
                    status = listOf(server.share).plus(current.path.split('/').filter { it.isNotEmpty() }).joinToString(" › ") +
                        if (entries.isEmpty()) "\nAucune vidéo ici." else ""
                    rows = entries.map { entry ->
                        val subtitle = if (entry.isFolder) {
                            "Dossier"
                        } else {
                            val resume = prefs.resumePosition(Smb.uriOf(server, entry.path).toString())
                            Formatter.formatShortFileSize(context, entry.size) +
                                if (resume > 0) " · reprise à ${time(resume)}" else ""
                        }
                        ListEntry(entry.path, entry.name, subtitle) {
                            if (entry.isFolder) open(Screen.Folder(server, entry.path)) else play(server, entry)
                        }
                    } + change
                }.onFailure {
                    status = Smb.describe(it)
                    rows = listOfNotNull(
                        ListEntry(":retry", "Réessayer", "") { searchRound++ },
                        if (server.user.isBlank()) ListEntry(":account", "Se connecter avec un compte Windows", "Si le PC demande un identifiant") {
                            open(Screen.Login(server.host, null))
                        } else null,
                        if (current.path.isNotEmpty()) ListEntry(":root", "Revenir au début du dossier partagé", "") {
                            open(Screen.Folder(server, ""))
                        } else null,
                        change,
                    )
                }
            }
        }
        loading = false
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 64.dp, vertical = 40.dp)) {
        Text("Vidéos du PC", style = MaterialTheme.typography.headlineMedium, color = ToolkitColors.OnSurface)
        Text(
            status,
            style = MaterialTheme.typography.bodyLarge,
            color = ToolkitColors.OnSurfaceMuted,
            modifier = Modifier.padding(top = 6.dp, bottom = 16.dp),
        )
        val login = screen as? Screen.Login
        val shown = remember(login, user, password, rows) {
            if (login == null) {
                rows
            } else {
                loginRows(login, user, password, onEdit = { editing = it }) {
                    open(Screen.Shares(login.host, user, password, login.name))
                }
            }
        }
        EntryList(shown, focusKey, loading) { focusKey = it }
    }

    when (editing) {
        Field.Address -> TextInputDialog(
            title = "Adresse du PC",
            hint = "Son adresse IP (Paramètres Windows › Réseau) ou son nom",
            initial = "",
            parse = { it.trim().takeIf { text -> text.isNotEmpty() && ' ' !in text } },
            onDismiss = { editing = null },
            onSave = {
                editing = null
                open(Screen.Shares(it, "", "", withoutAccount = true))
            },
            invalidText = "Adresse non reconnue",
        )
        Field.User -> TextInputDialog(
            title = "Identifiant Windows",
            hint = "E-mail du compte Microsoft, ou nom du compte local. Vide = invité",
            initial = user,
            parse = { it.trim() },
            onDismiss = { editing = null },
            onSave = {
                user = it
                editing = null
            },
        )
        Field.Password -> TextInputDialog(
            title = "Mot de passe Windows",
            hint = "Celui du compte, pas le code PIN",
            initial = password,
            parse = { it },
            onDismiss = { editing = null },
            onSave = {
                password = it
                editing = null
            },
            password = true,
        )
        Field.Share -> TextInputDialog(
            title = "Nom du dossier partagé",
            hint = "Sur le PC : clic droit sur le dossier › Propriétés › Partage, « Chemin réseau » \\\\PC\\Nom",
            initial = "",
            parse = { text -> text.split('\\', '/').lastOrNull { it.isNotBlank() }?.trim() },
            onDismiss = { editing = null },
            onSave = { name ->
                editing = null
                (screen as? Screen.Shares)?.let {
                    val server = SmbServer(it.host, it.user, it.password, name)
                    prefs.server = server
                    open(Screen.Folder(server, ""))
                }
            },
            invalidText = "Nom non reconnu",
        )
        null -> Unit
    }
}

private fun loginRows(
    login: Screen.Login,
    user: String,
    password: String,
    onEdit: (Field) -> Unit,
    onConnect: () -> Unit,
): List<ListEntry> = listOf(
    ListEntry(":user", "Identifiant", user.ifEmpty { "Vide (invité)" }) { onEdit(Field.User) },
    ListEntry(":password", "Mot de passe", if (password.isEmpty()) "Vide" else "•".repeat(password.length.coerceAtMost(12))) {
        onEdit(Field.Password)
    },
    ListEntry(":connect", "Se connecter", login.name ?: login.host, onConnect),
)

@Composable
private fun EntryList(rows: List<ListEntry>, focusKey: String?, loading: Boolean, onFocused: (String) -> Unit) {
    val listState = rememberLazyListState()
    val target = remember { FocusRequester() }
    val focusIndex = rows.indexOfFirst { it.key == focusKey }.coerceAtLeast(0)
    LaunchedEffect(rows) {
        if (rows.isEmpty()) return@LaunchedEffect
        listState.scrollToItem((focusIndex - 2).coerceAtLeast(0))
        target.requestFocusWhenReady()
    }
    LazyColumn(state = listState, modifier = Modifier.width(900.dp)) {
        itemsIndexed(rows, key = { _, row -> row.key }) { index, row ->
            ActionItem(
                row.title,
                row.subtitle,
                { if (!loading) row.onClick() },
                Modifier
                    .fillMaxWidth()
                    .then(if (index == focusIndex) Modifier.focusRequester(target) else Modifier)
                    .onFocusChanged { if (it.isFocused) onFocused(row.key) },
            )
        }
    }
}

private fun time(ms: Long): String {
    val seconds = ms / 1000
    val h = seconds / 3600
    val m = seconds % 3600 / 60
    return if (h > 0) "%d h %02d".format(h, m) else "%d min".format(m)
}
