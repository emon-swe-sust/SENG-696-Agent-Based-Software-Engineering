package ca.ucalgary.dependencyrepair.agent.apianalysis;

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

class RevapiAdapterTest {

    private static final String REVAPI = """
            [
              {"code":"java.method.removed","old":{"name":"com.example.lib.Lib.oldApi()","type":"method"},"new":null,
               "classification":[{"compatibility":"BINARY","severity":"BREAKING"},{"compatibility":"SOURCE","severity":"BREAKING"},{"compatibility":"SEMANTIC","severity":"POTENTIALLY_BREAKING"}]},
              {"code":"java.method.added","old":null,"new":{"name":"com.example.lib.Lib.newApi()","type":"method"},
               "classification":[{"compatibility":"BINARY","severity":"NON_BREAKING"},{"compatibility":"SOURCE","severity":"NON_BREAKING"}]},
              {"code":"java.class.noLongerInheritsFromClass","old":"class a.B","new":"class a.B",
               "classification":[{"compatibility":"BINARY","severity":"NON_BREAKING"},{"compatibility":"SOURCE","severity":"POTENTIALLY_BREAKING"}]}
            ]
            """;

    @Test
    void revapiReportIsNormalisedAndReducedToSourceBreakingChanges() {
        List<ApiChange> all = RevapiAdapter.parseReport(REVAPI);
        assertEquals(3, all.size());
        assertEquals("BREAKING", all.get(0).sourceSeverity());
        assertEquals("com.example.lib.Lib.oldApi()", all.get(0).oldElement());
        assertEquals("method", all.get(0).elementType());
        assertEquals("class", all.get(2).elementType());

        DependencyUpdate u = new DependencyUpdate("com.example", "lib", "1.0", "2.0", "major", "compile");
        ApiAnalysisResult r = RevapiAdapter.reduceForTest(u, all);
        assertTrue(r.isComplete());
        assertEquals(3, r.totalEntries());
        assertEquals(1, r.droppedNonBreaking());
        assertEquals("java.method.removed", r.changes().get(0).code(), "most severe first");
    }

    @Test
    void revapiLineDelimitedAndEmptyReports() {
        assertEquals(2, RevapiAdapter.parseReport("{\"code\":\"a\"}\n{\"code\":\"b\"}\n").size());
        assertTrue(RevapiAdapter.parseReport("").isEmpty());
        DependencyUpdate u = new DependencyUpdate("g", "a", "1", "2", "major", null);
        ApiAnalysisResult none = RevapiAdapter.reduceForTest(u, List.of());
        assertTrue(none.isComplete() && none.changes().isEmpty(), "no differences is a COMPLETE empty result");
    }
}
