> [!WARNING] Documento histórico — referência v1.2 complementada e atualizada pela Tarefa 10
> Preservado como registro histórico da especificação v1.2. As definições finais vigentes sobre transporte **Bluetooth Clássico SPP (RFCOMM / HC-06)**, **contatos verificados por e-mail**, **retenção fixa de 24 horas (`Room v4`)**, assinatura Release e fallback do portal estão consolidadas em [`README.md`](../README.md), [`Docs/DOCUMENTACAO_TECNICA.md`](DOCUMENTACAO_TECNICA.md) e [`Docs/ARQUITETURA_E_CONTRATOS.md`](ARQUITETURA_E_CONTRATOS.md).

# Pulseira SOS — Especificação Consolidada para Desenvolvimento Android

> **Identificador:** PSOS-ANDROID-AGENT-001  
> **Versão:** 1.2  
> **Data:** 24/11/2026  
> **Tipo:** Especificação de produto, arquitetura e instruções para agente de desenvolvimento de software  
> **Projeto:** Pulseira SOS — sistema embarcado de alerta e compartilhamento de localização  
> **Plataforma do MVP:** Android  
> **Natureza:** Projeto acadêmico / protótipo funcional

---

## 0. Instruções principais para o agente de IA

> **Documento consolidado v1.2 (24/11/2026).** Esta versão substitui as decisões conflitantes da v1.1. Hardware: Arduino Uno R3 + módulo BLE externo pendente. Localização: smartphone Android, exclusivamente durante SOS. Não implementar GNSS na pulseira nem característica BLE de localização.

Você é o agente de engenharia de software responsável por desenvolver o aplicativo Android do projeto **Pulseira SOS**. Use este arquivo como contexto funcional e técnico de referência durante toda a implementação.

### 0.1. Regras de trabalho

1. Antes de alterar arquivos, inspecione o repositório existente, identifique a estrutura, as tecnologias, os padrões e o que já está implementado. Não recrie um projeto existente sem necessidade.
2. Desenvolva somente software neste repositório. O hardware e o firmware da pulseira Arduino são dependências externas de integração e não são entregáveis deste projeto. No escopo do aplicativo Android estão incluídos o cliente BLE GATT, o provedor de localização do smartphone durante SOS ativo, a persistência local e os contratos de integração com backend.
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

### 0.2. Decisões obrigatórias da arquitetura atual (versão 1.2)

1. A placa da pulseira está definida como **Arduino Uno R3**, baseada no ATmega328P.
2. O Arduino Uno R3 não possui BLE integrado. A comunicação com Android exige um **módulo BLE externo compatível**, ainda não selecionado. O módulo deve oferecer BLE Peripheral/GATT Server, Notify e Write. Bluetooth clássico SPP isolado não atende.
3. A pulseira contém botão, LED vermelho com resistor de 220 Ω e motor de vibração acionado por transistor NPN com resistor de base de 1 kΩ, conforme a lista de componentes e o esquemático `SHEI LA.pdf`.
4. A pulseira **não possui receptor localização**. A única fonte de localização do MVP é o provedor de localização do smartphone Android associado.
5. O Android recebe o evento SOS e o estado do dispositivo por BLE GATT; obtém a localização do próprio telefone por APIs Android/Google Play services; persiste e encaminha as coordenadas ao backend somente durante uma sessão SOS ativa.
6. O Android deve distinguir a origem da posição como `PHONE`/`SMARTPHONE`, nunca como localização da pulseira. A interface e o mapa devem informar que a localização é a do telefone associado e pode não coincidir com a posição física da pulseira.
7. O app deve solicitar e explicar as permissões Android de localização estritamente necessárias à estratégia aprovada. Não solicitar localização antes da emergência; não coletar, persistir ou transmitir coordenadas fora de uma sessão SOS ativa.
8. A execução durante tela apagada/segundo plano deve usar os mecanismos oficialmente suportados pelo Android, incluindo estratégia de Foreground Service do tipo `location` quando aplicável, permissões e notificação persistente. A implementação deve respeitar restrições de início de FGS, permissões em tempo de execução e versões do Android. Não prometer execução irrestrita.
9. O BLE permanece desacoplado do modelo do módulo externo. UUIDs, formato físico de mensagens e parâmetros externos não definidos devem permanecer configuráveis e documentados como pendência. Hardware e firmware não são desenvolvidos neste repositório.
10. A falta de localização, permissão, provedor ou fix do telefone não impede o registro local do SOS nem a tentativa de notificação; a sessão deve indicar posição pendente/indisponível.
11. A retenção das coordenadas é fixa: excluir coordenadas até **96 horas após `endedAt`**. Para expiração, `endedAt = expiresAt`. O link público de acompanhamento é revogado imediatamente no encerramento, sem aguardar a retenção.
12. A publicação do APK é por instalação direta: APK debug para testes e APK release assinado para entrega. Publicação em Play Store ou outra loja não é requisito.

