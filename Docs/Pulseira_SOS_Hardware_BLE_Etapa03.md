# Pulseira SOS — Contrato BLE Desacoplado, Simulador e Pendências de Hardware (Etapa 03)

> **Data:** 24/11/2026  
> **Fonte normativa:** `Docs/Pulseira_SOS_Android_v1.2.md` (substitui decisões conflitantes da v1.1)  
> **Escopo desta entrega:** Contrato BLE GATT desacoplado, parser/codec puro, validador semântico, persistência Room antes de ACK, simulador explícito `DEMO / MOCK`, adaptador GATT Android configurável e registro formal das pendências elétricas/BLE do protótipo Arduino Uno R3.

---

## 1. Contexto Físico Obrigatório (Arduino Uno R3 + `SHEI LA.pdf`)

### 1.1. Componentes Confirmados na Lista Atual

| Ref. | Qtd. | Componente | Papel no Protótipo |
| :--- | :---: | :--- | :--- |
| `U1` | 1 | **Arduino Uno R3** (`ATmega328P`) | Microcontrolador principal da bancada |
| `S1` | 1 | Botão táctil | Acionamento físico do pedido SOS |
| `D1` + `R1` | 1 + 1 | LED vermelho + resistor `220 Ω` | Sinalização visual local |
| `M1` + `T1` + `R2` | 1 + 1 + 1 | Motor de vibração + transistor NPN (BJT) + resistor de base `1 kΩ` | Retorno tátil chaveado por transistor (nunca direto em GPIO) |
| — | 1 | Placa de ensaio pequena (*protoboard*) | Montagem experimental de bancada |

### 1.2. Decisões Arquiteturais Inegociáveis (v1.2)
1. **Zero GPS/GNSS na pulseira:** o Arduino Uno R3 não possui módulo receptor de satélite e **não existe característica `GPS_LOCATION` no BLE**. Nenhuma coordenada é gerada ou transmitida pelo firmware.
2. **Localização exclusiva do smartphone durante SOS (Etapa 04):** a posição será obtida pelo provedor do próprio telefone Android (`PHONE`) somente durante uma sessão SOS ativa, podendo não coincidir com a posição física da pulseira.
3. **Sem UUIDs ou pinagem inventados:** o adaptador GATT físico permanece em estado explícito `UNCONFIGURED` até que o módulo BLE externo seja escolhido e os UUIDs sejam formalizados.

---

## 2. Pendências Reais de Hardware e Eletrônica (Circuito NÃO Validado)

> **Atenção:** O circuito **não deve ser declarado eletricamente validado** até o fechamento dos itens abaixo na bancada.

1. **Módulo BLE externo ausente na lista atual:**
   - O Arduino Uno R3 não possui rádio Bluetooth integrado.
   - O módulo externo a selecionar **deve obrigatoriamente suportar BLE Peripheral / GATT Server** com características **Notify** (`SOS_EVENT`, `DEVICE_STATUS`) e **Write** (`APP_COMMAND`).
   - Módulos de **Bluetooth Clássico SPP isolado** (como `HC-05` / `HC-06`) **não atendem** ao contrato BLE GATT do aplicativo Android.
2. **Compatibilidade de nível lógico (`5 V` vs. `3,3 V`):**
   - Os pinos digitais do Arduino Uno R3 operam em `5 V`, enquanto a quase totalidade dos módulos BLE externos opera em `3,3 V` sem tolerância a `5 V` no pino `RX`. É necessário divisor resistivo ou conversor de nível lógico bidirecional conforme o datasheet do módulo escolhido.
3. **Proteção contra força contraeletromotriz (*flyback diode*) no motor `M1`:**
   - A lista atual (`SHEI LA.pdf`) relaciona `M1`, `T1` (NPN) e `R2` (`1 kΩ`), mas **não confirma um diodo de roda-livre (*flyback*)** em antiparalelo com o motor indutivo `M1`. Sem esse diodo, picos de tensão reversa no desligamento podem danificar o transistor `T1` ou causar reset no `ATmega328P`.
4. **Especificação elétrica do transistor `T1` e do motor `M1`:**
   - Confirmar código comercial e pinagem física (`E-B-C` vs `C-B-E`) do transistor NPN `T1`, tensão nominal e corrente de pico/partida (*stall current*) do motor `M1`, garantindo que `Ic_max` de `T1` e o ganho com `R2 = 1 kΩ` sejam adequados.
