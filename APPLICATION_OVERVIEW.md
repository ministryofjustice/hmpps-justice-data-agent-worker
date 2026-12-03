# Justice Data Agent Worker

## Index

- [1. What this application does](#1-what-this-application-does)
- [2. Controller endpoints](#2-controller-endpoints)
  - [2.1. LLM request endpoints](#21-llm-request-endpoints)
  - [2.2. Prompt endpoints](#22-prompt-endpoints)
- [3. AI Gateway integration and client options](#3-ai-gateway-integration-and-client-options)
- [4. End-to-end LLM request flow](#4-end-to-end-llm-request-flow)
  - [4.1. Batching](#41-batching)
  - [4.2. Synchronous runtime walkthrough](#42-synchronous-runtime-walkthrough)
- [5. SQS queue usage](#5-sqs-queue-usage)
  - [5.1. Asynchronous request flow](#51-asynchronous-request-flow)
  - [5.2. Asynchronous runtime walkthrough](#52-asynchronous-runtime-walkthrough)
- [6. Retry mechanisms](#6-retry-mechanisms)
- [7. Database tables](#7-database-tables)
  - [7.1. `prompt`](#71-prompt)
  - [7.2. `prompt_version`](#72-prompt_version)
  - [7.3. `request_history`](#73-request_history)
- [8. Prompt versions](#8-prompt-versions)
- [9. Benefits compared with calling AI directly](#9-benefits-compared-with-calling-ai-directly)
- [10. Setting up a new service from this repository](#10-setting-up-a-new-service-from-this-repository)

## 1. What this application does

The Justice Data Agent Worker turns structured data into an AI-assisted response. It provides a controlled way for applications to send input, select an approved prompt, and receive a result from an LLM without each application needing to manage the AI integration itself.

For example, a service may submit an array of records asking the worker to assess, classify, or summarise them. The worker identifies the requested prompt, checks that the submitted data is in the expected format, passes it to the AI Gateway, and checks the returned response before returning or publishing the result. Prompts can be changed and improved without replacing the application that provides the data.

The worker supports both immediate and queued processing:

- **Immediate processing** returns the AI result in the same API request.
- **Queued processing** accepts the work first, processes it in the background, and delivers the response later through a response queue.

It also keeps a record of each request, including whether it was successful, which prompt version was used, how much data was processed, token usage, timing, and any validation or processing errors. Administrators can create prompts, add new prompt versions, inspect previous versions, or retire prompts through protected APIs.

In practical terms, the application is a shared prompt and LLM processing layer. It centralises input and output checks, batching, model selection, request tracking, and the integration between APIs and SQS queues. This helps downstream services obtain consistent, auditable AI responses while keeping prompt configuration separate from application code.


## 2. Controller endpoints

All application endpoints below are routed at `/v1` and require `ROLE_JUSTICE_DATA_AGENT_REQUESTS`

### 2.1. LLM request endpoints

| Method | Path | Purpose |
|---|---|---|
| `POST` | `/v1/submitrequest` | Process a request synchronously and return the JDA response immediately. |
| `POST` | `/v1/queuerequest` | Validate, record, and publish an asynchronous request to the JDA request SQS queue. Returns `202 Accepted`. |
| `GET` | `/v1/dequeueresponse` | Receive one message from the JDA response SQS queue. The message remains invisible for the configured visibility timeout and is returned with a receipt handle. |
| `POST` | `/v1/dequeueresponse` | Delete a previously dequeued response using its SQS receipt ID. |

A `JdaRequest` contains a correlation UUID, prompt key and optional version, request JSON, and optional input/output JSON pointers used to verify that identifiers in the result correspond to the submitted data.

### 2.2. Prompt endpoints
Prompt endpoints are also routed at `/v1` but require `ROLE_JUSTICE_DATA_AGENT_PROMPTS`.

| Method | Path | Purpose |
|---|---|---|
| `POST` | `/v1/prompts` | Create a prompt and its initial version (version `1`). |
| `PUT` | `/v1/prompts/{key}` | Create a new version of an existing prompt. |
| `GET` | `/v1/prompts` | List prompts and their versions. |
| `GET` | `/v1/prompts/{key}` | Get the latest version of a prompt. |
| `GET` | `/v1/prompts/{key}/versions/{version}` | Get one specific prompt version. |
| `GET` | `/v1/prompts/{key}/versions` | Get a prompt and all of its versions. |
| `DELETE` | `/v1/prompts/{key}` | Soft-delete a prompt by setting `is_deleted=true`. |

Spring health/info endpoints are enabled beneath `/`, including health checks for the application and AI Gateway.

## 3. AI Gateway integration and client options

The AI Gateway is configured with:

- `AI_GATEWAY_BASE_URL` — the gateway host, such as `internal.ai-gateway.justice.gov.uk`.
- `AI_GATEWAY_API_KEY` — the gateway authentication key.
- `hmpps.ai-gateway.model.prefix` — the environment-specific prefix added to a prompt version's model name.

There are two ways to connect to the AI Gateway:

| Implementation | How it is used | Client behaviour |
|---|---|---|
| **OpenAI/Spring AI — production path** | Used by normal synchronous and asynchronous requests | Spring AI builds and sends the `/chat/completions` request and returns usage and response metadata. |
| **WebClient/LiteLLM** | Alternate/direct integration and testing path | The application constructs and sends `POST /chat/completions`, then converts the raw gateway response into the application's response format. |

The `LiteLlmServiceImpl.connect(...)` method receives the already constructed Spring AI prompt and the `useWebClient` flag. It uses the flag to select the HTTP client:

- `false` sends the prompt through `OpenAiClient` and the Spring AI `ChatClient`. This is the production path used by normal synchronous and asynchronous worker processing.
- `true` converts the prompt into a `ChatCompletionRequest` and sends it through `LiteLlmWebClient`, which posts directly to the gateway.

Both clients use the same configured gateway base URL and API key and build the model name as `<model-prefix>-<prompt model>`. They call the same gateway chat-completion endpoint, but differ in how the HTTP request is constructed and how the response is represented after it reaches the worker. The WebClient implementation is an alternate integration/testing path, not a separate provider or gateway.

The chat prompt is assembled from the selected prompt version:

- The system message is `prompt_version.prompt_template`, which defines the model's task and output instructions.
- The user message contains the submitted JSON request or, for batching, one JSON batch.
- A call is sent to the gateway's `/chat/completions` endpoint.

Temperature controls sampling randomness. The production Spring AI path sets it to `0.00`, favouring the highest-probability next token and therefore producing more repeatable output for the same prompt. This is useful for structured, predictable analysis. Higher values increase variety and creative deviation, but make the result less consistent and less suitable for deterministic JSON processing. The Spring AI path also disables gateway chat storage.

The gateway health indicator calls `/health` and returns model status data. It reports the application health component as down when a gateway endpoint is unhealthy and its model matches a distinct model name stored in `prompt_version`; otherwise, it reports the gateway integration as healthy.

## 4. End-to-end LLM request flow

1. Resolve the requested prompt by key and, if supplied, exact version. Otherwise use the latest version.
2. Create or update `request_history` with correlation ID, prompt version, status, and timing.
3. Validate the input JSON against the request contract.
4. Convert the stored prompt template and input JSON into system/user messages.
5. Resolve the model name by prepending the configured AI Gateway model prefix.
6. Call the AI Gateway using either Spring AI/OpenAI or WebClient.
7. Remove JSON code fences and line breaks from returned content.
8. Validate the response against the response contract, if present.
9. Extract prompt, completion, and total token usage where available.
10. Return or queue the generated result and update request history.

For synchronous calls, the response is returned in `JdaResponse` immediately. For asynchronous calls, a batched or single result is published to the response queue.

### 4.2. Synchronous runtime walkthrough

1. The client sends `POST /v1/submitrequest` with a JWT and `JdaRequest`.
2. Security verifies authentication and the `JUSTICE_DATA_AGENT_REQUESTS` role.
3. The worker resolves the prompt key and exact or latest prompt version from PostgreSQL.
4. It creates or updates a `request_history` record and begins processing.
5. Input is checked against `requestContract`, then converted into system and user messages.
6. The production Spring AI/OpenAI client calls the AI Gateway.
7. The output is cleaned and checked against `responseContract` when configured.
8. Token usage, item counts, timing, status, and identifiers are recorded.
9. The completed `JdaResponse` is returned immediately.

### 4.1. Batching

Batching is an asynchronous-processing feature configured on a prompt version:

- `batch_size` is the maximum number of array elements included in each LLM call.
- `batch_array_name` is stored with the prompt version as the name of the batch/array context. The current batch processor does not use this field to reconstruct the request; it creates each batch as a `JdaRequest` containing the chunked JSON data plus the original correlation and prompt details.
- If `batch_size` is greater than zero and `requestData` is a JSON array, `JdaBatchProcesserImpl` splits the array into sequential chunks using the requested size.
- If `batch_size` is null or zero, batching is disabled and the complete request is sent in one call.
- If `batch_size` is configured but the input is not a JSON array, processing stops with `JdaValidationException`; synchronous and asynchronous input may therefore need to satisfy the selected prompt's `requestContract` before batching is considered.

For an asynchronous request with 23 input items and `batch_size=10`, the worker creates three batches: 10 items, 10 items, and 3 items. It sends each batch to the LLM in order, obtains and validates each batch response separately, and merges array results into one response array. Token usage is accumulated across all batches, and `total_input_items` and `total_output_items` record the overall input and combined output counts.

If a batch call fails or an individual response fails JSON Schema validation, the worker stops processing the remaining batches for that request and records the request as failed. Batching is designed to reduce the amount of data sent to the model in a single call and to support providers or prompts with practical input limits.

Batching is applied in `processAsynchronousJdaRequest`. The synchronous `POST /v1/submitrequest` path does not call `JdaBatchProcesserImpl` and sends the complete input in a single LLM request, regardless of `batchSize`. A caller should not assume that a prompt's batch setting affects synchronous processing.

## 5. SQS queue usage

Two named queues are used:

- **JDA request queue** — contains `JdaRequest` messages waiting for worker processing.
- **JDA response queue** — contains the resulting `JdaResponse` messages.

Both queues have configured dead-letter queues (DLQs): `HMPPS_JDA_REQUEST_DLQ_NAME` for request messages and `HMPPS_JDA_RESPONSE_DLQ_NAME` for response messages.

The DLQs are failure paths for messages that cannot be delivered or successfully processed:

- If publishing a request or response to its normal queue fails, `JdaMessagePublisher` attempts to publish the original payload directly to the corresponding DLQ.
- If the SQS infrastructure repeatedly receives a request but cannot complete it, the request queue's configured redrive policy moves it to the request DLQ after the configured receive threshold.
- DLQ messages are preserved for diagnosis rather than retried automatically by application code. Operators can inspect the payload and correlation ID, investigate the root cause, fix or redeploy the worker if needed, and determine whether a message should be replayed or discarded.

The exact receive/redrive threshold is AWS queue infrastructure configuration, rather than a retry setting implemented in this Kotlin application.

### 5.1. Asynchronous request flow

1. `POST /v1/queuerequest` resolves and validates the prompt/input.
2. The service creates a `QUEUED` request-history record and adds its UUID as `requestId` to the message.
3. `JdaMessagePublisher` sends the request to the request queue.
4. `JdaMessageListenerImpl`, listening to `jdarequestqueues`, receives the message and calls `processAsynchronousJdaRequest`.
5. The worker loads the existing history record, processes/batches it, and publishes the `JdaResponse` to the response queue.

The response queue supports the dequeue pattern: `GET` receives one message for up to `hmpps.sqs.message.visibility.timeout` seconds (300 seconds in the default configuration), and `POST` explicitly deletes it with the receipt handle.

SQS publisher failures send the original request or response directly to its configured DLQ when possible. Queue/dequeue/delete failures are reported through `SqsQueueException`.

### 5.2. Asynchronous runtime walkthrough

1. The client calls `POST /v1/queuerequest`; the prompt and input are resolved and validated.
2. The service creates a `QUEUED` request-history record and adds its UUID to the request message.
3. `JdaMessagePublisher` publishes the request to the JDA request queue.
4. `JdaMessageListenerImpl` receives it and loads the existing history record.
5. The worker marks the record `PROCESSING` and splits array input according to `batchSize` where configured.
6. Each batch uses the prompt, gateway call, output validation, and identifier checks described in section 4.
7. Batch results are combined and the history record is updated with final status, tokens, item counts, and timing.
8. `JdaResponse` is published to the JDA response queue.
9. The caller retrieves one response using `GET /v1/dequeueresponse` and deletes it using the returned receipt handle.

## 6. Retry mechanisms

The codebase does not implement an application-level retry loop or backoff for LLM calls. An exception while connecting to or parsing an LLM response is caught, recorded as failed in `request_history`, and returned or published as an error response.

Retry behavior for SQS is provided through SQS/Worker configuration rather than explicit application retry code:

- A received request becomes invisible while being processed; if processing fails without acknowledgement, the Spring SQS listener may receive it again after the visibility timeout.
- Queue infrastructure may transfer unprocessable messages to the configured DLQ after its receive/redrive policy threshold.
- Publisher failures are handled by attempting to write the message to the corresponding DLQ.
- Responses are not deleted until the caller sends the dequeue receipt handle, so an unconfirmed response remains unavailable only for the visibility timeout and can be received again.

LLM calls have no equivalent configured retry/backoff in the examined application code. Their timeout is currently a WebClient timeout-related block; blocking timeouts and gateway failures become processing failures.

## 7. Database tables

PostgreSQL schema is managed with Flyway under `src/main/resources/db/migration/default` (and a `dev` copy).

### 7.1. `prompt`

Stores the logical prompt key and audit data:

- `id` UUID, primary key
- `prompt_key` varchar, unique
- `description`
- `is_deleted`
- `created_by`
- `created_date`

### 7.2. `prompt_version`

Stores immutable prompt configurations and is one-to-many with `prompt`:

- `id` UUID, primary key
- `prompt_id` foreign key to `prompt.id`
- `version` integer
- `llm_model`
- `prompt_template`
- `request_contract` JSONB
- `response_contract` JSONB, optional
- `batch_size`
- `batch_array_name`
- `created_by`, `created_date`
- `last_modified_by`, `last_modified_at`

### 7.3. `request_history`

Tracks each synchronous or asynchronous execution:

- `id` UUID, primary key
- `synchronous_request`
- `correlation_id`
- `prompt_version_id`
- `queued_at`, `received_at`, `completed_at`
- `status`: `QUEUED`, `PROCESSING`, `SUCCEEDED`, `FAILED`, or `REJECTED`
- `error_message`, `error_at`
- `prompt_tokens`, `completion_tokens`, `total_tokens`
- `total_input_items`, `total_output_items`

There are no foreign-key constraints from `request_history` to `prompt_version` in the migrations.

## 8. Prompt versions

A prompt is created with version `1`. Updating a prompt creates the next sequential version (`latest version + 1`); existing versions are not overwritten.

Each version contains:

- The model name used for gateway calls.
- A prompt template used as the system message.
- Batch size and batch array name.
- JSON Schema for input request validation.
- Optional JSON Schema for output validation.
- Creation/modification audit fields.

If a request supplies a prompt version, the service resolves exactly that version. If no version is supplied, it resolves the highest-numbered version for the prompt key. `GET` endpoints expose the latest version, all versions, or an exact key/version pair.

Prompt deletion is soft deletion: the prompt is marked deleted and is then excluded by normal repository lookups.

## 9. Benefits of using this application compared with calling AI directly


- **Centralised prompt management:** prompts and versions are stored and audited, allowing prompt changes without redeploying every consumer.
- **Input and output validation:** JSON Schemas reject malformed requests and unusable model output before or after generation.
- **Consistent processing:** batching, model-prefix resolution, response cleanup, and identifier checks are shared across services.
- **Synchronous or queued operation:** callers can receive immediate results or process work asynchronously through SQS.
- **Audit and observability:** request history records correlation IDs, status, timing, token usage, item counts, and errors.
- **Gateway abstraction:** consumers use stable JDA APIs instead of managing Spring AI/OpenAI details and gateway credentials themselves.
- **Failure handling:** queue DLQs, SQS visibility handling, and structured error responses provide an operational safety net.
- **Controlled model access:** the service applies a fixed temperature and organisation-approved gateway configuration.

Direct gateway calls may remain simpler for one-off or experimental use. This application is most valuable when multiple services need consistent prompts, validation, batching, tracking, and asynchronous processing.

## 10. Setting up a new service from this repository

A cloned copy can be used as a starting point for a new HMPPS service, but cloning alone does not create the application infrastructure. The repository name, Kubernetes namespace, image, ingress, database, queues, secrets, service account, and deployment configuration must be updated in both this repository and the infrastructure/Terraform repository.

The [JDA CSIP Private Beta Prototype documentation](https://dsdmoj.atlassian.net/wiki/spaces/JDA/pages/6187091594/JDA+CSIP+Private+Beta+Prototype) provides the project-specific context for the JDA prototype.

### 10.1. Application changes

1. Update the Helm release, ingress hostname, and service account names.
2. Replace environment-specific hosts and profiles in `helm_deploy/values-*.yaml` and `src/main/resources/application-*.yml`.

### 10.2. Terraform infrastructure

Provision the required resources in the target Cloud Platform namespace and environment:

- A Kubernetes namespace or environment-specific namespace configuration.
- An RDS PostgreSQL instance and database credentials/endpoint secret.
- A JDA request SQS queue and request DLQ.
- A JDA response SQS queue and response DLQ.
- Redrive policies linking each normal queue to its DLQ and a receive threshold for failed processing.
- IRSA/IAM permissions for publishing, receiving, deleting, and inspecting the relevant queues and DLQs.
- Kubernetes secrets exposing queue names and DLQ names using the Helm keys expected by this application.
- AI Gateway credentials: `AI_GATEWAY_BASE_URL`, `AI_GATEWAY_API_KEY`, and, if retained, `LLM_MODEL`.
- Application Insights telemetry configuration when required.

Terraform output names must match the Kubernetes secrets and Helm mappings. For example, queue Terraform outputs become secret values, which Helm exposes as `HMPPS_JDA_REQUEST_QUEUE_NAME`, `HMPPS_JDA_REQUEST_DLQ_NAME`, `HMPPS_JDA_RESPONSE_QUEUE_NAME`, and `HMPPS_JDA_RESPONSE_DLQ_NAME`.

### 10.3. Helm configuration

Update the Helm values after Terraform creates the namespace resources:

- Set `SPRING_PROFILES_ACTIVE` and `HMPPS_AUTH_URL` for each environment.
- Map RDS keys through `rds-postgresql-instance-output`.
- Map request and response queue keys through their namespace-secret entries.
- Map AI Gateway and Application Insights credentials through namespace secrets.
- Add or remove environment-specific read-replica, database restore, alert, and allowlist settings as required.
