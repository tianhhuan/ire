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
            var logger = LoggerFactory.getLogger(Main.class);
            if (config.authToken().isBlank()) {
                logger.warn("未配置 REFINER_AUTH_TOKEN，鉴权已关闭");
            } else {
                logger.info("HTTP 单口令鉴权已开启，Cookie 有效期 {} 秒", config.authCookieTtlSeconds());
            }
            var store = new FileSessionStore(vertx.fileSystem(), config.dataDir());
            var api = new HttpApiVerticle(store, config.port(), config.authToken(), config.authCookieTtlSeconds());
            vertx.deployVerticle(new RefinementVerticle(store, transport),
                            new DeploymentOptions().setThreadingModel(ThreadingModel.VIRTUAL_THREAD))
                    .compose(id -> vertx.deployVerticle(api,
                            new DeploymentOptions().setThreadingModel(ThreadingModel.EVENT_LOOP)))
                    .toCompletionStage().toCompletableFuture().join();
            LoggerFactory.getLogger(Main.class).info("Listening on port {}", config.port());
        } catch (Exception e) {
            vertx.close().toCompletionStage().toCompletableFuture().join();
            throw e;
        }
    }
}
