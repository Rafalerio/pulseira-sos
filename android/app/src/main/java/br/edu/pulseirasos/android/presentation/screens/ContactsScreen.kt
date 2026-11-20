package br.edu.pulseirasos.android.presentation.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import br.edu.pulseirasos.android.presentation.ui.BadgeTone
import br.edu.pulseirasos.android.presentation.ui.InfoRow
import br.edu.pulseirasos.android.presentation.ui.SectionCard
import br.edu.pulseirasos.android.presentation.ui.StatusBadge
import br.edu.pulseirasos.android.presentation.viewmodel.ContactsUiState

@Composable
fun ContactsScreen(
    uiState: ContactsUiState,
    onSaveContact: (name: String, phoneE164: String, optIn: Boolean, isPrimary: Boolean) -> Unit,
    onSetPrimary: (contactId: String) -> Unit,
    onRemoveContact: (contactId: String) -> Unit,
    onTestMockGateway: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var nameInput by remember { mutableStateOf("") }
    var phoneInput by remember { mutableStateOf("+55") }
    var optIn by remember { mutableStateOf(true) }
    var primary by remember { mutableStateOf(true) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Contatos de Emergência", style = MaterialTheme.typography.titleLarge)

        SectionCard(
            title = "Gateway de Notificação",
            badge = {
                StatusBadge(
                    label = if (uiState.isDemoMode) "Mock / DEMO" else "Não configurado",
                    tone = BadgeTone.WARNING,
                )
            },
        ) {
            Text(
                text = "O envio real via WhatsApp Cloud API pertence exclusivamente ao backend confiável. Credenciais da Meta não ficam neste aplicativo.",
                style = MaterialTheme.typography.bodyMedium,
            )
            OutlinedButton(
                onClick = onTestMockGateway,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Testar canal simulado (Mock / DEMO)")
            }
        }

        SectionCard(title = "Cadastrar Contato (Room)") {
            OutlinedTextField(
                value = nameInput,
                onValueChange = { nameInput = it },
                label = { Text("Nome do contato") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = phoneInput,
                onValueChange = { phoneInput = it },
                label = { Text("Telefone E.164 (ex.: +5511999990001)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = optIn, onCheckedChange = { optIn = it })
                Text("Contato autorizou receber alertas (opt-in)", style = MaterialTheme.typography.bodyMedium)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = primary, onCheckedChange = { primary = it })
                Text("Definir como contato principal", style = MaterialTheme.typography.bodyMedium)
            }
            Button(
                onClick = {
                    onSaveContact(nameInput, phoneInput, optIn, primary)
                    if (nameInput.isNotBlank()) {
                        nameInput = ""
                        phoneInput = "+55"
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Salvar contato local")
            }
            if (uiState.feedbackMessage != null) {
                Text(
                    text = uiState.feedbackMessage,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        SectionCard(title = "Contatos Salvos (${uiState.contacts.size})") {
            if (uiState.contacts.isEmpty()) {
                Text("Nenhum contato cadastrado localmente.", style = MaterialTheme.typography.bodyMedium)
            } else {
                uiState.contacts.forEach { contact ->
                    SectionCard(
                        title = contact.name,
                        badge = {
                            StatusBadge(
                                label = if (contact.isPrimary) "Principal" else "Secundário",
                                tone = if (contact.isPrimary) BadgeTone.OK else BadgeTone.INFO,
                            )
                        },
                    ) {
                        InfoRow("Telefone (E.164)", contact.phoneE164)
                        InfoRow(
                            "Verificação backend",
                            if (contact.isVerified) "Verificado" else "Pendente (exclusivo backend)",
                        )
                        InfoRow("Opt-in", if (contact.notificationOptIn) "Sim" else "Não")
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (!contact.isPrimary) {
                                OutlinedButton(
                                    onClick = { onSetPrimary(contact.contactId) },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("Tornar principal")
                                }
                            }
                            OutlinedButton(
                                onClick = { onRemoveContact(contact.contactId) },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Remover")
                            }
                        }
                    }
                }
            }
        }
    }
}
