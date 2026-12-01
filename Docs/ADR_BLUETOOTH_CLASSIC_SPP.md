# ADR — Migração do Transporte Físico de BLE GATT para Bluetooth Classic SPP/RFCOMM

- **Status:** Implementado no Software Android (Pendente de Validação em Hardware Real UNO R3 + HC-06)
- **Data:** 2026-12-01
- **Repositório / Branch de referência:** `Rafalerio/pulseira-sos` (`feat/android-classic-spp-integration`)
- **Escopo deste repositório:** Software Android nativo em Kotlin, contratos/regras Firebase e portal web. Hardware, eletrônica e firmware da pulseira são dependências externas de integração.
- **Documentos impactados/substituídos no transporte físico:** substitui as seções exclusivas de transporte físico BLE GATT e características GATT em [`Docs/Pulseira_SOS_Android_v1.2.md`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/Docs/Pulseira_SOS_Android_v1.2.md) e [`Docs/Pulseira_SOS_Hardware_BLE_Etapa03.md`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/Docs/Pulseira_SOS_Hardware_BLE_Etapa03.md). Preserva integralmente a arquitetura v1.2 de localização exclusiva do smartphone, máquina de estados SOS, Room/Outbox e contratos Firebase.

> [!NOTE]
> Este ADR diferencia explicitamente **o que já está implementado e testado por suítes JVM/compilação no aplicativo Android**, **propostas de contrato serial pendentes de validação com o firmware** (incluindo o limite provisório de **256 bytes** por linha) e **decisões em aberto que exigem definição humana e teste real em bancada com HC-06**.

---

## 1. Contexto e Motivação da Decisão

### 1.1 Contexto físico vigente

- **Hardware da pulseira (externo ao repositório):** **Arduino UNO R3 (ATmega328P)** acoplado ao módulo **HC-06**.
- **Aplicativo:** Android nativo em Kotlin (`minSdk = 26`, `targetSdk = 35`), utilizando `AndroidClassicSppTransport` (`BluetoothSocket` RFCOMM) como transporte físico padrão no `AppContainer`, além de `SerialFrameDecoder`/`SerialFrameEncoder`, `ReferenceJsonBlePacketCodec` (com `decodeInboundFrame`), `BlePacketValidator`, `BleSosCoordinator`, Room (`PulseiraSosDatabase` v3), Outbox (`pending_operations`), simulador `DEMO / MOCK`, serviços em primeiro plano e integração backend.
- **Papel do smartphone e da pulseira (invariante v1.2):** o smartphone permanece com o usuário. A pulseira atua apenas como disparador físico de emergência (`SOS_TRIGGER`) e emissor espontâneo de status técnico (`DEVICE_STATUS`). Toda captura de coordenadas ocorre **exclusivamente no smartphone Android** durante uma sessão SOS ativa.

### 1.2 Por que o transporte BLE GATT foi substituído no aplicativo

Anteriormente, o único adaptador físico no código era [`AndroidBleGattAdapter.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/platform/ble/AndroidBleGattAdapter.kt) (`BluetoothDevice.TRANSPORT_LE` + 4 UUIDs `"UNCONFIGURED"` em `BleGattConfig`), mantido hoje apenas como implementação legada **não instanciada** pelo [`AppContainer.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/app/AppContainer.kt).

O módulo **HC-06** opera exclusivamente em **Bluetooth Classic 2.0+EDR** utilizando o perfil **Serial Port Profile (SPP)** sobre **RFCOMM** no papel de *Slave* e **não implementa BLE nem servidor GATT**. Por isso, o aplicativo passou a instanciar [`AndroidClassicSppTransport`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/platform/bluetooth/AndroidClassicSppTransport.kt) como transporte físico vigente.

### 1.3 Benefícios da migração para Bluetooth Classic SPP/RFCOMM

1. **Compatibilidade real com o HC-06:** utilização de `BluetoothSocket` RFCOMM com o UUID padrão oficial do Bluetooth SIG para SPP (`00001101-0000-1000-8000-00805F9B34FB`).
2. **Eliminação do bloqueio por UUIDs GATT pendentes:** ao contrário do GATT customizado, SPP não possui UUIDs de serviço/características pendentes de inventário — basta haver dispositivo pareado/associado com endereço Bluetooth válido.
3. **Preservação do núcleo de domínio e protocolo lógico:** o protocolo lógico atual (`ReferenceJsonBlePacketCodec`, `BlePacketValidator` e `BleSosCoordinator`) já opera com JSON plano UTF-8 limitado a 244 bytes, desacoplado de `org.json` e sem campos de localização. A camada de aplicação pode reaproveitar quase todo o investimento já validado da Etapa 03/04.

### 1.4 Invariantes arquiteturais obrigatórios (inalterados)

- **Proibido transmitir coordenadas GPS pela pulseira:** nenhum campo geográfico é aceito no enlace Bluetooth; a captura e transmissão de localização continuam exclusivas de `SosLocationCoordinator` e `SosLocationForegroundService`.
- **Persistência Room antes do ACK:** o evento SOS deve ser persistido localmente no Room (`LOCAL_EVENT_SAVED`) antes da transmissão de `ACK` ao Arduino.
- **Semântica estrita de ACK:** `ACK` confirma apenas recebimento, validação e gravação local no Room do smartphone; nunca significa sessão criada no Firebase nem entrega de alerta aos contatos.
- **Idempotência por `event_id` e monotonicidade por `sequence`:** mantidas integralmente em `BlePacketValidator` e no banco Room.
- **Sem alteração de schema Room, contratos Firebase ou regras de segurança:** a migração de transporte é contida na camada de comunicação com a pulseira e na UI/DI associada.

---

## 2. Arquitetura em Camadas e Responsabilidades

A arquitetura de comunicação com a pulseira é organizada em **cinco camadas com fronteiras rígidas**, garantindo que transporte físico RFCOMM e framing de stream fiquem isolados do domínio SOS:

