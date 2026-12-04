package uk.gov.justice.digital.hmpps.justicedataagentworker.service.event

import uk.gov.justice.digital.hmpps.justicedataagentworker.dto.request.JdaRequest
import uk.gov.justice.digital.hmpps.justicedataagentworker.dto.response.JdaResponse

interface JdaMessagePublisher {
  /*
    This method send received jda request in http request in async call to request queue.
   */
  suspend fun publishJdaRequest(jdaRequest: JdaRequest)

  /*
    This method send jda response after processing to response queue.
   */
  suspend fun publishJdaResponse(jdaResponse: JdaResponse)
}
