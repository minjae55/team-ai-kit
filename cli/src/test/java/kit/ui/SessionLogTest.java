package kit.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionLogTest {

    @Test
    void 키트가_뒤에서_띄운_리뷰와_자동_분석은_사람의_대화로_세지_않는다() {
        assertTrue(SessionLog.byKit(SessionLog.clean("이번 푸시의 커밋들을 리뷰해 줘 (범위 abc..def).\n커밋:")));
        assertTrue(SessionLog.byKit(SessionLog.clean("(현재 시각: 2026-12-23 18:51:50 KST)\n\n아래 알림이 방금 왔다. incident-analysis 스킬로")));
        assertFalse(SessionLog.byKit(SessionLog.clean("이 커밋 리뷰해 줘")), "사람이 직접 한 리뷰 요청은 셈");
    }
}
