package dev.danya.tastebuds.core

import org.springframework.boot.fromApplication
import org.springframework.boot.with

/** Where `tastebuds_app` serves its web page: the development page and the built one. */
private const val LOCAL_WEB_APP = "http://localhost:8090,http://localhost:8091"

/**
 * Local development entry point: the real application wired to Testcontainers-managed Postgres, Redis and Kafka, with
 * an ephemeral anonymous-session signing key. See [MadeUpPeople] for trying matches.
 */
fun main(args: Array<String>) {
    fromApplication<TastebudsCoreApplication>()
        .with(
            TestcontainersConfiguration::class,
            RedisTestcontainersConfiguration::class,
            KafkaTestcontainersConfiguration::class,
            MadeUpPeople::class,
        ).run("--tastebuds.anon-session.ephemeral-signing-key=true", "--tastebuds.cors.allowed-origins=$LOCAL_WEB_APP", *args)
}
