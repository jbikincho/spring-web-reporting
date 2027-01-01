package io.github.reporting.server.importer;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

class FileMatcherTest {

    @Test
    void pathsAreComparedFromTheirEnd() {
        var matcher = matcher("results/cart-chromium/test-failed-1.png", "results/cart-webkit/test-failed-1.png");

        assertThat(matcher.mentioned(List.of("/builds/shop/results/cart-webkit/test-failed-1.png")).files())
                .extracting(UploadedFile::name).containsExactly("results/cart-webkit/test-failed-1.png");
        assertThat(matcher.mentioned(List.of("C:\\shop\\results\\cart-webkit\\test-failed-1.png")).files()).hasSize(1);
    }

    @Test
    void unclearOrMissingFilesAreNamed() {
        var match = matcher("a/shot.png", "b/shot.png").mentioned(List.of("x/shot.png", "x/other.png"));

        assertThat(match.files()).isEmpty();
        assertThat(match.missing()).containsExactly("x/shot.png (2 uploaded files have this name)", "x/other.png");
    }

    @Test
    void imagesNamedLikeTheTest() {
        assertThat(named("shop.CartTest.pays.png")).hasSize(1);
        assertThat(named("CartTest_pays_2026-10-07T21-04-12.png")).hasSize(1);
        assertThat(named("carttest-PAYS-1.JPG")).hasSize(1);
        assertThat(named("shots/CartTest/pays.png")).hasSize(1);
        assertThat(named("pays.png")).hasSize(1);
        assertThat(named("pays.png", "CartTest_pays.png")).containsExactly("CartTest_pays.png");

        assertThat(named("CartTest_paysLater.png")).isEmpty();
        assertThat(named("OtherTest_pays.png")).isEmpty();
        assertThat(named("CartTest_pays.txt")).isEmpty();
    }

    @Test
    void attemptInTheName() {
        assertThat(FileMatcher.attemptOf(file("CartTest_pays-attempt1.png"), 3)).isEqualTo(1);
        assertThat(FileMatcher.attemptOf(file("CartTest_pays-attempt9.png"), 3)).isEqualTo(3);
        assertThat(FileMatcher.attemptOf(file("CartTest_pays.png"), 3)).isEqualTo(3);
    }

    private static List<String> named(String... files) {
        return matcher(files).namedLike("shop.CartTest", "pays").stream().map(UploadedFile::name).toList();
    }

    private static FileMatcher matcher(String... files) {
        return new FileMatcher(Stream.of(files).map(FileMatcherTest::file).toList());
    }

    private static UploadedFile file(String name) {
        return new UploadedFile(name, null, new byte[1]);
    }
}
