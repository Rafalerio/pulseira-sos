> [!WARNING] Documento histórico — superado em pontos críticos pela consolidação da Tarefa 10
> Os pontos relativos a BLE GATT, política anterior de retenção de 96 horas e notificações anteriores foram substituídos pela arquitetura final: **Bluetooth Clássico SPP (HC-06)**, **notificações automáticas por e-mail (Resend/Brevo + webhook assinado)**, **retenção fixa de 24 horas (`86.400.000 ms`)** e fallback público `/v1/public/tracking/snapshot`. Consulte [`Docs/DOCUMENTACAO_TECNICA.md`](DOCUMENTACAO_TECNICA.md) e [`Docs/ARQUITETURA_E_CONTRATOS.md`](ARQUITETURA_E_CONTRATOS.md).

# Pulseira SOS — Arquitetura e Fundação do Backend Firebase (Etapa 05.1 — Contrato v1.2)

> **Data de atualização:** 30/11/2026 (Etapa 05.1 — Normalização integral do contrato Firebase para a especificação `v1.2`)  
> **Referência consolidada vigente:** `Docs/Pulseira_SOS_Android_v1.2.md`  
> **Modelo de localização vigente:** A pulseira utiliza **Arduino Uno R3 + módulo BLE externo pendente** e **não** possui GNSS nem transmite `GPS_LOCATION`. Toda coordenada compartilhada pertence exclusivamente ao **smartphone Android associado (`origin = "PHONE"`)**, capturada e enviada apenas após recepção/validação de evento SOS BLE e criação/início da sessão SOS.  
> **Plano Firebase atual:** **Firebase Spark** (sem migração para Blaze, sem Cloud Functions implantadas; operações privilegiadas previstas em serviço externo leve usando Firebase Admin SDK)  
> **Região principal desejada:** `southamerica-east1` (São Paulo)  
> **Política de retenção do histórico de coordenadas:** **FIXA em 96 horas** calculadas exclusivamente como `endedAt + 96 horas` (`345.600.000 ms`) após o encerramento (`CLOSED`) ou expiração (`EXPIRED`, onde `endedAt = expiresAt`). Não é configurável pelo cliente; o link público de acompanhamento é revogado imediatamente no encerramento.

---

## 1. Modelo de Dados Normalizado (v1.2 — Separação Dispositivo vs. Sessão vs. Amostra do Smartphone)

A arquitetura preserva a separação estrita entre:
- **Cloud Firestore:** dados cadastrais, dispositivos, eventos BLE, metadados das sessões SOS e controle privado de tokens (sem coordenadas contínuas);
- **Realtime Database (`/trackingSessions/{emergencyId}`):** distribuição em tempo real da localização do smartphone (`PhoneLocationSample`) e status temporário da sessão;
- **Room (Android local):** persistência offline e fila `outbox`, aplicando a mesma política de 96 horas para cópias locais.
- **Modo `DEMO / MOCK`:** permanece estritamente local no aplicativo Android e **nunca** publica amostras simuladas (`isMock = true` / `provider = "DEMO_MOCK_PHONE"`) no Firebase real.

### 1.1. Cloud Firestore (Dados Persistentes e Metadados)

