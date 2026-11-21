package ca.ucalgary.dependencyrepair.agent.repair;

import ca.ucalgary.dependencyrepair.common.ToolException;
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

class RepairPromptsTest {
    @Test
    void repairResponsesAreParsedIntoPatchOrContextRequests() throws ToolException {
        RepairPrompts.RepairDirective patch = RepairPrompts.parseRepair("{\"action\":\"patch\",\"analysis\":\"a\",\"changes\":[{\"path\":\"A.java\",\"edits\":[{\"find\":\"x\",\"replace\":\"y\"}]},{\"path\":\"B.java\",\"newContent\":\"class B{}\"}]}");
        assertTrue(patch.isPatch());
        assertEquals(2, patch.changes().size());
        assertEquals("y", patch.changes().get(0).edits().get(0).replace());
        assertEquals("class B{}", patch.changes().get(1).newContent());

        RepairPrompts.RepairDirective ctx = RepairPrompts.parseRepair("{\"action\":\"request_context\",\"requestFiles\":[\"pom.xml\"],\"requestUsageAnalysis\":{\"symbols\":[\"Lib\"]}}");
        assertFalse(ctx.isPatch());
        assertEquals(List.of("pom.xml"), ctx.requestFiles());
        assertEquals(List.of("Lib"), ctx.usageSymbols());

        for (String bad : new String[]{"nothing", "{\"action\":\"patch\",\"changes\":[]}", "{\"action\":\"request_context\"}", "{\"action\":\"dance\"}",
                "{\"action\":\"patch\",\"changes\":[{\"path\":\"A.java\"}]}"}) {
            try {
                RepairPrompts.parseRepair(bad);
                throw new AssertionError("expected MALFORMED for " + bad);
            } catch (ToolException e) {
                assertEquals("MALFORMED", e.code);
                assertNotNull(e.getMessage());
            }
        }
    }
}
