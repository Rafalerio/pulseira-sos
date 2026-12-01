# ADR — Migração do Transporte Físico de BLE GATT para Bluetooth Classic SPP/RFCOMM

- **Status:** Proposto / Formalização Arquitetural (Tarefa 01 — sem alteração de código de produção)
- **Data:** 2026-12-01
- **Repositório / Branch de referência:** `Rafalerio/pulseira-sos` (`main`)
- **Escopo deste repositório:** Software Android nativo em Kotlin, contratos/regras Firebase e portal web. Hardware, eletrônica e firmware da pulseira são dependências externas de integração.
- **Documentos impactados/substituídos no transporte físico:** substitui as seções exclusivas de transporte físico BLE GATT e características GATT em [`Docs/Pulseira_SOS_Android_v1.2.md`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/Docs/Pulseira_SOS_Android_v1.2.md) e [`Docs/Pulseira_SOS_Hardware_BLE_Etapa03.md`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/Docs/Pulseira_SOS_Hardware_BLE_Etapa03.md). Preserva integralmente a arquitetura v1.2 de localização exclusiva do smartphone, máquina de estados SOS, Room/Outbox e contratos Firebase.

> [!NOTE]
> Este ADR diferencia explicitamente **fatos observados no código atual**, **decisões arquiteturais confirmadas**, **propostas de contrato serial pendentes de validação com o firmware** e **decisões em aberto que exigem definição humana**.

---

## 1. Contexto e Motivação da Decisão

### 1.1 Contexto físico vigente

- **Hardware da pulseira (externo ao repositório):** **Arduino UNO R3 (ATmega328P)** acoplado ao módulo **HC-06**.
- **Aplicativo:** Android nativo em Kotlin (`minSdk = 26`, `targetSdk = 35`), contendo coordenador SOS, codec JSON plano de referência, validador semântico, persistência Room (`PulseiraSosDatabase` v3), Outbox (`pending_operations`), simulador `DEMO / MOCK`, serviço em primeiro plano de monitoramento/localização e integração backend.
- **Papel do smartphone e da pulseira (invariante v1.2):** o smartphone permanece com o usuário. A pulseira atua apenas como disparador físico de emergência (`SOS_TRIGGER`) e emissor espontâneo de status técnico (`DEVICE_STATUS`). Toda captura de coordenadas ocorre **exclusivamente no smartphone Android** durante uma sessão SOS ativa.

### 1.2 Incompatibilidade do transporte atual (`BLE GATT`) com o HC-06

A inspeção do código atual confirma que o adaptador físico implementado é exclusivamente BLE GATT:

