package ru.tsarin.api;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

@TestConfiguration(proxyBeanMethods = false)
class MerkleServiceTestConfiguration {

    @Bean(destroyMethod = "destroy")
    Process merkleProcess() throws IOException {
        var executable = Path.of(System.getProperty("merkle.executable", "../bazel-bin/merkle-service/merkle-service"))
                .toAbsolutePath().normalize();
        if (!Files.isExecutable(executable)) {
            throw new IOException("Run 'bazel build //merkle-service' or set -Dmerkle.executable: " + executable);
        }
        var builder = new ProcessBuilder(executable.toString()).redirectError(ProcessBuilder.Redirect.INHERIT);
        builder.environment().put("MERKLE_HOST", "127.0.0.1");
        builder.environment().put("MERKLE_PORT", "0");
        return builder.start();
    }

    @Bean
    DynamicPropertyRegistrar merkleAddress(Process merkleProcess) throws Exception {
        // The server announces its OS-assigned port only after the GPU queue and listener are ready.
        String address = CompletableFuture.supplyAsync(() -> merkleProcess.inputReader().lines()
                .filter(line -> line.startsWith("Listening on 127.0.0.1:"))
                .map(line -> line.substring("Listening on ".length()))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("merkle-service exited before startup")))
                .get(30, TimeUnit.SECONDS);
        return registry -> registry.add("merkle.base-url", () -> "http://" + address);
    }
}
