# Camada de Framing Serial (`core/serial`) — Bluetooth Classic SPP

> **Contexto:** Tarefa 02 da branch `feat/bluetooth-classic-spp` (referência arquitetural: [`Docs/ADR_BLUETOOTH_CLASSIC_SPP.md`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/Docs/ADR_BLUETOOTH_CLASSIC_SPP.md)).  
> **Escopo:** Enquadramento binário delimitado por linha em Kotlin puro (`br.edu.pulseirasos.android.core.serial`), 100% independente de Android Framework, `BluetoothSocket`, hardware, Room ou JSON.

---

## 1. Componentes Implementados

| Arquivo | Símbolo | Responsabilidade |
| :--- | :--- | :--- |
| [`SerialFramingModels.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/core/serial/SerialFramingModels.kt) | `SerialFramingDefaults`, `SerialFrameResult`, `SerialFrameEncodeResult`, `SerialFrameEncodingException` | Constantes de delimitador (`LF = 0x0A`, `CR = 0x0D`), limite padrão provisório configurável (`256` bytes úteis) e tipos determinísticos de resultado/erro. |
| [`SerialFrameDecoder.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/core/serial/SerialFrameDecoder.kt) | `SerialFrameDecoder` | Reconstrói mensagens completas a partir de leituras arbitrárias de bytes (`feed`), remove `LF` e eventual `CR` imediatamente anterior (`CRLF`), descarta linhas excedentes com segurança e limpa estado em `onStreamClosed()` / `reset()`. |
| [`SerialFrameEncoder.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/core/serial/SerialFrameEncoder.kt) | `SerialFrameEncoder` | Prepara payloads já codificados para envio serial adicionando exatamente um `LF` (`0x0A`) ao final, rejeitando payload vazio, excedente ou com `CR`/`LF` internos. |

---

## 2. Regras de Framing e Limite Provisório

1. **Delimitadores:**
   - **Recepção (`SerialFrameDecoder`):** delimitado por `LF` (`0x0A`), aceitando `CRLF` (`0x0D 0x0A`) com remoção exclusiva do `CR` imediatamente anterior ao `LF` (mesmo quando `CR` e `LF` chegam em chamadas `feed` distintas). Um `CR` isolado seguido de qualquer outro byte é preservado no payload.
   - **Transmissão (`SerialFrameEncoder`):** acrescenta exatamente um `LF` (`0x0A`) e **nunca** acrescenta `CR`. Rejeita payloads que contenham `0x0A` ou `0x0D` (`CONTAINS_LINE_DELIMITER`) para evitar injeção de múltiplas linhas.
2. **Fragmentação, concatenação e linhas vazias:**
   - Suporta entrega byte a byte, mensagens quebradas entre múltiplos chunks e múltiplas mensagens concatenadas em um único `feed(...)`, mantendo ordem FIFO rigorosa.
   - Linhas vazias (`\n` ou `\r\n`) não geram quadros.
3. **Limite configurável provisório (`maxLineBytes = 256`):**
   - O limite contabiliza apenas os bytes úteis de conteúdo (sem `LF` e sem o `CR` opcional de `CRLF`).
   - O valor padrão `256` bytes é **provisório** para o transporte SPP e **não** reaproveita o limite GATT de `244` bytes; ele ainda exige validação frente ao firmware e aos buffers UART/SRAM do Arduino UNO R3 (`ATmega328P`).
4. **Proteção contra linha excedente (`FRAME_TOO_LARGE`):**
   - O decoder usa um único `ByteArray(maxLineBytes)` fixo — nunca aloca dinamicamente por ruído sem `LF`.
   - Ao atingir `maxLineBytes + 1` bytes antes de `LF`, zera o buffer parcial, emite **um único** `SerialFrameResult.Rejected(FRAME_TOO_LARGE)` e descarta bytes em $O(1)$ até o próximo `LF`, retomando normalmente na linha seguinte sem contaminá-la.
5. **Encerramento e reset (`onStreamClosed()` / `reset()`):**
   - Ao ocorrer EOF ou desconexão física, `onStreamClosed()` descarta qualquer linha incompleta sem `LF`, zera o buffer e limpa eventual estado de descarte (`discardingOversizedLine = false`), garantindo uma sessão limpa na próxima conexão.

---

## 3. Como o Resultado Será Encaminhado ao Codec JSON na Próxima Etapa

Na etapa seguinte (transporte SPP + integração de codec):

1. **Fluxo RX (Arduino → Android):**
   - O futuro `ClassicSppTransport` lerá blocos de bytes do `BluetoothSocket.inputStream` e chamará `serialFrameDecoder.feed(readBuffer, offset = 0, byteCount = bytesRead)`.
   - Para cada `SerialFrameResult.Frame(payload)` emitido, o `payload: ByteArray` conterá **apenas** os bytes do JSON (já sem `\n` e sem `\r` final), prontos para validação de UTF-8 estrito e parsing no codec JSON.
   - **Ponto de atenção no codec atual ([`BlePacketCodec.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/core/ble/BlePacketCodec.kt)):** atualmente o método público `BlePacketCodec.decodeNotification(role: BleCharacteristicRole, rawBytes: ByteArray)` depende obrigatoriamente de `BleCharacteristicRole` (`SOS_EVENT` vs `DEVICE_STATUS`), um conceito herdado das características GATT do BLE, além de adotar `maxPayloadBytes = 244`. Como o enlace serial RFCOMM multiplexa todas as mensagens no mesmo stream sem características GATT, a próxima etapa precisará adicionar ao codec um ponto de entrada livre de papel GATT (ex.: `decodeInboundLine(rawBytes: ByteArray)`), roteando internamente pelo campo JSON `"message_type"` (`"SOS_TRIGGER"` vs `"DEVICE_STATUS"`), e alinhar o limite máximo aceito pelo codec ao `maxLineBytes` configurado para o canal SPP.
   - Eventos `SerialFrameResult.Rejected(FRAME_TOO_LARGE)` devem ser apenas registrados em diagnóstico técnico sem derrubar o loop de leitura nem abortar a conexão.
2. **Fluxo TX (Android → Arduino):**
   - O coordenador continuará chamando `codec.encodeAck(command)` para obter o `ByteArray` JSON em UTF-8 (sem delimitador).
   - O transporte SPP passará esses bytes por `serialFrameEncoder.encodeToResult(ackJsonBytes)` para anexar exatamente um `\n` (`0x0A`) e enviá-los ao `BluetoothSocket.outputStream` com `flush()`.
