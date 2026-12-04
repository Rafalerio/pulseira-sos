# Guia de Instalação e Configuração — Pulseira SOS

Este guia descreve todas as etapas necessárias para configurar o projeto Firebase existente **`pulseira-sos`**, credenciais externas, variáveis de ambiente e artefatos instaláveis em um ambiente real de desenvolvimento ou produção.

> **Importante (Segurança):** Nenhum segredo ou credencial real (`.env`, `keystore.properties`, arquivos `.jks`, `android/app/google-services.json`, `android/local.properties` ou chave JSON de conta de serviço `serviceAccountKey*.json` / `*firebase-adminsdk*.json`) deve ser versionado no Git. Utilize sempre os arquivos `.example` e placeholders abaixo.

---

## 1. Pré-requisitos de Ambiente

- **Node.js 22+** (suporte nativo a `node:sqlite` e `--test`)
- **JDK 21** (usado pelo Android Gradle Plugin / KSP no build Android)
- **Android SDK** (API 35 compilação, SDK mínimo 26)
- **Firebase CLI via `npx`:** utilize sempre `npx -y firebase-tools@latest ...` na raiz do repositório (não exige instalação global prévia)
- **Conta em provedor de e-mail transacional** (**Resend** ou **Brevo**) com domínio remetente verificado

---

## 2. Configuração Completa do Projeto Firebase (`pulseira-sos`)

O arquivo [`.firebaserc`](../.firebaserc) já aponta para o projeto padrão **`pulseira-sos`**. **Não crie um projeto novo.**

### 2.1 Login e seleção do projeto na CLI (execução local pelo responsável)
```powershell
npx -y firebase-tools@latest login
npx -y firebase-tools@latest use pulseira-sos
```

### 2.2 Firebase Authentication (Console Firebase → Build → Authentication)
1. Ative o **Firebase Authentication** no projeto `pulseira-sos`.
2. Na aba **Sign-in method**, habilite **E-mail/Senha** (provedor imediato suportado na tela **Ajustes → Conta do proprietário** do aplicativo Android).
3. *(Opcional — compatível com o app)* Habilite também **Google** caso deseje usar login Google no futuro (o repositório `OwnerAuthRepository` já suporta `signInWithGoogleIdToken` via `GoogleAuthProvider.getCredential`). Para Google Sign-In no Android, cadastre as impressões digitais **SHA-1** e **SHA-256** dos certificados Debug e Release em **Configurações do Projeto → Seus aplicativos → Android**.
4. **NÃO habilite Autenticação Anônima** como mecanismo do proprietário: tanto o backend (`httpRouter.mjs`, `emergencyService.mjs`) quanto `firestore.rules` bloqueiam `sign_in_provider == 'anonymous'` e `sign_in_provider == 'custom'`.
5. Em **Authentication → Settings → Authorized domains**, garanta que `pulseira-sos.web.app`, `pulseira-sos.firebaseapp.com` e eventual domínio personalizado do portal estejam autorizados.

### 2.3 Cloud Firestore (Console Firebase → Build → Firestore Database)
1. Crie o banco **(default)** em modo de produção (região recomendada: `southamerica-east1`).
2. Publique as regras ([`firestore.rules`](../firestore.rules)) e os índices compostos ([`firestore.indexes.json`](../firestore.indexes.json)) — incluindo o índice composto obrigatório `sosEvents (deviceId ASC, deviceSequence DESC)` usado pelo backend:
   ```powershell
   npx -y firebase-tools@latest deploy --only firestore:rules,firestore:indexes --project pulseira-sos
   ```

### 2.4 Firebase Realtime Database (Console Firebase → Build → Realtime Database)
1. Crie a instância do **Realtime Database** (escolha a região mais próxima; atenção: instâncias fora de `us-central1` usam domínio regional `https://<instancia>.<regiao>.firebasedatabase.app`).
2. **Copie a URL exata exibida no topo do Console do Realtime Database** — ela será necessária em `FIREBASE_DATABASE_URL` no backend e em `pulseiraSos.firebase.databaseUrl` no Android (caso não conste no `google-services.json`).
3. Publique as regras ([`database.rules.json`](../database.rules.json)):
   ```powershell
   npx -y firebase-tools@latest deploy --only database --project pulseira-sos
   ```

