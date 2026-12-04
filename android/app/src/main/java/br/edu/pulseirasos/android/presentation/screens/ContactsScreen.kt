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
        email: String,
    ) -> Unit,
    onSetPrimary: (contactId: String) -> Unit,
    onRemoveContact: (contactId: String) -> Unit,
    onTestMockGateway: () -> Unit,
    modifier: Modifier = Modifier,
    onRequestPhoneVerification: (contactId: String) -> Unit = {},
    onConfirmPhoneVerification: (contactId: String, code: String) -> Unit = { _, _ -> },
) {
    var editingContactId by remember { mutableStateOf<String?>(null) }
    var nameInput by remember { mutableStateOf("") }
    var emailInput by remember { mutableStateOf("") }
    var phoneInput by remember { mutableStateOf("") }
    var optIn by remember { mutableStateOf(true) }
    var primary by remember { mutableStateOf(true) }
    var contactPendingRemoval by remember { mutableStateOf<EmergencyContact?>(null) }

    val isEditing = editingContactId != null

    fun resetForm() {
        editingContactId = null
        nameInput = ""
        emailInput = ""
        phoneInput = ""
        optIn = true
        primary = uiState.contacts.isEmpty()
    }

    ConfirmActionDialog(
        visible = contactPendingRemoval != null,
        title = "Remover contato?",
        message = "Deseja remover \"${contactPendingRemoval?.name.orEmpty()}\" da sua lista de emergência?",
        confirmLabel = "Remover",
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
            title = "Quem será avisado",
            icon = Icons.Rounded.Notifications,
            badge = {
                StatusBadge(
                    label = when {
                        uiState.isDemoMode -> "Simulação Demo"
                        uiState.isRealBackendConfigured -> "Verificação ativa"
                        else -> "Integração em curso"
                    },
                    tone = when {
                        uiState.isDemoMode -> BadgeTone.DEMO
                        uiState.isRealBackendConfigured -> BadgeTone.OK
                        else -> BadgeTone.INFO
                    },
                )
            },
        ) {
            Text(
                text = "Somente contatos autorizados com e-mail verificado por código recebem os alertas reais de emergência pela pulseira.",
                style = MaterialTheme.typography.bodyMedium,
                color = SosTextSecondary,
            )
        }

        SectionCard(
            title = if (isEditing) "Editar contato" else "Adicionar contato",
            icon = if (isEditing) Icons.Rounded.Edit else Icons.Rounded.Add,
        ) {
            OutlinedTextField(
                value = nameInput,
                onValueChange = { nameInput = it },
                label = { Text("Nome *") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = emailInput,
                onValueChange = { emailInput = it },
                label = { Text("E-mail para alertas *") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = phoneInput,
                onValueChange = { phoneInput = it },
                label = { Text("Telefone opcional (+55 e DDD)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = "O alerta de emergência e o link privado são enviados automaticamente para o e-mail verificado do contato.",
                style = MaterialTheme.typography.bodySmall,
                color = SosTextSecondary,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = optIn, onCheckedChange = { optIn = it })
                Text(
                    text = "Autorizou receber alertas",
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
                    text = "Contato principal",
                    style = MaterialTheme.typography.bodyMedium,
                    color = SosTextPrimary,
                )
            }
            PrimaryActionButton(
                text = if (isEditing) "Salvar alterações" else "Salvar contato",
                onClick = {
                    val trimmedName = nameInput.trim()
                    val trimmedEmail = emailInput.trim().lowercase()
                    val trimmedPhone = phoneInput.trim()
                    val validEmailOrLegacyPhone = EmergencyContact.isValidEmail(trimmedEmail) ||
                        (trimmedEmail.isEmpty() && EmergencyContact.isValidE164(trimmedPhone))
                    val validOptionalPhone = trimmedPhone.isEmpty() || EmergencyContact.isValidE164(trimmedPhone)
                    val validBeforeSubmit = trimmedName.isNotBlank() && validEmailOrLegacyPhone && validOptionalPhone
                    onSaveContact(nameInput, phoneInput, optIn, primary, editingContactId, emailInput)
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
            title = "Contatos salvos (${uiState.contacts.size})",
            icon = Icons.Rounded.Contacts,
        ) {
            if (uiState.contacts.isEmpty()) {
                EmptyStateCard(
                    icon = Icons.Rounded.Contacts,
                    title = "Nenhum contato cadastrado",
                    description = "Adicione uma pessoa de confiança acima.",
                )
            } else {
                uiState.contacts.forEach { contact ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = if (contact.isPrimary) SosBrandSoft.copy(alpha = 0.55f) else MaterialTheme.colorScheme.surfaceVariant.copy(
                            alpha = 0.4f
                        ),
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
                            if (contact.email.isNotBlank()) {
                                InfoRow("E-mail", contact.email)
                            }
                            if (contact.phoneE164.isNotBlank()) {
                                InfoRow("Telefone", contact.phoneE164)
                            }
                            InfoRow(
                                "Autorização",
                                if (contact.notificationOptIn) "Confirmada" else "Pendente",
                            )
                            InfoRow(
                                "Verificação do e-mail",
                                when {
                                    contact.isVerified -> "Verificado"
                                    !contact.notificationOptIn -> "Requer autorização acima"
                                    else -> "Pendente de código"
                                },
                            )
                            val pendingChallenge = uiState.pendingVerificationByContactId[contact.contactId]
                            var otpCodeInput by remember(contact.contactId, pendingChallenge?.verificationId) {
                                mutableStateOf("")
                            }
                            if (!uiState.isDemoMode && contact.notificationOptIn && !contact.isVerified) {
                                if (pendingChallenge != null) {
                                    OutlinedTextField(
                                        value = otpCodeInput,
                                        onValueChange = { next ->
                                            otpCodeInput = next.filter { ch -> ch.isDigit() }.take(6)
                                        },
                                        label = { Text("Código de 6 dígitos") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        PrimaryActionButton(
                                            text = "Confirmar código",
                                            enabled = !uiState.isVerificationBusy && otpCodeInput.length == 6,
                                            modifier = Modifier.weight(1f),
                                            onClick = {
                                                onConfirmPhoneVerification(contact.contactId, otpCodeInput)
                                            },
                                        )
                                        SecondaryActionButton(
                                            text = "Reenviar",
                                            enabled = !uiState.isVerificationBusy,
                                            modifier = Modifier.weight(1f),
                                            onClick = { onRequestPhoneVerification(contact.contactId) },
                                        )
                                    }
                                } else {
                                    SecondaryActionButton(
                                        text = if (uiState.isRealBackendConfigured) {
                                            "Enviar código por e-mail"
                                        } else {
                                            "Verificar e-mail (requer servidor)"
                                        },
                                        enabled = !uiState.isVerificationBusy,
                                        onClick = { onRequestPhoneVerification(contact.contactId) },
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        editingContactId = contact.contactId
                                        nameInput = contact.name
                                        emailInput = contact.email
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
                                    text = "Tornar principal",
                                    icon = Icons.Rounded.Star,
                                    onClick = { onSetPrimary(contact.contactId) },
                                )
                            }
                        }
                    }
                }
            }
        }

        if (uiState.isDemoMode) {
            ExpandableTechnicalSection(
                title = "Teste do canal (Modo Demo)",
                subtitle = "Simulação local sem envio real",
            ) {
                SecondaryActionButton(
                    text = "Testar canal simulado",
                    icon = Icons.Rounded.Science,
                    onClick = onTestMockGateway,
                )
            }
        }
    }
}
