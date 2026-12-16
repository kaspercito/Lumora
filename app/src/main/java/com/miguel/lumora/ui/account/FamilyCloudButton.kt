package com.lagradost.cloudstream3.ui.account

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream4.compose.focusOutline
import kotlinx.coroutines.*
import qrcode.QRCode

@Composable
internal fun FamilyCloudButton(state: AccountState, onAction: (AccountAction) -> Unit) {
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = true }, modifier = Modifier.focusOutline()) {
        Text("Nube familiar")
    }
    if (!open) return
    val ctx = LocalContext.current.applicationContext
    val uri = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    var linked by remember { mutableStateOf(FamilyDav.linked(ctx)) }
    var host by remember { mutableStateOf("") }
    var browser by remember { mutableStateOf("") }
    var qr by remember { mutableStateOf<Bitmap?>(null) }
    var remote by remember { mutableStateOf(emptyList<FamilyCloud.Remote>()) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var verify by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    var confirm by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    fun runTask(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        status = "Conectando…"
        scope.launch {
            try {
                block()
                status = "Listo"
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                status = "No se pudo sincronizar. Comprueba el servidor, la conexión y los permisos de Nextcloud."
            } finally {
                busy = false
                qr = null
                browser = ""
            }
        }
    }
    fun guarded(pin: String?, action: () -> Unit) {
        if (pin == null) action() else verify = pin to action
    }
    fun refresh() = runTask { remote = FamilyCloud.list(ctx) }
    LaunchedEffect(Unit) { if (linked) refresh() }

    AlertDialog(
        onDismissRequest = { if (!busy || qr != null) open = false },
        title = { Text("Nube familiar") },
        confirmButton = {
            TextButton(enabled = !busy || qr != null, onClick = { open = false }) {
                Text(if (qr != null) "Cancelar" else "Cerrar")
            }
        },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (status.isNotBlank() && qr == null) Text(status)
                if (!linked) {
                    val image = qr
                    if (image == null) {
                        Text("Usa una cuenta de Nextcloud dedicada a tu familia. Autoriza cada dispositivo con la misma cuenta. El permiso incluye acceso a los archivos de esa cuenta.")
                        OutlinedTextField(value = host, onValueChange = { host = it }, singleLine = true,
                            enabled = !busy, label = { Text("Servidor de Nextcloud") },
                            placeholder = { Text("https://tu-servidor") }, modifier = Modifier.focusOutline())
                        val server = remember(host) { runCatching { FamilyAddress.base(host) }.getOrNull() }
                        Text(if (server == null) "Pega la dirección de tu página de archivos. La app detectará el servidor HTTPS." else "Servidor detectado · $server")
                        Button(enabled = server != null && !busy, onClick = {
                            runTask {
                                val login = withContext(Dispatchers.IO) { FamilyDav.start(host) }
                                browser = login.browser
                                qr = withContext(Dispatchers.Default) {
                                    QRCode.ofRoundedSquares().withColor(android.graphics.Color.BLACK)
                                        .withBackgroundColor(android.graphics.Color.WHITE)
                                        .build(login.browser).render().nativeImage() as Bitmap
                                }
                                val account = withTimeoutOrNull(1_200_000L) {
                                    var result: org.json.JSONObject? = null
                                    while (result == null) {
                                        delay(2500)
                                        result = withContext(Dispatchers.IO) { FamilyDav.poll(login) }
                                    }
                                    result
                                } ?: error("Expired")
                                withContext(Dispatchers.IO) { FamilyDav.save(ctx, account) }
                                linked = true
                                qr = null
                                browser = ""
                                remote = FamilyCloud.list(ctx)
                            }
                        }) { Text("Vincular dispositivo") }
                        TextButton(onClick = {
                            runCatching { uri.openUri("https://nextcloud.com/sign-up/") }
                                .onFailure { status = "Abre nextcloud.com/sign-up en tu celular." }
                        }) { Text("Buscar una cuenta gratuita") }
                    } else {
                        Text("Escanea el QR con tu celular y autoriza LaMejorFamilia.")
                        Image(image.asImageBitmap(), "Acceso a Nextcloud", Modifier.size(184.dp).align(Alignment.CenterHorizontally))
                        Button(onClick = { runCatching { uri.openUri(browser) } }) { Text("Abrir en este dispositivo") }
                    }
                } else {
                    Text("Para compartir repositorios y extensiones, entra en Ajustes → Extensiones → Selección familiar.")
                    Text("El perfil en uso sincroniza favoritos, lista y progreso cada minuto con la app abierta. El PIN y el nombre se copian al crear el perfil y luego se gestionan en cada dispositivo.")
                    val accounts = state.accounts.data.values
                    val available = remote.filter { item -> accounts.none { FamilyCloud.link(ctx, it.keyIndex) == item.id } }
                    if (available.isNotEmpty()) Text("Perfiles de la nube", style = MaterialTheme.typography.titleMedium)
                    for (item in available) {
                        Button(enabled = !busy, onClick = {
                            guarded(item.pin) {
                                runTask {
                                    val account = FamilyCloud.importProfile(ctx, item, state.accounts.data.keys)
                                    onAction(AccountAction.SaveAccount(account))
                                }
                            }
                        }) { Text("Añadir aquí · ${item.name}") }
                    }
                    Text("En este dispositivo", style = MaterialTheme.typography.titleMedium)
                    for (account in accounts.sortedBy { it.keyIndex }) {
                        val id = FamilyCloud.link(ctx, account.keyIndex)
                        OutlinedButton(enabled = !busy, onClick = {
                            guarded(account.lockPin) {
                                if (id == null) {
                                    confirm = "¿Compartir ${account.name} con la cuenta familiar? Quien tenga acceso a Nextcloud podrá leer su lista, favoritos y progreso. El PIN protege el acceso en la app." to {
                                        runTask {
                                            FamilyCloud.publish(ctx, account)
                                            remote = FamilyCloud.list(ctx)
                                        }
                                    }
                                } else {
                                    runTask { FamilyCloud.sync(ctx, account.keyIndex) }
                                }
                            }
                        }) { Text((if (id == null) "Compartir · " else "Sincronizar · ") + account.name) }
                    }
                    TextButton(enabled = !busy, onClick = { refresh() }) { Text("Actualizar perfiles") }
                    TextButton(enabled = !busy, onClick = {
                        confirm = "¿Desconectar este dispositivo? Los perfiles locales y el archivo de Nextcloud se conservarán. Puedes revocar el acceso en Seguridad de Nextcloud." to {
                            runTask { FamilyCloud.disconnect(ctx); linked = false; remote = emptyList() }
                        }
                    }) { Text("Desconectar") }
                }
            }
        }
    )
    verify?.let { (pin, action) -> AccountScreen.EnterPinDialog(pin, { verify = null }, action) }
    confirm?.let { (message, action) ->
        AlertDialog(onDismissRequest = { confirm = null }, text = { Text(message) },
            confirmButton = { TextButton(onClick = { confirm = null; action() }) { Text("Confirmar") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancelar") } })
    }
}
