package ca.ucalgary.dependencyrepair.agent.prediction;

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

class PredictionPromptsTest {

    @Test
    void predictionResponsesAreValidatedStrictly() throws ToolException {
        Prediction p = PredictionPrompts.parsePrediction("```json\n{\"verdict\":\"Breaking\",\"confidence\":\"85%\",\"reasoning\":\"r\",\"evidence\":[\"java.method.removed\"]}\n```", "m");
        assertEquals("breaking", p.classification());
        assertEquals(0.85, p.confidence(), 1e-9);
        assertEquals(List.of("java.method.removed"), p.evidence());
        for (String bad : new String[]{"no json", "{\"verdict\":\"maybe\",\"confidence\":0.5}", "{\"verdict\":\"safe\"}", "{\"verdict\":\"safe\",\"confidence\":-3}", "{\"verdict\":\"safe\",\"confidence\":250}"}) {
            try {
                PredictionPrompts.parsePrediction(bad, "m");
                throw new AssertionError("expected MALFORMED for " + bad);
            } catch (ToolException e) {
                assertEquals("MALFORMED", e.code);
            }
        }
    }

}
