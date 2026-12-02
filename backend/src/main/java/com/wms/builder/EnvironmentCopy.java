package com.wms.builder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Comparator;
import java.util.stream.Stream;

import javax.sql.DataSource;

import org.springframework.stereotype.Component;

/**
 * Copies this WMS's data for a preview: the change is tried on the data people really have, never on it. The copy is a
 * database of the preview's own; nothing from the preview ever comes back. Works where the WMS runs on H2, as it does on
 * a developer's computer; elsewhere there is no copy, and the preview has the demo warehouse instead.
 */
@Component
class EnvironmentCopy {

    private final DataSource source;

    EnvironmentCopy(DataSource source) {
        this.source = source;
    }

    /**
     * Writes a copy of this WMS's database into {@code dir}, as the H2 database a preview's server opens from its
     * {@code ./data/wms}. Anything in {@code dir} before is deleted.
     *
     * @return false if this database can't be copied here
     */
    boolean into(Path dir) throws IOException, SQLException {
        try (Connection from = source.getConnection()) {
            if (!"H2".equals(from.getMetaData().getDatabaseProductName())) {
                return false;
            }
            Path script = Files.createTempFile("wms-preview-copy", ".sql");
            try {
                // A script of the whole database, read in one go: the WMS carries on while it is written.
                try (Statement statement = from.createStatement()) {
                    statement.execute("SCRIPT TO " + literal(script) + " CHARSET 'UTF-8'");
                }
                deleteTree(dir);
                Files.createDirectories(dir);
                String url = "jdbc:h2:file:" + dir.resolve("wms").toAbsolutePath()
                        + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH";
                try (Connection to = DriverManager.getConnection(url, "wms", ""); Statement statement = to.createStatement()) {
                    // Whatever a copy before this one left is gone first; then the copy is loaded, and the database closed
                    // so the preview's own server can open it.
                    statement.execute("DROP ALL OBJECTS");
                    statement.execute("RUNSCRIPT FROM " + literal(script) + " CHARSET 'UTF-8'");
                    statement.execute("SHUTDOWN");
                }
                return true;
            } finally {
                Files.deleteIfExists(script);
            }
        }
    }

    /** Deletes a copy, so a preview's data doesn't outlive it. */
    static void delete(Path dir) {
        try {
            deleteTree(dir);
        } catch (IOException e) {
            // A file still open by a server that hasn't quite stopped; the next copy replaces it.
        }
    }

    private static String literal(Path path) {
        return "'" + path.toAbsolutePath().toString().replace("'", "''") + "'";
    }

    private static void deleteTree(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(file);
            }
        }
    }
}