### 0.3. Prioridade de fontes

Em caso de conflito, siga esta ordem:

1. Decisões explícitas mais recentes do proprietário do projeto nesta conversa.
2. Este artefato, versão 1.2, é a referência consolidada vigente.
3. O hardware de referência externo é o Arduino Uno R3 com módulo BLE externo pendente; hardware e firmware são dependências externas e não autorizam inferir contratos físicos não confirmados.
4. A especificação Android v1.1 e o PDF técnico v1.0 são referências históricas. Qualquer menção a GNSS embarcado, característica BLE de localização, ausência de permissões Android de localização ou placa Arduino indefinida está obsoleta e não deve ser implementada.
5. Contratos reais de integração posteriormente fornecidos para o módulo BLE externo e para o backend.
6. Documentação oficial atual do Android, BLE, localização Android, Firebase e Meta.

Quando uma API ou biblioteca tiver mudado, consulte sua documentação oficial atual antes de implementar. Não copie exemplos antigos sem verificar compatibilidade com o `compileSdk`, `targetSdk` e versão do Android usados no projeto.

---

## 1. Contexto do produto

> **ARQUITETURA VIGENTE — versão 1.2:** a pulseira usa Arduino Uno R3 e não possui localização. O telefone Android associado é a fonte de localização durante a sessão SOS. O Arduino envia o evento SOS por um módulo BLE externo ainda a selecionar.

### 1.1. Visão geral

A **Pulseira SOS** é um sistema vestível de prevenção situacional. A pessoa utiliza uma pulseira com uma placa **Arduino Uno R3**, botão físico, LED indicador e motor de vibração. Ao manter o botão pressionado pelo período configurado, a pulseira transmite um evento de emergência por **Bluetooth Low Energy (BLE)**, por meio de módulo externo, para um smartphone Android previamente associado.

O aplicativo Android recebe e valida o evento SOS, obtém a localização do próprio smartphone durante a sessão, registra a emergência e encaminha o alerta e as atualizações de localização ao backend. O backend solicita a notificação ao contato de segurança previamente cadastrado e autorizado. O contato recebe um link temporário para acompanhar a posição do smartphone associado em um mapa web privado; a posição pode não coincidir com a pulseira.

A pulseira é responsável pelo acionamento físico e pela sinalização. O smartphone atua como central BLE, fonte de localização e ponte de internet: obtém latitude, longitude, precisão e horário por APIs de localização Android e encaminha os dados ao backend. **A localização compartilhada é a do smartphone associado, não a da pulseira.** A placa está definida como Arduino Uno R3; o módulo BLE externo ainda precisa ser escolhido.

### 1.2. Objetivo do aplicativo

Desenvolver um aplicativo Android nativo que:

- associe uma pulseira baseada em Arduino ao usuário;
- mantenha a comunicação BLE com o dispositivo nas condições permitidas pelo Android;
- identifique o evento de botão SOS;
- confirme à pulseira que o evento foi recebido e persistido localmente;
- obtenha a localização do smartphone somente durante uma sessão SOS ativa, com permissões Android apropriadas;
- crie uma sessão de emergência sem exigir interação adicional com a tela do telefone;
- encaminhe ao backend as coordenadas capturadas pelo provedor de localização do smartphone;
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
| RF09 | Obter e validar a localização do smartphone via APIs Android durante SOS. | Alta |
| RF10 | Enviar coordenadas ao backend durante a sessão ativa. | Alta |
| RF11 | Consultar o estado da sessão e do alerta. | Alta |
| RF12 | Encerrar a emergência e cessar as atualizações de localização. | Alta |
| RF13 | Exibir estado da pulseira, bateria e conectividade. | Média |
| RF14 | Cadastrar e selecionar um contato principal de segurança. | Alta |
| RF15 | Consultar histórico de sessões e eventos. | Média |
| RF16 | Disponibilizar modo de teste que não envia alertas reais. | Alta |
| RF17 | Detectar e apresentar falhas de Bluetooth, localização do smartphone, internet e backend. | Alta |

