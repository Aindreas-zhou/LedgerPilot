package com.ledgerpilot.monitor;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class BusinessChecksTest {
  @Test
  void receiptAtDeadlineCountsAsTimely() {
    assertFalse(BusinessChecks.late(100, 400, 900, 300));
    assertTrue(BusinessChecks.late(100, 401, 900, 300));
    assertFalse(BusinessChecks.late(100, null, 399, 300));
    assertTrue(BusinessChecks.late(100, null, 400, 300));
    assertFalse(BusinessChecks.late(100, 401, 900, 600));
    assertThrows(IllegalArgumentException.class, () -> new BusinessChecks(0));
  }
}
