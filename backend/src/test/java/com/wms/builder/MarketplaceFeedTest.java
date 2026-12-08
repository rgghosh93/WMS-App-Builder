package com.wms.builder;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import com.wms.common.api.ApiException;

class MarketplaceFeedTest {

    @Test
    void withoutAKeyNothingCanBeRead() {
        assertThatThrownBy(() -> new MarketplaceFeed(null, null, null, null, "").changes("Bearer anything"))
                .isInstanceOf(ApiException.class).hasMessageContaining("it has no key");
    }

    @Test
    void aKeyTooShortToBeSafeIsNotUsed() {
        assertThatThrownBy(() -> new MarketplaceFeed(null, null, null, null, "short").changes("Bearer short"))
                .isInstanceOf(ApiException.class).hasMessageContaining("it has no key");
    }
}
