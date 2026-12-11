package com.processing.integration;

import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** Runs an unchanged production JAR with explicitly attached test-only transport adapters. */
final class ServiceProcess implements AutoCloseable {
    private static final Pattern STARTED_PORT = Pattern.compile("Tomcat started on port (\\d+)");
    private final Process process;
    private final Path log;
    private int port;

    private ServiceProcess(Process process, Path log) {
        this.process = process;
        this.log = log;
    }

    static ServiceProcess start(String name, Map<String, String> properties) throws IOException {
        Path services = Path.of(System.getProperty("services.directory")).toAbsolutePath().normalize();
        Path jar = services.resolve(name + "/target/" + name + "-"
                + System.getProperty("services.version") + ".jar");
        assertThat(jar).isRegularFile();
        Path log = Path.of("target", "service-logs", name + ".log").toAbsolutePath();
        Files.createDirectories(log.getParent());
        String application = switch (name) {
            case "switch" -> "com.processing.Application";
            case "card-management" -> "com.processing.cardmanagement.Application";
            case "authorization" -> "com.processing.authorization.Application";
            case "transaction-logger" -> "com.processing.transactionlogger.Application";
            default -> throw new IllegalArgumentException("Unknown service: " + name);
        };
        String fixtures = Path.of("target", "test-classes").toAbsolutePath().toString();
        List<String> command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx256m", "-Dloader.path=" + fixtures,
                "-Dloader.main=practice6.fixture.IntegrationServiceLauncher",
                "-Dpractice6.application=" + application,
                "-cp", jar.toString(), "org.springframework.boot.loader.launch.PropertiesLauncher", "--server.port=0",
                "--spring.config.import=", "--spring.main.banner-mode=off"));
        properties.forEach((key, value) -> command.add("--" + key + "=" + value));
        ProcessBuilder builder = new ProcessBuilder(command)
                .directory(services.resolve(name).toFile())
                .redirectErrorStream(true).redirectOutput(log.toFile());
        // Explicit command-line properties take precedence over the developer's .env/compose values.
        return new ServiceProcess(builder.start(), log);
    }

    String url() {
        return "http://localhost:" + port;
    }

    void awaitReady() {
        var requestFactory = new org.springframework.http.client.SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(2));
        requestFactory.setReadTimeout(Duration.ofSeconds(2));
        RestClient client = RestClient.builder().requestFactory(requestFactory).build();
        try {
            await().alias("startup: " + log.getFileName()).atMost(Duration.ofSeconds(60))
                    .failFast("Application exited; see " + log, () -> !process.isAlive())
                    .pollInterval(Duration.ofMillis(200)).untilAsserted(() -> {
                        var matcher = STARTED_PORT.matcher(Files.readString(log));
                        assertThat(matcher.find()).as("Tomcat has bound a random port").isTrue();
                        port = Integer.parseInt(matcher.group(1));
                        assertThat(client.get().uri(url() + "/health").retrieve().toBodilessEntity()
                                .getStatusCode().is2xxSuccessful()).isTrue();
                    });
        } catch (RuntimeException | AssertionError failure) {
            try {
                System.err.println(Files.readString(log));
            } catch (IOException readFailure) {
                failure.addSuppressed(readFailure);
            }
            throw failure;
        }
    }

    @Override
    public void close() {
        process.destroy();
        try {
            if (!process.waitFor(10, TimeUnit.SECONDS)) {
                process.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
            }
        } catch (InterruptedException exception) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
        }
    }
}