### 2.2. Fora do escopo

- Aplicativo iOS.
- Desenvolvimento de hardware, eletrônica, esquemáticos, pinagem e firmware da pulseira Arduino (tratados exclusivamente como dependências externas de integração, fora dos entregáveis deste repositório).
- Receptor GPS/GNSS embarcado na pulseira ou transporte de coordenadas via BLE.
- Comunicação celular própria na pulseira.
- Rastreamento quando o smartphone está indisponível, sem permissões ou sem provedor de localização.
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
- A pulseira possui Arduino Uno R3, módulo BLE externo compatível e circuito montado/testado.
- O smartphone fornece a localização por APIs Android durante a sessão SOS.
- Há um contato principal cadastrado e autorizado a receber notificações pelo canal usado.
- O backend está configurado e autenticado.
- Internet móvel ou Wi-Fi pode estar disponível; quando não estiver, eventos e atualizações serão tratados como pendentes.

---

## 3. Funcionamento integrado da pulseira

### 3.1. Hardware de referência

| Referência | Quantidade | Componente | Função |
|---|---:|---|---|
| U1 | 1 | Arduino Uno R3 | Microcontrolador |
| R1 | 1 | Resistor 220 Ω | Limitação de corrente do LED |
| S1 | 1 | Botão | Acionamento SOS |
| D1 | 1 | LED vermelho | Sinalização visual |
| M1 | 1 | Motor de vibração | Retorno tátil |
| — | 1 | Placa de ensaio pequena | Montagem do protótipo |
| R2 | 1 | Resistor 1 kΩ | Resistor de base do transistor |
| T1 | 1 | Transistor NPN (BJT) | Chaveamento do motor |

**Pendência obrigatória:** o Arduino Uno R3 não tem BLE integrado. É necessário módulo BLE externo compatível, ainda não selecionado, com BLE Peripheral/GATT Server, Notify e Write. Bluetooth clássico SPP isolado não atende.

### 3.2. Escopo da integração física

O Arduino Uno R3 e seus componentes físicos constituem uma dependência externa ao software desenvolvido neste repositório. Este projeto desenvolve somente software e não implementa firmware, circuitos, pinagem ou controle elétrico de componentes; o aplicativo Android consome exclusivamente o contrato lógico BLE quando disponibilizado.

Módulo BLE externo e definição de UUIDs GATT permanecem pendentes de integração externa.

### 3.3. Papéis Bluetooth

- Pulseira/módulo BLE: **BLE Peripheral / GATT Server**.
- Android: **BLE Central / GATT Client**.

O contrato observado pelo Android deve ser independente do modelo do módulo BLE externo que vier a ser integrado.

### 3.4. Serviço e características lógicas

UUIDs reais ainda não foram definidos. Não inventar UUIDs nem tratar placeholders como valores de produção.

| Elemento lógico | Direção | Propriedade | Responsabilidade |
|---|---|---|---|
| `SOS_SERVICE` | — | Primary Service | Agrupa características |
| `SOS_EVENT` | Pulseira → Android | Notify / Read | Evento de acionamento |
| `DEVICE_STATUS` | Pulseira → Android | Read / Notify | Estado da placa e firmware; bateria somente se suportada |
| `APP_COMMAND` | Android → Pulseira | Write | ACK correlacionado e comandos formalmente definidos |

A característica `GPS_LOCATION` não existe neste contrato. Nenhuma coordenada será gerada ou transmitida pelo Arduino.

### 3.5. Evento SOS — contrato semântico

Exemplo conceitual, não formato binário físico:

