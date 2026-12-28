package com.refiner.store;

import com.refiner.model.RefinementSession;
import io.vertx.core.Future;
import java.util.Optional;
import java.util.List;
import com.refiner.model.SessionSummary;

public interface SessionStore {
    Future<List<SessionSummary>> list();
    Future<Optional<RefinementSession>> find(String id);
    Future<Void> save(RefinementSession session);
}
