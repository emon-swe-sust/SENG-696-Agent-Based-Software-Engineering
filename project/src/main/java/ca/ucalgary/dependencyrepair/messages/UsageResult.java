package ca.ucalgary.dependencyrepair.messages;

import ca.ucalgary.dependencyrepair.util.Json;
import ca.ucalgary.dependencyrepair.util.Jsonable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Client usage evidence tied to one workspace revision. {@code status} is COMPLETE or INCOMPLETE; an
 * INCOMPLETE result (parse failures, missing classpath) must not be used to support a prediction or a patch.
 */
public record UsageResult(String status, String revision, List<String> searchedPackages, List<UsageRecord> usages,
                          List<SourceFile> files, List<SourceFile> configFiles, List<String> uncertain,
                          String failureReason, List<String> scope, String tool) implements Jsonable {

    public static final String COMPLETE = "COMPLETE";
    public static final String INCOMPLETE = "INCOMPLETE";

    public boolean isComplete() {
        return COMPLETE.equals(status);
    }

    @Override
    public Map<String, Object> toMap() {
        return Json.map("status", status, "revision", revision, "searchedPackages", searchedPackages,
                "usages", toMaps(usages), "files", toMaps(files), "configFiles", toMaps(configFiles),
                "uncertain", uncertain, "failureReason", failureReason, "scope", scope, "tool", tool);
    }

    private static List<Object> toMaps(List<? extends Jsonable> l) {
        List<Object> out = new ArrayList<>();
        for (Jsonable j : l) out.add(j.toMap());
        return out;
    }

    public static UsageResult fromMap(Map<String, Object> m) {
        List<UsageRecord> us = new ArrayList<>();
        for (Map<String, Object> u : Json.objList(m, "usages")) us.add(UsageRecord.fromMap(u));
        List<SourceFile> fs = new ArrayList<>();
        for (Map<String, Object> f : Json.objList(m, "files")) fs.add(SourceFile.fromMap(f));
        List<SourceFile> cs = new ArrayList<>();
        for (Map<String, Object> f : Json.objList(m, "configFiles")) cs.add(SourceFile.fromMap(f));
        return new UsageResult(Json.str(m, "status"), Json.str(m, "revision"), Json.strList(m, "searchedPackages"), us,
                fs, cs, Json.strList(m, "uncertain"), Json.str(m, "failureReason"), Json.strList(m, "scope"), Json.str(m, "tool"));
    }

    public static UsageResult empty(String revision) {
        return new UsageResult(COMPLETE, revision, new ArrayList<>(), new ArrayList<>(), new ArrayList<>(),
                new ArrayList<>(), new ArrayList<>(), null, new ArrayList<>(), "none");
    }
}
