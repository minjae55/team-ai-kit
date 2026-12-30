package kit.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GitPorcelainTest {

    @Test
    void 앞_공백이_잘린_첫_줄도_파일_이름을_온전히_꺼낸다() {
        assertEquals("src/main/java/shop/PaymentService.java", Git.porcelainPath("M src/main/java/shop/PaymentService.java"));
        assertEquals("src/main/java/shop/PaymentService.java", Git.porcelainPath(" M src/main/java/shop/PaymentService.java"));
    }

    @Test
    void 상태_칸_모양마다_경로만_남긴다() {
        assertEquals("a.txt", Git.porcelainPath("M  a.txt"));
        assertEquals("a.txt", Git.porcelainPath("MM a.txt"));
        assertEquals("new.txt", Git.porcelainPath("?? new.txt"));
        assertEquals("b.txt", Git.porcelainPath("R  a.txt -> b.txt"));
        assertEquals("s/x.java", Git.porcelainPath(" D s/x.java"));
        assertEquals("", Git.porcelainPath(""));
    }
}
