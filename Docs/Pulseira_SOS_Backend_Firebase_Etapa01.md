# Pulseira SOS — Arquitetura e Fundação do Backend Firebase (Etapa 01.1)

> **Data de atualização:** 24/11/2026 (Nota de compatibilidade v1.2 na Etapa 03; regras e política fixa de 96h preservadas)  
> **Referência consolidada vigente:** `Docs/Pulseira_SOS_Android_v1.2.md` (substitui decisões conflitantes da v1.1: a pulseira usa **Arduino Uno R3 sem GPS/GNSS**, não existe `GPS_LOCATION` no BLE, e as coordenadas publicadas durante uma sessão SOS ativa têm origem exclusiva no **smartphone Android associado — `PHONE`**).  
> **Plano Firebase atual:** **Firebase Spark** (sem migração para Blaze, sem Cloud Functions implantadas)  
> **Região principal desejada:** `southamerica-east1` (São Paulo)  
> **Política de retenção do histórico de coordenadas:** **FIXA em 96 horas** calculadas exclusivamente como `endedAt + 96 horas` após o encerramento (`CLOSED`) ou expiração (`EXPIRED`, onde `endedAt = expiresAt`). Não é configurável pelo cliente e aplica-se exclusivamente a coordenadas; dados cadastrais e logs técnicos seguem política separada.

---

## 1. Modelo de Dados (Aprovado / Proposto)

A modelagem preserva a separação estrita entre dados cadastrais/auditoria (**Cloud Firestore**), telemetria geográfica temporária (**Realtime Database**) e resiliência/outbox offline (**Room** no Android), sem duplicar amostras GNSS entre Firestore e RTDB.

### 1.1. Cloud Firestore (Dados Persistentes e Metadados)

| Coleção / Caminho | Status | Campos Principais | Escopo de Acesso |
| :--- | :---: | :--- | :--- |
| `users/{userId}` | Proposto | `uid`, `displayName`, `email`, `consentAcceptedAt`, `consentVersion`, `createdAt`, `updatedAt` (retenção de coordenadas **fixa** em 96h, sem campo configurável pelo cliente) | Leitura/escrita exclusiva do proprietário (`uid == auth.uid`); sem `delete` |
| `users/{userId}/contacts/{contactId}` | Alinhado v1.1 §10.1 | `contactId`, `ownerId`, `name`, `phoneE164`, `isVerified` (`false` no create; imutável para cliente), `notificationOptIn`, `isPrimary`, `createdAt`, `updatedAt` | Leitura/escrita/exclusão exclusiva do proprietário (`userId == auth.uid`) |
| `devices/{deviceId}` | Alinhado v1.1 §10.1 | `deviceId`, `ownerId` (imutável), `displayName`, `associationId`, `firmwareVersion`, `lastKnownBattery`, `lastGnssFixState`, `lastGnssSampleReceivedAt`, `lastSeenAt`, `connectionState`, `isPrimary`, `createdAt`, `updatedAt` (**sem lat/lng**) | Posse única por `deviceId`; leitura/escrita/exclusão exclusiva do `ownerId` |
| `sosEvents/{eventId}` | Alinhado v1.1 §3.5 / §10.1 | `eventId` (chave de idempotência), `ownerId`, `deviceId`, `deviceSequence`, `protocolVersion`, `batteryPercentage`, `gnssFixValid`, `lastLocationSequence`, `triggeredAt`, `receivedAt`, `processingState`, `emergencyId` (exclusivo backend), `lastError`, `createdAt` | Leitura pelo `ownerId`; cliente cria apenas em `TRIGGER_RECEIVED` ou `LOCAL_EVENT_SAVED` sem `emergencyId`; update cliente restrito a transições locais (`LOCAL_EVENT_SAVED`/`FAILED`); sem `delete` |
| `emergencySessions/{emergencyId}` | Alinhado v1.1 §7.1 / §9.3 / §10.1 | `emergencyId`, `ownerId`, `eventId`, `deviceId`, `contactId`, `sessionState`, `gnssState`, `alertState`, `lastGnssSequence`, `lastGnssFixState`, `startedAt`, `expiresAt` (`<= startedAt + 60m`), `closeRequestedAt`, `endedAt`, `updatedAt` | **Criação bloqueada para clientes (`false`)**; leitura pelo `ownerId`; update cliente restrito (enquanto ativa e não expirada) a telemetria GNSS ou solicitação `CLOSING` + `closeRequestedAt`; sem `delete` |
| `trackingTokens/{tokenHash}` | Alinhado v1.1 SEG05 | `tokenHash` (SHA-256 hex), `emergencyId`, `ownerId`, `contactId`, `status` (`ACTIVE\|REVOKED\|EXPIRED`), `createdAt`, `expiresAt`, `revokedAt` | **100% bloqueada para clientes (`allow read, write: if false;`)** — exclusiva de backend confiável |

