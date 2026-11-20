# Pulseira SOS — Artefato de Contexto e Especificação para Desenvolvimento Android

> **Identificador:** PSOS-ANDROID-AGENT-001  
> **Versão:** 1.1  
> **Data:** 06/11/2026  
> **Tipo:** Especificação de produto, arquitetura e instruções para agente de desenvolvimento de software  
> **Projeto:** Pulseira SOS — sistema embarcado de alerta e compartilhamento de localização  
> **Plataforma do MVP:** Android  
> **Natureza:** Projeto acadêmico / protótipo funcional

---

## 0. Instruções principais para o agente de IA

Você é o agente de engenharia de software responsável por desenvolver o aplicativo Android do projeto **Pulseira SOS**. Use este arquivo como contexto funcional e técnico de referência durante toda a implementação.

### 0.1. Regras de trabalho

1. Antes de alterar arquivos, inspecione o repositório existente, identifique a estrutura, as tecnologias, os padrões e o que já está implementado. Não recrie um projeto existente sem necessidade.
2. Desenvolva somente o aplicativo Android neste escopo. O firmware da placa Arduino, o módulo GPS/GNSS embarcado, o backend e o mapa web são componentes integrados externos; crie interfaces e contratos para eles, sem presumir que seus códigos já existem.
3. Não invente UUIDs BLE, formatos binários, endpoints de produção, credenciais Firebase, tokens, números de telefone ou identificadores de dispositivo. Quando uma informação de integração não estiver definida, crie uma abstração configurável e documente a pendência.
4. Não substitua requisitos por simulações silenciosas. Recursos simulados devem ser explicitamente identificados como `mock`, `fake` ou `demo` e nunca apresentados como operação real.
5. Não implemente automação de tela, cliques simulados, macros de interface ou serviços de acessibilidade para controlar o WhatsApp.
6. Não coloque credenciais da Meta, chaves privadas ou segredos de backend no aplicativo Android. O aplicativo deve conversar com o backend autenticado; o backend é responsável pela integração empresarial com o WhatsApp.
7. Preserve a separação entre interface, regras de negócio, BLE, localização, persistência e rede. A interface não deve conter lógica de protocolo ou de autorização.
8. Utilize Kotlin, corrotinas e `Flow`/`StateFlow` para operações assíncronas e estados observáveis. Evite bloquear a thread principal.
9. Use tratamento explícito de erros, logs sem dados sensíveis e testes automatizados para regras importantes.
10. Não prometa execução incondicional em segundo plano. Implemente os mecanismos oficialmente suportados pelo Android, teste em aparelhos físicos e apresente limitações reais ao usuário.
11. Não marque uma tarefa como concluída apenas porque os arquivos foram criados. Compile o projeto, execute os testes disponíveis e informe claramente o que foi validado e o que depende de hardware, credenciais ou backend.
12. Se o protocolo BLE ou contrato do backend ainda não estiver definido, avance com interfaces, modelos de domínio e implementações simuladas isoladas. Não acople o aplicativo a valores fictícios como se fossem definitivos.

### 0.2. Decisões obrigatórias da arquitetura atual (versão 1.1)

1. O microcontrolador/placa da pulseira é da plataforma **Arduino**. O modelo exato ainda não está definido; não assumir Arduino UNO, Nano, Nano ESP32 ou qualquer outro modelo.
2. A pulseira possui receptor **GPS/GNSS embarcado**. Ele é a fonte oficial das coordenadas usadas no alerta e no mapa.
3. O Android **não captura a localização do telefone**. Não usar `FusedLocationProviderClient` (não utilizado nesta arquitetura), `LocationManager` do Android, GPS do smartphone, localização por rede ou permissões de localização para rastrear a pessoa.
4. O Android recebe `SOS_EVENT` e `GPS_LOCATION` via BLE GATT, confirma o evento por ACK, persiste e encaminha as coordenadas ao backend durante a sessão.
5. O app deverá receber o stream GNSS por característica BLE, com contrato semântico e codec desacoplado da implementação física.
6. BLE pode ser integrado à placa Arduino ou fornecido por módulo externo. O hardware escolhido precisa oferecer BLE Peripheral/GATT Server com Notify/Write; Bluetooth clássico SPP, isoladamente, não atende ao contrato BLE deste projeto.
7. O aplicativo mantém o serviço `connectedDevice` para comunicação BLE dentro das regras do Android. Não implementar serviço FGS do tipo `location` para rastrear o usuário.
8. A falta de fix GNSS não impede o registro da emergência nem o pedido de notificação; o mapa deve indicar posição pendente ou desatualizada.

### 0.3. Prioridade de fontes

Em caso de conflito, siga esta ordem:

1. Decisões explícitas do proprietário do projeto nesta conversa.
2. Este artefato, versão 1.1, é a referência vigente da arquitetura Android e do fluxo de localização.
3. A documentação técnica `Pulseira_SOS_Documentacao_Tecnica.pdf` (versão 1.0, 03/11/2026) é uma referência legada: ela descreve ESP32-C3 e GPS do smartphone. Em caso de conflito sobre hardware, origem das coordenadas, permissões ou fluxo BLE/GNSS, prevalece obrigatoriamente este artefato v1.1 e as decisões mais recentes do proprietário.
4. Contratos reais fornecidos pela equipe do firmware e do backend.
5. Documentação oficial atual do Android, Arduino, GNSS, Firebase e Meta.

Quando uma API ou biblioteca tiver mudado, consulte sua documentação oficial atual antes de implementar. Não copie exemplos antigos sem verificar compatibilidade com o `compileSdk`, `targetSdk` e versão do Android usados no projeto.

---

## 1. Contexto do produto

> **ATUALIZAÇÃO DE ARQUITETURA — versão 1.1:** a pulseira passou a utilizar uma placa da plataforma Arduino (modelo exato ainda não definido) e possui GPS/GNSS próprio. A fonte de coordenadas é o módulo embarcado na pulseira. O aplicativo Android não deve obter nem compartilhar a localização do telefone; deve receber os dados de posição transmitidos pela pulseira via BLE e encaminhá-los ao backend.

### 1.1. Visão geral

A **Pulseira SOS** é um sistema vestível de prevenção situacional. A pessoa utiliza uma pulseira com uma placa da plataforma **Arduino**, um botão físico e um módulo de posicionamento **GPS/GNSS embarcado**. Ao manter o botão pressionado pelo período configurado, a pulseira transmite um evento de emergência e os dados de localização disponíveis por **Bluetooth Low Energy (BLE)** para um smartphone Android previamente associado.

O aplicativo Android recebe e valida o evento SOS, recebe as coordenadas produzidas pelo GPS/GNSS da própria pulseira, registra uma sessão de emergência e encaminha o alerta e as atualizações de localização ao backend. O backend solicita a notificação ao contato de segurança previamente cadastrado e autorizado. O contato recebe um link temporário para acompanhar a posição da pulseira em um mapa web privado.

A pulseira é responsável por obter latitude, longitude, horário da captura e indicadores de qualidade do posicionamento. O smartphone atua como ponte de comunicação: recebe os dados por BLE e utiliza sua conexão com a internet para encaminhá-los ao backend. **O GPS do celular não é utilizado pelo projeto.** O modelo da placa Arduino, o modelo do receptor GNSS e a solução BLE ainda precisam ser definidos no contrato de hardware.

### 1.2. Objetivo do aplicativo

Desenvolver um aplicativo Android nativo que:

- associe uma pulseira baseada em Arduino ao usuário;
- mantenha a comunicação BLE com o dispositivo nas condições permitidas pelo Android;
- identifique o evento de botão SOS;
- confirme à pulseira que o evento foi recebido e persistido localmente;
- receba as coordenadas e os indicadores GNSS transmitidos pela pulseira;
- crie uma sessão de emergência sem exigir interação adicional com a tela do telefone;
- encaminhe ao backend as coordenadas capturadas pelo GPS/GNSS embarcado;
- acione o backend para notificar o contato selecionado;
- apresente claramente o estado da pulseira, da localização, da rede e da emergência;
- permita encerrar a sessão e interromper o compartilhamento;
- mantenha eventos pendentes quando houver falha temporária de conectividade.

### 1.3. Decisão do proprietário

- **Plataforma:** Android.
- **Automação desejada:** automática; após a configuração inicial e concessão das permissões, o usuário não deve precisar tocar no telefone para iniciar a emergência.
- **Finalidade:** projeto acadêmico e protótipo funcional.

### 1.4. Significado de “automático”

O acionamento automático significa que o evento BLE válido inicia o protocolo SOS no aplicativo, sem confirmação adicional na tela do telefone. Isso depende de:

