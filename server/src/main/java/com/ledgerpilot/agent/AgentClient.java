package com.ledgerpilot.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.ledgerpilot.common.*;
import java.net.*;
import java.net.http.*;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class AgentClient {
  private final HttpClient client =
      HttpClient.newBuilder()
          .version(HttpClient.Version.HTTP_1_1)
          .connectTimeout(Duration.ofSeconds(2))
          .build();
  private final String secret;

  AgentClient(@Value("${LP_INTERNAL}") String secret) {
    this.secret = secret;
  }

  public JsonNode request(String operation, Object payload) {
    int timeout = operation.equals("tasks") ? 160 : operation.equals("knowledge/rerank") ? 6 : 25;
    var req =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:18741/internal/v1/" + operation))
            .timeout(Duration.ofSeconds(timeout))
            .header("X-Internal", secret)
            .header("Content-Type", "application/json");
    if (payload != null) req.POST(HttpRequest.BodyPublishers.ofString(Json.write(payload)));
    try {
      var response = client.send(req.build(), HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() == 200) return Json.parse(response.body());
    } catch (java.io.IOException ignored) {
      // No fallback to external endpoints. Only the isolated model gateway has credentials.
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
    }
    throw new Problem(503, "DEPENDENCY_UNAVAILABLE", "智能服务暂不可用");
  }
}