### 1.2. Realtime Database (Telemetria e Coordenadas Temporárias — `/trackingSessions/{emergencyId}`)

| Nó | Natureza | Leitura | Escrita |
| :--- | :--- | :--- | :--- |
| `meta` | Metadados de controle (`ownerId`, `deviceId`, `status`, `startedAt`, `expiresAt`, `closeRequestedAt`, `endedAt`, `coordinateRetentionUntil`) | Exclusiva do `ownerId` | **Criação bloqueada para clientes.** Proprietário pode apenas transitar `ACTIVE -> CLOSING` com `closeRequestedAt === now` enquanto `expiresAt > now`. `CLOSED`, `EXPIRED`, `endedAt` e `coordinateRetentionUntil` (`=== endedAt + 345600000`) são exclusivos do backend |
| `serviceStatus` | Confirmações emitidas por serviços confiáveis (`status`, `alertState`, `startedAt`, `expiresAt`) | `ownerId` **ou** contato autorizado enquanto `ACTIVE && expiresAt > now` | **100% bloqueada para clientes (`false`)** — evita que o proprietário adultere confirmações de alerta/serviço |
| `tokenControl` | `activeTokenId` (hash/ID do token ativo) | **Bloqueada (`false`)** | **Bloqueada (`false`)** — exclusivo backend confiável |
| `authorizedContacts` | `{ [contactUid]: true }` | **Bloqueada (`false`)** | **Bloqueada (`false`)** — exclusivo backend confiável |
| `publicStatus` | Telemetria não-privilegiada declarada pelo dispositivo (`gnssState`, `batteryPercentage`, `lastUpdatedAt` não-regressivo e limitado a `[startedAt, now + 60s]`) | `ownerId` **ou** contato autorizado enquanto `ACTIVE && expiresAt > now` | `ownerId` somente enquanto `ACTIVE && expiresAt > now` |
| `current` | Última amostra GNSS válida (`deviceId === meta/deviceId`, `latitude [-90..90]`, `longitude [-180..180]`, `fixType` em `2D\|3D\|DGPS\|RTK`, `receivedAt` em `[startedAt, now + 60s]`, `capturedAtUtc <= now + 60s`, `sequence` estritamente crescente) | **Proprietário:** somente se (`ACTIVE`\|`CLOSING` e `expiresAt > now`) OU (`CLOSED`\|`EXPIRED` com `endedAt` numérico, `coordinateRetentionUntil === endedAt + 96h` e `now < coordinateRetentionUntil`). **Ausência de `coordinateRetentionUntil` bloqueia leitura (zero acesso indefinido).** **Contato externo:** somente enquanto `ACTIVE && expiresAt > now` (revogação imediata em `CLOSING`/`CLOSED`/`EXPIRED`) | `ownerId` somente enquanto `ACTIVE && expiresAt > now`; exclusão (`remove`) permitida ao `ownerId` **somente** após `CLOSED`/`EXPIRED`, com `coordinateRetentionUntil === endedAt + 96h` e `coordinateRetentionUntil <= now` |
| `samples/{sequence}` | Trilha temporária append-only (retenção fixa de 96h após `endedAt`); chave `=== sequence`, exige consistência exata com `current` no momento da gravação | Igual a `current` (bloqueada se faltar `coordinateRetentionUntil` ou após `96h`) | Append-only (`!data.exists()`) pelo `ownerId` enquanto `ACTIVE && expiresAt > now`; exclusão do nó `samples` permitida ao `ownerId` **somente** após `CLOSED`/`EXPIRED`, com `coordinateRetentionUntil === endedAt + 96h` e `coordinateRetentionUntil <= now` |

