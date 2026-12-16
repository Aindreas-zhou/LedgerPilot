package com.ledgerpilot.knowledge;

import com.ledgerpilot.agent.AgentClient;
import com.ledgerpilot.common.Problem;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
final class KnowledgeEmbeddings {
  static final String MODEL = "bge-m3-int8-v1";
  private static final int BATCH = 8;
  private final AgentClient agent;

  KnowledgeEmbeddings(AgentClient agent) {
    this.agent = agent;
  }

  List<String> encode(List<String> texts) {
    var vectors = new ArrayList<String>();
    for (int i = 0; i < texts.size(); i += BATCH) {
      var batch = texts.subList(i, Math.min(i + BATCH, texts.size()));
      var response = agent.request("knowledge/embeddings", Map.of("texts", batch));
      var values = response.path("vectors");
      if (!response.path("model").asText().equals(MODEL)
          || !values.isArray()
          || values.size() != batch.size()) throw unavailable();
      for (var vector : values) {
        if (!vector.isArray()
            || vector.size() != 1024
            || vector.valueStream().anyMatch(v -> !v.isNumber() || !Double.isFinite(v.asDouble())))
          throw unavailable();
        vectors.add(vector.toString());
      }
    }
    return vectors;
  }

  private static Problem unavailable() {
    return new Problem(503, "EMBEDDINGS_UNAVAILABLE", "知识向量服务暂不可用");
  }
}