- [`AndroidBleGattAdapter.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/platform/ble/AndroidBleGattAdapter.kt) conecta com `BluetoothDevice.TRANSPORT_LE`, realiza descoberta de serviços (`discoverServices`), exige 3 características mapeadas em `BleCharacteristicRole` (`SOS_EVENT`, `DEVICE_STATUS`, `APP_COMMAND`) e habilita descritores CCCD (`00002902-0000-1000-8000-00805f9b34fb`).
- Em [`build.gradle.kts`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/build.gradle.kts), os campos `BLE_SERVICE_UUID`, `BLE_SOS_EVENT_CHAR_UUID`, `BLE_DEVICE_STATUS_CHAR_UUID` e `BLE_APP_COMMAND_CHAR_UUID` estão todos como `"UNCONFIGURED"`, mantendo `BleGattConfig.isConfigured == false` e o adaptador físico permanentemente bloqueado em `BleConnectionPhase.UNCONFIGURED`.

O módulo **HC-06** opera exclusivamente em **Bluetooth Classic 2.0+EDR** utilizando o perfil **Serial Port Profile (SPP)** sobre **RFCOMM** no papel de *Slave*. Ele **não implementa Bluetooth Low Energy (BLE) nem servidor GATT** (não existem serviços GATT customizados, características `Notify`/`Write` ou descritores CCCD). Portanto, o transporte BLE GATT nunca conseguirá se comunicar com o hardware UNO R3 + HC-06.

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
    L1["Camada 1 — Transporte Físico (Platform Android)<br/>ClassicSppTransport (BluetoothSocket RFCOMM, InputStream/OutputStream, Dispatchers.IO)"]
    L2["Camada 2 — Framing Serial (Core Kotlin Puro)<br/>SerialLineFramer (acumulação por byte/chunk, LF/CRLF, limite 244B, descarte overflow)"]
    L3["Camada 3 — Codec de Protocolo (Core Kotlin Puro)<br/>ReferenceJsonBlePacketCodec (JSON plano UTF-8, roteamento por message_type, bloqueio geo)"]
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

### 2.1 Responsabilidades por camada

| Camada | Componente Principal | Pacote / Dependências Permitidas | Responsabilidades | O que NÃO deve fazer |
| :--- | :--- | :--- | :--- | :--- |
| **1. Transporte Físico** | `ClassicSppTransport` (novo, implementando `BleTransport`) | `platform/ble/` — depende de `android.bluetooth.*` (`BluetoothAdapter`, `BluetoothDevice`, `BluetoothSocket`), `kotlinx.coroutines` (`Dispatchers.IO`) | Abrir/fechar `BluetoothSocket` RFCOMM (`SPP_UUID`); ler chunks de `InputStream` em loop bloqueante; repassar bytes ao `SerialLineFramer`; enfileirar frames completos em `inboundNotifications`; escrever e dar `flush()` em quadros delimitados no `OutputStream` sob `Mutex`; detectar queda de link (`EOF`/`IOException`) e aplicar reconexão com backoff limitado. | Não interpretar JSON, não validar `sequence`/`event_id`, não acessar Room ou `SosLocationCoordinator`, não iniciar descoberta ativa sem permissão, não inventar polling. |
| **2. Framing Serial** | `SerialLineFramer` (novo) | `core/ble/` — **Kotlin puro** (zero imports Android/`BluetoothSocket`) | Reconstruir mensagens linha a linha a partir de fragmentos arbitrários; separar múltiplas mensagens em uma única leitura; remover `\r` de `\r\n`; descartar linhas vazias/whitespace; impor limite máximo de `244 bytes` sem OOM; ressicronizar após overflow no próximo `\n`; anexar `\n` na transmissão de saída (`frameOutbound`). | Não fazer parsing JSON, não validar semântica de negócio, não manter estado de sessão SOS. |
| **3. Codec de Protocolo** | `ReferenceJsonBlePacketCodec` (`BlePacketCodec`) | `core/ble/` — **Kotlin puro** (usa `FlatJsonParser` próprio, sem `org.json`) | Validar tamanho (`8..244 B`) e UTF-8 estrito; decodificar JSON plano identificando `SOS_TRIGGER` ou `DEVICE_STATUS` pelo campo `"message_type"` (independentemente de UUID/characteristic GATT); bloquear chaves geográficas proibidas (`PROHIBITED_GEO_KEYS`); codificar `BleAckCommand` em JSON plano UTF-8. | Não depender de `BleCharacteristicRole` para decodificar linhas SPP; não gerenciar conexão nem persistência. |
| **4. Validação Semântica** | `BlePacketValidator` | `core/ble/` — **Kotlin puro** | Verificar `protocolVersion == 1`, existência de pulseira associada (`NO_ASSOCIATED_DEVICE`), correspondência exata `device_id == associatedDeviceId` (`UNASSOCIATED_DEVICE`), idempotência por `event_id` já persistido (`DuplicateEvent`) e monotonicidade estrita `sequence > lastAcceptedSequenceForDevice` (`NON_MONOTONIC_SEQUENCE`). | Não acessar `BluetoothSocket`, Room diretamente ou UI. |
| **5. Coordenador e Domínio SOS** | `BleSosCoordinator`, `SosStateMachine`, `SosHistoryRepository`, `SosLocationCoordinator` | `core/ble/`, `domain/`, `core/location/` — **Kotlin puro** (interfaces/repositórios) | Orquestrar transição na `SosStateMachine`; persistir `SosEvent` (`LOCAL_EVENT_SAVED`) no Room **antes** do `ACK`; enviar `ACK` correlacionado; enfileirar `SEND_BLE_ACK` na Outbox em falha de escrita e drenar pendências ao reconectar; atualizar dispositivo em `DEVICE_STATUS`; abrir `EmergencySession` e acionar fluxo de localização do smartphone. | **Regra estrita:** zero dependência de `BluetoothSocket`, `BluetoothDevice`, características GATT, UUIDs GATT ou APIs Android. |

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
- **Limite inicial de payload:** **244 bytes** em UTF-8, **sem contar o delimitador** (`\n` ou `\r\n`), e mínimo de **8 bytes** (`MIN_PAYLOAD_BYTES = 8`, `MAX_PAYLOAD_BYTES = 244`), alinhado às constantes atuais de [`BleProtocol.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/core/ble/BleProtocol.kt). Esse limite inicial permanece **sujeito à validação dos buffers de recepção e memória SRAM do firmware no Arduino UNO R3** (ver Seção 10).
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

