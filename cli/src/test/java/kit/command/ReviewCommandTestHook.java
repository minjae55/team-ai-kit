package kit.command;

/** 테스트용 연결점: ReviewCommand 의 패키지 전용 함수 */
public final class ReviewCommandTestHook {
    private ReviewCommandTestHook() {}

    public static int issues(String result) {
        return ReviewCommand.issues(result);
    }

    public static int changedLines(String shortstat) {
        return ReviewCommand.changedLines(shortstat);
    }
}