| Coleção / Caminho | Responsabilidade | Campos Permitidos | Escopo de Acesso |
| :--- | :--- | :--- | :--- |
| `users/{userId}` | Perfil privado do proprietário (sem campo configurável de retenção) | `uid`, `displayName`, `email`, `consentAcceptedAt`, `consentVersion`, `createdAt`, `updatedAt` | Leitura/escrita exclusiva do proprietário (`uid == auth.uid`); sem `delete` |
| `users/{userId}/contacts/{contactId}` | Contatos de emergência cadastrados pelo proprietário | `contactId`, `ownerId`, `name`, `phoneE164`, `isVerified` (`false` no create; imutável para cliente), `notificationOptIn`, `isPrimary`, `createdAt`, `updatedAt` | Leitura/escrita/exclusão exclusiva do proprietário (`userId == auth.uid`) |
| `devices/{deviceId}` | **Pulseira física associada** (sem campos GNSS e sem latitude/longitude) | `deviceId`, `ownerId` (imutável), `displayName`, `associationId`, `firmwareVersion`, `lastKnownBattery` (`0..100`), `lastSeenAt`, `connectionState` (`DISCONNECTED\|CONNECTING\|CONNECTED\|BONDED`), `isPrimary`, `createdAt`, `updatedAt` | Posse única por `deviceId`; leitura/escrita/exclusão exclusiva do `ownerId` |
| `sosEvents/{eventId}` | Acionamento BLE idempotente (`eventId`), sem coordenadas | `eventId`, `ownerId`, `deviceId`, `deviceSequence`, `protocolVersion`, `locationAvailable` (opcional, diagnóstico local sem coordenadas), `triggeredAt`, `receivedAt`, `processingState`, `emergencyId` (exclusivo backend), `lastError`, `createdAt` | Leitura pelo `ownerId`; cliente cria apenas em `TRIGGER_RECEIVED` ou `LOCAL_EVENT_SAVED` sem `emergencyId` para `deviceId` próprio; update cliente restrito a transições locais (`LOCAL_EVENT_SAVED`/`FAILED`); sem `delete` |
| `emergencySessions/{emergencyId}` | **Registro da sessão SOS** (metadados + estado resumido da localização do telefone) | `emergencyId`, `ownerId`, `eventId`, `deviceId`, `contactId`, `sessionState` (`CREATED\|ACTIVE\|SESSION_CREATED\|WAITING_LOCATION\|TRACKING\|DEGRADED\|CLOSING\|CLOSED\|EXPIRED\|FAILED`), `phoneLocationState` (`UNKNOWN\|INACTIVE_OUTSIDE_SOS\|WAITING_PROVIDER\|VALID\|STALE\|UNAVAILABLE\|PERMISSION_DENIED\|PROVIDER_DISABLED`), `alertState`, `lastLocationSequence`, `lastPhoneLocationState`, `startedAt`, `expiresAt` (`<= startedAt + 60m`), `closeRequestedAt`, `endedAt`, `coordinateRetentionUntil` (`=== endedAt + 96h`), `updatedAt` | **Criação bloqueada para clientes (`false`)**; leitura pelo `ownerId`; update cliente restrito (enquanto ativa e não expirada) a `phoneLocationState`/`lastLocationSequence`/`lastPhoneLocationState` ou solicitação `CLOSING` + `closeRequestedAt`; `endedAt`, `coordinateRetentionUntil` e `alertState` exclusivos do backend; sem `delete` |
| `trackingTokens/{tokenHash}` | Hashes SHA-256 dos links temporários (SEG05) | `tokenHash`, `emergencyId`, `ownerId`, `contactId`, `status` (`ACTIVE\|REVOKED\|EXPIRED`), `createdAt`, `expiresAt`, `revokedAt` | **100% bloqueada para clientes (`allow read, write: if false;`)** — exclusiva de backend confiável |

> **Campos obsoletos removidos na Etapa 05.1:** `devices.lastGnssFixState`, `devices.lastGnssSampleReceivedAt`, `sosEvents.gnssFixValid`, `sosEvents.batteryPercentage`, `sosEvents.lastLocationSequence`, `emergencySessions.gnssState`, `emergencySessions.lastGnssSequence`, `emergencySessions.lastGnssFixState` e estado `WAITING_GNSS`.

### 1.2. Realtime Database (`/trackingSessions/{emergencyId}`)

#### Nós do registro da sessão (`/trackingSessions/{emergencyId}/...`)

| Nó | Natureza | Leitura | Escrita |
| :--- | :--- | :--- | :--- |
| `meta` | Metadados de controle da sessão (`ownerId`, `deviceId`, `eventId`, `status`, `startedAt`, `expiresAt`, `closeRequestedAt`, `endedAt`, `coordinateRetentionUntil`) | Exclusiva do `ownerId` | **Criação bloqueada para clientes.** Proprietário pode apenas transitar `ACTIVE -> CLOSING` com `closeRequestedAt === now` enquanto `expiresAt > now` e sem `endedAt`. `CLOSED`, `EXPIRED`, `endedAt` e `coordinateRetentionUntil` (`=== endedAt + 345600000`) são exclusivos do backend |
| `serviceStatus` | Confirmações de serviços confiáveis (`status`, `alertState`, `startedAt`, `expiresAt`) | `ownerId` **ou** contato autorizado enquanto `ACTIVE && !endedAt && expiresAt > now` | **100% bloqueada para clientes (`false`)** |
| `tokenControl` | `activeTokenId` (hash/ID do token ativo) | **Bloqueada (`false`)** | **Bloqueada (`false`)** — exclusivo backend confiável |
| `authorizedContacts` | `{ [contactUid]: true }` | **Bloqueada (`false`)** | **Bloqueada (`false`)** — exclusivo backend confiável |
| `publicStatus` | Estado operacional declarado (`phoneLocationState`, `batteryPercentage` opcional da pulseira, `lastUpdatedAt` monotônico em `[startedAt, min(expiresAt, now + 60s)]`) | `ownerId` **ou** contato autorizado enquanto `ACTIVE && !endedAt && expiresAt > now` | `ownerId` somente enquanto `ACTIVE && !endedAt && expiresAt > now` |