```json
{
  "protocol_version": 1,
  "message_type": "SOS_TRIGGER",
  "device_id": "WRIST-001",
  "event_id": "a8f31c92-unique-id",
  "sequence": 41
}
```

Os campos e sua representação física dependem do contrato de firmware/módulo BLE. Não presumir relógio confiável no Uno. Campos não suportados devem ser omitidos, não preenchidos com valores inventados.

### 3.6. Confirmação BLE (ACK)

ACK significa somente que o aplicativo recebeu, validou e persistiu localmente o evento. Não significa registro remoto, alerta enviado ou mensagem entregue. Deve referenciar `event_id`. Repetições do mesmo evento são idempotentes.

### 3.7. Contrato externo de acionamento

Parâmetros físicos do dispositivo externo (como debounce, tempo mínimo de pressão e sinalização local) pertencem exclusivamente ao componente externo da pulseira e não são implementados neste repositório. Para fins de testes e aceite funcional da integração, considera-se apenas a recepção de um único `SOS_EVENT` válido pelo Android após acionamento intencional.

### 3.8. Reconexão e falhas

- Reconectar com backoff limitado.
- Nunca aceitar automaticamente dispositivo não associado.
- Preservar evento local se o telefone perder conexão ou internet.
- Distinguir evento BLE recebido, ACK, sessão remota criada e alerta entregue.
- Não transmitir localização pelo BLE.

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
| Phone Location | Obtenção das coordenadas pelo provedor Android durante SOS. |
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
- **Data:** repositórios e implementações de BLE, localização obtida pelo smartphone, Room e backend.
- **Platform:** integrações Android específicas, permissões, serviços e callbacks.

A UI observa estados expostos por `StateFlow`. A UI não chama diretamente APIs GATT, Firebase ou componentes de localização.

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
│   ├── location/
│   │   ├── PhoneLocationSample.kt
│   │   └── PhoneLocationMapper.kt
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
| `PhoneLocationRepository` | Receber, validar e expor amostras de localização obtidas pelo provedor Android durante SOS. |
| `EmergencyRepository` | Criar sessão, enviar coordenadas, consultar estado e encerrar sessão. |
| `EventOutbox` | Manter eventos e chamadas remotas pendentes para reenvio idempotente. |
| `AlertStatusRepository` | Consultar estados do alerta retornados pelo backend. |

---

## 5. Monitoramento BLE e execução em segundo plano

### 5.1. Monitoramento BLE

Manter `SosMonitorService`/FGS `connectedDevice` quando aplicável para conexão GATT com a pulseira. O monitoramento BLE e a captura de localização são responsabilidades distintas e podem exigir serviços/tipos de FGS diferentes.

### 5.2. Localização durante SOS

A localização do smartphone deve ser capturada somente durante uma sessão SOS ativa. A estratégia precisa preparar as permissões e o serviço `location` de acordo com a versão Android e as restrições de início de FGS. Quando necessário, iniciar o FGS de localização enquanto a aplicação está visível e manter notificação persistente durante a captura. Um evento BLE recebido em segundo plano não deve ser tratado como autorização irrestrita para iniciar um FGS `location`.

### 5.3. Limites Android

Validar Companion Device Manager, FGS `connectedDevice`, FGS `location`, permissões em tempo de execução e restrições Android 12–15 (e versões alvo efetivas). Tratar `ForegroundServiceStartNotAllowedException`, `SecurityException`, perda BLE, revogação de permissões, localização desativada, economia de bateria e restrições do fabricante. Testar com tela apagada e app em segundo plano em aparelhos físicos. Não prometer execução universal, especialmente após “Forçar parada” ou revogação de permissões.

## 6. Permissões Android

As permissões finais dependem da versão Android, `targetSdk` e estratégia comprovada. Avaliar:
- `BLUETOOTH_CONNECT` para comunicação GATT no Android 12/API 31+;
- `BLUETOOTH_SCAN` somente se houver descoberta BLE direta;
- permissões Bluetooth legadas com `maxSdkVersion` quando aplicável;
- `ACCESS_COARSE_LOCATION` e/ou `ACCESS_FINE_LOCATION` para localização do smartphone durante SOS;
- `ACCESS_BACKGROUND_LOCATION` somente se indispensável à estratégia validada e com explicação/fluxo de consentimento próprio;
- `FOREGROUND_SERVICE` e `FOREGROUND_SERVICE_CONNECTED_DEVICE` para monitoramento BLE, conforme versão;
- `FOREGROUND_SERVICE_LOCATION` para FGS `location`, quando exigido;
- `POST_NOTIFICATIONS` no Android 13+;
- `INTERNET` para backend.