### 1.3. Dados Locais Android (Room — Fora do Firebase)

Mantidos exclusivamente no dispositivo Android conforme `Docs/Pulseira_SOS_Android_v1.1.md` §10.1: `PairedDeviceEntity`, `EmergencyContactEntity`, `SosEventEntity`, `EmergencySessionEntity` e `PendingOperationEntity`.

---

## 2. Fronteira de Confiança: Cliente Não Confiável vs. Backend Confiável

**Premissa obrigatória:** O aplicativo Android e o portal web executam em dispositivos sob controle do usuário final e devem ser tratados como **clientes não confiáveis**. As Security Rules aplicam defesa de perímetro (autenticação, posse, schema, limites, monotonia e travas), mas **não substituem um backend confiável** para decisões de autoridade.

### 2.1. Operações Permitidas ao Cliente com Segurança no Plano Spark
- Gerenciar o próprio perfil (`users/{uid}`) com `email` coerente com o token e `createdAt`/`updatedAt == request.time`.
- Cadastrar, editar e remover contatos de emergência (`users/{uid}/contacts/{contactId}`) sem jamais conseguir definir `isVerified: true`.
- Associar, atualizar telemetria básica e desvincular dispositivos próprios (`devices/{deviceId}`) sem transferir `ownerId`.
- Registrar recebimento local de eventos BLE em `sosEvents/{eventId}` (idempotente por `eventId`, vinculado a `deviceId` próprio, restrito aos estados locais `TRIGGER_RECEIVED`, `LOCAL_EVENT_SAVED` e `FAILED`, sem `emergencyId`).
- Consultar as próprias sessões (`emergencySessions/{emergencyId}`), atualizar telemetria GNSS não-privilegiada enquanto ativa e **solicitar encerramento** (`CLOSING` + `closeRequestedAt`), o que trava imediatamente novas coordenadas e acesso de contatos externos.
- Publicar amostras GNSS válidas e monotônicas em `current` + `samples/{sequence}` de uma sessão **previamente criada pelo backend** e ainda `ACTIVE` e não expirada.
- Remover fisicamente `current` e `samples` vencidos (> 96h após encerramento) no RTDB.

### 2.2. Operações Exclusivas de Backend Confiável

Para cada operação crítica abaixo, documenta-se: **(a) comportamento esperado**, **(b) por que as regras não são suficientes**, **(c) implementação futura no backend confiável** e **(d) comportamento temporário no modo de demonstração/emulador**.

