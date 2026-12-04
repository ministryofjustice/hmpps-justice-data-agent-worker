package uk.gov.justice.digital.hmpps.justicedataagentworker.service.integration

import org.springframework.ai.chat.prompt.Prompt
import uk.gov.justice.digital.hmpps.justicedataagentworker.model.RequestHistory

interface LiteLlmService {
  suspend fun connect(prompt: Prompt, model: String, useWebClient: Boolean): Any
  suspend fun getLlmResponse(prompt: Prompt, model: String, useWebClient: Boolean, requestHistory: RequestHistory?): LlmResponseData
}