```mermaid
flowchart TB
    HW["Hardware Externo<br/>Arduino UNO R3 + Botão S1 + HC-06 (SPP Slave)"]
    L1["Camada 1 — Transporte Físico (Platform Android)<br/>AndroidClassicSppTransport (BluetoothSocket RFCOMM, InputStream/OutputStream, Dispatchers.IO)"]
    L2["Camada 2 — Framing Serial (Core Kotlin Puro)<br/>SerialFrameDecoder / SerialFrameEncoder (LF/CRLF, limite provisório 256B, descarte overflow)"]
    L3["Camada 3 — Codec de Protocolo (Core Kotlin Puro)<br/>ReferenceJsonBlePacketCodec (JSON plano UTF-8, decodeInboundFrame por message_type, bloqueio geo)"]
    L4["Camada 4 — Validação Semântica (Core Kotlin Puro)<br/>BlePacketValidator (protocol_version, device_id associado, event_id idempotente, sequence monotônica)"]
    L5["Camada 5 — Coordenador e Domínio SOS (Core + Domain Kotlin Puro)<br/>BleSosCoordinator + SosStateMachine + Room/Outbox + SosLocationCoordinator"]

    HW <-->|"RFCOMM Stream (Byte Stream)"| L1
    L1 -->|"Chunks brutos de RX"| L2
    L2 -->|"Linha completa (ByteArray sem \r\n)"| L3
    L3 -->|"Envelope tipado (SOS_TRIGGER / DEVICE_STATUS)"| L4
    L4 -->|"ValidNewEvent / DuplicateEvent"| L5
    L5 -->|"BleAckCommand"| L3
    L3 -->|"JSON ACK UTF-8"| L2
    L2 -->|"JSON ACK + LF (\n)"| L1
```

### 2.1 Responsabilidades por camada (implementadas no Android)

| Camada | Componente Principal | Pacote / Dependências | Responsabilidades Implementadas | Limites Arquiteturais |
| :--- | :--- | :--- | :--- | :--- |
| **1. Transporte Físico** | [`AndroidClassicSppTransport`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/platform/bluetooth/AndroidClassicSppTransport.kt), [`ClassicSppConfig`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/platform/bluetooth/ClassicSppConfig.kt) | `platform/bluetooth/` — usa `android.bluetooth.*` encapsulado por `ClassicSppSocket` / `ClassicBluetoothEnvironment`, `Dispatchers.IO` | Conectar `BluetoothSocket` RFCOMM (`SPP_UUID` padrão configurável) a MAC já pareado (`BOND_BONDED`), ler `InputStream`, alimentar `SerialFrameDecoder`, emitir `BleInboundNotification(role = null)`, serializar `OutputStream.write/flush` com `Mutex`, tratar `EOF`/`IOException`/`SecurityException` e reconectar com backoff limitado. | Não interpreta JSON, não faz descoberta ativa (`BLUETOOTH_SCAN`), não acessa Room nem coleta localização. |
| **2. Framing Serial** | [`SerialFrameDecoder`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/core/serial/SerialFrameDecoder.kt), [`SerialFrameEncoder`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/core/serial/SerialFrameEncoder.kt) | `core/serial/` — **Kotlin puro** (zero imports Android/`BluetoothSocket`) | Reconstruir linhas delimitadas por `LF` (`0x0A`) com suporte a `CRLF`, buffer estático com limite provisório de **`256 bytes`** úteis, descarte $O(1)$ (`FRAME_TOO_LARGE`) até próximo `LF`, `onStreamClosed()`/`reset()`, e acréscimo exclusivo de `LF` na saída rejeitando `CR`/`LF` internos. | Não faz parsing JSON, não valida semântica SOS, não mantém estado de sessão. |
| **3. Codec de Protocolo** | [`ReferenceJsonBlePacketCodec`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/core/ble/BlePacketCodec.kt) (`decodeInboundFrame`) | `core/ble/` — **Kotlin puro** (`FlatJsonParser` próprio, sem `org.json`) | Validar tamanho (`8..256 B` no serial; `244 B` mantido apenas no legado GATT) e UTF-8 estrito; decodificar JSON plano roteando por `"message_type"` (`SOS_TRIGGER` e `DEVICE_STATUS`, rejeitando `ACK` de entrada); bloquear chaves geográficas proibidas; codificar `BleAckCommand`. | Não depende de `BleCharacteristicRole` no caminho SPP. |
| **4. Validação Semântica** | [`BlePacketValidator`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/core/ble/BlePacketValidator.kt) | `core/ble/` — **Kotlin puro** | Verificar `protocolVersion == 1`, dispositivo associado, idempotência por `event_id` (`DuplicateEvent`) e sequência monotônica. | Zero acoplamento com socket ou Android Framework. |
| **5. Coordenador e Domínio SOS** | [`BleSosCoordinator`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/core/ble/BleSosCoordinator.kt), `SosStateMachine`, Room/Outbox, `SosLocationCoordinator` | `core/ble/`, `domain/`, `core/location/` — **Kotlin puro** | Persistir `SosEvent` (`LOCAL_EVENT_SAVED`) no Room **antes** de enviar o `ACK`; atualizar dispositivo em `DEVICE_STATUS`; enfileirar `SEND_BLE_ACK` / `CREATE_SESSION` na Outbox; acionar `BleMonitorForegroundService` (`PHYSICAL_SPP`) e localização do smartphone durante SOS ativo. | Zero dependência de `BluetoothSocket`, características GATT ou APIs Android no domínio. |

---

## 3. Contrato Serial Proposto, com Exemplos

> [!IMPORTANT]
> Os formatos e exemplos JSON descritos nesta seção constituem **uma proposta de contrato serial para avaliação e alinhamento entre Android e firmware**. Eles **não representam confirmação de implementação já existente no firmware do Arduino UNO R3**.

### 3.1 Parâmetros gerais do enlace lógico-serial

