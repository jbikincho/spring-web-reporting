package io.github.reporting.server.run;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;

import org.bson.types.ObjectId;
import org.springframework.dao.DuplicateKeyException;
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

    /**
     * The file is kept unchanged, so it can be read again if a parser improves. A client that got no answer sends the
     * same file again, which changes nothing.
     */
    public void addRawReport(ObjectId runId, String name, String contentType, String sha256, byte[] content) {
        var notYetThere = query(where("_id").is(runId).and("rawReports")
                .not().elemMatch(where("name").is(name).and("sha256").is(sha256)));
        if (!mongo.exists(notYetThere, Run.class)) {
            return;
        }
        String fileId = files.save(runId, name.substring(name.lastIndexOf('/') + 1), contentType,
                new ByteArrayInputStream(content));
        // Checked again, because the same request can arrive twice at the same time.
        var update = new Update().push("rawReports", new RawReport(name, contentType, content.length, fileId, sha256));
        if (mongo.updateFirst(notYetThere, update, Run.class).getModifiedCount() == 0) {
            files.delete(List.of(fileId));
        }
    }

    /** The id is made from the file and the position in it, so a file that is imported again adds nothing. */
    public void addContainers(ObjectId runId, String fileName, String sha256, List<NewContainer> containers) {
        for (int i = 0; i < containers.size(); i++) {
            var c = containers.get(i);
            String id = UUID.nameUUIDFromBytes(String.join("\n", runId.toHexString(), fileName, sha256, "" + i)
                    .getBytes(StandardCharsets.UTF_8)).toString();
            if (mongo.exists(query(where("_id").is(id)), RunContainer.class)) {
                continue;
            }
            var stdout = files.saveLog(runId, "stdout.txt", c.stdout(), FileStore.INLINE_LIMIT);
            var stderr = files.saveLog(runId, "stderr.txt", c.stderr(), FileStore.INLINE_LIMIT);
            try {
                mongo.insert(new RunContainer(id, runId, Objects.requireNonNullElse(c.name(), "Without a name"),
                        RunService.toMillis(c.startedAt()), c.durationMs(),
                        Objects.requireNonNullElse(c.properties(), List.of()), stdout, stderr,
                        Objects.requireNonNullElse(c.extra(), List.of())));
            } catch (DuplicateKeyException e) {
                files.delete(Stream.of(stdout, stderr).filter(Objects::nonNull).map(LogRef::fileId)
                        .filter(Objects::nonNull).toList());
            }
        }
    }

    public void addWarnings(ObjectId runId, List<String> warnings) {
        if (!warnings.isEmpty()) {
            mongo.updateFirst(query(where("_id").is(runId)),
                    new Update().addToSet("warnings").each(warnings.stream().limit(100).toArray()), Run.class);
        }
    }
}
