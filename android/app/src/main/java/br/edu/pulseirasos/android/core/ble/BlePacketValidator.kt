package br.edu.pulseirasos.android.core.ble

enum class BleValidationError {
    UNSUPPORTED_PROTOCOL_VERSION,
    NO_ASSOCIATED_DEVICE,
    UNASSOCIATED_DEVICE,
    INVALID_REQUIRED_FIELD,
    NON_MONOTONIC_SEQUENCE,
}

sealed interface SosPacketValidationOutcome {
    data class ValidNewEvent(val payload: BleSosEventPayload) : SosPacketValidationOutcome
    data class DuplicateEvent(val payload: BleSosEventPayload) : SosPacketValidationOutcome
    data class Rejected(val error: BleValidationError, val sanitizedReason: String) : SosPacketValidationOutcome
}

sealed interface DeviceStatusValidationOutcome {
    data class ValidStatus(val payload: BleDeviceStatusPayload) : DeviceStatusValidationOutcome
    data class Rejected(val error: BleValidationError, val sanitizedReason: String) : DeviceStatusValidationOutcome
}

/**
 * Validador semântico de pacotes BLE contra o dispositivo associado, versão de protocolo,
 * deduplicação de `eventId` e sequência monotônica (`Docs/Pulseira_SOS_Android_v1.2.md` §3.5–3.8, §7.4).
 */
class BlePacketValidator(
    private val supportedProtocolVersion: Int = BleProtocol.SUPPORTED_PROTOCOL_VERSION,
) {
    fun validateSosEvent(
        payload: BleSosEventPayload,
        associatedDeviceId: String?,
        isAlreadyPersistedEvent: Boolean,
        lastAcceptedSequenceForDevice: Long?,
    ): SosPacketValidationOutcome {
        if (payload.protocolVersion != supportedProtocolVersion) {
            return SosPacketValidationOutcome.Rejected(
                BleValidationError.UNSUPPORTED_PROTOCOL_VERSION,
                "Versão de protocolo incompatível (${payload.protocolVersion})",
            )
        }
        if (payload.deviceId.isBlank() ||
            payload.deviceId.equals("PULSEIRA-SMARTPHONE", ignoreCase = true) ||
            payload.eventId.isBlank() ||
            payload.eventId.startsWith("sos-app-") ||
            payload.sequence < 0L
        ) {
            return SosPacketValidationOutcome.Rejected(
                BleValidationError.INVALID_REQUIRED_FIELD,
                "Campos obrigatórios inválidos ou dispositivo artificial no SOS_EVENT",
            )
        }
        val expectedId = associatedDeviceId?.trim().orEmpty()
        if (expectedId.isEmpty()) {
            return SosPacketValidationOutcome.Rejected(
                BleValidationError.NO_ASSOCIATED_DEVICE,
                "Nenhuma pulseira associada; evento BLE ignorado por segurança",
            )
        }
        if (payload.deviceId != expectedId) {
            return SosPacketValidationOutcome.Rejected(
                BleValidationError.UNASSOCIATED_DEVICE,
                "Evento BLE rejeitado: originado por dispositivo não associado (${payload.deviceId})",
            )
        }
        // Regra de idempotência (v1.2 §3.6, §7.4, §13): repetição do mesmo event_id não duplica
        // sessão e recebe ACK idempotente.
        if (isAlreadyPersistedEvent) {
            return SosPacketValidationOutcome.DuplicateEvent(payload)
        }
        if (lastAcceptedSequenceForDevice != null && payload.sequence <= lastAcceptedSequenceForDevice) {
            return SosPacketValidationOutcome.Rejected(
                BleValidationError.NON_MONOTONIC_SEQUENCE,
                "Sequência BLE regressiva ou repetida para novo eventId (${payload.sequence} <= $lastAcceptedSequenceForDevice)",
            )
        }
        return SosPacketValidationOutcome.ValidNewEvent(payload)
    }

    fun validateDeviceStatus(
        payload: BleDeviceStatusPayload,
        associatedDeviceId: String?,
    ): DeviceStatusValidationOutcome {
        if (payload.protocolVersion != supportedProtocolVersion) {
            return DeviceStatusValidationOutcome.Rejected(
                BleValidationError.UNSUPPORTED_PROTOCOL_VERSION,
                "Versão incompatível em DEVICE_STATUS (${payload.protocolVersion})",
            )
        }
        if (payload.deviceId.isBlank() || payload.operationalState.isBlank()) {
            return DeviceStatusValidationOutcome.Rejected(
                BleValidationError.INVALID_REQUIRED_FIELD,
                "Campos obrigatórios ausentes em DEVICE_STATUS",
            )
        }
        if (payload.batteryPercentage != null && payload.batteryPercentage !in 0..100) {
            return DeviceStatusValidationOutcome.Rejected(
                BleValidationError.INVALID_REQUIRED_FIELD,
                "Bateria fora de faixa [0, 100] em DEVICE_STATUS",
            )
        }
        val expectedId = associatedDeviceId?.trim().orEmpty()
        if (expectedId.isEmpty()) {
            return DeviceStatusValidationOutcome.Rejected(
                BleValidationError.NO_ASSOCIATED_DEVICE,
                "DEVICE_STATUS ignorado: nenhuma pulseira associada",
            )
        }
        if (payload.deviceId != expectedId) {
            return DeviceStatusValidationOutcome.Rejected(
                BleValidationError.UNASSOCIATED_DEVICE,
                "DEVICE_STATUS rejeitado: dispositivo não associado (${payload.deviceId})",
            )
        }
        return DeviceStatusValidationOutcome.ValidStatus(payload)
    }
}
