# Pulseira SOS — Etapa 01: Arquitetura e Fundação do Backend Firebase

> **Data:** 19/11/2026  
> **Referência principal:** `Docs/Pulseira_SOS_Android_v1.1.md` + decisões explícitas do proprietário  
> **Plano Firebase definitivo:** **Firebase Spark** (100% compatível com Spark inclusive na versão completa; sem migração para Blaze)  
> **Região principal desejada:** `southamerica-east1` (São Paulo)  
> **Política de retenção do histórico de coordenadas:** até **96 horas** (decisão explícita do proprietário, sobrepondo a proposta inicial de 24 horas da v1.1 §12.2)

---

## 1. Justificativa da Arquitetura Proposta

A arquitetura foi desenhada para equilibrar **segurança restritiva (deny-by-default)**, **aderência integral à especificação v1.1** (Arduino + GNSS embarcado na pulseira; Android atuando como ponte BLE; sem uso do GPS do celular) e **compatibilidade total com o plano Firebase Spark**, sem dependência de Cloud Functions implantadas no Firebase.

Princípios estruturais adotados:

1. **Separação estrita entre dados persistentes, telemetria temporária e cache local:**
   - **Cloud Firestore:** cadastro do usuário, contatos de emergência, posse única de dispositivos, registro idempotente de eventos SOS, metadados de sessões de emergência e controle administrativo de tokens. **Não armazena amostras GNSS contínuas.**
   - **Realtime Database (RTDB):** streaming e histórico temporário das amostras GNSS por sessão ativa (`/trackingSessions/{emergencyId}`), otimizado para baixa latência no mapa web e retenção temporária de até **96 horas**.
   - **Room (Android local):** outbox offline e estado local conforme v1.1 §10.1 (`PairedDeviceEntity`, `EmergencyContactEntity`, `SosEventEntity`, `EmergencySessionEntity`, `PendingOperationEntity`), sem duplicar coordenadas além do necessário para sincronização.
2. **Sem diretório `functions/`:** como o projeto permanecerá no plano **Spark** (que não permite deploy de Cloud Functions), não foi criado boilerplate desnecessário de `functions/`.
3. **Defesa em profundidade nas Security Rules:** todas as coleções e nós iniciam com acesso negado; nunca se confia em `ownerId` arbitrário enviado pelo cliente; campos sensíveis ou privilegiados (`trackingTokens`, `tokenControl`, `authorizedContacts`, `contacts.isVerified`, `emergencySessions.alertState`) são bloqueados para escrita por clientes.

---

## 2. Modelagem de Dados

### 2.1. Cloud Firestore (Dados Persistentes e Metadados)

#### `users/{userId}`
- **Document ID:** `uid` do Firebase Authentication (Google).
- **Acesso:** leitura e escrita restritas exclusivamente ao próprio `request.auth.uid == userId` (contém PII); exclusão bloqueada para evitar órfãos/perda de auditoria.
- **Campos:**
  - `uid` (`string`, obrigatório, imutável, `== userId == request.auth.uid`)
  - `displayName` (`string`, obrigatório, `1..100`)
  - `email` (`string`, obrigatório, formato e-mail, coincide com `request.auth.token.email` quando presente)
  - `consentAcceptedAt` (`timestamp`, opcional)
  - `consentVersion` (`string`, opcional, `1..32`)
  - `retentionHours` (`int`, opcional, `1..96`, padrão proposto: `96`)
  - `createdAt` (`timestamp`, obrigatório, imutável)
  - `updatedAt` (`timestamp`, obrigatório, `>= createdAt`)

#### `users/{userId}/contacts/{contactId}`
Alinhado com `EmergencyContactEntity` (v1.1 §10.1).
- **Acesso:** exclusivo do proprietário (`userId == request.auth.uid`). Criação exige existência de `users/{userId}` e `isVerified == false`. `isVerified` é imutável pelo cliente.
- **Campos:** `contactId` (imutável), `ownerId` (imutável), `name` (`1..100`), `phoneE164` (regex E.164 `^\+[1-9]\d{7,14}$`), `isVerified` (`bool`), `notificationOptIn` (`bool`), `isPrimary` (`bool`), `createdAt` (imutável), `updatedAt`.