- **Perfil Bluetooth:** Bluetooth Classic SPP (Serial Port Profile) sobre RFCOMM.
- **UUID de serviço SPP:** `00001101-0000-1000-8000-00805F9B34FB` (UUID base padrão do Bluetooth SIG).
- **Codificação de caracteres:** **UTF-8 estrito** (bytes inválidos para UTF-8 resultam em rejeição da linha com `INVALID_UTF8`).
- **Formato de mensagem:** JSON plano (objeto único de 1 nível `{...}`, sem objetos aninhados e sem arrays), **uma mensagem por linha**.
- **Delimitador de quadro:**
  - **Recepção (Arduino → Android):** delimitador oficial LF (`\n`, `0x0A`), aceitando nativamente CRLF (`\r\n`, `0x0D 0x0A`) emitido por funções como `Serial.println()` no Arduino.
  - **Transmissão (Android → Arduino):** encerrado sempre com LF único (`\n`, `0x0A`).
- **Limite inicial provisório de payload no enlace SPP:** **256 bytes** em UTF-8, **sem contar o delimitador** (`\n` ou `\r\n`), definido em [`SerialFramingDefaults.PROVISIONAL_DEFAULT_MAX_LINE_BYTES`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/core/serial/SerialFramingModels.kt) e adotado por `SerialFrameDecoder`, `SerialFrameEncoder` e `ReferenceJsonBlePacketCodec.decodeInboundFrame()`, com mínimo de **8 bytes** (`BleProtocol.MIN_PAYLOAD_BYTES = 8`). O valor de `244` bytes (`BleProtocol.MAX_PAYLOAD_BYTES`) foi mantido isolado apenas no método legado GATT `decodeNotification(...)`. **Importante:** o limite de **256 bytes é estritamente provisório** e **ainda não foi validado** contra o firmware, a SRAM e os buffers UART reais do Arduino UNO R3 (ver Seção 10).
- **Ausência de relógio e coordenadas no firmware:** a pulseira não envia `timestamp` confiável nem quaisquer campos geográficos. O instante oficial do evento (`receivedAt`) é atribuído pelo smartphone no recebimento.

### 3.2 Mensagem SOS — Arduino para Android (`SOS_TRIGGER`)

Exemplo proposto (115 bytes UTF-8 sem delimitador):

```json
{"protocol_version":1,"message_type":"SOS_TRIGGER","device_id":"PULSEIRA_001","event_id":"evt-000001","sequence":1}
```

| Campo | Tipo JSON | Obrigatório | Regra de Validação |
| :--- | :--- | :--- | :--- |
| `protocol_version` | Inteiro | Sim | Deve ser igual a `1` (`SUPPORTED_PROTOCOL_VERSION`). |
| `message_type` | String | Sim | Deve ser `"SOS_TRIGGER"`. |
| `device_id` | String | Sim | Não vazio, 1..64 caracteres; deve coincidir com o dispositivo associado no app. |
| `event_id` | String | Sim | Não vazio, 1..64 caracteres; identificador único do acionamento mantido idêntico em eventuais retransmissões daquele mesmo evento. |
| `sequence` | Inteiro (`Long`) | Sim | Inteiro `>= 1`, estritamente maior que a última sequência aceita para o mesmo `device_id` (exceto quando o mesmo `event_id` já foi persistido — caso de duplicidade). |

### 3.3 ACK de persistência local — Android para Arduino (`ACK` — `LOCAL_PERSISTED`)

Exemplo proposto (98 bytes UTF-8 sem delimitador; 99 bytes com `\n`):

```json
{"protocol_version":1,"message_type":"ACK","event_id":"evt-000001","ack_status":"LOCAL_PERSISTED"}
```

| Campo | Tipo JSON | Obrigatório | Significado Estrito |
| :--- | :--- | :--- | :--- |
| `protocol_version` | Inteiro | Sim | Versão do contrato (`1`). |
| `message_type` | String | Sim | `"ACK"`. |
| `event_id` | String | Sim | Correlação exata com o `event_id` persistido no smartphone. |
| `ack_status` | String | Sim | `"LOCAL_PERSISTED"`: evento validado e gravado com sucesso no Room local do smartphone. **Não** indica criação remota no Firebase nem entrega de alerta a contatos. |

### 3.4 ACK de duplicidade — Android para Arduino (`ACK` — `DUPLICATE_PERSISTED`)

Exemplo proposto (102 bytes UTF-8 sem delimitador; 103 bytes com `\n`):

```json
{"protocol_version":1,"message_type":"ACK","event_id":"evt-000001","ack_status":"DUPLICATE_PERSISTED"}
```

Emitido quando o smartphone recebe novamente um `SOS_TRIGGER` cujo `event_id` já existe no banco Room, confirmando à pulseira que ela pode cessar retransmissões sem gerar uma segunda sessão de emergência.

### 3.5 Status espontâneo — Arduino para Android (`DEVICE_STATUS`)

Exemplo proposto (140 bytes UTF-8 sem delimitador):

```json
{"protocol_version":1,"message_type":"DEVICE_STATUS","device_id":"PULSEIRA_001","state":"READY","firmware_version":"1.0","battery_pct":null}
```

| Campo | Tipo JSON | Obrigatório | Regra de Validação |
| :--- | :--- | :--- | :--- |
| `protocol_version` | Inteiro | Sim | Deve ser igual a `1`. |
| `message_type` | String | Sim | `"DEVICE_STATUS"`. |
| `device_id` | String | Sim | Não vazio, 1..64 caracteres. |
| `state` | String | Sim | Estado operacional textual (ex.: `"READY"`), não vazio, 1..64 caracteres. |
| `firmware_version` | String ou `null` | Não | Opcional (`null` ou string não vazia de até 64 caracteres). |
| `battery_pct` | Inteiro ou `null` | Não | Opcional; quando numérico inteiro, deve estar no intervalo `0..100`. No protótipo UNO R3 sem medição de bateria, recomenda-se `null`. |

> [!NOTE]
> **Política inicial de status:** o envio de `DEVICE_STATUS` é **espontâneo** do Arduino para o Android (por exemplo, após estabelecer conexão ou em intervalo periódico definido no firmware). **Não há comando de consulta de status (`GET_STATUS`)** neste contrato inicial.

### 3.6 Campos expressamente proibidos no enlace serial