Não declarar permissões sem necessidade e não coletar localização antes do SOS. Explicar claramente que a localização compartilhada é a do telefone. Solicitar permissões no contexto do onboarding e preparar a capacidade de localização antes da emergência, conforme as restrições do Android. Revalidar permissões antes de armar o monitoramento e durante a sessão.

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
| `WAITING_LOCATION` | Aguardando amostra válida do provedor Android. |
| `ALERT_PENDING` | Notificação pendente de processamento pelo gateway. |
| `ALERT_ACCEPTED` | Provedor aceitou a solicitação. |
| `ALERT_SENT` | Provedor informou que a mensagem foi enviada. |
| `ALERT_DELIVERED` | Provedor confirmou entrega, quando disponível. |
| `TRACKING` | Amostras de localização do smartphone publicadas durante a sessão. |
| `DEGRADED` | localização do smartphone, BLE, rede ou provedor indisponível/degradado. |
| `RETRY_PENDING` | Uma operação pode ser repetida. |
| `CLOSING` | Encerramento em processamento. |
| `CLOSED` | Sessão encerrada e token revogado. |
| `EXPIRED` | Sessão atingiu validade máxima. |
| `FAILED` | Erro não recuperável naquela tentativa; evento e motivo preservados. |

A implementação pode usar estados separados para conexão BLE, qualidade da localização, backend e alerta, em vez de tentar representar todos os processos em um único enum.

### 7.2. Sequência do acionamento

1. Dispositivo BLE externo (ou simulador `DEMO / MOCK`) transmite `SOS_EVENT`; o evento não contém coordenadas nem sequência de localização.
2. Aplicativo decodifica e valida a mensagem.
3. Verifica `device_id`, versão do protocolo, sequência e `event_id`.
4. Persiste o evento na Room/outbox.
5. Envia ACK à pulseira, associado ao mesmo `event_id`.
6. Inicia a criação idempotente da sessão no backend, sem esperar por uma nova coordenada.
7. Obtém amostras do `PhoneLocationProvider` Android, sem transporte de coordenadas pelo BLE.
8. Publica a última coordenada válida ao backend, preservando horário de captura e recebimento.
9. Backend solicita o alerta ao gateway configurado; o envio não deve esperar indefinidamente pela primeira coordenada.
10. Aplicativo acompanha o estado da sessão e do alerta.
11. Durante a sessão, publica novas amostras de localização do telefone aceitas.
12. Ao encerrar, solicita fechamento no backend, interrompe a publicação de coordenadas e libera recursos de monitoramento quando aplicável.

### 7.3. Separação de processos

A criação da emergência, a obtenção das amostras de localização pelo smartphone e o envio de notificação são processos relacionados, porém independentes.

- Ausência de localização do smartphone não deve impedir o registro da emergência.
- A primeira coordenada válida não deve ser pré-condição para o pedido de alerta.
- A localização do celular é a fonte oficial do MVP; não existe fonte GPS na pulseira.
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

## 8. Localização do smartphone Android

### 8.1. Fonte de localização

A única fonte de coordenadas do MVP é o provedor de localização do smartphone Android associado à pulseira. A implementação pode utilizar `FusedLocationProviderClient` (Google Play services), com fallback tecnicamente justificado para APIs Android disponíveis. A posição representa o telefone, não necessariamente a pulseira. A interface e o mapa devem informar essa distinção.

### 8.2. Regra de coleta

