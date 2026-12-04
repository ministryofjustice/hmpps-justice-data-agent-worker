package uk.gov.justice.digital.hmpps.justicedataagentworker.service

import uk.gov.justice.digital.hmpps.justicedataagentworker.dto.request.JdaRequest

interface JdaBatchProcesser {
  /*
  Get size of Array by converting data into JsonNode, if jsonNode is not of type array it returns null
   */
  suspend fun getJsonArraySize(data: Any): Int?

  /*
  Split jda request data into multiple chunks by batch size in one chunk.
   */
  suspend fun splitJdaRequestIntoChunks(jdaRequest: JdaRequest, batchSize: Int?): List<JdaRequest>
}
