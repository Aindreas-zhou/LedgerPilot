package com.ledgerpilot.common;

public class Problem extends RuntimeException {
  public final int status;
  public final String code;

  public Problem(int status, String code, String detail) {
    super(detail);
    this.status = status;
    this.code = code;
  }

  public static Problem denied() {
    return new Problem(403, "ACTION_DENIED", "没有此操作权限");
  }

  public static Problem missing() {
    return new Problem(404, "RESOURCE_NOT_VISIBLE", "资源不可见或不存在");
  }

  public static Problem invalid(String detail) {
    return new Problem(422, "INVALID_FIELD", detail);
  }

  public static Problem conflict(String detail) {
    return new Problem(409, "INVALID_STATE", detail);
  }
}
