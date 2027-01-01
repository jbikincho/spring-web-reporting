package io.github.reporting.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayInputStream;

import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.gridfs.GridFsTemplate;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@Import(MongoTestConfiguration.class)
class ReportServerIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    MongoTemplate mongo;

    @Autowired
    GridFsTemplate gridFs;

    @Test
    void healthIsUpAndIncludesMongo() throws Exception {
        mvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.components.mongo.status").value("UP"));
    }

    @Test
    void savesAndReadsDocument() {
        var saved = mongo.insert(new Document("suiteName", "checkout-ui"), "setup_check");

        var found = mongo.findById(saved.getObjectId("_id"), Document.class, "setup_check");

        assertThat(found).isNotNull();
        assertThat(found.getString("suiteName")).isEqualTo("checkout-ui");
    }

    @Test
    void savesAndReadsFile() throws Exception {
        byte[] content = {1, 2, 3};
        var id = gridFs.store(new ByteArrayInputStream(content), "screenshot.png", "image/png");

        var file = gridFs.findOne(Query.query(Criteria.where("_id").is(id)));

        assertThat(gridFs.getResource(file).getInputStream().readAllBytes()).isEqualTo(content);
    }
}