- Não solicitar atualizações, persistir ou transmitir coordenadas antes de uma sessão SOS ativa.
- Após receber evento SOS válido e persistir/confirmar o evento, iniciar captura conforme permissões e estratégia de execução previamente preparada.
- Capturar somente enquanto a sessão estiver ativa.
- Ao encerrar, cancelar atualizações e rejeitar amostras posteriores.
- Ausência de permissão, provedor ou sinal não impede a criação local da emergência nem a tentativa de notificação.
- Não apresentar coordenada antiga como atual; informar timestamp e idade da amostra.
- Não registrar latitude/longitude em logs.

### 8.3. Modelo de posição

```kotlin
data class PhoneLocationSample(
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float?,
    val capturedAt: Instant,
    val receivedAt: Instant,
    val provider: String?,
    val isMock: Boolean
)
```

`capturedAt` é o horário informado pelo provedor; `receivedAt` é o instante em que o app recebeu a amostra. `isMock` é indicador diagnóstico; amostras simuladas não podem ser aceitas no fluxo de produção.

### 8.4. Abstração de domínio

```kotlin
interface PhoneLocationProvider {
    fun observeLocation(): Flow<PhoneLocationSample>
    suspend fun lastKnownLocation(): PhoneLocationSample?
}
```

A interface permite implementação real Android e `Fake/Mock` para testes. A camada de domínio não depende diretamente de Google Play services.

### 8.5. Permissões e execução em segundo plano

- Solicitar `ACCESS_COARSE_LOCATION` e/ou `ACCESS_FINE_LOCATION` conforme precisão necessária.
- Avaliar `ACCESS_BACKGROUND_LOCATION` somente se a estratégia depender dela e explicar a necessidade; não solicitar sem justificativa.
- Usar Foreground Service do tipo `location` quando a captura continuar com o app não visível, cumprindo permissões, declaração no Manifest e restrições de início aplicáveis.
- Preparar/iniciar o serviço de localização enquanto o app está visível quando exigido pelas restrições de início de FGS. Não presumir que evento BLE recebido em segundo plano autoriza iniciar livremente um FGS de localização.
- Manter notificação persistente clara durante captura.
- Avaliar separadamente FGS `connectedDevice` e `location`; um não concede as permissões do outro.
- Tratar revogação de permissões, localização desativada, economia de bateria, restrições do fabricante e “Forçar parada”.
- Validar em aparelhos físicos e versões Android alvo. Não prometer funcionamento universal em segundo plano.

### 8.6. Validação das amostras

- latitude entre -90 e 90; longitude entre -180 e 180;
- precisão positiva e finita, quando informada;
- timestamp válido;
- origem registrada como `PHONE`/`SMARTPHONE`;
- vínculo a usuário e sessão ativa;
- rejeitar amostras recebidas após encerramento;
- manter separadas precisão, idade e disponibilidade da posição.

### 8.7. Frequência e bateria

Centralizar parâmetros de atualização e priorizar consumo razoável. A frequência pode ser adaptativa durante SOS; não criar temporizadores duplicados em UI, serviço e repositório. Medir latência e consumo em aparelho físico. A aquisição é controlada pelo provedor Android, não pelo firmware Arduino.

### 8.8. Persistência e sincronização

Room/outbox preserva operações necessárias à sincronização. Armazenar coordenadas localmente somente pelo tempo necessário, aplicando retenção fixa de 96 horas após encerramento. WorkManager pode reprocessar operações finitas, mas não substitui o serviço de localização ativo durante a emergência.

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
    suspend fun publishLocation(sample: PhoneLocationSample): Result<Unit>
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
- `lastPhoneLocationState`
- `lastPhoneLocationReceivedAt`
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
- `locationAvailable` opcional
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
- `phoneLocationState`
- `alertState`
- `trackingUrl` opcional
- `lastLocationSequence` opcional
- `lastPhoneLocationState`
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
- explicar que a posição é capturada pelo smartphone Android associado (e não pela pulseira), exclusivamente durante uma sessão SOS ativa;
- conduzir permissões BLE e notificações em etapas, explicando permissões de localização do telefone para o fluxo SOS;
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
- estado do provedor/localização e horário da última amostra recebida;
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

