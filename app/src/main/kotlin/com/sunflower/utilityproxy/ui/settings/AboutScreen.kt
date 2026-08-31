package com.sunflower.utilityproxy.ui.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.sunflower.utilityproxy.R
import com.sunflower.utilityproxy.ui.components.GlassCard

private const val DEVELOPER_EMAIL = "alexplaay21@gmail.com"

/**
 * Пункт 78 промта: "Если URL неизвестен — не добавлять фиктивный URL."
 * Website/Privacy Policy сюда по-прежнему не включены — у проекта их
 * пока нет. Email разработчика ниже — не тот случай: это не придуманный
 * placeholder, а реальный адрес, который дал сам разработчик.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val subject = stringResource(R.string.contact_developer_subject)
    val noAppMessage = stringResource(R.string.contact_developer_no_app)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.nav_about)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.cd_back))
                    }
                },
            )
        },
    ) { padding ->
        GlassCard(modifier = Modifier.fillMaxWidth().padding(padding).padding(16.dp)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Sunflower Utility Proxy", style = MaterialTheme.typography.titleLarge)
                Text(
                    stringResource(R.string.about_version, "0.11"),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Text(
                    stringResource(R.string.about_description),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 16.dp),
                )
                OutlinedButton(
                    onClick = { contactDeveloper(context, subject, noAppMessage) },
                    modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
                ) {
                    Text(stringResource(R.string.contact_developer))
                }
            }
        }
    }
}

/**
 * ACTION_SENDTO + mailto: — стандартный способ открыть письмо с уже
 * подставленным получателем, не привязываясь к конкретному пакету Gmail:
 * если Gmail — единственное/дефолтное почтовое приложение на устройстве
 * (как у подавляющего большинства Android-пользователей), система откроет
 * именно его. Жёстко указывать com.google.android.gm через setPackage()
 * не стал — это упало бы с ActivityNotFoundException на устройствах без
 * Gmail вместо того, чтобы предложить любое другое почтовое приложение.
 */
private fun contactDeveloper(context: Context, subject: String, noAppMessage: String) {
    val intent = Intent(Intent.ACTION_SENDTO).apply {
        data = Uri.parse("mailto:")
        putExtra(Intent.EXTRA_EMAIL, arrayOf(DEVELOPER_EMAIL))
        putExtra(Intent.EXTRA_SUBJECT, subject)
    }
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, noAppMessage, Toast.LENGTH_SHORT).show()
    }
}
