/*
 * Copyright 2026 Atos Secure Digital GmbH
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License, version 3,
 * as published by the Free Software Foundation.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package solutions.dirx.identity.connector.sdk.samples.csv;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import org.jspecify.annotations.Nullable;

import solutions.dirx.identity.connector.sdk.api.Connector;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.CreateOp;
import solutions.dirx.identity.connector.sdk.api.CreateRequest;
import solutions.dirx.identity.connector.sdk.api.CreateResult;
import solutions.dirx.identity.connector.sdk.api.DeleteOp;
import solutions.dirx.identity.connector.sdk.api.DeleteRequest;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.ResultHandler;
import solutions.dirx.identity.connector.sdk.api.SchemaOp;
import solutions.dirx.identity.connector.sdk.api.SearchOp;
import solutions.dirx.identity.connector.sdk.api.SearchRequest;
import solutions.dirx.identity.connector.sdk.api.SearchResult;
import solutions.dirx.identity.connector.sdk.api.TestOp;
import solutions.dirx.identity.connector.sdk.api.UpdateOp;
import solutions.dirx.identity.connector.sdk.api.UpdateRequest;
import solutions.dirx.identity.connector.sdk.api.UpdateResult;
import solutions.dirx.identity.connector.sdk.api.config.ConnectorConfiguration;
import solutions.dirx.identity.connector.sdk.api.config.ConnectorContext;
import solutions.dirx.identity.connector.sdk.api.config.MapConnectorConfiguration;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.AttributePath;
import solutions.dirx.identity.connector.sdk.api.model.AttributeProjection;
import solutions.dirx.identity.connector.sdk.api.model.ComplexValue;
import solutions.dirx.identity.connector.sdk.api.model.ConnectorObject;
import solutions.dirx.identity.connector.sdk.api.model.FilterEvaluator;
import solutions.dirx.identity.connector.sdk.api.model.Identifier;
import solutions.dirx.identity.connector.sdk.api.model.Modification;
import solutions.dirx.identity.connector.sdk.api.model.ModificationApplier;
import solutions.dirx.identity.connector.sdk.api.model.Schema;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeInfo;
import solutions.dirx.identity.connector.sdk.api.model.Schema.ObjectClassInfo;
import solutions.dirx.identity.connector.sdk.api.model.SearchScope;
import solutions.dirx.identity.connector.sdk.api.model.ValueConversion;
import solutions.dirx.identity.connector.sdk.api.spi.ConnectorInfo;
import solutions.dirx.identity.connector.sdk.flat.FlatProjection;

/**
 * Connector that stores objects of one type as rows of a CSV file. The first row holds the
 * column names; one column holds the identifier. Multiple values of an attribute are joined with
 * a value separator.
 *
 * <p>Column names are flat names of the {@code flat} module: {@code name.givenName} is the
 * sub-attribute {@code givenName} of a single-valued complex attribute {@code name},
 * {@code emails@work} the {@code value} of the {@code work} element of the multi-valued complex
 * attribute {@code emails}, and a column listed in {@value #PROP_JSON_COLUMNS} holds the elements
 * of a multi-valued complex attribute as JSON object strings. Other columns are multi-valued
 * string attributes. {@link FlatProjection#deriveSchema} derives the structured schema from the
 * columns. Reads convert the row with {@link FlatProjection#toStructured(String, List)};
 * filters are evaluated with {@link FilterEvaluator} on the structured object. Creates and
 * updates apply the request with {@link ModificationApplier} to the structured object and write
 * it back with {@link FlatProjection#toFlat(String, List, java.util.Collection)}. A write whose
 * result the columns cannot hold (for example two {@code work} emails for an
 * {@code emails@work} column) fails with {@link ErrorCode#SCHEMA_VIOLATION} and leaves the file
 * unchanged.
 *
 * <p>Configuration properties:
 * <ul>
 * <li>{@value #PROP_FILE} (required): path of the CSV file</li>
 * <li>{@value #PROP_OBJECT_TYPE}: object type name, default {@code Account}</li>
 * <li>{@value #PROP_ID_COLUMN}: identifier column, default {@code id}</li>
 * <li>{@value #PROP_SEPARATOR}: field separator, default {@code ,}</li>
 * <li>{@value #PROP_VALUE_SEPARATOR}: separator of multiple values, default {@code |}</li>
 * <li>{@value #PROP_COLUMNS}: columns used to create the file if it does not exist</li>
 * <li>{@value #PROP_JSON_COLUMNS}: columns holding JSON object strings (multi-valued)</li>
 * </ul>
 *
 * <p>Every operation reads the whole file, and every write replaces it atomically. This keeps
 * the sample simple; it is not meant for large files.
 */
