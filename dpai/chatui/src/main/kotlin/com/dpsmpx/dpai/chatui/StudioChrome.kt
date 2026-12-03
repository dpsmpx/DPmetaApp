package com.dpsmpx.dpai.chatui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp

object StudioLayout {
    val extraSmall = 4.dp
    val small = 8.dp
    val medium = 12.dp
    val large = 16.dp
    val touchTarget = 48.dp
}

@Composable
fun StudioBar(content: @Composable () -> Unit) {
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainerHigh, content = content)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudioDrawerSheet(content: @Composable () -> Unit) {
    ModalDrawerSheet(Modifier.widthIn(max = 320.dp)) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(
                "DP_IDE",
                Modifier.padding(start = 28.dp, end = StudioLayout.large, top = StudioLayout.large, bottom = StudioLayout.large),
                style = MaterialTheme.typography.titleMedium,
            )
            content()
        }
    }
}

@Composable
fun StudioDrawerItem(title: String, @DrawableRes icon: Int, selected: Boolean, onClick: () -> Unit) {
    NavigationDrawerItem(
        label = { Text(title) },
        icon = { Icon(painterResource(icon), contentDescription = null) },
        selected = selected,
        onClick = onClick,
        modifier = Modifier.padding(horizontal = StudioLayout.medium),
    )
}