- pulseira associada e conectada;
- Bluetooth habilitado;
- permissões concedidas;
- serviço de monitoramento em execução;
- permissões de Bluetooth/dispositivos próximos e execução de serviço compatíveis com a versão Android;
- conectividade externa para enviar dados ao backend e notificar o contato.

O aplicativo deve distinguir **acionamento**, **recebimento BLE**, **registro no backend**, **solicitação ao provedor**, **envio** e **entrega**. Nenhuma dessas confirmações pode ser apresentada como se confirmasse a etapa seguinte.

---

## 2. Escopo do aplicativo Android

### 2.1. Funcionalidades incluídas

| ID | Funcionalidade | Prioridade |
|---|---|---|
| RF01 | Configurar a aplicação e explicar as permissões necessárias. | Alta |
| RF02 | Associar uma pulseira por meio do fluxo de dispositivo companheiro e/ou BLE compatível. | Alta |
| RF03 | Conectar à placa Arduino ou ao módulo BLE da pulseira como cliente GATT. | Alta |
| RF04 | Monitorar a conexão e receber notificações da característica SOS. | Alta |
| RF05 | Validar identidade do dispositivo, versão, identificador e sequência do evento. | Alta |
| RF06 | Persistir o evento localmente antes de confirmá-lo ao dispositivo. | Alta |
| RF07 | Enviar ACK à pulseira após aceitação local do evento. | Alta |
| RF08 | Criar uma sessão SOS automaticamente. | Alta |
| RF09 | Receber e validar a localização do GNSS embarcado via BLE. | Alta |
| RF10 | Enviar coordenadas ao backend durante a sessão ativa. | Alta |
| RF11 | Consultar o estado da sessão e do alerta. | Alta |
| RF12 | Encerrar a emergência e cessar as atualizações de localização. | Alta |
| RF13 | Exibir estado da pulseira, bateria e conectividade. | Média |
| RF14 | Cadastrar e selecionar um contato principal de segurança. | Alta |
| RF15 | Consultar histórico de sessões e eventos. | Média |
| RF16 | Disponibilizar modo de teste que não envia alertas reais. | Alta |
| RF17 | Detectar e apresentar falhas de Bluetooth, GNSS da pulseira, internet e backend. | Alta |

### 2.2. Fora do escopo

- Aplicativo iOS.
- Desenvolvimento do firmware da placa Arduino e integração elétrica/lógica com o módulo GPS/GNSS (responsabilidade do subsistema embarcado).
- Comunicação celular própria na pulseira.
- Acesso ao GPS/localização do smartphone.
- Rastreamento quando o smartphone está indisponível.
- Detecção automática de perigo por áudio, voz, movimento ou IA.
- Integração direta com polícia, bombeiros, serviços médicos ou centrais públicas.
- Manipulação da interface do WhatsApp pessoal.
- Acionamento da função nativa do WhatsApp de compartilhamento de localização em tempo real.
- Armazenamento de credenciais empresariais da Meta no aplicativo.
- Garantia de funcionamento após “Forçar parada”, desativação de permissões ou desligamento de Bluetooth.

### 2.3. Premissas operacionais

- O usuário possui um smartphone Android compatível.
- A pulseira foi cadastrada e associada ao usuário.
- Bluetooth está habilitado e as permissões de dispositivos próximos estão concedidas.
- As permissões solicitadas pelo aplicativo foram concedidas.
- A pulseira possui placa Arduino, módulo GPS/GNSS e interface BLE compatíveis, previamente configurados.
- O GNSS embarcado fornece coordenadas e metadados por um protocolo definido pelo firmware.
- Há um contato principal cadastrado e autorizado a receber notificações pelo canal usado.
- O backend está configurado e autenticado.
- Internet móvel ou Wi-Fi pode estar disponível; quando não estiver, eventos e atualizações serão tratados como pendentes.

---

## 3. Funcionamento integrado da pulseira

### 3.1. Hardware de referência

A pulseira utilizará uma **placa da plataforma Arduino**, ainda sem modelo definido, conectada aos seguintes elementos:

- botão tátil momentâneo para acionamento SOS;
- módulo receptor GPS/GNSS embarcado, responsável por produzir as coordenadas sem depender do telefone;
- interface Bluetooth Low Energy (BLE), integrada à placa ou fornecida por módulo BLE externo compatível;
- bateria recarregável, circuito de carga, proteção e regulação adequados à placa e aos periféricos;
- LED indicador;
- motor vibratório acionado por transistor/MOSFET, quando instalado.

**Atenção à definição de hardware:** “Arduino” identifica uma plataforma/família de placas, não um modelo elétrico único. Nem toda placa Arduino possui rádio BLE integrado. A solução escolhida deverá atuar como BLE Peripheral/GATT Server e oferecer notificações GATT. Se a placa não oferecer BLE nativo, será necessário um módulo externo que implemente BLE GATT; um módulo Bluetooth clássico SPP não é substituto equivalente. Não presumir que qualquer placa Arduino ou módulo Bluetooth seja compatível.

O receptor GNSS poderá se comunicar com a placa por UART, I²C ou outra interface suportada pelo modelo selecionado. O firmware deve validar níveis lógicos, tensão, alimentação, disponibilidade de portas seriais e compatibilidade elétrica com a documentação dos componentes reais.

### 3.2. Comportamento físico do botão

- Pressão inferior a 2 segundos: não deve gerar SOS.
- Pressão igual ou superior a 2 segundos: firmware valida o acionamento e gera um único evento SOS.
- Depois de transmitir o evento, o firmware aguarda confirmação do aplicativo.
- Duas vibrações curtas podem indicar ACK recebido.
- Três vibrações distintas podem indicar falha/ausência de ACK.

O tempo de 2 segundos é o parâmetro inicial do protótipo. O aplicativo deve tratar o evento já validado pelo firmware; não deve tentar inferir a duração física do botão.

### 3.3. Papéis Bluetooth

- Pulseira/placa Arduino: **BLE Peripheral / GATT Server**.
- Android: **BLE Central / GATT Client**.

A interface BLE pode ser nativa da placa ou fornecida por módulo dedicado. Independentemente da implementação física, o contrato GATT observado pelo aplicativo deve ser estável e documentado.

### 3.4. Serviço e características lógicas

Os identificadores abaixo são nomes conceituais; os UUIDs reais ainda precisam ser fornecidos e compartilhados pela equipe de firmware.

| Elemento lógico | Direção | Propriedade | Responsabilidade |
|---|---|---|---|
| `SOS_SERVICE` | — | Primary Service | Agrupa características do protocolo. |
| `SOS_EVENT` | Pulseira → Android | Notify / Read | Transmite evento de emergência e metadados do acionamento. |
| `GPS_LOCATION` | Pulseira → Android | Notify / Read | Transmite amostras de posição GNSS durante a sessão. |
| `DEVICE_STATUS` | Pulseira → Android | Read / Notify | Informa bateria, estado operacional e estado/fix GNSS. |
| `APP_COMMAND` | Android → Pulseira | Write | Recebe ACK e comandos permitidos. |

Se o payload de localização não couber no limite de uma notificação GATT ou exigir fragmentação, o firmware e o aplicativo devem definir formalmente o mecanismo de fragmentação, reassemblagem, versão e validação. Não inventar esse mecanismo no cliente.

### 3.5. Evento SOS — contrato semântico

Exemplo conceitual da mensagem, não necessariamente do formato binário transmitido:

```json
{
  "protocol_version": 1,
  "message_type": "SOS_TRIGGER",
  "device_id": "WRIST-001",
  "event_id": "a8f31c92-unique-id",
  "sequence": 41,
  "battery_percentage": 82,
  "gnss_fix_valid": true,
  "last_location_sequence": 153
}
```

Significado dos campos:

| Campo | Tipo | Regra |
|---|---|---|
| `protocol_version` | inteiro | Versão do contrato semântico. |
| `message_type` | string/enum | Para o evento, valor lógico `SOS_TRIGGER`. |
| `device_id` | string | Identificador lógico provisionado pelo firmware. |
| `event_id` | UUID/string | Único por acionamento; chave principal de idempotência. |
| `sequence` | inteiro | Sequência monotônica dos eventos conforme contrato. |
| `battery_percentage` | inteiro opcional | Percentual entre 0 e 100, se suportado. |
| `gnss_fix_valid` | booleano | Indica se há posição válida no instante do evento. |
| `last_location_sequence` | inteiro opcional | Última amostra GNSS disponível, quando houver. |

O evento SOS não substitui o fluxo de atualizações de posição. As amostras contínuas serão transmitidas pela característica `GPS_LOCATION`.

### 3.6. Amostra de localização GNSS — contrato semântico