@ConnectorInfo(name = "sample-csv", displayName = "CSV file (sample)",
        description = "Sample connector that manages objects in a CSV file")
public class CsvConnector implements Connector, TestOp, SchemaOp, CreateOp, SearchOp, UpdateOp, DeleteOp {

    /** Property: path of the CSV file. */
    public static final String PROP_FILE = "csv.file";
    /** Property: object type name. */
    public static final String PROP_OBJECT_TYPE = "csv.objectType";
    /** Property: identifier column. */
    public static final String PROP_ID_COLUMN = "csv.identifierColumn";
    /** Property: field separator. */
    public static final String PROP_SEPARATOR = "csv.separator";
    /** Property: separator of multiple values within one field. */
    public static final String PROP_VALUE_SEPARATOR = "csv.valueSeparator";
    /** Property: columns of a new file (multi-valued). */
    public static final String PROP_COLUMNS = "csv.columns";
    /** Property: columns holding JSON object strings (multi-valued). */
    public static final String PROP_JSON_COLUMNS = "csv.jsonColumns";

    private static final Map<Path, ReentrantLock> LOCKS = new ConcurrentHashMap<>();
    private static final Identifier NEW_OBJECT = Identifier.of("new");
    private static final int MOVE_ATTEMPTS = 20;
    private static final long MOVE_RETRY_MILLIS = 25;

    private Path file;
    private String objectType;
    private String idColumn;
    private String valueSeparator;
    private List<String> jsonColumns;
    private CsvFormat format;
    private ReentrantLock lock;
    private volatile @Nullable Layout layout;

    /** Creates an uninitialized connector. */
    public CsvConnector() {
        // initialized by init()
    }

    @Override
    public void init(ConnectorContext context) throws ConnectorException {
        ConnectorConfiguration config = context.configuration();
        file = Path.of(config.require(PROP_FILE)).toAbsolutePath().normalize();
        objectType = config.get(PROP_OBJECT_TYPE).orElse("Account");
        idColumn = config.get(PROP_ID_COLUMN).orElse("id");
        valueSeparator = config.get(PROP_VALUE_SEPARATOR).orElse("|");
        jsonColumns = config.getList(PROP_JSON_COLUMNS).stream()
                .flatMap(v -> java.util.Arrays.stream(v.split(",")))
                .map(String::strip)
                .filter(v -> !v.isEmpty())
                .toList();
        String separator = config.get(PROP_SEPARATOR).orElse(",");
        if (separator.length() != 1 || valueSeparator.isEmpty()) {
            throw new ConnectorException(ErrorCode.CONFIGURATION,
                    PROP_SEPARATOR + " must be one character and " + PROP_VALUE_SEPARATOR + " must not be empty");
        }
        try {
            format = new CsvFormat(separator.charAt(0));
        } catch (IllegalArgumentException e) {
            throw new ConnectorException(ErrorCode.CONFIGURATION, "invalid " + PROP_SEPARATOR, e);
        }
        lock = LOCKS.computeIfAbsent(file, p -> new ReentrantLock());
        List<String> columns = config.getList(PROP_COLUMNS);
        if (!Files.exists(file)) {
            if (columns.isEmpty()) {
                throw new ConnectorException(ErrorCode.CONFIGURATION,
                        file + " does not exist and " + PROP_COLUMNS + " is not set");
            }
            if (columns.stream().noneMatch(idColumn::equalsIgnoreCase)) {
                throw new ConnectorException(ErrorCode.CONFIGURATION,
                        PROP_COLUMNS + " does not contain the identifier column " + idColumn);
            }
            layout(columns);
            withLock(() -> {
                if (!Files.exists(file)) {
                    write(new Table(columns, new ArrayList<>()));
                }
                return null;
            });
        }
    }

