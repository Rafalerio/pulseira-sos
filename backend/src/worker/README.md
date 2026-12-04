# Cloudflare Workers — backend Pulseira SOS

Esta branch adiciona a entrada HTTP do Cloudflare Workers e adaptadores REST para manter o contrato de persistência existente com Cloud Firestore e Firebase Realtime Database. O portal estático continua em `public/` e pode ser servido pelo binding `ASSETS`; o portal publicado no Firebase Hosting não precisa ser migrado.

## Serviços

- Cloud Firestore: usuários, contatos, dispositivos, eventos SOS, sessões, tokens, verificações, tarefas de notificação, webhooks e auditoria.
- Realtime Database: `trackingSessions/{emergencyId}`, incluindo localização e estado de acompanhamento.
- Firebase Authentication: validação de ID tokens, consulta de usuário desativado/revogação e emissão de Custom Tokens para o portal.
- Cloudflare Durable Objects: rate limit distribuído para as rotas públicas de acompanhamento.
- Cron Trigger: ciclo de manutenção uma vez por minuto.

## Bindings e variáveis

Configure no Worker `pulseira-sos`:

| Nome | Tipo | Valor |
|---|---|---|
| `FIREBASE_PROJECT_ID` | Variable | ID do projeto Firebase (ex.: `pulseira-sos`) |
| `FIREBASE_DATABASE_URL` | Variable | `https://pulseira-sos-default-rtdb.firebaseio.com` |
| `PORTAL_BASE_URL` | Variable | `https://pulseira-sos.web.app` |
| `CORS_ALLOWED_ORIGIN` | Variable | `https://pulseira-sos.web.app` |
| `FIREBASE_SERVICE_ACCOUNT_JSON_B64` | Secret | JSON da conta de serviço codificado em Base64 |
| `OTP_PEPPER` | Secret | Segredo aleatório forte, com pelo menos 24 caracteres |

O binding `PUBLIC_RATE_LIMITER` é definido em `wrangler.jsonc`; não o crie manualmente.

Adicione também somente os segredos do provedor de notificação que realmente será utilizado. Para e-mail: `ALERT_GATEWAY_MODE=email`, `EMAIL_ENABLED=true`, `EMAIL_PROVIDER=resend` (ou `brevo`), `EMAIL_API_KEY`, `EMAIL_FROM_ADDRESS` e o segredo do webhook correspondente. Para WhatsApp: `ALERT_GATEWAY_MODE=whatsapp`, `WHATSAPP_ENABLED=true`, `WHATSAPP_PHONE_NUMBER_ID`, `WHATSAPP_ACCESS_TOKEN`, `WHATSAPP_APP_SECRET` e `WHATSAPP_WEBHOOK_VERIFY_TOKEN`.

Não coloque JSON de conta de serviço, private key, OTP pepper, tokens de provedor ou segredos de webhook em `vars`, no repositório, no Android ou no portal. Use o tipo **Secret** do Cloudflare.

## Conta de serviço Firebase

Use uma conta de serviço do próprio projeto Firebase/GCP, com permissões necessárias para ler e gravar no Firestore e Realtime Database e assinar Custom Tokens do Firebase Auth. O Worker reutiliza o runtime REST já testado em `backend/src/storage/firebaseRestRuntime.mjs`, usando OAuth 2.0 com a chave privada armazenada como Secret; não depende do pacote Firebase Admin SDK em runtime. A validação de revogação usa o endpoint `accounts:lookup` com OAuth da conta de serviço, portanto não exige a Web API Key do app.

O JSON da conta de serviço pode ser armazenado em Base64 na variável `FIREBASE_SERVICE_ACCOUNT_JSON_B64` (recomendado para evitar problemas com quebras de linha em arquivos `.dev.vars`) ou diretamente em `FIREBASE_SERVICE_ACCOUNT_JSON`. Base64 é apenas codificação, não criptografia: ambos devem ser cadastrados como **Secret**. O `project_id` desse JSON deve ser igual a `FIREBASE_PROJECT_ID`.

## Publicação

O arquivo `wrangler.jsonc` aponta para `backend/src/worker/index.mjs`, mantém `public/` como assets estáticos e direciona `/health` e `/v1/*` ao Worker. O comando de deploy é:

```bash
npx wrangler deploy
```

O Cron Trigger executa a manutenção a cada minuto. Isso substitui o `setInterval(15s)` do servidor Node; a expiração e a limpeza devem ser testadas com essa frequência antes de produção.

## Smoke test

Depois da publicação:

```text
GET https://pulseira-sos.rafael-avalerio001.workers.dev/health
```

A resposta esperada é HTTP 200 com `ok: true`. Antes de responder, o Worker realiza leituras sem escrita no Firestore (`_workerHealth/_read_probe`) e no Realtime Database (`_workerHealth`), então o resultado confirma autenticação e acesso de leitura aos dois serviços. Um HTTP 503 indica falha na inicialização ou na conexão; consulte os logs e confira bindings/secrets. A raiz do domínio continua sendo o portal, não o health check.

## Limitações e validação obrigatória

Esta é uma migração inicial da camada de execução e persistência. Antes de usar em emergência real, executar os testes existentes e testes de integração contra Firebase de homologação para: concorrência/idempotência de SOS; criação e encerramento de sessão; troca de link por Custom Token; atualização de localização; regras de retenção e purge; revogação de token; webhooks assinados; retries/deduplicação de notificações; rate limit e manutenção via Cron.

O Firebase REST adapter mantém a interface do adaptador atual, mas não substitui a necessidade de testes de concorrência e de limites/quota do Firebase. Não migrar o Android para esta URL nem declarar o sistema pronto para uso real antes de todos esses testes passarem.