Exemplo lógico de uma amostra transmitida pela pulseira:

```json
{
  "protocol_version": 1,
  "message_type": "GPS_LOCATION",
  "device_id": "WRIST-001",
  "session_event_id": "a8f31c92-unique-id",
  "sequence": 154,
  "latitude": -12.9714,
  "longitude": -38.5014,
  "accuracy_meters": 12.5,
  "hdop": 1.4,
  "satellites_used": 8,
  "fix_type": "3D",
  "captured_at_utc": "2026-11-06T23:00:10Z"
}
```

Regras do contrato:

- latitude e longitude são geradas pelo receptor GNSS embarcado;
- `sequence` deve ser monotônica dentro do fluxo/sessão conforme contrato do firmware;
- `captured_at_utc` deve representar o horário da captura GNSS, somente quando o receptor fornecer tempo válido;
- `accuracy_meters`, `hdop`, `satellites_used` e `fix_type` podem ser opcionais conforme os dados efetivamente suportados pelo receptor;
- posição sem fix válido não pode ser apresentada como coordenada atual válida;
- o aplicativo deve preservar a diferença entre horário de captura e horário de recebimento no celular;
- coordenadas devem ser validadas quanto a faixa, integridade, sequência e associação ao dispositivo/sessão;
- formato binário, endianness, escala de inteiros, casas decimais, checksum e fragmentação ainda precisam constar do contrato físico.

### 3.7. Confirmação BLE (ACK)

O ACK significa somente que o aplicativo recebeu, validou e persistiu localmente o evento para processamento. Ele não significa que:

- o backend registrou a emergência;
- o alerta foi aceito pelo provedor;
- a mensagem foi entregue;
- o contato visualizou o alerta.

O comando de ACK deve referenciar o `event_id` reconhecido. Se o aplicativo já processou o mesmo `event_id`, deve responder de forma idempotente, sem criar uma segunda sessão.

### 3.8. Reconexão e dados atrasados

- Reconectar quando possível, com backoff limitado e sem loops agressivos.
- Preservar o estado da associação e do dispositivo autorizado.
- Nunca aceitar automaticamente evento de uma pulseira não associada.
- Ao receber evento ou amostra GNSS após desconexão, identificar atraso usando timestamp válido da captura e timestamp de recebimento.
- Se a pulseira não fornecer relógio confiável, não inventar o horário original; registrar recebimento e indicar que o horário de captura não foi confirmado.
- O aplicativo deve manter a ordem das amostras e descartar/rejeitar duplicatas ou sequências regressivas conforme contrato.
- A política de validade e armazenamento offline de eventos/amostras no firmware deve ser acordada com a equipe de hardware.

## 4. Arquitetura do aplicativo

### 4.1. Stack tecnológica

| Tecnologia | Uso |
|---|---|
| Kotlin | Linguagem principal. |
| Jetpack Compose | Interface declarativa. |
| Material 3 | Componentes visuais e tema. |
| Android Bluetooth LE API | Conexão GATT, leitura, escrita e notificações. |
| Companion Device Manager | Associação e presença da pulseira. |
| Foreground Services | Monitoramento da pulseira conectada e recepção BLE, conforme regras Android. |
| BLE GNSS Stream | Recepção das coordenadas capturadas pelo GPS/GNSS embarcado na pulseira. |
| Room | Persistência local, fila/outbox e histórico local. |
| Kotlin Coroutines / Flow | Concorrência e fluxo de estados. |
| Retrofit/OkHttp ou Firebase SDK | Comunicação remota, conforme contrato do backend. |
| Firebase Authentication | Autenticação do usuário. |
| Cloud Firestore | Dados cadastrais e metadados de sessões, se adotado pelo backend. |
| Firebase Realtime Database | Distribuição de atualizações de localização, se adotado pelo backend. |

Use dependências estáveis e compatíveis consultando as fontes oficiais no momento da implementação. Centralize versões no Version Catalog (`gradle/libs.versions.toml`). Para Firebase, use o Firebase Android BoM e os módulos principais; não adicione dependências `firebase-*-ktx` descontinuadas/removidas do BoM atual.

### 4.2. Arquitetura lógica

Adotar MVVM com separação em camadas:

- **Presentation:** telas Compose, componentes, navegação e ViewModels.
- **Domain:** modelos, estados, regras de negócio e casos de uso.
- **Data:** repositórios e implementações de BLE, GNSS recebido da pulseira, Room e backend.
- **Platform:** integrações Android específicas, permissões, serviços e callbacks.

A UI observa estados expostos por `StateFlow`. A UI não chama diretamente APIs GATT, Firebase ou componentes de decodificação GNSS.

### 4.3. Estrutura de pacotes sugerida

```text
app/
├── app/
│   ├── MainActivity.kt
│   ├── SOSApplication.kt
│   ├── navigation/
│   └── di/
│
├── core/
│   ├── common/
│   ├── permissions/
│   ├── ble/
│   │   ├── BleManager.kt
│   │   ├── BleConnection.kt
│   │   ├── GattCallbackHandler.kt
│   │   ├── BleProtocol.kt
│   │   ├── BlePacketCodec.kt
│   │   └── CompanionDeviceCoordinator.kt
│   ├── gnss/
│   │   ├── GnssSample.kt
│   │   └── GnssStreamParser.kt
│   ├── database/
│   │   ├── SosDatabase.kt
│   │   ├── dao/
│   │   └── entity/
│   ├── network/
│   │   ├── ApiClient.kt
│   │   ├── ApiModels.kt
│   │   └── NetworkStatus.kt
│   ├── security/
│   └── notifications/
│
├── domain/
│   ├── model/
│   ├── repository/
│   └── usecase/
│
├── service/
│   ├── SosMonitorService.kt
│   └── CompanionService.kt
│
└── feature/
    ├── onboarding/
    ├── dashboard/
    ├── device/
    ├── contacts/
    ├── emergency/
    ├── history/
    ├── settings/
    └── diagnostics/
```

A estrutura é uma referência de organização. Não crie vários módulos Gradle sem necessidade; a separação por pacotes já é suficiente para o MVP inicial. Ajuste os nomes ao padrão do repositório existente.

### 4.4. Responsabilidades dos componentes

| Componente | Responsabilidade |
|---|---|
| `BleManager` | Abstrair conexão GATT, descoberta de serviço, leitura, escrita e notificações. |
| `BleProtocol` | Centralizar identificadores e contrato semântico BLE. |
| `BlePacketCodec` | Converter payload físico em modelos de domínio. |
| `CompanionDeviceCoordinator` | Associar, consultar e remover associação do dispositivo companheiro. |
| `SosMonitorService` | Manter monitoramento/conexão BLE quando autorizado pelo Android. |
| `EmergencyCoordinator` | Orquestrar início, atualização, falhas e encerramento da emergência. |
| `GnssStreamRepository` | Receber, validar e expor amostras GNSS transmitidas pela pulseira via BLE. |
| `EmergencyRepository` | Criar sessão, enviar coordenadas, consultar estado e encerrar sessão. |
| `EventOutbox` | Manter eventos e chamadas remotas pendentes para reenvio idempotente. |
| `AlertStatusRepository` | Consultar estados do alerta retornados pelo backend. |

---

## 5. Monitoramento BLE e execução em segundo plano

### 5.1. Fluxo de associação

1. Usuário entra na tela de configuração do dispositivo.
2. Aplicativo apresenta finalidade e solicita associação à pulseira.
3. Quando adequado, usar `CompanionDeviceManager` com filtro BLE baseado no serviço/nome definidos no contrato real.
4. Usuário escolhe e confirma o dispositivo no diálogo do sistema.
5. Aplicativo armazena a associação e os dados mínimos necessários de identificação.
6. Aplicativo estabelece a conexão GATT pelas APIs Bluetooth.
7. Descobre `SOS_SERVICE`, `SOS_EVENT`, `DEVICE_STATUS` e `APP_COMMAND`.
8. Habilita notificações em `SOS_EVENT` e `DEVICE_STATUS`.
9. Confirma que o protocolo está operacional.

O pareamento/associação de dispositivo companheiro não cria por si só uma conexão GATT nem habilita varredura contínua. O aplicativo continua responsável por estabelecer e manter a conexão.

### 5.2. Serviço de monitoramento

`SosMonitorService` representa o monitoramento da pulseira. Deve:

- manter a conexão GATT conforme necessário;
- receber notificações BLE;
- atualizar o estado de conexão;
- encaminhar eventos ao `EmergencyCoordinator`;
- implementar reconexão com backoff;
- exibir notificação persistente enquanto o monitoramento estiver ativo, conforme requisitos do Android;
- liberar recursos GATT e listeners BLE ao desassociar ou desativar monitoramento.

