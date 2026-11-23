package ca.ucalgary.dependencyrepair.agent.usageanalysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.ucalgary.dependencyrepair.messages.ApiAnalysisResult;
import ca.ucalgary.dependencyrepair.messages.ApiChange;
import ca.ucalgary.dependencyrepair.messages.DependencyUpdate;
import ca.ucalgary.dependencyrepair.messages.Prediction;
import ca.ucalgary.dependencyrepair.messages.ValidationResult;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

class PackagePrefixResolverTest {

    @Test
    void packagePrefixIsDerivedFromJarContents() {
        assertEquals(List.of("com.google.gson"), PackagePrefixResolver.resolve(List.of("com.google.gson", "com.google.gson.stream", "com.google.gson.internal"), "com.google.code.gson"));
        assertEquals(List.of("org.apache.commons.lang3"), PackagePrefixResolver.resolve(List.of("org.apache.commons.lang3", "org.apache.commons.lang3.text"), "org.apache.commons"));
        assertEquals(List.of("g.id"), PackagePrefixResolver.resolve(List.of(), "g.id"));
        // reactor-core: classes are the weights (many classes in reactor.core.publisher), as in SAFE
        List<String> pk = new java.util.ArrayList<>();
        for (int k = 0; k < 300; k++) pk.add("reactor.core.publisher");
        for (int k = 0; k < 40; k++) pk.add("reactor.core.scheduler");
        for (int k = 0; k < 20; k++) pk.add("reactor.util.context");
        for (int k = 0; k < 10; k++) pk.add("reactor.util");
        pk.add("reactor.adapter");
        List<String> reactor = PackagePrefixResolver.resolve(pk, "io.projectreactor");
        assertEquals(List.of("reactor.core"), reactor);
        // no dominant root: every root is kept
        assertEquals(List.of("a.x", "b.y"), PackagePrefixResolver.resolve(List.of("a.x", "a.x", "b.y", "b.y"), "g.id"));
        assertTrue(reactor.contains("reactor.core"), reactor.toString());
    }
}
