package io.github.reporting.server.run;

import org.bson.Document;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.CompoundIndexDefinition;
import org.springframework.data.mongodb.core.index.PartialIndexFilter;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.stereotype.Component;

/** Creates the indexes before the server accepts requests. The unique ones are needed for correct results. */
@Component
class MongoIndexes implements InitializingBean {

    private final MongoTemplate mongo;

    MongoIndexes(MongoTemplate mongo) {
        this.mongo = mongo;
    }

    @Override
    public void afterPropertiesSet() {
        var runs = mongo.indexOps(Run.class);
        runs.createIndex(index("suiteName", 1, "runIndex", -1).unique());
        runs.createIndex(index("suiteName", 1, "startedAt", -1));
        runs.createIndex(index("suiteName", 1, "externalKey", 1).unique()
                .partial(PartialIndexFilter.of(Criteria.where("externalKey").exists(true))));
        runs.createIndex(new CompoundIndexDefinition(new Document("startedAt", 1)));

        var results = mongo.indexOps(TestResult.class);
        results.createIndex(index("runId", 1, "testKey", 1).unique());
        results.createIndex(index("runId", 1, "updatedAt", 1));

        mongo.indexOps(RunContainer.class).createIndex(new CompoundIndexDefinition(new Document("runId", 1)));
        mongo.indexOps("files.files").createIndex(new CompoundIndexDefinition(new Document("metadata.runId", 1)));
    }

    private static CompoundIndexDefinition index(String first, int firstOrder, String second, int secondOrder) {
        return new CompoundIndexDefinition(new Document(first, firstOrder).append(second, secondOrder));
    }
}