A retenção de coordenadas é fixa: excluir histórico de coordenadas até **96 horas após o encerramento da sessão SOS**. O prazo é calculado exclusivamente como `endedAt + 96 horas`; em encerramento por expiração, `endedAt = expiresAt`. O link público de acompanhamento deve ser revogado imediatamente no encerramento, sem aguardar o fim da retenção. Dados cadastrais e logs técnicos seguem política separada. O aplicativo deve evitar cópias locais além do necessário e aplicar a mesma política às filas e caches geográficos.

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
| Localização do telefone indisponível | Registrar SOS sem coordenada atual; indicar posição pendente e preservar o alerta. |
| Permissão de localização revogada/provedor desativado | Interromper captura, informar a limitação e preservar a sessão/alerta. |
| Internet indisponível | Preservar evento local e operações pendentes; não declarar alerta enviado. |
| Backend indisponível | Manter estado pendente e tentar sincronização idempotente. |
| WhatsApp indisponível | Exibir estado retornado pelo backend; não tratar como entrega. |
| Serviço bloqueado pelo Android | Registrar exceção, atualizar prontidão e informar limitação. |
| Aplicativo forçado a parar | Não prometer recuperação automática até abertura manual. |
| Token de mapa revogado/expirado | Tratar resposta de acesso negado e não exibir dados. |
| Encerramento da sessão | Parar atualizações de localização do telefone, invalidar token público, rejeitar amostras posteriores e cancelar filas geográficas incompatíveis com a sessão encerrada. |

### 13.1. Níveis de confirmação

O aplicativo deve manter estados distintos:

1. `BUTTON_TRIGGERED`: acionamento físico externo ao aplicativo Android (observado apenas quando resulta em evento BLE).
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
| AT01 | `[Validação externa do dispositivo físico — fora dos entregáveis de software]` Pressionar botão por menos de 2 s. | Nenhum SOS válido deve ser recebido ou processado pelo aplicativo Android. |
| AT02 | `[Validação externa do dispositivo físico — fora dos entregáveis de software]` Pressionar botão por 2 s ou mais. | Um único `SOS_EVENT` válido deve ser recebido e processado pelo aplicativo Android. |
| AT03 | Acionar pulseira conectada. | Android recebe evento e envia ACK válido. |
| AT04 | Acionar com tela bloqueada. | Evento é processado nas condições documentadas e testadas. |
| AT05 | Minimizar aplicativo. | Evento é processado conforme política Android e serviço BLE ativo. |
| AT06 | Desligar Bluetooth. | Aplicativo detecta indisponibilidade. |
| AT07 | Revogar permissão BLE/dispositivos próximos. | Aplicativo identifica permissão ausente sem crash e atualiza prontidão. |
| AT08 | Simular ausência de permissão ou provedor de localização no smartphone. | SOS é registrado sem posição atual; interface/mapa sinaliza localização pendente ou degradada. |
| AT09 | Obter uma amostra válida de localização do provedor Android do smartphone durante SOS ativo. | Aplicativo valida e encaminha as coordenadas originadas no smartphone (`PHONE`). |
| AT10 | Desativar internet. | Evento e amostras ficam pendentes para sincronização. |
| AT11 | Reenviar o mesmo `event_id`. | Não cria emergência duplicada. |
| AT12 | Receber duas amostras de localização do telefone com sequências. | Backend recebe dados ordenados e mapa atualiza. |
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
| Autonomia | Medir no protótipo | Depende da bateria/alimentação ainda não especificada, Arduino Uno R3, módulo BLE externo e padrão de uso. |

As metas são critérios experimentais, não garantias. Medir separadamente: recepção BLE, registro backend, aquisição da primeira coordenada e entrega do alerta.

### 14.3. Critérios de aceite do aplicativo