    @Override
    public void close() {
        // nothing to release; the file is opened per operation
    }

    @Override
    public void test() throws ConnectorException {
        layout(withLock(this::read).columns());
    }

    @Override
    public Schema schema() throws ConnectorException {
        return Schema.of(layout(withLock(this::read).columns()).objectClass());
    }

    @Override
    public CreateResult create(CreateRequest request) throws ConnectorException {
        checkType(request.objectType());
        return withLock(() -> {
            Table table = read();
            Layout l = layout(table.columns());
            List<Modification> modifications = new ArrayList<>();
            for (Attribute attribute : request.attributes()) {
                l.requireAttribute(attribute.name());
                if (!attribute.values().isEmpty()) {
                    modifications.add(new Modification(Modification.Operation.REPLACE,
                            AttributePath.of(attribute.name()), attribute.values()));
                }
            }
            if (request.identifier() != null) {
                modifications.add(new Modification(Modification.Operation.REPLACE,
                        AttributePath.of(l.idAttribute()), List.of(request.identifier().value())));
            }
            ConnectorObject object = ModificationApplier.apply(
                    new ConnectorObject(objectType, NEW_OBJECT, List.of()), modifications, l.objectClass());
            String id = object.firstString(l.idAttribute()).orElse("");
            if (id.isEmpty()) {
                throw new ConnectorException(ErrorCode.SCHEMA_VIOLATION, "identifier is missing");
            }
            if (table.find(id) >= 0) {
                throw new ConnectorException(ErrorCode.ALREADY_EXISTS, id + " already exists");
            }
            table.rows().add(toRow(l, object));
            write(table);
            return CreateResult.of(Identifier.of(id));
        });
    }

    @Override
    public SearchResult search(SearchRequest request, ResultHandler handler) throws ConnectorException {
        checkType(request.objectType());
        Table table = withLock(this::read);
        Layout l = layout(table.columns());
        List<ConnectorObject> matches = new ArrayList<>();
        for (List<String> row : table.rows()) {
            ConnectorObject object = toObject(l, row);
            boolean inBase = request.base() == null || request.scope() != SearchScope.OBJECT
                    || object.identifier().value().equalsIgnoreCase(request.base().value());
            if (inBase && (request.filter() == null
                    || FilterEvaluator.matches(request.filter(), object, l.objectClass()))) {
                matches.add(AttributeProjection.project(object, request.attributesToGet()));
            }
        }
        int offset = parseCookie(request.pageCookie());
        int end = request.pageSize() > 0 ? Math.min(matches.size(), offset + request.pageSize()) : matches.size();
        for (int i = offset; i < end; i++) {
            if (!handler.handle(matches.get(i))) {
                return SearchResult.done();
            }
        }
        return end < matches.size() ? SearchResult.nextPage(Integer.toString(end)) : SearchResult.done();
    }