Não mantenha varreduras BLE contínuas e agressivas sem justificativa. Priorize conexão com dispositivo já associado e mecanismos oficiais de presença/companheiro.

### 5.3. Serviço de monitoramento e limites Android

A aplicação deverá manter o monitoramento BLE por meio de `SosMonitorService`, utilizando o tipo de Foreground Service `connectedDevice` quando aplicável. O aplicativo recebe tanto o evento SOS quanto as amostras GNSS pela conexão BLE. Não há serviço de localização Android no escopo atualizado.

O `CompanionDeviceManager` auxilia a associação e a presença do periférico, mas não cria automaticamente uma conexão GATT permanente nem garante execução ininterrupta. O aplicativo continua responsável por estabelecer e manter a conexão.

O agente deve:

1. Consultar a documentação oficial atual sobre Companion Device Manager, permissões BLE e FGS `connectedDevice`.
2. Implementar a conexão GATT e a recepção de notificações sem depender da `MainActivity` aberta.
3. Declarar os tipos/permissões de FGS exigidos pelo `targetSdk` real.
4. Validar o início e a manutenção do serviço em aparelhos físicos, com tela bloqueada e aplicativo em segundo plano.
5. Tratar `ForegroundServiceStartNotAllowedException`, `SecurityException`, perda de conexão e restrições do fabricante.
6. Não declarar automação completa antes de validar os cenários físicos suportados.

Como o aplicativo não solicita a localização do telefone nem deriva localização física dos resultados BLE, não implementar FGS do tipo `location`, `SosLocationService` ou acesso contínuo ao GPS do smartphone. O fato de receber coordenadas GNSS da pulseira não transforma o app em um cliente de localização do Android.

### 5.4. Limites de execução

O aplicativo não pode garantir recuperação automática em todos os cenários. Devem ser tratados explicitamente:

- usuário executou “Forçar parada”;
- Bluetooth foi desligado;
- usuário revogou permissões de dispositivos próximos;
- associação foi removida;
- sistema encerrou processo/serviço;
- aparelho reiniciou;
- fabricante aplica restrições próprias de bateria;
- aplicativo está em estado incompatível com o início de FGS.

Após reboot, verificar a associação e restabelecer o monitoramento somente por mecanismos permitidos e após configuração/consentimento adequados. Não assumir que o serviço pode ser iniciado automaticamente no boot.

## 6. Permissões Android

### 6.1. Permissões a avaliar

As declarações finais dependem da implementação, da versão Android e do `targetSdk`. O aplicativo recebe a localização da pulseira; portanto, **não deve solicitar permissões para acessar o GPS/localização do smartphone**.

| Permissão | Finalidade | Regra de implementação |
|---|---|---|
| `BLUETOOTH_CONNECT` | Conectar e comunicar com a pulseira em Android 12/API 31+. | Solicitar em runtime quando aplicável. |
| `BLUETOOTH_SCAN` | Descoberta BLE feita diretamente pelo aplicativo. | Solicitar somente se o fluxo utilizar scan direto. Em Android 12+ avaliar `neverForLocation`, pois o app não deriva localização física do scan. |
| `BLUETOOTH` / `BLUETOOTH_ADMIN` | Compatibilidade com Android antigo. | Restringir por `maxSdkVersion` conforme documentação. |
| `ACCESS_FINE_LOCATION` (somente fallback BLE legado) | Pode ser exigida pelo Android 10/11 para scan BLE direto, conforme fluxo utilizado. | Não usar para capturar GPS da pulseira. Preferir Companion Device Manager; solicitar apenas se fallback de scan legado realmente exigir. |
| `ACCESS_BACKGROUND_LOCATION` | Pode ser exigida em certos fluxos legados de scan BLE em segundo plano no Android 10/11. | Não usar para localização do telefone. Evitar se Companion Device Manager cobrir o fluxo. |
| `FOREGROUND_SERVICE` | Base para FGS. | Declarar no Manifest quando aplicável. |
| `FOREGROUND_SERVICE_CONNECTED_DEVICE` | FGS de conexão com dispositivo externo. | Declarar nas versões que exigem. |
| `POST_NOTIFICATIONS` | Notificações no Android 13/API 33+. | Solicitar em runtime; explicar a notificação de monitoramento. |
| `INTERNET` | Acesso ao backend. | Declarar no Manifest. |
| `REQUEST_COMPANION_START_FOREGROUND_SERVICES_FROM_BACKGROUND` | Exceção relacionada a iniciar FGS para dispositivo companheiro. | Declarar somente se a estratégia usar Companion Device Manager e conforme documentação atual. |

**Não incluir no manifesto para este escopo:** `FOREGROUND_SERVICE_LOCATION` nem permissões de localização destinadas a obter a posição do usuário pelo telefone. `ACCESS_FINE_LOCATION` ou `ACCESS_BACKGROUND_LOCATION` só podem ser avaliadas como requisitos legados de descoberta BLE em Android antigo, se o fluxo escolhido realmente exigir; nunca serão usadas para rastrear a pessoa. Não adicionar `FusedLocationProviderClient`.

### 6.2. Fluxo de consentimento

Não solicitar todas as permissões de uma só vez sem contexto. O onboarding deve apresentar cada finalidade antes de abrir o diálogo do sistema. A recepção de coordenadas GNSS pela pulseira não é motivo para solicitar permissões de localização do Android.

Etapas conceituais:

- explicar a associação e comunicação com a pulseira;
- solicitar permissão de Bluetooth necessária;
- associar o dispositivo;
- explicar que a localização é obtida pelo GPS/GNSS embarcado na pulseira;
- não solicitar permissão de GPS/localização do smartphone;
- solicitar somente permissões de dispositivos próximos/Bluetooth necessárias ao pareamento e à comunicação;
- solicitar notificações;
- explicar o monitoramento persistente e a indicação de prontidão.

A permissão concedida no passado pode ser revogada. Verificar permissões em momentos relevantes, especialmente ao ativar monitoramento e iniciar sessão SOS.

### 6.3. Estado de prontidão

O aplicativo não pode exibir “Proteção ativa” se alguma condição essencial estiver ausente. Usar estados claros, por exemplo:

- `READY`: pulseira associada/conectada, monitoramento BLE ativo e permissões necessárias válidas;
- `READY_GNSS_PENDING`: monitoramento BLE ativo, mas o receptor GNSS da pulseira ainda não possui fix válido; o SOS pode ser acionado, porém a posição ficará pendente;
- `NOT_READY`: configuração incompleta;
- `BLUETOOTH_DISABLED`: Bluetooth desligado;
- `DEVICE_DISCONNECTED`: pulseira desconectada;
- `GNSS_NO_FIX`: a pulseira ainda não obteve posição válida;
- `GNSS_STALE`: a última posição recebida está desatualizada;
- `NETWORK_UNAVAILABLE`: sem internet; SOS local pode ser detectado, mas alerta remoto ficará pendente;
- `MONITORING_INTERRUPTED`: serviço ou processo deixou de monitorar.

---

## 7. Protocolo e máquina de estados SOS

### 7.1. Estados principais

| Estado | Significado |
|---|---|
| `IDLE` | Aplicativo sem monitoramento armado. |
| `MONITORING` | Pulseira associada e monitorada, sem emergência ativa. |
| `TRIGGER_RECEIVED` | Evento SOS BLE recebido, validado e deduplicado. |
| `LOCAL_EVENT_SAVED` | Evento gravado localmente e pronto para processamento. |
| `SESSION_CREATING` | Criação remota da sessão solicitada. |
| `SESSION_CREATED` | Backend confirmou criação da sessão. |
| `WAITING_GNSS` | Aguardando amostra válida do GPS/GNSS da pulseira. |
| `ALERT_PENDING` | Notificação pendente de processamento pelo gateway. |
| `ALERT_ACCEPTED` | Provedor aceitou a solicitação. |
| `ALERT_SENT` | Provedor informou que a mensagem foi enviada. |
| `ALERT_DELIVERED` | Provedor confirmou entrega, quando disponível. |
| `TRACKING` | Amostras GNSS recebidas da pulseira e publicadas durante a sessão. |
| `DEGRADED` | GNSS da pulseira, BLE, rede ou provedor indisponível/degradado. |
| `RETRY_PENDING` | Uma operação pode ser repetida. |
| `CLOSING` | Encerramento em processamento. |
| `CLOSED` | Sessão encerrada e token revogado. |
| `EXPIRED` | Sessão atingiu validade máxima. |
| `FAILED` | Erro não recuperável naquela tentativa; evento e motivo preservados. |

