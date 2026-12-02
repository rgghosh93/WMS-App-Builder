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

/** A preview with too short a key takes none. */
@SpringBootTest(properties = {"wms.preview.enabled=true", "wms.preview.key=too-short"})
class PreviewModeShortKeyTest {

    @Autowired private WebApplicationContext context;

    @Test
    void nothingIsAccepted() throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).build();
        mvc.perform(get("/api/orders").header(PreviewMode.HEADER, "too-short")).andExpect(status().isUnauthorized());
    }
}