#### `devices/{deviceId}`
Alinhado com `PairedDeviceEntity` (v1.1 §10.1). Coleção de topo para garantir **propriedade única** por `deviceId` (ex.: `WRIST-001`).
- **Acesso:** exclusivo do `ownerId == request.auth.uid`. `ownerId` e `deviceId` são imutáveis após criação.
- **Campos:** `deviceId`, `ownerId`, `displayName` (`1..80`), `associationId` (opcional), `firmwareVersion` (opcional), `lastKnownBattery` (`0..100`, opcional), `lastGnssFixState` (`UNKNOWN|NO_FIX|FIX_2D|FIX_3D|STALE`, opcional), `lastGnssSampleReceivedAt` (opcional), `lastSeenAt` (opcional), `connectionState` (`DISCONNECTED|CONNECTING|CONNECTED|BONDED`), `isPrimary` (`bool`), `createdAt` (imutável), `updatedAt`.
- **Minimização LGPD:** não armazena `lastKnownLatitude` nem `lastKnownLongitude`.

#### `sosEvents/{eventId}`
Alinhado com o contrato `SOS_EVENT` (v1.1 §3.5) e `SosEventEntity` (§10.1).
- **Document ID:** `eventId` (chave principal de idempotência; criação duplicada no mesmo ID é rejeitada).
- **Acesso:** somente proprietário (`ownerId == request.auth.uid`); criação exige posse validada do `deviceId` via `get(devices/{deviceId})`; exclusão proibida.
- **Campos:** `eventId`, `ownerId`, `deviceId`, `deviceSequence` (`int >= 0`), `protocolVersion` (`1..100`), `batteryPercentage` (`0..100`, opcional), `gnssFixValid` (`bool`, opcional), `lastLocationSequence` (`int >= 0`, opcional), `triggeredAt` (opcional), `receivedAt` (imutável), `processingState` (`TRIGGER_RECEIVED|LOCAL_EVENT_SAVED|SESSION_CREATING|SESSION_CREATED|FAILED`), `emergencyId` (opcional), `lastError` (`0..256`, opcional, sem coordenadas/PII), `createdAt` (imutável).

#### `emergencySessions/{emergencyId}`
Alinhado com os contratos das seções 7.1, 9.3, 9.5 e 10.1 da v1.1.
- **Acesso:** leitura e atualizações controladas apenas pelo `ownerId == request.auth.uid`; criação exige posse validada de `deviceId`, `contactId` e `eventId`; exclusão proibida.
- **Campos:** `emergencyId`, `ownerId`, `eventId`, `deviceId`, `contactId`, `sessionState`, `gnssState`, `alertState` (`ALERT_PENDING` no create; imutável para clientes), `lastGnssSequence` (monotônico, opcional), `lastGnssFixState` (opcional), `startedAt` (imutável), `expiresAt` (imutável, `<= startedAt + 60m`), `endedAt` (obrigatório quando `sessionState == 'CLOSED'`), `updatedAt`.
- **Bloqueio pós-encerramento:** uma vez em `CLOSED`, `EXPIRED` ou `FAILED`, nenhuma atualização cliente é aceita.

#### `trackingTokens/{tokenHash}`
Alinhado com **SEG05** (v1.1 §12.1 — token aleatório, temporário, revogável e armazenado como hash).
- **Acesso:** `allow read, write: if false;` — bloqueado para todos os clientes. Operação exclusiva de serviço confiável (Admin SDK).
- **Campos previstos:** `tokenHash` (SHA-256 hex), `emergencyId`, `ownerId`, `contactId`, `status` (`ACTIVE|REVOKED|EXPIRED`), `createdAt`, `expiresAt`, `revokedAt`.

---

### 2.2. Realtime Database (Dados Temporários de Rastreamento — Retenção <= 96h)

