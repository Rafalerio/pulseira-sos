package br.edu.pulseirasos.android.presentation.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import br.edu.pulseirasos.android.domain.model.EmergencyContact
import br.edu.pulseirasos.android.presentation.theme.SosBorder
import br.edu.pulseirasos.android.presentation.theme.SosBrandBorder
import br.edu.pulseirasos.android.presentation.theme.SosBrandSoft
import br.edu.pulseirasos.android.presentation.theme.SosRed
import br.edu.pulseirasos.android.presentation.theme.SosTextPrimary
import br.edu.pulseirasos.android.presentation.theme.SosTextSecondary
import br.edu.pulseirasos.android.presentation.ui.BadgeTone
import br.edu.pulseirasos.android.presentation.ui.ConfirmActionDialog
import br.edu.pulseirasos.android.presentation.ui.EmptyStateCard
import br.edu.pulseirasos.android.presentation.ui.ExpandableTechnicalSection
import br.edu.pulseirasos.android.presentation.ui.FeedbackBanner
import br.edu.pulseirasos.android.presentation.ui.InfoRow
import br.edu.pulseirasos.android.presentation.ui.PrimaryActionButton
import br.edu.pulseirasos.android.presentation.ui.SecondaryActionButton
import br.edu.pulseirasos.android.presentation.ui.SectionCard
import br.edu.pulseirasos.android.presentation.ui.StatusBadge
import br.edu.pulseirasos.android.presentation.viewmodel.ContactsUiState

