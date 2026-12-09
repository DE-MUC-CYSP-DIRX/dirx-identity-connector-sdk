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

package solutions.dirx.identity.connector.sdk.flat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Flat names ({@code emails@work}, {@code active{b}}) belong to this module only: the connector
 * modules and the template neither parse them nor depend on {@code flat}.
 */
class ArchitectureTest {

    private static final Path ROOT = Path.of("..").toAbsolutePath().normalize();
    private static final Pattern COMMENT = Pattern.compile("(?s)/\\*.*?\\*/|//[^\\n]*");
    private static final Pattern FLAT_SYNTAX = Pattern.compile("'@'|\"@[^\"\\n]*\"|\"[^\"\\n]*@\"|\\{[bns]}|'\\{'");
    private static final Pattern FLAT_DEPENDENCY =
            Pattern.compile("sdk[.-]flat\\b|\\bFlat(?:Name|Projection|Modification)\\b");

    @ParameterizedTest
    @ValueSource(strings = {"scim", "rest", "jdbc", "template"})
    void connectorsDoNotParseFlatNames(String module) throws IOException {
        Path dir = ROOT.resolve(module);
        Path sources = dir.resolve("src").resolve("main");
        assertTrue(Files.isDirectory(sources), "missing " + sources);
        List<String> violations = new ArrayList<>();
        check(dir.resolve("build.gradle.kts"), FLAT_DEPENDENCY, violations);
        try (Stream<Path> files = Files.walk(sources)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                check(file, FLAT_DEPENDENCY, violations);
                check(file, FLAT_SYNTAX, violations);
            }
        }
        assertEquals(List.of(), violations);
    }

    private static void check(Path file, Pattern pattern, List<String> violations) throws IOException {
        String code = COMMENT.matcher(Files.readString(file, StandardCharsets.UTF_8)).replaceAll("");
        Matcher m = pattern.matcher(code);
        while (m.find()) {
            violations.add(ROOT.relativize(file) + ": " + m.group());
        }
    }
}