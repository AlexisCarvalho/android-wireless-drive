package dev.alexis.wirelessdrive.ui.cluster

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.alexis.wirelessdrive.data.ClusterServer

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClusterScreen(
    viewModel: ClusterViewModel,
    onBackClick: () -> Unit
) {
    val state by viewModel.uiState.collectAsState()
    var editingServer by remember { mutableStateOf<ClusterServer?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }
    var deletingServer by remember { mutableStateOf<ClusterServer?>(null) }

    BackHandler(onBack = onBackClick)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Cluster") },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Voltar")
                    }
                },
                actions = {
                    IconButton(onClick = viewModel::refresh, enabled = !state.isLoading) {
                        Icon(Icons.Default.Refresh, contentDescription = "Atualizar servidores")
                    }
                }
            )
        },
        floatingActionButton = {
            androidx.compose.material3.FloatingActionButton(onClick = { showAddDialog = true }) {
                Icon(Icons.Default.Add, contentDescription = "Adicionar servidor")
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            state.errorMessage?.let { message ->
                Text(
                    text = message,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
            state.message?.let { message ->
                Text(
                    text = message,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
            if (state.isLoading && state.servers.isEmpty()) {
                CircularProgressIndicator(modifier = Modifier.align(Alignment.CenterHorizontally))
            } else if (state.servers.isEmpty()) {
                Text(
                    text = "Nenhum slave cadastrado",
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(24.dp)
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        start = 16.dp,
                        top = 12.dp,
                        end = 16.dp,
                        bottom = 88.dp
                    )
                ) {
                    items(state.servers, key = { it.id }) { server ->
                        ClusterServerCard(
                            server = server,
                            onEnabledChange = { viewModel.setEnabled(server, it) },
                            onRefresh = viewModel::refresh,
                            onEdit = { editingServer = server },
                            onDelete = { deletingServer = server }
                        )
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        ServerEditorDialog(
            title = "Adicionar slave",
            initialName = "",
            initialAddress = "",
            onDismiss = { showAddDialog = false },
            onSave = { name, address ->
                viewModel.addServer(name, address)
                showAddDialog = false
            }
        )
    }

    editingServer?.let { server ->
        ServerEditorDialog(
            title = "Editar slave",
            initialName = server.name,
            initialAddress = server.address,
            onDismiss = { editingServer = null },
            onSave = { name, address ->
                viewModel.updateServer(server, name, address)
                editingServer = null
            }
        )
    }

    deletingServer?.let { server ->
        AlertDialog(
            onDismissRequest = { deletingServer = null },
            title = { Text("Excluir slave") },
            text = { Text("Deseja excluir ${server.name} do cluster?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteServer(server)
                        deletingServer = null
                    }
                ) { Text("Excluir") }
            },
            dismissButton = {
                TextButton(onClick = { deletingServer = null }) { Text("Cancelar") }
            }
        )
    }
}

@Composable
private fun ClusterServerCard(
    server: ClusterServer,
    onEnabledChange: (Boolean) -> Unit,
    onRefresh: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(server.name, style = MaterialTheme.typography.titleMedium)
                    Text(
                        server.address,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onRefresh) {
                    Icon(Icons.Default.Refresh, contentDescription = "Atualizar status")
                }
                IconButton(onClick = onEdit) {
                    Icon(Icons.Default.Edit, contentDescription = "Editar slave")
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Default.Delete, contentDescription = "Excluir slave")
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                val statusColor = when (server.status) {
                    "online" -> Color(0xFF4CAF50)
                    "unauthorized" -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                Text(
                    text = when (server.status) {
                        "online" -> "Online"
                        "unauthorized" -> "Autenticação necessária"
                        "offline" -> "Offline"
                        else -> "Desconhecido"
                    },
                    color = statusColor,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f)
                )
                Text("Carregar", style = MaterialTheme.typography.bodyMedium)
                Switch(checked = server.enabled, onCheckedChange = onEnabledChange)
            }

            server.diskUsage?.let { usage ->
                val fraction = if (usage.sizeBytes > 0) {
                    (usage.usedBytes.toFloat() / usage.sizeBytes).coerceIn(0f, 1f)
                } else 0f
                Text(
                    text = "Armazenamento: ${formatBytes(usage.usedBytes)} / ${formatBytes(usage.sizeBytes)} (${usage.usePercent}%)",
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(modifier = Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier.fillMaxWidth(),
                    color = when {
                        usage.usePercent >= 90 -> MaterialTheme.colorScheme.error
                        usage.usePercent >= 75 -> Color(0xFFF59E0B)
                        else -> MaterialTheme.colorScheme.primary
                    }
                )
            } ?: Text(
                text = "Armazenamento indisponível",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ServerEditorDialog(
    title: String,
    initialName: String,
    initialAddress: String,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit
) {
    var name by remember(initialName, initialAddress) { mutableStateOf(initialName) }
    var address by remember(initialName, initialAddress) { mutableStateOf(initialAddress) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Nome") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it },
                    label = { Text("Endereço (URL ou host)") },
                    singleLine = true
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(name, address) },
                enabled = name.isNotBlank() && address.isNotBlank()
            ) { Text("Salvar") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancelar") }
        }
    )
}

private fun formatBytes(bytes: Long): String {
    val units = listOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var index = 0
    while (value >= 1024 && index < units.lastIndex) {
        value /= 1024
        index++
    }
    return "%.1f %s".format(value, units[index])
}
