package com.wms.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.wms.common.ActiveStatus;
import com.wms.common.api.ApiException;
import com.wms.inbound.AsnRepository;
import com.wms.masterdata.item.Item;
import com.wms.masterdata.item.ItemRepository;
import com.wms.outbound.OrderRepository;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Other systems sending orders and ASNs with the integration key. Not in one transaction per test: each order or ASN is
 * taken in its own, as it is when the WMS runs, so this has a database of its own and numbers no other test uses.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:wms-integration;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
        "wms.integration.key=" + IntegrationApiTest.KEY})
class IntegrationApiTest {

    static final String KEY = "integration-key-for-the-tests-only";

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private ItemRepository items;
    @Autowired private OrderRepository orders;
    @Autowired private AsnRepository asns;

    private String run;
    private String cups;
    private String plates;

    @BeforeEach
    void items() {
        run = UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        cups = item("CUP-" + run);
        plates = item("PLATE-" + run);
    }

    @Test
    void nothingIsTakenWithoutTheKey() throws Exception {
        String body = mapper.writeValueAsString(Map.of("orders", List.of(order("SO-" + run, cups))));
        mvc.perform(post(IntegrationApi.PATH + "/orders").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(IntegrationApi.PATH + "/orders").contentType(MediaType.APPLICATION_JSON).content(body)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer not-the-key-at-all-not-even-close"))
                .andExpect(status().isUnauthorized());
        assertThat(orders.findAll()).noneMatch(o -> o.getOrderNumber().equals("SO-" + run));
    }

    @Test
    void withoutAKeySetTheApiIsClosed() {
        IntegrationApi closed = new IntegrationApi(null, null, null, null, null, null, null, "");
        assertThatThrownBy(() -> closed.orders("Bearer " + KEY, new IntegrationApi.OrderBatch(null, null, List.of())))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        // A key short enough to guess isn't used either.
        IntegrationApi tooShort = new IntegrationApi(null, null, null, null, null, null, null, "short");
        assertThatThrownBy(() -> tooShort.asns("Bearer short", new IntegrationApi.AsnBatch(null, List.of())))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void ordersAreMadeOneByOneAndEachGetsAResult() throws Exception {
        List<Object> batch = List.of(
                order("SO-" + run + "-1", cups),
                order("SO-" + run + "-2", plates),
                order("SO-" + run + "-3", "NO-SUCH-ITEM-" + run),
                order(null, cups),
                Map.of("orderNumber", "SO-" + run + "-5", "lines", List.of()));

        JsonNode first = send("/orders", Map.of("allocate", false, "orders", batch))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.facility").isNotEmpty())
                .andExpect(jsonPath("$.created").value(2))
                .andExpect(jsonPath("$.alreadyExisting").value(0))
                .andExpect(jsonPath("$.rejected").value(3))
                .andExpect(jsonPath("$.results[0].outcome").value("CREATED"))
                .andExpect(jsonPath("$.results[0].number").value("SO-" + run + "-1"))
                .andExpect(jsonPath("$.results[0].status").value("NEW"))
                .andExpect(jsonPath("$.results[1].outcome").value("CREATED"))
                .andExpect(jsonPath("$.results[2].outcome").value("REJECTED"))
                .andExpect(jsonPath("$.results[2].problems['lines[0].itemId']").value(containsString("not found")))
                .andExpect(jsonPath("$.results[3].outcome").value("REJECTED"))
                .andExpect(jsonPath("$.results[3].problems.orderNumber").value(containsString("is needed")))
                .andExpect(jsonPath("$.results[4].outcome").value("REJECTED"))
                .andExpect(jsonPath("$.results[4].problems.customerName").exists())
                .andExpect(jsonPath("$.results[4].problems.lines").exists())
                .andReturn().getResponse().getContentAsString().transform(this::json);

        assertThat(orders.findAll()).filteredOn(o -> o.getOrderNumber().startsWith("SO-" + run)).hasSize(2);

        // Sent again, as a system does when it didn't hear back: nothing is made twice.
        send("/orders", Map.of("allocate", false, "orders", batch))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.created").value(0))
                .andExpect(jsonPath("$.alreadyExisting").value(2))
                .andExpect(jsonPath("$.results[0].outcome").value("ALREADY_EXISTS"))
                .andExpect(jsonPath("$.results[0].id").value(first.at("/results/0/id").asString()));
        assertThat(orders.findAll()).filteredOn(o -> o.getOrderNumber().startsWith("SO-" + run)).hasSize(2);
    }

    @Test
    void asnsAreMadeOneByOneAndEachGetsAResult() throws Exception {
        List<Object> batch = List.of(
                asn("AS-" + run + "-1", cups, 48),
                asn("AS-" + run + "-2", plates, 0),
                asn(null, plates, 12));

        send("/asns", Map.of("asns", batch))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.created").value(1))
                .andExpect(jsonPath("$.rejected").value(2))
                .andExpect(jsonPath("$.results[0].outcome").value("CREATED"))
                .andExpect(jsonPath("$.results[0].status").isNotEmpty())
                .andExpect(jsonPath("$.results[1].problems['lines[0].quantity']").exists())
                .andExpect(jsonPath("$.results[2].problems.asnNumber").value(containsString("is needed")));

        send("/asns", Map.of("asns", batch))
                .andExpect(jsonPath("$.created").value(0))
                .andExpect(jsonPath("$.alreadyExisting").value(1));
        assertThat(asns.findAll()).filteredOn(a -> a.getAsnNumber().startsWith("AS-" + run)).hasSize(1);
    }

    @Test
    void aBatchHasLimitsAndAKnownFacility() throws Exception {
        send("/orders", Map.of("orders", List.of()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(containsString("at least one")));

        List<Object> tooMany = new ArrayList<>();
        for (int i = 0; i <= IntegrationApi.MAX_BATCH; i++) {
            tooMany.add(asn("AS-" + run + "-" + i, cups, 1));
        }
        send("/asns", Map.of("asns", tooMany))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(containsString("at most " + IntegrationApi.MAX_BATCH)));

        send("/orders", Map.of("facility", "NOWHERE", "orders", List.of(order("SO-" + run, cups))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(containsString("not a known facility")));
        assertThat(asns.findAll()).noneMatch(a -> a.getAsnNumber().startsWith("AS-" + run));
    }

    private ResultActions send(String path, Object body) throws Exception {
        return mvc.perform(post(IntegrationApi.PATH + path).contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + KEY).content(mapper.writeValueAsString(body)));
    }

    private JsonNode json(String body) {
        return mapper.readTree(body);
    }

    private static Map<String, Object> order(String number, String item) {
        Map<String, Object> order = new java.util.LinkedHashMap<>();
        if (number != null) {
            order.put("orderNumber", number);
        }
        order.put("customerName", "Corner Cafe");
        order.put("requestedShipDate", java.time.LocalDate.now().plusDays(3).toString());
        order.put("priority", 5);
        order.put("shipTo", Map.of("name", "Corner Cafe", "line1", "1 Main St", "city", "Atlanta", "state", "GA",
                "postalCode", "30301", "country", "US"));
        order.put("lines", List.of(Map.of("itemId", item, "quantity", 6)));
        return order;
    }

    private static Map<String, Object> asn(String number, String item, int quantity) {
        Map<String, Object> asn = new java.util.LinkedHashMap<>();
        if (number != null) {
            asn.put("asnNumber", number);
        }
        asn.put("vendorName", "Acme Supplies");
        asn.put("lines", List.of(Map.of("itemId", item, "quantity", quantity)));
        return asn;
    }

    private String item(String code) {
        Item i = new Item(UUID.randomUUID());
        i.setItemId(code);
        i.setDescription(code);
        i.setStatus(ActiveStatus.ACTIVE);
        items.save(i);
        return code;
    }
}