    @Override
    public UpdateResult update(UpdateRequest request) throws ConnectorException {
        checkType(request.objectType());
        return withLock(() -> {
            Table table = read();
            Layout l = layout(table.columns());
            int rowIndex = table.find(request.identifier().value());
            if (rowIndex < 0) {
                throw new ConnectorException(ErrorCode.NOT_FOUND, request.identifier() + " not found");
            }
            for (Modification modification : request.modifications()) {
                l.requireAttribute(modification.path().attribute());
            }
            ConnectorObject current = toObject(l, table.rows().get(rowIndex));
            ConnectorObject updated = ModificationApplier.apply(current, request.modifications(), l.objectClass());
            String oldId = current.identifier().value();
            String newId = updated.firstString(l.idAttribute()).orElse("");
            if (newId.isEmpty()) {
                throw new ConnectorException(ErrorCode.SCHEMA_VIOLATION, idColumn + " requires exactly one value");
            }
            boolean renamed = !newId.equals(oldId);
            if (renamed && !newId.equalsIgnoreCase(oldId) && table.find(newId) >= 0) {
                throw new ConnectorException(ErrorCode.ALREADY_EXISTS, newId + " already exists");
            }
            table.rows().set(rowIndex, toRow(l, updated));
            write(table);
            return renamed ? UpdateResult.renamed(Identifier.of(newId)) : UpdateResult.unchanged();
        });
    }

    @Override
    public void delete(DeleteRequest request) throws ConnectorException {
        checkType(request.objectType());
        withLock(() -> {
            Table table = read();
            int rowIndex = table.find(request.identifier().value());
            if (rowIndex < 0) {
                throw new ConnectorException(ErrorCode.NOT_FOUND, request.identifier() + " not found");
            }
            table.rows().remove(rowIndex);
            write(table);
            return null;
        });
    }

    private Layout layout(List<String> columns) throws ConnectorException {
        Layout current = layout;
        if (current != null && current.columns().equals(columns)) {
            return current;
        }
        Schema derived;
        try {
            derived = FlatProjection.deriveSchema(objectType, columns, jsonColumns);
        } catch (IllegalArgumentException e) {
            throw new ConnectorException(ErrorCode.CONFIGURATION, "invalid columns of " + file + ": " + e.getMessage(), e);
        }
        ObjectClassInfo derivedClass = derived.objectClasses().getFirst();
        String idAttribute = null;
        List<AttributeInfo> attributes = new ArrayList<>();
        for (AttributeInfo info : derivedClass.attributes()) {
            if (info.name().equalsIgnoreCase(idColumn)) {
                if (info.isComplex()) {
                    throw new ConnectorException(ErrorCode.CONFIGURATION,
                            "the identifier column " + idColumn + " must be a plain column");
                }
                idAttribute = info.name();
                attributes.add(AttributeInfo.of(info.name(), Schema.AttributeType.STRING).asRequired());
            } else {
                attributes.add(info);
            }
        }
        if (idAttribute == null) {
            throw new ConnectorException(ErrorCode.CONFIGURATION, file + " has no column " + idColumn);
        }
        ObjectClassInfo objectClass = new ObjectClassInfo(objectType, attributes);
        FlatProjection projection = FlatProjection.create(Schema.of(objectClass), MapConnectorConfiguration.builder()
                .property(FlatProjection.JSON_ATTRIBUTES, jsonColumns.toArray(String[]::new))
                .build());
        Layout created = new Layout(List.copyOf(columns), idIndex(columns), objectClass, idAttribute, projection);
        layout = created;
        return created;
    }

    private int idIndex(List<String> columns) {
        for (int i = 0; i < columns.size(); i++) {
            if (columns.get(i).equalsIgnoreCase(idColumn)) {
                return i;
            }
        }
        return 0;
    }

    private ConnectorObject toObject(Layout l, List<String> row) throws ConnectorException {
        List<Attribute> structured = l.projection().toStructured(objectType, flatAttributes(l, row));
        return new ConnectorObject(objectType, Identifier.of(row.get(l.idIndex())), structured);
    }

    private List<Attribute> flatAttributes(Layout l, List<String> row) {
        List<Attribute> flat = new ArrayList<>();
        for (int i = 0; i < l.columns().size(); i++) {
            List<String> values = split(row.get(i));
            if (!values.isEmpty()) {
                flat.add(new Attribute(l.columns().get(i), List.<Object>copyOf(values)));
            }
        }
        return flat;
    }