Para tornar o recebimento determinístico e imune a falhas de stream, o `SerialLineFramer` deve seguir as regras abaixo:

### 4.1 Máquina de estados de recepção (`SerialLineFramer`)

O framer opera por conexão ativa com dois estados mutuamente exclusivos:
1. **`ACCUMULATING` (estado padrão):** acumula bytes recebidos no buffer interno de capacidade fixa (`maxPayloadBytes + 1` bytes para acomodar `\r` antes de `\n`).
2. **`DISCARDING_OVERSIZED_LINE` (estado de proteção e ressicronização):** descarta bytes em custo de memória $O(1)$ após detectar excedente de tamanho, aguardando o próximo `\n` (`0x0A`) para voltar ao estado `ACCUMULATING`.

### 4.2 Regras operacionais do framing RX

| Cenário | Comportamento Obrigatório |
| :--- | :--- |
| **Mensagem fragmentada em múltiplas leituras** | Ex.: `{"protocol_` no 1º `read()`, restante no 2º `read()`. Os bytes permanecem no acumulador até o byte `0x0A` (`\n`), só então sendo emitidos como uma linha completa. |
| **Múltiplas mensagens em uma única leitura** | Ex.: `{"message_type":"DEVICE_STATUS",...}\n{"message_type":"SOS_TRIGGER",...}\n` em um único `read()`. O framer itera por todo o chunk e emite uma lista ordenada FIFO de todos os quadros completos encontrados. |
| **Normalização LF (`\n`) e CRLF (`\r\n`)** | Ao encontrar `0x0A` (`\n`), se o último byte acumulado for `0x0D` (`\r`), o `\r` final é removido antes de contabilizar o tamanho útil e antes de entregar ao codec. Um payload útil de exatamente **244 bytes** terminado por `\r\n` (total 246 bytes no fio) deve ser **aceito**. |
| **Linhas vazias ou apenas whitespace** | Linhas com `0 bytes` após remoção de `\r` (ex.: `\n`, `\r\n`, ou `\r\n\r\n` no boot da UART) ou compostas apenas por espaços/tabs ASCII são descartadas silenciosamente no framer (contabilizadas apenas em log/métrica de debug) sem gerar erro nem abortar a conexão. |
| **Linha excedente ao limite (`> 244 bytes` úteis)** | Ao receber um byte diferente de `\n` quando o buffer já atingiu `244 bytes` úteis (considerando eventual `\r` pendente), o buffer é imediatamente limpo (`clear()`), um evento diagnóstico `FrameTooLarge` é emitido uma única vez para aquela linha e o framer entra em `DISCARDING_OVERSIZED_LINE`. Ao encontrar o próximo `\n`, retorna a `ACCUMULATING`, garantindo que a **próxima mensagem válida não seja contaminada** e impedindo `OutOfMemoryError`. |
| **Caracteres `\r` isolados sem `\n`** | `\r` sozinho não atua como delimitador de quadro; permanece tratado como dado comum até a chegada de `\n` (exceto quando é o último byte imediatamente anterior a `\n`). |
| **Desconexão / `EOF` com linha parcial pendente** | Se o socket fechar ou lançar `IOException`, chama-se `framer.reset()`, descartando quaisquer bytes parciais sem `\n` final. Nunca enviar quadro truncado ao codec. |

### 4.3 Tratamento de erros de codec e semântica sem derrubar o enlace

Após uma linha completa válida em tamanho ser entregue pelo `SerialLineFramer`:

