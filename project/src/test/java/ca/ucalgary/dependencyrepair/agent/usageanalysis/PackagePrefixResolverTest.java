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
    }
}
