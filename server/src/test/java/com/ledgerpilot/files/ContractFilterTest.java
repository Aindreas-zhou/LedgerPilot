package com.ledgerpilot.files;

import static org.junit.jupiter.api.Assertions.*;

import com.ledgerpilot.common.Json;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;

class ContractFilterTest {
  @Test
  void acceptsCurrencyAndDoesNotRequireCustomer() {
    for (String q :
        List.of("查一笔金额是77400的贷款合同，先息后本的方式", "查询贷款合同，77,400.00元先息后本", "找7.74万元先息后本的合同")) {
      var f = ContractFilter.parse(q, null);
      assertEquals(0, new BigDecimal("77400").compareTo(f.amount()), q);
      assertEquals("先息后本", f.method());
      assertTrue(f.customer().isBlank());
    }
  }

  @Test
  void ignoresFabricatedFiltersAndNumbersInIds() {
    var args = Json.MAPPER.valueToTree(Map.of("amount", "99999", "contract_id", "LC001234"));
    var f = ContractFilter.parse("帮我查一下 LC020401", args);
    assertEquals("LC020401", f.contract());
    assertNull(f.amount());
    assertTrue(ContractFilter.parse("AP000123", null).amount() == null);
    assertTrue(ContractFilter.parse("帮我查贷款合同", args).empty());
    assertNull(ContractFilter.parse("查 LC000041 并核对 2026-12-18 的总账异常", null).amount());
  }

  @Test
  void appliesAllConditionsAndKeepsDecimalPrecision() {
    var positions = Map.of("loan_amt", 0, "repay_method", 1);
    var row =
        new LoanApplications.Cells(
            positions, new WorkbookData.Row(42, List.of(), List.of("77,400.00", "先息后本")));
    var money = ContractFilter.parse("金额77400", null);
    assertTrue(ContractFilter.parse("先息后本", null).extend(money).matches(row));
    assertFalse(ContractFilter.parse("等额本息", null).extend(money).matches(row));
    assertFalse(ContractFilter.parse("申请金额77400.01元，先息后本", null).matches(row));
  }
}
