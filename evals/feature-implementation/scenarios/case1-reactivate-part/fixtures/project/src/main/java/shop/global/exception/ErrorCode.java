package shop.global.exception;

public enum ErrorCode {

    // 부품
    PART_NOT_FOUND(404, "부품을 찾을 수 없습니다."),
    PART_DUPLICATED(409, "같은 종류에 같은 이름의 부품이 이미 있습니다."),

    // 공통
    INVALID_INPUT(400, "입력값이 올바르지 않습니다.");

    private final int status;
    private final String message;

    ErrorCode(int status, String message) {
        this.status = status;
        this.message = message;
    }

    public int getStatus() {
        return status;
    }

    public String getMessage() {
        return message;
    }
}
