package io.github.reporting.server.run;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

class FileStoreTest {

    @Test
    void cutsAtTheLimit() {
        byte[] text = "a".repeat(FileStore.INLINE_LIMIT + 1).getBytes(StandardCharsets.UTF_8);

        assertThat(FileStore.beginning(text, FileStore.INLINE_LIMIT)).hasSize(FileStore.INLINE_LIMIT);
    }

    @Test
    void doesNotSplitACharacter() {
        // The two bytes of "ż" are on both sides of the limit.
        String before = "a".repeat(FileStore.INLINE_LIMIT - 1);

        assertThat(FileStore.beginning((before + "ż and more").getBytes(StandardCharsets.UTF_8),
                FileStore.INLINE_LIMIT)).isEqualTo(before);
    }
}
