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

package solutions.dirx.identity.connector.sdk.api.spi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.ServiceLoader;
import java.util.Set;
import java.nio.file.Files;
import java.nio.file.Path;
import java.lang.module.ModuleFinder;
import javax.tools.ToolProvider;

import org.jspecify.annotations.NonNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import solutions.dirx.identity.connector.sdk.api.Connector;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.config.ConnectorContext;

class ConnectorRegistryTest {

    /** Registered in META-INF/services of the test resources. */
    @ConnectorInfo(name = "dummy", version = "1.2", objectTypes = {"user", "group"})
    public static class DummyConnector implements Connector {
        @Override
        public void init(@NonNull ConnectorContext context) {
        }

        @Override
        public void close() {
        }
    }

    @Test
    void findsRegisteredConnectorByNameAndClass() throws ConnectorException {
        ConnectorRegistry registry = ConnectorRegistry.load(getClass().getClassLoader());
        ConnectorRegistry.Descriptor d = registry.find("dummy").orElseThrow();
        assertEquals("1.2", d.version());
        assertEquals("dummy", d.displayName());
        assertEquals(List.of("user", "group"), d.objectTypes());
        assertTrue(registry.find(DummyConnector.class.getName()).isPresent());
        assertInstanceOf(DummyConnector.class, d.newInstance());
    }

    @Test
    void descriptorsRetainTheirOwnFactoryWhenReturnTypesMatch() throws ConnectorException {
        Connector first = new DummyConnector();
        Connector second = new DummyConnector();
        ServiceLoader.Provider<Connector> firstProvider = provider(first);
        ServiceLoader.Provider<Connector> secondProvider = provider(second);
        var firstDescriptor = ConnectorRegistry.Descriptor.of(firstProvider);
        var secondDescriptor = ConnectorRegistry.Descriptor.of(secondProvider);
        assertTrue(firstDescriptor instanceof Record);
        assertEquals(firstDescriptor, secondDescriptor);
        assertTrue(firstDescriptor.newInstance() == first);
        assertTrue(secondDescriptor.newInstance() == second);
        assertTrue(firstDescriptor.newInstance() == first);
    }

    @Test
    void loadsDistinctJpmsFactoriesWithTheSameReturnType(@TempDir Path temp) throws Exception {
        Path source = Files.createDirectories(temp.resolve("src/fixture"));
        Path output = Files.createDirectories(temp.resolve("modules/fixture.providers"));
        Path moduleInfo = source.getParent().resolve("module-info.java");
        Files.writeString(moduleInfo, """
                module fixture.providers {
                    requires solutions.dirx.identity.connector.sdk.api;
                    provides solutions.dirx.identity.connector.sdk.api.Connector
                        with fixture.First, fixture.Second;
                }
                """);
        for (String name : List.of("First", "Second")) {
            Files.writeString(source.resolve(name + ".java"), """
                    package fixture;
                    import solutions.dirx.identity.connector.sdk.api.Connector;
                    import solutions.dirx.identity.connector.sdk.api.config.ConnectorContext;
                    public class %s {
                        public static Connector provider() { return new Implementation(); }
                        public static class Implementation implements Connector {
                            public void init(ConnectorContext context) {}
                            public void close() {}
                        }
                    }
                    """.formatted(name));
        }
        Path apiPath = Path.of(Connector.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Path stubSource = Files.createDirectories(temp.resolve("stub")).resolve("module-info.java");
        Files.writeString(stubSource, "module org.jspecify {}");
        Path stubOutput = Files.createDirectories(temp.resolve("modules/org.jspecify"));
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-d", stubOutput.toString(), stubSource.toString()));
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "--module-path", apiPath + java.io.File.pathSeparator + stubOutput,
                "-d", output.toString(), moduleInfo.toString(),
                source.resolve("First.java").toString(), source.resolve("Second.java").toString()));

        ModuleFinder finder = ModuleFinder.of(apiPath, output);
        var configuration = ModuleLayer.boot().configuration().resolveAndBind(
                finder, ModuleFinder.of(), Set.of("solutions.dirx.identity.connector.sdk.api", "fixture.providers"));
        ModuleLayer layer = ModuleLayer.boot().defineModulesWithOneLoader(
                configuration, ClassLoader.getPlatformClassLoader());
        ClassLoader loader = layer.findLoader("solutions.dirx.identity.connector.sdk.api");
        Class<?> registryType = loader.loadClass(ConnectorRegistry.class.getName());
        Object registry = registryType.getMethod("load", ClassLoader.class).invoke(null, loader);
        List<?> descriptors = (List<?>) registryType.getMethod("connectors").invoke(registry);
        assertEquals(2, descriptors.size());
        Set<String> instances = new java.util.HashSet<>();
        for (Object descriptor : descriptors) {
            Object instance = descriptor.getClass().getMethod("newInstance").invoke(descriptor);
            instances.add(instance.getClass().getName());
        }
        assertEquals(Set.of("fixture.First$Implementation", "fixture.Second$Implementation"), instances);
    }

    private static ServiceLoader.Provider<Connector> provider(Connector connector) {
        return new ServiceLoader.Provider<>() {
            @Override
            public Class<? extends Connector> type() {
                return Connector.class;
            }

            @Override
            public Connector get() {
                return connector;
            }
        };
    }
}
