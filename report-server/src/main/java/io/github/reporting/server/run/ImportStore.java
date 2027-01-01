package io.github.reporting.server.run;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.Objects;

import org.bson.types.ObjectId;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

/** Saves what only imported reports have: data of whole classes, the original files, and warnings. */
@Component
public class ImportStore {

    private final MongoTemplate mongo;
    private final FileStore files;

    ImportStore(MongoTemplate mongo, FileStore files) {
        this.mongo = mongo;
        this.files = files;
    }

    /** The file is kept unchanged, so it can be read again if a parser improves. */
    public void addRawReport(ObjectId runId, String name, String contentType, byte[] content) {
        String fileId = files.save(runId, name.substring(name.lastIndexOf('/') + 1), contentType,
                new ByteArrayInputStream(content));
        mongo.updateFirst(query(where("_id").is(runId)),
                new Update().push("rawReports", new Attachment(name, contentType, content.length, fileId)), Run.class);
    }

    public void addContainers(ObjectId runId, List<NewContainer> containers) {
        for (var c : containers) {
            mongo.insert(new RunContainer(null, runId, Objects.requireNonNullElse(c.name(), "Without a name"),
                    RunService.toMillis(c.startedAt()), c.durationMs(),
                    Objects.requireNonNullElse(c.properties(), List.of()),
                    files.saveLog(runId, "stdout.txt", c.stdout(), FileStore.INLINE_LIMIT),
                    files.saveLog(runId, "stderr.txt", c.stderr(), FileStore.INLINE_LIMIT),
                    Objects.requireNonNullElse(c.extra(), List.of())));
        }
    }

    public void addWarnings(ObjectId runId, List<String> warnings) {
        if (!warnings.isEmpty()) {
            mongo.updateFirst(query(where("_id").is(runId)),
                    new Update().push("warnings").each(warnings.stream().limit(100).toArray()), Run.class);
        }
    }
}