#### Contrato exato da amostra de localização do smartphone (`PhoneLocationSample` em `current` e `samples/{sequence}`)

Os nós `/trackingSessions/{emergencyId}/current` e `/trackingSessions/{emergencyId}/samples/{sequence}` armazenam exclusivamente amostras compatíveis com `PhoneLocationSample` (`SosModels.kt`):

| Campo | Tipo | Obrigatoriedade e Restrições nas Security Rules | Pertence à |
| :--- | :---: | :--- | :---: |
| `latitude` | `number` | Obrigatório; faixa `[-90, 90]` | Amostra |
| `longitude` | `number` | Obrigatório; faixa `[-180, 180]` | Amostra |
| `accuracyMeters` | `number` | Opcional; `> 0` e `<= 50000` | Amostra |
| `capturedAt` | `number` (epoch ms) | Obrigatório; `> 0`, `>= meta/startedAt - 120000`, `<= receivedAt + 60000`, `<= now + 60000`, `<= meta/expiresAt` e `<= meta/endedAt` | Amostra |
| `receivedAt` | `number` (epoch ms) | Obrigatório; `>= meta/startedAt`, `<= now + 60000`, `<= meta/expiresAt` e `<= meta/endedAt` | Amostra |
| `provider` | `string` | Opcional; `1..64` chars; rejeita valores simulados (`'DEMO_MOCK_PHONE'`, `'mock'`, `'demo'`) | Amostra |
| `isMock` | `boolean` | Obrigatório; deve ser exatamente `false` no Firebase real (`isMock = true` é rejeitado) | Amostra |
| `origin` | `string` | Obrigatório; deve ser exatamente `"PHONE"` (localização do smartphone Android) | Amostra |
| `sequence` | `number` (inteiro) | Obrigatório; inteiro `>= 0`, estritamente crescente em `current` e igual à chave `$sequence` em `samples/$sequence` | Amostra |
| `sessionEventId` | `string` | Obrigatório; `1..64` chars; deve coincidir exatamente com `meta/eventId` da sessão | Amostra |

> **Campos que NÃO pertencem à amostra `PhoneLocationSample`:** `ownerId`, `emergencyId`, `deviceId`, `endedAt`, `coordinateRetentionUntil`, `alertState`, `serviceStatus`, `trackingUrl` e `phoneLocationState` pertencem ao **registro da sessão** (`emergencySessions` / `meta` / `serviceStatus` / `publicStatus`). Campos legados da v1.1 (`fixType`, `hdop`, `satellitesUsed`, `capturedAtUtc`, `deviceId` na amostra) foram removidos e são rejeitados pelas regras.

**Regras de leitura e escrita em `current` e `samples`:**
- **Escrita ativa:** permitida apenas ao `ownerId` enquanto `meta/status === 'ACTIVE'`, `!meta/endedAt.exists()` e `meta/expiresAt > now`, com espelhamento estrito e append-only entre `current` e `samples/$sequence`.
- **Leitura do proprietário:** enquanto `(ACTIVE || CLOSING) && expiresAt > now` OU `(CLOSED || EXPIRED)` com `endedAt` numérico, `coordinateRetentionUntil === endedAt + 345600000` e `now < coordinateRetentionUntil`. A ausência ou divergência de `coordinateRetentionUntil` bloqueia imediatamente a leitura (**fail-closed**, zero acesso indefinido).
- **Leitura de contato externo:** permitida **somente** enquanto `ACTIVE && !endedAt && expiresAt > now` (revogação imediata ao entrar em `CLOSING`, `CLOSED`, `EXPIRED` ou `expiresAt <= now`).
- **Expurgo físico pelo cliente após 96h:** `remove()` permitido ao `ownerId` apenas em `current` e `samples` quando `CLOSED`/`EXPIRED`, `coordinateRetentionUntil === endedAt + 345600000` e `coordinateRetentionUntil <= now`.

