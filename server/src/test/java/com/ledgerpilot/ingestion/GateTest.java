package com.ledgerpilot.ingestion;

import static org.junit.jupiter.api.Assertions.*;

import com.ledgerpilot.common.Json;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.Test;

class GateTest {
  private final UUID id = UUID.randomUUID();

  private Packet packet(String source, String org, String json, int n, int rev, int depends) {
    return new Packet(
        id,
        source,
        org,
        rev,
        depends,
        "TEST",
        LocalDate.of(2026, 12, 14),
        n,
        true,
        null,
        Json.parse(json),
        null);
  }

  private Map<String, Packet> fixture() {
    Map<String, Packet> packets = new HashMap<>();
    for (String org : Gate.ORGS) {
      packets.put("CORE/" + org, packet("CORE", org, "{\"events\":[]}", 0, 1, 1));
      packets.put(
          "ACC/" + org,
          packet("ACC", org, "{\"receives\":[],\"expected\":[],\"entries\":[]}", 0, 1, 1));
      packets.put("GL/" + org, packet("GL", org, "{\"lines\":[],\"actual\":[]}", 0, 1, 1));
    }
    return packets;
  }

  @Test
  void zeroIsDifferentFromMissing() {
    var packets = fixture();
    assertEquals("READY", Gate.assess(packets).state());
    packets.remove("GL/GZ");
    var waiting = Gate.assess(packets);
    assertEquals("WAITING_DATA", waiting.state());
    assertEquals(List.of("GL/GZ"), waiting.gaps());
  }

  @Test
  void inconsistentControlCountBlocksRatherThanReportsADifference() {
    var packets = fixture();
    packets.put("CORE/GZ", packet("CORE", "GZ", "{\"events\":[]}", 1, 1, 1));
    assertEquals("BLOCKED_INPUT", Gate.assess(packets).state());
  }

  @Test
  void emptyOrDuplicatedObjectIsNotAValidZero() {
    assertFalse(packet("CORE", "SZ", "{}", 0, 1, 1).valid());
    assertFalse(
        packet("CORE", "SZ", "{\"events\":[{\"id\":\"A\"},{\"id\":\"A\"}]}", 2, 1, 1).valid());
  }

  @Test
  void correctedDeliveryWaitsForTheMatchingLineage() {
    var packets = fixture();
    for (String org : Gate.ORGS)
      packets.put(
          "ACC/" + org,
          packet("ACC", org, "{\"receives\":[],\"expected\":[],\"entries\":[]}", 0, 2, 1));
    assertEquals("WAITING_DEPENDENCY", Gate.assess(packets).state());
    for (String org : Gate.ORGS)
      packets.put("GL/" + org, packet("GL", org, "{\"lines\":[],\"actual\":[]}", 0, 2, 2));
    assertEquals("READY", Gate.assess(packets).state());
  }
}
