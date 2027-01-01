package io.github.reporting.server.run;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.bson.Document;
import org.bson.types.ObjectId;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

@Component
class TotalsCalculator {

    private final MongoTemplate mongo;

    TotalsCalculator(MongoTemplate mongo) {
        this.mongo = mongo;
    }

    Totals calculate(ObjectId runId) {
        return calculate(List.of(runId)).getOrDefault(runId, Totals.NONE);
    }

    /** Runs without results are missing in the returned map. */
    Map<ObjectId, Totals> calculate(Collection<ObjectId> runIds) {
        if (runIds.isEmpty()) {
            return Map.of();
        }
        var isTest = new Document("$ne", List.of("$configMethod", true));
        var lastAttempt = new Document("$let", new Document("vars", new Document("a", new Document("$last", "$attempts")))
                .append("in", "$$a.failure.kind"));

        var pipeline = List.of(
                new Document("$match", new Document("runId", new Document("$in", List.copyOf(runIds)))),
                new Document("$group", new Document("_id", "$runId")
                        .append("total", count(isTest))
                        .append("running", count(isTest, is("$status", "RUNNING")))
                        .append("passed", count(isTest, is("$status", "PASSED")))
                        .append("failed", count(isTest, is("$status", "FAILED")))
                        .append("errors", count(isTest, is("$status", "FAILED"), is(lastAttempt, "ERROR")))
                        .append("skipped", count(isTest, is("$status", "SKIPPED")))
                        .append("flaky", count(isTest, is("$flaky", true)))
                        .append("configFailed", count(is("$configMethod", true), is("$status", "FAILED")))));

        var totals = new HashMap<ObjectId, Totals>();
        for (Document d : mongo.getCollection(mongo.getCollectionName(TestResult.class)).aggregate(pipeline)) {
            totals.put(d.getObjectId("_id"), new Totals(
                    d.getInteger("total"), d.getInteger("running"), d.getInteger("passed"), d.getInteger("failed"),
                    d.getInteger("errors"), d.getInteger("skipped"), d.getInteger("flaky"),
                    d.getInteger("configFailed")));
        }
        return totals;
    }

    private static Document is(Object expression, Object value) {
        return new Document("$eq", List.of(expression, value));
    }

    private static Document count(Document... conditions) {
        return new Document("$sum", new Document("$cond", List.of(new Document("$and", List.of(conditions)), 1, 0)));
    }
}