O `ReferenceJsonBlePacketCodec` rejeita integralmente com `BleCodecError.PROHIBITED_LOCATION_FIELD` qualquer mensagem que contenha alguma das chaves abaixo (independentemente do `message_type`):

`lat`, `lng`, `lon`, `latitude`, `longitude`, `hdop`, `satellites`, `fix_type`, `gps_location`, `gnss`.

---

## 4. Regras de Framing, Limites e Tratamento de Erros

Diferentemente do BLE GATT — onde cada `onCharacteristicChanged` já entrega um datagrama isolado — o RFCOMM do Bluetooth Classic entrega um **fluxo contínuo e não delimitado de bytes** (`InputStream`). Uma leitura pode trazer meia mensagem, uma mensagem exata ou várias mensagens concatenadas.

Para tornar o recebimento determinístico e imune a falhas de stream, o [`SerialFrameDecoder`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/core/serial/SerialFrameDecoder.kt) implementa as regras abaixo:

### 4.1 Máquina de estados de recepção (`SerialFrameDecoder`)

O decodificador opera por conexão ativa com buffer estático de tamanho fixo (`ByteArray(maxLineBytes)`) e estado de descarte (`discardingOversizedLine`):
1. **Acumulação padrão (`discardingOversizedLine == false`):** acumula bytes recebidos até encontrar `LF` (`0x0A`), tratando `CR` (`0x0D`) pendente para remover apenas o `CR` imediatamente anterior ao `LF`.
2. **Descarte seguro de linha excedente (`discardingOversizedLine == true`):** descarta bytes em custo de memória $O(1)$ após detectar excedente ao limite provisório (`maxLineBytes = 256`), aguardando o próximo `LF` (`0x0A`) para retomar a acumulação limpa.

### 4.2 Regras operacionais do framing RX

| Cenário | Comportamento Implementado |
| :--- | :--- |
| **Mensagem fragmentada em múltiplas leituras** | Ex.: `{"protocol_` no 1º `read()`, restante no 2º `read()`. Os bytes permanecem no acumulador até o byte `0x0A` (`\n`), só então sendo emitidos como `SerialFrameResult.Frame`. |
| **Múltiplas mensagens em uma única leitura** | Ex.: `{"message_type":"DEVICE_STATUS",...}\n{"message_type":"SOS_TRIGGER",...}\n` em um único `read()`. O decodificador itera por todo o chunk e emite lista FIFO ordenada de quadros completos. |
| **Normalização LF (`\n`) e CRLF (`\r\n`)** | Ao encontrar `0x0A` (`\n`), eventual `\r` imediatamente anterior é removido antes de contabilizar o tamanho útil. Um payload útil de exatamente **256 bytes** (limite provisório) terminado por `\r\n` é **aceito**. |
| **Linhas vazias** | Linhas com `0 bytes` após remoção de `\r` (ex.: `\n`, `\r\n`, ou `\r\n\r\n`) são ignoradas silenciosamente sem emitir quadro. |
| **Linha excedente ao limite (`> 256 bytes` úteis)** | Ao exceder `maxLineBytes`, o buffer é limpo, um único `SerialFrameResult.Rejected(FRAME_TOO_LARGE)` é emitido e o decodificador entra em `discardingOversizedLine = true` até o próximo `\n`, garantindo que a **próxima mensagem válida não seja contaminada** e impedindo `OutOfMemoryError`. |
| **Caracteres `\r` isolados sem `\n`** | `\r` sozinho seguido de outro byte permanece no conteúdo da linha; apenas `CR` imediatamente antes de `LF` é removido. |
| **Desconexão / `EOF` com linha parcial pendente** | Em `onStreamClosed()` / `reset()`, quaisquer bytes parciais sem `\n` final e o estado `discardingOversizedLine` são descartados imediatamente; nunca emite quadro truncado. |

### 4.3 Tratamento de erros de codec e semântica sem derrubar o enlace

Após uma linha completa válida em tamanho ser entregue pelo `SerialFrameDecoder`:

1. **UTF-8 inválido (`INVALID_UTF8`) ou JSON malformado (`MALFORMED_SYNTAX`) / tamanho `< 8 bytes` (`PAYLOAD_TOO_SMALL`):** a linha é rejeitada e registrada em diagnóstico técnico; o loop de leitura do `BluetoothSocket` **continua ativo** aguardando a próxima linha.
2. **Tipo desconhecido (`UNKNOWN_MESSAGE_TYPE`) ou comando invertido (ex.: `ACK` vindo no canal RX):** a linha é descartada sem alterar estado SOS ou dispositivo.
3. **Chaves de localização proibidas (`PROHIBITED_LOCATION_FIELD`):** rejeição imediata e log explícito de violação arquitetural.
4. **Falhas semânticas (`NO_ASSOCIATED_DEVICE`, `UNASSOCIATED_DEVICE`, `NON_MONOTONIC_SEQUENCE`):** o `BlePacketValidator` rejeita apenas o evento suspeito/regressivo sem fechar o socket RFCOMM.

### 4.4 Regras de framing TX (Android → Arduino)

1. `ReferenceJsonBlePacketCodec.encodeAck(...)` gera o JSON plano UTF-8 validado (`<= 244 bytes`, sem `\n` ou `\r` no conteúdo).
2. O [`SerialFrameEncoder`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/core/serial/SerialFrameEncoder.kt) rejeita payload vazio, excedente (`> 256 bytes` provisório) ou com `CR`/`LF` internos e acrescenta exatamente um byte `0x0A` (`\n`) ao final.
3. A escrita no `BluetoothSocket.outputStream` (`write(framedBytes)` seguido de `flush()`) ocorre em `Dispatchers.IO` protegida pelo `writeMutex` de `AndroidClassicSppTransport`, evitando intercalação de bytes em envios concorrentes.

---

## 5. Fluxo Completo de SOS até ACK

