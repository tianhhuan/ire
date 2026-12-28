package com.refiner;

import com.refiner.config.AppConfig;
import com.refiner.store.FileSessionStore;
import com.refiner.transport.VertxWebClientTransport;
import com.refiner.verticle.*;
import io.vertx.core.*;
import org.slf4j.LoggerFactory;

public final class Main {
    public static void main(String[] args) throws Exception {
        var config = AppConfig.load();
        var vertx = Vertx.vertx();
        try {
            var transport = new VertxWebClientTransport(vertx, config.profiles());
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                transport.close();
                vertx.close().toCompletionStage().toCompletableFuture().join();
            }, "ire-shutdown"));
            var store = new FileSessionStore(vertx.fileSystem(), config.dataDir());
            vertx.deployVerticle(new RefinementVerticle(store, transport),
                            new DeploymentOptions().setThreadingModel(ThreadingModel.VIRTUAL_THREAD))
                    .compose(id -> vertx.deployVerticle(new HttpApiVerticle(store, config.port()),
                            new DeploymentOptions().setThreadingModel(ThreadingModel.EVENT_LOOP)))
                    .toCompletionStage().toCompletableFuture().join();
            LoggerFactory.getLogger(Main.class).info("Listening on port {}", config.port());
        } catch (Exception e) {
            vertx.close().toCompletionStage().toCompletableFuture().join();
            throw e;
        }
    }
}
