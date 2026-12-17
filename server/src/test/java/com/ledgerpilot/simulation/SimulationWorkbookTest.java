package com.ledgerpilot.simulation;

import static org.junit.jupiter.api.Assertions.*;

import com.ledgerpilot.common.Problem;
import java.io.*;
import java.nio.file.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

class SimulationWorkbookTest {
  @Test
  void rejectInvalidContainer() {
    assertThrows(Problem.class, () -> SimulationWorkbook.parse(new byte[] {1, 2, 3}));
  }

  @Test
  void requireAllSourceTables() throws Exception {
    try (var book = new XSSFWorkbook();
        var bytes = new ByteArrayOutputStream()) {
      book.createSheet("演练说明");
      book.write(bytes);
      assertThrows(Problem.class, () -> SimulationWorkbook.parse(bytes.toByteArray()));
    }
  }

  @Test
  void checkedTemplates() throws Exception {
    var directory = System.getProperty("sim.templates");
    if (directory == null) return;
    var root = Path.of(directory);
    try (var files = Files.list(root)) {
      var examples =
          files.filter(p -> p.getFileName().toString().matches("[0-9]{2}-.+\\.xlsx")).toList();
      assertEquals(13, examples.size());
      for (var example : examples) {
        var delivery = SimulationWorkbook.parse(Files.readAllBytes(example));
        assertEquals(6, delivery.packets().size());
        Files.writeString(
            root.resolve(delivery.scenario() + ".json"),
            com.ledgerpilot.common.Json.write(delivery));
      }
    }
  }
}
