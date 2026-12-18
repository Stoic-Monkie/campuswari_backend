package io.github.stoicmonkie.campuswari.web;

import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RequestLimitPropertiesTest {

    @Test
    void defaultsTo64Kilobytes() {
        assertThat(new RequestLimitProperties(null).maxBodySize()).isEqualTo(DataSize.ofKilobytes(64));
    }

    @Test
    void acceptsTheAllowedRange() {
        assertThat(new RequestLimitProperties(DataSize.ofKilobytes(1)).maxBodySize().toBytes()).isEqualTo(1024);
        assertThat(new RequestLimitProperties(DataSize.ofMegabytes(1)).maxBodySize().toBytes()).isEqualTo(1024 * 1024);
    }

    @Test
    void refusesTooSmallAndTooLarge() {
        assertThatThrownBy(() -> new RequestLimitProperties(DataSize.ofBytes(100))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RequestLimitProperties(DataSize.ofMegabytes(10))).isInstanceOf(IllegalArgumentException.class);
    }
}
