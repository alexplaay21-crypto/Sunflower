package com.sunflower.utilityproxy.ui.subscriptions

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sunflower.utilityproxy.R
import kotlinx.coroutines.launch

private const val NAME_MAX_LENGTH = 25

/**
 * Пункт 10 чек-листа ("JSON-вкладка"): экран расширен с одной формы
 * (только подписка по URL) до трёх вкладок — Subscription/Link/JSON.
 * Раньше "добавить один сервер по ссылке" (без подписки) вообще не было
 * пути в UI — только через deep link (см. DeepLinkViewModel), теперь есть
 * и здесь (вкладка Link, тот же repository.importSingleServerUri).
 * QR-сканер (пункт 9) сюда сознательно НЕ добавлен в этом проходе —
 * нужны новые зависимости (CameraX/ML Kit), которых в проекте нет, и
 * взять их версии без проверки было бы угадыванием.
 */
private enum class AddServerTab(val labelRes: Int) {
    SUBSCRIPTION(R.string.tab_subscription),
    LINK(R.string.tab_link),
    JSON(R.string.tab_json),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddSubscriptionScreen(
    onDone: () -> Unit,
    initialUrl: String? = null,
    viewModel: SubscriptionsViewModel = hiltViewModel(),
) {
    // initialUrl приходит только из http(s)-deep-link (см. SunflowerNavHost)
    // — это всегда URL подписки, поэтому стартовая вкладка всегда
    // SUBSCRIPTION независимо от того, задан initialUrl или нет.
    var selectedTab by remember { mutableIntStateOf(AddServerTab.SUBSCRIPTION.ordinal) }
    val importState by viewModel.importState.collectAsStateWithLifecycle()

    LaunchedEffect(importState) {
        if (importState is ImportState.Success) {
            viewModel.resetImportState()
            onDone()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.action_add_subscription)) },
                navigationIcon = {
                    IconButton(onClick = onDone) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.cd_back))
                    }
                },
            )
        },
    ) { padding ->
        Column(modifier = Modifier.padding(padding).fillMaxWidth()) {
            TabRow(selectedTabIndex = selectedTab) {
                AddServerTab.entries.forEach { tab ->
                    Tab(
                        selected = selectedTab == tab.ordinal,
                        onClick = { selectedTab = tab.ordinal },
                        text = { Text(stringResource(tab.labelRes)) },
                    )
                }
            }
            when (AddServerTab.entries[selectedTab]) {
                AddServerTab.SUBSCRIPTION -> SubscriptionTab(viewModel, importState, initialUrl)
                AddServerTab.LINK -> LinkTab(viewModel, importState)
                AddServerTab.JSON -> JsonTab(viewModel, importState)
            }
        }
    }
}

@Composable
private fun SubscriptionTab(viewModel: SubscriptionsViewModel, importState: ImportState, initialUrl: String?) {
    val context = LocalContext.current
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf(initialUrl ?: "") }
    var allowInsecure by remember { mutableStateOf(false) }
    var sendHwidCookie by remember { mutableStateOf(false) }
    var clipboardMessage by remember { mutableStateOf<String?>(null) }
    val clipboardEmptyMessage = stringResource(R.string.clipboard_empty)

    Column(
        modifier = Modifier.padding(16.dp).fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        OutlinedTextField(
            value = name,
            onValueChange = { if (it.length <= NAME_MAX_LENGTH) name = it },
            label = { Text(stringResource(R.string.label_name)) },
            supportingText = { Text(stringResource(R.string.name_counter, name.length, NAME_MAX_LENGTH)) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
        )

        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            label = { Text("URL") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            trailingIcon = {
                TextButton(onClick = {
                    val text = pasteFromClipboard(context)
                    if (text.isNullOrBlank()) {
                        clipboardMessage = clipboardEmptyMessage
                    } else {
                        url = text
                        clipboardMessage = null
                    }
                }) { Text(stringResource(R.string.action_paste)) }
            },
        )
        clipboardMessage?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }

        // Пункт 18 (accessibility): toggleable на всей Row вместо
        // кликабельности только по Switch — см. также SettingsSwitchRow
        // в SettingsScreen.kt, тот же паттерн.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(value = allowInsecure, onValueChange = { allowInsecure = it }, role = Role.Switch),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(stringResource(R.string.label_allow_insecure))
            Switch(checked = allowInsecure, onCheckedChange = null)
        }
        if (allowInsecure) {
            Text(
                stringResource(R.string.warning_allow_insecure),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(value = sendHwidCookie, onValueChange = { sendHwidCookie = it }, role = Role.Switch),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(stringResource(R.string.label_send_hwid_cookie))
            Switch(checked = sendHwidCookie, onCheckedChange = null)
        }

        ImportErrorText(importState)

        SaveButton(
            enabled = url.isNotBlank(),
            importState = importState,
            onClick = { viewModel.importFromUrl(name, url, allowInsecure, sendHwidCookie) },
        )
    }
}