A implementação pode usar estados separados para conexão BLE, qualidade GNSS, backend e alerta, em vez de tentar representar todos os processos em um único enum.

### 7.2. Sequência do acionamento

1. Firmware transmite `SOS_EVENT` e, quando disponível, informa a sequência da última amostra GNSS.
2. Aplicativo decodifica e valida a mensagem.
3. Verifica `device_id`, versão do protocolo, sequência e `event_id`.
4. Persiste o evento na Room/outbox.
5. Envia ACK à pulseira, associado ao mesmo `event_id`.
6. Inicia a criação idempotente da sessão no backend, sem esperar por uma nova coordenada.
7. Recebe amostras `GPS_LOCATION` da característica BLE e valida os dados GNSS.
8. Publica a última coordenada válida ao backend, preservando horário de captura e recebimento.
9. Backend solicita o alerta ao gateway configurado; o envio não deve esperar indefinidamente pela primeira coordenada.
10. Aplicativo acompanha o estado da sessão e do alerta.
11. Durante a sessão, publica novas amostras GNSS aceitas.
12. Ao encerrar, solicita fechamento no backend, interrompe a publicação de coordenadas e libera recursos de monitoramento quando aplicável.

### 7.3. Separação de processos

A criação da emergência, a recepção das amostras GNSS da pulseira e o envio de notificação são processos relacionados, porém independentes.

- Ausência de fix GNSS na pulseira não deve impedir o registro da emergência.
- A primeira coordenada válida não deve ser pré-condição para o pedido de alerta.
- O aplicativo não deve solicitar posição do celular como fallback automático, pois isso altera a fonte de localização especificada. Uma mudança desse tipo exige decisão formal do proprietário.
- Internet indisponível não deve apagar o evento local.
- O app não deve indicar alerta entregue sem retorno confiável do backend/provedor.

### 7.4. Duplicidade e idempotência

- `event_id` é a chave de deduplicação do evento físico.
- Persistir o `event_id` processado localmente.
- Usar `event_id` como chave de idempotência na criação remota da emergência.
- Não criar duas sessões para o mesmo acionamento.
- Repetir requisições de rede com o mesmo identificador idempotente.
- Sequência de localização deve ser monotônica dentro de uma sessão.
- Rejeitar coordenadas recebidas depois do fechamento da sessão.

---

## 8. Recepção de localização GNSS da pulseira

### 8.1. Fonte de localização

A única fonte de coordenadas do projeto é o receptor GPS/GNSS embarcado na pulseira, conectado à placa Arduino. O Android não utiliza `FusedLocationProviderClient`, `LocationManager`, GPS, localização de rede ou sensores de localização do smartphone para determinar a posição do usuário.

O aplicativo atua como receptor/validador e encaminhador das amostras GNSS recebidas pela característica BLE `GPS_LOCATION`. A posição compartilhada representa a localização estimada pelo módulo GNSS da pulseira.

### 8.2. Parâmetros iniciais

| Parâmetro | Valor de referência |
|---|---|
| Intervalo nominal de amostragem/transmissão GNSS | 10 segundos |
| Distância mínima nominal para nova amostra | 10 metros |
| Fonte | Receptor GPS/GNSS embarcado na pulseira |
| Precisão | Informar `accuracy`, HDOP ou indicadores efetivamente fornecidos pelo módulo |
| Duração nominal máxima | Até 60 minutos, sujeita a configuração e encerramento |
| Atualização do mapa | A cada nova coordenada válida aceita pelo backend |

O intervalo real será controlado pelo firmware e pelo módulo GNSS. Os valores são parâmetros acadêmicos iniciais, não garantias de frequência, precisão ou disponibilidade. Centralize a configuração e não duplique o temporizador de aquisição no Android.

### 8.3. Modelo de posição recebido pelo Android

```kotlin
data class GnssSample(
    val deviceId: String,
    val sessionEventId: String?,
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float?,
    val hdop: Float?,
    val satellitesUsed: Int?,
    val fixType: GnssFixType,
    val capturedAtUtc: Instant?,
    val receivedAt: Instant,
    val sequence: Long
)
```

`capturedAtUtc` é opcional: só preencher quando o firmware informar um horário GNSS válido. `receivedAt` deve ser registrado pelo Android no recebimento. Não substituir um timestamp ausente por horário inventado.

### 8.4. Validação das amostras

- validar latitude entre -90 e 90 e longitude entre -180 e 180;
- validar que `deviceId` corresponde à pulseira associada;
- validar `sessionEventId` quando o contrato exigir vínculo à emergência;
- validar versão, tipo de fix, sequência e integridade do pacote;
- não publicar amostras com fix inválido como posição atual;
- diferenciar posição válida, sem fix, imprecisa e desatualizada;
- preservar o timestamp de captura e o horário de recebimento;
- evitar logs com latitude/longitude;
- não publicar localização fora de sessão SOS ativa;
- não solicitar coordenadas ao Android como fallback.

### 8.5. Fluxo de recepção e publicação

1. `BleManager` recebe notificação da característica `GPS_LOCATION`.
2. `BlePacketCodec` decodifica o payload segundo contrato binário compartilhado.
3. `GnssStreamRepository` valida dispositivo, sequência, fix e coordenadas.
4. O `EmergencyCoordinator` verifica se há sessão ativa autorizada.
5. A amostra é persistida localmente somente quando necessária à outbox/recuperação, respeitando retenção.
6. `EmergencyRepository.publishLocation()` encaminha a amostra ao backend.
7. O backend atualiza os dados observados pelo mapa web.
8. Ao encerrar ou expirar a sessão, o aplicativo deixa de publicar novas amostras e rejeita dados tardios para a sessão encerrada.

Se o GNSS ainda não tiver fix, o aplicativo registra a emergência e envia o alerta normalmente. Ao receber a primeira amostra válida, publica a posição. Se a pulseira desconectar, o mapa deve indicar a idade da última coordenada conhecida.

### 8.6. Persistência local e envio pendente

Usar Room para preservar:

- evento SOS recebido;
- estado de processamento;
- identificador idempotente;
- operações de criação/encerramento pendentes;
- amostras GNSS pendentes de sincronização, com retenção limitada e vínculo à sessão.

WorkManager pode ser utilizado para reenvio de operações finitas e sincronização posterior. Não utilizar WorkManager como canal principal de captura GNSS: a aquisição ocorre no hardware e chega pelo BLE. WorkManager não deve substituir o serviço BLE conectado durante uma emergência.

## 9. Integração com backend

### 9.1. Responsabilidade do aplicativo

O Android deve autenticar o usuário e chamar o backend para:

- criar a emergência;
- publicar coordenadas;
- consultar a sessão e o estado de alerta;
- encerrar a sessão.

O aplicativo não chama diretamente a WhatsApp Cloud API e não contém tokens/segredos da Meta.

### 9.2. Tecnologias previstas no sistema

- Firebase Authentication: autenticação do proprietário.
- Cloud Firestore: cadastro, dispositivo, contatos e metadados de emergência.
- Firebase Realtime Database: distribuição de posição atualizada.
- Cloud Functions: validação, criação/encerramento de sessão e integração com gateway de notificação.
- Firebase Hosting: mapa web privado, fora do escopo do aplicativo Android.

O contrato final deve ser compatível com o backend real. As estruturas abaixo são contratos lógicos propostos, não endpoints de produção confirmados.

### 9.3. Criar sessão SOS

Entrada lógica:

```json
{
  "deviceId": "WRIST-001",
  "eventId": "a8f31c92-unique-id",
  "protocolVersion": 1,
  "deviceSequence": 41,
  "contactId": "contact-id",
  "receivedAt": "2026-11-06T23:00:00Z"
}
```

Resposta lógica:

```json
{
  "emergencyId": "emergency-id",
  "status": "CREATED",
  "trackingUrl": "https://example.invalid/s/temporary-token",
  "expiresAt": "2026-11-07T00:00:00Z"
}
```

Não usar o domínio `.invalid` nem os valores exemplificativos como configuração real. O formato final deve ser confirmado com a equipe backend. O backend obtém o usuário autenticado do token de autenticação; não confiar em `ownerId` enviado livremente pelo cliente.

### 9.4. Publicar localização

Entrada lógica:

```json
{
  "emergencyId": "emergency-id",
  "latitude": -12.9714,
  "longitude": -38.5014,
  "accuracyMeters": 12.5,
  "hdop": 1.4,
  "satellitesUsed": 8,
  "fixType": "3D",
  "capturedAt": "2026-11-06T23:00:10Z",
  "receivedAt": "2026-11-06T23:00:11Z",
  "sequence": 154,
  "deviceId": "WRIST-001"
}
```

