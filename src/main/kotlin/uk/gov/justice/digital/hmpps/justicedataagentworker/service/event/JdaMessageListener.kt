package uk.gov.justice.digital.hmpps.justicedataagentworker.service.event

import uk.gov.justice.digital.hmpps.justicedataagentworker.dto.request.JdaRequest

interface JdaMessageListener {
  /*
  This method receive the method from sqs queue.
   */
  fun onJdaRequestMessageReceived(jdaRequest: JdaRequest)
}
