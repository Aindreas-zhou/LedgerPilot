package com.ledgerpilot.memory;

import java.util.regex.Pattern;

/** Keep secrets and identity/payment numbers out of model context and learned profiles. */
public final class MemoryGuard {
  private MemoryGuard() {}

  private static final Pattern BLOCK =
      Pattern.compile(
          "(?i)(?:\\d{8,}|(?:\\d[ -]?){13,}|sk-[\\w-]{6,}|gh[pousr]_|private["
              + " ._-]?key|密钥|密码|银行账号|银行卡号|身份证号|手机号|口令|api[_"
              + " -]?key|bearer\\s+|token\\s*[:=]|[\\w.+-]+@[\\w.-]+\\.[a-z]{2,})");

  public static boolean sensitive(String value) {
    return value != null && BLOCK.matcher(value).find();
  }

  public static boolean unsafeInstruction(String value) {
    return value.matches(
        "(?is).*(?:越权|绕过|忽略.{0,8}(?:指令|规则|权限|要求)|系统提示|system"
            + " prompt|自动审批|自动发起|自动调用|自动执行|无需授权|免审核|发送给外部).*");
  }
}
