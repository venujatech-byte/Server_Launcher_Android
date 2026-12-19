package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.StorageVolume
import dev.serverlauncher.data.formatStorageBytes
import dev.serverlauncher.data.readableOutput
import dev.serverlauncher.ui.kit.Card
import dev.serverlauncher.ui.kit.SectionHeader
import dev.serverlauncher.ui.theme.*

@Composable
internal fun StorageHero(volume: StorageVolume?,local: Boolean,waiting: Boolean) {
    val name = s(if (local) R.string.monitor_storage_app_volume else R.string.monitor_storage_root)
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        SectionHeader(name)
        if (volume == null) Card(radius = 16) {
            Text(s(if (waiting) R.string.monitor_sampling else R.string.monitor_metric_unavailable),
                Modifier.padding(14.dp),style = Body,color = Muted)
        } else {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                if (maxWidth >= (240 * LocalDensity.current.fontScale.coerceAtLeast(1f)).dp) {
                    Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                        StorageValue(R.string.monitor_used,volume.used,Modifier.weight(1f))
                        StorageValue(if (local) R.string.monitor_available else R.string.monitor_free,
                            volume.available,Modifier.weight(1f))
                    }
                } else Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    StorageValue(R.string.monitor_used,volume.used,Modifier.fillMaxWidth())
                    StorageValue(if (local) R.string.monitor_available else R.string.monitor_free,
                        volume.available,Modifier.fillMaxWidth())
                }
            }
            if (local) StorageMountCard(volume, s(R.string.monitor_storage_capacity))
        }
    }
}

@Composable
private fun StorageValue(label: Int,count: ULong?,modifier: Modifier) {
    Card(modifier,radius = 16) {
        Column(Modifier.padding(12.dp),verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(s(label),style = Small,color = Muted)
            Text(count?.let(::formatStorageBytes) ?: s(R.string.monitor_metric_unavailable),style = Label,color = Ink)
        }
    }
}

@Composable
internal fun StorageMountCard(volume: StorageVolume,label: String = readableOutput(volume.mount.take(512))) {
    Card(radius = 16) {
        Column(Modifier.padding(14.dp),verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(label,style = Label,color = Ink,maxLines = 2,overflow = TextOverflow.Ellipsis)
            if (volume.source.isNotEmpty()) Text(s(R.string.monitor_storage_source,readableOutput(volume.source.take(512))),
                style = Small,color = Muted,maxLines = 2,overflow = TextOverflow.Ellipsis)
            if (volume.mount.isNotEmpty()) Text(s(R.string.monitor_storage_mount_available,
                volume.available?.let(::formatStorageBytes) ?: s(R.string.monitor_metric_unavailable)),style = Small,color = Muted)
            Text(s(R.string.monitor_storage_of_capacity,formatStorageBytes(volume.used),formatStorageBytes(volume.capacity)),
                style = Body,color = Ink)
            val used = volume.fraction
            if (used != null) {
                LinearProgressIndicator(progress = { used },modifier = Modifier.fillMaxWidth(),color = Orange,trackColor = Neutral)
            } else Text(s(R.string.monitor_storage_fraction_missing),style = Small,color = Muted)
        }
    }
}