Estrutura sob `/trackingSessions/{emergencyId}`:

| Nó | Conteúdo | Leitura | Escrita |
| :--- | :--- | :--- | :--- |
| `meta` | `ownerId`, `deviceId`, `status` (`ACTIVE\|CLOSING\|CLOSED\|EXPIRED`), `startedAt`, `expiresAt` (`<= startedAt + 60m`), `endedAt`, `retentionUntil` (`<= expiresAt + 96h`) | Exclusiva do `ownerId` | Proprietário cria `ACTIVE` e pode encerrar (`CLOSING`/`CLOSED`); `ownerId`, `deviceId`, `startedAt`, `expiresAt` imutáveis; impossível reabrir após `CLOSED`/`EXPIRED` |
| `tokenControl` | `activeTokenId` (hash/ID do token ativo) | **Bloqueada (`false`)** | **Bloqueada (`false`)** — exclusivo serviço confiável |
| `authorizedContacts` | `{ [contactUid]: true }` | **Bloqueada (`false`)** | **Bloqueada (`false`)** — exclusivo serviço confiável |
| `publicStatus` | `gnssState`, `batteryPercentage`, `lastUpdatedAt` (sem PII) | `ownerId` **ou** contato externo autorizado (enquanto `ACTIVE` e não expirada) | `ownerId` somente enquanto `ACTIVE` e não expirada |
| `current` | Última amostra GNSS válida (`deviceId`, `latitude`, `longitude`, `accuracyMeters`, `hdop`, `satellitesUsed`, `fixType` em `2D\|3D\|DGPS\|RTK`, `capturedAtUtc`, `receivedAt`, `sequence` estritamente crescente) | `ownerId` **ou** contato externo autorizado (enquanto `ACTIVE` e não expirada) | `ownerId` somente enquanto `ACTIVE` e não expirada |
| `samples/{sequence}` | Trilha temporária append-only (até 96h); mesma estrutura de `current`, chave `== sequence`, sem sobrescrita (`!data.exists()`) | `ownerId` **ou** contato externo autorizado (enquanto `ACTIVE` e não expirada) | `ownerId` append-only somente enquanto `ACTIVE` e não expirada |

---

### 2.3. Dados Locais Android (Room — Fora do Firebase)

Conforme `Docs/Pulseira_SOS_Android_v1.1.md` §10.1, permanecem exclusivamente no banco local Room do aplicativo Android:
- `PairedDeviceEntity`
- `EmergencyContactEntity`
- `SosEventEntity`
- `EmergencySessionEntity`
- `PendingOperationEntity` (outbox para resiliência offline via `WorkManager`)

---

### 2.4. Propostas de Modelagem Pendentes de Aprovação (Não Fechadas na v1.1)

| Item | Proposta Adotada na Etapa 01 | Status |
| :--- | :--- | :--- |
| Campos de consentimento LGPD em `users/{userId}` | `consentAcceptedAt`, `consentVersion` e `retentionHours` (padrão `96`, faixa `1..96`) | Pendente de aprovação formal |
| Separação `tokenControl` + `authorizedContacts` no RTDB | Isolar controle de autorização de `meta` para que o contato externo nunca leia `ownerId` nem o cliente consiga adulterar tokens/ACLs | Pendente de aprovação formal |
| Política de `retentionUntil` no RTDB | Carimbar `retentionUntil` (até `expiresAt + 96h`) no nó `meta` para facilitar expurgo futuro do histórico | Pendente de aprovação formal |
| `delete` desabilitado em `users`, `sosEvents` e `emergencySessions` | Preservar integridade referencial e trilha de auditoria (SEG10); exclusão definitiva via fluxo administrativo controlado | Pendente de aprovação formal |
| Estratégia para operações privilegiadas sem Blaze | Ver Seção 4 abaixo (serviço confiável externo gratuito com Admin SDK vs. modo acadêmico sem WhatsApp real) | Pendente de definição de arquitetura para a próxima etapa |

---

## 3. Arquitetura de Autenticação Google (Android e Portal Web)