O backend deve aceitar coordenadas somente para sessão ativa e usuário/dispositivo autorizado. Deve rejeitar sequência repetida ou regressiva, dados inválidos e atualização posterior ao encerramento.

### 9.5. Encerrar sessão

A operação deve:

- autenticar e autorizar o proprietário;
- marcar a sessão como encerrada;
- gravar `endedAt`;
- invalidar o token público de acompanhamento;
- rejeitar atualizações posteriores;
- retornar o estado final.

### 9.6. Gateway de alerta

O aplicativo conhece apenas o estado do alerta exposto pelo backend. O backend pode usar:

- `MockAlertGateway`: simulação acadêmica sem mensagem externa real;
- `WhatsAppCloudApiGateway`: integração real, quando conta, número, credenciais, opt-in e modelo aprovado estiverem configurados.

O alerta é uma mensagem pelo WhatsApp Business Platform com link temporário para o mapa privado. Não é acionamento da localização nativa em tempo real do WhatsApp.

Estados do provedor devem ser preservados separadamente: solicitado, aceito, enviado, entregue, falhou. Não inferir visualização da mensagem.

### 9.7. Abstração de repositório

Criar uma interface de domínio semelhante a:

```kotlin
interface EmergencyRepository {
    suspend fun createEmergency(request: CreateEmergencyRequest): Result<EmergencySession>
    suspend fun publishLocation(sample: GnssSample): Result<Unit>
    suspend fun observeEmergency(emergencyId: String): Flow<EmergencySessionStatus>
    suspend fun closeEmergency(emergencyId: String): Result<Unit>
}
```

A assinatura pode ser adaptada ao padrão do projeto, mas a lógica de domínio não deve depender diretamente de Firebase ou Retrofit.

---

## 10. Persistência local

### 10.1. Entidades mínimas

A modelagem física pode ser adaptada, mantendo os significados abaixo.

**PairedDeviceEntity**

- `deviceId`
- `displayName`
- `associationId` ou referência compatível com API
- `lastKnownBattery`
- `lastGnssFixState`
- `lastGnssSampleReceivedAt`
- `lastKnownLatitude`/`lastKnownLongitude` somente se necessários e protegidos; preferir não duplicar dados geográficos
- `lastSeenAt`
- `connectionState`
- `firmwareVersion`
- `isPrimary`

**EmergencyContactEntity**

- `contactId`
- `name`
- `phoneE164`
- `isVerified`
- `notificationOptIn`
- `isPrimary`

**SosEventEntity**

- `eventId`
- `deviceId`
- `deviceSequence`
- `protocolVersion`
- `receivedAt`
- `gnssFixValid` opcional
- `lastLocationSequence` opcional
- `triggeredAt` opcional
- `processingState`
- `emergencyId` opcional
- `lastError` opcional

**EmergencySessionEntity**

- `emergencyId`
- `eventId`
- `startedAt`
- `endedAt` opcional
- `sessionState`
- `gnssState`
- `alertState`
- `trackingUrl` opcional
- `lastGnssSequence` opcional
- `lastGnssFixState`
- `expiresAt` opcional

**PendingOperationEntity**

- `operationId`
- `operationType`
- `idempotencyKey`
- `payloadReference`
- `createdAt`
- `attemptCount`
- `nextAttemptAt`
- `status`

Evitar armazenar desnecessariamente coordenadas no histórico local. Quando necessário para fila offline, aplicar retenção e remoção consistentes com a política do projeto.

### 10.2. Dados sensíveis

- Não armazenar token público de mapa em texto claro sem justificativa; preferir manter somente o necessário para exibir estado e URL de acompanhamento, protegendo-o com armazenamento apropriado.
- Usar Android Keystore/EncryptedSharedPreferences ou solução atual equivalente apenas para segredos locais necessários.
- Não usar preferências simples para tokens de sessão ou credenciais.
- Não registrar telefone completo, token ou coordenadas em logs.

---

## 11. Interface e experiência do usuário

A aplicação deve possuir identidade visual simples, legível e adequada a uma ferramenta de segurança pessoal. A interface deve priorizar estado e legibilidade, sem animações que atrasem alertas ou ações essenciais.

### 11.1. Telas

#### A. Configuração inicial (Onboarding)

Funções:

- explicar para que serve a Pulseira SOS;
- apresentar limitações e dependência do smartphone como ponte BLE/internet;
- explicar que a posição é capturada pelo GNSS embarcado na pulseira;
- conduzir permissões BLE e notificações em etapas, sem solicitar localização do telefone;
- associar a pulseira;
- cadastrar contato principal;
- executar um teste controlado sem notificação real.

#### B. Dispositivo

Exibir:

- nome/identificador da pulseira;
- estado de associação;
- conexão BLE;
- última comunicação;
- bateria, se disponível;
- versão do firmware, se disponível;
- ação para reconectar ou remover associação;
- resultado do diagnóstico.

#### C. Contato de segurança

Permitir:

- cadastrar nome;
- cadastrar telefone em formato internacional/E.164;
- selecionar contato principal;
- registrar estado de verificação e opt-in;
- testar canal usando gateway simulado;
- deixar claro se o canal real está configurado ou apenas simulado.

O MVP utiliza um contato principal selecionado. Não presumir que todos os contatos da agenda podem receber alertas automaticamente.

#### D. Painel principal

Exibir de forma imediata:

- status geral: pronto / não pronto / degradado;
- pulseira conectada ou desconectada;
- contato principal;
- bateria;
- Bluetooth;
- permissões de Bluetooth/dispositivos próximos e notificações;
- conectividade de internet;
- estado do monitoramento.

Não exibir “Pronto para uso” se o monitoramento BLE não estiver operacional ou se faltar uma permissão essencial definida pela estratégia validada.

#### E. Emergência ativa

Exibir:

- alerta visual de emergência ativa;
- horário de início;
- status do registro remoto;
- status do alerta;
- estado do fix GNSS e horário da última amostra recebida;
- estado da conexão;
- botão de encerramento com confirmação para evitar encerramento acidental.

O acionamento inicial é automático; o app não deve pedir confirmação depois de receber um evento SOS válido.

#### F. Ajustes e histórico

Exibir:

- preferências de monitoramento;
- informações de permissões;
- modo de teste;
- histórico resumido de eventos;
- diagnóstico técnico;
- versão do aplicativo e protocolo.

### 11.2. Notificações Android

Criar canais de notificação separados, quando aplicável:

- monitoramento da pulseira;
- emergência ativa;
- falhas/avisos de conexão.

A notificação de monitoramento deve ser persistente quando o serviço FGS estiver ativo. A notificação de emergência deve informar status real e não expor coordenadas ou telefone na tela bloqueada por padrão.

---

## 12. Segurança, privacidade e LGPD

O aplicativo trata dados cadastrais, telefone, identificador do dispositivo e geolocalização. A localização só deve ser capturada e compartilhada durante uma sessão SOS ativa e autorizada.

### 12.1. Requisitos de segurança

| ID | Controle | Implementação esperada |
|---|---|---|
| SEG01 | Transporte seguro | HTTPS para toda comunicação remota. |
| SEG02 | Vínculo BLE | Bonding/criptografia BLE conforme suporte da placa/módulo BLE selecionado e Android. |
| SEG03 | Autenticação | Usuário autenticado e propriedade do dispositivo validada no backend. |
| SEG04 | Segredos | Credenciais da Meta exclusivamente no backend. |
| SEG05 | Token de mapa | Token aleatório, temporário, revogável e armazenado como hash no servidor. |
| SEG06 | Autorização | Regras backend/banco restringem dados por usuário e serviço. |
| SEG07 | Minimização | Não coletar localização fora de sessão SOS. |
| SEG08 | Logs | Não registrar coordenadas, tokens ou segredos. |
| SEG09 | Idempotência | `event_id` e sequência impedem duplicação. |
| SEG10 | Auditoria | Registrar transições e falhas sem expor conteúdo geográfico desnecessário. |

### 12.2. Retenção

Política proposta para o protótipo: excluir histórico de coordenadas até 96 horas após o encerramento da sessão SOS (atualizado por decisão do proprietário na Etapa 01/01.1). Dados cadastrais e logs técnicos seguem política separada. O aplicativo deve evitar manter cópias locais além do necessário para sincronização e auditoria acadêmica.

### 12.3. Consentimento

- Explicar coleta e compartilhamento de localização.
- Permitir que o usuário configure ou remova o contato.
- Confirmar que o contato autorizou receber alertas empresariais, quando o WhatsApp Business for usado.
- Informar que o link do mapa permite acesso a dados geográficos durante sua validade.
- Não rastrear em segundo plano quando não houver SOS ativo, exceto a condição técnica de serviço previamente validada e informada ao usuário; mesmo nessa condição, não requisitar nem armazenar coordenadas antes do SOS.

