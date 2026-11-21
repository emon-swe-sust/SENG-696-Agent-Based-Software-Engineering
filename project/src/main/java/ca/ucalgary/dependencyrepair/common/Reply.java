package ca.ucalgary.dependencyrepair.common;

import ca.ucalgary.dependencyrepair.messages.Envelope;
import ca.ucalgary.dependencyrepair.util.Json;

import jade.lang.acl.ACLMessage;

import java.util.Map;

/** Result of a request/response exchange as seen by the requester. */
public record Reply(int performative, Envelope envelope) {

    public boolean isInform() {
        return performative == ACLMessage.INFORM;
    }

    public Map<String, Object> payload() {
        return envelope.payload();
    }

    public String code() {
        return Json.str(envelope.payload(), "code", "UNKNOWN");
    }

    public String message() {
        return Json.str(envelope.payload(), "message", "");
    }

    public String describe() {
        return ACLMessage.getPerformative(performative) + " " + code() + ": " + message();
    }
}
