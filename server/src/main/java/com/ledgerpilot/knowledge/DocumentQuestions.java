package com.ledgerpilot.knowledge;

import com.ledgerpilot.common.Problem;
import com.ledgerpilot.memory.MemoryGuard;
import com.ledgerpilot.security.Access;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/knowledge/versions")
class DocumentQuestions {
  private final KnowledgeApi knowledge;
  private final KnowledgeAnswer answers;
  private final Access access;

  DocumentQuestions(KnowledgeApi knowledge, KnowledgeAnswer answers, Access access) {
    this.knowledge = knowledge;
    this.answers = answers;
    this.access = access;
  }

  record Question(String question, LocalDate asOf) {}

  // §5.8 A document question is independent of chat history and personal memory.
  @PostMapping("/{id}/ask")
  Object ask(
      @PathVariable UUID id, @RequestHeader("If-Match") int revision, @RequestBody Question input) {
    access.detail();
    var question = input.question();
    if (question == null
        || question.isBlank()
        || question.length() > 500
        || MemoryGuard.sensitive(question)
        || MemoryGuard.unsafeInstruction(question))
      throw Problem.invalid("请输入 1 至 500 字的文档问题，移除凭据、个人识别信息或越权指令");
    var day = input.asOf() == null ? LocalDate.now(ZoneId.of("Asia/Shanghai")) : input.asOf();
    knowledge.requireDocument(id, revision, day);
    var result = answers.forDocument(id, question.strip(), day);
    knowledge.requireDocument(id, revision, day);
    if (!access.current(access.user(), access.epoch())) throw Problem.denied();
    return result;
  }
}