### 2.5 Conta de Serviço para o Backend Node.js (Firebase Admin SDK)
1. Em **Configurações do Projeto → Contas de serviço → Firebase Admin SDK**, clique em **Gerar nova chave privada**.
2. Salve o arquivo JSON **fora do Git** (ex.: `backend/secrets/firebase-service-account.json` ou diretório protegido do servidor) com permissões restritas de leitura.
3. Nunca utilize credenciais de cliente (`apiKey` Web/Android) no backend e nunca exponha o JSON de conta de serviço no aplicativo Android ou no Portal Web.

---

## 3. Configuração e Execução do Backend Confiável (`backend/`)

1. Na raiz do repositório, instale as dependências Node.js (`firebase-admin` está declarado no [`package.json`](../package.json) da raiz):
   ```powershell
   npm install
   ```
2. Copie o modelo [`backend/.env.example`](../backend/.env.example) para `backend/.env` (ignorado pelo Git) e preencha os valores reais:
   ```env
   NODE_ENV=production
   PORT=8080

   # Firebase Admin (projeto existente pulseira-sos)
   FIREBASE_PROJECT_ID=pulseira-sos
   FIREBASE_DATABASE_URL=<COPIAR_URL_EXATA_DO_CONSOLE_RTDB>
   FIREBASE_SERVICE_ACCOUNT_PATH=./secrets/firebase-service-account.json

   # Portal Web e CORS
   PORTAL_BASE_URL=https://pulseira-sos.web.app
   CORS_ALLOWED_ORIGIN=https://pulseira-sos.web.app

   # Segredo HMAC para OTP (>= 24 caracteres aleatorios)
   OTP_PEPPER=<SEGREDO_ALEATORIO_FORTE_MIN_24_CHARS>

   # Gateway oficial de notificacao automatica por e-mail
   ALERT_GATEWAY_MODE=email
   EMAIL_ENABLED=true
   EMAIL_PROVIDER=resend   # ou brevo
   EMAIL_API_KEY=<CHAVE_API_DO_PROVEDOR>
   EMAIL_FROM_ADDRESS=alertas@seudominio.com.br
   EMAIL_FROM_NAME=Pulseira SOS
   WEBHOOK_MAX_AGE_SECONDS=900

   # Se EMAIL_PROVIDER=resend (Svix nativo): informe o signing secret whsec_... da Resend
   RESEND_WEBHOOK_SECRET=whsec_<SIGNING_SECRET_DA_RESEND>
   RESEND_WEBHOOK_TOLERANCE_SECONDS=300

   # Se EMAIL_PROVIDER=brevo (Bearer, Basic Auth ou header customizado — Brevo não tem HMAC nativo):
   BREVO_WEBHOOK_AUTH_MODE=auto
   BREVO_WEBHOOK_BEARER_TOKEN=<TOKEN_BEARER_BREVO_SE_APLICAVEL>
   BREVO_WEBHOOK_BASIC_USER=
   BREVO_WEBHOOK_BASIC_PASS=
   BREVO_WEBHOOK_HEADER_NAME=
   BREVO_WEBHOOK_HEADER_VALUE=

   # Rate limiting publico/proprietario
   RATE_LIMIT_PUBLIC_MAX_PER_MIN=60
   RATE_LIMIT_OWNER_MAX_PER_MIN=120
   ```
   *(Alternativa em Cloud Run / GCE / servidor gerenciado: omita `FIREBASE_SERVICE_ACCOUNT_PATH` e defina a variável de ambiente `GOOGLE_APPLICATION_CREDENTIALS` apontando para o JSON externo.)*
