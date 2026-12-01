package br.edu.pulseirasos.android.platform.bluetooth

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/**
 * Abstração mínima de socket RFCOMM para isolar `android.bluetooth.BluetoothSocket`
 * e permitir testes determinísticos em JVM sem hardware físico.
 */
interface ClassicSppSocket : Closeable {
    val inputStream: InputStream
    val outputStream: OutputStream
    val isConnected: Boolean

    @Throws(IOException::class)
    fun connect()

    override fun close()
}

enum class ClassicBluetoothBondState {
    BONDED,
    NOT_BONDED,
    UNKNOWN,
}

/**
 * Abstração do ambiente Bluetooth local responsável por permissão, estado do adaptador,
 * consulta de vínculo (pareamento prévio) e abertura de socket RFCOMM SPP.
 */
interface ClassicBluetoothEnvironment {
    fun hasConnectPermission(): Boolean
    fun isBluetoothSupported(): Boolean
    fun isBluetoothEnabled(): Boolean

    @Throws(SecurityException::class)
    fun getBondState(normalizedMacAddress: String): ClassicBluetoothBondState

    @Throws(IOException::class, SecurityException::class)
    fun createRfcommSocket(normalizedMacAddress: String, serviceUuid: UUID): ClassicSppSocket
}
