package io.github.reporting.server.run;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Optional;

import org.bson.Document;
import org.bson.types.ObjectId;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.gridfs.GridFsResource;
import org.springframework.data.mongodb.gridfs.GridFsTemplate;
import org.springframework.stereotype.Component;

/** Screenshots and long logs in MongoDB GridFS. Each file carries the id of its run, so they can be deleted together. */
@Component
public class FileStore {

    /** Longest text kept inside a result document, in bytes. MongoDB documents are limited to 16 MB. */
    public static final int INLINE_LIMIT = 64 * 1024;

    /** The same for late attempts of a test that is retried very often, so that all attempts fit in one document. */
    public static final int SMALL_INLINE_LIMIT = 1024;

    private final GridFsTemplate gridFs;

    FileStore(GridFsTemplate gridFs) {
        this.gridFs = gridFs;
    }

    public String save(ObjectId runId, String name, String contentType, InputStream content) {
        return gridFs.store(content, name, contentType, new Document("runId", runId)).toHexString();
    }

    public LogRef saveLog(ObjectId runId, String name, String text, int inlineLimit) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= inlineLimit) {
            return new LogRef(text, bytes.length, null);
        }
        String fileId = save(runId, name, "text/plain", new ByteArrayInputStream(bytes));
        return new LogRef(beginning(bytes, inlineLimit), bytes.length, fileId);
    }

    public Optional<GridFsResource> find(String fileId) {
        if (!ObjectId.isValid(fileId)) {
            return Optional.empty();
        }
        var file = gridFs.findOne(Query.query(Criteria.where("_id").is(new ObjectId(fileId))));
        return Optional.ofNullable(file).map(gridFs::getResource);
    }

    public void delete(Collection<String> fileIds) {
        if (!fileIds.isEmpty()) {
            gridFs.delete(Query.query(Criteria.where("_id").in(fileIds.stream().map(ObjectId::new).toList())));
        }
    }

    void deleteAllOf(ObjectId runId) {
        gridFs.delete(Query.query(Criteria.where("metadata.runId").is(runId)));
    }

    /** Cuts before the limit without splitting a character that takes several bytes. */
    static String beginning(byte[] utf8, int limit) {
        int end = limit;
        while (end > 0 && (utf8[end] & 0xC0) == 0x80) {
            end--;
        }
        return new String(utf8, 0, end, StandardCharsets.UTF_8);
    }
}
