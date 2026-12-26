package it.unibz.inf.ontop.studio.source;

import java.nio.file.Path;

/** Service provider interface implemented by each data source category connector. */
public interface DataSourceConnector {
    String adapterId();

    SourceKind kind();

    boolean supportsAdapter(String adapter);

    void validateConfig(Path projectRoot, SourceDescriptor descriptor) throws Exception;

    SourceHealth probe(Path projectRoot, SourceDescriptor descriptor, SourceCredentials credentials) throws Exception;

    SourceCatalog catalog(Path projectRoot, SourceDescriptor descriptor, SourceCredentials credentials) throws Exception;

    SourceSample sample(Path projectRoot, SourceDescriptor descriptor, SourceCredentials credentials,
                        String itemName, int limit) throws Exception;
}
