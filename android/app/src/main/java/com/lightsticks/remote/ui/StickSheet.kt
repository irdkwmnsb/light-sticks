package com.lightsticks.remote.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.lightsticks.remote.FleetController
import com.lightsticks.remote.fleet.Stick
import com.lightsticks.remote.lsbp.Mac

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StickSheet(stick: Stick, now: Long, controller: FleetController, onRemove: (Mac) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Header(stick, now)
            if (stick.desired != null) {
                OutlinedButton(onClick = { controller.release(stick.mac) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Не управлять цветом")
                }
            }
            HorizontalDivider()
            LabelSection(stick, controller)
            IdSection(stick, controller)
            if (stick.bailed) {
                OutlinedButton(
                    onClick = {
                        onRemove(stick.mac)
                        onDismiss()
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Удалить из ростера") }
            }
        }
    }
}

@Composable
private fun Header(stick: Stick, now: Long) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        StickSwatch(stick, size = 56)
        Column(Modifier.padding(start = 16.dp)) {
            Text(title(stick), style = MaterialTheme.typography.titleLarge)
            Text(
                "ID ${stick.id} · ${modelName(stick.model)} · прошивка ${stick.fw}",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                listOfNotNull(
                    statusText(stick, now),
                    "заряд ${batteryText(stick)}",
                    stick.rssi?.let { "$it dBm" },
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = stick.link.status.color(),
            )
            Mono(stick.mac.toString())
        }
    }
    deliveryText(stick)?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
    if (stick.conflict) {
        Text(
            "Другая палка пингует с тем же ID ${stick.id}: пока ID не разведены, цвет им по отдельности не задать.",
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun LabelSection(stick: Stick, controller: FleetController) {
    var label by remember(stick.mac) { mutableStateOf(stick.label.orEmpty()) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = label,
            onValueChange = { label = it },
            label = { Text("Имя") },
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        TextButton(
            onClick = { controller.setLabel(stick.mac, label) },
            enabled = label.trim() != stick.label.orEmpty(),
        ) { Text("Сохранить") }
    }
}

@Composable
private fun IdSection(stick: Stick, controller: FleetController) {
    var text by remember(stick.mac) { mutableStateOf("") }
    val id = text.toIntOrNull()
    val error = when {
        text.isEmpty() -> null
        id == null || id !in 1..0xFFFE -> "ID от 1 до 65534"
        id == stick.id -> null
        !controller.isIdFree(id, stick.mac) -> "ID $id занят"
        else -> null
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = text,
                onValueChange = { v -> text = v.filter { it.isDigit() }.take(5) },
                label = { Text("Новый ID") },
                singleLine = true,
                isError = error != null,
                supportingText = error?.let { { Text(it) } },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { text = controller.freeId().toString() }) { Text("Свободный") }
        }
        Button(
            onClick = {
                if (id != null && controller.setId(stick.mac, id)) text = ""
            },
            enabled = id != null && error == null && id != stick.id,
        ) { Text("Назначить ID") }
    }
}
