package com.refiner.store;

import com.refiner.Json;
import com.refiner.model.RefinementSession;
import io.vertx.core.Future;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.file.*;
import com.refiner.model.SessionSummary;
import java.nio.file.Path;
import java.util.*;

public record FileSessionStore(FileSystem fs, String dir) implements SessionStore {
    public Future<List<SessionSummary>> list() {
        return fs.mkdirs(dir).compose(v -> fs.readDir(dir, "[a-f0-9-]{36}[.]json"))
                .compose(paths -> {
                    var summaries = new ArrayList<SessionSummary>();
                    // Read one snapshot at a time so history does not hold every proposal in memory.
                    Future<Void> chain = Future.succeededFuture();
                    for (String path : paths) {
                        String id = Path.of(path).getFileName().toString().substring(0, 36);
                        chain = chain.compose(v -> fs.props(path).compose(props -> find(id).<Void>map(result -> {
                            result.ifPresent(s -> summaries.add(SessionSummary.from(s, props.lastModifiedTime())));
                            return null;
                        })).recover(error -> {
                            org.slf4j.LoggerFactory.getLogger(getClass()).warn("Skipping unreadable snapshot {}", id, error);
                            return Future.succeededFuture();
                        }));
                    }
                    return chain.map(v -> summaries.stream().sorted(Comparator.comparingLong(SessionSummary::updatedAt)
                            .reversed().thenComparing(SessionSummary::id)).toList());
                });
    }

    public Future<Optional<RefinementSession>> find(String id) {
        if (!id.matches("[a-f0-9-]{36}")) return Future.succeededFuture(Optional.empty());
        String path = dir + "/" + id + ".json";
        return fs.exists(path).compose(exists -> {
            if (!exists) return Future.succeededFuture(Optional.empty());
            return fs.readFile(path).map(data -> {
                try { return Optional.of(Json.MAPPER.readValue(data.getBytes(), RefinementSession.class)); }
                catch (Exception e) { throw new IllegalStateException("Unreadable snapshot", e); }
            });
        });
    }

    public Future<Void> save(RefinementSession session) {
        String path = dir + "/" + UUID.fromString(session.id()) + ".json";
        String temp = path + "." + UUID.randomUUID() + ".tmp";
        return fs.mkdirs(dir).compose(v -> fs.writeFile(temp, Buffer.buffer(Json.encode(session))))
                .compose(v -> fs.move(temp, path, new CopyOptions().setAtomicMove(true).setReplaceExisting(true)))
                .onFailure(e -> fs.delete(temp));
    }
}