    /**
     * Converts a structured object to a row and checks that reading the row gives the object
     * back.
     */
    private List<String> toRow(Layout l, ConnectorObject object) throws ConnectorException {
        List<Attribute> flat = l.projection().toFlat(objectType, object.attributes(), l.columns());
        List<String> row = new ArrayList<>(l.columns().size());
        for (String column : l.columns()) {
            Optional<Attribute> attribute = flat.stream().filter(a -> a.name().equals(column)).findFirst();
            row.add(attribute.isEmpty() ? "" : join(attribute.get().values()));
        }
        Map<String, List<String>> expected = normalized(object.attributes());
        Map<String, List<String>> actual;
        try {
            actual = normalized(l.projection().toStructured(objectType, flatAttributes(l, row)));
        } catch (ConnectorException e) {
            throw new ConnectorException(ErrorCode.SCHEMA_VIOLATION, "the columns of " + file.getFileName()
                    + " cannot hold the values: " + e.getMessage(), e);
        }
        for (String name : union(expected, actual)) {
            if (!Objects.equals(expected.get(name), actual.get(name))) {
                String display = object.attribute(name).map(Attribute::name).orElse(name);
                throw new ConnectorException(ErrorCode.SCHEMA_VIOLATION, "the columns of " + file.getFileName()
                        + " cannot hold the values of attribute " + display);
            }
        }
        return row;
    }

    private static List<String> union(Map<String, List<String>> a, Map<String, List<String>> b) {
        TreeMap<String, Boolean> names = new TreeMap<>();
        a.keySet().forEach(k -> names.put(k, true));
        b.keySet().forEach(k -> names.put(k, true));
        return List.copyOf(names.keySet());
    }

    /** Attribute name (lower case) to the sorted canonical texts of its values; no empty values. */
    private static Map<String, List<String>> normalized(List<Attribute> attributes) {
        Map<String, List<String>> result = new TreeMap<>();
        for (Attribute attribute : attributes) {
            List<String> values = new ArrayList<>();
            for (Object value : attribute.values()) {
                String text = canonical(value);
                if (!text.isEmpty()) {
                    values.add(text);
                }
            }
            if (!values.isEmpty()) {
                result.computeIfAbsent(attribute.name().toLowerCase(Locale.ROOT), k -> new ArrayList<>())
                        .addAll(values);
            }
        }
        result.values().forEach(v -> v.sort(null));
        return result;
    }

    private static String canonical(Object value) {
        if (value instanceof ComplexValue complex) {
            Map<String, List<String>> subs = normalized(complex.attributes());
            return subs.isEmpty() ? "" : subs.toString();
        }
        return ValueConversion.toText(value);
    }