> **Restrição respeitada:** nenhum aplicativo foi registrado no Firebase, nenhum `applicationId` foi inventado e nenhuma credencial/configuração fictícia foi inserida no código de produção.

### 3.1. Fluxo no Aplicativo Android (Kotlin)
- **Dependências futuras (sem `-ktx` descontinuados):**
  - `platform("com.google.firebase:firebase-bom:<versão-atual>")`
  - `com.google.firebase:firebase-auth`
  - `androidx.credentials:credentials` + `androidx.credentials:credentials-play-services-auth`
  - `com.google.android.libraries.identity.googleid:googleid`
- **Fluxo de autenticação:**
  1. Utilizar **Android Credential Manager** (`GetGoogleIdOption`) com o **Web Client ID** (gerado pelo Firebase ao ativar o provedor Google) para obter o `GoogleIdTokenCredential`.
  2. Trocar o `idToken` por uma credencial do Firebase via `GoogleAuthProvider.getCredential(idToken, null)` e autenticar com `Firebase.auth.signInWithCredential(...)`.
  3. Expor estado reativo por abstração de domínio (`AuthRepository` + `StateFlow<AuthSessionState>`) sem acoplar a UI diretamente ao SDK Firebase (v1.1 §0.1.7 e §4.2).
  4. Em builds de desenvolvimento local, conectar ao Auth Emulator (`Firebase.auth.useEmulator("10.0.2.2", 9099)`).

### 3.2. Fluxo no Portal Web (`public/`)
- **Proprietário autenticado:**
  - Utilizar Firebase Web SDK modular (`firebase/app`, `firebase/auth`, `firebase/firestore`, `firebase/database`).
  - Login via `GoogleAuthProvider` + `signInWithPopup` (com fallback para `signInWithRedirect` em navegadores móveis restritivos).
  - Em ambiente local (`location.hostname === "localhost"`), conectar aos emuladores: `connectAuthEmulator(auth, "http://127.0.0.1:9099")`, `connectFirestoreEmulator(db, "127.0.0.1", 8088)` e `connectDatabaseEmulator(rtdb, "127.0.0.1", 9000)`.
- **Contato externo de emergência:**
  - **Não** recebe acesso público sem autenticação.
  - Conecta-se à sessão autorizada via **Custom Auth Token** (emitido a partir do token do link temporário por serviço confiável externo) ou conta **Google** previamente listada em `authorizedContacts/{uid}` pelo serviço confiável.

### 3.3. Integração da Identidade com as Regras de Segurança
- `request.auth.uid` (Firestore) e `auth.uid` (RTDB) são a **única fonte de autoridade** para validar `ownerId`, `users/{userId}`, `devices/{deviceId}` e escrita de amostras GNSS.
- `request.auth.token.email` é confrontado com `users/{userId}.email` para impedir spoofing de e-mail no perfil.
- Claims assinadas (`auth.token.role`, `auth.token.emergencyId`, `auth.token.tokenId`) e `authorizedContacts/{auth.uid}` controlam o acesso somente leitura do contato externo no RTDB.

### 3.4. Configurações Necessárias no Firebase Console (Quando Liberado)
1. **Authentication → Sign-in method:** habilitar o provedor **Google**, configurar nome público do projeto e e-mail de suporte.
2. **Authentication → Settings → Authorized domains:** confirmar `localhost`, `pulseira-sos.web.app` e `pulseira-sos.firebaseapp.com` (sem protocolo e sem porta).
3. **Project Settings → General:**
   - Registrar **App Web** (para obter o objeto `firebaseConfig` público do SDK Web).
   - Registrar **App Android** somente quando o `applicationId` oficial for definido, cadastrando as impressões digitais **SHA-1** e **SHA-256** (debug e release) obrigatórias para o Google Sign-In no Android e baixando `google-services.json` (mantido fora do Git via `.gitignore`).
