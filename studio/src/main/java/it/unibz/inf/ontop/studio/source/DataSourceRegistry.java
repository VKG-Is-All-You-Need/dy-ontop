package it.unibz.inf.ontop.studio.source;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import it.unibz.inf.ontop.studio.StudioSourceSupport;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Central Adapter + Registry dispatcher across all four Dynamic Ontop source categories. */
public final class DataSourceRegistry {
    private final List<DataSourceConnector> connectors;
    private final Map<SourceKind, DataSourceConnector> byKind;

    public DataSourceRegistry(Path applicationDataDir) {
        Path dataDir = applicationDataDir == null ? StudioSourceSupport.defaultDataDirectory() : applicationDataDir;
        JdbcRelationalConnector jdbc = new JdbcRelationalConnector(dataDir);
        DuckDbStructuredConnector duckdb = new DuckDbStructuredConnector();
        ExternalKgConnector kg = new ExternalKgConnector();
        DocumentCorpusConnector docs = new DocumentCorpusConnector();
        this.connectors = List.of(jdbc, duckdb, kg, docs);
        this.byKind = new LinkedHashMap<>();
        this.byKind.put(SourceKind.VKG_RELATIONAL, jdbc);
        this.byKind.put(SourceKind.DUCKDB_STRUCTURED, duckdb);
        this.byKind.put(SourceKind.EXTERNAL_KG, kg);
        this.byKind.put(SourceKind.UNSTRUCTURED_CORPUS, docs);
    }

    public static DataSourceRegistry createDefault(Path applicationDataDir) {
        return new DataSourceRegistry(applicationDataDir);
    }

    public DataSourceConnector connectorFor(SourceDescriptor descriptor) {
        for (DataSourceConnector connector : connectors) {
            if (connector.supportsAdapter(descriptor.adapter())) {
                return connector;
            }
        }
        DataSourceConnector fallback = byKind.get(descriptor.kind());
        if (fallback != null) {
            return fallback;
        }
        throw new IllegalArgumentException("No connector registered for adapter: " + descriptor.adapter());
    }

    public void validate(Path projectRoot, SourceDescriptor descriptor) throws Exception {
        connectorFor(descriptor).validateConfig(projectRoot, descriptor);
    }

    public SourceHealth probe(Path projectRoot, SourceDescriptor descriptor, SourceCredentials credentials) throws Exception {
        return connectorFor(descriptor).probe(projectRoot, descriptor, credentials);
    }

    public SourceCatalog catalog(Path projectRoot, SourceDescriptor descriptor, SourceCredentials credentials) throws Exception {
        return connectorFor(descriptor).catalog(projectRoot, descriptor, credentials);
    }

    public SourceSample sample(Path projectRoot, SourceDescriptor descriptor, SourceCredentials credentials,
                               String itemName, int limit) throws Exception {
        int bounded = Math.max(1, Math.min(limit <= 0 ? 25 : limit, 50));
        return connectorFor(descriptor).sample(projectRoot, descriptor, credentials, itemName, bounded);
    }

    public ObjectNode handleCommand(Path projectRoot, JsonNode request) throws Exception {
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        String operation = request.path("operation").asText("list");
        var mapper = StudioSourceSupport.json();

        switch (operation) {
            case "list": {
                return SourceManifestStore.listMergedJson(root, mapper);
            }
            case "save": {
                return SourceManifestStore.save(root, request, this, mapper);
            }
            case "probe": {
                SourceDescriptor descriptor = findRequiredSource(root, request);
                SourceCredentials credentials = SourceCredentials.fromEnvironment(descriptor);
                SourceHealth health = probe(root, descriptor, credentials);
                ObjectNode out = health.toJson(mapper);
                out.put("sourceId", descriptor.id());
                out.put("category", descriptor.kind().wireId());
                out.put("adapter", descriptor.adapter());
                return out;
            }
            case "catalog": {
                SourceDescriptor descriptor = findRequiredSource(root, request);
                SourceCredentials credentials = SourceCredentials.fromEnvironment(descriptor);
                return catalog(root, descriptor, credentials).toJson(mapper);
            }
            case "sample": {
                SourceDescriptor descriptor = findRequiredSource(root, request);
                SourceCredentials credentials = SourceCredentials.fromEnvironment(descriptor);
                String table = request.path("table").asText("");
                int limit = request.path("limit").isIntegralNumber() ? request.path("limit").asInt(25) : 25;
                return sample(root, descriptor, credentials, table, limit).toJson(mapper);
            }
            case "adapters": {
                ObjectNode out = mapper.createObjectNode().put("ok", true);
                ArrayNode list = out.putArray("adapters");
                for (DataSourceConnector connector : connectors) {
                    list.addObject()
                            .put("adapter", connector.adapterId())
                            .put("category", connector.kind().wireId())
                            .put("labelEn", connector.kind().labelEn())
                            .put("labelZh", connector.kind().labelZh());
                }
                return out;
            }
            default:
                throw new IllegalArgumentException("Unknown project sources operation: " + operation);
        }
    }

    private SourceDescriptor findRequiredSource(Path root, JsonNode request) throws Exception {
        String sourceId = request.path("sourceId").asText(request.path("source-id").asText(""));
        if (sourceId.isBlank()) {
            throw new IllegalArgumentException("Supply sourceId.");
        }
        SourceDescriptor descriptor = SourceManifestStore.findById(root, sourceId);
        if (descriptor == null) {
            throw new IllegalArgumentException("Unknown data source: " + sourceId);
        }
        return descriptor;
    }
}