### 1.3. Dados Locais Android (Room — Fora do Firebase)

Mantidos exclusivamente no dispositivo Android conforme `Docs/Pulseira_SOS_Android_v1.2.md` §10.1: `PairedDeviceEntity`, `EmergencyContactEntity`, `SosEventEntity`, `EmergencySessionEntity` e `PendingOperationEntity`.

---

## 2. Fronteira de Confiança: Cliente Não Confiável vs. Backend Confiável

**Premissa obrigatória:** O aplicativo Android e o portal web executam em dispositivos sob controle do usuário final e devem ser tratados como **clientes não confiáveis**. As Security Rules aplicam defesa de perímetro (autenticação, posse, schema, limites, `origin === 'PHONE'`, `isMock === false`, monotonia e travas), mas **não substituem um backend confiável** para decisões de autoridade.

### 2.1. Operações Permitidas ao Cliente com Segurança no Plano Spark
- Gerenciar o próprio perfil (`users/{uid}`) com `email` coerente com o token e `createdAt`/`updatedAt == request.time`.
- Cadastrar, editar e remover contatos de emergência (`users/{uid}/contacts/{contactId}`) sem jamais conseguir definir `isVerified: true`.
- Associar, atualizar dados físicos da pulseira (bateria, conexão BLE, firmware — sem coordenadas) e desvincular dispositivos próprios (`devices/{deviceId}`) sem transferir `ownerId`.
- Registrar recebimento local de eventos BLE em `sosEvents/{eventId}` (idempotente por `eventId`, vinculado a `deviceId` próprio, restrito aos estados locais `TRIGGER_RECEIVED`, `LOCAL_EVENT_SAVED` e `FAILED`, sem `emergencyId`).
- Consultar as próprias sessões (`emergencySessions/{emergencyId}`), reportar resumo não-privilegiado da localização do telefone (`phoneLocationState`, `lastLocationSequence`, `lastPhoneLocationState`) enquanto ativa e **solicitar encerramento** (`CLOSING` + `closeRequestedAt`), o que trava imediatamente novas coordenadas e acesso de contatos externos.
- Publicar amostras reais do smartphone (`PhoneLocationSample` com `origin = "PHONE"`, `isMock = false` e `sessionEventId == meta/eventId`) com sequência estritamente crescente em `current` + `samples/{sequence}` de uma sessão **previamente criada pelo backend** e ainda `ACTIVE` e não expirada.
- Remover fisicamente `current` e `samples` vencidos (`>= 96h` após `endedAt`) no RTDB.

### 2.2. Operações Exclusivas de Backend Confiável (Admin SDK fora do cliente)

