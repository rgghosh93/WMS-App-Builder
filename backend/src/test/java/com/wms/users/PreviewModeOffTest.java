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

/** Anywhere but a preview, a preview key does nothing. */
@SpringBootTest(properties = {"wms.preview.key=" + PreviewModeTest.KEY})
class PreviewModeOffTest {

    @Autowired private WebApplicationContext context;
    private MockMvc mvc;

    @BeforeEach
    void nobodySignedIn() {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Test
    void theKeyDoesNothing() throws Exception {
        mvc.perform(get("/api/orders").header(PreviewMode.HEADER, PreviewModeTest.KEY)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/preview").header(PreviewMode.HEADER, PreviewModeTest.KEY)).andExpect(status().isUnauthorized());
    }
}
