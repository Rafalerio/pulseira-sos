# Guia de Instalação e Configuração — Pulseira SOS

Este guia descreve todas as etapas necessárias para configurar credenciais externas, variáveis de ambiente e gerar artefatos instaláveis em um ambiente real de desenvolvimento ou produção.

> **Importante:** Nenhum arquivo de segredo (`.env`, `keystore.properties`, arquivos `.jks` ou `serviceAccountKey.json`) deve ser commitado no Git. Utilize sempre os arquivos de exemplo e placeholders abaixo.

---

## 1. Pré-requisitos de Ambiente

- **Node.js 22+** (obrigatório para suporte nativo a `node:sqlite` e `--test`)
- **JDK 21** (usado pelo Android Gradle Plugin / KSP no build Android)
- **Android SDK** (API 35 compilação, SDK mínimo 26)
- **Firebase CLI** (`firebase-tools`) para deploy de Hosting e Security Rules
- **Conta em provedor de e-mail transacional** (**Resend** ou **Brevo**) com domínio remetente verificado

---

## 2. Configuração do Projeto Firebase

1. No Console Firebase, garanta **Authentication** (provedor Google ou E-mail/Senha — contas anônimas são rejeitadas pela arquitetura), **Cloud Firestore** e **Realtime Database** ativos (região recomendada: `southamerica-east1`).
2. Publique as regras de segurança na raiz do repositório:
   ```powershell
   firebase deploy --only firestore:rules,database
   ```
3. Gere uma chave de conta de serviço (Firebase Admin SDK) no Console Firebase e salve fora do controle de versão (ex.: `backend/secrets/firebase-service-account.json`).

---

## 3. Configuração e Execução do Backend Confiável (`backend/`)

1. Instale as dependências:
   ```powershell
   Set-Location backend
   npm install
   ```
2. Copie o modelo [`backend/.env.example`](../backend/.env.example) para `backend/.env` e preencha os valores reais:
   ```env
   NODE_ENV=production
   PORT=8080

   # Firebase Admin
   FIREBASE_PROJECT_ID=seu-projeto-firebase
   FIREBASE_DATABASE_URL=https://seu-projeto-firebase-default-rtdb.firebaseio.com
   FIREBASE_SERVICE_ACCOUNT_PATH=./secrets/firebase-service-account.json

   # Portal Web e CORS
   PORTAL_BASE_URL=https://seu-portal.web.app
   CORS_ALLOWED_ORIGIN=https://seu-portal.web.app

   # Segredo HMAC para OTP (>= 24 caracteres aleatorios)
   OTP_PEPPER=SUBSTITUIR_POR_SEGREDO_ALEATORIO_FORTE_MIN_24_CHARS

   # Gateway oficial de notificacao automatica por e-mail
   ALERT_GATEWAY_MODE=email
   EMAIL_ENABLED=true
   EMAIL_PROVIDER=resend   # ou brevo
   EMAIL_API_KEY=SUBSTITUIR_PELA_CHAVE_API_DO_PROVEDOR
   EMAIL_FROM_ADDRESS=alertas@seudominio.com.br
   EMAIL_FROM_NAME=Pulseira SOS
   EMAIL_WEBHOOK_SECRET=SUBSTITUIR_POR_SEGREDO_HMAC_DO_WEBHOOK

   # Rate limiting publico/proprietario
   RATE_LIMIT_PUBLIC_MAX_PER_MIN=60
   RATE_LIMIT_OWNER_MAX_PER_MIN=120
   ```
3. **Configuração do webhook no provedor de e-mail:**
   - Aponte o webhook de eventos (`email.sent`, `email.delivered`, `email.opened`, `email.bounced`, `email.failed`, `email.complained`) para `https://<SEU_BACKEND>/v1/webhooks/email`.
   - Envie a assinatura HMAC-SHA256 do payload bruto no cabeçalho `X-Email-Signature-256: sha256=<hex>`.
4. Inicie o servidor (em ambiente de execução real / cloud):
   ```powershell
   node src/server.mjs
   ```
   A rota `GET /health` retorna o resumo sanitizado do estado de configuração do backend e gateway de e-mail.

---

## 4. Configuração e Publicação do Portal Web (`public/`)

1. Edite `public/firebase-config.js` definindo o endereço HTTPS do backend confiável (e opcionalmente o objeto `window.PULSEIRA_FIREBASE_CONFIG` caso não utilize o `/__/firebase/init.json` automático do Firebase Hosting):
   ```js
   window.PULSEIRA_BACKEND_BASE_URL = 'https://api.seudominio.com.br';
   // Opcional fora do Firebase Hosting:
   // window.PULSEIRA_FIREBASE_CONFIG = { ... };
   ```
   > Mesmo sem `PULSEIRA_FIREBASE_CONFIG`, o portal opera via polling seguro em `POST /v1/public/tracking/snapshot` utilizando o backend configurado em `PULSEIRA_BACKEND_BASE_URL`.
2. Publique o diretório `public/` no Firebase Hosting:
   ```powershell
   firebase deploy --only hosting
   ```

---

## 5. Configuração e Geração do Aplicativo Android (`android/`)

### 5.1 URLs de Backend, Portal e Firebase no Build Android
Configure em `android/local.properties` (ou propriedades Gradle `-P`):
```properties
sdk.dir=C:\\Users\\SeuUsuario\\AppData\\Local\\Android\\Sdk
PULSEIRA_BACKEND_BASE_URL=https://api.seudominio.com.br
PULSEIRA_WEB_PORTAL_BASE_URL=https://seu-portal.web.app
PULSEIRA_FIREBASE_DATABASE_URL=https://seu-projeto-firebase-default-rtdb.firebaseio.com
PULSEIRA_FIREBASE_PROJECT_ID=seu-projeto-firebase
PULSEIRA_FIREBASE_APP_ID=1:000000000000:android:0000000000000000
PULSEIRA_FIREBASE_API_KEY=SUBSTITUIR_PELA_API_KEY_ANDROID
```
*(Para integração completa com Firebase Auth nativo no Android, inclua também `android/app/google-services.json` obtido no Console Firebase — este arquivo também é ignorado pelo `.gitignore` quando mantido local).*

### 5.2 Assinatura e Build do APK Release
Consulte os detalhes em [`Docs/RELEASE_SIGNING_AND_ENV_GUIDE.md`](RELEASE_SIGNING_AND_ENV_GUIDE.md). Resumo:
1. Gere uma keystore JKS com `keytool` fora do Git (ou aponte em `android/keystore.properties` ignorado pelo Git — em arquivos `.properties` no Windows, use barras normais `/` ou barras duplas `\\`, pois `\` simples é caractere de escape):
   ```properties
   storeFile=C:/caminho/para/pulseira-sos-release.jks
   storePassword=SUBSTITUIR
   keyAlias=pulseira-release
   keyPassword=SUBSTITUIR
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

## 6. Preparação do Hardware (Externo ao Repositório)

1. Pareie o módulo **Bluetooth Clássico SPP (HC-06)** conectado ao **Arduino Uno R3** nas configurações Bluetooth do smartphone Android antes de abrir o app.
2. No aplicativo Android, acesse **Pulseira → Dispositivos pareados**, selecione a pulseira pareada e garanta permissões de Bluetooth, Notificações e Localização.
3. Cadastre e valide pelo menos um **contato de emergência por e-mail** com autorização e verificação OTP concluídas antes de acionar a pulseira física.