@Composable
private fun LinkTab(viewModel: SubscriptionsViewModel, importState: ImportState) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var link by remember { mutableStateOf("") }
    var clipboardMessage by remember { mutableStateOf<String?>(null) }
    val clipboardEmptyMessage = stringResource(R.string.clipboard_empty)
    val qrEmptyMessage = stringResource(R.string.qr_scan_empty)

    Column(
        modifier = Modifier.padding(16.dp).fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(stringResource(R.string.hint_link_tab), style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(
            value = link,
            onValueChange = { link = it },
            label = { Text(stringResource(R.string.label_link)) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            trailingIcon = {
                TextButton(onClick = {
                    val text = pasteFromClipboard(context)
                    if (text.isNullOrBlank()) {
                        clipboardMessage = clipboardEmptyMessage
                    } else {
                        link = text
                        clipboardMessage = null
                    }
                }) { Text(stringResource(R.string.action_paste)) }
            },
        )
        // Пункт 9 чек-листа (QR-сканер): Google Play Services code scanner
        // (см. QrCodeScanner.kt) — без запроса CAMERA permission, весь UI
        // сканирования — отдельная Activity самого Play Services, поэтому
        // здесь нет ни камеры, ни разрешений, только кнопка + suspend-вызов.
        OutlinedButton(
            onClick = {
                coroutineScope.launch {
                    val scanned = scanQrCode(context)
                    if (scanned.isNullOrBlank()) {
                        clipboardMessage = qrEmptyMessage
                    } else {
                        link = scanned
                        clipboardMessage = null
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            // ИСКЛЮЧЕНИЕ, а не небрежность: иконка тут намеренно не
            // добавлена — не удалось однозначно подтвердить через
            // официальную документацию, что "QrCodeScanner" существует
            // как имя в androidx.compose.material.icons.filled (даже с
            // material-icons-extended), а угадывать имя иконки — ровно та
            // ошибка, от которой явно предостерегает документ выше про
            // сборку в GitHub Actions (StarBorder). Текстовая кнопка без
            // иконки работает гарантированно.
            Text(stringResource(R.string.action_scan_qr))
        }
        clipboardMessage?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }

        ImportErrorText(importState)

        SaveButton(
            enabled = link.isNotBlank(),
            importState = importState,
            onClick = { viewModel.importSingleServerLink(link) },
        )
    }
}

@Composable
private fun JsonTab(viewModel: SubscriptionsViewModel, importState: ImportState) {
    val context = LocalContext.current
    var name by remember { mutableStateOf("") }
    var json by remember { mutableStateOf("") }
    var clipboardMessage by remember { mutableStateOf<String?>(null) }
    val clipboardEmptyMessage = stringResource(R.string.clipboard_empty)

    Column(
        modifier = Modifier.padding(16.dp).fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(stringResource(R.string.hint_json_tab), style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(
            value = name,
            onValueChange = { if (it.length <= NAME_MAX_LENGTH) name = it },
            label = { Text(stringResource(R.string.label_name)) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = {
                val text = pasteFromClipboard(context)
                if (text.isNullOrBlank()) {
                    clipboardMessage = clipboardEmptyMessage
                } else {
                    json = text
                    clipboardMessage = null
                }
            }) { Text(stringResource(R.string.action_paste)) }
        }
        OutlinedTextField(
            value = json,
            onValueChange = { json = it },
            label = { Text(stringResource(R.string.label_json)) },
            modifier = Modifier.fillMaxWidth().height(180.dp),
            singleLine = false,
        )
        clipboardMessage?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }

        ImportErrorText(importState)

        SaveButton(
            enabled = json.isNotBlank(),
            importState = importState,
            onClick = { viewModel.importRawOutboundJson(name, json) },
        )
    }
}

@Composable
private fun ImportErrorText(importState: ImportState) {
    if (importState is ImportState.Error) {
        // liveRegion = Polite: без этого TalkBack узнаёт о новом тексте
        // ошибки, только если пользователь сам наткнётся на него свайпом —
        // после нажатия "Save" фокус остаётся на кнопке, и текст ошибки
        // ниже иначе прошёл бы незамеченным. Polite (не Assertive) — не
        // перебивает то, что TalkBack говорит в данный момент, просто
        // ставит в очередь.
        Text(
            importState.message,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

@Composable
private fun SaveButton(enabled: Boolean, importState: ImportState, onClick: () -> Unit) {
    val context = LocalContext.current
    Button(
        onClick = onClick,
        enabled = enabled && importState !is ImportState.Loading,
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (importState is ImportState.Loading) {
            // Пункт 18: пока идёт загрузка, видимый Text("Save") подменяется
            // спиннером — без contentDescription кнопка на это время
            // становится для TalkBack безымянной ("button" без названия).
            CircularProgressIndicator(
                modifier = Modifier
                    .size(20.dp)
                    .semantics { contentDescription = context.getString(R.string.cd_loading) },
            )
        } else {
            Text(stringResource(R.string.action_save))
        }
    }
}

private fun pasteFromClipboard(context: Context): String? {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    return clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
}