4. **Cloud Firestore e Realtime Database:** provisionar o Firestore em **`southamerica-east1`** (Standard Edition) e a instância do Realtime Database (verificando a região disponível mais próxima, já que o RTDB possui catálogo de regiões próprio: `us-central1`, `europe-west1`, `asia-southeast1`), sempre em modo fechado (`deny by default`) antes de publicar regras.

---

## 4. Compatibilidade com o Plano Firebase Spark (Decisão: 100% Spark)

Como decisão definitiva do proprietário, **o projeto permanecerá 100% no plano Firebase Spark** (sem migração para Blaze).

### 4.1. O que funciona nativamente no Firebase Spark
| Recurso | Disponível no Spark? | Uso no Pulseira SOS |
| :--- | :---: | :--- |
| Firebase Authentication (Google Sign-In) | **Sim** | Autenticação de proprietários (Android e Web) |
| Cloud Firestore (Standard Edition) | **Sim** (cota gratuita diária) | Perfis, contatos, dispositivos, eventos SOS e sessões |
| Firebase Realtime Database | **Sim** (1 GB / 10 GB mês / 100 conexões) | Coordenadas GNSS temporárias e trilha (até 96h) |
| Firebase Hosting | **Sim** (10 GB / 360 MB dia) | Portal web de monitoramento (`pulseira-sos.web.app`) |
| Firebase Emulator Suite | **Sim** (100% local) | Desenvolvimento e testes automatizados de regras |
| Firebase Admin SDK (em backend externo) | **Sim** | Leitura/escrita privilegiada em Firestore/RTDB e emissão de Custom Tokens contra projeto Spark |

### 4.2. Operações que NÃO podem rodar em Cloud Functions no Spark (e Limitações Reais)

No plano **Spark**, o Firebase **não permite** deploy de **Cloud Functions** nem chamadas HTTP de saída a partir da infraestrutura serverless do Google Cloud. Além disso, conforme `Docs/Pulseira_SOS_Android_v1.1.md` §0.1.6 e §12.1 (SEG04/SEG05), **credenciais da Meta/WhatsApp, emissão/revogação de tokens temporários e validações administrativas não podem ficar no aplicativo Android nem no frontend web**.

| Operação Privilegiada | Viável só com Client SDK no Spark? | Alternativa 100% compatível com Firebase Spark (sem Blaze) |
| :--- | :---: | :--- |
| Criação e encerramento de sessão com validação server-side | Parcial (validado via Security Rules no Spark; sem garantias de orquestração externa) | Serviço backend externo leve (Node.js/Kotlin/Python em servidor acadêmico ou tier gratuito externo) usando **Firebase Admin SDK** |
| Validação de sequência e idempotência | Parcial (`eventId` como Doc ID no Firestore + monotonia nas regras do RTDB) | Garantida de forma atômica adicional no serviço externo se necessário |
| Geração e revogação de tokens temporários (`trackingTokens` / `tokenControl` / Custom Tokens) | **Não** (proibido para clientes pelas regras por segurança) | Emitir/revogar via **Firebase Admin SDK** em serviço backend externo (ou, em escopo puramente acadêmico/local, via serviço local + Emulator Suite) |
| Integração com WhatsApp Cloud API | **Não** (segredos da Meta proibidos no cliente) | `MockAlertGateway` no ambiente acadêmico; se usar WhatsApp real, obrigatoriamente via backend externo com segredos isolados |
| Expurgo automático após 96 horas e operações administrativas (`contacts.isVerified`, `alertState`) | **Não** (Spark não possui Cloud Scheduler / Functions) | Rotina agendada (cron) em serviço backend externo via Admin SDK ou limpeza acionada por utilitário administrativo autenticado |

> **Observação sobre região do Realtime Database:** o Cloud Firestore suporta `southamerica-east1` (São Paulo) nativamente; já o Firebase Realtime Database tradicionalmente oferece instâncias nas regiões `us-central1`, `europe-west1` e `asia-southeast1`. Ao provisionar o RTDB no Console, recomenda-se escolher `us-central1` (menor latência disponível para o Brasil) mantendo o Firestore em `southamerica-east1`.