A base legal, os papéis de controlador/operador e obrigações institucionais devem ser avaliados no contexto concreto. Este documento não é parecer jurídico nem certificação de conformidade LGPD.

---

## 13. Tratamento de falhas

| Condição | Comportamento esperado |
|---|---|
| Bluetooth desligado | Atualizar estado para indisponível; não afirmar que a pulseira está monitorada. |
| Pulseira desconectada | Tentar reconectar com backoff e mostrar o estado. |
| Evento BLE inválido | Rejeitar, registrar motivo técnico sem dados sensíveis e não criar emergência. |
| Evento duplicado | Responder de forma idempotente; não duplicar sessão. |
| Versão de protocolo incompatível | Recusar processamento ou usar estratégia explícita de compatibilidade. |
| ACK não confirmado | Preservar evento e repetir conforme protocolo, evitando duplicação. |
| Módulo GNSS sem fix | Registrar SOS sem coordenada atual; aguardar nova amostra válida da pulseira. |
| Módulo GNSS desconectado/sem dados | Marcar posição como indisponível/desatualizada e preservar o alerta. |
| Internet indisponível | Preservar evento local e operações pendentes; não declarar alerta enviado. |
| Backend indisponível | Manter estado pendente e tentar sincronização idempotente. |
| WhatsApp indisponível | Exibir estado retornado pelo backend; não tratar como entrega. |
| Serviço bloqueado pelo Android | Registrar exceção, atualizar prontidão e informar limitação. |
| Aplicativo forçado a parar | Não prometer recuperação automática até abertura manual. |
| Token de mapa revogado/expirado | Tratar resposta de acesso negado e não exibir dados. |
| Encerramento da sessão | Parar publicação de amostras BLE, invalidar sessão e cancelar filas associadas; não controlar o receptor GNSS diretamente, salvo comando definido no protocolo. |

### 13.1. Níveis de confirmação

O aplicativo deve manter estados distintos:

1. `BUTTON_TRIGGERED`: o firmware reconheceu a pressão do botão.
2. `BLE_RECEIVED`: o Android recebeu e validou o evento.
3. `LOCAL_PERSISTED`: o evento foi salvo na base local.
4. `BACKEND_REGISTERED`: o backend criou a sessão.
5. `PROVIDER_ACCEPTED`: provedor aceitou a solicitação.
6. `MESSAGE_SENT`: provedor informou envio.
7. `MESSAGE_DELIVERED`: provedor confirmou entrega, quando disponível.

O ACK Bluetooth confirma no máximo o nível `LOCAL_PERSISTED` (ou estado equivalente acordado no contrato). Nunca apresentar “contato avisado” quando só houver confirmação BLE.

---

## 14. Testes e critérios de aceite

### 14.1. Testes funcionais

| ID | Cenário | Resultado esperado |
|---|---|---|
| AT01 | Pressionar botão por menos de 2 s. | Nenhum SOS válido deve ser processado. |
| AT02 | Pressionar botão por 2 s ou mais. | Um único `SOS_EVENT` deve ser gerado. |
| AT03 | Acionar pulseira conectada. | Android recebe evento e envia ACK válido. |
| AT04 | Acionar com tela bloqueada. | Evento é processado nas condições documentadas e testadas. |
| AT05 | Minimizar aplicativo. | Evento é processado conforme política Android e serviço BLE ativo. |
| AT06 | Desligar Bluetooth. | Aplicativo detecta indisponibilidade. |
| AT07 | Revogar permissão BLE/dispositivos próximos. | Aplicativo identifica permissão ausente sem crash e atualiza prontidão. |
| AT08 | Simular ausência de fix GNSS na pulseira. | SOS é registrado sem posição atual; mapa sinaliza localização pendente. |
| AT09 | Receber uma amostra GNSS válida via BLE. | Aplicativo valida e encaminha as coordenadas originadas no dispositivo. |
| AT10 | Desativar internet. | Evento e amostras ficam pendentes para sincronização. |
| AT11 | Reenviar o mesmo `event_id`. | Não cria emergência duplicada. |
| AT12 | Receber duas amostras GNSS com sequências. | Backend recebe dados ordenados e mapa atualiza. |
| AT13 | Encerrar emergência. | Publicação de coordenadas é interrompida e backend invalida token. |
| AT14 | Consultar histórico. | Eventos locais/remotos são apresentados sem expor dados desnecessários. |
| AT15 | Usar gateway simulado. | Fluxo pode ser demonstrado sem WhatsApp real. |
| AT16 | Tentar usar token expirado. | Nenhum dado de localização é exibido. |
| AT17 | Testar Android 14 ou superior. | FGS `connectedDevice` e restrições são tratados sem falhas silenciosas. |
| AT18 | Reiniciar aparelho. | Estado do monitoramento é recuperado somente por fluxo permitido e informado. |
| AT19 | Executar “Forçar parada”. | Limitação é documentada; app não declara monitoramento ativo. |

### 14.2. Metas experimentais

| Métrica | Meta inicial de laboratório | Condição |
|---|---|---|
| Recebimento de evento BLE | Até 3 segundos | Pulseira conectada e rádio em condições normais. |
| Solicitação de sessão no backend | Até 10 segundos após acionamento | Internet e backend operacionais. |
| Atualização do mapa | Após cada coordenada aceita | Sessão ativa e backend conectado. |
| Autonomia | Medir no protótipo | Depende da bateria, placa Arduino, receptor GNSS, rádio BLE e padrão de uso. |

As metas são critérios experimentais, não garantias. Medir separadamente: recepção BLE, registro backend, aquisição da primeira coordenada e entrega do alerta.

### 14.3. Critérios de aceite do aplicativo

- [ ] O app cadastra/associa uma pulseira autorizada.
- [ ] O app estabelece conexão GATT e habilita notificações.
- [ ] O app recebe e decodifica um evento SOS válido.
- [ ] O evento é persistido localmente antes do ACK.
- [ ] Eventos duplicados não criam sessões duplicadas.
- [ ] O app cria uma sessão SOS sem interação adicional com a tela nas condições Android suportadas.
- [ ] O app não solicita GPS/localização do smartphone para o rastreamento.
- [ ] O app recebe, valida e publica coordenadas originadas no GNSS da pulseira durante a sessão ativa.
- [ ] O app trata estados sem fix, posição antiga e desconexão BLE.
- [ ] O app distingue falha de rede, fix GNSS da pulseira, Bluetooth, backend e provedor.
- [ ] O app encerra a publicação de coordenadas e a sessão ao receber comando de encerramento.
- [ ] A UI nunca afirma que o contato recebeu o alerta sem confirmação apropriada.
- [ ] O modo de teste não envia alertas reais.
- [ ] O projeto compila e os testes automatizados passam.

---

## 15. Diretrizes de implementação para o agente

### 15.1. Implementação por entregas técnicas

Organize o código em entregas pequenas e compiláveis. Cada entrega deve incluir implementação, testes e atualização da documentação do projeto.

Ordem lógica de dependências:

1. Estrutura Android, Gradle, Compose, navegação e tema.
2. Modelos de domínio, estados e persistência Room.
3. Contrato BLE, codec substituível e testes unitários de pacote.
4. Associação Companion Device Manager e conexão GATT.
5. Serviço de monitoramento e notificação persistente.
6. Motor de estados SOS e idempotência.
7. Permissões BLE e validação do FGS `connectedDevice` em segundo plano.
8. Recepção de amostras GNSS via BLE e envio de coordenadas ao backend.
9. Contrato de backend e gateway simulado.
10. Integração com backend real quando suas credenciais e contratos estiverem disponíveis.
11. Telas de dispositivo, contato, painel, emergência, histórico e diagnóstico.
12. Testes integrados em aparelho físico.

### 15.2. Qualidade do código

- Preferir interfaces para dependências externas.
- Usar `Result`, sealed classes ou hierarquia explícita de erros; não esconder falhas com valores padrão.
- Evitar `GlobalScope`.
- Evitar callbacks com referências a `Activity` que possam causar vazamento de memória.
- Liberar `BluetoothGatt`, callbacks BLE e listeners no encerramento.
- Garantir operações idempotentes e seguras para repetição.
- Utilizar `Dispatchers.IO` para operações de I/O quando apropriado.
- Manter regras de domínio testáveis sem Android Framework.
- Não expor identificadores sensíveis ou coordenadas no logcat.
- Não colocar regras do negócio em composables.
- Não criar dependências ou serviços sem necessidade documentada.

### 15.3. Configuração e segredos