3. **Configuração do webhook no provedor de e-mail (mecanismo real por provedor):**
   - **Resend (Svix):** aponte o webhook (`email.sent`, `email.delivered`, `email.delivery_delayed`, `email.opened`, `email.bounced`, `email.complained`) para `https://<SEU_BACKEND>/v1/webhooks/email/resend` (ou `/v1/webhooks/email`). A Resend envia automaticamente `svix-id`, `svix-timestamp` e `svix-signature` assinados com `whsec_...`.
   - **Brevo:** aponte o webhook transacional (`request`, `delivered`, `soft_bounce`, `hard_bounce`, `opened`, `blocked`) para `https://<SEU_BACKEND>/v1/webhooks/email/brevo` (ou `/v1/webhooks/email`) configurando na Brevo autenticação via **Bearer Token**, **Basic Auth** na URL ou **cabeçalho customizado** (além de opcionalmente restringir os CIDRs da Brevo no proxy reverso). A Brevo não envia assinatura HMAC nativa.
   - *(Somente se um proxy reverso próprio gerar assinatura adicional para o backend, defina `EMAIL_WEBHOOK_ALLOW_CUSTOM_HMAC=true` e `EMAIL_WEBHOOK_SECRET`.)*
4. Inicie o servidor (em ambiente real / cloud):
   ```powershell
   node backend/src/server.mjs
   ```
   A rota `GET /health` retorna o resumo sanitizado do estado de configuração do backend, Firebase e gateway de e-mail (sem segredos).

---

## 4. Configuração e Publicação do Portal Web (`public/`)

1. No Console Firebase (**Configurações do Projeto → Seus aplicativos**), registre (se ainda não existir) o **Web App** do projeto `pulseira-sos` associado ao Firebase Hosting.
2. Em [`public/firebase-config.js`](../public/firebase-config.js), defina **obrigatoriamente** a URL HTTPS do backend confiável:
   ```js
   window.PULSEIRA_BACKEND_BASE_URL = 'https://api-sos.seu-dominio.edu.br';
   ```
   - **No Firebase Hosting (`pulseira-sos.web.app`):** o portal descobre automaticamente a configuração pública do Web App via `/__/firebase/init.json`, sem necessidade de colar chaves no repositório.
   - **Fora do Firebase Hosting:** obtenha a configuração pública do Web App com:
     ```powershell
     npx -y firebase-tools@latest apps:sdkconfig WEB --project pulseira-sos
     ```
     e preencha `window.PULSEIRA_FIREBASE_CONFIG` apenas no artefato de deploy (incluindo a `databaseURL` exata do Console).
   - **Fallback de snapshot:** caso o SDK Web do Firebase não esteja configurado ou falte `apiKey`, o portal alterna automaticamente para polling autenticado via `POST /v1/public/tracking/snapshot` usando `window.PULSEIRA_BACKEND_BASE_URL`.
3. Publique o portal (e, opcionalmente, todas as regras/índices juntos):
   ```powershell
   npx -y firebase-tools@latest deploy --only hosting --project pulseira-sos
   ```

---

## 5. Configuração e Geração do Aplicativo Android (`android/`)

### 5.1 Registro dos Apps Android no Firebase Console (`pulseira-sos`)
O `android/app/build.gradle.kts` define três variantes:

| Variante | `applicationId` | Usa Firebase real? |
|---|---|---|
| **Release** | `br.edu.pulseirasos.android.dev` *(ou override `-PpulseiraSos.applicationId=...`)* | **Sim** (registrar no Console) |
| **Debug** | `br.edu.pulseirasos.android.dev.debug` | **Sim** (registrar no Console) |
| **Demo** | `br.edu.pulseirasos.android.dev.demo` | **Não** (100% local/offline; tasks `DemoGoogleServices` ficam desabilitadas automaticamente) |

1. No Console Firebase do projeto `pulseira-sos`, registre os aplicativos Android para **`br.edu.pulseirasos.android.dev`** (Release) e **`br.edu.pulseirasos.android.dev.debug`** (Debug).
2. Baixe o `google-services.json` unificado (contendo os dois `package_name`) no Console ou via CLI:
   ```powershell
   npx -y firebase-tools@latest apps:sdkconfig ANDROID <ANDROID_APP_ID> --project pulseira-sos -o android/app/google-services.json
   ```
   O arquivo `android/app/google-services.json` é ignorado pelo `.gitignore` e ativa automaticamente o plugin `com.google.gms.google-services` para `debug` e `release` mantendo `demo` isolado.

