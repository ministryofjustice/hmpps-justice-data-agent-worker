package uk.gov.justice.digital.hmpps.justicedataagentworker.service

import com.fasterxml.uuid.Generators
import com.microsoft.applicationinsights.TelemetryClient
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.mockito.Mockito.times
import org.mockito.kotlin.any
import tools.jackson.databind.ObjectMapper
import uk.gov.justice.digital.hmpps.justicedataagentworker.dto.response.JdaResponse
import uk.gov.justice.digital.hmpps.justicedataagentworker.dto.response.PromptResponse
import uk.gov.justice.digital.hmpps.justicedataagentworker.dto.response.PromptVersionResponse
import uk.gov.justice.digital.hmpps.justicedataagentworker.model.RequestHistory
import uk.gov.justice.digital.hmpps.justicedataagentworker.model.Status
import uk.gov.justice.digital.hmpps.justicedataagentworker.service.event.JdaMessagePublisher
import uk.gov.justice.digital.hmpps.justicedataagentworker.service.integration.LiteLlmService
import uk.gov.justice.digital.hmpps.justicedataagentworker.service.integration.LlmResponseData
import uk.gov.justice.digital.hmpps.justicedataagentworker.utility.DataGenerator
import uk.gov.justice.digital.hmpps.justicedataagentworker.validator.JsonPointerProcessor
import uk.gov.justice.digital.hmpps.justicedataagentworker.validator.JsonSchemaValidator
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.*

class JdaWorkerServiceImplTest {
  private lateinit var jdaWorkerService: JdaWorkerService
  private lateinit var promptService: PromptService
  private lateinit var messagePublisher: JdaMessagePublisher
  private lateinit var objectMapper: ObjectMapper
  private lateinit var requestHistoryService: RequestHistoryService
  private lateinit var liteLlmService: LiteLlmService
  private lateinit var telemetryService: TelemetryService
  private lateinit var jdaResponse: JdaResponse
  private lateinit var sqs: RequestHistory
  private val key = "test-key"
  private val version = 1
  private val createdBy = "test-user"
  private val createdDate = LocalDateTime.now(ZoneOffset.UTC)

  @BeforeEach
  fun setup() {
    objectMapper = ObjectMapper()
    promptService = Mockito.mock(PromptService::class.java)
    messagePublisher = Mockito.mock(JdaMessagePublisher::class.java)
    requestHistoryService = Mockito.mock(RequestHistoryService::class.java)
    liteLlmService = Mockito.mock(LiteLlmService::class.java)
    telemetryService = TelemetryService(TelemetryClient()) // Mockito.mock(TelemetryService::class.java)
    // chatClientResponse = buildChatClientResponse()
    jdaWorkerService = JdaWorkerServiceImpl(
      jsonSchemaValidator = JsonSchemaValidator(),
      liteLlmService = liteLlmService,
      promptService = promptService,
      requestHistoryService = requestHistoryService,
      objectMapper = objectMapper,
      jdaMessagePublisher = messagePublisher,
      jdaBatchProcesser = JdaBatchProcesserImpl(objectMapper),
      jsonPointerProcessor = JsonPointerProcessor(objectMapper),
      telemetryService = telemetryService,
      visibilityTimeOut = 20,
      requestQueueName = "sqs_request_queue",
      responseQueueName = "sqs_response_queue",
    )
  }

  @Test
  fun analyzeData() {
  }

  @Test
  suspend fun processSynchronousJdaRequest() {
    val promptVersionResponse = buildPromptVersionResponse()
    Mockito.`when`(promptService.getPromptsByKeyAndVersion(key, version)).thenReturn(promptVersionResponse)
    Mockito.`when`(liteLlmService.getLlmResponse(any(), any(), any(), any())).thenReturn(buildLlmResponseData())
    Mockito.`when`(requestHistoryService.getRequestHistoryById(any())).thenReturn(buildRequestHistory())
    jdaResponse = jdaWorkerService.processSynchronousJdaRequest(
      DataGenerator.buildJdaRequest(UUID.randomUUID(), key, version = version.toLong(), null, null),
    )
    assertNotNull(jdaResponse)
  }

  @Test
  suspend fun processAsynchronousJdaRequest() {
    val promptVersionResponse = buildPromptVersionResponse()
    Mockito.`when`(promptService.getPromptsByKeyAndVersion(key, version)).thenReturn(promptVersionResponse)
    Mockito.`when`(liteLlmService.getLlmResponse(any(), any(), any(), any())).thenReturn(buildLlmResponseData())
    Mockito.`when`(requestHistoryService.getRequestHistoryById(any())).thenReturn(buildRequestHistory())
    jdaWorkerService.processAsynchronousJdaRequest(
      DataGenerator.buildJdaRequest(UUID.randomUUID(), key, version = version.toLong(), null, null),
    )
    Mockito.verify(messagePublisher, times(1)).publishJdaResponse(any())
  }

  @Test
  suspend fun submitAsynchronousJdaRequestToQueue() {
    val jdaRequest = DataGenerator.buildJdaRequest(UUID.randomUUID(), key, version = version.toLong(), null, null)
    val promptVersionResponse = buildPromptVersionResponse()
    Mockito.`when`(promptService.getPromptsByKeyAndVersion(key, version)).thenReturn(promptVersionResponse)
    Mockito.`when`(liteLlmService.getLlmResponse(any(), any(), any(), any())).thenReturn(buildLlmResponseData())
    Mockito.`when`(requestHistoryService.getRequestHistoryById(any())).thenReturn(buildRequestHistory())
    jdaWorkerService.submitAsynchronousJdaRequestToQueue(
      jdaRequest,
    )
    Mockito.verify(messagePublisher, times(1)).publishJdaRequest(jdaRequest)
  }

  private fun buildPromptVersionResponse(): PromptResponse = PromptResponse(
    id = UUID.randomUUID(),
    promptKey = key,
    description = "test",
    isDeleted = false,
    createdBy = createdBy,
    createdDate = createdDate,
    PromptVersionResponse(
      id = UUID.randomUUID(),
      version = version,
      llmModel = "test-model",
      promptTemplate = "test-template",
      batchSize = 1,
      batchArrayName = "test-batch-array-name",
      requestContract = DataGenerator.jsonRequestSchema,
      responseContract = DataGenerator.jsonResponseSchema,
      createdBy = createdBy,
      createdDate = createdDate,
    ),
  )

  private fun buildRequestHistory(): RequestHistory = RequestHistory(
    Generators.timeBasedEpochGenerator().generate(),
    true,
    UUID.randomUUID(),
    UUID.randomUUID(),
    LocalDateTime.now(ZoneOffset.UTC),
    LocalDateTime.now(ZoneOffset.UTC).plusSeconds(10L),
    LocalDateTime.now(ZoneOffset.UTC).plusSeconds(40L),
    Status.SUCCEEDED,
    null,
    null,
  )

  private fun buildLlmResponseData(): LlmResponseData = LlmResponseData(
    response = "This is Llmresponse",
    promptTokens = 200,
    completionTokens = 200,
    totalTokens = 400,
    null,
  )
}