| Operação | (a) Comportamento Esperado | (b) Por que Security Rules Não São Suficientes | (c) Implementação no Backend Confiável (Spark + Admin SDK externo) | (d) Modo Demonstração / Emulador Atual |
| :--- | :--- | :--- | :--- | :--- |
| **1. Criação de sessões SOS** (`emergencySessions` + RTDB `meta`/`serviceStatus`) | Criar sessão única `1:1` para um `eventId` válido, vinculando dispositivo, contato autorizado, `startedAt`/`expiresAt` (`<= 60 min`) e iniciando o fluxo de alerta. | Regras do Firestore não impõem unicidade transversal `eventId -> emergencyId` nem orquestram atomicamente Firestore + RTDB + token + gateway de alerta. | Serviço externo leve autenticado (Firebase Admin SDK) valida o ID Token Google, verifica posse do dispositivo/contato, garante idempotência `eventId -> emergencyId` e grava Firestore + RTDB em conjunto. | Bloqueada para clientes (`allow create: if false`). Nos testes automatizados, simulada via `withSecurityRulesDisabled()`. |
| **2. Transições privilegiadas de estado** (`SESSION_CREATED`, `CREATED`/`ACTIVE`, `EXPIRED`) | Somente o serviço confiável pode declarar `BACKEND_REGISTERED` (`SESSION_CREATED`), `ACTIVE` ou `EXPIRED`. | O cliente poderia pular etapas da máquina de estados ou declarar sessão inexistente (violando v1.2 §7 e §13). | O backend grava `sosEvents.processingState = 'SESSION_CREATED'` + `emergencyId` e controla `sessionState` autoritativo e `serviceStatus`. | Bloqueadas nas regras (`firestore.rules` e `database.rules.json`); simuladas via Admin nos testes. |
| **3. Confirmação de alertas** (`alertState`, `contacts.isVerified`, `serviceStatus`) | Preservar separadamente `ALERT_PENDING`, `ALERT_ACCEPTED`, `ALERT_SENT`, `ALERT_DELIVERED` e `FAILED`, além do opt-in/verificação do contato. | O cliente não recebe webhooks da Meta/WhatsApp e não pode auto-verificar contatos nem forjar confirmações de entrega. | Gateway de alerta no backend (`MockAlertGateway` ou `WhatsAppCloudApiGateway` + webhook assinado) atualiza `alertState` e `serviceStatus` via Admin SDK. | Bloqueadas para clientes (`alertState` e `isVerified` imutáveis; `serviceStatus` `.write: false`). |
| **4. Autorização de contatos externos** (`authorizedContacts` / Custom Claims) | Conceder leitura somente à sessão ativa específica para o contato autorizado, sem expor PII do proprietário nem listar sessões. | Regras não assinam tokens nem validam um segredo de URL contra hash sem expor segredos/hashes ao cliente. | Backend valida `SHA-256(token)` em `trackingTokens/{tokenHash}`, confere sessão ativa e emite Custom Auth Token (ou autoriza UID Google em `authorizedContacts`). | Bloqueada para clientes (`authorizedContacts` `.read/.write: false`). Nos testes, contextos fictícios simulam claims e `authorizedContacts`. |
| **5. Criação, validação e revogação de tokens** (`trackingTokens` + `tokenControl`) | Gerar token aleatório, persistir apenas o hash (SEG05), vincular `activeTokenId` e revogar imediatamente no encerramento. | Clientes não podem gerar segredos nem manipular coleções globais de controle sem risco de sequestro. | Backend gera CSPRNG de 256 bits, salva `SHA-256` em `trackingTokens/{tokenHash}` e `tokenControl/activeTokenId`, e revoga no encerramento/expiração. | 100% bloqueadas para clientes (`false` em Firestore e RTDB). |
| **6. Encerramento definitivo de sessões** (`CLOSED` / `EXPIRED` + `endedAt` + revogação) | Encerrar atomicamente Firestore (`CLOSED`/`EXPIRED`, `endedAt`, `coordinateRetentionUntil`), RTDB (`meta.status`, `serviceStatus.status`) e revogar tokens com retenção fixa de 96h (`endedAt = expiresAt` na expiração). | Cliente não executa operações atômicas multi-banco nem garante cálculo imutável da retenção fixa. | Ao receber solicitação (`CLOSING`) ou atingir `expiresAt`, o backend finaliza Firestore e RTDB, revoga tokens e grava `endedAt` + `coordinateRetentionUntil = endedAt + 96h`. | Cliente pode apenas acionar `CLOSING` (`closeRequestedAt`), já travando coordenadas e contatos; finalização é simulada via Admin nos testes. |
| **7. Publicação validada da localização do smartphone** (`current` + `samples`) | Garantir que apenas amostras reais do smartphone associado (`origin = "PHONE"`, `isMock = false`) sejam publicadas na sessão ativa dentro das janelas de tempo e sequência. | **Limite fundamental das Security Rules:** as regras validam posse, sessão `ACTIVE` e não expirada, `origin === "PHONE"`, `isMock === false`, `sessionEventId === meta/eventId`, faixas geográficas, timestamps e monotonia de `sequence`, mas **não verificam autenticidade de dispositivo comprometido (spoofing de GPS fora de `isMock`)**. | Complementar com Firebase App Check no cliente e verificação de plausibilidade/rate-limit no backend confiável (ou ingestão autenticada via API quando necessário). | Permitida ao `ownerId` no RTDB apenas enquanto `ACTIVE`, `!endedAt` e `expiresAt > now`; `isMock = true` e `origin != "PHONE"` são rejeitados na regra. |