| Operação | (a) Comportamento Esperado | (b) Por que Security Rules Não São Suficientes | (c) Implementação Futura no Backend Confiável | (d) Modo Demonstração / Emulador Atual |
| :--- | :--- | :--- | :--- | :--- |
| **1. Criação de sessões SOS** (`emergencySessions` + RTDB `meta`/`serviceStatus`) | Criar sessão única `1:1` para um `eventId` válido, vinculando dispositivo, contato autorizado, `startedAt`/`expiresAt` (<= 60 min) e iniciando o fluxo de alerta. | Regras do Firestore não conseguem impor unicidade transversal entre um `eventId` e um `{emergencyId}` arbitrário sem risco de fraude/duplicação, nem orquestrar atômicamente Firestore + RTDB + token + gateway de alerta. | Endpoint autenticado (Admin SDK) valida o ID Token Google, verifica posse do dispositivo/contato, garante idempotência `eventId -> emergencyId` em transação e grava Firestore + RTDB juntos. | Bloqueada para clientes (`allow create: if false`). Nos testes automatizados, simulada via `withSecurityRulesDisabled()` (Admin). No portal web atual (`public/`), apenas dados simulados em memória. |
| **2. Transições privilegiadas de estado** (`SESSION_CREATED`, `CREATED`/`ACTIVE`, `EXPIRED`) | Somente o serviço que criou ou expirou a sessão pode declarar `BACKEND_REGISTERED` (`SESSION_CREATED`), `ACTIVE` ou `EXPIRED`. | O cliente poderia pular etapas da máquina de estados ou declarar que o backend registrou um SOS inexistente (violando v1.1 §13.1). | O backend grava `sosEvents.processingState = 'SESSION_CREATED'` + `emergencyId` e controla `sessionState` autoritativo em Firestore e `serviceStatus` no RTDB. | Bloqueadas nas regras (`firestore.rules` e `database.rules.json`); simuladas via privilégio administrativo nos testes. |
| **3. Confirmação de alertas** (`alertState`, `contacts.isVerified`, `serviceStatus`) | Preservar separadamente `ALERT_PENDING`, `ALERT_ACCEPTED`, `ALERT_SENT`, `ALERT_DELIVERED` e `FAILED` com base no retorno real do provedor/gateway, além de verificar opt-in do contato. | O cliente não recebe webhooks da Meta/WhatsApp e não pode ser fonte de verdade sobre entrega de mensagens nem auto-verificar contatos. | Gateway de alerta no backend (`MockAlertGateway` acadêmico ou `WhatsAppCloudApiGateway` + webhook assinado da Meta) atualiza `alertState` e `serviceStatus` via Admin SDK. | Bloqueadas para clientes (`alertState` e `isVerified` imutáveis; `serviceStatus` `.write: false`). |
| **4. Autorização de contatos externos** (`authorizedContacts` / Custom Claims) | Conceder leitura somente à sessão ativa específica para o contato autorizado, sem expor PII do proprietário nem permitir listagem de sessões. | Regras não podem emitir tokens assinados nem validar um token secreto enviado por URL contra um hash armazenado sem expor o hash ou o segredo ao cliente. | Backend valida token da URL (`SHA-256` contra `trackingTokens/{tokenHash}`), verifica sessão ativa e emite Custom Auth Token (ou autoriza UID Google em `authorizedContacts/{uid}`). | Bloqueada para clientes (`authorizedContacts` `.read/.write: false`). Nos testes, contextos fictícios simulam claims confiáveis e `authorizedContacts` preenchido pelo backend. |
| **5. Criação, validação e revogação de tokens** (`trackingTokens` + `tokenControl`) | Gerar token criptograficamente aleatório, persistir apenas o hash (SEG05), vincular `activeTokenId` e revogar imediatamente no encerramento. | Clientes não podem gerar segredos de autorização nem ter permissão de revogar/substituir tokens diretamente em coleções globais sem risco de sequestro ou spoofing. | Backend gera CSPRNG de 256 bits, salva `SHA-256` em `trackingTokens/{tokenHash}` e `tokenControl/activeTokenId`, e revoga ambos no encerramento/expiração. | 100% bloqueadas para clientes (`false` em Firestore e RTDB). |
| **6. Encerramento definitivo de sessões** (`CLOSED` / `EXPIRED` + `endedAt` + revogação) | Encerrar atomicamente Firestore (`CLOSED`/`EXPIRED`, `endedAt`), RTDB (`meta.status`, `serviceStatus.status`), revogar `trackingTokens` e `tokenControl`, e gravar `coordinateRetentionUntil = endedAt + 345600000` (96h fixas; em `EXPIRED`, `endedAt = expiresAt`). | O cliente não consegue executar operações atômicas entre Firestore, RTDB e revogação de tokens privilegiados, nem garantir cálculo imutável da retenção fixa. | Ao receber solicitação do proprietário (ou observar `CLOSING`/`expiresAt <= now`), o backend finaliza ambos os bancos, revoga tokens e grava `endedAt` + `coordinateRetentionUntil = endedAt + 96h`. | Cliente pode apenas acionar `CLOSING` (`closeRequestedAt`), que já trava imediatamente novas coordenadas e leitura de contatos; finalização `CLOSED`/`EXPIRED` é simulada via Admin nos testes. |
| **7. Publicação de coordenadas com origem validada** (`current` + `samples`) | Garantir que latitude/longitude tenham sido realmente geradas pelo módulo GNSS da pulseira Arduino associada à sessão ativa. | **Limite fundamental das Security Rules:** as regras validam autenticação do dono, `deviceId === meta/deviceId`, faixas geográficas, `fixType`, timestamps e monotonia de `sequence`, mas **não conseguem provar criptograficamente que o dado veio do hardware Arduino** se o aparelho Android do proprietário estiver comprometido. | Validação de assinatura/MAC emitida pelo firmware da pulseira (chave provisionada no hardware + backend) ou validação adicional de plausibilidade (velocidade/teletransporte) no backend antes de gravar no RTDB. | Permitida ao proprietário autenticado no RTDB **somente** enquanto a sessão criada pelo backend estiver `ACTIVE` e não expirada, com trava estrita de faixa, `fixType`, timestamps e sincronia `current`/`samples`. |

