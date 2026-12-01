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

## 3. Integração Efetiva na Pilha Android Classic SPP

Os componentes de framing serial já estão integrados ao restante da pilha SPP no aplicativo:

1. **Fluxo RX (Arduino → HC-06 → Android):**
   - [`AndroidClassicSppTransport.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/platform/bluetooth/AndroidClassicSppTransport.kt) lê blocos do `InputStream` do `BluetoothSocket` em `Dispatchers.IO` e chama `serialFrameDecoder.feed(readBuffer, offset = 0, byteCount = bytesRead)`.
   - Cada `SerialFrameResult.Frame(payload)` é emitido em `inboundNotifications` com `role = null`, sem depender de características GATT.
   - O [`BleSosCoordinator.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/core/ble/BleSosCoordinator.kt) encaminha quadros sem papel GATT para [`BlePacketCodec.decodeInboundFrame(rawBytes)`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/core/ble/BlePacketCodec.kt), que valida UTF-8 estrito, JSON plano, chaves geográficas proibidas e limite serial provisório de **256 bytes** (mantendo `244` bytes isolado apenas no legado GATT `decodeNotification`), roteando por `"message_type"`.
   - Eventos `SerialFrameResult.Rejected(FRAME_TOO_LARGE)` atualizam diagnóstico técnico sem derrubar o loop de leitura nem encerrar o socket RFCOMM.
2. **Fluxo TX (Android → HC-06 → Arduino):**
   - O coordenador chama `codec.encodeAck(command)` (somente após `saveEvent` no Room) para obter o JSON UTF-8 sem delimitador.
   - O `AndroidClassicSppTransport` enquadra via `serialFrameEncoder.encodeToResult(payload)` adicionando exatamente um `\n` (`0x0A`) e escreve no `OutputStream` com `flush()` protegido por `Mutex`.
3. **Validação pendente em hardware real:**
   - Embora toda a integração Android (`AppContainer`, `BleMonitorForegroundService` e `DeviceScreen`) já utilize a pilha SPP com cobertura unitária automatizada, o limite de **256 bytes** por linha continua **provisório** até validação prática no Arduino UNO R3 + HC-06.
