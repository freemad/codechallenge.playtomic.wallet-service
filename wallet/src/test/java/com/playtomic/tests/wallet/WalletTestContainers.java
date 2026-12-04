package com.playtomic.tests.wallet;

import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.mongodb.MongoDBContainer;

final class WalletTestContainers {
    private WalletTestContainers() {}

    static MongoDBContainer mongoReplicaSet() {
        return new MongoDBContainer(System.getProperty("wallet.test.mongo.image", "mongo:8.3.17-noble"))
                .withReplicaSet();
    }

    static KafkaContainer kafkaBroker() {
        return new KafkaContainer(System.getProperty("wallet.test.kafka.image", "apache/kafka:4.0.0"));
    }
}