- [ ] O app cadastra/associa uma pulseira autorizada.
- [ ] O app estabelece conexão GATT e habilita notificações.
- [ ] O app recebe e decodifica um evento SOS válido.
- [ ] O evento é persistido localmente antes do ACK.
- [ ] Eventos duplicados não criam sessões duplicadas.
- [ ] O app cria uma sessão SOS sem interação adicional com a tela nas condições Android suportadas.
- [ ] O app não solicita, persiste nem transmite localização do smartphone fora de uma sessão SOS ativa.
- [ ] O app obtém, valida e publica coordenadas originadas no provedor de localização do smartphone durante a sessão ativa.
- [ ] O app trata estados sem fix, posição antiga e desconexão BLE.
- [ ] O app distingue falha de rede, localização do smartphone, Bluetooth, backend e provedor.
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
8. Captura de amostras de localização do smartphone via APIs Android durante SOS ativo e envio de coordenadas ao backend.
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
| UUID real do serviço e características BLE | Integração externa BLE | Configuração pendente (`UNCONFIGURED`); usar fixture somente em testes. |
| Formato físico de `SOS_EVENT`, `DEVICE_STATUS` e `ACK` | Integração externa BLE + Android | Manter `BlePacketCodec` substituível até confirmação do contrato externo. |
| Regra de sequência/reset do contador | Integração externa BLE | Validar monotonia no Android e ajustar política de reset quando o contrato externo for formalizado. |
| Fonte temporal para eventos originados na pulseira | Integração externa BLE | Não presumir relógio UTC na placa Arduino Uno R3; registrar `receivedAt` no Android. |
| Seleção do módulo BLE externo para o Arduino Uno R3 | Integração externa de hardware | Exigir BLE Peripheral/GATT Server com Notify e Write; manter app desacoplado do modelo físico. |
| Política de amostragem de localização durante SOS | Aplicativo Android | O Android controla a captura via provedor do smartphone exclusivamente durante sessão ativa; BLE nunca transmite coordenadas. |
| Identificação/provisionamento seguro da pulseira | Integração externa + backend | Separar `deviceId` lógico de `bluetoothAddress` e não inventar endereços ou IDs reais. |
| Endpoints e autenticação da API | Backend | Interface de repositório e fake datasource. |
| Regras do Firestore/Realtime Database | Backend | Não escrever diretamente em caminhos não confirmados. |
| Configuração da WhatsApp Cloud API | Backend/Meta | Usar `MockAlertGateway` no ambiente acadêmico. |
| Token/link do mapa e política de expiração | Backend | Consumir apenas URL retornada pelo backend. |
| Política de retenção e consentimento | Projeto | Aplicar retenção fixa de 96 horas após endedAt; não permitir configuração pelo usuário. |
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
| Localização do smartphone | Posição fornecida pelo provedor Android durante uma sessão SOS ativa. |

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

### Referência externa de integração BLE

- Hardware externo de referência: Arduino Uno R3 (fora do escopo de desenvolvimento deste repositório) + módulo BLE externo compatível com GATT Peripheral/Server (ainda não selecionado). Firmware e eletrônica são dependências externas de integração e não são desenvolvidos neste projeto.

---

## 19. Resumo executivo para o agente

Desenvolva o software do aplicativo Android nativo em Kotlin e Jetpack Compose para a Pulseira SOS. O **Arduino Uno R3** (com botão, LED, resistor e motor acionado por transistor) e o módulo BLE externo compatível com BLE Peripheral/GATT Server (`Notify` e `Write`) são referências externas de integração e **não** fazem parte dos entregáveis de código deste repositório. Não inventar UUIDs, endereços Bluetooth, pinagem ou formato binário.

O Android atua como BLE Central/GATT Client e recebe `SOS_EVENT`/`DEVICE_STATUS`; persiste o evento localmente antes do ACK. BLE não transporta coordenadas. A característica `GPS_LOCATION` não faz parte do contrato.

A localização é obtida pelo provedor do smartphone Android somente durante uma sessão SOS ativa. Implementar permissões e estratégia de FGS `location` conforme a versão Android e as restrições oficiais, com notificação persistente quando aplicável. Nunca coletar ou compartilhar coordenadas fora da sessão SOS. A interface e o mapa devem dizer que a localização é a do telefone associado, que pode estar distante da pulseira.

O backend controla sessão, token temporário do mapa e gateway de notificação. Ao encerrar, revogar o link público imediatamente; reter coordenadas internamente por 96 horas a partir de `endedAt` e então excluí-las. Para expiração, `endedAt = expiresAt`.

Não fazer deploy sem autorização, não migrar Spark para Blaze, não publicar em lojas e não incluir segredos. APK debug para testes e release assinado para entrega direta. Hardware e firmware são dependências externas de integração, não entregáveis deste repositório.

**Fim do artefato.**