```mermaid
sequenceDiagram
    autonumber
    actor User as Usuário
    participant HW as Arduino UNO R3 + HC-06
    participant Transport as AndroidClassicSppTransport (Dispatchers.IO)
    participant Decoder as SerialFrameDecoder / Encoder
    participant Codec as ReferenceJsonBlePacketCodec
    participant Validator as BlePacketValidator
    participant Coord as BleSosCoordinator + SosStateMachine
    participant Room as Room (SosHistoryRepository)
    participant Loc as SosLocationCoordinator + FGS

    User->>HW: Pressiona botão S1
    HW->>Transport: UART -> HC-06 -> RFCOMM: {"protocol_version":1,"message_type":"SOS_TRIGGER",...}\n
    Transport->>Decoder: feed(chunk, 0, bytesRead)
    Decoder-->>Transport: SerialFrameResult.Frame (sem \r\n, <= 256 B provisório)
    Transport-->>Coord: inboundNotifications (role = null, rawPayload)
    Coord->>Codec: decodeInboundFrame(rawPayload)
    Codec-->>Coord: SosEventDecoded(deviceId, eventId, sequence)
    Coord->>Room: getEventById(eventId) e getLastDeviceSequence(deviceId)
    Coord->>Validator: validateSosEvent(payload, associatedDeviceId, persisted, lastSeq)
    Validator-->>Coord: ValidNewEvent
    Coord->>Coord: SosStateMachine.onBleSosReceived(receivedAt = clock())
    Coord->>Room: saveEvent(LOCAL_EVENT_SAVED) [OBRIGATÓRIO ANTES DO ACK]
    Room-->>Coord: Persistência local confirmada
    Coord->>Codec: encodeAck(LOCAL_PERSISTED)
    Codec-->>Coord: JSON ACK UTF-8
    Coord->>Transport: writeAppCommand(ackBytes)
    Transport->>Decoder: encodeToResult(ackBytes) -> anexa LF (\n)
    Transport->>Transport: write() + flush() sob writeMutex em Dispatchers.IO
    Transport-->>HW: {"protocol_version":1,"message_type":"ACK","event_id":"evt-000001","ack_status":"LOCAL_PERSISTED"}\n
    Coord->>Loc: initiateEmergencySessionFlow() -> cria sessão + ativa SosLocationForegroundService (smartphone)
```

### Ordem invariante obrigatória

1. Recepção física de bytes em `Dispatchers.IO` e reconstrução da linha no `SerialFrameDecoder`.
2. Decodificação UTF-8 / JSON plano (`decodeInboundFrame`) e validação semântica (`BlePacketValidator`).
3. Transição da `SosStateMachine` e gravação síncrona/transacional no Room (`saveEvent` com `LOCAL_EVENT_SAVED`) **antes de qualquer escrita no `OutputStream`**.
4. Enquadramento via `SerialFrameEncoder` e envio físico do `ACK` (`LOCAL_PERSISTED` + `\n` + `flush()`).
5. Somente após `saveEvent` (e independentemente do sucesso ou falha momentânea do envio de ACK), abertura da `EmergencySession` (Outbox `CREATE_SESSION` / backend) e início da captura de localização do smartphone via `SosLocationCoordinator`.

---

## 6. Comportamento Esperado em Duplicidade, Desconexão e Reconexão

### 6.1 Duplicidade de `SOS_TRIGGER` (retransmissão pelo firmware)

Caso o firmware do Arduino não receba o `ACK` dentro de sua janela local e retransmita o mesmo acionamento com idênticos `event_id` e `sequence`:

1. `sosRepository.getEventById(eventId)` encontra o evento já persistido no Room.
2. `BlePacketValidator` identifica `isAlreadyPersistedEvent == true` e retorna **`SosPacketValidationOutcome.DuplicateEvent`** (mesmo que `sequence == lastAcceptedSequenceForDevice`).
3. O `BleSosCoordinator` **não cria** um novo `SosEvent` nem uma nova `EmergencySession`.
4. O coordenador gera e envia imediatamente um `ACK` com `ack_status = "DUPLICATE_PERSISTED"`.
5. Se o registro original no Room ainda estava em `LOCAL_EVENT_SAVED` (sem `ackSentAt`), ele é promovido para `ACK_SENT` após o envio bem-sucedido.

> [!WARNING]
> **Requisito crítico para o firmware:** enquanto estiver retransmitindo o mesmo acionamento de botão por falta de ACK, o Arduino **precisa manter exatamente o mesmo `event_id` e o mesmo `sequence`**. Se incrementar `sequence` mantendo o mesmo `event_id`, `DuplicateEvent` ainda prevalece pela ordem de checagem atual do `BlePacketValidator`; porém, se gerar um novo `event_id` mantendo o mesmo `sequence`, o pacote será rejeitado como `NON_MONOTONIC_SEQUENCE`.

### 6.2 Falha no envio do ACK (`IOException` / socket desconectado após `saveEvent`)

