package com.ledgerpilot.knowledge;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;

class KnowledgeHierarchyChunksTest {
  @Test
  void previewOpensRelevantClauseWithinParent() {
    var first = new KnowledgeIndex.Evidence(1, "第一条", "考勤时间规定");
    var second = new KnowledgeIndex.Evidence(2, "第二条", "差旅费报销应提交发票");
    var hit =
        new KnowledgeIndex.Hit(
            UUID.randomUUID(),
            "KNOWLEDGE",
            2,
            1,
            "员工手册",
            "第1至2条",
            "父块",
            "PARENT_CHILD",
            List.of(first, second));
    assertEquals(second, KnowledgeIndex.preview(hit, KnowledgeChunks.terms("报销差旅费用需要哪些材料")));
    assertEquals(first, KnowledgeIndex.preview(hit, KnowledgeChunks.terms("打卡")));
  }

  @Test
  void preservesNumberedRuleContinuationsExceptionsAndSourceOffsets() {
    String doc =
        """
        第三章 差异金额处理办法

        2. 差异金额在100元至5000元之间时，
           由财务专员进行人工复核。

        3. 差异金额超过5000元时，
           必须由财务主管审批。

        4. 涉及跨境交易时，无论金额大小，
           均需额外进行合规审查。

        第四章 后续处置
        请在原业务系统登记已确认事项。
        """;
    var layout =
        KnowledgeHierarchyChunks.build(doc, "KNOWLEDGE", KnowledgeHierarchyChunksTest::vectors);
    var parents = layout.parents();
    assertEquals(2, parents.size());
    var atomic = parents.getFirst().units();
    assertEquals(3, atomic.size());
    assertTrue(atomic.get(1).text().contains("超过5000元"));
    assertTrue(atomic.get(1).text().contains("主管审批"));
    assertTrue(atomic.getLast().locator().contains("第 4 条"));
    assertTrue(atomic.getLast().text().contains("合规审查"));
    assertEquals(
        atomic.getLast().text(),
        doc.substring(atomic.getLast().start(), atomic.getLast().end()).strip());
  }

  @Test
  void largeRuleUsesChildWindowsWhileParentKeepsTheRule() {
    String text = "第七章 特殊约束\n1. " + "复核原凭证并核对出入账主体信息。".repeat(70);
    var layout =
        KnowledgeHierarchyChunks.build(text, "KNOWLEDGE", KnowledgeHierarchyChunksTest::vectors);
    assertEquals(1, layout.parents().size());
    assertTrue(layout.parents().getFirst().body().length() > 800);
    assertTrue(layout.children().size() > 2);
    assertTrue(
        layout.children().stream().allMatch(c -> c.body().length() <= 350 && c.firstUnit() == 1));
    assertEquals(
        layout.parents().getFirst().body(),
        String.join(
            "", layout.children().stream().map(KnowledgeHierarchyChunks.Child::body).toList()));
  }

  @Test
  void spreadsheetAndExperienceBoundariesRemainCiteable() {
    var rows =
        KnowledgeStructure.parse(
            """
            ## 定价策略
            第8行 · 风险等级：A | 金额上限：15 万元
            第9行 · 风险等级：B | 金额上限：8 万元
            """,
            "KNOWLEDGE");
    assertEquals("定价策略 · 第 8 行", rows.getFirst().locator());
    assertTrue(rows.getLast().text().contains("8 万元"));
    var layout =
        KnowledgeHierarchyChunks.build(
            """
            案例1：跨境退款
            背景：单笔退款超过流程限额。
            结果：补走专项复核。
            案例2：本地差异
            背景：日终批次漏交。
            结果：次日重新交付。
            """,
            "EXPERIENCE",
            KnowledgeHierarchyChunksTest::vectors);
    assertEquals(2, layout.parents().size());
  }

  private static List<double[]> vectors(List<String> texts) {
    return texts.stream().map(t -> new double[] {1, 0}).toList();
  }
}