---

## 3. Política Fixa de Retenção de Coordenadas (96 Horas) — Estratégia Compatível com Spark

### 3.1. Escopo Exato (O que Excluir vs. O que Preservar)
- **Regra única e fixa (não configurável pelo cliente):** `coordinateRetentionUntil === endedAt + 96 horas` (`345.600.000 ms`), aplicada igualmente ao encerramento normal (`CLOSED`) e ao encerramento por expiração (`EXPIRED`, onde `endedAt = expiresAt`).
- **Dados sujeitos à exclusão ao atingir 96 horas após `endedAt`:**
  - Realtime Database: `/trackingSessions/{emergencyId}/current`
  - Realtime Database: `/trackingSessions/{emergencyId}/samples`
  - Android local (Room): amostras GNSS pendentes/cache de sincronização após envio ou encerramento.
- **Dados NÃO afetados automaticamente pela política de 96 horas (política separada):**
  - Dados cadastrais no Firestore: `users/{userId}`, `users/{userId}/contacts/{contactId}`, `devices/{deviceId}`.
  - Logs técnicos e trilha de auditoria: `sosEvents/{eventId}`, `emergencySessions/{emergencyId}` (sem coordenadas), `trackingTokens/{tokenHash}` (hashes sem PII) e `trackingSessions/{emergencyId}/meta` (sem coordenadas).

### 3.2. Fail-Closed, Revogação Imediata e Estratégia Compatível com Firebase Spark
> **Esclarecimento obrigatório:** **Regras de segurança do Firebase NÃO executam exclusão automática de dados.** Elas apenas permitem ou bloqueiam operações de leitura e escrita no momento em que uma requisição ocorre.

1. **Zero acesso indefinido (fail-closed):** se `coordinateRetentionUntil` estiver ausente em sessão `CLOSED`/`EXPIRED`, se divergir de `endedAt + 96h`, ou se uma sessão `ACTIVE`/`CLOSING` ultrapassar `expiresAt` (`expiresAt <= now`), as regras do RTDB **bloqueiam imediatamente a leitura** de `current` e `samples` inclusive para o proprietário.
2. **Revogação imediata de contatos externos:** ao entrar em `CLOSING`, `CLOSED`, `EXPIRED` ou `expiresAt <= now`, contatos externos perdem acesso a `serviceStatus`, `publicStatus`, `current` e `samples` **no mesmo instante**, sem aguardar as 96 horas.
3. **Expiração lógica imediata via Security Rules (96h):** antes de `endedAt + 96h` (ex.: `95h59`), o proprietário ainda lê seu histórico encerrado e o expurgo físico permanece bloqueado; a partir de `now >= endedAt + 96h`, as regras bloqueiam a leitura de `current` e `samples` inclusive para o proprietário.
4. **Expurgo físico pelo cliente proprietário após 96h (100% Spark):** as regras do RTDB permitem que o proprietário autenticado execute `remove()` exclusivamente em `current` e `samples` **somente quando `status` for `CLOSED` ou `EXPIRED`, `coordinateRetentionUntil === endedAt + 96h` E `coordinateRetentionUntil <= now`**.
5. **Expurgo físico determinístico sem Blaze (garantia quando o celular ficar offline > 96h):** um job agendado externo gratuito (ex.: GitHub Actions cron diário/horário ou serviço backend externo leve usando **Firebase Admin SDK** conectado ao projeto Spark) varre sessões encerradas com `coordinateRetentionUntil <= now` e remove exclusivamente `current` e `samples`.
6. **Caminho alternativo caso o projeto migre no futuro para Blaze:** Cloud Function agendada (Cloud Scheduler) executando a mesma limpeza automática no próprio ecossistema GCP/Firebase.