1. Como o `SosEvent` já foi gravado no Room no passo anterior, **o evento SOS local nunca é perdido** e o fluxo de criação de sessão + localização do smartphone **prossegue normalmente**.
2. Como já implementado em [`BleSosCoordinator.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/core/ble/BleSosCoordinator.kt#L260-L278), o coordenador enfileira `PendingOperation(operationType = PendingOperationType.SEND_BLE_ACK, idempotencyKey = "ack:${payload.eventId}", payloadJson = ...)` na tabela `pending_operations` do Room.
3. **Lacuna identificada no código atual (a corrigir na próxima tarefa):** atualmente existe `sendAck(eventId)` no `BleSosCoordinator`, porém ainda não existe rotina automática disparada quando a conexão física volta ao estado `READY` para drenar `SEND_BLE_ACK` pendentes na Outbox, nem método no `PendingOperationDao` para remover/marcar como concluída a operação após reenvio bem-sucedido. Na próxima tarefa, ao reconectar em `READY` para o dispositivo associado, o coordenador deverá reenviar os ACKs pendentes em FIFO e encerrar as respectivas entradas da Outbox.

### 6.3 Detecção de desconexão física em RFCOMM

Diferentemente do `BluetoothGattCallback.onConnectionStateChange`, o `BluetoothSocket` RFCOMM não garante callback assíncrono uniforme de desconexão em todos os fabricantes Android:

- **Mecanismo primário (determinístico):** o loop de leitura em `Dispatchers.IO` bloqueado em `inputStream.read(buffer)` retorna `-1` (EOF) ou lança `IOException` quando o enlace cai ou o HC-06 perde alimentação. Falhas em `outputStream.write`/`flush()` também sinalizam queda imediata do enlace.
- **Sinal auxiliar opcional:** `BroadcastReceiver` escutando `BluetoothDevice.ACTION_ACL_DISCONNECTED` filtrado pelo MAC da pulseira associada pode acelerar a detecção caso o socket ainda esteja ocioso em determinados chipsets.
- **Limpeza determinística:** ao detectar queda ou `disconnect()`, o transporte fecha `InputStream`, `OutputStream` e `BluetoothSocket` com `runCatching`, chama `serialLineFramer.reset()` e cancela a coroutine de leitura antes de atualizar o `BleTransportSnapshot`.

### 6.4 Reconexão automática com backoff limitado

Mantém-se a mesma política já adotada em `AndroidBleGattAdapter` (`MAX_RECONNECT_ATTEMPTS = 4` com backoff exponencial limitado `1s, 2s, 4s, 8s` — ou teto configurável até `16s`):

1. Um `Mutex` de ciclo de vida garante que apenas **uma tentativa de `connect()`** execute por vez e que qualquer `BluetoothSocket` anterior seja fechado antes de abrir um novo.
2. Caso o usuário solicite `disconnect()` intencionalmente ou remova o dispositivo associado, `reconnectJob` é cancelado e nenhuma reconexão automática é agendada.
3. Esgotado o limite de tentativas, o transporte transita para `BleConnectionPhase.ERROR` com mensagem clara ao usuário (evitando loop infinito e drenagem de bateria quando a pulseira estiver desligada), permitindo reconexão manual na UI ou retomada no próximo acionamento explícito.

---

## 7. Estratégia de Compatibilidade Incremental Aplicada

A migração no código Android foi aplicada sem renomeação em massa e sem quebrar os testes existentes:

### 7.1 Preservação dos nomes de contrato existentes

Permaneceram com seus nomes atuais: `BleTransport`, `SelectableBleTransport`, `BleSosCoordinator`, `BlePacketCodec`, `ReferenceJsonBlePacketCodec`, `BlePacketValidator`, `DemoMockBleSimulator`, `BleLinkContract`, `BleLinkStatus` e `BleMonitorForegroundService`. O adaptador legado [`AndroidBleGattAdapter.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/platform/ble/AndroidBleGattAdapter.kt) permanece apenas como código legado **não selecionado** no `AppContainer`.

### 7.2 Roteamento livre de `BleCharacteristicRole` no caminho SPP

- `BlePacketCodec.decodeInboundFrame(rawBytes: ByteArray)` roteia diretamente por `"message_type"` (`"SOS_TRIGGER"` e `"DEVICE_STATUS"`) com limite provisório de `256` bytes, enquanto `decodeNotification(role, rawBytes)` permanece preservado para compatibilidade legada GATT com limite de `244` bytes.
- `BleInboundNotification.role` tornou-se opcional (`BleCharacteristicRole? = null`). `AndroidClassicSppTransport` emite com `role = null`, e `BleSosCoordinator` aciona `codec.decodeInboundFrame(inbound.rawPayload)`.

### 7.3 Adaptação de `BleTransportMode` e `BleTransportSnapshot`

- Adicionado `BleTransportMode.PHYSICAL_SPP`.
- `AndroidClassicSppTransport` transita exclusivamente por `UNCONFIGURED`, `DISCONNECTED`, `CONNECTING`, `READY` e `ERROR` (sem `DISCOVERING_SERVICES` ou `ENABLING_NOTIFICATIONS`).
- `BleTransportSnapshot.isActivePhysicalMonitoring()` reconhece `PHYSICAL_SPP` ativo em `CONNECTING` e `READY`.
- `readDeviceStatus()` em `AndroidClassicSppTransport` retorna falha explícita controlada (`UnsupportedOperationException`) sem enviar comando de polling.

### 7.4 Compatibilidade com `DemoMockBleSimulator`

[`DemoMockBleSimulator`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/core/ble/DemoMockBleSimulator.kt) e a alternância `DEMO_MOCK` ↔ `PHYSICAL_SPP` no `SelectableBleTransport` permanecem integralmente operacionais.

---

## 8. Estado Atual da Implementação e O Que Ainda Falta Validar

### 8.1 Já implementado e integrado no aplicativo Android

- **Framing serial (`core/serial/`):** [`SerialFramingModels.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/core/serial/SerialFramingModels.kt), [`SerialFrameDecoder.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/core/serial/SerialFrameDecoder.kt) e [`SerialFrameEncoder.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/core/serial/SerialFrameEncoder.kt) implementados em Kotlin puro com limite provisório de `256` bytes.
- **Codec JSON para quadros seriais (`core/ble/`):** [`BlePacketCodec.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/core/ble/BlePacketCodec.kt) com `decodeInboundFrame(rawBytes)` roteando por `"message_type"`, separação entre limite serial (`256` B) e legado GATT (`244` B), bloqueio geográfico e preservação de `encodeAck`.
- **Transporte físico SPP (`platform/bluetooth/`):** [`ClassicSppConfig.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/platform/bluetooth/ClassicSppConfig.kt), [`ClassicSppSocketContract.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/platform/bluetooth/ClassicSppSocketContract.kt) e [`AndroidClassicSppTransport.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/platform/bluetooth/AndroidClassicSppTransport.kt) utilizando `BluetoothDevice.createRfcommSocketToServiceRecord(rfcommUuid)` (`00001101-0000-1000-8000-00805F9B34FB`), leitura em `Dispatchers.IO`, escrita serializada por `Mutex` e reconexão automática limitada.
- **Coordenação, Foreground Service, DI e UI:**
  - [`BleTransport.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/core/ble/BleTransport.kt) (`BleTransportMode.PHYSICAL_SPP`, `BleInboundNotification.role` opcional e `isActivePhysicalMonitoring()`);
  - [`BleSosCoordinator.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/core/ble/BleSosCoordinator.kt) consumindo quadros sem `BleCharacteristicRole`, com subscrição determinística no `start()`;
  - [`AppContainer.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/app/AppContainer.kt) instanciando `AndroidClassicSppTransport` como transporte físico padrão (GATT antigo permanece legado e não selecionado);
  - [`PlatformProviders.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/platform/PlatformProviders.kt) expondo `AppRuntimeConfig.classicSppConfig` e `BondedDevicesProvider` (somente dispositivos previamente pareados via `BLUETOOTH_CONNECT`, sem `BLUETOOTH_SCAN`);
  - [`SosForegroundServices.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/platform/service/SosForegroundServices.kt) (`BleMonitorForegroundService` reconhecendo `PHYSICAL_SPP` em `CONNECTING`/`READY`, preservando `connectedDevice` e sem exigir fases GATT);
  - [`DeviceScreen.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/presentation/screens/DeviceScreen.kt), [`SosViewModels.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/presentation/viewmodel/SosViewModels.kt) e demais telas atualizadas para o fluxo de pareamento e conexão SPP com HC-06.

