package com.ledgerpilot.files;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;

/** §5.6. Monetary constraints are literal user values, never a model-generated SQL expression. */
record ContractFilter(
    String contract, String application, String customer, BigDecimal amount, String method) {
  static final List<String> METHODS = List.of("先息后本", "等额本息", "等额本金", "一次性还本付息", "随借随还");
  private static final Pattern CODE =
      Pattern.compile("(?i)(?<![a-z0-9])(LC|AP|C)([0-9]{3,})(?![a-z0-9])");
  private static final Pattern AMOUNT =
      Pattern.compile(
          "(?i)(?<![a-z0-9.,])([0-9]{1,14}(?:,[0-9]{3})*(?:[.][0-9]{1,6})?)\\s*(万)?(?:元)?(?![0-9.%年月日期个])");

  static ContractFilter parse(String text, JsonNode args) {
    String q = text.replace('，', ' ').replaceAll(",(?![0-9]{3})", " ");
    String contract = "", app = "", customer = "";
    var codes = CODE.matcher(q);
    while (codes.find()) {
      String id = codes.group().toUpperCase(Locale.ROOT);
      switch (codes.group(1).toUpperCase(Locale.ROOT)) {
        case "LC" -> contract = id;
        case "AP" -> app = id;
        default -> customer = id;
      }
    }
    var method = METHODS.stream().filter(text::contains).findFirst().orElse("");
    var raw = args == null ? "" : args.path("amount").asText("").strip();
    if (!raw.isBlank()
        && text.contains(raw)
        && !text.contains(raw + "万")
        && !text.contains(raw + " 万")) q = raw.replace('，', ',');
    // A date for a simultaneous monitoring query is not a contract amount.
    var money = AMOUNT.matcher(q.replaceAll("(?<!\\d)\\d{4}-\\d{2}-\\d{2}(?!\\d)", " "));
    BigDecimal amount = null;
    if (money.find()
        && (money.group(2) != null
            || money.group().contains("元")
            || money.group(1).length() >= 3
            || q.contains("金额")
            || q.equals(raw))) {
      amount = new BigDecimal(money.group(1).replace(",", ""));
      if (money.group(2) != null) amount = amount.movePointRight(4);
    }
    return new ContractFilter(contract, app, customer, amount, method);
  }

  static BigDecimal decimal(String value) {
    try {
      return new BigDecimal(value.replace(",", "").replace("，", "").replace("元", "").strip());
    } catch (NumberFormatException invalid) {
      return null;
    }
  }

  ContractFilter extend(ContractFilter previous) {
    return new ContractFilter(
        contract,
        application,
        customer,
        amount == null ? previous.amount() : amount,
        method.isBlank() ? previous.method() : method);
  }

  boolean empty() {
    return contract.isBlank()
        && application.isBlank()
        && customer.isBlank()
        && amount == null
        && method.isBlank();
  }

  boolean matches(LoanApplications.Cells cells) {
    var value = decimal(cells.get("loan_amt"));
    return (contract.isEmpty() || contract.equals(cells.get("contract_id")))
        && (application.isEmpty() || application.equals(cells.get("apply_id")))
        && (customer.isEmpty() || customer.equals(cells.get("cust_id")))
        && (amount == null || value != null && value.compareTo(amount) == 0)
        && (method.isEmpty() || method.equals(cells.get("repay_method")));
  }
}