---

## 4. Estratégia de Autorização de Contatos Externos

### 4.1. Diferença entre os Três Modelos de Autorização

| Modelo | Como Funciona | Vantagens | Limitações / Riscos |
| :--- | :--- | :--- | :--- |
| **1. Contato com conta Google própria** | O contato faz login com sua conta Google no Firebase Auth; seu `uid` é autorizado pelo backend em `authorizedContacts/{uid}: true` naquela sessão. | Identidade forte e auditável; 100% suportado pelo Firebase Auth no Spark; revogação instantânea removendo `uid` ou encerrando a sessão. | Exige que o contato possua conta Google e faça login no momento da emergência (maior atrito em situação crítica) e exige que o proprietário/backend conheça ou vincule previamente a conta Google do contato. |
| **2. Contato autorizado por sessão (link temporário + token)** | O contato recebe um link temporário (ex.: `https://pulseira-sos.web.app/s/<token>`) gerado por sessão, com validade máxima e revogável (v1.1 SEG05). | Menor atrito para o contato em emergência; aderente ao fluxo descrito na v1.1 §1.1 e §9.3. | **Não pode** acessar o RTDB sem autenticação (acesso público irrestrito é proibido). Exige uma etapa de troca do token por sessão autenticada no backend confiável. |
| **3. Contato autenticado por Custom Claims (Custom Auth Token)** | O contato abre o link temporário; um backend confiável valida `SHA-256(token)` em `trackingTokens/{tokenHash}`, verifica sessão ativa e emite um **Firebase Custom Auth Token** assinado com claims (`role: "tracking_contact"`, `emergencyId`, `tokenId`). O portal web chama `signInWithCustomToken()`. | Combina baixo atrito do link temporário com segurança forte nas regras do RTDB (sem acesso público, escopo travado à sessão e revogação instantânea via `tokenControl/activeTokenId` ou `status != ACTIVE`). | **O aplicativo Android e o portal web NUNCA podem emitir Custom Claims/Custom Tokens** — a assinatura exige chave privada de conta de serviço (Firebase Admin SDK) em backend confiável. |

### 4.2. Estratégia Temporária (Testes / Emulador) vs. Estratégia Definitiva (Produção)
- **Testes automatizados e emulador (atual):** utiliza exclusivamente usuários e claims fictícios (`contact-google-test` via `authorizedContacts` e `contact-token-session-1` via `authenticatedContext(uid, { role, emergencyId, tokenId })`), com dados iniciais gravados via `withSecurityRulesDisabled()`, validando ambas as rotas de autorização sem expor tokens nem coordenadas publicamente.
- **Produção definitiva:**
  - **Preferencial (alinhada à v1.1):** link temporário trocado em backend confiável (Admin SDK) por **Custom Auth Token** com claims `role: "tracking_contact"`, `emergencyId` e `tokenId`, mantendo `trackingTokens/{tokenHash}` e `tokenControl/activeTokenId` inacessíveis a clientes.
  - **Complementar (opcional):** suporte a contatos com conta Google vinculada previamente pelo backend em `authorizedContacts/{uid}`, caso o proprietário opte por exigir login Google de um contato recorrente.
  - Em **ambos** os casos, a leitura no portal web ocorre exclusivamente sobre `serviceStatus`, `publicStatus`, `current` e `samples` (nunca `meta`, nunca Firestore), e é revogada instantaneamente quando a sessão entra em `CLOSING`, `CLOSED`, `EXPIRED` ou atinge `expiresAt <= now`.

