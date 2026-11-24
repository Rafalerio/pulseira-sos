package br.edu.pulseirasos.android.core.ble

import java.util.UUID

/**
 * Contrato lógico e semântico BLE conforme `Docs/Pulseira_SOS_Android_v1.2.md` §3.3–3.6 e §16.
 *
 * RESTRIÇÕES ARQUITETURAIS OBRIGATÓRIAS (v1.2):
 * 1. O Arduino Uno R3 (ATmega328P) não possui BLE integrado; o módulo BLE externo (Peripheral /
 *    GATT Server com suporte a Notify e Write) ainda não foi selecionado.
 * 2. UUIDs reais ainda não foram definidos: NENHUM UUID de produção é inventado neste arquivo.
 * 3. NÃO existe característica de localização no BLE: nenhuma coordenada é gerada ou transmitida
 *    pela pulseira.
 * 4. O ACK BLE confirma no máximo `LOCAL_PERSISTED` (recebido, validado e persistido no Room),
 *    nunca criação remota de sessão ou entrega de alerta externo.
 */
object BleProtocol {
    const val SUPPORTED_PROTOCOL_VERSION: Int = 1
    const val MIN_PAYLOAD_BYTES: Int = 8
    const val MAX_PAYLOAD_BYTES: Int = 244
    const val MAX_IDENTIFIER_LENGTH: Int = 64

    const val MSG_TYPE_SOS_TRIGGER: String = "SOS_TRIGGER"
    const val MSG_TYPE_DEVICE_STATUS: String = "DEVICE_STATUS"
    const val MSG_TYPE_ACK: String = "ACK"

    /** Descriptor padrão Bluetooth SIG (0x2902) para habilitar notificações GATT (CCCD). */
    const val CLIENT_CHARACTERISTIC_CONFIG_UUID: String = "00002902-0000-1000-8000-00805f9b34fb"

    private val UNCONFIGURED_SENTINELS: Set<String> = setOf(
        "",
        "UNCONFIGURED",
        "DEMO_MOCK_UNCONFIGURED",
        "PENDING",
    )

    fun parseConfiguredUuidOrNull(raw: String?): UUID? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.uppercase() in UNCONFIGURED_SENTINELS) return null
        return runCatching { UUID.fromString(trimmed) }.getOrNull()
    }
}

/**
 * Papéis lógicos de características do `SOS_SERVICE` (`v1.2 §3.4`).
 * Inclui exclusivamente evento SOS, status da placa e comando de ACK/controle.
 */
enum class BleCharacteristicRole {
    SOS_EVENT,
    DEVICE_STATUS,
    APP_COMMAND,
}

/**
 * Configuração injetável dos UUIDs GATT físicos (`v1.2 §3.4` e `§16`).
 * Permanece `isConfigured == false` enquanto o módulo BLE externo e o contrato de firmware
 * não definirem os 4 UUIDs oficiais.
 */
data class BleGattConfig(
    val serviceUuidRaw: String? = null,
    val sosEventCharUuidRaw: String? = null,
    val deviceStatusCharUuidRaw: String? = null,
    val appCommandCharUuidRaw: String? = null,
) {
    val serviceUuid: UUID? = BleProtocol.parseConfiguredUuidOrNull(serviceUuidRaw)
    val sosEventCharacteristicUuid: UUID? = BleProtocol.parseConfiguredUuidOrNull(sosEventCharUuidRaw)
    val deviceStatusCharacteristicUuid: UUID? = BleProtocol.parseConfiguredUuidOrNull(deviceStatusCharUuidRaw)
    val appCommandCharacteristicUuid: UUID? = BleProtocol.parseConfiguredUuidOrNull(appCommandCharUuidRaw)

    val isConfigured: Boolean =
        serviceUuid != null &&
            sosEventCharacteristicUuid != null &&
            deviceStatusCharacteristicUuid != null &&
            appCommandCharacteristicUuid != null

    fun missingElementsSummary(): String {
        val missing = buildList {
            if (serviceUuid == null) add("SOS_SERVICE")
            if (sosEventCharacteristicUuid == null) add("SOS_EVENT")
            if (deviceStatusCharacteristicUuid == null) add("DEVICE_STATUS")
            if (appCommandCharacteristicUuid == null) add("APP_COMMAND")
        }
        return if (missing.isEmpty()) {
            "Contrato GATT configurado"
        } else {
            "Pendentes de hardware/firmware: ${missing.joinToString(", ")} (módulo BLE externo do Uno R3 ainda não selecionado)"
        }
    }
}

/**
 * Modelo semântico de acionamento SOS (`v1.2 §3.5`).
 * Zero campos geográficos ou de relógio não confiável.
 */
data class BleSosEventPayload(
    val protocolVersion: Int,
    val deviceId: String,
    val eventId: String,
    val sequence: Long,
)

/**
 * Modelo semântico de status do dispositivo (`v1.2 §3.4`).
 * `batteryPercentage` é opcional (`null` quando o protótipo Uno R3 não possui sensor de bateria).
 */
data class BleDeviceStatusPayload(
    val protocolVersion: Int,
    val deviceId: String,
    val operationalState: String,
    val firmwareVersion: String? = null,
    val batteryPercentage: Int? = null,
)

enum class BleAckStatus {
    LOCAL_PERSISTED,
    DUPLICATE_PERSISTED,
}

/**
 * Comando semântico de ACK correlacionado ao `eventId` (`v1.2 §3.6` e `§13.1`).
 */
data class BleAckCommand(
    val protocolVersion: Int = BleProtocol.SUPPORTED_PROTOCOL_VERSION,
    val eventId: String,
    val status: BleAckStatus,
)
