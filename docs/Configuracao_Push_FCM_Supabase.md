# Configuração do Push Instantâneo (FCM HTTP v1 + Supabase Edge Function)

A Edge Function [`supabase/functions/notify-new-task/index.ts`](../supabase/functions/notify-new-task/index.ts) dispara notificações push instantâneas via **FCM HTTP v1 API** usando um projeto Supabase gratuito (sem plano Blaze no Firebase).

## 1. Gerar a Service Account no Firebase (plano Spark)

1. Acesse o **Firebase Console** → **Configurações do projeto** → **Contas de serviço**.
2. Clique em **Gerar nova chave privada** e salve o arquivo JSON localmente (**não commite esse arquivo no Git**).

## 2. Configurar os secrets no Supabase

Instale a CLI do Supabase e faça login no projeto:

```bash
supabase login
supabase link --project-ref <SEU_PROJECT_REF>
```

Configure a Service Account como secret (opção recomendada com o JSON completo):

```bash
supabase secrets set FIREBASE_SERVICE_ACCOUNT_JSON="$(cat caminho/para/service-account.json)"
```

*(Alternativa em variáveis separadas: `FIREBASE_PROJECT_ID`, `FIREBASE_CLIENT_EMAIL` e `FIREBASE_PRIVATE_KEY`.)*

## 3. Deploy da Edge Function

Faça o deploy com `--no-verify-jwt`, pois o gateway do Supabase espera JWT assinado pelo Supabase Auth, enquanto esta função valida diretamente o **Firebase Auth ID Token** do usuário e confirma sua participação em `houses/{houseId}/members/{uid}` no Firestore:

```bash
supabase functions deploy notify-new-task --no-verify-jwt
```

O endpoint ficará disponível em:

```text
https://<SEU_PROJECT_REF>.supabase.co/functions/v1/notify-new-task
```

### Contrato da requisição

- **Header:** `Authorization: Bearer <firebase_id_token>`
- **Body JSON:**
  ```json
  {
    "houseId": "id_da_casa",
    "taskTitle": "Lavar a louça",
    "assignmentId": "id_opcional"
  }
  ```
- **Respostas:** `200` (`{ "messageId": "..." }`), `400` (payload inválido), `401` (token Firebase inválido/ausente), `403` (usuário não pertence à casa), `502` (erro na API do FCM/Firestore).

## 4. Configurar a URL no app Android (`local.properties` + `BuildConfig`)

Adicione a URL da função ao arquivo **`local.properties`** (já ignorado pelo `.gitignore`, nunca commitar):

```properties
SUAVEZ_NOTIFY_URL=https://<SEU_PROJECT_REF>.supabase.co/functions/v1/notify-new-task
```

Para expor ao app Android em `app/build.gradle.kts`, habilite `buildConfig = true` em `buildFeatures` e leia a propriedade de `local.properties` para `buildConfigField("String", "NOTIFY_NEW_TASK_URL", ...)`.

## 5. Executar os testes da Edge Function

Os testes unitários das funções puras de validação, claims JWT e payload FCM rodam diretamente com Node 24+ (ou Deno):

```bash
node --test supabase/functions/notify-new-task/core.test.ts
```