---

## 5. Autenticação Google (Android e Portal Web)

> Nenhum aplicativo foi registrado no Firebase, nenhum `applicationId` foi inventado e nenhuma credencial foi adicionada ao repositório.

- **Android (Kotlin):** Firebase Android BoM + `firebase-auth` (sem `-ktx`) + **Android Credential Manager** (`GetGoogleIdOption` → `GoogleIdTokenCredential` → `GoogleAuthProvider.getCredential` → `Firebase.auth.signInWithCredential`). Em desenvolvimento local: `Firebase.auth.useEmulator("10.0.2.2", 9099)`.
- **Portal Web (`public/`):** Firebase Web SDK modular (`GoogleAuthProvider` + `signInWithPopup`/`signInWithRedirect` para proprietário; `signInWithCustomToken` para contato externo). Em desenvolvimento local: `connectAuthEmulator(auth, "http://127.0.0.1:9099")`, `connectFirestoreEmulator(db, "127.0.0.1", 8088)` e `connectDatabaseEmulator(rtdb, "127.0.0.1", 9000)`.
- **Console Firebase (pendente de execução futura):** ativar provedor Google, conferir domínios autorizados (`localhost`, `pulseira-sos.web.app`, `pulseira-sos.firebaseapp.com`), provisionar Firestore Standard em `southamerica-east1` e RTDB (ex.: `us-central1`) em modo fechado, e registrar Apps Web/Android (com SHA-1/SHA-256) apenas quando o `applicationId` oficial for definido.

---

## 6. Limitações do Plano Spark e Pendências para Eventual Migração Futura ao Blaze

Embora a decisão atual do proprietário seja **permanecer 100% no plano Firebase Spark**, é tecnicamente obrigatório distinguir o que o Spark suporta nativamente do que exige um **backend confiável** (seja via **servidor externo gratuito com Firebase Admin SDK** operando contra o projeto Spark, seja via **eventual migração futura para Blaze**):

### 6.1. Limitações Reais do Plano Spark (sem servidor externo)
1. **Ausência de Cloud Functions e Cloud Scheduler:** impede executar lógica confiável server-side dentro do Firebase.
2. **Operações bloqueadas sem backend confiável:** criação validada de `emergencySessions` e RTDB `meta`/`serviceStatus`, emissão/validação/revogação de `trackingTokens` e Custom Auth Tokens, `contacts.isVerified`, atualização confiável de `alertState`, integração real com **WhatsApp Cloud API** (segredos da Meta proibidos no cliente — v1.1 §0.1.6) e expurgo determinístico garantido de 96h quando o celular ficar offline.
3. **Região do RTDB:** Firestore suporta `southamerica-east1`; RTDB utiliza catálogo próprio de regiões (ex.: `us-central1`).

### 6.2. Caminhos Possíveis para a Versão Completa
- **Opção A — 100% Firebase Spark + Backend Externo Confiável (Admin SDK):** manter o projeto Firebase no plano Spark (custo zero no Firebase) e executar as operações privilegiadas (criação/encerramento de sessão, emissão/revogação de tokens + Custom Tokens, `MockAlertGateway`/WhatsApp Cloud API e cron de limpeza de 96h) em um serviço backend externo leve (servidor acadêmico, container local ou plataforma gratuita externa) autenticado via Firebase Admin SDK.
- **Opção B — Migração Futura Controlada para Blaze (caso decidida posteriormente):**
  1. Configurar **Alertas de Orçamento (Budget Alerts)** no Google Cloud Billing antes da mudança de plano.
  2. Habilitar APIs necessárias (`cloudfunctions.googleapis.com`, `run.googleapis.com`, `cloudbuild.googleapis.com`, `artifactregistry.googleapis.com`, `cloudscheduler.googleapis.com`, `secretmanager.googleapis.com`).
  3. Criar `functions/` (Cloud Functions v2 em `southamerica-east1`) migrando as 7 operações privilegiadas da Seção 2.2, armazenando segredos da Meta no Secret Manager e configurando política de limpeza de imagens no Artifact Registry para evitar custos residuais.