### 8.2 Subsistemas preservados sem alteração

- [`BlePacketValidator.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/core/ble/BlePacketValidator.kt), `DemoMockBleSimulator.kt`, `SosStateMachine`, `SosLocationCoordinator`, `SosLocationForegroundService`, `AndroidSosNotificationController`, Room schema v3 (`schemas/.../3.json`), [`firestore.rules`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/firestore.rules) e [`database.rules.json`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/database.rules.json).

### 8.3 O que já foi validado por testes automatizados vs. o que depende de bancada real

- **Validado por testes automatizados JVM + builds `Debug`/`Demo`:** framing serial (`SerialFramingTest`), codec SPP (`BlePacketCodecAndValidatorTest`), transporte SPP com socket mockado e coordenador (`AndroidClassicSppTransportTest`), preservação do simulador `DEMO / MOCK`, ciclo de vida de serviços/localização e startup/permissões (`ConnectivityAndSettingsStartupTest`).
- **Pendências abertas que exigem validação em hardware real (UNO R3 + HC-06):**
  1. Teste ponta a ponta em aparelho Android real pareado a um módulo **HC-06** e **Arduino UNO R3** físico — **a integração física não é considerada concluída até essa validação em bancada**;
  2. Validação do limite provisório de **256 bytes** por linha contra os buffers UART (`64 bytes`) e SRAM do ATmega328P;
  3. Implementação da drenagem automática de `PendingOperationType.SEND_BLE_ACK` pendentes na Outbox ao reconectar (`READY`), quando validado o comportamento de retransmissão do firmware.

---

## 9. Cobertura de Testes (Automatizados JVM vs. Bancada Física)

### 9.1 Testes automatizados já implementados e executados em JVM

1. **[`SerialFramingTest.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/test/java/br/edu/pulseirasos/android/core/serial/SerialFramingTest.kt):** `LF`, `CRLF` dividido, fragmentação em 2 chamadas e byte a byte, concatenação FIFO, linhas vazias, limite exato provisório de **256 bytes** (`LF`/`CRLF`), rejeição de `257` bytes com erro único `FRAME_TOO_LARGE` até o próximo `LF`, recuperação após overflow, `onStreamClosed()`/`reset()` e validações do `SerialFrameEncoder`.
2. **[`BlePacketCodecAndValidatorTest.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/test/java/br/edu/pulseirasos/android/core/ble/BlePacketCodecAndValidatorTest.kt):** `decodeInboundFrame` por `"message_type"`, rejeição de `ACK` na entrada e desconhecidos, limite separado (`256` B serial vs `244` B legado GATT), UTF-8 estrito, chaves geográficas proibidas e `encodeAck` sem `LF`.
3. **[`AndroidClassicSppTransportTest.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/test/java/br/edu/pulseirasos/android/platform/bluetooth/AndroidClassicSppTransportTest.kt):** `ClassicSppConfig`, UUID configurável, MAC válido/inválido, pré-condições (`BLUETOOTH_CONNECT`, Bluetooth desligado, `NOT_BONDED`), ausência de fases GATT, integração `InputStream → SerialFrameDecoder → decodeInboundFrame → BleSosCoordinator → OutputStream (ACK + \n)`, `EOF` com reset, serialização concorrente, falha de escrita preservando Outbox `SEND_BLE_ACK`, reconexão limitada e preservação do `DemoMockBleSimulator`.
4. **[`ConnectivityAndSettingsStartupTest.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/test/java/br/edu/pulseirasos/android/platform/ConnectivityAndSettingsStartupTest.kt) e testes de integração App/ViewModel/FGS:** `AppRuntimeConfig` usando `ClassicSppConfig` sem depender de UUIDs GATT, monitoramento `connectedDevice` nos 5 estados SPP e `DeviceViewModel` com `BondedDevicesProvider`.

### 9.2 Testes instrumentados e em bancada com hardware real (pendentes de execução física)

1. Execução de [`SosForegroundServicesInstrumentedTest.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/androidTest/java/br/edu/pulseirasos/android/platform/service/SosForegroundServicesInstrumentedTest.kt) confirmando comportamento de `BleMonitorForegroundService` (`connectedDevice`) e `SosLocationForegroundService` (`location`) em aparelho real.
2. **Bancada física UNO R3 + HC-06:**
   - Pareamento prévio via configurações do Android e associação na `DeviceScreen`;
   - Conexão RFCOMM mantida em segundo plano com tela bloqueada;
   - Acionamento físico do botão S1 → persistência no Room → confirmação do recebimento integral do JSON `ACK` (~99 bytes) no firmware/UART do Arduino;
   - Confirmação do disparo simultâneo da localização no smartphone (`SosLocationForegroundService`);
   - Corte de alimentação da pulseira e religamento validando detecção de queda (`EOF`) e reconexão automática.

---

## 10. Riscos Técnicos Identificados

