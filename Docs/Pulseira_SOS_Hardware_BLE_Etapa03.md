> [!WARNING] Documento histórico — substituído pelas especificações finais da Tarefa 10
> Este documento reflete a fase intermediária anterior em que se cogitava BLE GATT/UUIDs antes da consolidação definitiva de **Bluetooth Clássico SPP (RFCOMM / HC-06)** e das regras atuais de retenção e notificação. Consulte a documentação canônica vigente: [`Docs/DOCUMENTACAO_TECNICA.md`](DOCUMENTACAO_TECNICA.md), [`Docs/ARQUITETURA_E_CONTRATOS.md`](ARQUITETURA_E_CONTRATOS.md) e [`Docs/ADR_BLUETOOTH_CLASSIC_SPP.md`](ADR_BLUETOOTH_CLASSIC_SPP.md).

# Pulseira SOS — Dependências Externas de Integração BLE

> **Referência normativa:** `Docs/Pulseira_SOS_Android_v1.2.md`  
> **Escopo deste repositório:** Desenvolvimento exclusivamente de software (aplicativo Android, regras/contratos de backend e portal web). Hardware, eletrônica e firmware da pulseira são dependências externas de integração e não fazem parte dos entregáveis deste repositório.

## 1. Dependências Externas para Conexão BLE Física

Para conectar o aplicativo Android a um dispositivo físico real em substituição ao simulador `DEMO / MOCK`, o contrato externo de integração deverá fornecer:

1. **Hardware de referência externo:** placa **Arduino Uno R3** operando fora do escopo de desenvolvimento deste repositório.
2. **Módulo BLE externo compatível:** como o Arduino Uno R3 não possui BLE nativo, a integração depende de módulo externo que opere como **BLE Peripheral / GATT Server** (perfis apenas de Bluetooth Clássico SPP não atendem ao cliente GATT Android).
3. **Propriedades GATT exigidas:** suporte a **Notify** (recepção de `SOS_EVENT` e, quando suportado, `DEVICE_STATUS`) e **Write** (envio de confirmação correlacionada `ACK` em `APP_COMMAND`).
4. **Definição oficial de UUIDs:** os UUIDs de `SOS_SERVICE`, `SOS_EVENT`, `DEVICE_STATUS` e `APP_COMMAND` ainda não foram definidos; até lá, o adaptador físico permanece explicitamente em estado `UNCONFIGURED`.
5. **Formato físico definitivo das mensagens:** a serialização binária/textual final no enlace BLE ainda não foi confirmada; o aplicativo mantém a interface `BlePacketCodec` desacoplada para substituição sem impacto no domínio ou na UI.
6. **Contrato formal de integração e identificação:** definição de provisionamento do `deviceId` lógico da pulseira (distinto do endereço `bluetoothAddress` da plataforma Android) antes da ativação em hardware real.
