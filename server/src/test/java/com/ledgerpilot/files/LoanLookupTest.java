package com.ledgerpilot.files;

import static org.junit.jupiter.api.Assertions.*;

import com.ledgerpilot.common.Documents;
import com.ledgerpilot.common.Json;
import com.ledgerpilot.common.Problem;
import java.io.ByteArrayOutputStream;
import java.time.Instant;
import java.util.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

class LoanLookupTest {
  @Test
  void explicitNamesAndIdsWorkEvenWhenTheModelIsOffline() {
    for (String text :
        List.of("帮我找一下李明的贷款申请", "什么都没有，帮我找李明的贷款申请", "其他信息都不知道，只知道李明这个人有贷款申请，我要找到他的申请资料")) {
      assertTrue(LoanRequest.explicit(text), text);
      assertEquals("李明", LoanRequest.parse(text, null, List.of()).name());
    }
    assertEquals("AP001234", LoanRequest.parse("查看 ap001234", null, List.of()).application());
    assertEquals("C001234", LoanRequest.parse("客户号 C001234", null, List.of()).customer());
    assertFalse(LoanRequest.explicit("贷款申请需要什么材料？"));
    assertFalse(LoanRequest.explicit("不要查李明的贷款申请"));
    assertTrue(
        LoanRequest.parse("帮我查贷款申请", Json.MAPPER.valueToTree(Map.of("name", "李明")), List.of())
            .empty());
  }

  @Test
  void confirmationCanRecoverFromAnOldClarification() {
    var history =
        List.of(item(Map.of("plannedActions", List.of("CLARIFY"), "question", "帮我找一下李明的贷款申请")));
    assertTrue(LoanRequest.continues("可以，执行吧", history));
    assertEquals("李明", LoanRequest.parse("可以，执行吧", null, history).name());
  }

  @Test
  void onlyVisibleChoicesAreAccepted() {
    var history =
        List.of(
            item(
                Map.of(
                    "loanFilter",
                    new LoanRequest("李明", "", "", ""),
                    "applications",
                    List.of(Map.of("customer", "C001234", "name", "李明", "version", "abc")))));
    var request = LoanRequest.parse("只看未通过的", null, history);
    assertEquals("拒绝", request.status());
    assertEquals("C001234", request.selected("abc:C001234", "只看未通过的", history).customer());
    assertThrows(Problem.class, () -> request.selected("xyz:C001234", "只看未通过的", history));
    assertFalse(LoanRequest.continues("交易金额", history));
  }

  private Documents.Item item(Map<String, Object> data) {
    return new Documents.Item(
        UUID.randomUUID(),
        "CHAT",
        "user",
        "SELF",
        "ACTIVE",
        "",
        Json.MAPPER.valueToTree(data),
        1,
        Instant.now());
  }

  @Test
  void cityIsRequiredAndMustMatch() {
    assertTrue(LoanApplications.visible("ALL", null));
    assertFalse(LoanApplications.visible("GZ", null));
    assertTrue(LoanApplications.visible("GZ", new LoanApplications.Branch("广州市", "")));
    assertFalse(LoanApplications.visible("SZ", new LoanApplications.Branch("广州", "深圳路支行")));
    assertFalse(LoanApplications.visible("GZ", new LoanApplications.Branch("佛山", "")));
    assertTrue(LoanApplications.visible("SZ", new LoanApplications.Branch("深圳", "")));
  }

  @Test
  void aTableOnlyWorkbookCanBePublishedWithoutEmbeddingCustomers() throws Exception {
    try (var wb = new XSSFWorkbook()) {
      var sheet = wb.createSheet("贷款申请");
      var header = sheet.createRow(0);
      var row = sheet.createRow(1);
      String[] fields = {"客户姓名", "申请编号", "申请金额", "机构编号"};
      String[] values = {"李明", "AP001234", "1000", "B001"};
      for (int i = 0; i < fields.length; i++) {
        header.createCell(i).setCellValue(fields[i]);
        row.createCell(i).setCellValue(values[i]);
      }
      var bytes = new ByteArrayOutputStream();
      wb.write(bytes);
      var sheets = WorkbookParser.parse(bytes.toByteArray(), (a, b) -> null);
      assertEquals("cust_name", sheets.getFirst().columns().getFirst().key());
      var result = WorkbookKnowledge.extract(sheets);
      assertTrue(result.content().contains("贷款申请"));
      assertFalse(result.content().contains("李明"));
      assertFalse(result.content().contains("AP001234"));
    }
  }
}