@Composable
fun ContactsScreen(
    uiState: ContactsUiState,
    onSaveContact: (
        name: String,
        phoneE164: String,
        optIn: Boolean,
        isPrimary: Boolean,
        existingContactId: String?,
    ) -> Unit,
    onSetPrimary: (contactId: String) -> Unit,
    onRemoveContact: (contactId: String) -> Unit,
    onTestMockGateway: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var editingContactId by remember { mutableStateOf<String?>(null) }
    var nameInput by remember { mutableStateOf("") }
    var phoneInput by remember { mutableStateOf("+55") }
    var optIn by remember { mutableStateOf(true) }
    var primary by remember { mutableStateOf(true) }
    var contactPendingRemoval by remember { mutableStateOf<EmergencyContact?>(null) }

    val isEditing = editingContactId != null

    fun resetForm() {
        editingContactId = null
        nameInput = ""
        phoneInput = "+55"
        optIn = true
        primary = uiState.contacts.isEmpty()
    }

    ConfirmActionDialog(
        visible = contactPendingRemoval != null,
        title = "Remover contato de emergência?",
        message = "Deseja remover \"${contactPendingRemoval?.name.orEmpty()}\" da sua lista de pessoas de confiança?",
        confirmLabel = "Remover contato",
        onConfirm = {
            contactPendingRemoval?.let { target ->
                if (editingContactId == target.contactId) {
                    resetForm()
                }
                onRemoveContact(target.contactId)
            }
            contactPendingRemoval = null
        },
        onDismiss = { contactPendingRemoval = null },
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Contatos de emergência", style = MaterialTheme.typography.titleLarge, color = SosTextPrimary)

        SectionCard(
            title = "Quem recebe ajuda no SOS",
            icon = Icons.Rounded.Notifications,
            badge = {
                StatusBadge(
                    label = if (uiState.isDemoMode) "Envio simulado (Demo)" else "Servidor em integração",
                    tone = if (uiState.isDemoMode) BadgeTone.DEMO else BadgeTone.INFO,
                )
            },
        ) {
            Text(
                text = "O contato marcado como principal é a primeira pessoa considerada quando uma emergência é registrada. " +
                    "O envio automático externo de mensagens é feito pelo servidor do Pulseira SOS, nunca diretamente pelo aparelho sem o backend.",
                style = MaterialTheme.typography.bodyMedium,
                color = SosTextSecondary,
            )
        }

        SectionCard(
            title = if (isEditing) "Editar contato de emergência" else "Adicionar novo contato",
            subtitle = "Campos marcados com * são obrigatórios",
            icon = if (isEditing) Icons.Rounded.Edit else Icons.Rounded.Add,
        ) {
            OutlinedTextField(
                value = nameInput,
                onValueChange = { nameInput = it },
                label = { Text("Nome completo ou apelido *") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = phoneInput,
                onValueChange = { phoneInput = it },
                label = { Text("Telefone com DDI e DDD * (ex.: +5511999990001)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = "Formato internacional com + e DDD, sem espaços ou parênteses. Exemplo para São Paulo: +5511999990001.",
                style = MaterialTheme.typography.bodySmall,
                color = SosTextSecondary,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = optIn, onCheckedChange = { optIn = it })
                Text(
                    text = "Esta pessoa concordou em receber alertas de emergência",
                    style = MaterialTheme.typography.bodyMedium,
                    color = SosTextPrimary,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = primary, onCheckedChange = { primary = it })
                Text(
                    text = "Definir como contato principal",
                    style = MaterialTheme.typography.bodyMedium,
                    color = SosTextPrimary,
                )
            }
            PrimaryActionButton(
                text = if (isEditing) "Salvar alterações" else "Salvar contato",
                onClick = {
                    val trimmedName = nameInput.trim()
                    val trimmedPhone = phoneInput.trim()
                    val validBeforeSubmit = trimmedName.isNotBlank() && EmergencyContact.isValidE164(trimmedPhone)
                    onSaveContact(nameInput, phoneInput, optIn, primary, editingContactId)
                    if (validBeforeSubmit) {
                        resetForm()
                    }
                },
            )
            if (isEditing) {
                SecondaryActionButton(
                    text = "Cancelar edição",
                    onClick = { resetForm() },
                )
            }
            FeedbackBanner(message = uiState.feedbackMessage, tone = BadgeTone.INFO)
        }

        SectionCard(
            title = "Contatos configurados (${uiState.contacts.size})",
            icon = Icons.Rounded.Contacts,
        ) {
            if (uiState.contacts.isEmpty()) {
                EmptyStateCard(
                    icon = Icons.Rounded.Contacts,
                    title = "Nenhum contato configurado",
                    description = "Adicione pelo menos um contato principal acima para definir quem deve acompanhar uma emergência.",
                )
            } else {
                uiState.contacts.forEach { contact ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = if (contact.isPrimary) SosBrandSoft.copy(alpha = 0.55f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                        border = BorderStroke(1.dp, if (contact.isPrimary) SosBrandBorder else SosBorder),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = contact.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = SosTextPrimary,
                                    modifier = Modifier.weight(1f),
                                )
                                StatusBadge(
                                    label = if (contact.isPrimary) "Principal" else "Secundário",
                                    tone = if (contact.isPrimary) BadgeTone.OK else BadgeTone.NEUTRAL,
                                    icon = if (contact.isPrimary) Icons.Rounded.Star else Icons.Rounded.Contacts,
                                )
                            }
                            InfoRow("Telefone", contact.phoneE164)
                            InfoRow(
                                "Autorização de alertas",
                                if (contact.notificationOptIn) "Confirmada" else "Não autorizada",
                            )
                            InfoRow(
                                "Validação no servidor",
                                if (contact.isVerified) "Confirmado" else "Aguardando integração do servidor",
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        editingContactId = contact.contactId
                                        nameInput = contact.name
                                        phoneInput = contact.phoneE164
                                        optIn = contact.notificationOptIn
                                        primary = contact.isPrimary
                                    },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(999.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Edit,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text("  Editar")
                                }
                                OutlinedButton(
                                    onClick = { contactPendingRemoval = contact },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(999.dp),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = SosRed),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Delete,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text("  Remover")
                                }
                            }
                            if (!contact.isPrimary) {
                                SecondaryActionButton(
                                    text = "Definir como contato principal",
                                    icon = Icons.Rounded.Star,
                                    onClick = { onSetPrimary(contact.contactId) },
                                )
                            }
                        }
                    }
                }
            }
        }

        ExpandableTechnicalSection(
            title = "Diagnóstico do canal de mensagens",
            subtitle = "Ensaio local sem envio real para WhatsApp ou SMS",
        ) {
            Text(
                text = "As credenciais da API oficial de mensagens permanecem exclusivamente no servidor. Use o botão abaixo apenas para testar o retorno simulado local.",
                style = MaterialTheme.typography.bodySmall,
                color = SosTextSecondary,
            )
            SecondaryActionButton(
                text = "Testar canal simulado (Demo)",
                icon = Icons.Rounded.Science,
                onClick = onTestMockGateway,
            )
        }
    }
}