    private void checkType(String type) throws ConnectorException {
        if (!objectType.equalsIgnoreCase(type)) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST, "unsupported object type " + type);
        }
    }

    private String join(List<?> values) throws ConnectorException {
        List<String> strings = new ArrayList<>();
        for (Object value : values) {
            String s = Attribute.asString(value);
            if (s.contains(valueSeparator)) {
                throw new ConnectorException(ErrorCode.SCHEMA_VIOLATION,
                        "value must not contain the value separator " + valueSeparator);
            }
            if (!s.isEmpty()) {
                strings.add(s);
            }
        }
        return String.join(valueSeparator, strings);
    }

    private List<String> split(String field) {
        if (field.isEmpty()) {
            return List.of();
        }
        List<String> values = new ArrayList<>();
        int start = 0;
        int pos;
        while ((pos = field.indexOf(valueSeparator, start)) >= 0) {
            values.add(field.substring(start, pos));
            start = pos + valueSeparator.length();
        }
        values.add(field.substring(start));
        return values;
    }

    private static int parseCookie(@Nullable String cookie) throws ConnectorException {
        if (cookie == null || cookie.isEmpty()) {
            return 0;
        }
        try {
            int offset = Integer.parseInt(cookie);
            if (offset < 0) {
                throw new NumberFormatException(cookie);
            }
            return offset;
        } catch (NumberFormatException e) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST, "invalid page cookie " + cookie, e);
        }
    }

    private Table read() throws ConnectorException {
        List<List<String>> records;
        try (BufferedReader in = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            records = format.read(in);
        } catch (IOException e) {
            throw new ConnectorException(ErrorCode.CONNECTION_FAILED, "cannot read " + file + ": " + e.getMessage(), e);
        }
        if (records.isEmpty()) {
            throw new ConnectorException(ErrorCode.CONFIGURATION, file + " has no header row");
        }
        List<String> columns = records.getFirst();
        if (columns.stream().noneMatch(idColumn::equalsIgnoreCase)) {
            throw new ConnectorException(ErrorCode.CONFIGURATION, file + " has no column " + idColumn);
        }
        List<List<String>> rows = new ArrayList<>();
        for (int i = 1; i < records.size(); i++) {
            List<String> row = new ArrayList<>(records.get(i));
            while (row.size() < columns.size()) {
                row.add("");
            }
            rows.add(row.subList(0, columns.size()));
        }
        return new Table(columns, rows);
    }

    private void write(Table table) throws ConnectorException {
        try {
            Path dir = file.toAbsolutePath().getParent();
            Files.createDirectories(dir);
            Path temp = Files.createTempFile(dir, file.getFileName().toString(), ".tmp");
            try {
                try (Writer out = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
                    format.write(out, table.columns());
                    for (List<String> row : table.rows()) {
                        format.write(out, row);
                    }
                }
                move(temp);
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException e) {
            throw new ConnectorException(ErrorCode.OTHER, "cannot write " + file + ": " + e.getMessage(), e);
        }
    }

    /**
     * Replaces the file. On Windows, a virus scanner or indexer may still hold the file that the
     * previous write created; the move is retried for a short time.
     */
    private void move(Path temp) throws IOException {
        for (int attempt = 1; ; attempt++) {
            try {
                try {
                    Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
                }
                return;
            } catch (AccessDeniedException e) {
                if (attempt >= MOVE_ATTEMPTS) {
                    throw e;
                }
                try {
                    Thread.sleep(MOVE_RETRY_MILLIS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }

    private <T> T withLock(Action<T> action) throws ConnectorException {
        lock.lock();
        try {
            return action.run();
        } finally {
            lock.unlock();
        }
    }

    @FunctionalInterface
    private interface Action<T> {
        T run() throws ConnectorException;
    }

    /** The structured view of a header row. */
    private record Layout(List<String> columns, int idIndex, ObjectClassInfo objectClass, String idAttribute,
                          FlatProjection projection) {

        void requireAttribute(String name) throws ConnectorException {
            if (objectClass.attribute(name).isEmpty()) {
                throw new ConnectorException(ErrorCode.NO_SUCH_ATTRIBUTE, "unknown attribute " + name);
            }
        }
    }

    private final class Table {
        private final List<String> columns;
        private final List<List<String>> rows;
        private final Map<String, Integer> index = new LinkedHashMap<>();

        Table(List<String> columns, List<List<String>> rows) {
            this.columns = List.copyOf(columns);
            this.rows = rows;
            for (int i = 0; i < columns.size(); i++) {
                index.putIfAbsent(columns.get(i).toLowerCase(Locale.ROOT), i);
            }
        }

        List<String> columns() {
            return columns;
        }

        List<List<String>> rows() {
            return rows;
        }

        int column0(String name) {
            return Optional.ofNullable(index.get(name.toLowerCase(Locale.ROOT))).orElse(0);
        }

        int find(String id) {
            int col = column0(idColumn);
            for (int i = 0; i < rows.size(); i++) {
                if (rows.get(i).get(col).equalsIgnoreCase(id)) {
                    return i;
                }
            }
            return -1;
        }
    }
}