1. **UTF-8 inválido (`INVALID_UTF8`) ou JSON malformado (`MALFORMED_SYNTAX`) / tamanho `< 8 bytes` (`PAYLOAD_TOO_SMALL`):** a linha é rejeitada e registrada em log técnico; o loop de leitura do `BluetoothSocket` **continua ativo** aguardando a próxima linha.
2. **Tipo desconhecido (`UNSUPPORTED_MESSAGE_TYPE`) ou comando invertido (ex.: `ACK` vindo no canal RX):** a linha é descartada sem alterar estado SOS ou dispositivo.
3. **Chaves de localização proibidas (`PROHIBITED_LOCATION_FIELD`):** rejeição imediata e log explícito de violação arquitetural.
4. **Falhas semânticas (`NO_ASSOCIATED_DEVICE`, `UNASSOCIATED_DEVICE`, `NON_MONOTONIC_SEQUENCE`):** o `BlePacketValidator` rejeita apenas o evento suspeito/regressivo sem fechar o socket RFCOMM.

### 4.4 Regras de framing TX (Android → Arduino)

1. `ReferenceJsonBlePacketCodec.encodeAck(...)` gera o JSON plano UTF-8 validado (`<= 244 bytes`, sem `\n` ou `\r` no conteúdo).
2. A camada de framing/transporte acrescenta exatamente um byte `0x0A` (`\n`) ao final.
3. A escrita no `BluetoothSocket.outputStream` (`write(framedBytes)` seguido de `flush()`) ocorre em `Dispatchers.IO` protegida por `Mutex` dedicado de escrita, evitando intercalação de bytes caso haja reenvio simultâneo de ACK.

---

## 5. Fluxo Completo de SOS até ACK

```mermaid
sequenceDiagram
    autonumber
    actor User as Usuário
    participant HW as Arduino UNO R3 + HC-06
    participant Transport as ClassicSppTransport (Dispatchers.IO)
    participant Framer as SerialLineFramer
    participant Codec as ReferenceJsonBlePacketCodec
    participant Validator as BlePacketValidator
    participant Coord as BleSosCoordinator + SosStateMachine
    participant Room as Room (SosHistoryRepository)
    participant Loc as SosLocationCoordinator + FGS

    User->>HW: Pressiona botão S1
    HW->>Transport: UART -> HC-06 -> RFCOMM: {"protocol_version":1,"message_type":"SOS_TRIGGER",...}\n
    Transport->>Framer: feed(chunk, bytesRead)
    Framer-->>Transport: linha completa (sem \r\n, <= 244 B)
    Transport-->>Coord: inboundNotifications (rawPayload)
    Coord->>Codec: decodeInboundLine(rawPayload)
    Codec-->>Coord: SosEventDecoded(deviceId, eventId, sequence)
    Coord->>Room: getEventById(eventId) e getLastDeviceSequence(deviceId)
    Coord->>Validator: validateSosEvent(payload, associatedDeviceId, persisted, lastSeq)
    Validator-->>Coord: ValidNewEvent
    Coord->>Coord: SosStateMachine.onBleSosReceived(receivedAt = clock())
    Coord->>Room: saveEvent(LOCAL_EVENT_SAVED) [OBRIGATÓRIO ANTES DO ACK]
    Room-->>Coord: Persistência local confirmada
    Coord->>Codec: encodeAck(LOCAL_PERSISTED)
    Codec-->>Coord: JSON ACK UTF-8
    Coord->>Transport: writeAck(ackBytes)
    Transport->>Transport: anexa \n + write() + flush() sob Mutex em Dispatchers.IO
    Transport-->>HW: {"protocol_version":1,"message_type":"ACK","event_id":"evt-000001","ack_status":"LOCAL_PERSISTED"}\n
    Coord->>Room: saveEvent(ACK_SENT)
    Coord->>Loc: initiateEmergencySessionFlow() -> cria sessão + ativa SosLocationForegroundService (smartphone)
```

### Ordem invariante obrigatória

1. Recepção física de bytes em `Dispatchers.IO` e reconstrução da linha no `SerialLineFramer`.
2. Decodificação UTF-8 / JSON plano (`decodeInboundLine`) e validação semântica (`BlePacketValidator`).
3. Transição da `SosStateMachine` e gravação síncrona/transacional no Room (`saveEvent` com `SosEventStage.LOCAL_EVENT_SAVED`) **antes de qualquer escrita no `OutputStream`**.
4. Codificação e envio físico do `ACK` (`LOCAL_PERSISTED` + `\n` + `flush()`).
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

