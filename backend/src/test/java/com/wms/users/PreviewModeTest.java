package com.wms.users;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/** In an App Builder preview, its key acts as the test-data user: only the right key, only from this computer. */
// A database of its own: the test-data user it adds would otherwise be one more user in other tests.
@SpringBootTest(properties = {"wms.preview.enabled=true", "wms.preview.key=" + PreviewModeTest.KEY,
        "spring.datasource.url=jdbc:h2:mem:wms-preview-test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1"})
class PreviewModeTest {

    static final String KEY = "a-preview-key-that-is-long-enough-0123456789";

    @Autowired private WebApplicationContext context;
    @Autowired private AppUserRepository users;
    private MockMvc mvc;

    @BeforeEach
    void nobodySignedIn() {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Test
    void theKeyActsAsTheTestDataUser() throws Exception {
        mvc.perform(get("/api/preview").header(PreviewMode.HEADER, KEY)).andExpect(status().isOk())
                .andExpect(jsonPath("$.preview").value(true));
        mvc.perform(get("/api/orders").header(PreviewMode.HEADER, KEY)).andExpect(status().isOk());
        org.assertj.core.api.Assertions.assertThat(users.findByUserCode("TEST-DATA")).isPresent();
    }

    @Test
    void theKeyDoesHandheldWorkToo() throws Exception {
        mvc.perform(get("/api/rf/picking").header(PreviewMode.HEADER, KEY)).andExpect(status().isOk());
        mvc.perform(get("/api/rf/picking").header(PreviewMode.HEADER, KEY + "x")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/rf/picking")).andExpect(status().isUnauthorized());
    }

    @Test
    void aWrongKeyOrNoneIsNobody() throws Exception {
        mvc.perform(get("/api/orders").header(PreviewMode.HEADER, KEY + "x")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/orders")).andExpect(status().isUnauthorized());
    }

    @Test
    void theKeyOnlyCountsFromThisComputer() throws Exception {
        mvc.perform(get("/api/orders").header(PreviewMode.HEADER, KEY).with(r -> {
            r.setRemoteAddr("203.0.113.9");
            return r;
        })).andExpect(status().isUnauthorized());
    }
}