---

## 3. Política Fixa de Retenção de Coordenadas (96 Horas) — Estratégia Compatível com Spark

### 3.1. Escopo Exato (O que Excluir vs. O que Preservar)
- **Regra única e fixa (não configurável pelo cliente):** `coordinateRetentionUntil === endedAt + 96 horas` (`345.600.000 ms`), aplicada igualmente ao encerramento normal (`CLOSED`) e ao encerramento por expiração (`EXPIRED`, onde `endedAt = expiresAt`).
- **Dados sujeitos à exclusão ao atingir 96 horas após `endedAt`:**
  - Realtime Database: `/trackingSessions/{emergencyId}/current`
  - Realtime Database: `/trackingSessions/{emergencyId}/samples`
  - Android local (Room): amostras `SessionLocationSampleEntity` e operações de localização pendentes/encerradas.
- **Dados NÃO afetados automaticamente pela política de 96 horas (política separada):**
  - Dados cadastrais no Firestore: `users/{userId}`, `users/{userId}/contacts/{contactId}`, `devices/{deviceId}`.
  - Logs técnicos e trilha de auditoria: `sosEvents/{eventId}`, `emergencySessions/{emergencyId}` (sem coordenadas contínuas), `trackingTokens/{tokenHash}` (hashes sem PII) e `trackingSessions/{emergencyId}/meta` (sem coordenadas).

### 3.2. Fail-Closed, Revogação Imediata e Estratégia Compatível com Firebase Spark
> **Esclarecimento obrigatório:** **Regras de segurança do Firebase NÃO executam exclusão automática de dados.** Elas apenas permitem ou bloqueiam leitura e escrita no instante da requisição.

1. **Zero acesso indefinido (fail-closed):** ausência de `coordinateRetentionUntil` em sessão `CLOSED`/`EXPIRED`, divergência de `endedAt + 96h`, ou expiração de `expiresAt` em sessão `ACTIVE`/`CLOSING` bloqueia imediatamente a leitura de `current` e `samples`, inclusive para o proprietário.
2. **Revogação imediata de contatos externos:** ao entrar em `CLOSING`, `CLOSED`, `EXPIRED` ou `expiresAt <= now`, contatos externos perdem acesso a `serviceStatus`, `publicStatus`, `current` e `samples` **no mesmo instante**, sem aguardar as 96 horas.
3. **Janela de 96h para o proprietário:** antes de `endedAt + 96h` (ex.: `95h59`), o proprietário ainda consulta `current` e `samples`, enquanto o expurgo físico fica bloqueado; a partir de `now >= endedAt + 96h`, a leitura é bloqueada inclusive para o proprietário e o `remove()` em `current`/`samples` passa a ser permitido.
4. **Expurgo determinístico no plano Spark:** executado pelo serviço externo leve (ou rotina cron autenticada com Firebase Admin SDK) varrendo sessões com `coordinateRetentionUntil <= now`, complementado pela limpeza local do proprietário quando online.

---

## 4. Estratégia de Autorização de Contatos Externos

1. **Custom Auth Token (preferencial na produção):** contato abre o link temporário (`/s/<token>`); o backend externo confiável valida `SHA-256(token)` em `trackingTokens/{tokenHash}`, verifica sessão `ACTIVE` e emite Custom Token com claims `role: "tracking_contact"`, `emergencyId` e `tokenId`. O portal web autentica via `signInWithCustomToken()`.
2. **Conta Google vinculada (complementar):** contato autenticado com Google previamente autorizado pelo backend em `authorizedContacts/{uid}: true` na sessão específica.
3. Em ambos os casos, acesso é somente leitura em `serviceStatus`, `publicStatus`, `current` e `samples`, com revogação instantânea ao sair de `ACTIVE`.

---

## 5. Autenticação Google (Android e Portal Web) e Estratégia Spark

- **Projeto permanece no Firebase Spark:** zero uso de Cloud Functions e zero alteração no plano de faturamento nesta etapa.
- **Nenhuma credencial, chave de service account ou segredo no repositório.**
- **Android / Portal Web (Etapa 05.2+):** integração futura com Firebase Auth (Google no Android com Credential Manager), Firestore e RTDB somente após validação desta normalização de contrato e provisionamento autorizado no console Firebase.