### 5.2 Propriedades Locais (`android/local.properties`)
Copie o modelo [`android/local.properties.example`](../android/local.properties.example) (ou acrescente as chaves abaixo ao seu `android/local.properties`, que já é ignorado pelo Git). **Atenção aos nomes exatos `pulseiraSos.*` lidos pelo Gradle:**
```properties
sdk.dir=C:\\Users\\SeuUsuario\\AppData\\Local\\Android\\Sdk
pulseiraSos.backendBaseUrl=https://api-sos.seu-dominio.edu.br
pulseiraSos.webPortalBaseUrl=https://pulseira-sos.web.app
pulseiraSos.firebase.projectId=pulseira-sos
pulseiraSos.firebase.databaseUrl=<COPIAR_URL_EXATA_DO_CONSOLE_RTDB>
# Opcionais (somente se não utilizar android/app/google-services.json):
pulseiraSos.firebase.appId=
pulseiraSos.firebase.apiKey=
# Opcional apenas em debug com Firebase Emulators (ex.: 10.0.2.2):
pulseiraSos.firebase.emulatorHost=
```
*(Também podem ser passadas via `-PpulseiraSos.backendBaseUrl=...` no comando Gradle.)*

### 5.3 Login do Proprietário no App Android
Após instalar o build `debug` ou `release` configurado:
1. Abra o app e vá em **Ajustes → Conta do proprietário**.
2. Entre ou crie uma conta com **E-mail e Senha** (não anônima). O `FirebaseAuth` emitirá automaticamente o Firebase ID Token enviado em `Authorization: Bearer <token>` ao backend confiável e usado nas regras do Firestore/RTDB.

### 5.4 Assinatura e Build do APK Release
Consulte os detalhes em [`Docs/RELEASE_SIGNING_AND_ENV_GUIDE.md`](RELEASE_SIGNING_AND_ENV_GUIDE.md). Resumo:
1. Gere uma keystore JKS com `keytool` fora do Git e configure `android/keystore.properties` (ignorado pelo Git — no Windows use `/` ou `\\` nos caminhos):
   ```properties
   storeFile=C:/caminho/para/pulseira-sos-release.jks
   storePassword=<SENHA_DA_KEYSTORE>
   keyAlias=pulseira-release
   keyPassword=<SENHA_DA_CHAVE>
   ```
   Ou exporte as variáveis `PULSEIRA_SOS_KEYSTORE_FILE`, `PULSEIRA_SOS_KEYSTORE_PASSWORD`, `PULSEIRA_SOS_KEY_ALIAS` e `PULSEIRA_SOS_KEY_PASSWORD`.
2. Gere o APK assinado com JDK 21:
   ```powershell
   $env:JAVA_HOME = "C:\Program Files\Java\jdk-21"
   Set-Location android
   .\gradlew.bat assembleRelease --console=plain
   ```
   O APK assinado será gerado em `android/app/build/outputs/apk/release/app-release.apk`.

---

## 6. Validação Local das Regras Firebase (Opcional — Emulators)

Quando desejar validar `firestore.rules` e `database.rules.json` contra o Firebase Emulator Suite na sua máquina:
```powershell
npm run test:rules
```
*(Este comando executa `npx -y firebase-tools@latest emulators:exec --project demo-pulseira-sos --only auth,firestore,database "npm run test:rules:raw"`.)*

---

## 7. Preparação do Hardware (Externo ao Repositório)

1. Pareie o módulo **Bluetooth Clássico SPP (HC-06)** conectado ao **Arduino Uno R3** nas configurações Bluetooth do smartphone Android antes de abrir o app.
2. No aplicativo Android, acesse **Pulseira → Dispositivos pareados**, selecione a pulseira pareada e garanta permissões de Bluetooth, Notificações e Localização.
3. Faça login em **Ajustes → Conta do proprietário** e cadastre/valide pelo menos um **contato de emergência por e-mail** com autorização e verificação OTP concluídas antes de acionar a pulseira física.
