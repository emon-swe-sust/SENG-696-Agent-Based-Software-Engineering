package ca.ucalgary.dependencyrepair.common;

import ca.ucalgary.dependencyrepair.messages.Envelope;
import ca.ucalgary.dependencyrepair.messages.Ops;
import ca.ucalgary.dependencyrepair.util.Fs;
import ca.ucalgary.dependencyrepair.util.Json;

import jade.core.AID;
import jade.core.Agent;
import jade.core.behaviours.CyclicBehaviour;
import jade.core.behaviours.TickerBehaviour;
import jade.domain.DFService;
import jade.domain.FIPAAgentManagement.DFAgentDescription;
import jade.domain.FIPAAgentManagement.ServiceDescription;
import jade.domain.FIPAException;
import jade.lang.acl.ACLMessage;
import jade.lang.acl.MessageTemplate;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Common behaviour of the six agents: Directory Facilitator registration and discovery, the request/result
 * interaction pattern over JADE ACL messages (REQUEST -> AGREE -> INFORM | REFUSE | FAILURE), request-id correlation,
 * duplicate detection with recorded replies, timeouts/retries and message logging.
 * <p>
 * Threading: the JADE agent thread only runs the dispatcher behaviour (it never blocks). Requests are handled on
 * worker threads, which may block in {@link #call}; that is what lets an agent keep answering other requests
 * (e.g. the Orchestrator serving file requests while the Repair Agent works).
 */
public abstract class BaseAgent extends Agent {
    public static final String ONTOLOGY = "dependency-update-mas";

    /** Successful handler result: payload plus the workspace revision it refers to (may be null). */
    public record Out(String revision, Map<String, Object> payload) {
        public static Out of(Map<String, Object> payload) {
            return new Out(null, payload);
        }
    }

    protected AppContext ctx;
    private ExecutorService pool;
    private final Map<String, CompletableFuture<ACLMessage>> pending = new ConcurrentHashMap<>();
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();
    private final Map<String, CompletableFuture<AID>> directory = new ConcurrentHashMap<>();
    private final Map<String, Object[]> replies = java.util.Collections.synchronizedMap(new RecordedReplies());

    /** Bounded cache of finished replies, keyed by sender + request id, used to answer duplicate requests. */
    private static final class RecordedReplies extends LinkedHashMap<String, Object[]> {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Object[]> eldest) {
            return size() > 2000;
        }
    }

    // ------------------------------------------------------------------ to be provided by subclasses

    /** Directory Facilitator service type this agent offers. */
    protected abstract String serviceType();

    /** Service types this agent needs to find in order to send requests. */
    protected Set<String> requiredServices() {
        return Set.of();
    }

    /** Handles one REQUEST on a worker thread. */
    protected abstract Out handle(Envelope request) throws AgentFailure, AgentRefusal;

    /** Hook called at the end of {@link #setup()} (agent thread). */
    protected void onStart() {}

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void setup() {
        Object[] args = getArguments();
        if (args == null || args.length == 0 || !(args[0] instanceof AppContext c)) {
            System.err.println("[" + getLocalName() + "] started without an AppContext argument; shutting down");
            doDelete();
            return;
        }
        this.ctx = c;
        this.pool = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, getLocalName() + "-worker");
            t.setDaemon(true);
            return t;
        });
        for (String s : requiredServices()) directory.put(s, new CompletableFuture<>());

        try {
            DFAgentDescription dfd = new DFAgentDescription();
            dfd.setName(getAID());
            ServiceDescription sd = new ServiceDescription();
            sd.setType(serviceType());
            sd.setName(getLocalName());
            dfd.addServices(sd);
            DFService.register(this, dfd);
        } catch (FIPAException e) {
            System.err.println("[" + getLocalName() + "] cannot register with the Directory Facilitator: " + e.getMessage());
            doDelete();
            return;
        }

        addBehaviour(new Dispatcher());
        if (!requiredServices().isEmpty()) addBehaviour(new Discovery(this));
        onStart();
    }

    @Override
    protected void takeDown() {
        try {
            DFService.deregister(this);
        } catch (FIPAException ignored) {
            // platform is shutting down
        }
        if (pool != null) pool.shutdownNow();
    }

    public ExecutorService pool() {
        return pool;
    }

    // ------------------------------------------------------------------ discovery

    /** Runs in the agent thread (so DF replies are never stolen by another thread) until all services are found. */
    private static final class Discovery extends TickerBehaviour {
        private final BaseAgent owner;

        Discovery(BaseAgent a) {
            super(a, 250);
            this.owner = a;
        }

        @Override
        protected void onTick() {
            boolean allFound = true;
            for (Map.Entry<String, CompletableFuture<AID>> e : owner.directory.entrySet()) {
                if (e.getValue().isDone()) continue;
                try {
                    DFAgentDescription tpl = new DFAgentDescription();
                    ServiceDescription sd = new ServiceDescription();
                    sd.setType(e.getKey());
                    tpl.addServices(sd);
                    DFAgentDescription[] found = DFService.search(owner, tpl);
                    if (found != null && found.length > 0) e.getValue().complete(found[0].getName());
                    else allFound = false;
                } catch (FIPAException ex) {
                    allFound = false;
                }
            }
            if (allFound) stop();
        }
    }

    /** Waits (on a worker thread) until the Directory Facilitator knows a provider of the service. */
    protected AID find(String serviceType, long timeoutSeconds) throws AgentFailure {
        CompletableFuture<AID> f = directory.computeIfAbsent(serviceType, k -> new CompletableFuture<>());
        try {
            return f.get(timeoutSeconds, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            throw new AgentFailure("SERVICE_UNAVAILABLE", "no agent offers service '" + serviceType + "' (Directory Facilitator)");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AgentFailure("INTERRUPTED", "interrupted while looking up " + serviceType);
        } catch (ExecutionException e) {
            throw new AgentFailure("SERVICE_UNAVAILABLE", e.getMessage());
        }
    }

    /** Blocks until every required service is registered (Orchestrator: before accepting an execution request). */
    protected void awaitRequiredServices() throws AgentFailure {
        long timeout = ctx.config.getInt("agent.discoveryTimeoutSeconds", 30);
        for (String s : requiredServices()) find(s, timeout);
    }

    // ------------------------------------------------------------------ dispatcher (agent thread)

    private final class Dispatcher extends CyclicBehaviour {
        private final MessageTemplate template = MessageTemplate.MatchOntology(ONTOLOGY);

        @Override
        public void action() {
            ACLMessage m = myAgent.receive(template);
            if (m == null) {
                block();
                return;
            }
            try {
                dispatch(m);
            } catch (RuntimeException e) {
                System.err.println("[" + getLocalName() + "] dropped malformed message: " + e);
            }
        }
    }

    private void dispatch(ACLMessage m) {
        switch (m.getPerformative()) {
            case ACLMessage.REQUEST -> onRequest(m);
            case ACLMessage.INFORM, ACLMessage.FAILURE, ACLMessage.REFUSE -> {
                CompletableFuture<ACLMessage> f = pending.get(m.getInReplyTo());
                if (f != null) f.complete(m);
            }
            default -> { /* AGREE and anything else: acknowledged, nothing to do */ }
        }
    }

    private void onRequest(ACLMessage m) {
        Envelope env;
        try {
            env = Envelope.fromJson(m.getContent());
        } catch (RuntimeException e) {
            sendRaw(ACLMessage.FAILURE, m.getSender(), new Envelope(null, String.valueOf(m.getReplyWith()), "UNKNOWN", null,
                    Json.map("code", "BAD_ENVELOPE", "message", "unreadable request: " + e.getMessage())), m.getConversationId(),
                    m.getReplyWith());
            return;
        }
        final Envelope request = env;
        final AID sender = m.getSender();
        final String conv = m.getConversationId();
        final String key = sender.getName() + "|" + request.requestId();

        Object[] recorded = replies.get(key);
        if (recorded != null) { // duplicate of a finished request: return the recorded result, do not redo the work
            logReply(sender.getLocalName(), (Integer) recorded[0], request.operation(), request.executionId(),
                    "duplicate request, replaying recorded reply");
            sendRaw((Integer) recorded[0], sender, (Envelope) recorded[1], conv, request.requestId());
            return;
        }
        if (!inFlight.add(key)) return; // duplicate of a request that is still running
        pool.submit(() -> {
            try {
                sendRaw(ACLMessage.AGREE, sender, new Envelope(request.executionId(), request.requestId(), request.operation(),
                        request.revision(), Json.map()), conv, request.requestId());
                int perf;
                Envelope result;
                try {
                    Out out = handle(request);
                    perf = ACLMessage.INFORM;
                    result = new Envelope(request.executionId(), request.requestId(), request.operation(),
                            out.revision() != null ? out.revision() : request.revision(), out.payload());
                } catch (AgentRefusal r) {
                    perf = ACLMessage.REFUSE;
                    Map<String, Object> p = Json.map("code", r.code, "message", r.getMessage());
                    p.putAll(r.details);
                    result = new Envelope(request.executionId(), request.requestId(), request.operation(), request.revision(), p);
                } catch (AgentFailure f) {
                    perf = ACLMessage.FAILURE;
                    result = new Envelope(request.executionId(), request.requestId(), request.operation(), request.revision(),
                            Json.map("code", f.code, "message", String.valueOf(f.getMessage())));
                } catch (RuntimeException e) {
                    perf = ACLMessage.FAILURE;
                    result = new Envelope(request.executionId(), request.requestId(), request.operation(), request.revision(),
                            Json.map("code", "INTERNAL_ERROR", "message", e.getClass().getSimpleName() + ": " + e.getMessage()));
                }
                replies.put(key, new Object[]{perf, result});
                logReply(sender.getLocalName(), perf, request.operation(), request.executionId(),
                        perf == ACLMessage.INFORM ? "done" : Json.str(result.payload(), "message", ""));
                sendRaw(perf, sender, result, conv, request.requestId());
            } finally {
                inFlight.remove(key);
            }
        });
    }

    // ------------------------------------------------------------------ inter-agent communication log
    //
    // Every REQUEST a worker thread sends via call() logs one line (logSent), and the matching INFORM/REFUSE/FAILURE
    // a Dispatcher sends back in onRequest() logs the other (logReply). Both go through BaseAgent, the single choke
    // point for the whole conversation between the six agents, so these two methods are enough to reconstruct who
    // called whom, for what FIPA operation ("purpose"), and how each call was settled — without instrumenting each
    // agent subclass separately.

    /** Caller side: about to send a REQUEST, or resend it after a timeout. */
    private void logSent(String toAgent, String operation, String executionId, boolean retry) {
        String exe = executionId == null ? "" : " [" + executionId + "]";
        String what = retry ? "retrying, no reply yet" : Ops.purpose(operation);
        System.out.println("[COMM]" + exe + " " + getLocalName() + " -> " + toAgent + " : REQUEST " + operation
                + " — " + what);
    }

    /** Receiver side: the final INFORM/REFUSE/FAILURE (or a replayed duplicate) going back to the caller. */
    private void logReply(String toAgent, int performative, String operation, String executionId, String note) {
        String exe = executionId == null ? "" : " [" + executionId + "]";
        System.out.println("[COMM]" + exe + " " + getLocalName() + " -> " + toAgent + " : "
                + ACLMessage.getPerformative(performative) + " " + operation
                + (note == null || note.isBlank() ? "" : " — " + note));
    }

    private void sendRaw(int performative, AID to, Envelope env, String conversationId, String inReplyTo) {
        ACLMessage msg = new ACLMessage(performative);
        msg.addReceiver(to);
        msg.setOntology(ONTOLOGY);
        msg.setLanguage("json");
        msg.setProtocol("fipa-request");
        msg.setConversationId(conversationId);
        msg.setInReplyTo(inReplyTo);
        msg.setContent(env.toJson());
        send(msg);
    }

    /**
     * Sends a REQUEST to the agent offering {@code serviceType} and waits for the final INFORM/REFUSE/FAILURE.
     * On timeout the SAME request id is resent (receivers de-duplicate) up to {@code retries} times; timeout and
     * retry events are logged. Must be called from a worker thread, never from the JADE agent thread.
     *
     * @throws AgentFailure with code TIMEOUT when no reply arrives, or SERVICE_UNAVAILABLE
     */
    public Reply call(String serviceType, String operation, String executionId, String revision,
                         Map<String, Object> payload, long timeoutSeconds, int retries) throws AgentFailure {
        AID to = find(serviceType, ctx.config.getInt("agent.discoveryTimeoutSeconds", 30));
        String requestId = Fs.newId("req");
        Envelope env = new Envelope(executionId, requestId, operation, revision, payload);
        String conv = (executionId == null ? "none" : executionId) + "/" + operation;
        CompletableFuture<ACLMessage> future = new CompletableFuture<>();
        pending.put(requestId, future);
        try {
            for (int attempt = 0; attempt <= retries; attempt++) {
                ACLMessage msg = new ACLMessage(ACLMessage.REQUEST);
                msg.addReceiver(to);
                msg.setOntology(ONTOLOGY);
                msg.setLanguage("json");
                msg.setProtocol("fipa-request");
                msg.setConversationId(conv);
                msg.setReplyWith(requestId);
                msg.setContent(env.toJson());
                send(msg);
                logSent(to.getLocalName(), operation, executionId, attempt > 0);
                try {
                    ACLMessage reply = future.get(timeoutSeconds, TimeUnit.SECONDS);
                    Envelope renv = Envelope.fromJson(reply.getContent());
                    return new Reply(reply.getPerformative(), renv);
                } catch (TimeoutException e) {
                    // timed out: resend the same request id (receivers de-duplicate)
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AgentFailure("INTERRUPTED", "interrupted while waiting for " + operation);
                } catch (ExecutionException e) {
                    throw new AgentFailure("INTERNAL_ERROR", String.valueOf(e.getMessage()));
                }
            }
            throw new AgentFailure("TIMEOUT", "no reply to " + operation + " from " + serviceType + " after "
                    + (retries + 1) + " attempt(s) of " + timeoutSeconds + "s");
        } finally {
            pending.remove(requestId);
        }
    }

    public Reply call(String serviceType, String operation, String executionId, String revision,
                         Map<String, Object> payload) throws AgentFailure {
        return call(serviceType, operation, executionId, revision, payload, ctx.requestTimeoutSeconds(), 0);
    }
}