1. **Buffer RX de apenas 64 bytes no Arduino UNO R3 (`ATmega328P`):**
   Os buffers padrão de `HardwareSerial` (`SERIAL_RX_BUFFER_SIZE`) e `SoftwareSerial` (`_SS_MAX_RX_BUFF`) têm **64 bytes**, enquanto o `ACK` proposto possui **99 bytes** (`LOCAL_PERSISTED + \n`) ou **103 bytes** (`DUPLICATE_PERSISTED + \n`). Se o firmware do Arduino utilizar `delay()` bloqueante enquanto pisca LED ou aciona o motor, os últimos ~35–39 bytes do `ACK` serão descartados por overflow da UART. O firmware precisará usar leitura não bloqueante em loop contínuo (ou avaliar posteriormente compactação do payload caso necessário).
2. **Instabilidade de `SoftwareSerial` vs conflito de `HardwareSerial` no UNO R3:**
   `SoftwareSerial` perde bytes em baud rates elevados (`>= 38400 bps`) devido à desabilitação de interrupções; já `HardwareSerial` (pinos D0/D1) exige desconexão do HC-06 durante gravação via USB.
3. **Chamadas bloqueantes do `BluetoothSocket` (`connect()` e `inputStream.read()`):**
   Não respeitam cancelamento cooperativo de coroutines por si só. Exigem execução isolada em `Dispatchers.IO` e invocação explícita de `socket.close()` a partir da rotina de parada/timeout para desbloquear imediatamente o thread leitor.
4. **Comportamento de `BluetoothAdapter.cancelDiscovery()` no Android 12+ (`API 31+`):**
   Chamar `cancelDiscovery()` antes de `socket.connect()` sem possuir a permissão `BLUETOOTH_SCAN` lança `SecurityException` no Android 12+. Como o app atual declara apenas `BLUETOOTH_CONNECT`, ele **não deve** iniciar discovery nem chamar `cancelDiscovery()` sem permissão concedida.
5. **Pareamento legado do HC-06 e diferença entre `createRfcommSocketToServiceRecord` e `createInsecureRfcommSocketToServiceRecord`:**
   Módulos HC-06 utilizam pareamento legado por PIN (geralmente `1234` ou `0000`). Alguns aparelhos Android exigem que o vínculo (`BOND_BONDED`) já tenha sido concluído nas Configurações Bluetooth do sistema antes de `createRfcommSocketToServiceRecord(SPP_UUID)` operar de forma estável em segundo plano.
6. **Persistência de `sequence` e `event_id` após reinício de energia no UNO R3:**
   O `BlePacketValidator` no Android exige `sequence > lastAcceptedSequenceForDevice` salvo no Room. Se o Arduino reiniciar e zerar um contador apenas em SRAM (`sequence = 1` novamente com `event_id` novo), o app rejeitará o novo SOS por `NON_MONOTONIC_SEQUENCE`.

---

## 11. Decisões Pendentes (Exigem Definição Humana / Equipe de Hardware)

As seis decisões abaixo permanecem **em aberto** e precisam de validação/definição formal antes ou durante a validação em hardware real:

1. **Confirmação do formato físico das mensagens, limite provisório de 256 bytes e firmware do HC-06:**
   - Validar em bancada se o limite serial provisório de **256 bytes** (`SerialFramingDefaults.PROVISIONAL_DEFAULT_MAX_LINE_BYTES`) é compatível com a SRAM e os buffers UART do ATmega328P e com o módulo HC-06 escolhido (sem banners AT espúrios). O contrato completo de envio do Arduino ainda aguarda validação física com firmware real.
2. **Baud rate e interface serial do enlace Arduino–HC-06:**
   - Definir oficialmente o baud rate (padrão de fábrica usual do HC-06 é `9600 bps`, 8N1) e confirmar se o HC-06 será ligado à `HardwareSerial` (pinos D0/D1) ou `SoftwareSerial`, garantindo escoamento do `ACK` de ~100 bytes sem overflow do buffer de 64 bytes.
3. **Estratégia de retransmissão do SOS pelo firmware e geração de `event_id` / `sequence`:**
   - Definir intervalo e número máximo de retransmissões enquanto aguarda `ACK`, confirmar a regra de **manter o mesmo `event_id` e `sequence` nas retransmissões do mesmo aperto do botão S1**, e definir como o UNO R3 evita regressão de `sequence` após corte de energia (ex.: contador persistido em **EEPROM** do ATmega328P, ou inclusão explícita de política de reset/sessão de dispositivo).
4. **Timeout de ACK e política de feedback físico na pulseira:**
   - Definir quanto tempo o Arduino aguarda pelo `ACK` (`LOCAL_PERSISTED` / `DUPLICATE_PERSISTED`), como o LED vermelho D1 e o motor M1 sinalizam "aguardando ACK", "ACK local confirmado" e "timeout/falha de enlace Bluetooth", sem confundir o usuário sobre o envio remoto.
5. **Procedimento oficial de pareamento e associação do dispositivo:**
   - Decidir entre:
     - *(Recomendado inicial)* **Pareamento prévio nas Configurações Bluetooth do Android + seletor de `bondedDevices` na `DeviceScreen`** (usa apenas `BLUETOOTH_CONNECT`, zero necessidade de `BLUETOOTH_SCAN` ou localização para scan); ou
     - Uso de `CompanionDeviceManager` (Android 8+) ou busca ativa in-app (exigiria adicionar `BLUETOOTH_SCAN` e fluxo extra de permissão).
   - Definir também como o `device_id` lógico (`"PULSEIRA_001"`) é informado ou gravado no cadastro do app para casar com o `bluetoothAddress` (MAC) do HC-06.
6. **Necessidade futura de comando de consulta de status:**
   - Fica confirmado que a implementação inicial usará **exclusivamente `DEVICE_STATUS` espontâneo** emitido pelo Arduino (sem comandos de polling Android → Arduino). Decidir apenas para versões futuras se haverá necessidade real de um comando sob demanda (ex.: solicitação de telemetria ao abrir a tela do dispositivo).