- `applicationId`, namespace, UUIDs BLE, Firebase project, URLs de backend e parâmetros de sessão devem ser configuráveis.
- Não versionar `google-services.json` com dados de projeto real se a política do repositório não permitir; seguir configuração segura da equipe.
- Não armazenar token da Meta no Android.
- Não incluir dados pessoais reais em fixtures ou testes.
- Disponibilizar `BuildConfig`/configuração por build variant para distinguir `debug`, `demo` e `release`.
- No modo `demo`, todos os efeitos externos devem ser explicitamente simulados.

### 15.4. Testes automatizados

Criar, no mínimo:

- testes unitários do decoder BLE;
- testes de validação de `event_id`, sequência e versão;
- testes do motor de estados SOS;
- testes de idempotência;
- testes do repositório com fake backend;
- testes de ViewModel;
- testes de fluxo de permissões/estados de prontidão sempre que viável;
- testes instrumentados para serviços e BLE em dispositivo físico.

### 15.5. Relatório ao proprietário

Ao concluir cada entrega, informar:

- arquivos criados/alterados;
- funcionalidades implementadas;
- comandos de build/test executados;
- resultado real desses comandos;
- dependências externas ainda não configuradas;
- limitações ou hipóteses ainda pendentes;
- próximos itens técnicos dentro do escopo aprovado.

Não declarar como concluído algo que só possui tela ilustrativa, dados fixos ou retorno mock sem identificar isso claramente.

---

## 16. Pendências de integração que não podem ser inventadas

Os seguintes itens dependem de contratos ou recursos que pertencem a outros componentes do sistema:

| Item | Responsável | Tratamento no app enquanto não definido |
|---|---|---|
| UUID real do serviço e características BLE | Firmware | Configuração pendente; usar fixture somente em testes. |
| Formato binário do evento e ACK | Firmware + Android | Manter `BlePacketCodec` substituível. |
| Regra de sequência/reset do contador | Firmware | Documentar e validar quando contrato chegar. |
| Fonte temporal para eventos armazenados offline | Firmware | Não inferir horário original sem fonte confiável. |
| Modelo exato da placa Arduino | Hardware/firmware | Não presumir arquitetura, pinagem, níveis lógicos, memória ou bibliotecas. |
| Rádio BLE integrado ou módulo externo | Hardware/firmware | Confirmar suporte real a GATT Server/Peripheral, Notify e Write. |
| Modelo e protocolo do receptor GNSS | Hardware/firmware | Confirmar interface, NMEA/protocolo binário, campos de qualidade e timestamp. |
| Formato binário de SOS_EVENT, GPS_LOCATION e ACK | Firmware + Android | Manter codec substituível até contrato oficial. |
| Política de amostragem GNSS e transmissão | Firmware | Firmware controla intervalo; Android não deve criar um segundo intervalo de aquisição. |
| Identificação/provisionamento seguro da placa/pulseira | Firmware + backend | Não confiar apenas no nome BLE ou endereço MAC. |
| Endpoints e autenticação da API | Backend | Interface de repositório e fake datasource. |
| Regras do Firestore/Realtime Database | Backend | Não escrever diretamente em caminhos não confirmados. |
| Configuração da WhatsApp Cloud API | Backend/Meta | Usar `MockAlertGateway` no ambiente acadêmico. |
| Token/link do mapa e política de expiração | Backend | Consumir apenas URL retornada pelo backend. |
| Política de retenção e consentimento | Projeto | Aplicar proposta deste documento e permitir configuração posterior. |
| Estratégia de monitoramento BLE em segundo plano | Android + responsável técnico | Validar Companion Device Manager e FGS `connectedDevice` por versão/aparelho. |

---

## 17. Glossário

| Termo | Definição |
|---|---|
| BLE | Bluetooth Low Energy, comunicação sem fio de baixo consumo. |
| GATT | Generic Attribute Profile, estrutura de serviços e características BLE. |
| Peripheral | Papel BLE desempenhado pela placa/módulo de rádio da pulseira. |
| Central | Papel BLE desempenhado pelo aplicativo Android. |
| Service | Conjunto lógico de características GATT. |
| Characteristic | Elemento GATT utilizado para leitura, escrita ou notificação. |
| ACK | Confirmação de recebimento/aceitação de um evento. |
| SOS | Evento e sessão de emergência iniciados pelo botão da pulseira. |
| FGS | Foreground Service, serviço Android com notificação persistente. |
| Companion Device Manager | API Android para associação e presença de dispositivos companheiros. |
| GNSS | Sistema global de navegação por satélite; fornece posicionamento à pulseira. |
| GPS_LOCATION | Característica BLE lógica que transmite amostras GNSS da pulseira. |
| Idempotência | Propriedade que evita efeitos duplicados quando uma operação é repetida. |
| Outbox | Fila local de operações aguardando envio/sincronização. |
| Gateway de alerta | Componente backend que envia ou simula notificação. |

---

## 18. Referências técnicas oficiais

A documentação oficial deve ser consultada novamente durante a implementação, pois permissões e políticas Android podem mudar.

### Android

- [Companion device pairing](https://developer.android.com/develop/connectivity/bluetooth/companion-device-pairing)
- [Restrições para iniciar foreground service em segundo plano](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start)
- [Tipos de foreground service](https://developer.android.com/develop/background-work/services/fgs/service-types)
- [Permissões Bluetooth](https://developer.android.com/develop/connectivity/bluetooth/bt-permissions)
- [BLE em segundo plano](https://developer.android.com/develop/connectivity/bluetooth/ble/background)
- [Bluetooth Low Energy](https://developer.android.com/develop/connectivity/bluetooth/ble/ble-overview)

### Firebase

- [Configurar Firebase em projeto Android](https://firebase.google.com/docs/android/setup)
- [Realtime Database — leitura e escrita Android](https://firebase.google.com/docs/database/android/read-and-write)
- [Cloud Functions](https://firebase.google.com/docs/functions)
- [Firebase Authentication](https://firebase.google.com/docs/auth/android/start)

### Meta / WhatsApp

- [WhatsApp Cloud API](https://developers.facebook.com/docs/whatsapp/cloud-api/)
- [WhatsApp Business Platform — documentação](https://developers.facebook.com/docs/whatsapp/)

### Hardware / firmware (referência de integração)

- [Documentação oficial Arduino](https://docs.arduino.cc/)
- [Tutorial Arduino — BLE Connectivity com ArduinoBLE](https://docs.arduino.cc/tutorials/portenta-h7/ble-connectivity) (exemplo de implementação; não determina a placa do projeto)
- [Biblioteca 107-Arduino-NMEA-Parser — exemplo de parser GNSS/NMEA; confirmar compatibilidade com a placa selecionada](https://docs.arduino.cc/libraries/107-arduino-nmea-parser)

A placa e o módulo GNSS ainda não foram selecionados. As referências acima são exemplos de documentação técnica, não uma decisão de compra ou especificação de hardware.

---

## 19. Resumo executivo para o agente

Desenvolva um aplicativo Android nativo em Kotlin e Jetpack Compose para a Pulseira SOS. A pulseira utiliza uma placa da plataforma Arduino (modelo a definir), botão físico, receptor GPS/GNSS próprio e interface BLE. A placa/módulo da pulseira atua como BLE Peripheral/GATT Server; o Android atua como Central/GATT Client. Após pressionamento validado por pelo menos 2 segundos, a pulseira transmite `SOS_EVENT`. Durante a sessão, transmite amostras GNSS pela característica `GPS_LOCATION`.

O aplicativo valida a pulseira e os pacotes, persiste o evento localmente, envia ACK e cria uma sessão SOS idempotente. **O aplicativo não usa o GPS nem a localização do smartphone.** Sua função geográfica é receber, validar, registrar e encaminhar ao backend as coordenadas capturadas pelo receptor GNSS embarcado na pulseira. O serviço Android em segundo plano é dedicado à conexão BLE/`connectedDevice`; não implementar `SosLocationService`, `FusedLocationProviderClient` ou FGS do tipo `location` para este escopo.

O backend controla a sessão, o token temporário do mapa e o gateway de notificação. O WhatsApp é somente o canal de alerta via integração empresarial no servidor; o acompanhamento contínuo ocorre no mapa privado do projeto, e não pelo recurso nativo de localização em tempo real do WhatsApp.

A aplicação deve funcionar em segundo plano dentro das condições oficialmente permitidas pelo Android. Priorize BLE GATT, validação de dados GNSS, sincronização segura, idempotência, privacidade, separação arquitetural e testes. Não invente modelo Arduino, módulo GNSS, módulo BLE, UUIDs, contratos binários, contratos de backend, credenciais ou confirmações de entrega.

**Fim do artefato.**
