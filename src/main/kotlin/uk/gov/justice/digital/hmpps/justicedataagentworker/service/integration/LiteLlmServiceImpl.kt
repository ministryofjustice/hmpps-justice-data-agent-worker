package uk.gov.justice.digital.hmpps.justicedataagentworker.service.integration

import com.openai.core.JsonField
import com.openai.core.JsonValue
import com.openai.models.chat.completions.ChatCompletion
import com.openai.models.completions.CompletionUsage
import org.slf4j.LoggerFactory
import org.springframework.ai.chat.client.ChatClientResponse
import org.springframework.ai.chat.prompt.Prompt
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import uk.gov.justice.digital.hmpps.justicedataagentworker.exception.LiteLlmException
import uk.gov.justice.digital.hmpps.justicedataagentworker.model.RequestHistory
import uk.gov.justice.digital.hmpps.justicedataagentworker.model.Status
import uk.gov.justice.digital.hmpps.justicedataagentworker.service.RequestHistoryService
import java.time.LocalDateTime
import java.time.ZoneOffset

@Component
class LiteLlmServiceImpl(
  @param:Value("\${hmpps.ai-gateway.model.prefix}") private val modelPrefix: String,
  private val liteLlmWebClient: LiteLlmWebClient,
  private val openAiClient: OpenAiClient,
  private val requestHistoryService: RequestHistoryService,
) : LiteLlmService {

  companion object {
    private val logger = LoggerFactory.getLogger(this::class.java)
  }
  override suspend fun connect(
    prompt: Prompt,
    model: String,
    useWebClient: Boolean,
  ): Any {
    var response: Any? = null
    if (useWebClient) {
      logger.info("Connecting to lite LLM using web client")
      val chatCompletionRequest = buildChatCompletionRequest(prompt, "$modelPrefix-$model")
      response = liteLlmWebClient.liteLlmChatCompletion(chatCompletionRequest)
      response = buildChatCompletion(response)
    } else {
      logger.info("Connecting to lite LLM using open ai client")
      response = openAiClient.getOpenAiChatResponse(prompt, model)
    }
    logger.info("returning lite LLM response")
    return response!!
  }

  override suspend fun getLlmResponse(
    prompt: Prompt,
    model: String,
    useWebClient: Boolean,
    requestHistory: RequestHistory?,
  ): LlmResponseData {
    try {
      var response = connect(prompt, model, useWebClient)
      var promptTokens: Int?
      var completionTokens: Int?
      var totalTokens: Int?
      if (response is ChatCompletion) {
        val message = response.choices().get(0) as Map<String, Any>
        val content = message["message"] as Map<String, Any>
        promptTokens = response.usage().get().promptTokens().toInt()
        completionTokens = response.usage().get().completionTokens().toInt()
        totalTokens = response.usage().get().totalTokens().toInt()
        response = content["content"] as String
        response = response.replace("```json", "")
        response = response.replace("```", "")
        response = response.replace("\n", "")
      }
      if (response is ChatClientResponse) {
        promptTokens = response.chatResponse!!.metadata.usage.promptTokens
        completionTokens = response.chatResponse!!.metadata.usage.completionTokens
        totalTokens = response.chatResponse!!.metadata.usage.totalTokens
        response = response.chatResponse!!.result!!.output.text!!
        response = response.replace("```json", "")
        response = response.replace("```", "")
        response = response.replace("\n", "")
      } else {
        throw IllegalArgumentException("Unknown format response from LLM")
      }
      println("returning lite LLM response=$response")
      return LlmResponseData(response, promptTokens, completionTokens, totalTokens)
    } catch (e: Exception) {
      logger.error("Error occurred while processing llm response: ${e.message}")
      requestHistory?.new = false
      requestHistory?.status = Status.FAILED
      requestHistory?.errorAt = LocalDateTime.now(ZoneOffset.UTC)
      requestHistory?.errorMessage = e.message
      if (requestHistory != null) requestHistoryService.saveRequestHistory(requestHistory)
      throw LiteLlmException("Error occurred while processing llm response: ${e.message}")
    }
  }

  private fun buildChatCompletion(response: Map<String, Any>): ChatCompletion {
    try {
      val usage = response!!["usage"] as Map<String, String>
      val completionUsage = CompletionUsage.builder()
        .totalTokens((usage["total_tokens"] as Int).toLong())
        .completionTokens((usage["completion_tokens"] as Int).toLong())
        .promptTokens((usage["prompt_tokens"] as Int).toLong())
        .build()
      return ChatCompletion.builder()
        .id(JsonField.of(response!!["id"] as String))
        .model(JsonField.of(response!!["model"] as String))
        .choices(JsonField.of(response!!["choices"] as List<ChatCompletion.Choice>))
        .created(JsonField.of((response!!["created"] as Int).toLong()))
        .usage(JsonField.of(completionUsage))
        .object_(JsonValue.from(JsonField.of(response!!["object"] as String)))
        .build()
    } catch (e: Exception) {
      throw LiteLlmException("Exception building chat completion from webclient response data ${e.message}")
    }
  }

  private fun buildChatCompletionRequest(prompt: Prompt, model: String): ChatCompletionRequest {
    val messages = mutableListOf<Message>()
    prompt.userMessages.forEach { userMessage ->
      messages.add(Message(userMessage.messageType.value, userMessage.text.toString()))
    }

    prompt.systemMessages.forEach { systemMessage ->
      messages.add(Message(systemMessage.messageType.value, systemMessage.text.toString()))
    }
    return ChatCompletionRequest(model, messages)
  }
}

data class ChatCompletionRequest(
  val model: String,
  val messages: List<Message>,
)

data class Message(
  val role: String,
  val content: String,
)

data class LlmResponseData(
  val response: String,
  val promptTokens: Int?,
  val completionTokens: Int?,
  val totalTokens: Int?,
  val failedItemIds: MutableSet<String>? = null,
)
