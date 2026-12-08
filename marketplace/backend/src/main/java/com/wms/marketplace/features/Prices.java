package com.wms.marketplace.features;

import java.util.Map;

/**
 * What Claude costs, in US dollars per million tokens, at Anthropic's list prices. Building a change request reads much
 * of its conversation from the cache, which costs less, but environments report only input and output tokens, so the
 * cost worked out here counts every input token at the full price: it is an upper estimate.
 */
final class Prices {

    /** Input and output, per million tokens. */
    record Price(double input, double output) {
    }

    private static final Map<String, Price> LIST = Map.of(
            "claude-fable-5-2", new Price(8, 40),
            "claude-fable-5-1", new Price(10, 50),
            "claude-opus-5-5", new Price(4, 20),
            "claude-opus-5", new Price(5, 25),
            "claude-opus-4-8", new Price(5, 25),
            "claude-sonnet-5-5", new Price(2, 10),
            "claude-sonnet-5", new Price(2, 10),
            "claude-haiku-5-5", new Price(0.10, 0.50));

    private Prices() {
    }

    /** The cost in dollars, or null for a model whose price isn't known here. */
    static Double cost(String model, long input, long output) {
        Price price = model == null ? null : LIST.get(model);
        return price == null ? null : (input * price.input() + output * price.output()) / 1_000_000d;
    }
}