## 7. Estratégia de Compatibilidade Incremental com Coordenador e Simulador Existentes

Para reduzir risco de regressão e cumprir a diretriz de **não realizar renomeação em massa nesta fase**, a transição na próxima tarefa deve ser feita por evolução incremental das abstrações existentes:

### 7.1 Preservação dos nomes públicos atuais (etapa atual e próxima)

Permanecem com seus nomes atuais: `BleTransport`, `SelectableBleTransport`, `BleSosCoordinator`, `BlePacketCodec`, `ReferenceJsonBlePacketCodec`, `BlePacketValidator`, `DemoMockBleSimulator`, `BleLinkContract`, `BleLinkStatus` e `BleMonitorForegroundService`. A dívida semântica do prefixo `Ble*` fica registrada conscientemente para eventual refatoração cosmética isolada após a estabilização em hardware real.

### 7.2 Eliminação do acoplamento obrigatório a `BleCharacteristicRole`

No código atual ([`BlePacketCodec.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/core/ble/BlePacketCodec.kt#L35-L120)), `decodeNotification(role, rawBytes)` exige que o transporte informe antecipadamente se os bytes vieram da característica `SOS_EVENT` ou `DEVICE_STATUS`. Em Bluetooth Classic SPP todos os pacotes chegam pelo **mesmo canal serial**.

Estratégia incremental sem quebrar testes antigos:
1. Adicionar à interface `BlePacketCodec` o método `fun decodeInboundLine(rawBytes: ByteArray): BleDecodeResult` que valida tamanho/UTF-8/JSON e despacha diretamente por `fields["message_type"]` (`"SOS_TRIGGER"` → `decodeSosEvent`, `"DEVICE_STATUS"` → `decodeDeviceStatus`, outros → `Rejected(UNSUPPORTED_MESSAGE_TYPE)`).
2. Manter `decodeNotification(role, rawBytes)` como método de compatibilidade (validando coerência de `role` quando fornecido por chamadores legados).
3. Em `BleInboundNotification` ([`BleTransport.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/core/ble/BleTransport.kt#L86-L93)), tornar `role: BleCharacteristicRole? = null` opcional. `ClassicSppTransport` emitirá notificações com `role = null`, e `BleSosCoordinator` usará `codec.decodeInboundLine(notification.rawPayload)` quando `role == null` (ou para ambos os modos).

### 7.3 Adaptação de `BleTransport`, `BleTransportMode` e `BleTransportSnapshot`

1. Adicionar `BleTransportMode.PHYSICAL_SPP` (mantendo `DEMO_MOCK`; `PHYSICAL_GATT` pode ser marcado como `@Deprecated` até remoção segura de testes legados).
2. Em `ClassicSppTransport`, a propriedade `isContractConfigured` será `true` por padrão (UUID SPP padrão já conhecido) — a prontidão de conexão dependerá apenas de Bluetooth habilitado, permissão `BLUETOOTH_CONNECT` e `PairedDevice.bluetoothAddress` válido e pareado.
3. O fluxo de estados de `ClassicSppTransport` será simplificado para `DISCONNECTED → CONNECTING → READY` (ou `ERROR`), pulando `DISCOVERING_SERVICES` e `ENABLING_NOTIFICATIONS`, enquanto `BleSosCoordinator` e `BleMonitorForegroundService` continuam funcionando normalmente pois já monitoram o conjunto de fases ativas incluindo `CONNECTING` e `READY`.
4. Sobre `readDeviceStatus()`: atualmente nenhum código de produção em `core/`, `app/` ou `presentation/` chama `BleTransport.readDeviceStatus()`. Em `ClassicSppTransport`, esse método deve retornar falha explícita controlada (`UnsupportedOperationException("Status no contrato SPP é espontâneo; consulta ativa desabilitada")`) sem enviar nenhum comando pela serial.

### 7.4 Compatibilidade com `DemoMockBleSimulator`

O [`DemoMockBleSimulator`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/core/ble/DemoMockBleSimulator.kt) já usa `ReferenceJsonBlePacketCodec` para codificar/emitir frames em memória e simular cenários (`emitValidSos`, `reemitLastDuplicateSos`, `emitInvalidSequenceSos`, `emitDeviceStatus`, `emitCorruptedPayload`, `emitIncompatibleProtocolVersion`, `emitUnassociatedIntruderSos`, `setAutoAckDropMode`).

Na próxima tarefa, o simulador pode:
- Preservar todos os botões e cenários já testados no roteiro Android;
- Opcionalmente encaminhar seus bytes serializados com `\n` por uma instância real de `SerialLineFramer` (incluindo um cenário opcional de stream fragmentado/múltiplas linhas no mesmo buffer) para exercitar o pipeline completo de framing no modo `DEMO / MOCK`.

---

## 8. Inventário Detalhado dos Pontos do Código que Precisarão Mudar

### 8.1 Novos arquivos planejados para a próxima tarefa

| Arquivo Novo | Camada / Responsabilidade |
| :--- | :--- |
| `android/app/src/main/java/br/edu/pulseirasos/android/core/ble/SerialLineFramer.kt` | Máquina de estados de framing serial (`ACCUMULATING` / `DISCARDING_OVERSIZED_LINE`), suporte LF/CRLF, limite `244 B`, `reset()`, framing TX `+ \n`. |
| `android/app/src/main/java/br/edu/pulseirasos/android/platform/ble/ClassicSppTransport.kt` | Implementação de `BleTransport` sobre `BluetoothSocket` RFCOMM (`SPP_UUID`), abstração de conector de socket testável, leitura em `Dispatchers.IO`, escrita sincronizada, detecção de EOF/ACL e reconexão com backoff. |
| `android/app/src/test/java/br/edu/pulseirasos/android/core/ble/SerialLineFramerTest.kt` | Cobertura unitária completa de fragmentação, aglutinação, CRLF, linhas vazias e overflow `> 244 B`. |
| `android/app/src/test/java/br/edu/pulseirasos/android/platform/ble/ClassicSppTransportTest.kt` | Testes JVM com `PipedInputStream`/`PipedOutputStream` ou conector fake validando leitura, escrita `ACK+\n`, queda e backoff. |

### 8.2 Arquivos existentes que precisarão de alteração pontual

| Arquivo Atual | Pontos / Símbolos Afetados | Mudança Necessária na Próxima Tarefa |
| :--- | :--- | :--- |
| [`BleProtocol.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/core/ble/BleProtocol.kt) | `BleProtocol`, `BleCharacteristicRole`, `BleGattConfig` | Adicionar `SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")`; depreciar `CLIENT_CHARACTERISTIC_CONFIG_UUID` e `BleGattConfig`; atualizar KDoc refletindo Bluetooth Classic SPP. |
| [`BlePacketCodec.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/core/ble/BlePacketCodec.kt) | `BlePacketCodec`, `ReferenceJsonBlePacketCodec.decodeNotification` | Adicionar `decodeInboundLine(rawBytes: ByteArray): BleDecodeResult` roteando por `"message_type"`; manter `decodeNotification` como ponte compatível; alinhar `encodeDeviceStatusFrame` caso deseje emitir `"battery_pct":null` explícito (decodificador já aceita `null` e campo omitido). |
| [`BleTransport.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/core/ble/BleTransport.kt) | `BleTransportMode`, `BleTransportSnapshot`, `BleInboundNotification`, `BleTransport.readDeviceStatus` | Adicionar `PHYSICAL_SPP`; atualizar `transportModeLabel`; tornar `role: BleCharacteristicRole? = null`; depreciar/documentar `readDeviceStatus()` como não aplicável ao SPP espontâneo. |
| [`BleSosCoordinator.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/core/ble/BleSosCoordinator.kt) | `handleInboundNotification`, drenagem Outbox `SEND_BLE_ACK`, `linkStatus` | Chamar `codec.decodeInboundLine(...)` quando `role == null`; ao transicionar `snapshot.phase` para `READY`, drenar operações pendentes `SEND_BLE_ACK` na Outbox; atualizar strings de estado que citam GATT. |
| [`DemoMockBleSimulator.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/core/ble/DemoMockBleSimulator.kt) | `emitRaw`, cenários de simulação | Passar frames emitidos pelo `SerialLineFramer` (`+ \n`) mantendo compatibilidade de assinaturas com `DeviceViewModel`; opcionalmente expor cenário de pacotes fragmentados/múltiplos. |
| [`AndroidBleGattAdapter.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/platform/ble/AndroidBleGattAdapter.kt) | Classe inteira | Substituir sua instanciação no grafo de dependências por `ClassicSppTransport` (depreciar ou remover após atualização dos testes legados). |
| [`AppContainer.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/app/AppContainer.kt#L33-L88) | `physicalBleAdapter` | Trocar `AndroidBleGattAdapter` por `ClassicSppTransport` conectado ao `SerialLineFramer` e ao `BluetoothAdapter` do sistema. |
| [`PlatformProviders.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/platform/PlatformProviders.kt#L33-L58) | `AppRuntimeConfig`, `bleGattConfig`, utilitários Bluetooth | Remover dependência de `bleGattConfig` como pré-requisito para enlace físico; adicionar consulta segura a `BluetoothAdapter.bondedDevices` (somente com `BLUETOOTH_CONNECT`) e validação MAC (`BluetoothAdapter.checkBluetoothAddress`). |
| [`build.gradle.kts`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/build.gradle.kts#L30-L61) | `buildConfigField("String", "BLE_*_UUID", ...)` | Limpar os 4 campos GATT `"UNCONFIGURED"` (quando `BleGattConfig` for removido do `AppRuntimeConfig`) e ajustar `versionName` se aplicável. |
| [`AndroidManifest.xml`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/AndroidManifest.xml) | `<uses-feature>` BLE | Substituir ou complementar `android.hardware.bluetooth_le` por `android.hardware.bluetooth` (`required="false"`). Manter `BLUETOOTH` (`maxSdkVersion="30"`), `BLUETOOTH_CONNECT` e `FOREGROUND_SERVICE_CONNECTED_DEVICE`. Avaliar `BLUETOOTH_SCAN` apenas se houver discovery in-app (ver Seção 10). |
| [`SosForegroundServices.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/platform/service/SosForegroundServices.kt#L141-L215) | `BleMonitorForegroundService` | Atualizar textos das notificações (ID `4101`) de `"BLE"` para `"Bluetooth"` / `"pulseira"`; garantir verificação de `BLUETOOTH_CONNECT` antes de `startForeground` em `connectedDevice`. |
| [`Repositories.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/domain/repository/Repositories.kt#L51-L62), `RoomEntitiesAndDaos.kt`, `RoomRepositories.kt` | `BleLinkStatus` defaults e `PendingOperationDao` | Atualizar mensagem padrão de `BleLinkStatus` (`"Bluetooth Classic SPP (HC-06)"`) e adicionar método no DAO/repositório para listar/concluir `PendingOperation` de ACK após reenvio bem-sucedido (sem alterar schema SQLite/Room v3). |
| [`DeviceScreen.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/presentation/screens/DeviceScreen.kt), [`SosViewModels.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/presentation/viewmodel/SosViewModels.kt) | `DeviceViewModel`, `SettingsViewModel`, textos de UI | Atualizar labels de `"BLE GATT"` para `"Bluetooth Classic SPP (HC-06)"`; disponibilizar seletor dos dispositivos já pareados (`bondedDevices`) para preencher `bluetoothAddress` e `displayName` sem digitação manual propensa a erros. |

### 8.3 Subsistemas que NÃO devem ser alterados

- [`BlePacketValidator.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/main/java/br/edu/pulseirasos/android/core/ble/BlePacketValidator.kt) (lógica semântica intacta);
- `SosStateMachine`, `SosLocationCoordinator`, `PlatformLocationProvider` / `FakePhoneLocationProvider`, `SosLocationForegroundService`, `AndroidSosNotificationController`;
- Definições de tabelas/colunas do Room (`PulseiraSosDatabase` v3 / `schemas/.../3.json`);
- [`firestore.rules`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/firestore.rules), [`database.rules.json`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/database.rules.json) e `public/**`.

---

## 9. Plano de Testes Necessários

### 9.1 Testes unitários JVM (execução rápida sem emulador/hardware)

1. **`SerialLineFramerTest`:**
   - Recepção de linha única terminada em `\n` e em `\r\n` (CRLF).
   - Fragmentação severa: entrega de um JSON `SOS_TRIGGER` partido em 3 chunks arbitrários e também **1 byte por vez**.
   - Aglutinação: duas ou três mensagens completas (`DEVICE_STATUS` + `SOS_TRIGGER` + duplicata) recebidas em uma única chamada `feed()`, validando ordem FIFO.
   - Descarte silencioso de linhas vazias (`\n`, `\r\n\r\n`, espaços + `\n`).
   - Teste de fronteira exata: payload de **244 bytes + `\n`** (aceito), **244 bytes + `\r\n`** (aceito), **245 bytes + `\n`** (rejeitado como `FrameTooLarge`).
   - Ataque/ruído de overflow: **10.000 bytes** contínuos sem `\n` seguidos de `\n` + `SOS_TRIGGER` válido — garantindo memória constante e **ressincronização imediata** da linha seguinte.
   - `reset()` na desconexão descartando fragmento parcial sem emitir frame corrompido.
2. **`BlePacketCodecAndValidatorTest` (extensão):**
   - `decodeInboundLine(...)` sem `BleCharacteristicRole` para os 4 exemplos exatos deste ADR (`SOS_TRIGGER`, `DEVICE_STATUS` com `battery_pct: null` e inteiro `0..100`, rejeição de `ACK` recebido no canal RX, UTF-8 inválido, JSON malformado e `PROHIBITED_LOCATION_FIELD`).
3. **`ClassicSppTransportTest` (via streams in-memory / conector fake):**
   - Conexão bem-sucedida com socket fake (`PipedInputStream` / `PipedOutputStream`);
   - Reconstrução e emissão em `inboundNotifications` de stream fragmentado/aglutinado;
   - Escrita de `ACK` garantindo término em `\n` e `flush()`;
   - Detecção de queda por `EOF` (`read() == -1`) e `IOException`, fechamento limpo do socket e contagem do backoff exponencial limitado;
   - Cancelamento de reconexão em `disconnect()`.
4. **`BleSosCoordinatorAndSimulatorTest` (extensão):**
   - Prova de ordem: `Room.saveEvent(LOCAL_EVENT_SAVED)` acontece **antes** da escrita do `ACK` no transporte;
   - Retransmissão gerando `ACK DUPLICATE_PERSISTED` sem duplicar `EmergencySession`;
   - Falha na escrita do `ACK` enfileirando `SEND_BLE_ACK` e **reenvio automático após transição do transporte para `READY`**.
5. **Testes existentes de ciclo de vida e localização:**
   - Adaptar referências de fixture `BleTransportMode` nos testes [`SosSessionRecoveryAndLifecycleTest.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/test/java/br/edu/pulseirasos/android/core/location/SosSessionRecoveryAndLifecycleTest.kt), [`SosNotificationAndLifecycleTest.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/test/java/br/edu/pulseirasos/android/core/notification/SosNotificationAndLifecycleTest.kt) e [`ConnectivityAndSettingsStartupTest.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/test/java/br/edu/pulseirasos/android/platform/ConnectivityAndSettingsStartupTest.kt) sem enfraquecer nenhuma asserção de FGS, notificação ou recuperação de sessão.

### 9.2 Testes instrumentados e em bancada com hardware real (UNO R3 + HC-06)

1. Regressão de [`SosForegroundServicesInstrumentedTest.kt`](file:///c:/Users/Jessica/Documents/Projetos/pulseira-sos/android/app/src/androidTest/java/br/edu/pulseirasos/android/platform/service/SosForegroundServicesInstrumentedTest.kt) confirmando compatibilidade de `BleMonitorForegroundService` (`connectedDevice`) e `SosLocationForegroundService` (`location`) no `targetSdk = 35`.
2. **Bancada física UNO R3 + HC-06:**
   - Pareamento prévio via configurações do Android e associação do dispositivo no app;
   - Conexão RFCOMM mantida em segundo plano com tela bloqueada;
   - Acionamento físico do botão S1 → persistência no Room → confirmação do recebimento integral do JSON `ACK` (99 bytes) no monitor serial/LED do Arduino;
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

1. **Confirmação do formato físico das mensagens e variante/firmware do módulo HC-06:**
   - Validar se o módulo HC-06 adotado suporta integralmente payloads JSON UTF-8 de até 244 bytes sem quebras ou banners AT espúrios, se o envelope JSON proposto (`SOS_TRIGGER`, `ACK`, `DEVICE_STATUS`) cabe na SRAM disponível do ATmega328P junto à biblioteca serial escolhida, e qual variante de firmware HC-06 (`linvor` / `hc01.com`) está embarcada.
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
