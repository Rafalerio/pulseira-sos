# Cloudflare Workers — Backend confiável do Pulseira SOS

Esta implantação executa a API confiável em Cloudflare Workers e mantém Firebase Authentication, Cloud Firestore e Realtime Database como serviços de dados. O portal permanece no Firebase Hosting.

## Estado desta implementação

- O Worker usa \`backend/src/worker.mjs\` como entrypoint.
- As rotas atuais são encaminhadas para o roteador existente, sem reimplementar as regras de negócio.
- A persistência usa a API REST do Firestore e do Realtime Database com credenciais de conta de serviço.
- Tokens Firebase ID são validados por assinatura, emissor, audiência, expiração e consulta de estado da conta.
- O Custom Token do portal é assinado no Worker com a chave privada da conta de serviço.
- O limite de requisições públicas de acompanhamento é persistido no Firestore.
- A manutenção de sessões e fila é executada por Cron Trigger a cada minuto.
- O Worker serve os arquivos de \`public/\` como fallback; o portal oficial continua em Firebase Hosting.

**Esta implementação ainda precisa passar por testes de integração no projeto Firebase real antes de ser usada em emergências reais.** Não configure o aplicativo Android para produção nem anuncie o serviço como operacional antes da validação ponta a ponta.

## Configuração do Worker

O arquivo \`wrangler.toml\` está na raiz do repositório. O diretório raiz do projeto na Cloudflare deve continuar sendo \`/\`. O comando de implantação é:

\`\`\`bash
npx wrangler deploy
\`\`\`

Para desenvolvimento local, crie um arquivo \`.dev.vars\` na raiz (não o versione) ou use \`wrangler secret put\` para os segredos.

## Variáveis obrigatórias

Defina no painel do Worker em **Settings → Variables and Secrets**:

| Nome | Tipo | Valor |
| --- | --- | --- |
| \`FIREBASE_PROJECT_ID\` | Texto | ID do projeto Firebase, atualmente \`pulseira-sos\` |
| \`FIREBASE_DATABASE_URL\` | Texto | URL exata do Realtime Database copiada do Firebase Console |
| \`PORTAL_BASE_URL\` | Texto | \`https://pulseira-sos.web.app\` |
| \`CORS_ALLOWED_ORIGIN\` | Texto | \`https://pulseira-sos.web.app\` |
| \`REQUIRE_NON_ANONYMOUS_AUTH\` | Texto | \`true\` |
| \`ALERT_GATEWAY_MODE\` | Texto | \`disabled\` até configurar um provedor real |
| \`EMAIL_ENABLED\` | Texto | \`false\` inicialmente |
| \`WHATSAPP_ENABLED\` | Texto | \`false\` inicialmente |

## Segredos obrigatórios

Crie estes segredos no Worker. Não os coloque no repositório, no Android, no portal ou em mensagens de chat.

| Segredo | Origem |
| --- | --- |
| \`FIREBASE_SERVICE_ACCOUNT_JSON\` | JSON completo de uma conta de serviço do projeto Firebase |
| \`FIREBASE_WEB_API_KEY\` | Web API Key do projeto Firebase |
| \`OTP_PEPPER\` | Segredo aleatório forte com pelo menos 32 bytes |

Exemplo de comando para cada segredo (o comando solicitará o valor no terminal):

\`\`\`bash
npx wrangler secret put FIREBASE_SERVICE_ACCOUNT_JSON
npx wrangler secret put FIREBASE_WEB_API_KEY
npx wrangler secret put OTP_PEPPER
\`\`\`

O valor de \`FIREBASE_SERVICE_ACCOUNT_JSON\` deve ser o JSON integral da conta de serviço, não o caminho de um arquivo local. Nunca faça commit desse JSON.

## Segredos opcionais de provedores

Configure somente quando o canal correspondente estiver habilitado:

- E-mail Resend: \`EMAIL_API_KEY\`, \`EMAIL_FROM_ADDRESS\`, \`RESEND_WEBHOOK_SECRET\`.
- E-mail Brevo: \`EMAIL_API_KEY\`, \`EMAIL_FROM_ADDRESS\` e o mecanismo de autenticação de webhook escolhido (\`BREVO_WEBHOOK_BEARER_TOKEN\`, credenciais Basic ou cabeçalho customizado).
- WhatsApp Cloud API: \`WHATSAPP_PHONE_NUMBER_ID\`, \`WHATSAPP_ACCESS_TOKEN\`, \`WHATSAPP_APP_SECRET\`, \`WHATSAPP_WEBHOOK_VERIFY_TOKEN\`.

Mantenha \`ALERT_GATEWAY_MODE=disabled\`, \`EMAIL_ENABLED=false\` e \`WHATSAPP_ENABLED=false\` até concluir a configuração e os testes do provedor escolhido.

## Permissões da conta de serviço

A conta de serviço precisa ter permissões para ler e gravar os documentos do Firestore e os dados do Realtime Database. Conceda apenas os papéis necessários no projeto; não publique a chave privada. A chave é usada pelo Worker para obter credenciais OAuth e assinar Custom Tokens.

## Rotas de verificação

Após configurar os valores e publicar:

\`\`\`text
GET https://pulseira-sos.rafael-avalerio001.workers.dev/health
\`\`\`

A resposta esperada contém \`ok: true\` e os estados de configuração dos gateways. Isso confirma apenas que o Worker iniciou; não comprova que login, banco, notificações ou localização funcionam.

Teste também, em ambiente controlado:

1. Verificação de um Firebase ID Token válido e rejeição de token expirado/revogado.
2. Cadastro e leitura de dispositivo e contato.
3. Solicitação e confirmação de OTP.
4. Criação idempotente de emergência.
5. Troca do link privado por Custom Token e autenticação do portal.
6. Publicação e leitura de localização em tempo real.
7. Encerramento, revogação do link e expurgo de coordenadas após o prazo de retenção.
8. Webhooks, deduplicação e recuperação da fila de notificações.
9. Limite de requisições públicas e execução do Cron Trigger.

Não use coordenadas ou contatos reais durante os primeiros testes. Use contas e dispositivos de teste e confirme que o encerramento da sessão bloqueia imediatamente o acesso ao acompanhamento.
