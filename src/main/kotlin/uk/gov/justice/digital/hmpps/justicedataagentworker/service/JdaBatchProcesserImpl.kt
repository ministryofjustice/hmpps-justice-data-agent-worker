package uk.gov.justice.digital.hmpps.justicedataagentworker.service

import io.swagger.v3.core.util.Json
import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ArrayNode
import uk.gov.justice.digital.hmpps.justicedataagentworker.dto.request.JdaRequest
import uk.gov.justice.digital.hmpps.justicedataagentworker.exception.JdaValidationException

@Component
class JdaBatchProcesserImpl(
  private val objectMapper: ObjectMapper,
) : JdaBatchProcesser {

  override suspend fun splitJdaRequestIntoChunks(jdaRequest: JdaRequest, batchSize: Int?): List<JdaRequest> {
    val jdaRequests = mutableListOf<JdaRequest>()
    if (batchSize == null || batchSize == 0) {
      jdaRequests.add(jdaRequest)
      return jdaRequests
    }
    var jsonNode: JsonNode? = null
    if (jdaRequest.requestData is JsonNode) {
      jsonNode = jdaRequest.requestData as JsonNode
    } else {
      val data = Json.pretty(jdaRequest.requestData)
      jsonNode = objectMapper.readTree(data)
    }
    if (jsonNode.isArray) {
      val arrayNode = jsonNode as ArrayNode
      val list = arrayNode.elements().chunked(batchSize)
      list.forEach { x ->
        val requestData = objectMapper.readValue(objectMapper.writeValueAsString(x), Any::class.java)
        val req = JdaRequest(
          jdaRequest.correlationId,
          jdaRequest.prompt,
          requestData = requestData,
        )
        jdaRequests.add(req)
      }
    } else {
      throw JdaValidationException("Request data is not array")
    }
    return jdaRequests
  }

  override suspend fun getJsonArraySize(data: Any): Int? {
    var size: Int?
    var jsonNode: JsonNode?
    if (data is JsonNode) {
      jsonNode = data
    } else {
      val jsonData = Json.pretty(data)
      jsonNode = objectMapper.readTree(jsonData)
    }
    if (jsonNode.isArray) {
      val arrayNode = jsonNode as ArrayNode
      size = arrayNode.size()
    } else {
      size = null
    }
    return size
  }
}
