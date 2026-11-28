package dev.ltp.demo.admin;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

/** Without DEMO_ADMIN_TOKEN nobody can change the target, not even by sending an empty token. */
@SpringBootTest(properties = "demo.admin-token=")
@AutoConfigureMockMvc
class AdminSwitchedOffTests {

    @Autowired
    MockMvc mvc;

    @Test
    void adminEndpointsAreSwitchedOffWithoutAToken() throws Exception {
        mvc.perform(post("/admin/latency").param("factor", "1.2").header("X-Admin-Token", ""))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.detail").value("Admin endpoints are switched off: set DEMO_ADMIN_TOKEN to use them"));
        mvc.perform(get("/admin/settings")).andExpect(status().isForbidden());
    }
}