5. **Fonte de alimentação / bateria vestível e aterramento comum:**
   - A lista atual não especifica bateria, regulador de tensão, circuito de carga nem sensor de nível de bateria (`battery_pct` permanece opcional/`null` no protocolo). Todos os subcircuitos (Uno R3, estágio do motor e futuro módulo BLE) exigem `GND` comum.
6. **Pinagem física no Uno R3:**
   - O esquemático `SHEI LA.pdf` não deve ser usado para inferir números de pinos sem conferência física. No esqueleto `firmware/uno_r3_sos_bench_skeleton/uno_r3_sos_bench_skeleton.ino`, os pinos estão marcados com `EXAMPLE_BENCH_PIN_*` e diretiva `#warning` de bancada não validada.

---

## 3. Arquitetura BLE Implementada no Android (Etapa 03)

### 3.1. Camadas e Arquivos

| Componente | Caminho | Responsabilidade |
| :--- | :--- | :--- |
| `BleProtocol` / `BleGattConfig` | `android/.../core/ble/BleProtocol.kt` | Constantes de versão (`v1`), limites de payload (`8..244` bytes), papéis `SOS_EVENT` / `DEVICE_STATUS` / `APP_COMMAND` e configuração injetável sem UUIDs fictícios |
| `BlePacketCodec` / `ReferenceJsonBlePacketCodec` | `android/.../core/ble/BlePacketCodec.kt` | Codec puro Kotlin substituível (sem `android.*` nem `org.json`), validação estrita UTF-8 e bloqueio explícito de campos geográficos proibidos |
| `BlePacketValidator` | `android/.../core/ble/BlePacketValidator.kt` | Validação de versão, vínculo obrigatório com `deviceId` associado, detecção de `eventId` duplicado e monotonia estrita de `sequence` |
| `BleTransport` / `SelectableBleTransport` | `android/.../core/ble/BleTransport.kt` | Abstração observável (`StateFlow<BleTransportSnapshot>`, `Flow<BleInboundNotification>`) e chaveamento explícito entre GATT físico e simulador `DEMO / MOCK` |
| `DemoMockBleSimulator` | `android/.../core/ble/DemoMockBleSimulator.kt` | Simulador explícito `DEMO / MOCK` cobrindo conexão, `SOS_EVENT` válido, `DEVICE_STATUS`, duplicidade, sequência regressiva, payload corrompido, versão incompatível, intruso, queda de link e falha de ACK |
| `AndroidBleGattAdapter` | `android/.../platform/ble/AndroidBleGattAdapter.kt` | Cliente Android `BluetoothGatt` real com descoberta de `SOS_SERVICE`, habilitação de CCCD (`0x2902`), escrita em `APP_COMMAND`, reconexão com backoff limitado e `gatt.close()` |
| `BleSosCoordinator` | `android/.../core/ble/BleSosCoordinator.kt` | Orquestrador entre BLE, Room (`SosHistoryRepository` / `DeviceRepository`) e `SosStateMachine`, garantindo persistência antes do ACK e ACK idempotente |

### 3.2. Fluxo Obrigatório: Persistência Local Antes do ACK e Idempotência

```mermaid
sequenceDiagram
    participant BLE as Pulseira / Simulador BLE
    participant Coord as BleSosCoordinator
    participant Room as Room (SosHistoryRepository)
    participant SM as SosStateMachine

    BLE->>Coord: Notify SOS_EVENT (device_id, event_id, sequence)
    Coord->>Coord: Decode + Validate (versão, deviceId associado, sequência)
    alt Novo event_id válido
        Coord->>SM: ReceiveSosTrigger (BLE_RECEIVED)
        Coord->>Room: saveEvent(LOCAL_EVENT_SAVED)
        Coord->>SM: ConfirmLocalEventSaved (LOCAL_PERSISTED)
        Coord->>BLE: Write APP_COMMAND ACK(event_id, LOCAL_PERSISTED)
        Note over Coord,Room: Se o ACK falhar, o evento permanece salvo no Room e entra na outbox (SEND_BLE_ACK)
    else event_id já persistido (repetição BLE)
        Coord->>BLE: Write APP_COMMAND ACK(event_id, DUPLICATE_PERSISTED)
        Note over Coord,SM: Nenhuma nova sessão ou evento duplicado é criado
    end
```
