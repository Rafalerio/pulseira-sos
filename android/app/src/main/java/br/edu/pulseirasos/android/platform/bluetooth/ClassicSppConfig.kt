package br.edu.pulseirasos.android.platform.bluetooth

import br.edu.pulseirasos.android.core.serial.SerialFramingDefaults
import java.util.Locale
import java.util.UUID

/**
 * Configuração exclusiva para transporte físico Bluetooth Classic SPP/RFCOMM (HC-06).
 *
 * Separada de `BleGattConfig`:
 * - Não utiliza UUIDs de serviço, características ou descritores GATT;
 * - Utiliza por padrão o UUID universal do perfil SPP no Bluetooth SIG;
 * - Não modela baud rate UART do HC-06/Arduino UNO R3, pois a taxa serial pertence apenas ao
 *   enlace físico entre microcontrolador e módulo Bluetooth, e não ao `BluetoothSocket` Android.
 */
data class ClassicSppConfig(
    val transportIdentifier: String = DEFAULT_TRANSPORT_IDENTIFIER,
    val rfcommUuidRaw: String? = STANDARD_SPP_UUID_STRING,
    val maxFrameLineBytes: Int = SerialFramingDefaults.PROVISIONAL_DEFAULT_MAX_LINE_BYTES,
    val readBufferSizeBytes: Int = DEFAULT_READ_BUFFER_BYTES,
    val maxReconnectAttempts: Int = DEFAULT_MAX_RECONNECT_ATTEMPTS,
    val initialReconnectDelayMillis: Long = DEFAULT_INITIAL_RECONNECT_DELAY_MILLIS,
    val maxReconnectDelayMillis: Long = DEFAULT_MAX_RECONNECT_DELAY_MILLIS,
) {
    val rfcommUuid: UUID? = parseRfcommUuidOrNull(rfcommUuidRaw)

    val isConfigured: Boolean =
        rfcommUuid != null &&
            transportIdentifier.isNotBlank() &&
            maxFrameLineBytes > 0 &&
            readBufferSizeBytes > 0 &&
            maxReconnectAttempts >= 0 &&
            initialReconnectDelayMillis > 0L &&
            maxReconnectDelayMillis >= initialReconnectDelayMillis

    fun configurationSummary(): String = when {
        rfcommUuid == null -> "UUID RFCOMM SPP ausente ou inválido ($transportIdentifier)"
        transportIdentifier.isBlank() -> "Identificador do transporte SPP em branco"
        maxFrameLineBytes <= 0 || readBufferSizeBytes <= 0 -> "Tamanhos de buffer/linha inválidos para transporte SPP"
        maxReconnectAttempts < 0 || initialReconnectDelayMillis <= 0L || maxReconnectDelayMillis < initialReconnectDelayMillis ->
            "Política de reconexão SPP inválida"
        else -> "Transporte SPP pronto (UUID=$rfcommUuid, limite=${maxFrameLineBytes}B provisório)"
    }

    companion object {
        const val DEFAULT_TRANSPORT_IDENTIFIER: String = "ANDROID_CLASSIC_SPP_RFCOMM"
        const val STANDARD_SPP_UUID_STRING: String = "00001101-0000-1000-8000-00805F9B34FB"
        val STANDARD_SPP_UUID: UUID = UUID.fromString(STANDARD_SPP_UUID_STRING)

        const val DEFAULT_READ_BUFFER_BYTES: Int = 256
        const val DEFAULT_MAX_RECONNECT_ATTEMPTS: Int = 4
        const val DEFAULT_INITIAL_RECONNECT_DELAY_MILLIS: Long = 1_000L
        const val DEFAULT_MAX_RECONNECT_DELAY_MILLIS: Long = 8_000L

        private val UNCONFIGURED_SENTINELS: Set<String> = setOf(
            "",
            "UNCONFIGURED",
            "PENDING",
        )

        fun parseRfcommUuidOrNull(raw: String?): UUID? {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.uppercase(Locale.ROOT) in UNCONFIGURED_SENTINELS) return null
            return runCatching { UUID.fromString(trimmed) }.getOrNull()
        }

        /**
         * Normaliza e valida um endereço MAC Bluetooth (`XX:XX:XX:XX:XX:XX` em hex ASCII maiúsculo),
         * sem depender de `BluetoothAdapter.checkBluetoothAddress` para manter testabilidade em JVM.
         */
        fun normalizeBluetoothAddressOrNull(raw: String?): String? {
            val candidate = raw?.trim()?.uppercase(Locale.ROOT) ?: return null
            if (candidate.length != 17) return null
            if (candidate == "00:00:00:00:00:00") return null
            for (i in candidate.indices) {
                val ch = candidate[i]
                if ((i + 1) % 3 == 0) {
                    if (ch != ':') return null
                } else if (ch !in '0'..'9' && ch !in 'A'..'F') {
                    return null
                }
            }
            return candidate
        }

        fun isValidBluetoothAddress(raw: String?): Boolean =
            normalizeBluetoothAddressOrNull(raw) != null

        /**
         * Deriva de forma determinística e estável entre reinicializações o `deviceId` lógico usado no Room
         * a partir do endereço Bluetooth selecionado pelo usuário (sem digitação manual).
         *
         * Dependência de protocolo: o `BlePacketValidator` exige que o campo `device_id` enviado pelo
         * firmware da pulseira coincida com o `deviceId` associado no aplicativo. Quando o firmware real
         * do Arduino UNO R3 + HC-06 for validado em bancada, ambos devem usar o mesmo identificador.
         */
        fun deriveLogicalDeviceId(bluetoothAddress: String): String? {
            val normalized = normalizeBluetoothAddressOrNull(bluetoothAddress) ?: return null
            return "PULSEIRA-${normalized.replace(":", "")}"
        }
    }
}
