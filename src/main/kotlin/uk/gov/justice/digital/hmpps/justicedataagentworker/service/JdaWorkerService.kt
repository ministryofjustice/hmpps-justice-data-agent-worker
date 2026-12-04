package uk.gov.justice.digital.hmpps.justicedataagentworker.service

import org.springframework.ai.chat.prompt.Prompt
import uk.gov.justice.digital.hmpps.justicedataagentworker.dto.request.JdaDequeReceipt
import uk.gov.justice.digital.hmpps.justicedataagentworker.dto.request.JdaRequest
import uk.gov.justice.digital.hmpps.justicedataagentworker.dto.response.JdaResponse

interface JdaWorkerService {
  suspend fun analyzeData(prompt: Prompt, model: String, jsonSchema: String?, useWebClient: Boolean): Any

  /*
  Process synchronous jda request using Llm.
   */
  suspend fun processSynchronousJdaRequest(jdaRequest: JdaRequest): JdaResponse

  /*
  Process asynchronous jda request using Llm and send result into response queue.
   */
  suspend fun processAsynchronousJdaRequest(jdaRequest: JdaRequest)

  /*
  Send asynchronous jda request received by http call to request queue.
   */
  suspend fun submitAsynchronousJdaRequestToQueue(jdaRequest: JdaRequest)

  /*
  Get message from sqs response queue and provide as response.
   */
  suspend fun dequeueResponse(): JdaResponse

  /*
  Delete message from sqs response queue using receipt id.
   */
  suspend fun deleteMessageFromResponseQueue(receipt: JdaDequeReceipt)
}
