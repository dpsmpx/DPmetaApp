package com.dpsmpx.dpmeta.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpmeta.app.R

/** Отдельный раздел настроек, не требует токена GitHub или сети для перечня лицензий. */
@Composable
internal fun AboutPane(view: PultView) {
    val uri = LocalUriHandler.current
    var linkFailed by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var showLicenses by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("DP_IDE (DPmetaApp)", style = MaterialTheme.typography.titleLarge)
        Text(stringResource(R.string.dpmeta_about_description))
        Text(stringResource(R.string.dpmeta_about_author), style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(R.string.dpmeta_about_own_license), style = MaterialTheme.typography.bodySmall)
        Text(view.about.ifBlank { stringResource(R.string.dpmeta_about_unavailable) }, style = MaterialTheme.typography.bodySmall)
        view.aboutRepository?.let { repository ->
            TextButton(onClick = { linkFailed = runCatching { uri.openUri(repository) }.isFailure }) { Text(repository) }
            TextButton(onClick = { linkFailed = runCatching { uri.openUri("$repository/blob/main/docs/THIRD_PARTY.md") }.isFailure }) {
                Text(stringResource(R.string.dpmeta_about_sources))
            }
        }
        if (linkFailed) Text(stringResource(R.string.dpmeta_about_link_failed), color = MaterialTheme.colorScheme.error)
        Text(stringResource(R.string.dpmeta_about_scope), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.dpmeta_about_audit_gap), style = MaterialTheme.typography.bodySmall)
        AboutNoticeDocuments()
        if (!view.licensesLoaded) {
            Text(stringResource(R.string.dpmeta_about_loading))
        } else {
            if (view.licenseWarnings.isNotEmpty()) {
                Text(stringResource(R.string.dpmeta_about_warning, view.licenseWarnings.size), color = MaterialTheme.colorScheme.error)
                for (warning in view.licenseWarnings) Text(warning, style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { showLicenses = !showLicenses }) {
                Text(if (showLicenses) stringResource(R.string.dpmeta_about_hide)
                    else stringResource(R.string.dpmeta_about_list, view.licenses.size))
            }
            if (showLicenses) {
                OutlinedTextField(query, { query = it }, label = { Text(stringResource(R.string.dpmeta_about_search)) },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                val shown = view.licenses.filter { row ->
                    listOf(row.section, row.component, row.version.orEmpty(), row.license).any { it.contains(query.trim(), ignoreCase = true) }
                }
                if (shown.isEmpty()) Text(stringResource(R.string.dpmeta_about_empty))
                for ((section, rows) in shown.groupBy { it.section }) {
                    Text(section, style = MaterialTheme.typography.labelLarge)
                    for (row in rows) {
                        val license = row.license.ifBlank { stringResource(R.string.dpmeta_about_unknown_license) }
                        Text("${row.component}${row.version?.let { " $it" }.orEmpty()} — $license", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}
